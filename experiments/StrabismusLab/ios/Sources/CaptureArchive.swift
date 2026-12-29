import Foundation

/// 只记失败位置与错误码，不把本地路径或用户信息写进异常描述。
struct LabWriterIssue: Codable {
    let step: String
    let frame: Int32?
    let hostTimeMs: Int64?
    let domain: String?
    let code: Int?
    let underlyingDomain: String?
    let underlyingCode: Int?

    init(_ step: String, frame: Int32? = nil, time: Int64? = nil, error: Error? = nil) {
        let cause = error as NSError?
        let underlying = cause?.userInfo[NSUnderlyingErrorKey] as? NSError
        self.step = step
        self.frame = frame
        self.hostTimeMs = time
        self.domain = cause?.domain
        self.code = cause?.code
        self.underlyingDomain = underlying?.domain
        self.underlyingCode = underlying?.code
    }
}

/// 调用者持有录像锁。显式限制相机缓冲区占用，溢出时保留最新帧并如实统计。
struct LabPendingFrames<Element> {
    let limit: Int
    private var items: [Element] = []
    private(set) var peak = 0
    private(set) var replacements = 0

    init(fullScreen: Bool = false) {
        limit = fullScreen ? 4 : 1
        items.reserveCapacity(limit)
    }

    mutating func append(_ item: Element) {
        if items.count == limit {
            items.removeFirst()
            replacements += 1
        }
        items.append(item)
        peak = max(peak, items.count)
    }

    mutating func pop() -> Element? { items.isEmpty ? nil : items.removeFirst() }

    mutating func takeAll() -> [Element] {
        let result = items
        items.removeAll(keepingCapacity: true)
        return result
    }
}

/// 报告、眼区、帧表、原片、叠加片各自落盘。读历史时不以文件存在代替写入完成。
struct LabCaptureStatus: Codable {
    var requested: Bool
    var engineFrames: Int
    var summary = false
    var tables = false
    var patchRequested = false
    var patchFrames = 0
    var patchComplete = false
    var indexedFrames = 0
    var indexComplete = false
    var rawComplete = false
    var annotatedComplete = false
    var finished = false
    var errors: [String] = []
    var writerIssue: LabWriterIssue?
    var writerBusyFrames: Int?
    var queueReplacements: Int?
    var queueCapacity: Int?
    var queuePeak: Int?
    var previewWarmup: Bool?
    var fullIndex: Bool { indexComplete && indexedFrames > 0 && engineFrames == indexedFrames }

    var saved: Bool {
        finished && errors.isEmpty && summary && tables &&
            (!patchRequested || (patchComplete && patchFrames == engineFrames && engineFrames > 0)) &&
            (!requested || (fullIndex && rawComplete && annotatedComplete && writerIssue == nil))
    }

    var description: String {
        var rows = [summary ? "报告已保存" : "报告保存失败"]
        if !tables { rows.append("数据表不完整") }
        if requested {
            if patchRequested { rows.append(patchComplete ? "眼区 \(patchFrames) 帧" : "眼区记录不完整") }
            rows.append(rawComplete ? "原片已保存" : (finished ? "原片未完成" : "原片尚未确认"))
            if indexComplete { rows.append("录像索引 \(indexedFrames)/\(engineFrames) 帧") }
            else if finished { rows.append("索引不完整") }
            if let issue = writerIssue {
                rows.append(issue.frame.map { "编码异常始于第 \($0) 帧" } ?? "视频封装异常")
            }
            rows.append(annotatedComplete ? "叠加片已保存" : (finished ? "叠加片未完成" : "叠加片尚未确认"))
        }
        if errors.contains("status") { rows.append("归档状态未保存") }
        return rows.joined(separator: " · ")
    }

    mutating func write(in dir: URL) {
        do {
            let encoder = JSONEncoder()
            encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
            try encoder.encode(self).write(to: dir.appendingPathComponent("capture_status.json"), options: .atomic)
        } catch {
            if !errors.contains("status") { errors.append("status") }
        }
    }

    static func read(in dir: URL) -> Self? {
        guard let data = try? Data(contentsOf: dir.appendingPathComponent("capture_status.json")) else { return nil }
        return try? JSONDecoder().decode(Self.self, from: data)
    }
}

/// 和有丢帧策略的视频队列分开。每个引擎帧一行，单眼缺失明确记录为 null。
final class LabEyeJournal {
    private let queue = DispatchQueue(label: "com.zkyjss.strabismuslab.eye-journal", qos: .utility)
    private var handle: FileHandle?
    private var written = 0
    private var failed = false

    init(directory: URL) {
        do {
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            let file = directory.appendingPathComponent("eye_patches.jsonl")
            try Data().write(to: file, options: .withoutOverwriting)
            handle = try FileHandle(forWritingTo: file)
        } catch { failed = true }
    }

    func append(_ line: String) {
        queue.async {
            guard let handle = self.handle, !self.failed else { return }
            do {
                try handle.write(contentsOf: Data((line + "\n").utf8))
                self.written += 1
                if self.written % 30 == 0 { try handle.synchronize() }
            } catch { self.failed = true }
        }
    }

    func finish() -> (count: Int, ok: Bool) {
        queue.sync {
            do {
                try handle?.synchronize()
                try handle?.close()
            } catch { failed = true }
            handle = nil
            return (written, !failed)
        }
    }
}
