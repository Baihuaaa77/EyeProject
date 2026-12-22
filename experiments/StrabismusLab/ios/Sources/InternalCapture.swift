import Foundation

/// 人体配对采集只改变亮码元所在的灯位，时间码仍由共享引擎产生。
enum InternalMode: String, CaseIterable, Identifiable, Codable {
    case adaptive, paired, spatial, probe, quick, ruler
    var id: String { rawValue }
    var title: String {
        switch self {
        case .adaptive: return "按需补灯"
        case .paired: return "配对对照"
        case .spatial: return "多位置"
        case .probe: return "单次预检"
        case .quick: return "快速录制"
        case .ruler: return "标尺"
        }
    }
    var subtitle: String {
        switch self {
        case .paired: return "两遍各 10 秒，比较固定单灯与上下交替。保持眼镜、光线和手机位置不变。"
        case .adaptive: return "看中央箭头，自然眨眼。2、4 号灯交替起步，信号不足自动补灯。全程 8 秒。"
        case .spatial: return "试亮 2 秒，再录 8 秒。始终看中央小箭头，忽略周围白光。"
        case .probe: return "先试亮 2 秒，再录 8 秒。只记录反光，不拦截。"
        case .quick: return "直接录 8 秒，沿用原采集方式，可加棱镜标签。"
        case .ruler: return "33 cm 纸条对齐，依次完成 9 个刻度。"
        }
    }
    var guided: Bool { usesProbe || self == .adaptive }
    var usesProbe: Bool { self == .paired || self == .probe || self == .spatial }
}

enum InternalLamp: String, CaseIterable, Codable, Identifiable {
    case lower, upper, alternating, spatial
    var id: String { rawValue }
    var title: String {
        switch self {
        case .lower: return "固定下灯"
        case .upper: return "固定上灯"
        case .alternating: return "上下交替"
        case .spatial: return "多位置"
        }
    }
    var slotMap: [Int] {
        guard self != .spatial else { return [] } // 多位置只读冻结的 SpatialPlan
        return DatasetDualPositionMode.perOnChipSlotMap.map { slot in
            guard slot != 0 else { return 0 }
            switch self {
            case .lower: return 2
            case .upper: return 1
            case .alternating: return slot
            case .spatial: return 0
            }
        }
    }
}

enum InternalLighting: String, CaseIterable, Identifiable, Codable {
    case room = "室内均匀光", window = "窗边", overhead = "顶灯", side = "侧向光", other = "其他"
    var id: String { rawValue }
}

enum ReflectionSite: String, CaseIterable, Identifiable, Codable {
    case unknown = "未判断", clear = "未见明显反光", separate = "有反光，远离虹膜", overlap = "反光进入虹膜区"
    var id: String { rawValue }
}

struct InternalTrial: Codable, Equatable {
    let groupId: String
    let mode: InternalMode
    let order: [InternalLamp]
    var spatialLabel: String? = nil
    var index: Int = 0
    var attempt: Int = 1
    var lamp: InternalLamp { order[index] }
    var hasNext: Bool { index + 1 < order.count }
    var label: String { "第 \(index + 1) / \(order.count) 遍 · \(spatialLabel ?? lamp.title)" }

    init(mode: InternalMode, lamp: InternalLamp, fixedFirst: Bool) {
        groupId = UUID().uuidString
        self.mode = mode
        let fixed: InternalLamp = lamp == .upper ? .upper : .lower
        order = mode == .paired
            ? (fixedFirst ? [fixed, .alternating] : [.alternating, fixed])
            : [mode == .spatial || mode == .adaptive ? .spatial : lamp]
    }

    mutating func advance() {
        guard hasNext else { return }
        index += 1
        attempt = 1
    }
}

/// 灭、上、灭、下，第二轮倒序。两遍使用相同位置和曝光锁定请求。
struct ProbeSchedule {
    static let slots = [0, 1, 0, 2, 0, 2, 0, 1]
    static let stepMs: Int64 = 250
    static let durationMs = Int64(slots.count) * stepMs

    static func step(at elapsedMs: Int64) -> Int? {
        guard elapsedMs >= 0 && elapsedMs < durationMs else { return nil }
        return Int(elapsedMs / stepMs)
    }
}

struct ProbeDisplayEvent: Codable {
    let hostTimeMs: Int64
    let step: Int
    let activeLightSlot: Int
    let screenBrightness: Double
    let activeLightOffsetXMm: Double?
    let activeLightOffsetYMm: Double?
}

/// 编号和顺序随单条样本保存，缺一遍时也能还原原定方案。
struct InterruptedTrial: Codable {
    let trial: InternalTrial
    let reason: String
    let subjectId: String
    let targetDistanceCm: Int
    let glasses: DatasetGlassesOption
    let lighting: InternalLighting
    let reflection: ReflectionSite
    let probeStartMs: Int64
    let formalStartMs: Int64?
    var spatialPlan: SpatialPlan? = nil
}

struct InternalCaptureMeta: Codable {
    let trial: InternalTrial
    let lighting: InternalLighting
    let reflection: ReflectionSite
    let probeStartMs: Int64
    let formalStartMs: Int64
    let probeStepMs: Int64
    let probeSlots: [Int]
    let probeFrameCount: Int
    let probeEventCount: Int
    let probeObservedSteps: [Int]
    let probeExposureLockedFrames: Int
    let chipSlotMap: [Int]
}

/// 把稳定的方向提示和重复间隔放在一处，防止距离边界抖动时语音反复打断。
struct DistancePrompter {
    private var lastSpokenMs: Int64 = 0
    private var sinceMs: Int64 = 0
    private var message = ""

    mutating func reset(nowMs: Int64) {
        lastSpokenMs = nowMs
        sinceMs = nowMs
        message = ""
    }

    mutating func prompt(distance: Float?, target: Float, inRange: Bool, nowMs: Int64) -> String? {
        let next = inRange ? "" : distance.map { $0 < target ? "手机拿远一点" : "手机靠近一点" } ?? "请正对镜头，露出双眼"
        if next != message {
            sinceMs = nowMs
            message = next
        }
        guard !next.isEmpty, nowMs - sinceMs >= 500, nowMs - lastSpokenMs >= 3200 else { return nil }
        lastSpokenMs = nowMs
        return next
    }
}

/// 以写入视频的帧为准，避免把编码队列丢掉的帧计入某个试亮时段。
struct ProbeCoverage {
    private struct Frame: Decodable {
        let hostTimeMs: Int64
        let exposureLocked: Bool
    }
    var count = 0
    var locked = 0
    var steps = Set<Int>()

    init(directory: URL, startMs: Int64, stepMs: Int64 = ProbeSchedule.stepMs) {
        let url = directory.appendingPathComponent("probe_video_frames.jsonl")
        guard let body = try? String(contentsOf: url, encoding: .utf8) else { return }
        let decoder = JSONDecoder()
        for line in body.split(separator: "\n") {
            guard let frame = try? decoder.decode(Frame.self, from: Data(line.utf8)) else { continue }
            count += 1
            if frame.exposureLocked { locked += 1 }
            let ms = frame.hostTimeMs - startMs
            if ms >= 0, ms < ProbeSchedule.durationMs { steps.insert(Int(ms / stepMs)) }
        }
    }
}

/// 文件核验与临床判读分开。只检查写入和预检阶段覆盖，不推断测量是否成功。
enum CaptureArchiveCheck {
    static func warning(directory: URL, meta: DatasetSampleMeta) -> String? {
        var files = ["original.mp4", "video_frames.jsonl", "display_events.jsonl", "dataset_meta.json"]
        files += ["session_summary.json", "frames.jsonl", "frames.csv"]
        if meta.internalCapture?.trial.mode.usesProbe == true {
            files += ["probe_original.mp4", "probe_video_frames.jsonl", "probe_display_events.jsonl"]
        }
        if meta.spatialPlan?.adaptive == true { files.append("capture_quality.json") }
        for file in files {
            let url = directory.appendingPathComponent(file)
            guard (try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0 > 0 else {
                return "缺少 " + file + "，请检查存储空间后重拍。"
            }
        }
        guard meta.videoFrameCount > 0, meta.displayEventCount > 0 else { return "视频或显示记录为空，请重拍。" }
        if let info = meta.internalCapture, info.trial.mode.usesProbe {
            guard info.probeFrameCount > 0, info.probeObservedSteps.count == info.probeSlots.count,
                  info.probeEventCount >= info.probeSlots.count else { return "预检记录不完整，请保留本条并重拍。" }
        }
        if let plan = meta.spatialPlan {
            return plan.recordingWarning(directory: directory)
        }
        return nil
    }
}
