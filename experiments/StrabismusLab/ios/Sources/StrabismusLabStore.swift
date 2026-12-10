import AVFoundation
import EyeScreening
import Foundation
import Photos
import SwiftUI
import UIKit

enum LabDestination {
    case console, capture, dashboard, history, datasetSetup, datasetCapture
}

enum DatasetCapturePhase: Equatable {
    case tapeGuide, arming, recording, saving, completed
}

enum LabExportFormat: String, CaseIterable, Identifiable {
    case annotatedVideo, originalVideo, videoFramesJsonl, summaryJson, framesJsonl, displayEventsJsonl, framesCsv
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
    @Published var destination: LabDestination = .console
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
        includeCover: true,
        includePursuit: false,
        lightOffsetXMm: 0.0,
        lightOffsetYMm: 27.0,
        targetDistanceCm: 33.0,
        distanceToleranceCm: 3.0,
        autoStartWhenReady: false,
        reactionBufferMs: 500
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
        targetDistanceCm: 33.0, readyHoldProgress: 0, autoStartArmed: false,
        inReactionBuffer: false
    )
    @Published var showPreviewOverlay = true
    @Published var recordVideo = true
    @Published var cameraAuthorized = false
    @Published var cameraError: String?
    @Published var analyzing = false
    @Published var renderingVideo = false
    @Published var videoRenderProgress: Double = 0.0
    @Published var annotatedVideoURL: URL?
    @Published var originalVideoURL: URL?
    @Published var photoSaveBanner: String?
    @Published var activeReport: LabSessionReport?
    @Published var history: [StoredSession] = []
    @Published var renderedIntensity: Float = 1.0

    // MARK: - 快捷数据集采集状态（受试者 ID / 25cm·33cm / 裸眼·戴镜 / 可选三棱镜诱导真值）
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
    @Published var datasetDistanceSource: String = "IRIS_FALLBACK"
    @Published var datasetLiveTrueDepthCm: Float? = nil
    @Published var datasetLiveYawDeg: Float? = nil

    static let datasetPtPerMm: Double = 6.05
    static let datasetRulerStripWidthMm: Double = 10.0
    static let datasetDualPositionTargetDeltaXMm: Double = 39.0
    static let datasetFixationCueIntervalMs: Int64 = 500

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
        if datasetDualPositionMode == .symHorizontal {
            return datasetTargetDistance == .cm33 ? 24.0 : 22.0
        }
        return Self.recommendedStimulusDiameterMm(forDistanceCm: datasetTargetDistance.cm)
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
        let baseY = datasetLightOffsetYMm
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
        guard intensity > 0.5 else { return 0 }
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
    private var datasetTrueDepthFrameCount: Int = 0
    private var datasetTotalDistanceFrameCount: Int = 0
    private var datasetLastIntrinsics: LabCameraIntrinsics?
    private var datasetLastIntrinsicsSource: String = "UNKNOWN"
    private var datasetLastSourceSize: (Int, Int) = (0, 0)
    private var datasetRecordingStartMs: Int64 = 0
    private var datasetFixationCueStep: Int = -1
    private var datasetCapturedGeometry: DualPositionGeometry? = nil
    private var datasetRefreshGeneration: Int = 0
    private var historyRefreshGeneration: Int = 0
    private let hardwareModelId: String
    private let platformDescription: String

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
            gitCommit: "ios-bundle",
            clockDomain: "ProcessInfo.systemUptime",
            displayClockDomain: "ProcessInfo.systemUptime"
        )
        self.camera.onFrame = { [weak self] frame, intrinsics, nowMs, captureMeta, pixelBuffer, trueDepthCm, depthSource in
            Task { @MainActor in
                self?.handleCameraFrame(
                    frame,
                    intrinsics: intrinsics,
                    nowMs: nowMs,
                    captureMeta: captureMeta,
                    pixelBuffer: pixelBuffer,
                    trueDepthCm: trueDepthCm,
                    depthSource: depthSource
                )
            }
        }
        self.camera.onError = { [weak self] msg in
            Task { @MainActor in self?.cameraError = msg }
        }
        refreshHistory()
        refreshDatasetSamples()
        checkPermission()
    }

    func checkPermission() {
        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .authorized:
            cameraAuthorized = true
            camera.start(searchRadius: config.searchRadiusFraction)
        case .notDetermined:
            AVCaptureDevice.requestAccess(for: .video) { [weak self] granted in
                Task { @MainActor in
                    self?.cameraAuthorized = granted
                    if granted { self?.camera.start(searchRadius: self?.config.searchRadiusFraction ?? 0.80) }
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
        let runConfig = copyConfig(config, includePursuit: false)
        config = runConfig
        guard !runConfig.activeStages.isEmpty else { return }
        feedback.activateSession()
        savedBrightness = UIScreen.main.brightness
        UIScreen.main.brightness = 1.0
        UIApplication.shared.isIdleTimerDisabled = true
        resetFeedbackTrackers()

        let sessionId = engine.startSession(newConfig: runConfig, nowMs: uptimeMs())
        let dir = sessionsRoot().appendingPathComponent(sanitize(sessionId), isDirectory: true)
        activeSessionDir = dir
        annotatedVideoURL = nil
        originalVideoURL = nil
        photoSaveBanner = nil
        if recordVideo {
            videoRecorder.startSession(sessionId: sessionId, directory: dir)
        }
        let nextLive = engine.live.value as! LabLiveState
        live = nextLive
        destination = .capture
        announceTransition(nextLive, nowMs: uptimeMs())
    }

    func onDisplayTick() {
        guard destination == .capture || (destination == .datasetCapture && datasetPhase == .recording) else { return }
        let now = uptimeMs()
        let pair = engine.recordDisplayTick(hostTimeMs: now, screenBrightness: Double(UIScreen.main.brightness))
        let intensity = pair.first?.floatValue ?? 1.0
        renderedIntensity = intensity
        if destination == .datasetCapture && datasetPhase == .recording {
            let elapsedMs = max(0, now - datasetRecordingStartMs)
            datasetActiveLightSlot = resolveDatasetLightSlot(elapsedMs: elapsedMs, intensity: intensity)
            if datasetDualPositionMode.isEnabled {
                let step = Int(elapsedMs / Self.datasetFixationCueIntervalMs)
                if step != datasetFixationCueStep {
                    datasetFixationCueStep = step
                    datasetFixationCueIndex = nextDistinctFixationCue(excluding: datasetFixationCueIndex)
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

    func confirmStageReady() {
        let now = uptimeMs()
        engine.confirmStageReady(nowMs: now)
        let nextLive = engine.live.value as! LabLiveState
        live = nextLive
        handleStageStarted(nextLive)
    }

    /// 统一处理阶段真正开跑（手动确认或 25cm 稳态自动触发）时的锁曝光与精简语音播报。
    private func handleStageStarted(_ state: LabLiveState) {
        feedback.play(.start)
        lastWaitingConfirm = false
        lastRemainingSec = -1
        lastCoverHolding = false
        lastCoverStepIndex = -1
        switch state.stage {
        case .nearFixation:
            camera.setExposureLocked(true)
            feedback.speak("开始看近，盯住白点", interrupt: true)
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
        guard !analyzing else { return }
        feedback.tap()
        analyzing = true
        let report = engine.stopAndBuildReport(nowMs: uptimeMs())
        finishWithReport(report)
    }

    func cancelCapture() {
        feedback.tap()
        feedback.deactivateSession()
        camera.setExposureLocked(false)
        restoreBrightness()
        videoRecorder.cancelSession()
        if let cancelled = engine.cancelAndBuildReport(nowMs: uptimeMs(), reason: "USER_CANCELLED") {
            ensureSaved(cancelled)
            refreshHistory()
        }
        live = engine.live.value as! LabLiveState
        destination = .console
    }

    func backToConsole() {
        feedback.tap()
        feedback.stopSpeech()
        camera.setExposureLocked(false)
        restoreBrightness()
        engine.resetToIdle()
        live = engine.live.value as! LabLiveState
        destination = .console
    }

    func openHistory() {
        feedback.tap()
        destination = .history
        refreshHistory()
    }

    // MARK: - 快捷数据集采集流程（8s 完整 m-序列 + ±2 cm 严格距离监督 + 中断自动重来）

    func openDatasetSetup() {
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
        if datasetRulerModeEnabled && !datasetRulerTapeConfirmed {
            openRulerTapeGuide()
            return
        }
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

        datasetSupervisor = DatasetDistanceSupervisor(
            targetCm: datasetTargetDistance.cm,
            toleranceCm: Self.datasetDistanceToleranceCm
        )
        datasetPhase = .arming
        datasetLiveDistanceCm = nil
        datasetDistanceInRange = false
        datasetHoldProgress = 0.0
        datasetHint = datasetRulerModeEnabled
            ? "注视 \(datasetRulerTarget.detailLabel) · 保持 \(datasetTargetDistance.rawValue)±2 cm"
            : "请保持在 \(datasetTargetDistance.rawValue)±2 cm，到位自动开始"
        datasetRestartCount = 0
        datasetLastAbortReason = nil
        datasetDiplopiaSaveError = nil
        datasetActiveLightSlot = 0
        datasetCapturedGeometry = nil
        datasetCompletedSample = nil
        datasetDistanceSamples.removeAll(keepingCapacity: true)
        datasetYawSamples.removeAll(keepingCapacity: true)
        datasetTrueDepthFrameCount = 0
        datasetTotalDistanceFrameCount = 0
        datasetActiveSampleId = ""
        datasetActiveSampleDir = nil
        datasetLastIntrinsics = nil
        datasetLastIntrinsicsSource = "UNKNOWN"
        lastRemainingSec = -1
        destination = .datasetCapture
        if datasetRulerModeEnabled {
            feedback.speak("\(datasetRulerTarget.spokenPrompt)，保持 \(datasetTargetDistance.rawValue) 厘米", interrupt: true)
        } else {
            feedback.speak("请将手机保持在 \(datasetTargetDistance.rawValue) 厘米，到位后自动开始 8 秒采集", interrupt: true)
        }
    }

    func finishDatasetAndReturnToSetup() {
        feedback.tap()
        feedback.stopSpeech()
        camera.setExposureLocked(false)
        restoreBrightness()
        engine.resetToIdle()
        live = engine.live.value as! LabLiveState
        refreshDatasetSamples()
        destination = .datasetSetup
    }

    func cancelDatasetCapture() {
        feedback.tap()
        feedback.stopSpeech()
        camera.setExposureLocked(false)
        restoreBrightness()
        videoRecorder.cancelSession(removeDirectoryIfIncomplete: true)
        engine.resetToIdle()
        live = engine.live.value as! LabLiveState
        datasetActiveSampleDir = nil
        datasetActiveSampleId = ""
        datasetActiveLightSlot = 0
        datasetCapturedGeometry = nil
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
            items.reserveCapacity(dirs.count)
            for dir in dirs {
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
            let sorted = items.sorted { $0.meta.createdAtMs > $1.meta.createdAtMs }
            Task { @MainActor [weak self] in
                guard let self = self, self.datasetRefreshGeneration == gen else { return }
                self.datasetSamples = sorted
            }
        }
    }

    func exportAllDatasetZip(completion: @escaping (URL?) -> Void) {
        guard !datasetSamples.isEmpty, !datasetExportingZip else {
            completion(nil)
            return
        }
        feedback.tap()
        datasetExportingZip = true
        datasetExportError = nil
        let dirs = datasetSamples.map(\.directory)
        let stamp = Self.fileTimestampSlug()
        let outURL = FileManager.default.temporaryDirectory.appendingPathComponent("StrabismusDataset_\(stamp).zip")
        DispatchQueue.global(qos: .userInitiated).async {
            do {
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
        guard !datasetExportingZip else {
            completion(nil)
            return
        }
        feedback.tap()
        datasetExportingZip = true
        datasetExportError = nil
        let dir = sample.directory
        let outURL = FileManager.default.temporaryDirectory.appendingPathComponent("\(sanitize(sample.id)).zip")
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

    private func beginDatasetRecording(nowMs: Int64) {
        let cleanSubject = datasetSubjectId.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            ? "SUBJ-001"
            : datasetSubjectId.trimmingCharacters(in: .whitespacesAndNewlines)
        let prismSlug = (!datasetRulerModeEnabled && datasetPrismActive)
            ? "_p\(datasetPrismEye.shortCode)\(datasetPrismBase.rawValue)\(datasetPrismPowerPd)"
            : ""
        let rulerSlug = datasetRulerModeEnabled ? datasetRulerTarget.folderSlug : ""
        let dpSlug = datasetDualPositionMode.folderSlug
        let sampleId = "\(sanitize(cleanSubject))_\(datasetTargetDistance.folderTag)_\(datasetGlasses.rawValue)\(prismSlug)\(rulerSlug)\(dpSlug)_\(Self.fileTimestampSlug())"
        let dir = datasetRoot().appendingPathComponent(sampleId, isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)

        let dsStimulusMm = datasetStimulusDiameterMm
        let geom = datasetDualPositionGeometry()
        datasetCapturedGeometry = geom
        var noteParts: [String] = []
        if !datasetRulerModeEnabled, let pTag = datasetPrismSummaryTag { noteParts.append("PRISM:\(pTag)") }
        if datasetRulerModeEnabled { noteParts.append("RULER:\(datasetRulerTarget.rawValue)(\(datasetRulerTarget.nominalPd)PD)") }
        if datasetDualPositionMode.isEnabled { noteParts.append("DUAL_POS:\(datasetDualPositionMode.rawValue)") }
        let dsConfig = LabProtocolConfig(
            subjectId: cleanSubject,
            glassesState: datasetGlasses.label,
            lightingCondition: "",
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
            reactionBufferMs: 0
        )

        datasetActiveSampleId = sampleId
        datasetActiveSampleDir = dir
        datasetDistanceSamples.removeAll(keepingCapacity: true)
        datasetYawSamples.removeAll(keepingCapacity: true)
        datasetTrueDepthFrameCount = 0
        datasetTotalDistanceFrameCount = 0
        datasetLastAbortReason = nil
        datasetRecordingStartMs = nowMs
        datasetFixationCueStep = 0
        datasetFixationCueIndex = Int.random(in: 0..<4)
        datasetActiveLightSlot = resolveDatasetLightSlot(elapsedMs: 0, intensity: 1.0)
        lastRemainingSec = -1

        _ = engine.startSession(newConfig: dsConfig, nowMs: nowMs)
        engine.confirmStageReady(nowMs: nowMs)
        camera.setExposureLocked(true)
        videoRecorder.startSession(sessionId: sampleId, directory: dir, highQualityDatasetMode: true)
        datasetSupervisor.beginRecordingWindow()
        datasetPhase = .recording
        if let state = engine.live.value as? LabLiveState {
            live = state
        }
        feedback.stopSpeech()
        feedback.play(.start)
    }

    private func abortAndRestartDatasetCapture(reason: String, speech: String) {
        camera.setExposureLocked(false)
        videoRecorder.cancelSession(removeDirectoryIfIncomplete: true)
        engine.resetToIdle()
        if let state = engine.live.value as? LabLiveState {
            live = state
        }
        datasetActiveSampleDir = nil
        datasetActiveSampleId = ""
        datasetDistanceSamples.removeAll(keepingCapacity: true)
        datasetYawSamples.removeAll(keepingCapacity: true)
        datasetTrueDepthFrameCount = 0
        datasetTotalDistanceFrameCount = 0
        datasetRestartCount += 1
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
        feedback.speak("采集完成", interrupt: true)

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
        let tdCount = datasetTrueDepthFrameCount
        let totDistCount = datasetTotalDistanceFrameCount
        let resolvedDistSource: String = (tdCount > 0 && tdCount * 2 >= max(1, totDistCount)) ? "TRUEDEPTH" : "IRIS_FALLBACK"
        let geom = datasetCapturedGeometry ?? datasetDualPositionGeometry()
        let dualPosMeta: DatasetSampleMeta.DualPositionPilotMeta? = datasetDualPositionMode.isEnabled
            ? DatasetSampleMeta.DualPositionPilotMeta(
                enabled: true,
                axis: datasetDualPositionMode.axisString,
                mode: datasetDualPositionMode.rawValue,
                alternationScheme: "PER_ON_CHIP",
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
                chipSlotMap: DatasetDualPositionMode.perOnChipSlotMap,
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
        let displayCount = report.displayEvents.count
        let hwModel = hardwareModelId
        let plat = platformDescription

        // 同步写入 KMP 引擎基线产物，便于电脑端离线脚本直接做基线对比
        try? report.toJson(pretty: true).write(to: dir.appendingPathComponent("session_summary.json"), atomically: true, encoding: .utf8)
        try? report.toFramesJsonl().write(to: dir.appendingPathComponent("frames.jsonl"), atomically: true, encoding: .utf8)
        try? report.toDisplayEventsJsonl().write(to: dir.appendingPathComponent("display_events.jsonl"), atomically: true, encoding: .utf8)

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
                    schemaVersion: "dataset-v1",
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
                    eccentricRuler: rulerMeta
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
                if rulerEnabledNow {
                    self.datasetRulerCompletedTargets.insert(rulerTargetNow)
                }
                self.datasetCompletedSample = stored
                self.datasetActiveSampleDir = nil
                self.datasetActiveSampleId = ""
                self.datasetPhase = .completed
                self.refreshDatasetSamples()
                self.feedback.success()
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
            eccentricRuler: m.eccentricRuler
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

    /// 优先使用 TrueDepth 硬件红外实测距离（±0.3 cm，不受 MediaPipe 虹膜误差或眼镜缩像影响），不可用时无感回退至虹膜直径测距。
    private func resolveInstantDistanceCm(
        trueDepthCm: Float?,
        frame: FaceLandmarkFrame,
        intrinsics: LabCameraIntrinsics
    ) -> (cm: Float?, source: String) {
        if let td = trueDepthCm, td.isFinite, td > 8, td < 120 {
            return (td, "TRUEDEPTH")
        }
        return (computeInstantDistanceCm(frame: frame, intrinsics: intrinsics), "IRIS_FALLBACK")
    }

    private func computeInstantDistanceCm(frame: FaceLandmarkFrame, intrinsics: LabCameraIntrinsics) -> Float? {
        guard let face = frame.faces.first else { return nil }
        var diameters: [Float] = []
        if let ld = face.leftEye?.irisDiameterPx, ld > 0 { diameters.append(ld) }
        if let rd = face.rightEye?.irisDiameterPx, rd > 0 { diameters.append(rd) }
        guard !diameters.isEmpty, intrinsics.isValid else { return nil }
        let avgPx = diameters.reduce(0, +) / Float(diameters.count)
        let focalPx = Float((intrinsics.fx + intrinsics.fy) * 0.5)
        let dist = DepthFromIris.shared.distanceCm(irisDiameterPx: avgPx, focalLengthPx: focalPx)
        return (dist.isFinite && dist > 8 && dist < 120) ? dist : nil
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
        df.dateFormat = "yyyyMMdd_HHmmss"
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
        annotatedVideoURL = FileManager.default.fileExists(atPath: ann.path) ? ann : nil
        originalVideoURL = FileManager.default.fileExists(atPath: orig.path) ? orig : nil
        photoSaveBanner = nil
        activeReport = report
        destination = .dashboard
    }

    func deleteSession(_ id: String) {
        feedback.tap()
        let dir = sessionsRoot().appendingPathComponent(sanitize(id), isDirectory: true)
        try? FileManager.default.removeItem(at: dir)
        refreshHistory()
    }

    func exportURL(for report: LabSessionReport, format: LabExportFormat) -> URL? {
        let dir = ensureSaved(report)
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
        pixelBuffer: CVPixelBuffer,
        trueDepthCm: Float?,
        depthSource: String
    ) {
        datasetLiveTrueDepthCm = trueDepthCm
        datasetLiveYawDeg = frame.faces.first?.headPose?.yawDeg
        if destination == .datasetCapture {
            handleDatasetCameraFrame(
                frame,
                intrinsics: intrinsics,
                nowMs: nowMs,
                captureMeta: captureMeta,
                pixelBuffer: pixelBuffer,
                trueDepthCm: trueDepthCm,
                depthSource: depthSource
            )
            return
        }

        let prevIndex = engine.lastLoggedFrameIndex
        let completed = engine.onFrameWithAudit(frame: frame, intrinsics: intrinsics, nowMs: nowMs, captureMeta: captureMeta)
        let newIndex = engine.lastLoggedFrameIndex
        let latestState = engine.live.value as? LabLiveState
        let resolvedDist = resolveInstantDistanceCm(trueDepthCm: trueDepthCm, frame: frame, intrinsics: intrinsics)
        datasetDistanceSource = resolvedDist.source
        if recordVideo && destination == .capture && newIndex > prevIndex {
            let face = frame.faces.first
            let lCands = (face?.leftOptical?.reflexCandidates ?? []).map { ($0.point.x, $0.point.y) }
            let rCands = (face?.rightOptical?.reflexCandidates ?? []).map { ($0.point.x, $0.point.y) }
            let lCenter = face?.leftEye?.irisPoints.first
            let rCenter = face?.rightEye?.irisPoints.first
            let rawDistCm = resolvedDist.cm
            let telemetry = StrabismusLabVideoRecorder.DatasetFrameTelemetry(
                hostTimeMs: nowMs,
                sourceTimestampMs: captureMeta.sourceTimestampMs?.int64Value,
                exposureSec: captureMeta.exposureSec?.doubleValue,
                exposureLocked: captureMeta.exposureLocked,
                distanceCm: rawDistCm ?? latestState?.distanceCm ?? 0,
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
                stimulusIntensity: latestState?.stimulusIntensity ?? renderedIntensity,
                stimulusCode: latestState?.stimulusCode ?? 0.0,
                stage: latestState?.stage.name,
                trueDepthCm: trueDepthCm,
                distanceSource: resolvedDist.source
            )
            videoRecorder.appendFrame(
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
            if destination == .datasetSetup {
                datasetLiveDistanceCm = resolvedDist.cm ?? (state.distanceCm > 0 ? state.distanceCm : nil)
            }
            if destination == .capture {
                announceTransition(state, nowMs: nowMs)
            }
        }
    }

    private func handleDatasetCameraFrame(
        _ frame: FaceLandmarkFrame,
        intrinsics: LabCameraIntrinsics,
        nowMs: Int64,
        captureMeta: LabFrameCaptureMeta,
        pixelBuffer: CVPixelBuffer,
        trueDepthCm: Float?,
        depthSource: String
    ) {
        let face = frame.faces.first
        let hasBinocularFace = (face?.leftEye != nil && face?.rightEye != nil)
        let resolvedDist = resolveInstantDistanceCm(trueDepthCm: trueDepthCm, frame: frame, intrinsics: intrinsics)
        let rawDistCm = resolvedDist.cm
        datasetDistanceSource = resolvedDist.source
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
            let update = datasetSupervisor.evaluateArming(
                faceDetected: hasBinocularFace,
                rawDistanceCm: rawDistCm,
                nowMs: nowMs
            )
            switch update {
            case .waiting(let dist, let inRange, let progress, let hint):
                datasetLiveDistanceCm = dist
                datasetDistanceInRange = inRange
                datasetHoldProgress = progress
                datasetHint = hint
            case .readyToStart(let dist):
                datasetLiveDistanceCm = dist
                datasetDistanceInRange = true
                datasetHoldProgress = 1.0
                beginDatasetRecording(nowMs: nowMs)
            }

        case .recording:
            let check = datasetSupervisor.evaluateRecording(faceDetected: hasBinocularFace, rawDistanceCm: rawDistCm)
            switch check {
            case .abort(let reason, let speech):
                abortAndRestartDatasetCapture(reason: reason, speech: speech)
                return
            case .ok(let filteredDist, _):
                datasetLiveDistanceCm = filteredDist
                datasetDistanceInRange = abs(filteredDist - datasetTargetDistance.cm) <= Self.datasetDistanceToleranceCm
                datasetDistanceSamples.append(Double(filteredDist))
                datasetTotalDistanceFrameCount += 1
                if resolvedDist.source == "TRUEDEPTH" {
                    datasetTrueDepthFrameCount += 1
                }
                if let yaw = face?.headPose?.yawDeg, yaw.isFinite {
                    datasetYawSamples.append(Double(yaw))
                }

                let prevIndex = engine.lastLoggedFrameIndex
                let completed = engine.onFrameWithAudit(frame: frame, intrinsics: intrinsics, nowMs: nowMs, captureMeta: captureMeta)
                let newIndex = engine.lastLoggedFrameIndex
                let state = engine.live.value as? LabLiveState

                if newIndex > prevIndex {
                    let lCands = (face?.leftOptical?.reflexCandidates ?? []).map { ($0.point.x, $0.point.y) }
                    let rCands = (face?.rightOptical?.reflexCandidates ?? []).map { ($0.point.x, $0.point.y) }
                    let lCenter = face?.leftEye?.irisPoints.first
                    let rCenter = face?.rightEye?.irisPoints.first
                    let geom = datasetCapturedGeometry ?? datasetDualPositionGeometry()
                    let frameIntensity = state?.stimulusIntensity ?? renderedIntensity
                    let frameSlot = resolveDatasetLightSlot(elapsedMs: max(0, nowMs - datasetRecordingStartMs), intensity: frameIntensity)
                    let activeOffsetX: Double? = frameSlot == 1 ? geom.pos1X : (frameSlot == 2 ? geom.pos2X : nil)
                    let activeOffsetY: Double? = frameSlot == 1 ? geom.pos1Y : (frameSlot == 2 ? geom.pos2Y : nil)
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
                        stimulusCode: state?.stimulusCode ?? 0.0,
                        stage: state?.stage.name ?? "NEAR_FIXATION",
                        activeLightSlot: frameSlot,
                        activeLightOffsetXMm: activeOffsetX,
                        activeLightOffsetYMm: activeOffsetY,
                        trueDepthCm: trueDepthCm,
                        distanceSource: resolvedDist.source
                    )
                    videoRecorder.appendFrame(
                        pixelBuffer,
                        frameIndex: newIndex,
                        timeMs: nowMs,
                        leftCandidates: lCands,
                        rightCandidates: rCands,
                        telemetry: telemetry
                    )
                }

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

    /// 统一驱动各阶段语音播报、倒计时音效、遮盖识别反馈与异常提醒（带防刷屏冷却）。
    private func announceTransition(_ state: LabLiveState, nowMs: Int64) {
        // 1) 进入新阶段准备确认页
        if state.stage != lastAnnouncedStage {
            lastAnnouncedStage = state.stage
            lastWaitingConfirm = state.stageWaitingConfirm
            lastRemainingSec = -1
            lastCoverHolding = false
            lastCoverStepIndex = -1
            if state.stageWaitingConfirm {
                // 切入新阶段准备页时先解锁 AE/AWB，让测光适应新姿态，稳态自动开始或点击开始后再锁定
                camera.setExposureLocked(false)
                feedback.play(.phase)
                feedback.speak(state.stageBriefingBody.isEmpty ? state.stage.title : state.stageBriefingBody, interrupt: true)
            }
            return
        }
        // 1b) 25cm 稳态自动从准备态进入采集态：同步锁曝光与播报开跑提示
        if lastWaitingConfirm && !state.stageWaitingConfirm {
            handleStageStarted(state)
            return
        }
        guard !state.stageWaitingConfirm else { return }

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

        // 4) 距离或头姿异常提醒（至少间隔 4.5 秒，避免吵闹）
        if let warn = state.warning, nowMs - lastWarningSpokenMs >= 4_500 {
            lastWarningSpokenMs = nowMs
            feedback.play(.warning)
            if warn.contains("距离") {
                let target: Float = state.targetDistanceCm
                let cue = state.distanceCm < target ? "距离偏近，请稍拿远一点" : "距离偏远，请稍拿近一点"
                feedback.speak(cue, interrupt: false)
            } else if warn.contains("头姿") {
                feedback.speak("请摆正头部，正对屏幕", interrupt: false)
            } else if warn.contains("人脸") {
                feedback.speak("未检测到人脸，请居中对准镜头", interrupt: false)
            }
        }
    }

    private func finishWithReport(_ report: LabSessionReport) {
        camera.setExposureLocked(false)
        restoreBrightness()
        feedback.play(.complete)
        feedback.speak("采集完成，正在生成科研报告和四联诊断视频。", interrupt: true)
        let dir = ensureSaved(report)
        activeReport = report
        analyzing = false
        destination = .dashboard

        if recordVideo {
            renderingVideo = true
            videoRenderProgress = 0.0
            videoRecorder.finishAndRenderAnnotated(
                report: report,
                directory: dir,
                onProgress: { [weak self] p in
                    Task { @MainActor in self?.videoRenderProgress = p }
                },
                completion: { [weak self] origURL, annURL in
                    Task { @MainActor in
                        self?.originalVideoURL = origURL
                        self?.annotatedVideoURL = annURL
                        self?.renderingVideo = false
                        self?.videoRenderProgress = 1.0
                        self?.feedback.success()
                        self?.refreshHistory()
                    }
                }
            )
        } else {
            refreshHistory()
        }
    }

    private func restoreBrightness() {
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

    @discardableResult
    private func ensureSaved(_ report: LabSessionReport) -> URL {
        let dir = sessionsRoot().appendingPathComponent(sanitize(report.sessionId), isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        try? report.toJson(pretty: true).write(to: dir.appendingPathComponent("session_summary.json"), atomically: true, encoding: .utf8)
        try? report.toFramesJsonl().write(to: dir.appendingPathComponent("frames.jsonl"), atomically: true, encoding: .utf8)
        try? report.toDisplayEventsJsonl().write(to: dir.appendingPathComponent("display_events.jsonl"), atomically: true, encoding: .utf8)
        try? report.toFramesCsv().write(to: dir.appendingPathComponent("frames.csv"), atomically: true, encoding: .utf8)
        return dir
    }

    func refreshHistory() {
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
                let report = LabSessionReport.companion.fromJson(json: text)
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
