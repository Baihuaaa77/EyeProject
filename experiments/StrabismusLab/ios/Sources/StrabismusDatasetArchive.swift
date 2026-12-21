import Foundation

/// 快捷数据集采集目标距离（仅 25 cm 与 33 cm 两档）。
enum DatasetTargetDistance: Int, CaseIterable, Identifiable, Codable {
    case cm25 = 25
    case cm33 = 33

    var id: Int { rawValue }
    var cm: Float { Float(rawValue) }
    var label: String { "\(rawValue) cm" }
    var folderTag: String { "\(rawValue)cm" }
}

/// 快捷数据集戴镜标签（仅裸眼与戴镜两种）。
enum DatasetGlassesOption: String, CaseIterable, Identifiable, Codable {
    case bare = "bare"
    case glasses = "glasses"

    var id: String { rawValue }
    var label: String {
        switch self {
        case .bare: return "裸眼"
        case .glasses: return "戴镜"
        }
    }
}

/// 三棱镜诱导眼别（默认无诱导，用于健康人台架定量真值采集）。
enum DatasetPrismEye: String, CaseIterable, Identifiable, Codable {
    case none = "NONE"
    case left = "LEFT"
    case right = "RIGHT"

    var id: String { rawValue }
    var label: String {
        switch self {
        case .none: return "无"
        case .left: return "左眼"
        case .right: return "右眼"
        }
    }
    var shortCode: String {
        switch self {
        case .none: return ""
        case .left: return "L"
        case .right: return "R"
        }
    }
}

/// 三棱镜基底方向（额面位贴脸放置）。
enum DatasetPrismBase: String, CaseIterable, Identifiable, Codable {
    case bi = "BI"
    case bo = "BO"
    case bu = "BU"
    case bd = "BD"

    var id: String { rawValue }
    var shortLabel: String {
        switch self {
        case .bi: return "BI 鼻"
        case .bo: return "BO 颞"
        case .bu: return "BU 上"
        case .bd: return "BD 下"
        }
    }
}

/// 横置标尺纸条偏心注视 9 档标准真值刻度（贴于屏幕正面中央 1.0 cm 虚线带内，33.0 cm 下精确对应 0 / ±10 / ±20 / ±30 / ±40Δ）。
enum DatasetRulerTarget: String, CaseIterable, Identifiable, Codable {
    case center0 = "C0"
    case left10 = "L10"
    case left20 = "L20"
    case left30 = "L30"
    case left40 = "L40"
    case right10 = "R10"
    case right20 = "R20"
    case right30 = "R30"
    case right40 = "R40"

    var id: String { rawValue }

    /// 受试者视角水平标称棱镜度（负 = 左侧刻度，正 = 右侧刻度）。
    var nominalPd: Int {
        switch self {
        case .center0: return 0
        case .left10: return -10
        case .left20: return -20
        case .left30: return -30
        case .left40: return -40
        case .right10: return 10
        case .right20: return 20
        case .right30: return 30
        case .right40: return 40
        }
    }

    /// 标尺刻度相对屏幕横向中心线的物理偏移量（cm，33.0 cm × P / 100）。
    var offsetXCm: Double {
        Double(nominalPd) * 0.33
    }

    var shortLabel: String {
        switch self {
        case .center0: return "0Δ"
        case .left10: return "L10Δ"
        case .left20: return "L20Δ"
        case .left30: return "L30Δ"
        case .left40: return "L40Δ"
        case .right10: return "R10Δ"
        case .right20: return "R20Δ"
        case .right30: return "R30Δ"
        case .right40: return "R40Δ"
        }
    }

    var detailLabel: String {
        switch self {
        case .center0: return "正中 0 刻度（0.0 cm）"
        case .left10: return "左侧 10Δ（-3.3 cm）"
        case .left20: return "左侧 20Δ（-6.6 cm）"
        case .left30: return "左侧 30Δ（-9.9 cm）"
        case .left40: return "左侧 40Δ（-13.2 cm）"
        case .right10: return "右侧 10Δ（+3.3 cm）"
        case .right20: return "右侧 20Δ（+6.6 cm）"
        case .right30: return "右侧 30Δ（+9.9 cm）"
        case .right40: return "右侧 40Δ（+13.2 cm）"
        }
    }

    var folderSlug: String {
        switch self {
        case .center0: return "_gaze00"
        default: return "_gaze\(rawValue)"
        }
    }

    var spokenPrompt: String {
        switch self {
        case .center0: return "请看纸条正中零刻度，保持头部不动"
        case .left10: return "请只转眼球看左侧 10 棱镜度刻度，保持头部不动"
        case .left20: return "请只转眼球看左侧 20 棱镜度刻度，保持头部不动"
        case .left30: return "请只转眼球看左侧 30 棱镜度刻度，保持头部不动"
        case .left40: return "请只转眼球看左侧 40 棱镜度刻度，保持头部不动"
        case .right10: return "请只转眼球看右侧 10 棱镜度刻度，保持头部不动"
        case .right20: return "请只转眼球看右侧 20 棱镜度刻度，保持头部不动"
        case .right30: return "请只转眼球看右侧 30 棱镜度刻度，保持头部不动"
        case .right40: return "请只转眼球看右侧 40 棱镜度刻度，保持头部不动"
        }
    }
}

/// 16 档标准水平三棱镜排常用诱导度数（Δ）。
let datasetPrismPowerPresetsPd: [Int] = [4, 6, 8, 10, 12, 14, 16, 18, 20, 25, 30, 35, 40]

/// 双位置分时互斥照明模式（围绕中央恒定固视点对称高频交替，单侧停留严格 ≤125 ms 抑制追视）。
enum DatasetDualPositionMode: String, CaseIterable, Identifiable, Codable {
    case off = "OFF"
    case symVertical = "SYMMETRIC_VERTICAL"
    case symHorizontal = "SYMMETRIC_HORIZONTAL"

    var id: String { rawValue }

    var isEnabled: Bool { self != .off }

    var label: String {
        switch self {
        case .off: return "关闭"
        case .symVertical: return "对称上下"
        case .symHorizontal: return "对称左右"
        }
    }

    var axisString: String {
        switch self {
        case .off: return "NONE"
        case .symVertical: return "VERTICAL"
        case .symHorizontal: return "HORIZONTAL"
        }
    }

    var shortTag: String? {
        switch self {
        case .off: return nil
        case .symVertical: return "对称上下40"
        case .symHorizontal: return "对称左右39"
        }
    }

    var folderSlug: String {
        switch self {
        case .off: return ""
        case .symVertical: return "_dpSymV40"
        case .symHorizontal: return "_dpSymH39"
        }
    }

    /// 64 码元 m-序列（与 KMP `StimulusCodeV8.bits` 逐位一致）的逐 ON 码元对称交替槽位表：
    /// 0 = OFF（32 码元），1 = L1（16 码元，前后半程各 8），2 = L2（16 码元，前后半程各 8）。
    static let perOnChipSlotMap: [Int] = {
        var bits = [Double](repeating: 0, count: 64)
        var state = 0x3F
        var sum = 0.0
        for i in 0..<63 {
            let bit = (state & 1) == 1 ? 1.0 : -1.0
            bits[i] = bit
            sum += bit
            let feedback = (state ^ (state >> 1)) & 1
            state = (state >> 1) | (feedback << 5)
        }
        bits[63] = -sum

        var slots = [Int](repeating: 0, count: 64)
        var onCounter = 0
        for i in 0..<64 {
            if bits[i] > 0 {
                slots[i] = (onCounter % 2 == 0) ? 1 : 2
                onCounter += 1
            } else {
                slots[i] = 0
            }
        }
        return slots
    }()

    /// 返回指定码元序号对应的亮灯槽位：0=灭灯，1=L1（上/左），2=L2（下/右）。
    func activeSlot(forChip chip: Int) -> Int {
        let idx = ((chip % 64) + 64) % 64
        let s = Self.perOnChipSlotMap[idx]
        if self == .off {
            return s == 0 ? 0 : 1
        }
        return s
    }
}

/// 台架独立实验模式 · 光源空间布局（严格独立定义光源坐标、中央固视坐标与相机光心，支持单/双灯与同径多方向配对）。
enum BenchtopLightLayout: String, CaseIterable, Identifiable, Codable {
    case fixedCenter = "FIXED_CENTER"
    case fixedUpper = "FIXED_UPPER"
    case fixedLower = "FIXED_LOWER"
    case dualVertical = "DUAL_VERTICAL"
    case dualHorizontal = "DUAL_HORIZONTAL"
    case dualDiagPos45 = "DUAL_DIAG_POS45"
    case dualDiagNeg45 = "DUAL_DIAG_NEG45"

    var id: String { rawValue }

    var isDual: Bool {
        switch self {
        case .fixedCenter, .fixedUpper, .fixedLower:
            return false
        case .dualVertical, .dualHorizontal, .dualDiagPos45, .dualDiagNeg45:
            return true
        }
    }

    var shortLabel: String {
        switch self {
        case .fixedCenter: return "固定中心"
        case .fixedUpper: return "固定上灯"
        case .fixedLower: return "固定下灯"
        case .dualVertical: return "双灯竖直"
        case .dualHorizontal: return "双灯水平"
        case .dualDiagPos45: return "双灯+45°"
        case .dualDiagNeg45: return "双灯-45°"
        }
    }

    var shortCode: String {
        switch self {
        case .fixedCenter: return "C"
        case .fixedUpper: return "A"
        case .fixedLower: return "B"
        case .dualVertical: return "V"
        case .dualHorizontal: return "H"
        case .dualDiagPos45: return "DP45"
        case .dualDiagNeg45: return "DN45"
        }
    }

    var axisString: String {
        switch self {
        case .fixedCenter, .fixedUpper, .fixedLower: return "SINGLE"
        case .dualVertical: return "VERTICAL"
        case .dualHorizontal: return "HORIZONTAL"
        case .dualDiagPos45: return "DIAG_POS45"
        case .dualDiagNeg45: return "DIAG_NEG45"
        }
    }
}

/// 台架独立实验模式 · 时间编码方案（现行 Phase 0 / 候选低旁峰 Phase 47 / 无编码常亮单帧基线）。
enum BenchtopCodingSchedule: String, CaseIterable, Identifiable, Codable {
    case phase0 = "MSEQ_PHASE_0"
    case phase47 = "MSEQ_PHASE_47"
    case uncodedSteady = "UNCODED_STEADY_ON"

    var id: String { rawValue }

    var shortLabel: String {
        switch self {
        case .phase0: return "现行 P0"
        case .phase47: return "候选 P47"
        case .uncodedSteady: return "无编码常亮"
        }
    }

    var shortCode: String {
        switch self {
        case .phase0: return "p0"
        case .phase47: return "p47"
        case .uncodedSteady: return "steady"
        }
    }

    /// 63 位 m-序列基序列（+1 / -1），与 KMP `StimulusCodeV8.bits[0..<63]` 逐位一致。
    static let baseMSeq63Bits: [Int] = {
        var bits = [Int](repeating: 0, count: 63)
        var state = 0x3F
        for i in 0..<63 {
            bits[i] = (state & 1) == 1 ? 1 : -1
            let feedback = (state ^ (state >> 1)) & 1
            state = (state >> 1) | (feedback << 5)
        }
        return bits
    }()

    /// Phase 0（现行码）64 码元逐 ON 交替槽位表：32 灭 + 16 槽1 + 16 槽2，前后半程各 8+8。
    static let phase0DualSlotMap: [Int] = buildDualSlotMap(rightShift: 0)

    /// Phase 47（候选低旁峰码：前 63 位循环右移 47 后末尾补 0，理想留出最大正旁峰由 0.375 降至 0.252）。
    static let phase47DualSlotMap: [Int] = buildDualSlotMap(rightShift: 47)

    private static func buildDualSlotMap(rightShift: Int) -> [Int] {
        let base = baseMSeq63Bits
        var bits64 = [Int](repeating: -1, count: 64)
        for i in 0..<63 {
            let src = ((i - rightShift) % 63 + 63) % 63
            bits64[i] = base[src]
        }
        bits64[63] = -1
        var slots = [Int](repeating: 0, count: 64)
        var onCounter = 0
        for i in 0..<64 {
            if bits64[i] > 0 {
                slots[i] = (onCounter % 2 == 0) ? 1 : 2
                onCounter += 1
            } else {
                slots[i] = 0
            }
        }
        return slots
    }

    /// 返回指定空间布局下的实际 64 码元槽位表：
    /// - 双灯布局：0=灭，1=pos1，2=pos2（各 16 亮，总 32 亮）；
    /// - 单灯布局：将全部 32 亮合并至槽位 1，保证与双灯严格等总光量、等总时长；
    /// - 无编码常亮：64 格全为 1（恒定常亮，供标准单帧 Hirschberg 基线使用）。
    func slotMap(for layout: BenchtopLightLayout) -> [Int] {
        switch self {
        case .uncodedSteady:
            return [Int](repeating: 1, count: 64)
        case .phase0:
            let base = Self.phase0DualSlotMap
            return layout.isDual ? base : base.map { $0 == 0 ? 0 : 1 }
        case .phase47:
            let base = Self.phase47DualSlotMap
            return layout.isDual ? base : base.map { $0 == 0 ? 0 : 1 }
        }
    }

    func activeSlot(forChip chip: Int, layout: BenchtopLightLayout) -> Int {
        let idx = ((chip % 64) + 64) % 64
        return slotMap(for: layout)[idx]
    }
}

/// 台架独立实验模式 · 孔径与基线预设（支持同径等基线 Ø24/39 mm 四向公平比较与满孔径 Ø32/40 mm 主配置）。
enum BenchtopAperturePreset: String, CaseIterable, Identifiable, Codable {
    case d24_b39 = "D24_B39"
    case d24_b40 = "D24_B40"
    case d32_b40 = "D32_B40"

    var id: String { rawValue }

    var diameterMm: Double {
        switch self {
        case .d24_b39, .d24_b40: return 24.0
        case .d32_b40: return 32.0
        }
    }

    var baselineMm: Double {
        switch self {
        case .d24_b39: return 39.0
        case .d24_b40, .d32_b40: return 40.0
        }
    }

    var shortLabel: String {
        switch self {
        case .d24_b39: return "Ø24·39mm"
        case .d24_b40: return "Ø24·40mm"
        case .d32_b40: return "Ø32·40mm"
        }
    }
}

/// 台架采集目标类型（区分物理模型眼与真实受试者，供离线脚本选择 `phantom_nbk7` 或 `human` 光学常数）。
enum BenchtopTargetType: String, CaseIterable, Identifiable, Codable {
    case phantomBinocular = "PHANTOM_BINOCULAR"
    case phantomLeft = "PHANTOM_LEFT"
    case phantomRight = "PHANTOM_RIGHT"
    case humanSubject = "HUMAN_SUBJECT"

    var id: String { rawValue }

    var isPhantom: Bool { self != .humanSubject }

    var label: String {
        switch self {
        case .phantomBinocular: return "双模型眼"
        case .phantomLeft: return "左模型眼"
        case .phantomRight: return "右模型眼"
        case .humanSubject: return "真人对照"
        }
    }

    var shortCode: String {
        switch self {
        case .phantomBinocular: return "phBin"
        case .phantomLeft: return "phL"
        case .phantomRight: return "phR"
        case .humanSubject: return "human"
        }
    }
}

/// 台架眼裂遮挡与环境反光分层标签（对应验证方案 S0–S3 分层）。
enum BenchtopStressStratum: String, CaseIterable, Identifiable, Codable {
    case s0Clean = "S0_CLEAN"
    case s1GlassesGlare = "S1_GLASSES_GLARE"
    case s2GhostOverlap = "S2_GHOST_OVERLAP"
    case s3OcclusionFrame = "S3_OCCLUSION_FRAME"

    var id: String { rawValue }

    var shortLabel: String {
        switch self {
        case .s0Clean: return "S0 干净"
        case .s1GlassesGlare: return "S1 戴镜反光"
        case .s2GhostOverlap: return "S2 鬼影侵入"
        case .s3OcclusionFrame: return "S3 遮挡截断"
        }
    }
}

/// 台架常用机械转角档位（度，对应精密旋转台 -25° ~ +25°）。
let benchtopMechanicalAnglePresetsDeg: [Int] = [-25, -20, -15, -10, -5, 0, 5, 10, 15, 20, 25]

/// 快捷采集单次样本元数据（写入 `dataset_meta.json`，供电脑端离线批量评测使用）。
struct DatasetSampleMeta: Codable {
    struct CameraIntrinsicsMeta: Codable {
        let fx: Double
        let fy: Double
        let cx: Double
        let cy: Double
        let lightOffsetXMm: Double
        let lightOffsetYMm: Double
        let source: String
    }

    struct DistanceStatsMeta: Codable {
        let minCm: Double
        let maxCm: Double
        let meanCm: Double
        let maxAbsErrorCm: Double
    }

    /// 可选三棱镜诱导元数据（标称棱镜度、复视确认状态与独立眼位真值严格分字段记录；缺省 nil 向后兼容旧归档）。
    struct PrismInductionMeta: Codable {
        let enabled: Bool
        let eye: String
        let baseDirection: String
        let powerPd: Int
        let diplopiaConfirmed: Bool?
        let independentHdePd: Double?
        let independentVdePd: Double?
    }

    /// 可选双位置分时互斥照明元数据（支持上下/左右对称高频交替，并向后兼容旧版 4s/4s 垂直切换归档）。
    struct DualPositionPilotMeta: Codable {
        let enabled: Bool
        let axis: String
        let mode: String?
        let alternationScheme: String?
        let deltaXMm: Double?
        let deltaYMm: Double
        let upperOffsetYMm: Double
        let lowerOffsetYMm: Double
        let pos1OffsetXMm: Double?
        let pos1OffsetYMm: Double?
        let pos2OffsetXMm: Double?
        let pos2OffsetYMm: Double?
        let fixationOffsetXMm: Double?
        let fixationOffsetYMm: Double?
        let fixationTaskType: String?
        let chipSlotMap: [Int]?
        let switchElapsedMs: Int64
        let switchHostTimeMs: Int64?
    }

    /// 可选横置标尺纸条偏心注视真值元数据（纸条宽 10 mm，直接粘于屏幕正面虚线带内，与屏幕严格共面）。
    struct EccentricRulerMeta: Codable {
        let enabled: Bool
        let targetId: String
        let nominalPd: Int
        let offsetXCm: Double
        let stripWidthMm: Double
        let stripMount: String
        let depthExtraCm: Double
        let meanYawDeg: Double?
        let maxAbsYawDeg: Double?
    }

    /// 可选台架独立实验元数据（v1.1.0，记录固定单灯/双灯多方向/Phase 47/无编码常亮/独立三坐标系与模型眼参数；旧归档缺省 nil）。
    struct BenchtopExperimentMeta: Codable {
        let enabled: Bool
        let protocolVersion: String
        let layout: String
        let isDualPosition: Bool
        let codingSchedule: String
        let aperturePreset: String
        let diameterMm: Double
        let requestedBaselineMm: Double
        let actualBaselineMm: Double
        let equalFluxScaledToD24: Bool
        let equalFluxLinearGain: Double
        let renderedPeakWhite: Double
        let totalOnChips: Int
        let chipSlotMap: [Int]
        let cameraOffsetXMm: Double
        let pos1OffsetXMm: Double
        let pos1OffsetYMm: Double
        let pos2OffsetXMm: Double
        let pos2OffsetYMm: Double
        let fixationOffsetXMm: Double
        let fixationOffsetYMm: Double
        let screenWidthPt: Double
        let screenHeightPt: Double
        let ptPerMm: Double
        let allowNoFace: Bool
        let targetType: String
        let opticalProfile: String
        let stressStratum: String
        let mechanicalDistanceCm: Double
        let mechanicalAngleDeg: Double
        let repeatIndex: Int
        let showFixationReticle: Bool
        let faceDetectedFrameCount: Int
        let totalRecordedFrameCount: Int
        let recordingStartHostTimeMs: Int64
        let recordingEndHostTimeMs: Int64
    }

    let schemaVersion: String
    let sampleId: String
    let subjectId: String
    let targetDistanceCm: Int
    let distanceToleranceCm: Double
    let glasses: String
    let glassesLabel: String
    let durationSec: Int
    let codingScheme: String
    let chipDurationMs: Int64
    let stimulusDiameterMm: Double
    let searchRadiusFraction: Double
    let deviceModel: String
    let platformName: String
    let clockDomain: String
    let sourceWidth: Int
    let sourceHeight: Int
    let videoWidth: Int
    let videoHeight: Int
    let cameraIntrinsics: CameraIntrinsicsMeta
    let distanceStats: DistanceStatsMeta
    let videoFrameCount: Int
    let displayEventCount: Int
    let restartCount: Int
    let createdAtMs: Int64
    let createdAtIso: String
    let prismInduction: PrismInductionMeta?
    let dualPositionPilot: DualPositionPilotMeta?
    let distanceSource: String?
    let eccentricRuler: EccentricRulerMeta?
    let benchtopExperiment: BenchtopExperimentMeta?
    var internalCapture: InternalCaptureMeta? = nil
    var spatialPlan: SpatialPlan? = nil

    var benchtopShortTag: String? {
        guard let b = benchtopExperiment, b.enabled else { return nil }
        if let plan = spatialPlan { return "台架 \(plan.code) · \(Int(b.mechanicalAngleDeg))°" }
        let layoutCode = BenchtopLightLayout(rawValue: b.layout)?.shortCode ?? b.layout
        let schedCode = BenchtopCodingSchedule(rawValue: b.codingSchedule)?.shortCode ?? b.codingSchedule
        let deg = Int(b.mechanicalAngleDeg.rounded())
        return "台架 \(layoutCode)·\(schedCode)·\(deg)°"
    }

    var rulerShortTag: String? {
        guard let r = eccentricRuler, r.enabled else { return nil }
        return "标尺 \(r.targetId == "C0" ? "0Δ" : "\(r.targetId)Δ")"
    }

    var prismShortTag: String? {
        guard let p = prismInduction, p.enabled, p.powerPd > 0 else { return nil }
        let eyeTag = p.eye == "LEFT" ? "L" : (p.eye == "RIGHT" ? "R" : p.eye)
        return "\(eyeTag)·\(p.baseDirection)·\(p.powerPd)Δ"
    }

    var dualPositionShortTag: String? {
        if let trial = internalCapture?.trial { return trial.label }
        guard let dp = dualPositionPilot, dp.enabled else { return nil }
        if dp.mode == DatasetDualPositionMode.symHorizontal.rawValue || dp.axis == "HORIZONTAL" {
            let dx = Int(abs(dp.deltaXMm ?? 39.0).rounded())
            return "对称左右\(dx)"
        }
        if dp.mode == DatasetDualPositionMode.symVertical.rawValue || dp.alternationScheme == "PER_ON_CHIP" {
            return "对称上下\(Int(abs(dp.deltaYMm).rounded()))"
        }
        return "双位V\(Int(dp.deltaYMm.rounded()))"
    }
}

/// 本地已保存的快捷采集样本条目（对应 `Documents/StrabismusDataset/<sampleId>/`）。
struct StoredDatasetSample: Identifiable {
    let id: String
    let directory: URL
    let meta: DatasetSampleMeta
    let hasVideo: Bool
    let hasVideoFrames: Bool
    let hasDisplayEvents: Bool
    let totalBytes: Int64
}

/// 严格距离监督器：
/// - 开始前：仅当检测到人脸且实时距离持续处于 `target ± toleranceCm`（默认 ±2.0 cm）达到 `armHoldMs`（默认 600 ms）才放行自动开录；
/// - 采集中：一旦距离误差超过 `toleranceCm` 持续 `maxOutOfRangeFrames` 帧（或单帧剧烈越界 / 连续丢失人脸），立即触发中断并自动重置重来。
struct DatasetDistanceSupervisor {
    enum ArmUpdate: Equatable {
        case waiting(distanceCm: Float?, inRange: Bool, holdProgress: Double, hint: String)
        case readyToStart(distanceCm: Float)
    }

    enum RecordUpdate: Equatable {
        case ok(distanceCm: Float, deltaCm: Float)
        case abort(reason: String, speech: String)
    }

    let targetCm: Float
    let toleranceCm: Float
    let armHoldMs: Int64
    let maxOutOfRangeFrames: Int
    let severeOutOfRangeCm: Float
    let maxMissingFaceFrames: Int

    private var recentDistances: [Float] = []
    private var armStableStartMs: Int64?
    private var outOfRangeStreak = 0
    private var missingFaceStreak = 0

    init(
        targetCm: Float,
        toleranceCm: Float = 2.0,
        armHoldMs: Int64 = 600,
        maxOutOfRangeFrames: Int = 2,
        severeOutOfRangeCm: Float = 3.5,
        maxMissingFaceFrames: Int = 5
    ) {
        self.targetCm = targetCm
        self.toleranceCm = toleranceCm
        self.armHoldMs = armHoldMs
        self.maxOutOfRangeFrames = maxOutOfRangeFrames
        self.severeOutOfRangeCm = severeOutOfRangeCm
        self.maxMissingFaceFrames = maxMissingFaceFrames
    }

    mutating func reset() {
        recentDistances.removeAll(keepingCapacity: true)
        armStableStartMs = nil
        outOfRangeStreak = 0
        missingFaceStreak = 0
    }

    mutating func beginRecordingWindow() {
        if let last = recentDistances.last {
            recentDistances = [last]
        }
        armStableStartMs = nil
        outOfRangeStreak = 0
        missingFaceStreak = 0
    }

    /// 3 帧快速中位数滤波：抑制单帧 MediaPipe 跳动，同时确保真实距离偏离超过 2 cm 在 ~100 ms 内立即触发中断。
    private mutating func pushAndFilter(_ rawDistanceCm: Float?) -> Float? {
        guard let d = rawDistanceCm, d.isFinite, d > 8, d < 120 else { return nil }
        recentDistances.append(d)
        if recentDistances.count > 3 {
            recentDistances.removeFirst(recentDistances.count - 3)
        }
        let sorted = recentDistances.sorted()
        if sorted.count == 2 {
            return (sorted[0] + sorted[1]) * 0.5
        }
        return sorted[sorted.count / 2]
    }

    mutating func evaluateArming(faceDetected: Bool, rawDistanceCm: Float?, nowMs: Int64) -> ArmUpdate {
        guard faceDetected, let dist = pushAndFilter(rawDistanceCm) else {
            armStableStartMs = nil
            recentDistances.removeAll(keepingCapacity: true)
            return .waiting(distanceCm: nil, inRange: false, holdProgress: 0, hint: "请将双眼对准前置镜头")
        }
        let delta = dist - targetCm
        if abs(delta) <= toleranceCm {
            if armStableStartMs == nil { armStableStartMs = nowMs }
            let elapsed = max(0, nowMs - (armStableStartMs ?? nowMs))
            let progress = min(1.0, Double(elapsed) / Double(max(1, armHoldMs)))
            if elapsed >= armHoldMs {
                return .readyToStart(distanceCm: dist)
            }
            return .waiting(distanceCm: dist, inRange: true, holdProgress: progress, hint: "距离到位，请保持不动…")
        } else {
            armStableStartMs = nil
            let hint = delta < 0
                ? String(format: "偏近 %.1f cm，请拿远至 %d±2 cm", abs(delta), Int(targetCm))
                : String(format: "偏远 %.1f cm，请拿近至 %d±2 cm", abs(delta), Int(targetCm))
            return .waiting(distanceCm: dist, inRange: false, holdProgress: 0, hint: hint)
        }
    }

    mutating func evaluateRecording(faceDetected: Bool, rawDistanceCm: Float?) -> RecordUpdate {
        guard faceDetected, let dist = pushAndFilter(rawDistanceCm) else {
            missingFaceStreak += 1
            if missingFaceStreak >= maxMissingFaceFrames {
                return .abort(
                    reason: "采集中人脸丢失，已自动重来",
                    speech: "未检测到人脸，已重置，请重新对准"
                )
            }
            let fallback = recentDistances.last ?? targetCm
            return .ok(distanceCm: fallback, deltaCm: fallback - targetCm)
        }
        missingFaceStreak = 0
        let delta = dist - targetCm
        let absErr = abs(delta)
        if absErr > toleranceCm {
            outOfRangeStreak += 1
            if absErr >= severeOutOfRangeCm || outOfRangeStreak >= maxOutOfRangeFrames {
                let dir = delta < 0 ? "偏近" : "偏远"
                let speech = delta < 0
                    ? "距离偏近超过两厘米，已重置，请拿远一点"
                    : "距离偏远超过两厘米，已重置，请拿近一点"
                return .abort(
                    reason: String(format: "距离%@（%.1f cm，超 ±%.0f cm），已自动重来", dir, dist, toleranceCm),
                    speech: speech
                )
            }
        } else {
            outOfRangeStreak = 0
        }
        return .ok(distanceCm: dist, deltaCm: delta)
    }
}

/// 纯 Swift 零依赖无压缩标准 ZIP（Stored, Method 0）归档器。
/// 视频 MP4 本身已是高度压缩格式，Stored 模式既能零内存峰值秒级打包整个数据集，又能被 Windows / macOS / Python `zipfile` 100% 原生解压。
enum StrabismusDatasetArchive {
    private static let crcTable: [UInt32] = {
        (0..<256).map { idx -> UInt32 in
            var c = UInt32(idx)
            for _ in 0..<8 {
                c = (c & 1) != 0 ? (0xEDB88320 ^ (c >> 1)) : (c >> 1)
            }
            return c
        }
    }()

    static func crc32(ofFile url: URL) throws -> (crc: UInt32, size: UInt32) {
        let handle = try FileHandle(forReadingFrom: url)
        defer { try? handle.close() }
        var crc: UInt32 = 0xFFFF_FFFF
        var totalSize: UInt64 = 0
        while true {
            let chunk = autoreleasepool { handle.readData(ofLength: 256 * 1024) }
            if chunk.isEmpty { break }
            totalSize += UInt64(chunk.count)
            chunk.withUnsafeBytes { raw in
                guard let ptr = raw.bindMemory(to: UInt8.self).baseAddress else { return }
                for i in 0..<chunk.count {
                    let idx = Int((crc ^ UInt32(ptr[i])) & 0xFF)
                    crc = crcTable[idx] ^ (crc >> 8)
                }
            }
        }
        return (crc ^ 0xFFFF_FFFF, UInt32(truncatingIfNeeded: totalSize))
    }

    /// 将多个相对路径文件流式写入标准 ZIP 文件（`entries` 为 `(zip内部相对路径, 本地文件URL)`）。
    static func writeZip(entries: [(relativePath: String, fileURL: URL)], to outputURL: URL) throws {
        // 现有流式格式是 ZIP32。整包偏大时引导按组导出或 USB 迁移，避免截断文件偏移。
        var bytes: UInt64 = 22
        for entry in entries {
            let size = try entry.fileURL.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0
            bytes += UInt64(size + 76 + 2 * entry.relativePath.utf8.count)
        }
        guard !entries.isEmpty, bytes < UInt64(UInt32.max), entries.count < Int(UInt16.max) else {
            let message = entries.isEmpty ? "没有可打包文件" : "超过 ZIP32 上限，请按组导出或使用 USB 迁移"
            throw NSError(domain: "StrabismusLab.Archive", code: 1, userInfo: [NSLocalizedDescriptionKey: message])
        }
        let fm = FileManager.default
        if fm.fileExists(atPath: outputURL.path) {
            try fm.removeItem(at: outputURL)
        }
        try fm.createDirectory(at: outputURL.deletingLastPathComponent(), withIntermediateDirectories: true)
        fm.createFile(atPath: outputURL.path, contents: nil)
        let out = try FileHandle(forWritingTo: outputURL)
        defer { try? out.close() }

        struct CentralEntry {
            let nameData: Data
            let crc: UInt32
            let size: UInt32
            let localHeaderOffset: UInt32
        }

        var central: [CentralEntry] = []
        var offset: UInt64 = 0

        for entry in entries {
            let normalized = entry.relativePath.replacingOccurrences(of: "\\", with: "/")
            guard let nameData = normalized.data(using: .utf8) else { continue }
            let (crc, size) = try crc32(ofFile: entry.fileURL)
            let localOffset = UInt32(truncatingIfNeeded: offset)

            var localHeader = Data()
            localHeader.appendLE(UInt32(0x0403_4B50)) // Local file header signature
            localHeader.appendLE(UInt16(20))          // Version needed (2.0)
            localHeader.appendLE(UInt16(0x0800))      // UTF-8 filename flag
            localHeader.appendLE(UInt16(0))           // Compression method: 0 (Stored)
            localHeader.appendLE(UInt16(0))           // Mod time
            localHeader.appendLE(UInt16(0))           // Mod date
            localHeader.appendLE(crc)
            localHeader.appendLE(size)                // Compressed size
            localHeader.appendLE(size)                // Uncompressed size
            localHeader.appendLE(UInt16(nameData.count))
            localHeader.appendLE(UInt16(0))           // Extra length
            localHeader.append(nameData)

            try out.write(contentsOf: localHeader)
            offset += UInt64(localHeader.count)

            let reader = try FileHandle(forReadingFrom: entry.fileURL)
            defer { try? reader.close() }
            while true {
                let chunk = autoreleasepool { reader.readData(ofLength: 256 * 1024) }
                if chunk.isEmpty { break }
                try out.write(contentsOf: chunk)
                offset += UInt64(chunk.count)
            }

            central.append(CentralEntry(nameData: nameData, crc: crc, size: size, localHeaderOffset: localOffset))
        }

        let centralStartOffset = UInt32(truncatingIfNeeded: offset)
        var centralData = Data()
        for item in central {
            centralData.appendLE(UInt32(0x0201_4B50)) // Central directory signature
            centralData.appendLE(UInt16(20))          // Version made by
            centralData.appendLE(UInt16(20))          // Version needed
            centralData.appendLE(UInt16(0x0800))      // UTF-8 flag
            centralData.appendLE(UInt16(0))           // Stored
            centralData.appendLE(UInt16(0))
            centralData.appendLE(UInt16(0))
            centralData.appendLE(item.crc)
            centralData.appendLE(item.size)
            centralData.appendLE(item.size)
            centralData.appendLE(UInt16(item.nameData.count))
            centralData.appendLE(UInt16(0))           // Extra length
            centralData.appendLE(UInt16(0))           // Comment length
            centralData.appendLE(UInt16(0))           // Disk number start
            centralData.appendLE(UInt16(0))           // Internal attrs
            centralData.appendLE(UInt32(0))           // External attrs
            centralData.appendLE(item.localHeaderOffset)
            centralData.append(item.nameData)
        }
        try out.write(contentsOf: centralData)

        var eocd = Data()
        eocd.appendLE(UInt32(0x0605_4B50))            // End of central directory signature
        eocd.appendLE(UInt16(0))                      // Disk number
        eocd.appendLE(UInt16(0))                      // Start disk
        eocd.appendLE(UInt16(central.count))          // Entries on disk
        eocd.appendLE(UInt16(central.count))          // Total entries
        eocd.appendLE(UInt32(centralData.count))      // Central directory size
        eocd.appendLE(centralStartOffset)             // Central directory offset
        eocd.appendLE(UInt16(0))                      // Comment length
        try out.write(contentsOf: eocd)
    }

    /// 递归收集一个或多个样本目录内的全部文件，生成用于打包的相对路径列表。
    static func collectEntries(from sampleDirectories: [URL], rootFolderName: String) -> [(relativePath: String, fileURL: URL)] {
        let fm = FileManager.default
        var result: [(String, URL)] = []
        for dir in sampleDirectories {
            let folderName = dir.lastPathComponent
            guard let files = try? fm.contentsOfDirectory(at: dir, includingPropertiesForKeys: [.isRegularFileKey]) else { continue }
            for file in files.sorted(by: { $0.lastPathComponent < $1.lastPathComponent }) {
                let isRegular = (try? file.resourceValues(forKeys: [.isRegularFileKey]).isRegularFile) ?? false
                guard isRegular else { continue }
                let rel = rootFolderName.isEmpty
                    ? "\(folderName)/\(file.lastPathComponent)"
                    : "\(rootFolderName)/\(folderName)/\(file.lastPathComponent)"
                result.append((rel, file))
            }
        }
        return result
    }
}

private extension Data {
    mutating func appendLE(_ value: UInt16) {
        var v = value.littleEndian
        Swift.withUnsafeBytes(of: &v) { append(contentsOf: $0) }
    }

    mutating func appendLE(_ value: UInt32) {
        var v = value.littleEndian
        Swift.withUnsafeBytes(of: &v) { append(contentsOf: $0) }
    }
}
