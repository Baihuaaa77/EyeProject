import AVFoundation
import EyeScreening
import Foundation
import Photos
import SwiftUI
import UIKit

enum LabDestination {
    case home, clinical, inventory, console, capture, dashboard, history, datasetSetup, datasetCapture

    var needsCamera: Bool {
        switch self {
        case .clinical, .console, .capture, .datasetSetup, .datasetCapture: return true
        case .home, .history, .inventory, .dashboard: return false
        }
    }
}

enum DatasetCapturePhase: Equatable {
    case tapeGuide, arming, probing, recording, saving, completed
}

enum LabExportFormat: String, CaseIterable, Identifiable {
    case annotatedVideo, originalVideo, videoFramesJsonl, summaryJson, framesJsonl, displayEventsJsonl, framesCsv
    case eyePatchesJsonl, captureStatusJson
    var id: String { rawValue }
    var label: String {
        switch self {
        case .annotatedVideo: return "四联科研拼接视频 (MP4)"
        case .originalVideo: return "原始高清录制视频 (MP4)"
        case .videoFramesJsonl: return "视频帧 1:1 映射表 (JSONL)"
        case .summaryJson: return "完整科研报告 (JSON)"
        case .framesJsonl: return "逐帧明细日志 (JSONL)"
        case .displayEventsJsonl: return "显示事件时间线 (JSONL)"
        case .framesCsv: return "逐帧科研表格 (CSV)"
        case .eyePatchesJsonl: return "双眼灰度眼区 (JSONL)"
        case .captureStatusJson: return "采集归档状态 (JSON)"
        }
    }
    var fileName: String {
        switch self {
        case .annotatedVideo: return "annotated.mp4"
        case .originalVideo: return "original.mp4"
        case .videoFramesJsonl: return "video_frames.jsonl"
        case .summaryJson: return "session_summary.json"
        case .framesJsonl: return "frames.jsonl"
        case .displayEventsJsonl: return "display_events.jsonl"
        case .framesCsv: return "frames.csv"
        case .eyePatchesJsonl: return "eye_patches.jsonl"
        case .captureStatusJson: return "capture_status.json"
        }
    }
}

struct StoredSession: Identifiable {
    let id: String
    let directory: URL
    let report: LabSessionReport
    let hasAnnotatedVideo: Bool
    let hasOriginalVideo: Bool
}

@MainActor
final class StrabismusLabStore: ObservableObject {
    @Published var destination: LabDestination = .home {
        didSet {
            if destination.needsCamera && !oldValue.needsCamera { checkPermission() }
            if oldValue.needsCamera && !destination.needsCamera { camera.stop() }
            if destination == .home, let saved = previousCustomConfig {
                if quickNear { quickConfig = config } else if !fullScreenCoded { clinicalConfig = config }
                quickNear = false
                fullScreenCoded = false
                previousCustomConfig = nil
                recordVideo = previousRecordingPreference
                updateConfig { _ in saved }
            }
        }
    }
    @Published var config: LabProtocolConfig = LabProtocolConfig(
        subjectId: "SUBJ-001",
        glassesState: "裸眼",
        lightingCondition: "室内自然光",
        clinicalNote: "",
        codingScheme: .mSequence,
        searchRadiusFraction: 0.80,
        chipDurationMs: 125,
        stimulusDiameterMm: 32.0,
        fixationDotDiameterMm: 2.8,
        nearDurationSec: 8,
        farDurationSec: 8,
        pursuitDurationSec: 0,
        includeNear: true,
        includeFar: false,
        includeCover: false,
        includePursuit: false,
        lightOffsetXMm: 0.0,
        lightOffsetYMm: 27.0,
        targetDistanceCm: 33.0,
        distanceToleranceCm: 3.0,
        autoStartWhenReady: false,
        reactionBufferMs: 500,
        stimulusLayout: .point
    )
    @Published var live: LabLiveState = LabLiveState(
        stage: .idle, stageIndex: 0, totalStages: 2, remainingSec: 0, stageProgress: 0,
        stageWaitingConfirm: false, farWaitingConfirm: false,
        stageBriefingTitle: "", stageBriefingBody: "",
        prompt: "保持正面平视，距离约 33 cm", warning: nil,
        faceDetected: false, distanceCm: 0, distanceOk: false, fps: 0,
        yawDeg: nil, pitchDeg: nil, rollDeg: nil, sourceWidth: 0, sourceHeight: 0,
        leftIrisCenter: nil, rightIrisCenter: nil, leftIrisDiameterPx: 0, rightIrisDiameterPx: 0,
        leftVisibilityContrast: nil, rightVisibilityContrast: nil,
        leftCandidates: [], rightCandidates: [],
        stimulusIntensity: 1, stimulusCode: 1, pursuitTargetX: 0.5, pursuitTargetY: 0.5,
        coverStepIndex: 0, coverStepTotal: 4, coverInstruction: "", coverHolding: false,
        capturedFrames: 0, validFrames: 0, searchRadiusFraction: 0.80,
        targetDistanceCm: 33.0, readyHoldProgress: 0, autoStartArmed: false, recoveringDistance: false,
        inReactionBuffer: false, retryAvailable: false, screenPatternMask: 0, alignmentGuide: nil, countdownSec: 0
    )
    @Published var showPreviewOverlay = true
    @Published var recordVideo = true
    @Published var cameraAuthorized = false
    @Published var cameraError: String?
    @Published var analyzing = false
    private var interruptedDuringAnalysis = false
    @Published var renderingVideo = false
    @Published var archiveStatus: LabCaptureStatus?
    @Published private(set) var quickNear = false
    /// 全屏编码映光为科研专用入口，默认仍是局部白点布局。
    @Published private(set) var fullScreenCoded = false
    /// 按独立显示时钟在中灰缓冲中点请求锁曝。
    private var fullScreenLockAtMs: Int64?
    @Published var fixedDual = true
    @Published private(set) var captureDual = true
    @Published private(set) var historyLoading = false
    private var pilotMask: Int32 {
        let key = config.subjectId.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        return history.reduce(Int32(0)) { bits, entry in
            entry.report.config.subjectId == key ? bits | entry.report.pilotBit : bits
        }
    }
    var pilot: LabPilotStep? {
        quickNear ? LabPilot.shared.next(subjectId: config.subjectId, mask: pilotMask) : nil
    }
    var invalidPilot: Bool { quickNear && LabPilot.shared.invalidId(subjectId: config.subjectId) }
    var pilotReady: Bool {
        guard !invalidPilot, !config.subjectId.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return false }
        guard let step = pilot else { return true }
        return !historyLoading && step.ready(glasses: config.glassesState)
    }
    private var quickConfig: LabProtocolConfig?
    private var eyeJournal: LabEyeJournal?
    private var guidedRecorder: StrabismusLabVideoRecorder?
    private var pendingRenders = Set<String>()
    @Published var videoRenderProgress: Double = 0.0
    @Published var annotatedVideoURL: URL?
    @Published var originalVideoURL: URL?
    @Published var photoSaveBanner: String?
    @Published var activeReport: LabSessionReport?
    @Published var history: [StoredSession] = []
    @Published var renderedIntensity: Float = 1.0
    private var lastPresentedCode = 1.0
    @Published var lowerCoverLamp = false

    // MARK: - 快捷数据集采集状态（受试者 ID / 25cm·33cm / 裸眼·戴镜 / 可选三棱镜诱导真值）
    @Published var internalMode: InternalMode = .adaptive
    @Published var benchAdaptive = false
    @Published private(set) var retakeSuggestion: String?
    private var rangeGate = CaptureRange()
    private var trace = CaptureTrace()
    private var softRange: Bool { !datasetBenchtopModeEnabled && !datasetRulerModeEnabled }
    var wantsAdaptive: Bool { datasetBenchtopModeEnabled ? benchSpatial && benchAdaptive : internalMode == .adaptive }
    @Published var benchSpatial = false
    @Published var spatialSettings = SpatialSettings()
    @Published var benchSpatialSettings = SpatialSettings()
    @Published private(set) var activePlan: SpatialPlan?
    @Published var displayWidthMm: Double = UserDefaults.standard.double(forKey: "lab.activeWidthMm") {
        didSet { UserDefaults.standard.set(displayWidthMm, forKey: "lab.activeWidthMm") }
    }
    var usesSpatial: Bool { datasetBenchtopModeEnabled ? benchSpatial : internalMode == .spatial || internalMode == .adaptive }
    var spatialChoice: SpatialSettings {
        get { datasetBenchtopModeEnabled ? benchSpatialSettings : spatialSettings }
        set {
            if datasetBenchtopModeEnabled { benchSpatialSettings = newValue }
            else { spatialSettings = newValue }
        }
    }

    // 仅在设置页和开始时求解。录制期间使用同一份快照，避免每次相机回调重算。
    func makeSpatialPlan(offset: Int = 0) -> SpatialPlan? {
        let window = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
            .flatMap { $0.windows }.first(where: { $0.isKeyWindow })
        let bounds = window?.bounds ?? UIScreen.main.bounds
        let inset = window?.safeAreaInsets ?? .zero
        let width = Double(bounds.width - inset.left - inset.right)
        let height = Double(bounds.height - inset.top - inset.bottom)
        let measured = displayWidthMm > 0
        let choice = spatialChoice.resolved(adaptive: wantsAdaptive)
        var plan = SpatialPlan.make(settings: choice, width: width, height: height,
                                scale: measured ? width / displayWidthMm : Self.datasetPtPerMm,
                                cameraX: config.lightOffsetXMm, offset: wantsAdaptive ? 0 : offset,
                                p0: DatasetDualPositionMode.perOnChipSlotMap,
                                hasProbe: !datasetBenchtopModeEnabled && !wantsAdaptive, measuredWidth: measured)
        if wantsAdaptive { plan?.selectionMethod = "ADAPTIVE_24_V1" }
        return plan
    }

    private var probeSlots: [Int] { activePlan?.probeSlots ?? ProbeSchedule.slots }
    private var probeStepMs: Int64 { activePlan == nil ? ProbeSchedule.stepMs : 125 }

    @Published var internalLamp: InternalLamp = .lower
    @Published var internalLighting: InternalLighting = .room
    @Published var reflectionSite: ReflectionSite = .unknown
    @Published private(set) var trial: InternalTrial?
    @Published var archiveWarning: String?
    @Published var datasetSubjectId: String = "SUBJ-001"
    @Published var datasetTargetDistance: DatasetTargetDistance = .cm33
    @Published var datasetGlasses: DatasetGlassesOption = .bare
    @Published var datasetPrismEye: DatasetPrismEye = .none
    @Published var datasetPrismBase: DatasetPrismBase = .bi
    @Published var datasetPrismPowerPd: Int = 20
    @Published var datasetDiplopiaSaveError: String? = nil
    @Published var datasetDualPositionMode: DatasetDualPositionMode = .symVertical
    @Published var datasetActiveLightSlot: Int = 0
    /// 中央高抓力动态固视方向索引（0=上, 1=右, 2=下, 3=左；每 500 ms 异步变换并交替红/绿等灰色，零映光残留）。
    @Published var datasetFixationCueIndex: Int = 0
    @Published var datasetPhase: DatasetCapturePhase = .arming

    // MARK: - 横置标尺纸条偏心注视采集（1.0 cm 纸条贴于屏幕正面中央虚线带，33 cm 标准 9 档连拍）
    @Published var datasetRulerModeEnabled: Bool = false
    @Published var datasetRulerTarget: DatasetRulerTarget = .center0
    @Published var datasetRulerCompletedTargets: Set<DatasetRulerTarget> = []
    @Published var datasetRulerTapeConfirmed: Bool = false
    let datasetDistanceSource = "RGB_IRIS"
    @Published var datasetLiveYawDeg: Float? = nil

    // MARK: - 台架独立实验模式（v1.1.0：固定单灯/双灯多方向/Phase 47/无编码常亮/无脸模型眼）
    @Published var datasetBenchtopModeEnabled: Bool = false
    @Published var benchtopLayout: BenchtopLightLayout = .dualVertical
    @Published var benchtopSchedule: BenchtopCodingSchedule = .phase0
    @Published var benchtopAperture: BenchtopAperturePreset = .d32_b40
    @Published var benchtopEqualFluxToD24: Bool = false
    @Published var benchtopTargetType: BenchtopTargetType = .phantomBinocular
    @Published var benchtopStressStratum: BenchtopStressStratum = .s0Clean
    @Published var benchtopMechanicalAngleDeg: Int = 0
    @Published var benchtopRepeatIndex: Int = 1
    @Published var benchtopAllowNoFace: Bool = true
    @Published var benchtopShowFixationReticle: Bool = false
    @Published var benchtopCountdownRemainingSec: Int? = nil
    @Published var benchtopRemainingSec: Int = 8
    @Published var benchtopStageProgress: Double = 0.0
    @Published var benchtopLiveFps: Float = 0.0
    @Published var benchtopLiveExposureSec: Double? = nil
    @Published var benchtopLiveFaceDetected: Bool = false
    @Published var benchtopRecordedFrameCount: Int = 0

    static let datasetPtPerMm: Double = 6.05
    static let datasetRulerStripWidthMm: Double = 10.0
    static let datasetDualPositionTargetDeltaXMm: Double = 39.0
    static let datasetFixationCueIntervalMs: Int64 = 500
    static let benchtopFixationCenterYMm: Double = 47.0
    static let benchtopDurationMs: Int64 = 8000

    var datasetDualPositionEnabled: Bool {
        datasetDualPositionMode.isEnabled
    }

    /// 按工作距离规范化静态白点直径（等张角原则：25 cm → 22 mm，33 cm → 32 mm）。
    static func recommendedStimulusDiameterMm(forDistanceCm cm: Float) -> Double {
        cm >= 30.0 ? 32.0 : 22.0
    }

    /// 顶部贴近前摄布局下，白点直径对应的标准垂直离轴 Δy（22 mm → 22 mm，32 mm → 27 mm）。
    static func recommendedLightOffsetYMm(forDiameterMm diam: Double) -> Double {
        min(40.0, max(8.0, (22.0 + (diam - 22.0) * 0.5).rounded()))
    }

    var datasetStimulusDiameterMm: Double {
        if usesSpatial { return spatialChoice.resolved(adaptive: wantsAdaptive).diameter }
        if datasetBenchtopModeEnabled {
            return benchtopAperture.diameterMm
        }
        if datasetDualPositionMode == .symHorizontal {
            return datasetTargetDistance == .cm33 ? 24.0 : 22.0
        }
        return Self.recommendedStimulusDiameterMm(forDistanceCm: datasetTargetDistance.cm)
    }

    /// 纯函数计算台架模式等光量线性增益与 sRGB 峰值白电平（便于单测与离线核对，零相机副作用）。
    nonisolated static func computeBenchtopEqualFlux(
        diameterMm: Double,
        equalFluxToD24: Bool
    ) -> (linearGain: Double, peakWhite: Double) {
        guard equalFluxToD24, diameterMm > 24.1 else { return (1.0, 1.0) }
        let ratio = 24.0 / diameterMm
        let gain = ratio * ratio
        return (gain, pow(gain, 1.0 / 2.2))
    }

    /// 台架模式等光量线性增益：开启 `benchtopEqualFluxToD24` 且使用 Ø32 mm 时将辐射光通量线性匹配至 Ø24 mm（(24/32)^2 = 0.5625）。
    var benchtopEqualFluxLinearGain: Double {
        Self.computeBenchtopEqualFlux(diameterMm: benchtopAperture.diameterMm, equalFluxToD24: benchtopEqualFluxToD24).linearGain
    }

    /// 台架模式实际 sRGB 峰值白电平（按 gamma=2.2 映射线性光通量增益，确保 Ø32 与 Ø24 总光量严格一致）。
    var benchtopRenderedPeakWhite: Double {
        if usesSpatial { return 1 }
        return Self.computeBenchtopEqualFlux(diameterMm: benchtopAperture.diameterMm, equalFluxToD24: benchtopEqualFluxToD24).peakWhite
    }

    /// 纯函数计算台架模式独立三坐标系几何（非镜像相机物理坐标系，单位 mm）：
    /// - 固视点固定锚定在屏幕独立中心 `(cameraOffsetXMm, 47.0 mm)`，不与任何单灯或双灯位置耦合；
    /// - `Ø24 / 39 mm` 在竖屏 393 pt 宽下沿 H / V / +45° / -45° 均可无裁切达到严格同径等基线。
    nonisolated static func computeBenchtopGeometry(
        layout: BenchtopLightLayout,
        aperture: BenchtopAperturePreset,
        cameraOffsetXMm: Double,
        screenWidthPt: CGFloat
    ) -> DualPositionGeometry {
        let fixX = cameraOffsetXMm
        let fixY = benchtopFixationCenterYMm
        let diam = aperture.diameterMm
        let halfB = aperture.baselineMm * 0.5
        let dotRadiusPt = CGFloat(diam * datasetPtPerMm) * 0.5
        let maxHalfX = Double(max(0.0, screenWidthPt * 0.5 - dotRadiusPt - 4.0)) / datasetPtPerMm

        switch layout {
        case .fixedCenter:
            return DualPositionGeometry(
                pos1X: fixX, pos1Y: fixY,
                pos2X: fixX, pos2Y: fixY,
                fixX: fixX, fixY: fixY,
                deltaX: 0.0, deltaY: 0.0
            )
        case .fixedUpper:
            let y = fixY - halfB
            return DualPositionGeometry(
                pos1X: fixX, pos1Y: y,
                pos2X: fixX, pos2Y: y,
                fixX: fixX, fixY: fixY,
                deltaX: 0.0, deltaY: 0.0
            )
        case .fixedLower:
            let y = fixY + halfB
            return DualPositionGeometry(
                pos1X: fixX, pos1Y: y,
                pos2X: fixX, pos2Y: y,
                fixX: fixX, fixY: fixY,
                deltaX: 0.0, deltaY: 0.0
            )
        case .dualVertical:
            let y1 = fixY - halfB
            let y2 = fixY + halfB
            return DualPositionGeometry(
                pos1X: fixX, pos1Y: y1,
                pos2X: fixX, pos2Y: y2,
                fixX: fixX, fixY: fixY,
                deltaX: 0.0, deltaY: y2 - y1
            )
        case .dualHorizontal:
            let hx = min(halfB, maxHalfX)
            let x1 = fixX + hx // 屏幕左侧（相机 +x 方向）
            let x2 = fixX - hx // 屏幕右侧（相机 -x 方向）
            return DualPositionGeometry(
                pos1X: x1, pos1Y: fixY,
                pos2X: x2, pos2Y: fixY,
                fixX: fixX, fixY: fixY,
                deltaX: x2 - x1, deltaY: 0.0
            )
        case .dualDiagPos45:
            let comp = halfB * 0.7071067811865476
            let dx = min(comp, maxHalfX)
            let dy = comp
            // 屏幕左上 -> 屏幕右下
            let x1 = fixX + dx
            let y1 = fixY - dy
            let x2 = fixX - dx
            let y2 = fixY + dy
            return DualPositionGeometry(
                pos1X: x1, pos1Y: y1,
                pos2X: x2, pos2Y: y2,
                fixX: fixX, fixY: fixY,
                deltaX: x2 - x1, deltaY: y2 - y1
            )
        case .dualDiagNeg45:
            let comp = halfB * 0.7071067811865476
            let dx = min(comp, maxHalfX)
            let dy = comp
            // 屏幕右上 -> 屏幕左下
            let x1 = fixX - dx
            let y1 = fixY - dy
            let x2 = fixX + dx
            let y2 = fixY + dy
            return DualPositionGeometry(
                pos1X: x1, pos1Y: y1,
                pos2X: x2, pos2Y: y2,
                fixX: fixX, fixY: fixY,
                deltaX: x2 - x1, deltaY: y2 - y1
            )
        }
    }

    func benchtopGeometry(screenWidthPt: CGFloat? = nil) -> DualPositionGeometry {
        Self.computeBenchtopGeometry(
            layout: benchtopLayout,
            aperture: benchtopAperture,
            cameraOffsetXMm: config.lightOffsetXMm,
            screenWidthPt: screenWidthPt ?? UIScreen.main.bounds.width
        )
    }

    var datasetLightOffsetYMm: Double {
        Self.recommendedLightOffsetYMm(forDiameterMm: datasetStimulusDiameterMm)
    }

    /// 计算水平对称双位置在当前屏宽下不裁切的最大安全半偏移量（mm）。
    func datasetHorizontalHalfShiftMm(screenWidthPt: CGFloat? = nil) -> Double {
        let widthPt = screenWidthPt ?? UIScreen.main.bounds.width
        let desiredHalf = Self.datasetDualPositionTargetDeltaXMm * 0.5
        let dotRadiusPt = CGFloat(datasetStimulusDiameterMm * Self.datasetPtPerMm) * 0.5
        let maxHalfPt = max(0.0, widthPt * 0.5 - dotRadiusPt - 4.0)
        return min(desiredHalf, Double(maxHalfPt) / Self.datasetPtPerMm)
    }

    struct DualPositionGeometry {
        let pos1X: Double
        let pos1Y: Double
        let pos2X: Double
        let pos2Y: Double
        let fixX: Double
        let fixY: Double
        let deltaX: Double
        let deltaY: Double
    }

    /// 统一在非镜像相机物理坐标系（+x 指向相机右侧即屏幕左侧，+y 指向屏幕下方，单位 mm）返回双光源与固视锚点坐标。
    func datasetDualPositionGeometry(screenWidthPt: CGFloat? = nil) -> DualPositionGeometry {
        let baseX = config.lightOffsetXMm
        let baseY = usesSpatial ? 27.0 : datasetLightOffsetYMm
        switch datasetDualPositionMode {
        case .off:
            return DualPositionGeometry(
                pos1X: baseX, pos1Y: baseY,
                pos2X: baseX, pos2Y: baseY,
                fixX: baseX, fixY: baseY,
                deltaX: 0.0, deltaY: 0.0
            )
        case .symVertical:
            let dy = Self.datasetDualPositionDeltaYMm
            return DualPositionGeometry(
                pos1X: baseX, pos1Y: baseY,
                pos2X: baseX, pos2Y: baseY + dy,
                fixX: baseX, fixY: baseY + dy * 0.5,
                deltaX: 0.0, deltaY: dy
            )
        case .symHorizontal:
            let halfX = datasetHorizontalHalfShiftMm(screenWidthPt: screenWidthPt)
            // L1 在屏幕左侧（UI offset -halfX -> 相机 +x 增大）；L2 在屏幕右侧（UI offset +halfX -> 相机 +x 减小）
            let p1x = baseX + halfX
            let p2x = baseX - halfX
            return DualPositionGeometry(
                pos1X: p1x, pos1Y: baseY,
                pos2X: p2x, pos2Y: baseY,
                fixX: baseX, fixY: baseY,
                deltaX: p2x - p1x, deltaY: 0.0
            )
        }
    }

    func resolveDatasetLightSlot(elapsedMs: Int64, intensity: Float) -> Int {
        if let plan = activePlan { return plan.slot(at: elapsedMs) }
        guard intensity > 0.5 else { return 0 }
        if let lamp = trial?.lamp, lamp != .alternating { return lamp == .upper ? 1 : 2 }
        let chip = Int(max(0, elapsedMs) / Self.datasetChipDurationMs)
        let s = datasetDualPositionMode.activeSlot(forChip: chip)
        if s != 0 { return s }
        // 极端码元边界浮点舍入兜底：向相邻码元回查最近的 ON 槽位，确保亮帧绝不丢槽位
        let prev = datasetDualPositionMode.activeSlot(forChip: max(0, chip - 1))
        if prev != 0 { return prev }
        let next = datasetDualPositionMode.activeSlot(forChip: chip + 1)
        return next != 0 ? next : 1
    }

    var datasetPrismActive: Bool {
        datasetPrismEye != .none && datasetPrismPowerPd > 0
    }

    var datasetPrismSummaryTag: String? {
        guard datasetPrismActive else { return nil }
        return "\(datasetPrismEye.shortCode)·\(datasetPrismBase.rawValue)·\(datasetPrismPowerPd)Δ"
    }
    @Published var datasetLiveDistanceCm: Float? = nil
    @Published var datasetDistanceInRange: Bool = false
    @Published var datasetHoldProgress: Double = 0.0
    @Published var datasetHint: String = "请将双眼对准前置镜头"
    @Published var datasetRestartCount: Int = 0
    @Published var datasetLastAbortReason: String? = nil
    @Published var datasetCompletedSample: StoredDatasetSample? = nil
    @Published var datasetSamples: [StoredDatasetSample] = []
    @Published private(set) var interruptedDirectories: [URL] = []
    var hasDatasetFiles: Bool { !datasetSamples.isEmpty || !interruptedDirectories.isEmpty }
    @Published var datasetExportingZip: Bool = false
    @Published var datasetExportError: String? = nil

    static let datasetDurationSec: Int32 = 8
    static let datasetChipDurationMs: Int64 = 125
    static let datasetDistanceToleranceCm: Float = 2.0
    static let datasetDualPositionDeltaYMm: Double = 40.0
    static let datasetDualPositionSwitchMs: Int64 = 4000

    let camera = StrabismusLabCamera()
    let feedback = StrabismusLabFeedback()
    private let videoRecorder = StrabismusLabVideoRecorder()
    private let engine: StrabismusLabEngine
    private var savedBrightness: CGFloat?
    private var activeSessionDir: URL?

    // 快捷数据集内部运行时上下文
    private var datasetSupervisor = DatasetDistanceSupervisor(targetCm: 33.0, toleranceCm: 2.0)
    private var datasetActiveSampleId: String = ""
    private var datasetActiveSampleDir: URL?
    private var datasetDistanceSamples: [Double] = []
    private var datasetYawSamples: [Double] = []
    private var datasetLastIntrinsics: LabCameraIntrinsics?
    private var datasetLastIntrinsicsSource: String = "UNKNOWN"
    private var datasetLastSourceSize: (Int, Int) = (0, 0)
    private var internalSubject = "SUBJ-001"
    private var benchSubject = "PHANTOM-01"
    private var internalGlasses: DatasetGlassesOption = .bare
    private var internalDistance: DatasetTargetDistance = .cm33
    private var prompter = DistancePrompter()
    private let probeRecorder = StrabismusLabVideoRecorder(filePrefix: "probe_")
    private var probeStartMs: Int64 = 0
    private var probeFrameIndex: Int32 = 0
    private var probeEvents: [ProbeDisplayEvent] = []
    private var probeSavedFrames = 0
    private var datasetRecordingStartMs: Int64 = 0
    private var datasetFixationCueStep: Int = -1
    private var datasetCapturedGeometry: DualPositionGeometry? = nil
    private var datasetRefreshGeneration: Int = 0
    private var historyRefreshGeneration: Int = 0
    private let hardwareModelId: String
    private let platformDescription: String

    // 台架独立实验模式内部运行时状态（不耦合 KMP Phase 0 引擎与人脸门控）
    private struct BenchtopDisplayEventRecord: Encodable {
        var stage = "BENCHTOP_CAPTURE"
        let hostTimeSec: Double
        let callbackHostTimeSec: Double
        let intensity: Double
        let code: Double
        let chip: Int
        let elapsedSec: Double
        let screenBrightness: Double
        let activeLightSlot: Int
        let activeLightOffsetXMm: Double?
        let activeLightOffsetYMm: Double?
    }
    private var benchtopFrameCounter: Int32 = 0
    private var benchtopFaceDetectedFrames: Int = 0
    private var benchtopDisplayEvents: [BenchtopDisplayEventRecord] = []
    private var benchtopActiveSlotMap: [Int] = []
    private var benchtopRecordingStartMs: Int64 = 0
    private var benchtopCountdownTask: Task<Void, Never>? = nil

    // 语音与音效状态跃迁追踪（防重复播报）
    private var lastAnnouncedStage: LabStage = .idle
    private var lastWaitingConfirm = false
    private var lastRemainingSec: Int32 = -1
    private var lastCoverHolding = false
    private var lastCoverStepIndex: Int32 = -1
    private var lastWarningSpokenMs: Int64 = 0

    init() {
        let model = Self.hardwareModelIdentifier()
        let ver = UIDevice.current.systemVersion
        self.hardwareModelId = model
        self.platformDescription = "iOS \(ver)"
        self.engine = StrabismusLabEngine(platformName: self.platformDescription, deviceModel: model)
        self.config = copyConfig(self.config, includePursuit: false, lightOffsetXMm: Self.defaultLightOffsetXMm(for: model))
        self.engine.updatePreviewConfig(newConfig: self.config)
        let shortVer = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "0.9.5"
        let buildNum = Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "0"
        self.engine.configureAuditContext(
            appVersion: "\(shortVer) (\(buildNum))",
            gitCommit: (Bundle.main.object(forInfoDictionaryKey: "LabGitCommit") as? String)
                .flatMap { $0.count == 40 ? $0 : nil } ?? "ios-bundle",
            clockDomain: "ProcessInfo.systemUptime",
            displayClockDomain: "ProcessInfo.systemUptime"
        )
        self.camera.onFrame = { [weak self] frame, intrinsics, nowMs, captureMeta, pixelBuffer in
            Task { @MainActor in
                await self?.handleCameraFrame(
                    frame,
                    intrinsics: intrinsics,
                    nowMs: nowMs,
                    captureMeta: captureMeta,
                    pixelBuffer: pixelBuffer
                )
            }
        }
        self.camera.onError = { [weak self] msg in
            Task { @MainActor in self?.cameraError = msg }
        }
        refreshHistory()
        refreshDatasetSamples()
        cameraAuthorized = AVCaptureDevice.authorizationStatus(for: .video) == .authorized
    }

    func checkPermission() {
        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .authorized:
            cameraAuthorized = true
            cameraError = nil
            camera.start(searchRadius: config.searchRadiusFraction)
        case .notDetermined:
            AVCaptureDevice.requestAccess(for: .video) { [weak self] granted in
                Task { @MainActor in
                    self?.cameraAuthorized = granted
                    if let self, granted, self.destination.needsCamera {
                        self.camera.start(searchRadius: self.config.searchRadiusFraction)
                    }
                }
            }
        default:
            cameraAuthorized = false
        }
    }

    func updateConfig(_ mutator: (LabProtocolConfig) -> LabProtocolConfig) {
        config = copyConfig(mutator(config), includePursuit: false)
        engine.updatePreviewConfig(newConfig: config)
        camera.setSearchRadius(config.searchRadiusFraction)
        live = engine.live.value as! LabLiveState
    }

    func setTargetDistance(_ distanceCm: Float) {
        let diam = Self.recommendedStimulusDiameterMm(forDistanceCm: distanceCm)
        let offsetY = Self.recommendedLightOffsetYMm(forDiameterMm: diam)
        updateConfig { cfg in
            copyConfig(cfg, stimulusDiameterMm: diam, lightOffsetYMm: offsetY, targetDistanceCm: distanceCm)
        }
    }

    func startCapture() {
        guard pilotReady else { return }
        let pilotStep = pilot
        captureDual = pilotStep?.dual ?? fixedDual
        let runConfig = copyConfig(config, includeCover: pilotStep == nil && config.includeCover, includePursuit: false)
        config = runConfig
        guard !runConfig.activeStages.isEmpty else { return }
        feedback.activateSession()
        if !fullScreenCoded {
            savedBrightness = UIScreen.main.brightness
            UIScreen.main.brightness = 1.0
        }
        UIApplication.shared.isIdleTimerDisabled = true
        resetFeedbackTrackers()

        let sessionId: String
        if fullScreenCoded {
            sessionId = engine.startFullScreenCodedSession(newConfig: runConfig, nowMs: uptimeMs())
        } else if quickNear {
            sessionId = engine.startFixedNearSession(newConfig: runConfig, nowMs: uptimeMs(), dual: captureDual, pilotMask: pilotMask)
        } else {
            sessionId = engine.startResearchSession(newConfig: runConfig, nowMs: uptimeMs())
        }
        interruptedDuringAnalysis = false
        archiveStatus = nil
        renderingVideo = false
        renderedIntensity = fullScreenCoded ? 0.5 : 1
        fullScreenLockAtMs = nil
        lowerCoverLamp = false
        let dir = sessionsRoot().appendingPathComponent(sanitize(sessionId), isDirectory: true)
        activeSessionDir = dir
        annotatedVideoURL = nil
        originalVideoURL = nil
        photoSaveBanner = nil
        if recordVideo {
            // 旧会话可以继续合成，下一条从独立录像队列开始。
            let recorder = StrabismusLabVideoRecorder()
            guidedRecorder = recorder
            if runConfig.codingScheme.usesTemporalCode {
                eyeJournal = LabEyeJournal(directory: dir)
            }
            // 两种看近实验均保留同规格视频，眼区灰度日志独立写入。
            recorder.startSession(sessionId: sessionId, directory: dir, fixedNear: quickNear || fullScreenCoded,
                                  fullScreen: fullScreenCoded)
        }
        let nextLive = engine.live.value as! LabLiveState
        live = nextLive
        destination = .capture
        announceTransition(nextLive, nowMs: uptimeMs())
    }

    /// 由台架画布的 CADisplayLink 驱动。同一回调返回掩码并留痕，禁止把漏掉的槽补记为已显示。
    func onScreenRefresh() -> Int32 {
        guard fullScreenCoded, destination == .capture, !analyzing else { return 0 }
        let now = uptimeMs()
        let pair = engine.recordDisplayTick(hostTimeMs: now, screenBrightness: Double(UIScreen.main.brightness))
        if live.stageWaitingConfirm {
            let next = engine.live.value as! LabLiveState
            if next !== live { live = next }
            guard !next.stageWaitingConfirm else { return 0 }
            handleStageStarted(next, nowMs: now)
        }
        if let deadline = fullScreenLockAtMs, now >= deadline {
            fullScreenLockAtMs = nil
            camera.setExposureLocked(true)
        }
        let intensity = pair.first?.floatValue ?? 0
        if intensity != renderedIntensity { renderedIntensity = intensity }
        lastPresentedCode = pair.second?.doubleValue ?? 0
        return engine.activeScreenPatternMask
    }

    func onDisplayTick() {
        if destination == .datasetCapture && datasetPhase == .probing {
            recordProbeDisplayTick(nowMs: uptimeMs())
            return
        }
        guard (destination == .capture && !fullScreenCoded && !live.stageWaitingConfirm && !analyzing) ||
            (destination == .datasetCapture && datasetPhase == .recording) else { return }
        let now = uptimeMs()
        if destination == .datasetCapture && datasetBenchtopModeEnabled && datasetPhase == .recording {
            recordBenchtopDisplayTick(nowMs: now)
            return
        }
        if destination == .datasetCapture, trial != nil, now - datasetRecordingStartMs >= Int64(Self.datasetDurationSec) * 1000 {
            // 等末帧入队时保持灭灯，不能卷回第 65 格点亮首灯。
            renderedIntensity = 0
            datasetActiveLightSlot = 0
            return
        }
        let pair = engine.recordDisplayTick(hostTimeMs: now, screenBrightness: Double(UIScreen.main.brightness))
        let intensity = pair.first?.floatValue ?? 1.0
        lastPresentedCode = pair.second?.doubleValue ?? 1.0
        let lower = (live.stage == .coverTest && (pair.second?.doubleValue ?? 1) < 0) ||
            (destination == .capture && quickNear && live.stage == .nearFixation && engine.activeFixedSlot == 2)
        if lower != lowerCoverLamp { lowerCoverLamp = lower }
        renderedIntensity = intensity
        if destination == .datasetCapture && datasetPhase == .recording {
            let elapsedMs = max(0, now - datasetRecordingStartMs)
            updateAdaptiveLights(elapsedMs)
            datasetActiveLightSlot = resolveDatasetLightSlot(elapsedMs: elapsedMs, intensity: intensity)
            if let plan = activePlan {
                let slot = datasetActiveLightSlot
                let light = plan.light(slot)
                let host = Double(now) / 1000
                renderedIntensity = slot > 0 ? 1 : 0
                benchtopDisplayEvents.append(BenchtopDisplayEventRecord(
                    stage: "NEAR_FIXATION", hostTimeSec: host, callbackHostTimeSec: host,
                    intensity: Double(renderedIntensity), code: slot > 0 ? 1 : -1,
                    chip: Int(elapsedMs / Self.datasetChipDurationMs), elapsedSec: Double(elapsedMs) / 1000,
                    screenBrightness: Double(UIScreen.main.brightness), activeLightSlot: slot,
                    activeLightOffsetXMm: light?.xMm, activeLightOffsetYMm: light?.yMm))
            }
            if datasetDualPositionMode.isEnabled {
                let step = Int(elapsedMs / Self.datasetFixationCueIntervalMs)
                if step != datasetFixationCueStep {
                    datasetFixationCueStep = step
                    datasetFixationCueIndex = trial == nil ? nextDistinctFixationCue(excluding: datasetFixationCueIndex) : step % 4
                }
            }
        }
    }

    private func nextDistinctFixationCue(excluding current: Int) -> Int {
        var candidate = Int.random(in: 0..<4)
        if candidate == current {
            candidate = (current + 1) % 4
        }
        return candidate
    }

    func replayGuidance() {
        guard !fullScreenCoded || (live.stageWaitingConfirm && live.countdownSec == 0) else { return }
        feedback.tap()
        let message = live.stageBriefingBody.isEmpty ? live.prompt : live.stageBriefingBody
        engine.noteGuidanceReplay(nowMs: uptimeMs(), message: message)
        feedback.speak(message, interrupt: true)
    }

    func confirmStageReady() {
        guard destination == .capture, live.stageWaitingConfirm, !analyzing else { return }
        let now = uptimeMs()
        engine.confirmStageReady(nowMs: now)
        let nextLive = engine.live.value as! LabLiveState
        live = nextLive
        if fullScreenCoded && nextLive.countdownSec > 0 { feedback.stopSpeech() }
        if !nextLive.stageWaitingConfirm { handleStageStarted(nextLive, nowMs: now) }
    }

    /// 全屏模式先让相机适应没有提示卡片的中灰画面，在 500 ms 缓冲中点请求锁曝。
    private func handleStageStarted(_ state: LabLiveState, nowMs: Int64) {
        lastWaitingConfirm = false
        lastRemainingSec = -1
        lastCoverHolding = false
        lastCoverStepIndex = -1
        if fullScreenCoded {
            // 缓冲期也保持静默，避免语音和触觉初始化挤占相机回调。
            fullScreenLockAtMs = engine.screenBufferStartMs + config.reactionBufferMs / 2
            return
        }
        feedback.play(.start)
        switch state.stage {
        case .nearFixation:
            camera.setExposureLocked(true)
            feedback.speak(config.codingScheme == .dark ? "保持正视" : "开始，继续看小蓝点", interrupt: true)
        case .farFixation:
            camera.setExposureLocked(true)
            feedback.speak("开始看远，盯住远处目标", interrupt: true)
        case .coverTest:
            camera.setExposureLocked(true)
            feedback.speak(state.coverInstruction.isEmpty ? "开始动态遮盖" : state.coverInstruction, interrupt: true)
            lastCoverStepIndex = state.coverStepIndex
        default:
            camera.setExposureLocked(false)
        }
    }

    func manualAdvanceCover() {
        guard destination == .capture && !analyzing else { return }
        feedback.play(.confirm)
        engine.manualAdvanceCover(nowMs: uptimeMs())
        let nextLive = engine.live.value as! LabLiveState
        live = nextLive
        if nextLive.stage == .completed {
            finishEarlyAndAnalyze()
        } else {
            announceTransition(nextLive, nowMs: uptimeMs())
        }
    }

    func skipStage() {
        guard destination == .capture && !analyzing else { return }
        feedback.tap()
        engine.skipCurrentStage(nowMs: uptimeMs())
        let nextLive = engine.live.value as! LabLiveState
        live = nextLive
        if nextLive.stage == .completed {
            finishEarlyAndAnalyze()
        } else {
            announceTransition(nextLive, nowMs: uptimeMs())
        }
    }

    func finishEarlyAndAnalyze() {
        guard destination == .capture, !analyzing else { return }
        if !fullScreenCoded { feedback.tap() }
        analyzing = true
        let report = engine.stopAndBuildReport(nowMs: uptimeMs())
        finishWithReport(report)
    }

    func interruptCapture() {
        guard destination == .capture else { return }
        if analyzing { interruptedDuringAnalysis = true; return }
        if live.capturedFrames == 0 && !(fullScreenCoded && !live.stageWaitingConfirm) {
            cancelCapture()
            return
        }
        analyzing = true
        if let report = engine.cancelAndBuildReport(nowMs: uptimeMs(), reason: "APP_BACKGROUND") {
            finishWithReport(report)
        } else {
            analyzing = false
            cancelCapture()
        }
    }

    func cancelCapture() {
        guard destination == .capture, !analyzing else { return }
        // 已产生帧的会话永远走封装流程，不能用清除临时文件来取消。
        if live.capturedFrames > 0 { finishEarlyAndAnalyze(); return }
        feedback.tap()
        feedback.deactivateSession()
        camera.setExposureLocked(false)
        restoreBrightness()
        _ = eyeJournal?.finish()
        eyeJournal = nil
        guidedRecorder?.cancelSession()
        guidedRecorder = nil
        engine.resetToIdle()
        live = engine.live.value as! LabLiveState
        destination = .home
    }

    func backToConsole() {
        feedback.tap()
        feedback.deactivateSession()
        camera.setExposureLocked(false)
        restoreBrightness()
        engine.resetToIdle()
        live = engine.live.value as! LabLiveState
        destination = .home
    }

    func openHistory() {
        feedback.tap()
        destination = .history
        refreshHistory()
    }

    // MARK: - 数据集采集。内部录制保留时间序列，标尺实验保留严格监督。

    func openInventory() {
        feedback.tap()
        datasetExportError = nil
        destination = .inventory
        refreshDatasetSamples()
    }

    private var previousCustomConfig: LabProtocolConfig?
    private var previousRecordingPreference = true
    private var clinicalConfig: LabProtocolConfig?

    func openQuickNear() {
        previousCustomConfig = config
        previousRecordingPreference = recordVideo
        quickNear = true
        fullScreenCoded = false
        feedback.tap()
        recordVideo = true
        let base = quickConfig ?? config
        updateConfig { _ in copyConfig(base,
            codingScheme: .mSequence, searchRadiusFraction: 0.80, chipDurationMs: 125,
            stimulusDiameterMm: 32, fixationDotDiameterMm: 2.8,
            includeNear: true, includeFar: false, includeCover: false, includePursuit: false,
            lightOffsetXMm: Self.defaultLightOffsetXMm(for: hardwareModelId), lightOffsetYMm: 47,
            targetDistanceCm: 33, distanceToleranceCm: 3, autoStartWhenReady: true, reactionBufferMs: 500) }
        destination = .clinical
    }

    /// 打开全屏编码映光科研入口。它只改变科研版当前会话，返回首页后恢复原协议。
    func openFullScreenCoded() {
        previousCustomConfig = config
        previousRecordingPreference = recordVideo
        quickNear = false
        fullScreenCoded = true
        feedback.tap()
        recordVideo = true
        updateConfig(Self.fullScreenConfig)
        destination = .clinical
    }

    nonisolated static func fullScreenConfig(_ base: LabProtocolConfig) -> LabProtocolConfig {
        copyConfig(base,
            codingScheme: .mSequence, searchRadiusFraction: 0.80, chipDurationMs: 125,
            includeNear: true, includeFar: false, includeCover: false, includePursuit: false,
            targetDistanceCm: 33, distanceToleranceCm: 3,
            autoStartWhenReady: false, reactionBufferMs: 500,
            stimulusLayout: .fullScreenCoded)
    }

    func openClinical() {
        quickNear = false
        previousCustomConfig = config
        previousRecordingPreference = recordVideo
        config = clinicalConfig ?? copyConfig(config, subjectId: "CLIN-001", glassesState: "裸眼",
            lightingCondition: "室内自然光", clinicalNote: "", fixationDotDiameterMm: 2.8,
            lightOffsetXMm: Self.defaultLightOffsetXMm(for: hardwareModelId))
        feedback.tap()
        setTargetDistance(33)
        recordVideo = true
        updateConfig { copyConfig($0, codingScheme: .mSequence, searchRadiusFraction: 0.80,
                                  chipDurationMs: 125, includeNear: true, includeFar: true,
                                  includeCover: false, distanceToleranceCm: 2,
                                  autoStartWhenReady: false, reactionBufferMs: 500) }
        destination = .clinical
    }

    func selectInternalMode(_ mode: InternalMode) {
        trial = nil
        internalMode = mode
        activePlan = nil
        datasetTargetDistance = .cm33
        setDatasetRulerMode(mode == .ruler)
        if mode.guided {
            datasetDualPositionMode = .symVertical
            datasetPrismEye = .none
            if mode == .paired && internalLamp == .alternating { internalLamp = .lower }
        }
    }

    func beginDatasetPlan() {
        guard destination == .datasetSetup, cameraAuthorized,
              !datasetSubjectId.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }
        trial = nil
        activePlan = nil
        if usesSpatial {
            datasetTargetDistance = .cm33
            let key = "lab.spatial.offset." + spatialChoice.layout.rawValue
            let defaults = UserDefaults.standard
            let offset = datasetBenchtopModeEnabled ? max(0, benchtopRepeatIndex - 1) : defaults.integer(forKey: key)
            guard let plan = makeSpatialPlan(offset: offset) else { return }
            activePlan = plan
            if !datasetBenchtopModeEnabled && !wantsAdaptive { defaults.set((offset + 1) % plan.lights.count, forKey: key) }
        }
        if !datasetBenchtopModeEnabled && internalMode.guided {
            datasetDualPositionMode = .symVertical
            datasetPrismEye = .none
            // 同距离、戴镜与灯位条件下，两组为一块随机平衡 AB / BA。重拍不重新分配。
            let key = "lab.pair.\(datasetTargetDistance.rawValue).\(datasetGlasses.rawValue).\(internalLamp.rawValue)"
            let prefs = UserDefaults.standard
            let pending = prefs.object(forKey: key) as? Bool
            let fixedFirst = pending ?? Bool.random()
            if internalMode == .paired {
                if pending == nil { prefs.set(!fixedFirst, forKey: key) }
                else { prefs.removeObject(forKey: key) }
            }
            trial = InternalTrial(mode: internalMode, lamp: internalLamp, fixedFirst: fixedFirst)
            trial?.spatialLabel = activePlan?.label
        }
        startDatasetArming()
    }

    func repeatTrial() {
        guard datasetPhase == .completed else { return }
        trial?.attempt += 1
        startDatasetArming()
    }

    func advanceTrial() {
        guard datasetPhase == .completed, trial?.hasNext == true, archiveWarning == nil else { return }
        trial?.advance()
        startDatasetArming()
    }

    func openDatasetSetup(bench: Bool = false) {
        trial = nil
        activePlan = nil
        if datasetBenchtopModeEnabled != bench {
            if bench {
                internalSubject = datasetSubjectId
                internalDistance = datasetTargetDistance
                internalGlasses = datasetGlasses
                datasetSubjectId = benchSubject
                datasetGlasses = .bare
                setDatasetBenchtopMode(true)
            } else {
                benchSubject = datasetSubjectId
                setDatasetBenchtopMode(false)
                datasetSubjectId = internalSubject
                datasetTargetDistance = internalDistance
                datasetGlasses = internalGlasses
                selectInternalMode(internalMode)
            }
        }
        feedback.tap()
        feedback.stopSpeech()
        camera.setExposureLocked(false)
        restoreBrightness()
        engine.resetToIdle()
        live = engine.live.value as! LabLiveState
        datasetExportError = nil
        // 先立即切页保证零卡顿响应，再在后台线程异步刷新样本清单
        destination = .datasetSetup
        refreshDatasetSamples()
    }

    func incrementDatasetSubjectId() {
        feedback.toggle()
        if !datasetBenchtopModeEnabled {
            reflectionSite = .unknown
            datasetRulerCompletedTargets.removeAll()
            datasetRulerTarget = .center0
        }
        let trimmed = datasetSubjectId.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else {
            datasetSubjectId = "SUBJ-001"
            return
        }
        if let range = trimmed.range(of: #"\d+$"#, options: .regularExpression),
           let num = Int(trimmed[range]) {
            let digits = trimmed.distance(from: range.lowerBound, to: range.upperBound)
            let prefix = String(trimmed[..<range.lowerBound])
            datasetSubjectId = prefix + String(format: "%0\(digits)d", num + 1)
        } else {
            datasetSubjectId = "\(trimmed)-001"
        }
    }

    func setDatasetRulerMode(_ enabled: Bool) {
        feedback.toggle()
        datasetBenchtopModeEnabled = false
        datasetRulerModeEnabled = enabled
        if enabled {
            datasetTargetDistance = .cm33
            datasetDualPositionMode = .symVertical
            datasetPrismEye = .none
            if datasetRulerCompletedTargets.contains(datasetRulerTarget),
               let next = nextPendingRulerTarget() {
                datasetRulerTarget = next
            }
        }
    }

    func setDatasetBenchtopMode(_ enabled: Bool) {
        feedback.toggle()
        datasetBenchtopModeEnabled = enabled
        if enabled {
            datasetRulerModeEnabled = false
            datasetTargetDistance = .cm33
            datasetPrismEye = .none
            if datasetSubjectId == "SUBJ-001" && benchtopTargetType.isPhantom {
                datasetSubjectId = "PHANTOM-01"
            }
        } else if datasetSubjectId == "PHANTOM-01" {
            datasetSubjectId = "SUBJ-001"
        }
    }

    func setBenchtopTargetType(_ target: BenchtopTargetType) {
        feedback.toggle()
        benchtopTargetType = target
        benchtopAllowNoFace = target.isPhantom
        benchtopShowFixationReticle = !target.isPhantom
        if target.isPhantom && datasetSubjectId.hasPrefix("SUBJ-") {
            datasetSubjectId = "PHANTOM-01"
        } else if !target.isPhantom && datasetSubjectId.hasPrefix("PHANTOM-") {
            datasetSubjectId = "SUBJ-001"
        }
    }

    func resetDatasetRulerProgress() {
        feedback.tap()
        datasetRulerCompletedTargets.removeAll()
        datasetRulerTarget = .center0
    }

    func nextPendingRulerTarget(after current: DatasetRulerTarget? = nil) -> DatasetRulerTarget? {
        let all = DatasetRulerTarget.allCases
        if let cur = current, let idx = all.firstIndex(of: cur) {
            let tail = Array(all[(idx + 1)...]) + Array(all[..<idx])
            return tail.first { !datasetRulerCompletedTargets.contains($0) }
        }
        return all.first { !datasetRulerCompletedTargets.contains($0) }
    }

    func openRulerTapeGuide() {
        guard cameraAuthorized, !datasetSubjectId.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }
        trial = nil
        feedback.activateSession()
        feedback.tap()
        datasetRulerModeEnabled = true
        datasetTargetDistance = .cm33
        datasetDualPositionMode = .symVertical
        datasetPrismEye = .none
        if savedBrightness == nil {
            savedBrightness = UIScreen.main.brightness
        }
        UIScreen.main.brightness = 1.0
        UIApplication.shared.isIdleTimerDisabled = true
        camera.setExposureLocked(false)
        datasetPhase = .tapeGuide
        destination = .datasetCapture
    }

    func confirmRulerTapeAndArm() {
        feedback.tap()
        datasetRulerTapeConfirmed = true
        startDatasetArming()
    }

    func advanceToNextRulerTargetAndArm() {
        if let next = nextPendingRulerTarget(after: datasetRulerTarget) {
            datasetRulerTarget = next
        }
        startDatasetArming()
    }

    func startDatasetArming() {
        guard cameraAuthorized else { return }
        if !datasetBenchtopModeEnabled && datasetRulerModeEnabled && !datasetRulerTapeConfirmed {
            openRulerTapeGuide()
            return
        }
        benchtopCountdownTask?.cancel()
        benchtopCountdownTask = nil
        benchtopCountdownRemainingSec = nil
        feedback.activateSession()
        feedback.tap()
        if savedBrightness == nil {
            savedBrightness = UIScreen.main.brightness
        }
        UIScreen.main.brightness = 1.0
        UIApplication.shared.isIdleTimerDisabled = true
        camera.setExposureLocked(false)
        engine.resetToIdle()
        live = engine.live.value as! LabLiveState

        trace = CaptureTrace()
        rangeGate = CaptureRange(target: datasetTargetDistance.cm)
        retakeSuggestion = nil
        if wantsAdaptive {
            guard let plan = makeSpatialPlan() else { finishDatasetAndReturnToSetup(); return }
            activePlan = plan
        }
        datasetSupervisor = DatasetDistanceSupervisor(
            targetCm: datasetTargetDistance.cm,
            toleranceCm: Self.datasetDistanceToleranceCm,
            armHoldMs: trial == nil ? 600 : 1800
        )
        datasetPhase = .arming
        datasetLiveDistanceCm = nil
        datasetDistanceInRange = false
        datasetHoldProgress = 0.0
        if datasetBenchtopModeEnabled {
            datasetHint = activePlan?.label ?? "台架就绪（\(benchtopLayout.shortLabel) · \(benchtopSchedule.shortLabel) · \(benchtopMechanicalAngleDeg)°）"
            benchtopRemainingSec = Int(Self.datasetDurationSec)
            benchtopStageProgress = 0.0
            benchtopRecordedFrameCount = 0
        } else {
            datasetHint = datasetRulerModeEnabled
                ? "注视 \(datasetRulerTarget.detailLabel) · 保持 \(datasetTargetDistance.rawValue)±2 cm"
                : "请保持在 \(datasetTargetDistance.rawValue)±2 cm，到位自动开始"
        }
        archiveWarning = nil
        prompter.reset(nowMs: uptimeMs())
        datasetRestartCount = 0
        datasetLastAbortReason = nil
        datasetDiplopiaSaveError = nil
        datasetActiveLightSlot = 0
        datasetCapturedGeometry = nil
        datasetCompletedSample = nil
        datasetDistanceSamples.removeAll(keepingCapacity: true)
        datasetYawSamples.removeAll(keepingCapacity: true)
        datasetActiveSampleId = ""
        datasetActiveSampleDir = nil
        datasetLastIntrinsics = nil
        datasetLastIntrinsicsSource = "UNKNOWN"
        lastRemainingSec = -1
        destination = .datasetCapture
        if datasetBenchtopModeEnabled {
            // 台架实验模式由操作员手动或 3 秒倒计时触发，不播报人脸对距语音
            return
        }
        if datasetRulerModeEnabled {
            feedback.speak("\(datasetRulerTarget.spokenPrompt)，保持 \(datasetTargetDistance.rawValue) 厘米", interrupt: true)
        } else {
            let cue = datasetDualPositionMode.isEnabled ? "看中央小箭头，不追白光" : "盯住白点中心"
            feedback.speak(trial == nil ? "\(cue)，手机距眼睛\(datasetTargetDistance.rawValue)厘米" : cue, interrupt: true)
        }
    }

    /// 台架模式：立即开始 8 秒实验录制（不阻塞于人脸检测）。
    func startBenchtopRecordingNow() {
        guard destination == .datasetCapture, datasetBenchtopModeEnabled, datasetPhase == .arming else { return }
        benchtopCountdownTask?.cancel()
        benchtopCountdownTask = nil
        benchtopCountdownRemainingSec = nil
        beginBenchtopRecording(nowMs: uptimeMs())
    }

    /// 台架模式：3 秒免手持倒计时后自动开录，便于操作员松手远离光学台架避免抖动。
    func startBenchtopCountdownAndRecord(seconds: Int = 3) {
        guard destination == .datasetCapture, datasetBenchtopModeEnabled, datasetPhase == .arming else { return }
        benchtopCountdownTask?.cancel()
        feedback.tap()
        benchtopCountdownTask = Task { @MainActor [weak self] in
            guard let self = self else { return }
            for sec in stride(from: seconds, through: 1, by: -1) {
                if Task.isCancelled { return }
                self.benchtopCountdownRemainingSec = sec
                self.feedback.play(.count)
                try? await Task.sleep(nanoseconds: 1_000_000_000)
            }
            if Task.isCancelled { return }
            self.benchtopCountdownRemainingSec = nil
            if self.destination == .datasetCapture && self.datasetBenchtopModeEnabled && self.datasetPhase == .arming {
                self.beginBenchtopRecording(nowMs: self.uptimeMs())
            }
        }
    }

    func cancelBenchtopCountdown() {
        benchtopCountdownTask?.cancel()
        benchtopCountdownTask = nil
        benchtopCountdownRemainingSec = nil
    }

    func stopBenchtopRecordingEarly() {
        guard destination == .datasetCapture, datasetBenchtopModeEnabled, datasetPhase == .recording else { return }
        if benchtopFrameCounter > 0 {
            finishBenchtopRecording(nowMs: uptimeMs())
        } else {
            cancelDatasetCapture()
        }
    }

    func finishDatasetAndReturnToSetup() {
        benchtopCountdownTask?.cancel()
        benchtopCountdownTask = nil
        benchtopCountdownRemainingSec = nil
        feedback.tap()
        feedback.deactivateSession()
        trial = nil
        camera.setExposureLocked(false)
        restoreBrightness()
        engine.resetToIdle()
        live = engine.live.value as! LabLiveState
        refreshDatasetSamples()
        destination = .datasetSetup
    }

    func cancelDatasetCapture() {
        guard datasetPhase != .saving, datasetPhase != .completed else { return }
        benchtopCountdownTask?.cancel()
        benchtopCountdownTask = nil
        benchtopCountdownRemainingSec = nil
        feedback.tap()
        feedback.deactivateSession()
        camera.setExposureLocked(false)
        restoreBrightness()
        closeIncompleteRecording(reason: "操作员退出")
        trial = nil
        engine.resetToIdle()
        live = engine.live.value as! LabLiveState
        datasetActiveSampleDir = nil
        datasetActiveSampleId = ""
        datasetActiveLightSlot = 0
        datasetCapturedGeometry = nil
        benchtopDisplayEvents.removeAll(keepingCapacity: true)
        datasetPhase = .arming
        refreshDatasetSamples()
        destination = .datasetSetup
    }

    func deleteDatasetSample(_ sampleId: String) {
        feedback.tap()
        let dir = datasetRoot().appendingPathComponent(sanitize(sampleId), isDirectory: true)
        try? FileManager.default.removeItem(at: dir)
        refreshDatasetSamples()
    }

    func refreshDatasetSamples() {
        datasetRefreshGeneration += 1
        let gen = datasetRefreshGeneration
        let root = datasetRoot()
        DispatchQueue.global(qos: .userInitiated).async {
            let fm = FileManager.default
            let dirs = (try? fm.contentsOfDirectory(at: root, includingPropertiesForKeys: [.isDirectoryKey])) ?? []
            let decoder = JSONDecoder()
            var items: [StoredDatasetSample] = []
            var interrupted: [URL] = []
            items.reserveCapacity(dirs.count)
            for dir in dirs {
                if fm.fileExists(atPath: dir.appendingPathComponent("interrupted_trial.json").path) {
                    interrupted.append(dir)
                    continue
                }
                let metaURL = dir.appendingPathComponent("dataset_meta.json")
                guard let data = try? Data(contentsOf: metaURL),
                      let meta = try? decoder.decode(DatasetSampleMeta.self, from: data) else { continue }
                let hasVideo = fm.fileExists(atPath: dir.appendingPathComponent("original.mp4").path)
                let hasVF = fm.fileExists(atPath: dir.appendingPathComponent("video_frames.jsonl").path)
                let hasDE = fm.fileExists(atPath: dir.appendingPathComponent("display_events.jsonl").path)
                let bytes = Self.directoryByteSize(dir)
                items.append(StoredDatasetSample(
                    id: meta.sampleId,
                    directory: dir,
                    meta: meta,
                    hasVideo: hasVideo,
                    hasVideoFrames: hasVF,
                    hasDisplayEvents: hasDE,
                    totalBytes: bytes
                ))
            }
            let unfinished = interrupted
            let sorted = items.sorted { $0.meta.createdAtMs > $1.meta.createdAtMs }
            Task { @MainActor [weak self] in
                guard let self = self, self.datasetRefreshGeneration == gen else { return }
                self.datasetSamples = sorted
                self.interruptedDirectories = unfinished
            }
        }
    }

    func exportAllDatasetZip(groupId: String? = nil, completion: @escaping (URL?) -> Void) {
        guard hasDatasetFiles, !datasetExportingZip else {
            completion(nil)
            return
        }
        feedback.tap()
        datasetExportingZip = true
        datasetExportError = nil
        let completed = datasetSamples.filter { sample in
            groupId == nil || sample.meta.internalCapture?.trial.groupId == groupId
        }.map(\.directory)
        let interrupted = interruptedDirectories
        let stamp = Self.fileTimestampSlug()
        let outURL = FileManager.default.temporaryDirectory.appendingPathComponent("StrabismusDataset_\(stamp).zip")
        DispatchQueue.global(qos: .userInitiated).async {
            do {
                let dirs = completed + interrupted.filter { dir in
                    guard let groupId else { return true }
                    guard let data = try? Data(contentsOf: dir.appendingPathComponent("interrupted_trial.json")),
                          let info = try? JSONDecoder().decode(InterruptedTrial.self, from: data) else { return false }
                    return info.trial.groupId == groupId
                }
                let entries = StrabismusDatasetArchive.collectEntries(from: dirs, rootFolderName: "StrabismusDataset")
                try StrabismusDatasetArchive.writeZip(entries: entries, to: outURL)
                DispatchQueue.main.async { [weak self] in
                    self?.datasetExportingZip = false
                    self?.feedback.success()
                    completion(outURL)
                }
            } catch {
                DispatchQueue.main.async { [weak self] in
                    self?.datasetExportingZip = false
                    self?.datasetExportError = "打包失败：\(error.localizedDescription)"
                    completion(nil)
                }
            }
        }
    }

    func exportSingleDatasetZip(_ sample: StoredDatasetSample, completion: @escaping (URL?) -> Void) {
        exportSessionZip(directory: sample.directory, name: sanitize(sample.id), completion: completion)
    }

    /// 按会话原样打包，保留中断和缺失记录。视频合成结束后再读目录，避免混入未封装文件。
    func exportFullScreenZip(_ report: LabSessionReport, completion: @escaping (URL?) -> Void) {
        let name = sanitize(report.sessionId)
        guard report.config.stimulusLayout == .fullScreenCoded,
              !pendingRenders.contains(report.sessionId), !name.isEmpty, name != ".", name != ".." else {
            completion(nil)
            return
        }
        let directory = sessionsRoot().appendingPathComponent(name, isDirectory: true)
        exportSessionZip(directory: directory, name: "FullScreen_\(name)", completion: completion)
    }

    private func exportSessionZip(directory dir: URL, name: String, completion: @escaping (URL?) -> Void) {
        guard !datasetExportingZip else {
            completion(nil)
            return
        }
        feedback.tap()
        datasetExportingZip = true
        datasetExportError = nil
        let outURL = FileManager.default.temporaryDirectory.appendingPathComponent("\(name).zip")
        DispatchQueue.global(qos: .userInitiated).async {
            do {
                let entries = StrabismusDatasetArchive.collectEntries(from: [dir], rootFolderName: "")
                try StrabismusDatasetArchive.writeZip(entries: entries, to: outURL)
                DispatchQueue.main.async { [weak self] in
                    self?.datasetExportingZip = false
                    self?.feedback.success()
                    completion(outURL)
                }
            } catch {
                DispatchQueue.main.async { [weak self] in
                    self?.datasetExportingZip = false
                    self?.datasetExportError = "打包失败：\(error.localizedDescription)"
                    completion(nil)
                }
            }
        }
    }

    private func beginDatasetAttempt(nowMs: Int64) {
        let cleanSubject = datasetSubjectId.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            ? "SUBJ-001"
            : datasetSubjectId.trimmingCharacters(in: .whitespacesAndNewlines)
        let prismSlug = (!datasetRulerModeEnabled && datasetPrismActive)
            ? "_p\(datasetPrismEye.shortCode)\(datasetPrismBase.rawValue)\(datasetPrismPowerPd)"
            : ""
        let rulerSlug = datasetRulerModeEnabled ? datasetRulerTarget.folderSlug : ""
        let dpSlug = trial.map { "_\(activePlan?.code ?? $0.lamp.rawValue)_\($0.groupId.prefix(8))_\($0.index + 1)_r\($0.attempt)" }
            ?? datasetDualPositionMode.folderSlug
        let sampleId = "\(sanitize(cleanSubject))_\(datasetTargetDistance.folderTag)_\(datasetGlasses.rawValue)\(prismSlug)\(rulerSlug)\(dpSlug)_\(Self.fileTimestampSlug())"
        let dir = datasetRoot().appendingPathComponent(sampleId, isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)

        datasetActiveSampleId = sampleId
        datasetActiveSampleDir = dir
        datasetCapturedGeometry = datasetDualPositionGeometry()
        datasetSupervisor.beginRecordingWindow()
        camera.setExposureLocked(true)
        feedback.play(.start)
        probeStartMs = nowMs
        probeFrameIndex = 0
        probeSavedFrames = 0
        probeEvents.removeAll(keepingCapacity: true)
        guard trial?.mode.usesProbe == true else {
            beginDatasetRecording(nowMs: nowMs)
            return
        }
        probeStartMs = uptimeMs()
        datasetFixationCueIndex = 0
        datasetFixationCueStep = 0
        datasetPhase = .probing
        probeRecorder.startSession(sessionId: sampleId, directory: dir, highQualityDatasetMode: true)
        recordProbeDisplayTick(nowMs: probeStartMs)
    }

    private func recordProbeDisplayTick(nowMs: Int64) {
        guard let dir = datasetActiveSampleDir, let geom = datasetCapturedGeometry else { return }
        let step = Int(max(0, nowMs - probeStartMs) / probeStepMs)
        guard step < probeSlots.count else {
            finishProbe(dir: dir)
            beginDatasetRecording(nowMs: nowMs)
            onDisplayTick()
            return
        }
        let slot = probeSlots[step]
        let point = lightOffsets(slot, geom)
        datasetActiveLightSlot = slot
        renderedIntensity = slot == 0 ? 0 : 1
        datasetFixationCueIndex = Int((nowMs - probeStartMs) / Self.datasetFixationCueIntervalMs) % 4
        probeEvents.append(ProbeDisplayEvent(
            hostTimeMs: nowMs, step: step, activeLightSlot: slot, screenBrightness: Double(UIScreen.main.brightness),
            activeLightOffsetXMm: point.x, activeLightOffsetYMm: point.y
        ))
    }

    private func finishProbe(dir: URL) {
        let events = probeEvents
        probeRecorder.finishRawDataset(directory: dir) { [weak self] url, count, _, _ in
            Task { @MainActor in
                guard let self, self.datasetActiveSampleDir == dir else { return }
                self.probeSavedFrames = url == nil ? 0 : count
            }
        }
        // 首个正式亮码元前不阻塞主线程，封箱时统一核验。
        DispatchQueue.global(qos: .utility).async {
            let encoder = JSONEncoder()
            do {
                var body = Data()
                for event in events {
                    body.append(try encoder.encode(event))
                    body.append(0x0A)
                }
                try body.write(to: dir.appendingPathComponent("probe_display_events.jsonl"), options: .atomic)
            } catch {
                NSLog("预检时间线写入失败 %@", error.localizedDescription)
            }
        }
    }

    private func closeIncompleteRecording(reason: String) {
        guard let trial, let dir = datasetActiveSampleDir else {
            if datasetBenchtopModeEnabled, datasetPhase == .recording, let plan = activePlan,
               let dir = datasetActiveSampleDir {
                let encoder = JSONEncoder()
                try? encoder.encode(plan).write(to: dir.appendingPathComponent("interrupted_spatial_plan.json"))
                writeDisplayTrace(to: dir)
                if plan.adaptive { trace.write(to: dir) }
                videoRecorder.finishRawDataset(directory: dir) { _, _, _, _ in }
            } else {
                videoRecorder.cancelSession(removeDirectoryIfIncomplete: true)
            }
            return
        }
        if datasetPhase == .probing { finishProbe(dir: dir) }
        if datasetPhase == .recording {
            videoRecorder.finishRawDataset(directory: dir) { _, _, _, _ in }
            if let partial = engine.cancelAndBuildReport(nowMs: uptimeMs(), reason: reason) {
                try? partial.toDisplayEventsJsonl().write(to: dir.appendingPathComponent("display_events.jsonl"), atomically: true, encoding: .utf8)
                try? partial.toFramesJsonl().write(to: dir.appendingPathComponent("frames.jsonl"), atomically: true, encoding: .utf8)
                try? partial.toFramesCsv().write(to: dir.appendingPathComponent("frames.csv"), atomically: true, encoding: .utf8)
                try? partial.toJson(pretty: true).write(to: dir.appendingPathComponent("session_summary.json"), atomically: true, encoding: .utf8)
            }
        }
        if activePlan != nil, datasetPhase == .recording { writeDisplayTrace(to: dir) }
        if !trace.frames.isEmpty { trace.write(to: dir) }
        // 中断目录保留在 USB 数据根下，避免混入完整的 8 秒样本。
        let info = InterruptedTrial(trial: trial, reason: reason, subjectId: datasetSubjectId,
                                    targetDistanceCm: datasetTargetDistance.rawValue, glasses: datasetGlasses,
                                    lighting: internalLighting, reflection: reflectionSite,
                                    probeStartMs: probeStartMs, formalStartMs: datasetPhase == .recording ? datasetRecordingStartMs : nil,
                                    spatialPlan: activePlan)
        if let data = try? JSONEncoder().encode(info) {
            try? data.write(to: dir.appendingPathComponent("interrupted_trial.json"), options: .atomic)
        }
    }

    private func beginDatasetRecording(nowMs: Int64) {
        guard let dir = datasetActiveSampleDir else { return }
        let sampleId = datasetActiveSampleId
        let cleanSubject = datasetSubjectId.trimmingCharacters(in: .whitespacesAndNewlines)
        let dsStimulusMm = datasetStimulusDiameterMm
        let geom = datasetDualPositionGeometry()
        datasetCapturedGeometry = geom
        var noteParts: [String] = []
        if !datasetRulerModeEnabled, let pTag = datasetPrismSummaryTag { noteParts.append("PRISM:\(pTag)") }
        if datasetRulerModeEnabled { noteParts.append("RULER:\(datasetRulerTarget.rawValue)(\(datasetRulerTarget.nominalPd)PD)") }
        if let plan = activePlan { noteParts.append("SPATIAL_RAW:" + plan.code) }
        else if let trial { noteParts.append("INTERNAL:\(trial.lamp.rawValue)") }
        else if datasetDualPositionMode.isEnabled { noteParts.append("DUAL_POS:\(datasetDualPositionMode.rawValue)") }
        let dsConfig = LabProtocolConfig(
            subjectId: cleanSubject,
            glassesState: datasetGlasses.label,
            lightingCondition: trial == nil ? "" : internalLighting.rawValue,
            clinicalNote: noteParts.joined(separator: ";"),
            codingScheme: .mSequence,
            searchRadiusFraction: config.searchRadiusFraction,
            chipDurationMs: Self.datasetChipDurationMs,
            stimulusDiameterMm: dsStimulusMm,
            fixationDotDiameterMm: config.fixationDotDiameterMm,
            nearDurationSec: Self.datasetDurationSec,
            farDurationSec: 0,
            pursuitDurationSec: 0,
            includeNear: true,
            includeFar: false,
            includeCover: false,
            includePursuit: false,
            lightOffsetXMm: geom.fixX,
            lightOffsetYMm: geom.fixY,
            targetDistanceCm: datasetTargetDistance.cm,
            distanceToleranceCm: Self.datasetDistanceToleranceCm,
            autoStartWhenReady: false,
            reactionBufferMs: 0,
            stimulusLayout: .point
        )

        datasetDistanceSamples.removeAll(keepingCapacity: true)
        datasetYawSamples.removeAll(keepingCapacity: true)
        datasetLastAbortReason = nil
        datasetRecordingStartMs = nowMs
        benchtopDisplayEvents.removeAll(keepingCapacity: true)
        datasetFixationCueStep = 0
        datasetFixationCueIndex = trial == nil ? Int.random(in: 0..<4) : 0
        datasetActiveLightSlot = resolveDatasetLightSlot(elapsedMs: 0, intensity: 1.0)
        lastRemainingSec = -1

        _ = engine.startSession(newConfig: dsConfig, nowMs: nowMs)
        engine.confirmStageReady(nowMs: nowMs)
        videoRecorder.startSession(sessionId: sampleId, directory: dir, highQualityDatasetMode: true)
        datasetPhase = .recording
        if let state = engine.live.value as? LabLiveState {
            live = state
        }
    }

    private func abortAndRestartDatasetCapture(reason: String, speech: String) {
        camera.setExposureLocked(false)
        closeIncompleteRecording(reason: reason)
        engine.resetToIdle()
        if let state = engine.live.value as? LabLiveState {
            live = state
        }
        datasetActiveSampleDir = nil
        datasetActiveSampleId = ""
        datasetDistanceSamples.removeAll(keepingCapacity: true)
        datasetYawSamples.removeAll(keepingCapacity: true)
        datasetRestartCount += 1
        trial?.attempt += 1
        prompter.reset(nowMs: uptimeMs())
        datasetLastAbortReason = reason
        datasetActiveLightSlot = 0
        datasetCapturedGeometry = nil
        datasetSupervisor.reset()
        datasetPhase = .arming
        datasetHoldProgress = 0.0
        datasetDistanceInRange = false
        datasetHint = "请重新调整至 \(datasetTargetDistance.rawValue)±2 cm"
        lastRemainingSec = -1
        feedback.play(.warning)
        feedback.speak(speech, interrupt: true)
    }

    private func finishDatasetCapture(report: LabSessionReport) {
        guard let dir = datasetActiveSampleDir else {
            cancelDatasetCapture()
            return
        }
        datasetPhase = .saving
        camera.setExposureLocked(false)
        restoreBrightness()
        feedback.play(.complete)
        feedback.speak("录制结束", interrupt: true)

        let sampleId = datasetActiveSampleId
        let subjectId = report.config.subjectId
        let targetDist = datasetTargetDistance
        let glassesOpt = datasetGlasses
        let prismMeta: DatasetSampleMeta.PrismInductionMeta? = (!datasetRulerModeEnabled && datasetPrismActive)
            ? DatasetSampleMeta.PrismInductionMeta(
                enabled: true,
                eye: datasetPrismEye.rawValue,
                baseDirection: datasetPrismBase.rawValue,
                powerPd: datasetPrismPowerPd,
                diplopiaConfirmed: nil,
                independentHdePd: nil,
                independentVdePd: nil
            )
            : nil
        let rulerEnabledNow = datasetRulerModeEnabled
        let rulerTargetNow = datasetRulerTarget
        let yawList = datasetYawSamples
        let rulerMeta: DatasetSampleMeta.EccentricRulerMeta? = rulerEnabledNow
            ? DatasetSampleMeta.EccentricRulerMeta(
                enabled: true,
                targetId: rulerTargetNow.rawValue,
                nominalPd: rulerTargetNow.nominalPd,
                offsetXCm: rulerTargetNow.offsetXCm,
                stripWidthMm: Self.datasetRulerStripWidthMm,
                stripMount: "SCREEN_FRONT",
                depthExtraCm: 0.0,
                meanYawDeg: yawList.isEmpty ? nil : (yawList.reduce(0, +) / Double(yawList.count)),
                maxAbsYawDeg: yawList.map { abs($0) }.max()
            )
            : nil
        let resolvedDistSource = datasetDistanceSource
        let geom = datasetCapturedGeometry ?? datasetDualPositionGeometry()
        let plan = activePlan
        let dualPosMeta: DatasetSampleMeta.DualPositionPilotMeta? = plan == nil && datasetDualPositionMode.isEnabled
            ? DatasetSampleMeta.DualPositionPilotMeta(
                enabled: trial == nil || trial?.lamp == .alternating,
                axis: datasetDualPositionMode.axisString,
                mode: trial.map { $0.lamp == .alternating ? datasetDualPositionMode.rawValue : "FIXED_" + $0.lamp.rawValue.uppercased() } ?? datasetDualPositionMode.rawValue,
                alternationScheme: trial?.lamp == .lower || trial?.lamp == .upper ? "FIXED_SLOT" : "PER_ON_CHIP",
                deltaXMm: geom.deltaX,
                deltaYMm: geom.deltaY,
                upperOffsetYMm: geom.pos1Y,
                lowerOffsetYMm: geom.pos2Y,
                pos1OffsetXMm: geom.pos1X,
                pos1OffsetYMm: geom.pos1Y,
                pos2OffsetXMm: geom.pos2X,
                pos2OffsetYMm: geom.pos2Y,
                fixationOffsetXMm: geom.fixX,
                fixationOffsetYMm: geom.fixY,
                fixationTaskType: "DYNAMIC_RETICLE_500MS",
                chipSlotMap: trial?.lamp.slotMap ?? DatasetDualPositionMode.perOnChipSlotMap,
                switchElapsedMs: 0,
                switchHostTimeMs: datasetRecordingStartMs
            )
            : nil
        datasetActiveLightSlot = 0
        datasetCapturedGeometry = nil
        let restarts = datasetRestartCount
        let distList = datasetDistanceSamples
        let intr = report.cameraIntrinsics ?? datasetLastIntrinsics ?? LabCameraIntrinsics(
            fx: 0, fy: 0, cx: 0, cy: 0,
            lightOffsetXMm: config.lightOffsetXMm,
            lightOffsetYMm: report.config.lightOffsetYMm
        )
        let intrSource = report.auditMeta.intrinsicsSource != "UNKNOWN"
            ? report.auditMeta.intrinsicsSource
            : datasetLastIntrinsicsSource
        let srcW = report.sourceWidth > 0 ? Int(report.sourceWidth) : datasetLastSourceSize.0
        let srcH = report.sourceHeight > 0 ? Int(report.sourceHeight) : datasetLastSourceSize.1
        let displayCount = plan == nil ? report.displayEvents.count : benchtopDisplayEvents.count
        let hwModel = hardwareModelId
        let plat = platformDescription

        if softRange {
            trace.write(to: dir)
            if trace.longestSegmentMs < 4000 {
                retakeSuggestion = "已保留原片。单个机位内可用距离不足 4 秒，建议复拍一次。"
            }
        }
        // 同步写入 KMP 引擎基线产物，便于电脑端离线脚本直接做基线对比
        try? report.toJson(pretty: true).write(to: dir.appendingPathComponent("session_summary.json"), atomically: true, encoding: .utf8)
        try? report.toFramesJsonl().write(to: dir.appendingPathComponent("frames.jsonl"), atomically: true, encoding: .utf8)
        try? report.toFramesCsv().write(to: dir.appendingPathComponent("frames.csv"), atomically: true, encoding: .utf8)
        if plan != nil {
            writeDisplayTrace(to: dir)
        } else {
            try? report.toDisplayEventsJsonl().write(to: dir.appendingPathComponent("display_events.jsonl"), atomically: true, encoding: .utf8)
        }

        videoRecorder.finishRawDataset(directory: dir) { [weak self] rawURL, videoFrameCount, videoWidth, videoHeight in
            Task { @MainActor [weak self] in
                guard let self = self else { return }
                let targetD = Double(targetDist.rawValue)
                let minD = distList.min() ?? targetD
                let maxD = distList.max() ?? targetD
                let meanD = distList.isEmpty ? targetD : (distList.reduce(0, +) / Double(distList.count))
                let maxErr = distList.map { abs($0 - targetD) }.max() ?? 0.0
                let createdMs = Int64(Date().timeIntervalSince1970 * 1000)
                let iso = ISO8601DateFormatter().string(from: Date())

                let meta = DatasetSampleMeta(
                    schemaVersion: plan == nil ? "dataset-v1" : "dataset-v1.3",
                    sampleId: sampleId,
                    subjectId: subjectId,
                    targetDistanceCm: targetDist.rawValue,
                    distanceToleranceCm: Double(Self.datasetDistanceToleranceCm),
                    glasses: glassesOpt.rawValue,
                    glassesLabel: glassesOpt.label,
                    durationSec: Int(Self.datasetDurationSec),
                    codingScheme: report.config.codingScheme.name,
                    chipDurationMs: report.config.chipDurationMs,
                    stimulusDiameterMm: report.config.stimulusDiameterMm,
                    searchRadiusFraction: Double(report.config.searchRadiusFraction),
                    deviceModel: hwModel,
                    platformName: plat,
                    clockDomain: "ProcessInfo.systemUptime",
                    sourceWidth: srcW,
                    sourceHeight: srcH,
                    videoWidth: videoWidth,
                    videoHeight: videoHeight,
                    cameraIntrinsics: .init(
                        fx: intr.fx,
                        fy: intr.fy,
                        cx: intr.cx,
                        cy: intr.cy,
                        lightOffsetXMm: intr.lightOffsetXMm,
                        lightOffsetYMm: intr.lightOffsetYMm,
                        source: intrSource
                    ),
                    distanceStats: .init(
                        minCm: minD,
                        maxCm: maxD,
                        meanCm: meanD,
                        maxAbsErrorCm: maxErr
                    ),
                    videoFrameCount: videoFrameCount,
                    displayEventCount: displayCount,
                    restartCount: restarts,
                    createdAtMs: createdMs,
                    createdAtIso: iso,
                    prismInduction: prismMeta,
                    dualPositionPilot: dualPosMeta,
                    distanceSource: resolvedDistSource,
                    eccentricRuler: rulerMeta,
                    benchtopExperiment: nil,
                    internalCapture: self.trial.map { trial in
                        let coverage = ProbeCoverage(directory: dir, startMs: self.probeStartMs, stepMs: self.probeStepMs)
                        return InternalCaptureMeta(
                            trial: trial, lighting: self.internalLighting, reflection: self.reflectionSite,
                            probeStartMs: self.probeStartMs, formalStartMs: self.datasetRecordingStartMs,
                            probeStepMs: self.probeStepMs, probeSlots: self.probeSlots,
                            probeFrameCount: coverage.count == self.probeSavedFrames ? coverage.count : 0,
                            probeEventCount: self.probeEvents.count,
                            probeObservedSteps: coverage.steps.sorted(), probeExposureLockedFrames: coverage.locked,
                            chipSlotMap: plan?.chipSlotMap ?? trial.lamp.slotMap
                        )
                    }, spatialPlan: plan
                )

                let encoder = JSONEncoder()
                encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
                if let jsonData = try? encoder.encode(meta) {
                    try? jsonData.write(to: dir.appendingPathComponent("dataset_meta.json"), options: .atomic)
                }

                let bytes = Self.directoryByteSize(dir)
                let stored = StoredDatasetSample(
                    id: sampleId,
                    directory: dir,
                    meta: meta,
                    hasVideo: rawURL != nil,
                    hasVideoFrames: FileManager.default.fileExists(atPath: dir.appendingPathComponent("video_frames.jsonl").path),
                    hasDisplayEvents: FileManager.default.fileExists(atPath: dir.appendingPathComponent("display_events.jsonl").path),
                    totalBytes: bytes
                )
                self.archiveWarning = CaptureArchiveCheck.warning(directory: dir, meta: meta)
                if rulerEnabledNow && self.archiveWarning == nil {
                    self.datasetRulerCompletedTargets.insert(rulerTargetNow)
                }
                self.datasetCompletedSample = stored
                self.datasetActiveSampleDir = nil
                self.datasetActiveSampleId = ""
                self.datasetPhase = .completed
                self.refreshDatasetSamples()
                if self.archiveWarning != nil {
                    self.feedback.play(.warning)
                    self.feedback.speak("数据写入不完整，请重拍")
                } else {
                    self.feedback.success()
                    self.feedback.speak(self.retakeSuggestion != nil ? "已保存，建议复拍一次" : (self.trial?.hasNext == true ? "已保存。保持原位，休息后点下一遍" : "已保存"), interrupt: false)
                }
            }
        }
    }

    /// 采集完成后显式确认三棱镜复视状态：仅当原子写盘成功后再更新界面状态与样本列表。
    func updateCompletedSampleDiplopia(_ confirmed: Bool) {
        guard let sample = datasetCompletedSample,
              let oldPrism = sample.meta.prismInduction,
              oldPrism.enabled else { return }
        let m = sample.meta
        let updatedPrism = DatasetSampleMeta.PrismInductionMeta(
            enabled: oldPrism.enabled,
            eye: oldPrism.eye,
            baseDirection: oldPrism.baseDirection,
            powerPd: oldPrism.powerPd,
            diplopiaConfirmed: confirmed,
            independentHdePd: oldPrism.independentHdePd,
            independentVdePd: oldPrism.independentVdePd
        )
        let updatedMeta = DatasetSampleMeta(
            schemaVersion: m.schemaVersion,
            sampleId: m.sampleId,
            subjectId: m.subjectId,
            targetDistanceCm: m.targetDistanceCm,
            distanceToleranceCm: m.distanceToleranceCm,
            glasses: m.glasses,
            glassesLabel: m.glassesLabel,
            durationSec: m.durationSec,
            codingScheme: m.codingScheme,
            chipDurationMs: m.chipDurationMs,
            stimulusDiameterMm: m.stimulusDiameterMm,
            searchRadiusFraction: m.searchRadiusFraction,
            deviceModel: m.deviceModel,
            platformName: m.platformName,
            clockDomain: m.clockDomain,
            sourceWidth: m.sourceWidth,
            sourceHeight: m.sourceHeight,
            videoWidth: m.videoWidth,
            videoHeight: m.videoHeight,
            cameraIntrinsics: m.cameraIntrinsics,
            distanceStats: m.distanceStats,
            videoFrameCount: m.videoFrameCount,
            displayEventCount: m.displayEventCount,
            restartCount: m.restartCount,
            createdAtMs: m.createdAtMs,
            createdAtIso: m.createdAtIso,
            prismInduction: updatedPrism,
            dualPositionPilot: m.dualPositionPilot,
            distanceSource: m.distanceSource,
            eccentricRuler: m.eccentricRuler,
            benchtopExperiment: m.benchtopExperiment,
            internalCapture: m.internalCapture
        )
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        let metaURL = sample.directory.appendingPathComponent("dataset_meta.json")
        do {
            let jsonData = try encoder.encode(updatedMeta)
            try jsonData.write(to: metaURL, options: .atomic)
        } catch {
            datasetDiplopiaSaveError = "复视状态写入失败：\(error.localizedDescription)"
            feedback.play(.warning)
            return
        }
        datasetDiplopiaSaveError = nil
        feedback.toggle()
        datasetCompletedSample = StoredDatasetSample(
            id: sample.id,
            directory: sample.directory,
            meta: updatedMeta,
            hasVideo: sample.hasVideo,
            hasVideoFrames: sample.hasVideoFrames,
            hasDisplayEvents: sample.hasDisplayEvents,
            totalBytes: Self.directoryByteSize(sample.directory)
        )
        refreshDatasetSamples()
    }

    private func datasetRoot() -> URL {
        let base = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
        let root = base.appendingPathComponent("StrabismusDataset", isDirectory: true)
        try? FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        return root
    }

    private static func fileTimestampSlug() -> String {
        let df = DateFormatter()
        df.locale = Locale(identifier: "en_US_POSIX")
        df.dateFormat = "yyyyMMdd_HHmmss_SSS"
        return df.string(from: Date())
    }

    nonisolated private static func directoryByteSize(_ dir: URL) -> Int64 {
        let fm = FileManager.default
        guard let files = try? fm.contentsOfDirectory(at: dir, includingPropertiesForKeys: [.fileSizeKey]) else { return 0 }
        var total: Int64 = 0
        for f in files {
            if let size = try? f.resourceValues(forKeys: [.fileSizeKey]).fileSize {
                total += Int64(size)
            }
        }
        return total
    }

    func openReport(_ report: LabSessionReport) {
        feedback.tap()
        let dir = sessionsRoot().appendingPathComponent(sanitize(report.sessionId), isDirectory: true)
        let ann = dir.appendingPathComponent("annotated.mp4")
        let orig = dir.appendingPathComponent("original.mp4")
        archiveStatus = LabCaptureStatus.read(in: dir)
        renderingVideo = pendingRenders.contains(report.sessionId)
        annotatedVideoURL = archiveStatus?.annotatedComplete != false && FileManager.default.fileExists(atPath: ann.path) ? ann : nil
        originalVideoURL = archiveStatus?.rawComplete != false && FileManager.default.fileExists(atPath: orig.path) ? orig : nil
        photoSaveBanner = nil
        activeReport = report
        destination = .dashboard
    }

    func deleteSession(_ id: String) {
        guard !pendingRenders.contains(id) else { return }
        feedback.tap()
        let dir = sessionsRoot().appendingPathComponent(sanitize(id), isDirectory: true)
        try? FileManager.default.removeItem(at: dir)
        refreshHistory()
    }

    func exportURL(for report: LabSessionReport, format: LabExportFormat) -> URL? {
        // 浏览或分享历史条目不应以新版序列化覆盖旧报告。
        if format == .eyePatchesJsonl || format == .captureStatusJson {
            guard report.config.stimulusLayout == .fullScreenCoded else { return nil }
        }
        let dir = sessionsRoot().appendingPathComponent(sanitize(report.sessionId), isDirectory: true)
        let url = dir.appendingPathComponent(format.fileName)
        return FileManager.default.fileExists(atPath: url.path) ? url : nil
    }

    func saveVideoToPhotos(_ url: URL) {
        feedback.tap()
        PHPhotoLibrary.requestAuthorization(for: .addOnly) { [weak self] status in
            guard status == .authorized || status == .limited else {
                Task { @MainActor in self?.photoSaveBanner = "请在系统设置中允许写入相册权限" }
                return
            }
            PHPhotoLibrary.shared().performChanges({
                PHAssetChangeRequest.creationRequestForAssetFromVideo(atFileURL: url)
            }) { success, error in
                Task { @MainActor in
                    if success {
                        self?.feedback.success()
                        self?.photoSaveBanner = "已保存诊断视频到系统相册"
                    } else {
                        self?.photoSaveBanner = "保存失败：\(error?.localizedDescription ?? "未知错误")"
                    }
                }
            }
        }
    }

    private func handleCameraFrame(
        _ frame: FaceLandmarkFrame,
        intrinsics: LabCameraIntrinsics,
        nowMs: Int64,
        captureMeta: LabFrameCaptureMeta,
        pixelBuffer: CVPixelBuffer
    ) async {
        guard destination.needsCamera, !analyzing else { return }
        let rgbCm = engine.instantDistanceCm(frame: frame, intrinsics: intrinsics)
        let rawDistCm: Float? = rgbCm > 0 ? rgbCm : nil
        if fullScreenCoded && destination == .capture {
            if live.stageWaitingConfirm { guidedRecorder?.prepareFullScreen(pixelBuffer) }
        } else {
            datasetLiveYawDeg = frame.faces.first?.headPose?.yawDeg
        }
        if destination == .datasetCapture {
            handleDatasetCameraFrame(
                frame,
                intrinsics: intrinsics,
                nowMs: nowMs,
                captureMeta: captureMeta,
                pixelBuffer: pixelBuffer,
                rawDistCm: rawDistCm
            )
            return
        }

        let prevIndex = engine.lastLoggedFrameIndex
        let completed: LabSessionReport?
        // 只有近/远末帧交给后台。期间暂停相机、显示事件和手势对同一引擎的访问。
        if destination == .capture && engine.analysisDue(nowMs: nowMs) {
            analyzing = true
            let background = UIApplication.shared.beginBackgroundTask(withName: "LabStageReview")
            defer {
                if background != .invalid { UIApplication.shared.endBackgroundTask(background) }
            }
            let worker = engine
            completed = await Task.detached(priority: .userInitiated) {
                worker.onFrameWithAudit(frame: frame, intrinsics: intrinsics, nowMs: nowMs, captureMeta: captureMeta)
            }.value
            analyzing = false
        } else {
            completed = engine.onFrameWithAudit(frame: frame, intrinsics: intrinsics, nowMs: nowMs, captureMeta: captureMeta)
        }
        let newIndex = engine.lastLoggedFrameIndex
        if recordVideo && destination == .capture && newIndex > prevIndex {
            let face = frame.faces.first
            let lCands = (face?.leftOptical?.reflexCandidates ?? []).map { ($0.point.x, $0.point.y) }
            let rCands = (face?.rightOptical?.reflexCandidates ?? []).map { ($0.point.x, $0.point.y) }
            let lCenter = face?.leftEye?.irisPoints.first
            let rCenter = face?.rightEye?.irisPoints.first
            let telemetry = StrabismusLabVideoRecorder.DatasetFrameTelemetry(
                hostTimeMs: nowMs,
                sourceTimestampMs: captureMeta.sourceTimestampMs?.int64Value,
                exposureSec: captureMeta.exposureSec?.doubleValue,
                exposureLocked: captureMeta.exposureLocked,
                distanceCm: rawDistCm ?? 0,
                rawDistanceCm: rawDistCm,
                fps: frame.fps,
                yawDeg: face?.headPose?.yawDeg,
                pitchDeg: face?.headPose?.pitchDeg,
                rollDeg: face?.headPose?.rollDeg,
                leftIrisX: lCenter?.x,
                leftIrisY: lCenter?.y,
                leftIrisDiameterPx: face?.leftEye?.irisDiameterPx,
                rightIrisX: rCenter?.x,
                rightIrisY: rCenter?.y,
                rightIrisDiameterPx: face?.rightEye?.irisDiameterPx,
                stimulusIntensity: renderedIntensity,
                stimulusCode: lastPresentedCode,
                stage: engine.lastLoggedStage?.name,
                activeLightSlot: engine.lastFixedSlot?.intValue,
                activeLightOffsetXMm: engine.lastFixedXMm?.doubleValue,
                activeLightOffsetYMm: engine.lastFixedYMm?.doubleValue,
                distanceSource: "RGB_IRIS"
            )
            if let journal = eyeJournal, let line = engine.eyePatchRecord(frame: frame) { journal.append(line) }
            guidedRecorder?.appendFrame(
                pixelBuffer,
                frameIndex: newIndex,
                timeMs: nowMs,
                leftCandidates: lCands,
                rightCandidates: rCands,
                telemetry: telemetry
            )
        }
        if let completed = completed {
            finishWithReport(completed)
        } else if let state = engine.live.value as? LabLiveState {
            live = state
            if destination == .capture && interruptedDuringAnalysis {
                interruptedDuringAnalysis = false
                interruptCapture()
                return
            }
            if destination == .datasetSetup {
                datasetLiveDistanceCm = rawDistCm
            }
            if destination == .capture {
                announceTransition(state, nowMs: nowMs)
            }
        }
    }

    // MARK: - 台架独立实验录制管线（允许无脸模型眼 + 动态 64 码表 + 完整回调时间线导出）

    // 下发的灯位和逐帧标注共用一张表。主时钟回调只是显示指令，实际曝光窗由离线工具对齐。
    private func lightOffsets(_ slot: Int, _ geom: DualPositionGeometry) -> (x: Double?, y: Double?) {
        if let plan = activePlan {
            let light = plan.light(slot)
            return (light?.xMm, light?.yMm)
        }
        if slot == 1 { return (geom.pos1X, geom.pos1Y) }
        if slot == 2 { return (geom.pos2X, geom.pos2Y) }
        return (nil, nil)
    }

    private func writeDisplayTrace(to directory: URL) {
        let encoder = JSONEncoder()
        do {
            var data = Data()
            for event in benchtopDisplayEvents {
                data.append(try encoder.encode(event))
                data.append(0x0A)
            }
            try data.write(to: directory.appendingPathComponent("display_events.jsonl"), options: .atomic)
        } catch {
            NSLog("显示回调导出失败 %@", error.localizedDescription)
        }
    }

    private func updateAdaptiveLights(_ elapsed: Int64) {
        guard var plan = activePlan, plan.adaptive, elapsed >= 2000, elapsed < 8000,
              (trace.decisions.last?.elapsedMs ?? 0) / 2000 < elapsed / 2000 else { return }
        trace.update(plan: &plan, elapsed: elapsed)
        activePlan = plan
        if datasetBenchtopModeEnabled { benchtopActiveSlotMap = plan.chipSlotMap }
    }

    private func observeCapture(_ buffer: CVPixelBuffer, _ t: StrabismusLabVideoRecorder.DatasetFrameTelemetry,
                                probing: Bool, range: CaptureRange.Reading?) {
        guard range != nil || activePlan?.adaptive == true else { return }
        var chip: Int?, slot: Int?, l: CapturePatch?, r: CapturePatch?
        if !probing, activePlan?.adaptive == true, t.exposureLocked, range?.usable != false,
           let stamp = t.sourceTimestampMs, let exposure = t.exposureSec, exposure.isFinite, exposure > 0, exposure < 0.25 {
            let center = Double(stamp) - Double(trace.alignmentMs)
            let pad = exposure * 500 + 10
            let ticks = benchtopDisplayEvents
            if let a = ticks.last(where: { $0.hostTimeSec * 1000 <= center - pad }),
               let b = ticks.last(where: { $0.hostTimeSec * 1000 <= center + pad }),
               a.chip == b.chip, (ticks.last?.hostTimeSec ?? 0) * 1000 >= center + pad,
               center + pad < Double(datasetRecordingStartMs + Int64(a.chip + 1) * 125) {
                chip = a.chip
                slot = a.activeLightSlot
                l = CapturePatch.measure(buffer, x: t.leftIrisX, y: t.leftIrisY, diameter: t.leftIrisDiameterPx)
                r = CapturePatch.measure(buffer, x: t.rightIrisX, y: t.rightIrisY, diameter: t.rightIrisDiameterPx)
            }
        }
        trace.frames.append(.init(hostMs: t.hostTimeMs, stage: probing ? "probe" : "formal",
                                  range: range, chip: chip, slot: slot, left: l, right: r))
    }

    private func lastDisplayedSlot(_ ms: Int64) -> Int {
        let time = Double(ms) / 1000.0
        return benchtopDisplayEvents.last(where: { $0.hostTimeSec <= time })?.activeLightSlot ?? 0
    }

    private func beginBenchtopRecording(nowMs: Int64) {
        let cleanSubject = datasetSubjectId.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            ? (benchtopTargetType.isPhantom ? "PHANTOM-01" : "SUBJ-001")
            : datasetSubjectId.trimmingCharacters(in: .whitespacesAndNewlines)
        let aperture = activePlan.map { $0.diameterMm == 32 ? BenchtopAperturePreset.d32_b40 : .d24_b40 } ?? benchtopAperture
        let angleSlug = benchtopMechanicalAngleDeg >= 0
            ? "p\(benchtopMechanicalAngleDeg)deg"
            : "m\(abs(benchtopMechanicalAngleDeg))deg"
        let fluxSlug = activePlan == nil && benchtopEqualFluxToD24 && aperture.diameterMm > 24.1 ? "_eqFlux" : ""
        let layoutCode = activePlan?.code ?? benchtopLayout.shortCode
        let sequenceCode = activePlan == nil ? benchtopSchedule.shortCode : "P0"
        let baseline = activePlan == nil ? "b" + String(Int(aperture.baselineMm)) : ""
        let setup = "\(layoutCode)_\(sequenceCode)_d\(Int(aperture.diameterMm))\(baseline)\(fluxSlug)"
        let sampleId = "\(sanitize(cleanSubject))_\(datasetTargetDistance.folderTag)_\(datasetGlasses.rawValue)_bt_\(benchtopTargetType.shortCode)_\(setup)_\(angleSlug)_r\(benchtopRepeatIndex)_\(Self.fileTimestampSlug())"
        let dir = datasetRoot().appendingPathComponent(sampleId, isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)

        let geom = benchtopGeometry()
        let slots = activePlan?.chipSlotMap ?? benchtopSchedule.slotMap(for: benchtopLayout)
        datasetCapturedGeometry = geom
        benchtopActiveSlotMap = slots
        benchtopFrameCounter = 0
        benchtopFaceDetectedFrames = 0
        benchtopRecordedFrameCount = 0
        benchtopDisplayEvents.removeAll(keepingCapacity: true)
        benchtopDisplayEvents.reserveCapacity(540)
        datasetDistanceSamples.removeAll(keepingCapacity: true)
        datasetYawSamples.removeAll(keepingCapacity: true)
        datasetActiveSampleId = sampleId
        datasetActiveSampleDir = dir
        benchtopRecordingStartMs = nowMs
        datasetRecordingStartMs = nowMs
        datasetFixationCueStep = 0
        datasetFixationCueIndex = Int.random(in: 0..<4)
        benchtopRemainingSec = Int(Self.datasetDurationSec)
        benchtopStageProgress = 0.0
        lastRemainingSec = -1

        let firstSlot = slots.first ?? 0
        let peak = Float(benchtopRenderedPeakWhite)
        datasetActiveLightSlot = firstSlot
        renderedIntensity = firstSlot == 0 ? 0.0 : peak

        camera.setExposureLocked(true)
        videoRecorder.startSession(sessionId: sampleId, directory: dir, highQualityDatasetMode: true)
        datasetPhase = .recording
        recordBenchtopDisplayTick(nowMs: nowMs)
        feedback.play(.start)
    }

    private func recordBenchtopDisplayTick(nowMs: Int64) {
        let elapsedMs = max(0, nowMs - benchtopRecordingStartMs)
        if elapsedMs >= Self.benchtopDurationMs {
            finishBenchtopRecording(nowMs: nowMs)
            return
        }
        updateAdaptiveLights(elapsedMs)
        let chip = min(63, Int(elapsedMs / Self.datasetChipDurationMs))
        let slot = chip < benchtopActiveSlotMap.count ? benchtopActiveSlotMap[chip] : 0
        let peak = benchtopRenderedPeakWhite
        let intensity = slot == 0 ? 0.0 : peak
        let code = slot == 0 ? -1.0 : 1.0
        renderedIntensity = Float(intensity)
        datasetActiveLightSlot = slot
        benchtopStageProgress = min(1.0, Double(elapsedMs) / Double(Self.benchtopDurationMs))
        let rem = max(1, Int(ceil(Double(Self.benchtopDurationMs - elapsedMs) / 1000.0)))
        benchtopRemainingSec = rem
        if rem <= 3 && Int32(rem) != lastRemainingSec {
            lastRemainingSec = Int32(rem)
            feedback.play(.count)
        }
        if benchtopShowFixationReticle {
            let step = Int(elapsedMs / Self.datasetFixationCueIntervalMs)
            if step != datasetFixationCueStep {
                datasetFixationCueStep = step
                datasetFixationCueIndex = nextDistinctFixationCue(excluding: datasetFixationCueIndex)
            }
        }
        let geom = datasetCapturedGeometry ?? benchtopGeometry()
        let (activeX, activeY) = lightOffsets(slot, geom)
        let hostSec = Double(nowMs) / 1000.0
        benchtopDisplayEvents.append(BenchtopDisplayEventRecord(
            hostTimeSec: hostSec,
            callbackHostTimeSec: hostSec,
            intensity: intensity,
            code: code,
            chip: chip,
            elapsedSec: Double(elapsedMs) / 1000.0,
            screenBrightness: Double(UIScreen.main.brightness),
            activeLightSlot: slot,
            activeLightOffsetXMm: activeX,
            activeLightOffsetYMm: activeY
        ))
    }

    private func handleBenchtopCameraFrame(
        _ frame: FaceLandmarkFrame,
        intrinsics: LabCameraIntrinsics,
        nowMs: Int64,
        captureMeta: LabFrameCaptureMeta,
        pixelBuffer: CVPixelBuffer,
        rawDistCm: Float?
    ) {
        let face = frame.faces.first
        let hasBinocularFace = (face?.leftEye != nil && face?.rightEye != nil)
        benchtopLiveFps = frame.fps
        benchtopLiveExposureSec = captureMeta.exposureSec?.doubleValue
        benchtopLiveFaceDetected = hasBinocularFace
        datasetLiveDistanceCm = rawDistCm
        datasetDistanceInRange = rawDistCm.map { abs($0 - datasetTargetDistance.cm) <= Self.datasetDistanceToleranceCm } ?? false
        if intrinsics.isValid {
            datasetLastIntrinsics = intrinsics
            if !captureMeta.intrinsicsSource.isEmpty && captureMeta.intrinsicsSource != "UNKNOWN" {
                datasetLastIntrinsicsSource = captureMeta.intrinsicsSource
            }
        }
        datasetLastSourceSize = (Int(frame.sourceWidth), Int(frame.sourceHeight))

        switch datasetPhase {
        case .arming:
            // 不依赖人脸检测，仅更新实时参数供操作员微调台架与对焦
            return

        case .recording:
            let elapsedMs = max(0, nowMs - benchtopRecordingStartMs)
            if elapsedMs >= Self.benchtopDurationMs {
                finishBenchtopRecording(nowMs: nowMs)
                return
            }
            if !benchtopAllowNoFace && !hasBinocularFace {
                // 若操作员主动关闭无脸模式（如真人严控采集），仍保持记录但记录未检出，避免意外丢弃台架对比
            }
            benchtopFrameCounter += 1
            benchtopRecordedFrameCount = Int(benchtopFrameCounter)
            if hasBinocularFace {
                benchtopFaceDetectedFrames += 1
            }
            let effectiveDistCm = rawDistCm ?? datasetTargetDistance.cm
            if let d = rawDistCm {
                datasetDistanceSamples.append(Double(d))
            }
            if let yaw = face?.headPose?.yawDeg, yaw.isFinite {
                datasetYawSamples.append(Double(yaw))
            }

            let slot = lastDisplayedSlot(nowMs)
            let peak = Float(benchtopRenderedPeakWhite)
            let frameIntensity: Float = slot == 0 ? 0.0 : peak
            let frameCode: Double = slot == 0 ? -1.0 : 1.0
            let geom = datasetCapturedGeometry ?? benchtopGeometry()
            let (activeOffsetX, activeOffsetY) = lightOffsets(slot, geom)
            let lCands = (face?.leftOptical?.reflexCandidates ?? []).map { ($0.point.x, $0.point.y) }
            let rCands = (face?.rightOptical?.reflexCandidates ?? []).map { ($0.point.x, $0.point.y) }
            let lCenter = face?.leftEye?.irisPoints.first
            let rCenter = face?.rightEye?.irisPoints.first

            let telemetry = StrabismusLabVideoRecorder.DatasetFrameTelemetry(
                hostTimeMs: nowMs,
                sourceTimestampMs: captureMeta.sourceTimestampMs?.int64Value,
                exposureSec: captureMeta.exposureSec?.doubleValue,
                exposureLocked: captureMeta.exposureLocked,
                distanceCm: effectiveDistCm,
                rawDistanceCm: rawDistCm,
                fps: frame.fps,
                yawDeg: face?.headPose?.yawDeg,
                pitchDeg: face?.headPose?.pitchDeg,
                rollDeg: face?.headPose?.rollDeg,
                leftIrisX: lCenter?.x,
                leftIrisY: lCenter?.y,
                leftIrisDiameterPx: face?.leftEye?.irisDiameterPx,
                rightIrisX: rCenter?.x,
                rightIrisY: rCenter?.y,
                rightIrisDiameterPx: face?.rightEye?.irisDiameterPx,
                stimulusIntensity: frameIntensity,
                stimulusCode: frameCode,
                stage: "BENCHTOP_CAPTURE",
                activeLightSlot: slot,
                activeLightOffsetXMm: activeOffsetX,
                activeLightOffsetYMm: activeOffsetY,
                distanceSource: rawDistCm != nil ? datasetDistanceSource : "MECHANICAL_NOMINAL"
            )
            observeCapture(pixelBuffer, telemetry, probing: false, range: nil)
            videoRecorder.appendFrame(
                pixelBuffer,
                frameIndex: benchtopFrameCounter,
                timeMs: nowMs,
                leftCandidates: lCands,
                rightCandidates: rCands,
                telemetry: telemetry
            )

        case .tapeGuide, .probing, .saving, .completed:
            break
        }
    }

    private func finishBenchtopRecording(nowMs: Int64) {
        guard datasetPhase == .recording, let dir = datasetActiveSampleDir else { return }
        datasetPhase = .saving
        camera.setExposureLocked(false)
        restoreBrightness()
        feedback.play(.complete)

        let sampleId = datasetActiveSampleId
        let cleanSubject = datasetSubjectId.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            ? (benchtopTargetType.isPhantom ? "PHANTOM-01" : "SUBJ-001")
            : datasetSubjectId.trimmingCharacters(in: .whitespacesAndNewlines)
        let targetDist = datasetTargetDistance
        let glassesOpt = datasetGlasses
        let layout = benchtopLayout
        let plan = activePlan
        let schedule = plan == nil ? benchtopSchedule : .phase0
        let aperture = plan.map { $0.diameterMm == 32 ? BenchtopAperturePreset.d32_b40 : .d24_b40 } ?? benchtopAperture
        let equalFluxScaled = plan == nil && benchtopEqualFluxToD24 && aperture.diameterMm > 24.1
        let linearGain = plan == nil ? benchtopEqualFluxLinearGain : 1.0
        let peakWhite = benchtopRenderedPeakWhite
        let targetType = benchtopTargetType
        let stratum = benchtopStressStratum
        let mechAngle = Double(benchtopMechanicalAngleDeg)
        let repeatIdx = benchtopRepeatIndex
        let allowNoFace = benchtopAllowNoFace
        let showReticle = benchtopShowFixationReticle
        let slots = benchtopActiveSlotMap
        if plan?.adaptive == true { trace.write(to: dir) }
        let geom = datasetCapturedGeometry ?? benchtopGeometry()
        let actualBaseline = hypot(geom.deltaX, geom.deltaY)
        let events = benchtopDisplayEvents
        let startMs = benchtopRecordingStartMs
        let faceCount = benchtopFaceDetectedFrames
        let recCount = Int(benchtopFrameCounter)
        let distList = datasetDistanceSamples
        let resolvedDistSource = distList.isEmpty ? "MECHANICAL_NOMINAL" : datasetDistanceSource
        let intr = datasetLastIntrinsics ?? LabCameraIntrinsics(
            fx: 0, fy: 0, cx: 0, cy: 0,
            lightOffsetXMm: geom.fixX,
            lightOffsetYMm: geom.fixY
        )
        let intrSource = datasetLastIntrinsicsSource
        let srcW = datasetLastSourceSize.0
        let srcH = datasetLastSourceSize.1
        let hwModel = hardwareModelId
        let plat = platformDescription
        let screenBounds = UIScreen.main.bounds

        writeDisplayTrace(to: dir)

        let dualPosMeta: DatasetSampleMeta.DualPositionPilotMeta? = plan == nil && layout.isDual
            ? DatasetSampleMeta.DualPositionPilotMeta(
                enabled: true,
                axis: layout.axisString,
                mode: layout.rawValue,
                alternationScheme: schedule == .uncodedSteady ? "STEADY_SINGLE_SLOT" : "PER_ON_CHIP",
                deltaXMm: geom.deltaX,
                deltaYMm: geom.deltaY,
                upperOffsetYMm: geom.pos1Y,
                lowerOffsetYMm: geom.pos2Y,
                pos1OffsetXMm: geom.pos1X,
                pos1OffsetYMm: geom.pos1Y,
                pos2OffsetXMm: geom.pos2X,
                pos2OffsetYMm: geom.pos2Y,
                fixationOffsetXMm: geom.fixX,
                fixationOffsetYMm: geom.fixY,
                fixationTaskType: showReticle ? "DYNAMIC_RETICLE_500MS" : "NONE_PHANTOM",
                chipSlotMap: slots,
                switchElapsedMs: 0,
                switchHostTimeMs: startMs
            )
            : nil

        let benchtopMeta = DatasetSampleMeta.BenchtopExperimentMeta(
            enabled: true,
            protocolVersion: plan == nil ? "benchtop-v1.1.0" : "benchtop-spatial-v1.3",
            layout: plan?.code ?? layout.rawValue,
            isDualPosition: plan == nil && layout.isDual,
            codingSchedule: schedule.rawValue,
            aperturePreset: plan.map { "SPATIAL_D" + String(Int($0.diameterMm)) } ?? aperture.rawValue,
            diameterMm: aperture.diameterMm,
            requestedBaselineMm: plan == nil ? aperture.baselineMm : 0,
            actualBaselineMm: plan == nil ? actualBaseline : 0,
            equalFluxScaledToD24: equalFluxScaled,
            equalFluxLinearGain: linearGain,
            renderedPeakWhite: peakWhite,
            totalOnChips: slots.filter { $0 > 0 }.count,
            chipSlotMap: slots,
            cameraOffsetXMm: config.lightOffsetXMm,
            pos1OffsetXMm: plan?.lights.first?.xMm ?? geom.pos1X,
            pos1OffsetYMm: plan?.lights.first?.yMm ?? geom.pos1Y,
            pos2OffsetXMm: plan?.light(2)?.xMm ?? geom.pos2X,
            pos2OffsetYMm: plan?.light(2)?.yMm ?? geom.pos2Y,
            fixationOffsetXMm: geom.fixX,
            fixationOffsetYMm: geom.fixY,
            screenWidthPt: Double(screenBounds.width),
            screenHeightPt: Double(screenBounds.height),
            ptPerMm: plan?.ptPerMm ?? Self.datasetPtPerMm,
            allowNoFace: allowNoFace,
            targetType: targetType.rawValue,
            opticalProfile: targetType.isPhantom ? "phantom_nbk7" : "human_eye",
            stressStratum: stratum.rawValue,
            mechanicalDistanceCm: Double(targetDist.rawValue),
            mechanicalAngleDeg: mechAngle,
            repeatIndex: repeatIdx,
            showFixationReticle: showReticle,
            faceDetectedFrameCount: faceCount,
            totalRecordedFrameCount: recCount,
            recordingStartHostTimeMs: startMs,
            recordingEndHostTimeMs: nowMs
        )

        datasetActiveLightSlot = 0
        datasetCapturedGeometry = nil
        benchtopDisplayEvents.removeAll(keepingCapacity: true)

        videoRecorder.finishRawDataset(directory: dir) { [weak self] rawURL, videoFrameCount, videoWidth, videoHeight in
            Task { @MainActor [weak self] in
                guard let self = self else { return }
                let targetD = Double(targetDist.rawValue)
                let minD = distList.min() ?? targetD
                let maxD = distList.max() ?? targetD
                let meanD = distList.isEmpty ? targetD : (distList.reduce(0, +) / Double(distList.count))
                let maxErr = distList.map { abs($0 - targetD) }.max() ?? 0.0
                let createdMs = Int64(Date().timeIntervalSince1970 * 1000)
                let iso = ISO8601DateFormatter().string(from: Date())

                let meta = DatasetSampleMeta(
                    schemaVersion: plan == nil ? "dataset-v1.1" : "dataset-v1.3",
                    sampleId: sampleId,
                    subjectId: cleanSubject,
                    targetDistanceCm: targetDist.rawValue,
                    distanceToleranceCm: Double(Self.datasetDistanceToleranceCm),
                    glasses: glassesOpt.rawValue,
                    glassesLabel: glassesOpt.label,
                    durationSec: Int(Self.datasetDurationSec),
                    codingScheme: schedule.rawValue,
                    chipDurationMs: Self.datasetChipDurationMs,
                    stimulusDiameterMm: aperture.diameterMm,
                    searchRadiusFraction: Double(self.config.searchRadiusFraction),
                    deviceModel: hwModel,
                    platformName: plat,
                    clockDomain: "ProcessInfo.systemUptime",
                    sourceWidth: srcW,
                    sourceHeight: srcH,
                    videoWidth: videoWidth,
                    videoHeight: videoHeight,
                    cameraIntrinsics: .init(
                        fx: intr.fx,
                        fy: intr.fy,
                        cx: intr.cx,
                        cy: intr.cy,
                        lightOffsetXMm: plan?.fixationOffsetXMm ?? geom.pos1X,
                        lightOffsetYMm: plan?.fixationOffsetYMm ?? geom.pos1Y,
                        source: intrSource
                    ),
                    distanceStats: .init(
                        minCm: minD,
                        maxCm: maxD,
                        meanCm: meanD,
                        maxAbsErrorCm: maxErr
                    ),
                    videoFrameCount: videoFrameCount,
                    displayEventCount: events.count,
                    restartCount: 0,
                    createdAtMs: createdMs,
                    createdAtIso: iso,
                    prismInduction: nil,
                    dualPositionPilot: dualPosMeta,
                    distanceSource: resolvedDistSource,
                    eccentricRuler: nil,
                    benchtopExperiment: benchtopMeta, spatialPlan: plan
                )
                do {
                    try BenchRawArchive.export(directory: dir, metadata: meta)
                } catch {
                    NSLog("台架帧表导出失败 %@", error.localizedDescription)
                }

                let encoder = JSONEncoder()
                encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
                if let jsonData = try? encoder.encode(meta) {
                    try? jsonData.write(to: dir.appendingPathComponent("dataset_meta.json"), options: .atomic)
                }

                let bytes = Self.directoryByteSize(dir)
                let stored = StoredDatasetSample(
                    id: sampleId,
                    directory: dir,
                    meta: meta,
                    hasVideo: rawURL != nil,
                    hasVideoFrames: FileManager.default.fileExists(atPath: dir.appendingPathComponent("video_frames.jsonl").path),
                    hasDisplayEvents: FileManager.default.fileExists(atPath: dir.appendingPathComponent("display_events.jsonl").path),
                    totalBytes: bytes
                )
                self.datasetCompletedSample = stored
                self.datasetActiveSampleDir = nil
                self.datasetActiveSampleId = ""
                self.datasetPhase = .completed
                self.archiveWarning = CaptureArchiveCheck.warning(directory: dir, meta: meta)
                self.refreshDatasetSamples()
                if self.archiveWarning == nil { self.feedback.success() }
                else { self.feedback.play(.warning) }
            }
        }
    }

    private func handleDatasetCameraFrame(
        _ frame: FaceLandmarkFrame,
        intrinsics: LabCameraIntrinsics,
        nowMs: Int64,
        captureMeta: LabFrameCaptureMeta,
        pixelBuffer: CVPixelBuffer,
        rawDistCm: Float?
    ) {
        if datasetBenchtopModeEnabled {
            handleBenchtopCameraFrame(
                frame,
                intrinsics: intrinsics,
                nowMs: nowMs,
                captureMeta: captureMeta,
                pixelBuffer: pixelBuffer,
                rawDistCm: rawDistCm
            )
            return
        }
        let face = frame.faces.first
        let hasBinocularFace = (face?.leftEye != nil && face?.rightEye != nil)
        // 用两眼眼角中点的间距复核尺度。闭眼和不可见帧不提供有效距离票。
        func center(_ p: [(Float, Float)]) -> (Float, Float)? {
            guard p.count == 6 else { return nil }
            func length(_ a: Int, _ b: Int) -> Float {
                let x = p[a].0 - p[b].0, y = p[a].1 - p[b].1
                return (x*x + y*y).squareRoot()
            }
            let width = length(0,3)
            guard width > 1, length(1,5) + length(2,4) > 0.28 * width else { return nil }
            return ((p[0].0 + p[3].0) / 2, (p[0].1 + p[3].1) / 2)
        }
        var span: Float?
        if softRange, let l = center(face?.leftEye?.earPoints.map { ($0.x,$0.y) } ?? []),
           let r = center(face?.rightEye?.earPoints.map { ($0.x,$0.y) } ?? []) {
            let dx = l.0 - r.0, dy = l.1 - r.1
            let s = (dx*dx + dy*dy).squareRoot()
            if s.isFinite && s > 1 { span = s }
        }
        if intrinsics.isValid {
            datasetLastIntrinsics = intrinsics
            if !captureMeta.intrinsicsSource.isEmpty && captureMeta.intrinsicsSource != "UNKNOWN" {
                datasetLastIntrinsicsSource = captureMeta.intrinsicsSource
            }
        }
        datasetLastSourceSize = (Int(frame.sourceWidth), Int(frame.sourceHeight))

        switch datasetPhase {
        case .tapeGuide:
            // 贴纸条引导页不触发自动开录，仅刷新实时测距供观察
            datasetLiveDistanceCm = rawDistCm
            return

        case .arming:
            _ = engine.onFrameWithAudit(frame: frame, intrinsics: intrinsics, nowMs: nowMs, captureMeta: captureMeta)
            if let state = engine.live.value as? LabLiveState { live = state }
            let update: DatasetDistanceSupervisor.ArmUpdate
            if softRange {
                let (dist, valid) = rangeGate.arm(span == nil ? nil : rawDistCm, span: span, now: nowMs)
                if let d = dist, valid, rangeGate.progress >= 1 {
                    update = .readyToStart(distanceCm: d)
                } else {
                    let hint = valid ? "保持距离，自然眨眼" : (dist == nil ? "请正对镜头" : "靠近绿色范围，约 \(datasetTargetDistance.rawValue) cm")
                    update = .waiting(distanceCm: dist, inRange: valid, holdProgress: rangeGate.progress, hint: hint)
                }
            } else {
                update = datasetSupervisor.evaluateArming(faceDetected: hasBinocularFace, rawDistanceCm: rawDistCm, nowMs: nowMs)
            }
            switch update {
            case .waiting(let dist, let inRange, let progress, let hint):
                datasetLiveDistanceCm = dist
                datasetDistanceInRange = inRange
                datasetHoldProgress = progress
                datasetHint = hint
                if let speech = prompter.prompt(distance: dist, target: datasetTargetDistance.cm,
                                                inRange: inRange, nowMs: nowMs) {
                    feedback.speak(speech)
                }
            case .readyToStart(let dist):
                datasetLiveDistanceCm = dist
                datasetDistanceInRange = true
                datasetHoldProgress = 1.0
                beginDatasetAttempt(nowMs: nowMs)
            }

        case .probing, .recording:
            let probing = datasetPhase == .probing
            guard nowMs >= (probing ? probeStartMs : datasetRecordingStartMs) else { return }
            let quality = softRange ? rangeGate.sample(span == nil ? nil : rawDistCm, span: span, now: nowMs) : nil
            let check: DatasetDistanceSupervisor.RecordUpdate
            if let q = quality {
                if q.prompt { feedback.speak("请正对镜头，保持原来的距离", interrupt: false) }
                let d = q.distance ?? 0
                check = .ok(distanceCm: d, deltaCm: d - datasetTargetDistance.cm)
            } else {
                check = datasetSupervisor.evaluateRecording(faceDetected: hasBinocularFace, rawDistanceCm: rawDistCm)
            }
            switch check {
            case .abort(let reason, let speech):
                abortAndRestartDatasetCapture(reason: reason, speech: speech)
                return
            case .ok(let filteredDist, _):
                datasetLiveDistanceCm = filteredDist > 0 ? filteredDist : nil
                datasetDistanceInRange = quality?.usable ?? (abs(filteredDist - datasetTargetDistance.cm) <= Self.datasetDistanceToleranceCm)
                let prevIndex = probing ? probeFrameIndex : engine.lastLoggedFrameIndex
                let completed: LabSessionReport?
                if probing {
                    probeFrameIndex += 1
                    completed = nil
                } else {
                    if filteredDist > 0 { datasetDistanceSamples.append(Double(filteredDist)) }
                    if let yaw = face?.headPose?.yawDeg, yaw.isFinite {
                        datasetYawSamples.append(Double(yaw))
                    }
                    completed = engine.onFrameWithAudit(frame: frame, intrinsics: intrinsics, nowMs: nowMs, captureMeta: captureMeta)
                }
                let newIndex = probing ? probeFrameIndex : engine.lastLoggedFrameIndex
                let state = engine.live.value as? LabLiveState

                if newIndex > prevIndex {
                    let lCands = (face?.leftOptical?.reflexCandidates ?? []).map { ($0.point.x, $0.point.y) }
                    let rCands = (face?.rightOptical?.reflexCandidates ?? []).map { ($0.point.x, $0.point.y) }
                    let lCenter = face?.leftEye?.irisPoints.first
                    let rCenter = face?.rightEye?.irisPoints.first
                    let geom = datasetCapturedGeometry ?? datasetDualPositionGeometry()
                    let probeSlot = probing ? probeEvents.last(where: { $0.hostTimeMs <= nowMs })?.activeLightSlot : nil
                    let withinCode = trial == nil || nowMs - datasetRecordingStartMs < Int64(Self.datasetDurationSec) * 1000
                    let formalIntensity: Float = withinCode ? (state?.stimulusIntensity ?? renderedIntensity) : 0
                    let frameSlot: Int
                    if probing { frameSlot = probeSlot ?? 0 }
                    else if activePlan != nil { frameSlot = withinCode ? lastDisplayedSlot(nowMs) : 0 }
                    else { frameSlot = resolveDatasetLightSlot(elapsedMs: max(0, nowMs - datasetRecordingStartMs), intensity: formalIntensity) }
                    let frameIntensity: Float = probing || activePlan != nil ? (frameSlot > 0 ? 1 : 0) : formalIntensity
                    let (activeOffsetX, activeOffsetY) = lightOffsets(frameSlot, geom)
                    let telemetry = StrabismusLabVideoRecorder.DatasetFrameTelemetry(
                        hostTimeMs: nowMs,
                        sourceTimestampMs: captureMeta.sourceTimestampMs?.int64Value,
                        exposureSec: captureMeta.exposureSec?.doubleValue,
                        exposureLocked: captureMeta.exposureLocked,
                        distanceCm: filteredDist,
                        rawDistanceCm: rawDistCm,
                        fps: frame.fps,
                        yawDeg: face?.headPose?.yawDeg,
                        pitchDeg: face?.headPose?.pitchDeg,
                        rollDeg: face?.headPose?.rollDeg,
                        leftIrisX: lCenter?.x,
                        leftIrisY: lCenter?.y,
                        leftIrisDiameterPx: face?.leftEye?.irisDiameterPx,
                        rightIrisX: rCenter?.x,
                        rightIrisY: rCenter?.y,
                        rightIrisDiameterPx: face?.rightEye?.irisDiameterPx,
                        stimulusIntensity: frameIntensity,
                        stimulusCode: probing || !withinCode || activePlan != nil ? (frameSlot == 0 ? -1.0 : 1.0) : (state?.stimulusCode ?? 0.0),
                        stage: probing ? "PROBE" : (state?.stage.name ?? "NEAR_FIXATION"),
                        activeLightSlot: frameSlot,
                        activeLightOffsetXMm: activeOffsetX,
                        activeLightOffsetYMm: activeOffsetY,
                        distanceSource: datasetDistanceSource
                    )
                    observeCapture(pixelBuffer, telemetry, probing: probing, range: quality)
                    let recorder = probing ? probeRecorder : videoRecorder
                    recorder.appendFrame(
                        pixelBuffer,
                        frameIndex: newIndex,
                        timeMs: nowMs,
                        leftCandidates: lCands,
                        rightCandidates: rCands,
                        telemetry: telemetry
                    )
                }

                if probing { return }
                if let completed = completed {
                    finishDatasetCapture(report: completed)
                } else if let state = state {
                    live = state
                    if state.remainingSec > 0 && state.remainingSec <= 3 && state.remainingSec != lastRemainingSec {
                        lastRemainingSec = state.remainingSec
                        feedback.play(.count)
                    }
                }
            }

        case .saving, .completed:
            break
        }
    }

    private func resetFeedbackTrackers() {
        lastAnnouncedStage = .idle
        lastWaitingConfirm = false
        lastRemainingSec = -1
        lastCoverHolding = false
        lastCoverStepIndex = -1
        lastWarningSpokenMs = 0
    }
    private var displayedWarning: String?

    /// 只在持续问题第一次出现时读出。屏幕保留提示至恢复，不重复打断语音。
    private func announceTransition(_ state: LabLiveState, nowMs: Int64) {
        // 1) 进入新阶段准备确认页
        if state.stage != lastAnnouncedStage || (state.stageWaitingConfirm && !lastWaitingConfirm) {
            lastAnnouncedStage = state.stage
            displayedWarning = nil
            lastWaitingConfirm = state.stageWaitingConfirm
            lastRemainingSec = -1
            lastCoverHolding = false
            lastCoverStepIndex = -1
            if state.stageWaitingConfirm {
                // 切入新阶段准备页时先解锁 AE/AWB，让测光适应新姿态，稳态自动开始或点击开始后再锁定
                if fullScreenCoded {
                    fullScreenLockAtMs = nil
                    renderedIntensity = 0.5
                }
                camera.setExposureLocked(false)
                feedback.play(.phase)
                feedback.speak(state.stageBriefingBody.isEmpty ? state.stage.title : state.stageBriefingBody, interrupt: true)
            }
            return
        }
        // 进入采集态时再锁曝光和播报，准备状态不写入光码时钟。
        if lastWaitingConfirm && !state.stageWaitingConfirm {
            handleStageStarted(state, nowMs: nowMs)
            return
        }
        // 全屏不播放末段节拍、警示音、语音或震动，实际异常仍写入共享报告。
        guard !state.stageWaitingConfirm, !fullScreenCoded else { return }

        // 2) 定时阶段最后 3、2、1 秒倒计时节拍
        if state.remainingSec > 0 && state.remainingSec <= 3 && state.remainingSec != lastRemainingSec {
            lastRemainingSec = state.remainingSec
            feedback.play(.count)
        }

        // 3) 动态遮盖：报当前动作 -> 识别后播报“保持” -> 保持结束切下一步再播报下一动作
        if state.stage == .coverTest {
            if state.coverHolding && !lastCoverHolding {
                lastCoverHolding = true
                lastCoverStepIndex = state.coverStepIndex
                feedback.play(.confirm)
                feedback.speak("保持", interrupt: true)
            } else if !state.coverHolding && state.coverStepIndex != lastCoverStepIndex && !state.coverInstruction.isEmpty {
                lastCoverHolding = false
                lastCoverStepIndex = state.coverStepIndex
                feedback.play(.tick)
                feedback.speak(state.coverInstruction, interrupt: true)
            } else if !state.coverHolding && lastCoverHolding {
                lastCoverHolding = false
            }
        }

        let changed = displayedWarning != state.warning
        displayedWarning = state.warning
        if let warn = state.warning, changed && nowMs - lastWarningSpokenMs >= 4_500 {
            lastWarningSpokenMs = nowMs
            feedback.play(.warning)
            if config.codingScheme.usesTemporalCode {
                feedback.speak(warn, interrupt: false)
            } else if warn.contains("距离") {
                let cue = state.distanceCm < state.targetDistanceCm ? "距离偏近，请稍拿远一点" : "距离偏远，请稍拿近一点"
                feedback.speak(cue, interrupt: false)
            } else if warn.contains("头姿") || warn.contains("人脸") {
                feedback.speak("请正对手机", interrupt: false)
            }
        }
    }

    private func finishWithReport(_ report: LabSessionReport) {
        camera.setExposureLocked(false)
        restoreBrightness()
        let dir = activeSessionDir ?? sessionsRoot().appendingPathComponent(sanitize(report.sessionId), isDirectory: true)
        let patches = eyeJournal?.finish()
        eyeJournal = nil
        let recorder = guidedRecorder
        guidedRecorder = nil
        var status = LabCaptureStatus(requested: recorder != nil, engineFrames: Int(report.totalFrames))
        status.patchRequested = recorder != nil && report.config.codingScheme.usesTemporalCode
        status.patchFrames = patches?.count ?? 0
        status.patchComplete = !status.patchRequested ||
            (patches?.ok == true && status.patchFrames == status.engineFrames && status.engineFrames > 0)
        if !status.patchComplete { status.errors.append("eye_patches") }
        saveReport(report, in: dir, status: &status)
        status.finished = recorder == nil
        status.write(in: dir)
        archiveStatus = status
        let finished = report.guidedReport ? report.captureComplete : report.sessionStatus == .completed
        let fullScreenPatchFailure = report.config.stimulusLayout == .fullScreenCoded &&
            (!status.patchRequested || !status.patchComplete)
        let success = finished && status.summary && status.tables && !fullScreenPatchFailure
        if UIApplication.shared.applicationState == .active {
            feedback.play(success ? .complete : .warning)
            let cue: String
            if !status.summary || !status.tables { cue = "报告保存不完整，请检查存储空间。" }
            else if fullScreenPatchFailure { cue = "眼区保存不完整，请检查存储空间。" }
            else if success { cue = "采集完成，报告已保存。" }
            else if report.nearMetrics != nil { cue = "看近结果已保存，其他环节未完成。" }
            else { cue = "本次已结束，记录已保存。" }
            feedback.speak(cue, interrupt: true)
        }
        activeReport = report
        analyzing = false
        destination = .dashboard
        refreshHistory()
        if let recorder = recorder {
            let id = report.sessionId
            pendingRenders.insert(id)
            renderingVideo = true
            videoRenderProgress = 0.0
            recorder.finishAndRenderAnnotated(
                report: report,
                directory: dir,
                initialStatus: status,
                onProgress: { [weak self] p in
                    Task { @MainActor in
                        guard let self = self, self.activeReport?.sessionId == id, self.destination == .dashboard else { return }
                        self.videoRenderProgress = p
                    }
                },
                completion: { [weak self] origURL, annURL, result in
                    Task { @MainActor in
                        guard let self = self else { return }
                        self.pendingRenders.remove(id)
                        self.refreshHistory()
                        guard self.activeReport?.sessionId == id, self.destination == .dashboard else { return }
                        self.archiveStatus = result
                        self.originalVideoURL = origURL
                        self.annotatedVideoURL = annURL
                        self.renderingVideo = false
                        self.videoRenderProgress = 1.0
                        if result.saved && finished { self.feedback.success() }
                    }
                }
            )
        }
    }

    private func restoreBrightness() {
        fullScreenLockAtMs = nil
        UIApplication.shared.isIdleTimerDisabled = false
        if let b = savedBrightness {
            UIScreen.main.brightness = b
            savedBrightness = nil
        }
    }

    private func sessionsRoot() -> URL {
        let base = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
        let root = base.appendingPathComponent("StrabismusLab", isDirectory: true)
        try? FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        return root
    }

    private func saveReport(_ report: LabSessionReport, in dir: URL, status: inout LabCaptureStatus) {
        do {
            try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        } catch {
            status.errors.append("directory")
            return
        }
        func write(_ body: String, _ name: String) -> Bool {
            do {
                try body.write(to: dir.appendingPathComponent(name), atomically: true, encoding: .utf8)
                return true
            } catch { return false }
        }
        status.summary = write(report.toJson(pretty: true), "session_summary.json")
        let frames = write(report.toFramesJsonl(), "frames.jsonl")
        let display = write(report.toDisplayEventsJsonl(), "display_events.jsonl")
        let csv = write(report.toFramesCsv(), "frames.csv")
        status.tables = frames && display && csv
        if !status.summary { status.errors.append("summary") }
        if !frames { status.errors.append("frames") }
        if !display { status.errors.append("display") }
        if !csv { status.errors.append("csv") }
    }

    func refreshHistory() {
        historyLoading = true
        historyRefreshGeneration += 1
        let gen = historyRefreshGeneration
        let root = sessionsRoot()
        DispatchQueue.global(qos: .userInitiated).async {
            let fm = FileManager.default
            let dirs = (try? fm.contentsOfDirectory(at: root, includingPropertiesForKeys: nil)) ?? []
            var items: [StoredSession] = []
            items.reserveCapacity(dirs.count)
            for dir in dirs {
                let file = dir.appendingPathComponent("session_summary.json")
                guard let text = try? String(contentsOf: file, encoding: .utf8) else { continue }
                guard let report = LabSessionReport.companion.fromJsonOrNull(json: text) else { continue }
                let hasAnn = fm.fileExists(atPath: dir.appendingPathComponent("annotated.mp4").path)
                let hasOrig = fm.fileExists(atPath: dir.appendingPathComponent("original.mp4").path)
                items.append(StoredSession(
                    id: report.sessionId,
                    directory: dir,
                    report: report,
                    hasAnnotatedVideo: hasAnn,
                    hasOriginalVideo: hasOrig
                ))
            }
            let sorted = items.sorted { $0.report.createdAtMs > $1.report.createdAtMs }
            Task { @MainActor [weak self] in
                guard let self = self, self.historyRefreshGeneration == gen else { return }
                self.history = sorted
                self.historyLoading = false
            }
        }
    }

    private func uptimeMs() -> Int64 { Int64(ProcessInfo.processInfo.systemUptime * 1000) }
    private func sanitize(_ id: String) -> String {
        id.replacingOccurrences(of: "[^a-zA-Z0-9._-]", with: "_", options: .regularExpression)
    }

    /// 读取真实硬件机型标识（如 iPhone16,2），便于多机型物理几何参数与误差分层溯源。
    /// P0-2：灵动岛机型（iPhone 14 Pro 及后续 15/16/17 系列）前摄位于屏幕中线右侧 ~7.3 mm，
    /// 在非镜像相机坐标系（+x 指向相机右侧即屏幕左侧）中，屏幕中心白点横向离轴为 +7.3 mm（经 Blender 6m 看远双向校核确认）。
    static func defaultLightOffsetXMm(for modelId: String) -> Double {
        let dynamicIslandPrefixes = ["iPhone15,2", "iPhone15,3", "iPhone15,4", "iPhone15,5", "iPhone16,", "iPhone17,", "iPhone18,"]
        if dynamicIslandPrefixes.contains(where: { modelId.hasPrefix($0) }) {
            return 7.3
        }
        return 0.0
    }

    private static func hardwareModelIdentifier() -> String {
        var sysInfo = utsname()
        uname(&sysInfo)
        let mirror = Mirror(reflecting: sysInfo.machine)
        let id = mirror.children.reduce(into: "") { acc, elem in
            guard let val = elem.value as? Int8, val != 0 else { return }
            acc.append(Character(UnicodeScalar(UInt8(val))))
        }
        return id.isEmpty ? UIDevice.current.model : id
    }
}
