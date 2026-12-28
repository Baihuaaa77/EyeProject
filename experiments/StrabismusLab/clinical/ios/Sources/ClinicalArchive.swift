import AVFoundation
import CryptoKit
import EyeScreening
import Foundation

struct Visit {
    var subject: String
    var glasses: Bool?
    var completed = 0
    var attempted = false
    var archived = 0
    var spct: SpctInput? = ClinicalSpct.shared.blank()
}

/// 临床目录独立于科研版，按编号和完成标记恢复。只能追加，导出不删除本地记录。
final class ClinicalFiles {
    static let root = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
        .appendingPathComponent("ClinicalS1", isDirectory: true)
    private let defaults = UserDefaults.standard
    private let site: String
    private var number: Int { max(1, defaults.integer(forKey: "s1_number")) }

    init() {
        site = UserDefaults.standard.string(forKey: "s1_site") ?? String(UUID().uuidString.prefix(4))
        defaults.set(site, forKey: "s1_site")
    }

    func visit() throws -> Visit {
        var folder = Self.root
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        var options = URLResourceValues()
        options.isExcludedFromBackup = true
        try folder.setResourceValues(options)
        let subject = ClinicalS1.shared.subject(site: site, number: Int32(number))
        let folders = try FileManager.default.contentsOfDirectory(
            at: folder, includingPropertiesForKeys: nil, options: [.skipsHiddenFiles]
        ).filter { $0.lastPathComponent.hasPrefix("S1-") }
        let current = folders.filter { $0.lastPathComponent.hasPrefix(subject + "_") }
            .sorted { $0.lastPathComponent < $1.lastPathComponent }
        var saved = Set<Int>()
        for path in current {
            guard FileManager.default.fileExists(atPath: path.appendingPathComponent("SHA256SUMS").path),
                  let bytes = try? Data(contentsOf: path.appendingPathComponent("capture_status.json")),
                  let status = try? JSONSerialization.jsonObject(with: bytes) as? [String: Any],
                  status["sampleId"] as? String == path.lastPathComponent, status["complete"] as? Bool == true,
                  let take = status["take"] as? Int else { continue }
            saved.insert(take)
        }
        let count = saved.contains(1) ? (saved.contains(2) ? 2 : 1) : 0
        let glasses = current.first?.lastPathComponent.contains("_glasses_")
        var entry: SpctInput? = current.isEmpty ? ClinicalSpct.shared.blank() : nil
        for path in current {
            guard let glasses, let data = try? String(contentsOf: path.appendingPathComponent("dataset_meta.json"),
                                                       encoding: .utf8) else { continue }
            entry = ClinicalSpct.shared.restore(metadata: data, subject: subject, glasses: glasses)
            if entry != nil { break }
        }
        return Visit(subject: subject, glasses: glasses, completed: count, attempted: !current.isEmpty,
                     archived: folders.count, spct: entry)
    }

    func advance() throws -> Visit {
        guard number < 9999 else { throw ClinicalError.sequence }
        defaults.set(number + 1, forKey: "s1_number")
        return try visit()
    }

    var enoughSpace: Bool {
        let values = try? Self.root.resourceValues(forKeys: [.volumeAvailableCapacityKey])
        return (values?.volumeAvailableCapacity ?? 0) > 256 * 1024 * 1024
    }
}

enum ClinicalError: Error { case sequence, storage, encoder }

/// 同一幅未镜像 BGRA 画面用于眼区取样和原片。编码与分析均不依赖是否验码成功。
final class ClinicalArchive {
    private let dir: URL
    private let videoURL: URL
    private let eyes: FileHandle
    private var patchCount: Int32 = 0
    private var issue = ""
    private var writer: AVAssetWriter?
    private var input: AVAssetWriterInput?
    private var adaptor: AVAssetWriterInputPixelBufferAdaptor?
    private var sent = [(pts: Int64, frame: Int32, host: Int64)]()
    private var origin: Int64?
    private var width: Int32 = 0
    private var height: Int32 = 0
    private var prepared = false

    init(run: ClinicalRun) throws {
        let path = ClinicalFiles.root.appendingPathComponent(run.sampleId, isDirectory: true)
        dir = path
        videoURL = path.appendingPathComponent("original.mp4")
        try FileManager.default.createDirectory(at: path, withIntermediateDirectories: false)
        try Data(run.metadata().utf8).write(to: path.appendingPathComponent("dataset_meta.json"), options: .atomic)
        let url = path.appendingPathComponent("eye_patches.jsonl")
        guard FileManager.default.createFile(atPath: url.path, contents: nil) else { throw ClinicalError.storage }
        eyes = try FileHandle(forWritingTo: url)
    }

    /// 在倒计时内预热写入器。没有任何倒计时画面混入正式视频。
    func prepare(_ buffer: CVPixelBuffer) {
        guard !prepared else { return }
        prepared = true
        width = Int32(CVPixelBufferGetWidth(buffer))
        height = Int32(CVPixelBufferGetHeight(buffer))
        do {
            let output = try AVAssetWriter(outputURL: videoURL, fileType: .mp4)
            output.movieTimeScale = 1000
            let settings: [String: Any] = [
                AVVideoCodecKey: AVVideoCodecType.h264, AVVideoWidthKey: Int(width), AVVideoHeightKey: Int(height),
                AVVideoCompressionPropertiesKey: [
                    AVVideoAverageBitRateKey: min(45_000_000, max(10_000_000, Int(width) * Int(height) * 5)),
                    AVVideoProfileLevelKey: AVVideoProfileLevelH264HighAutoLevel,
                    AVVideoAllowFrameReorderingKey: false, AVVideoExpectedSourceFrameRateKey: 30,
                    AVVideoMaxKeyFrameIntervalKey: 30,
                ] as [String: Any],
            ]
            let video = AVAssetWriterInput(mediaType: .video, outputSettings: settings)
            video.expectsMediaDataInRealTime = true
            video.mediaTimeScale = 1000
            let adapter = AVAssetWriterInputPixelBufferAdaptor(assetWriterInput: video, sourcePixelBufferAttributes: [
                kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA,
                kCVPixelBufferWidthKey as String: Int(width), kCVPixelBufferHeightKey as String: Int(height),
            ])
            guard output.canAdd(video) else { throw ClinicalError.encoder }
            output.add(video)
            guard output.startWriting() else { throw ClinicalError.encoder }
            output.startSession(atSourceTime: .zero)
            writer = output
            input = video
            adaptor = adapter
        } catch {
            issue = "ENCODER_INIT"
        }
    }

    func append(_ buffer: CVPixelBuffer, index: Int32, host: Int64, patch: String) {
        do {
            try eyes.write(contentsOf: Data((patch + "\n").utf8))
            patchCount += 1
        } catch { issue = "PATCH_WRITE" }
        guard let video = input, let adapter = adaptor else { issue = "NO_VIDEO"; return }
        if origin == nil { origin = host }
        let pts = host - (origin ?? host)
        let deadline = ProcessInfo.processInfo.systemUptime + 0.080
        while !video.isReadyForMoreMediaData && writer?.status == .writing && ProcessInfo.processInfo.systemUptime < deadline {
            Thread.sleep(forTimeInterval: 0.002)
        }
        guard video.isReadyForMoreMediaData,
              adapter.append(buffer, withPresentationTime: CMTime(value: pts, timescale: 1000)) else {
            issue = "ENCODER_APPEND"
            return
        }
        sent.append((pts, index, host))
    }

    private func write(_ name: String, _ body: String) throws {
        try Data(body.utf8).write(to: dir.appendingPathComponent(name), options: .atomic)
    }

    private func checksum(_ file: URL) throws -> String {
        let stream = try FileHandle(forReadingFrom: file)
        defer { try? stream.close() }
        var hash = SHA256()
        while let data = try stream.read(upToCount: 131072), !data.isEmpty { hash.update(data: data) }
        return hash.finalize().map { String(format: "%02x", $0) }.joined()
    }

    private func index(_ run: ClinicalRun) -> (String, Int32) {
        var ledger = ""
        var n: Int32 = 0
        guard !sent.isEmpty else { return (ledger, n) }
        // 以成功写入的顺序生成完整索引。另行核验成片，不因一次读回失败丢弃后续记录。
        for stamp in sent {
            guard let line = run.videoRow(videoIndex: n, frameIndex: stamp.frame,
                                          hostMs: stamp.host, ptsUs: stamp.pts * 1000) else {
                if issue.isEmpty { issue = "FRAME_JOURNAL" }
                continue
            }
            ledger.append(line + "\n")
            n += 1
        }
        if issue.isEmpty && !ClinicalVideoClock.verify(url: videoURL, submitted: sent.map({ $0.pts })) {
            issue = "MP4_TIMING"
        }
        return (ledger, n)
    }

    func finish(_ run: ClinicalRun, completion: @escaping (Bool, String) -> Void) {
        do { try eyes.synchronize(); try eyes.close() } catch { issue = "PATCH_CLOSE" }
        let save = { [self] in
            DispatchQueue.global(qos: .userInitiated).async { [self] in
                do {
                    if !sent.isEmpty && writer?.status != .completed { issue = "ENCODER_CLOSE" }
                    guard let report = run.report else { throw ClinicalError.storage }
                    try write("session_summary.json", report.toJson(pretty: false))
                    try write("frames.jsonl", report.toFramesJsonl())
                    try write("frames.csv", report.toFramesCsv())
                    try write("display_events.jsonl", report.toDisplayEventsJsonl())
                    let (ledger, paired) = index(run)
                    try write("video_frames.jsonl", ledger)
                    let status = run.status(videoCount: paired, patchCount: patchCount, width: width, height: height, issue: issue)
                    try write("capture_status.json", status)
                    let files = try FileManager.default.contentsOfDirectory(at: dir, includingPropertiesForKeys: nil,
                        options: [.skipsHiddenFiles]).sorted { $0.lastPathComponent < $1.lastPathComponent }
                    let sums = try files.map { try checksum($0) + "  " + $0.lastPathComponent + "\n" }.joined()
                    try write("SHA256SUMS", sums)
                    let fields = try JSONSerialization.jsonObject(with: Data(status.utf8)) as? [String: Any]
                    completion(fields?["complete"] as? Bool == true, issue)
                } catch { completion(false, "STORAGE") }
            }
        }
        if let output = writer, output.status == .writing, !sent.isEmpty {
            input?.markAsFinished()
            output.finishWriting(completionHandler: save)
        } else {
            if writer?.status == .writing { writer?.cancelWriting() }
            save()
        }
    }
}
