package com.zkyjss.eyeproject.strabismuslab

import com.zkyjss.eyeproject.core.domain.BlinkDetector
import com.zkyjss.eyeproject.core.domain.DepthFromIris
import com.zkyjss.eyeproject.core.model.EyeLandmarks
import com.zkyjss.eyeproject.core.model.FaceLandmarkFrame
import com.zkyjss.eyeproject.core.model.Point2f
import com.zkyjss.eyeproject.feature.services.CoverDetector
import com.zkyjss.eyeproject.feature.services.IrisBlinkGate
import com.zkyjss.eyeproject.feature.services.ScreeningDistanceTracker
import com.zkyjss.eyeproject.feature.services.StrabismusProtocol
import com.zkyjss.eyeproject.feature.services.VisionEye
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** 实时界面渲染状态（预览取景仪与黑屏采集舞台共用）。 */
data class LabLiveState(
    val stage: LabStage = LabStage.IDLE,
    val stageIndex: Int = 0,
    val totalStages: Int = 2,
    val remainingSec: Int = 0,
    val stageProgress: Float = 0f,
    /** 仅首轮近距允许稳态自动开始。可选对照和失败重试等待确认。 */
    val stageWaitingConfirm: Boolean = false,
    val farWaitingConfirm: Boolean = false,
    val stageBriefingTitle: String = "",
    val stageBriefingBody: String = "",
    val prompt: String = "保持正面平视，距离约 25 cm",
    val warning: String? = null,
    val faceDetected: Boolean = false,
    val distanceCm: Float = 0f,
    val distanceOk: Boolean = false,
    val fps: Float = 0f,
    val yawDeg: Float? = null,
    val pitchDeg: Float? = null,
    val rollDeg: Float? = null,
    val sourceWidth: Int = 0,
    val sourceHeight: Int = 0,
    val leftIrisCenter: Point2f? = null,
    val rightIrisCenter: Point2f? = null,
    val leftIrisDiameterPx: Float = 0f,
    val rightIrisDiameterPx: Float = 0f,
    val leftVisibilityContrast: Float? = null,
    val rightVisibilityContrast: Float? = null,
    val leftCandidates: List<LabCandidateSummary> = emptyList(),
    val rightCandidates: List<LabCandidateSummary> = emptyList(),
    val stimulusIntensity: Float = 1f,
    val stimulusCode: Double = 1.0,
    val pursuitTargetX: Float = 0.5f,
    val pursuitTargetY: Float = 0.5f,
    val coverStepIndex: Int = 0,
    val coverStepTotal: Int = 4,
    val coverInstruction: String = "",
    val coverHolding: Boolean = false,
    val capturedFrames: Int = 0,
    val validFrames: Int = 0,
    val searchRadiusFraction: Float = 0.80f,
    val targetDistanceCm: Float = 25f,
    val readyHoldProgress: Float = 0f,
    val autoStartArmed: Boolean = false,
    val recoveringDistance: Boolean = false,
    val inReactionBuffer: Boolean = false,
    val retryAvailable: Boolean = false,
    val screenPatternMask: Int = 0,
    val alignmentGuide: ClinicalGuide? = null,
    val countdownSec: Int = 0,
) {
    val poseReady: Boolean get() = abs(yawDeg ?: 0f) <= 20f && abs(rollDeg ?: 0f) <= 18f &&
        abs(pitchDeg ?: 0f) <= (if (stage == LabStage.FAR_FIXATION) 30f else 22f)
    val readyForCapture: Boolean get() = faceDetected && poseReady && distanceOk && distanceCm > 0
    val readinessMessage: String get() = when {
        !faceDetected || distanceCm <= 0 -> "请正对手机，露出双眼"
        !poseReady -> "请摆正头部"
        !distanceOk -> if (distanceCm < targetDistanceCm) "请把手机稍微拿远" else "请把手机稍微靠近"
        autoStartArmed -> "保持稳定，即将自动开始"
        else -> "位置合适"
    }
}

/**
 * StrabismusLab 双端共用科研采集与分析引擎（v0.9）。
 * 集成：
 * - v0.8 双向主动光码解调 + 双眼/跨阶段硬件延迟共享先验 + 稳定 ON 帧门控过滤；
 * - 3D 球面角膜镜光学反演（离轴光源物理偏置补偿 + 大角度球面非线性 + 虹膜连线 Roll 旋正）；
 * - 遮盖/去遮盖双向毫秒级拐点回溯 + 显斜（遮盖对侧眼）/ 隐斜·IXT（去遮盖同侧眼）动力学曲线；
 * - 400ms 窗口平滑追踪速度相关（抗关键点 33ms 帧间抖动）。
 */
class StrabismusLabEngine(
    private val platformName: String = "Android",
    private val deviceModel: String = "",
) {
    private val _live = MutableStateFlow(LabLiveState())
    val live: StateFlow<LabLiveState> = _live.asStateFlow()

    private val distanceTracker = ScreeningDistanceTracker()
    // 临床和全屏引导用短窗，正式录制仍走原跟踪器。
    private var screenAlignment: ClinicalAlignment? = null
    private var screenPressedMs = -1L
    val screenBufferStartMs: Long get() = if (screenPressedMs < 0) -1L else screenPressedMs + ClinicalS1.COUNTDOWN_MS
    internal var alignmentWindow: AlignmentMedian? = null
    private val distanceBlinkGate = IrisBlinkGate()
    private var lastDistanceMs: Long? = null
    private var blinkPaused = false
    private val coverDetector = CoverDetector()

    private var config = LabProtocolConfig()
    private var stages: List<LabStage> = config.activeStages
    private var currentStageIdx = -1
    private var sessionId = ""
    private var sessionStartMs = 0L
    private var stageConfirmMs = 0L
    private var stageBufferMs = 0L
    private var stageStartMs = 0L
    private var stageWaiting = false
    private var readyHoldStartMs: Long? = null
    private var frameCounter = 0
    private var validFrameCounter = 0
    private var nasalSign = 1f
    private var lastSourceW = 0
    private var lastSourceH = 0
    private var lastIntrinsics: LabCameraIntrinsics? = null
    private val fpsSamples = mutableListOf<Double>()

    // 科研冻结与离线复算审计上下文
    private var auditAppVersion = ""
    private var auditGitCommit = ""
    private var auditClockDomain = "unknown"
    private var auditDisplayClockDomain = "unknown"
    private var lastIntrinsicsSource = "UNKNOWN"
    private var lastMirrored = false
    private var lastCropNote = ""
    private var lastExposureSource = "FPS_APPROX"
    private var droppedFramesTotal = 0
    private val exposureSamplesSec = mutableListOf<Double>()
    private val exposureLockedStages = mutableSetOf<String>()

    /** 配置本机安装包版本、Git 提交与时钟口径，供归档报告完整溯源。 */
    fun configureAuditContext(
        appVersion: String,
        gitCommit: String = "",
        clockDomain: String = "unknown",
        displayClockDomain: String = clockDomain,
    ) {
        auditAppVersion = appVersion
        auditGitCommit = gitCommit
        auditClockDomain = clockDomain
        auditDisplayClockDomain = displayClockDomain
    }

    private data class CoverActionSpec(
        val label: String,
        val covered: VisionEye?,
        val uncovered: VisionEye?,
        val holdMs: Long,
    )

    /** 紧凑双侧遮盖-去遮盖序列（4 步，总保持 5.8s ≈ 实操 9–10s）：动作 -> 识别后播报“保持” -> 保持结束播报下一步。 */
    private val coverSteps = listOf(
        CoverActionSpec("请遮住右眼", VisionEye.RIGHT, null, 1_500L),
        CoverActionSpec("移开遮盖，双眼注视", null, VisionEye.RIGHT, 1_400L),
        CoverActionSpec("请遮住左眼", VisionEye.LEFT, null, 1_500L),
        CoverActionSpec("移开遮盖，双眼注视", null, VisionEye.LEFT, 1_400L),
    )

    companion object {
        private const val REACTION_BUFFER_REASON = "反应缓冲期"
    }

    private data class RecordedCoverMark(
        val index: Int,
        val label: String,
        val covered: VisionEye?,
        val uncovered: VisionEye?,
        val eventTimeMs: Long,
        val confirmedAtMs: Long,
        val source: String,
    )

    private var coverIndex = 0
    private var coverHoldStartMs = 0L
    private var coverHolding = false
    private var coverActionWaitStartMs = 0L
    private val codedCover = CodedCover()
    private val acceptedPairs = mutableMapOf<LabStage, Pair<CornealCodeV8Result?, CornealCodeV8Result?>>()
    private val priorAttempts = mutableListOf<Pair<LabStage, List<LabDisplayEvent>>>()
    private var guided = false
    private var research = false
    private val attempts = mutableListOf<LabStageAttempt>()
    private val cues = mutableListOf<LabActionCue>()
    private val guard = LabCaptureGuard()
    private var coverEvidence = LabCoverEvidence()
    private var firstAttemptIndex = 0
    private var nearAnalysis: LabNearAnalysis.Result? = null
    private var fixedPlan: LabFixedPlan? = null
    private var fullScreenPlan: LabFullScreenPlan? = null
    private var fixedReview: LabFixedReview? = null
    private var fixedCamera: LabCameraIntrinsics? = null
    /** 双端在同一个显示回调里取灯位与亮度，不能用回调次数推算灯次。 */
    var activeFixedSlot: Int = 0
        private set
    var activeScreenPatternMask: Int = 0
        private set
    private var stopReason: String? = null
    private var distanceRecovery = false
    private var distanceBadSince: Long? = null
    private var glareStage: LabStage? = null
    private var retryPrompt: String? = null
    private val glintWatch = GlintWatch()
    private val coverMarks = mutableListOf<RecordedCoverMark>()

    private val stageDisplayEvents = mutableMapOf<LabStage, MutableList<LabDisplayEvent>>()
    private val stageLeftObs = mutableMapOf<LabStage, MutableList<GlintObservationFrame>>()
    private val stageRightObs = mutableMapOf<LabStage, MutableList<GlintObservationFrame>>()
    private val stageStartTimesSec = mutableMapOf<LabStage, Double>()
    private val stageDurationsSec = mutableMapOf<LabStage, Double>()
    private val frameLogs = mutableListOf<LabFrameLog>()
    private val rejectionCounts = mutableMapOf<String, Int>()
    private val pursuitSamples = mutableListOf<PursuitSample>()

    private data class PursuitSample(
        val timeMs: Long,
        val segment: Int,
        val targetX: Double,
        val targetY: Double,
        val leftX: Double,
        val leftY: Double,
        val rightX: Double,
        val rightY: Double,
    )

    /** 最近一次写入帧日志的帧号（供视频录制器把视频帧与 report.frames 精确一一对应）。 */
    val lastLoggedFrameIndex: Int get() = frameCounter
    val lastLoggedStage: LabStage? get() = frameLogs.lastOrNull()?.stage
    val lastFixedSlot: Int? get() = frameLogs.lastOrNull()?.displaySlotAtCallback
    val lastFixedXMm: Double? get() = fixedPlan?.fixationXMm?.takeIf { (lastFixedSlot ?: 0) > 0 }
    val lastFixedYMm: Double? get() = lastFixedSlot?.takeIf { it > 0 }?.let { fixedPlan?.yMm(it) }

    fun noteGuidanceReplay(nowMs: Long, message: String) {
        if (research && stageWaiting) cues += LabActionCue(nowMs, message, source = "REPLAY")
    }

    /** 仅在用户开启诊断录像时由平台取走。与视频编码队列解耦，失败帧也保留真实输入。 */
    fun eyePatchRecord(frame: FaceLandmarkFrame): String? {
        val row = frameLogs.lastOrNull() ?: return null
        if (!research || !row.stage.usesOpticalStimulus) return null
        val face = frame.faces.singleOrNull()
        fun encode(p: com.zkyjss.eyeproject.core.model.NormalizedEyePatch?): String {
            if (p == null || !p.halfRadius.isFinite() || p.size * p.size != p.pixels.size) return "null"
            val base64 = kotlin.io.encoding.Base64.encode(p.pixels)
            return """{"size":${p.size},"halfRadius":${p.halfRadius},"gray8":"$base64"}"""
        }
        val left = encode(face?.leftOptical?.normalizedPatch)
        val right = encode(face?.rightOptical?.normalizedPatch)
        return """{"engineFrameIndex":${row.index},"stage":"${row.stage.name}","hostTimeMs":${row.timestampMs},"left":$left,"right":$right}"""
    }

    fun updatePreviewConfig(newConfig: LabProtocolConfig) {
        if (_live.value.stage != LabStage.IDLE) return
        config = newConfig
        val targetDist = newConfig.targetDistanceCm.coerceIn(18f, 45f)
        _live.value = _live.value.copy(
            searchRadiusFraction = newConfig.searchRadiusFraction,
            totalStages = max(1, newConfig.activeStages.size),
            targetDistanceCm = targetDist,
            prompt = "保持正面平视，距离约 ${targetDist.toInt()} cm",
        )
    }

    /** 常规交互入口启用分段重测。独立数据集与明暗对照需保留原始失败样本。 */
    fun startGuidedSession(newConfig: LabProtocolConfig, nowMs: Long): String =
        beginSession(newConfig, nowMs, useGuidance = true, useResearch = false)

    /** 独立研究版的引导采集。旧调用方、台架和原始数据集使用各自原有的入口。 */
    fun startResearchSession(newConfig: LabProtocolConfig, nowMs: Long): String =
        beginSession(newConfig, nowMs, useGuidance = true, useResearch = true)

    /** 科研版全屏编码映光。该入口不复用局部白点的固定灯位分析。 */
    fun startFullScreenCodedSession(newConfig: LabProtocolConfig, nowMs: Long): String {
        val cfg = newConfig.copy(
            stimulusLayout = LabStimulusLayout.FULL_SCREEN_CODED,
            codingScheme = LabCodingScheme.M_SEQUENCE,
            chipDurationMs = 125L,
            targetDistanceCm = ClinicalS1.TARGET_CM,
            distanceToleranceCm = ClinicalS1.TOLERANCE_CM,
            includeNear = true,
            nearDurationSec = 8,
            includeFar = false,
            includeCover = false,
            includePursuit = false,
            autoStartWhenReady = false,
            reactionBufferMs = ClinicalS1.BUFFER_MS,
        )
        return beginSession(cfg, nowMs, useGuidance = true, useResearch = true)
    }

    /** 显式开启固定固视看近，对照组只改发光点的位置。台架、临床和自定义协议不走这个入口。 */
    fun startFixedNearSession(newConfig: LabProtocolConfig, nowMs: Long, dual: Boolean, pilotMask: Int = 0): String {
        val pilot = LabPilot.next(newConfig.subjectId, pilotMask)
        require(newConfig.subjectId.isNotBlank() && !LabPilot.invalidId(newConfig.subjectId))
        require(pilot == null || pilot.ready(newConfig.glassesState))
        val plan = LabFixedPlan(pilot?.dual ?: dual, newConfig.lightOffsetXMm, pilot?.index ?: 0)
        val cfg = newConfig.copy(
            stimulusLayout = LabStimulusLayout.POINT,
            subjectId = if (pilot != null) newConfig.subjectId.trim().uppercase() else newConfig.subjectId.trim(),
            codingScheme = LabCodingScheme.M_SEQUENCE, chipDurationMs = plan.chipMs.toLong(),
            stimulusDiameterMm = plan.diameterMm, fixationDotDiameterMm = 2.8,
            lightOffsetYMm = plan.fixationYMm, targetDistanceCm = 33f, distanceToleranceCm = 3f, searchRadiusFraction = .8f,
            includeNear = true, nearDurationSec = 8, includeFar = false, includePursuit = false,
            includeCover = pilot == null && newConfig.includeCover,
        )
        return beginSession(cfg, nowMs, useGuidance = true, useResearch = true, fixed = plan)
    }

    fun startSession(newConfig: LabProtocolConfig, nowMs: Long): String =
        beginSession(newConfig, nowMs, useGuidance = false, useResearch = false)

    private fun beginSession(
        newConfig: LabProtocolConfig, nowMs: Long, useGuidance: Boolean, useResearch: Boolean, fixed: LabFixedPlan? = null,
    ): String {
        fixedPlan = fixed
        fullScreenPlan = newConfig.stimulusLayout.takeIf { it == LabStimulusLayout.FULL_SCREEN_CODED }
            ?.let { LabFullScreenPlan() }
        fixedReview = null
        fixedCamera = null
        activeFixedSlot = 0
        activeScreenPatternMask = 0
        guided = useGuidance && newConfig.codingScheme.usesTemporalCode
        research = useResearch && guided
        attempts.clear()
        nearAnalysis = null
        stopReason = null
        acceptedPairs.clear()
        priorAttempts.clear()
        glareStage = null
        config = newConfig
        stages = newConfig.activeStages.ifEmpty { listOf(LabStage.NEAR_FIXATION) }
        sessionId = "${newConfig.subjectId.ifBlank { "LAB" }}_$nowMs"
        sessionStartMs = nowMs
        currentStageIdx = 0
        frameCounter = 0
        validFrameCounter = 0
        lastIntrinsics = null
        lastIntrinsicsSource = "UNKNOWN"
        lastMirrored = false
        lastCropNote = ""
        lastExposureSource = "FPS_APPROX"
        droppedFramesTotal = 0
        exposureSamplesSec.clear()
        exposureLockedStages.clear()
        fpsSamples.clear()
        stageDisplayEvents.clear()
        stageLeftObs.clear()
        stageRightObs.clear()
        stageStartTimesSec.clear()
        stageDurationsSec.clear()
        frameLogs.clear()
        rejectionCounts.clear()
        pursuitSamples.clear()
        coverMarks.clear()
        codedCover.clear()
        distanceTracker.clear()
        alignmentWindow?.clear()
        coverDetector.clear()

        enterStage(stages[0], nowMs)
        return sessionId
    }

    private fun stageRunningPrompt(stage: LabStage): String {
        val distInt = config.targetDistanceCm.coerceIn(18f, 45f).toInt()
        return when (stage) {
            LabStage.NEAR_FIXATION -> when {
                fullScreenPlan != null -> "台架采集中 · 保持 $distInt cm"
                fixedPlan != null -> "一直看蓝色小点 · 保持 $distInt cm"
                config.codingScheme == LabCodingScheme.DARK -> "保持正视"
                else -> "盯住灯中央的小点 · 保持 $distInt cm"
            }
            LabStage.FAR_FIXATION -> "越屏注视 6 m 远目标 · 手机稳在 $distInt cm"
            LabStage.COVER_TEST -> coverSteps.getOrNull(coverIndex)?.label ?: "动态遮盖"
            LabStage.PURSUIT -> "头部不动，双眼平滑跟随橙点"
            else -> ""
        }
    }

    private fun stageNominalDurationSec(stage: LabStage): Int = when (stage) {
        LabStage.NEAR_FIXATION -> config.nearDurationSec
        LabStage.FAR_FIXATION -> config.farDurationSec
        LabStage.PURSUIT -> config.pursuitDurationSec
        else -> 0
    }

    /** 通用阶段确认入口：受试者阅读完当前环节说明并摆好距离后点击确认，进入反应缓冲（默认 0.5s）后正式开始计测。 */
    fun confirmStageReady(nowMs: Long) {
        val stage = _live.value.stage
        if (!stageWaiting || stage == LabStage.IDLE || stage == LabStage.COMPLETED) return
        if (distanceRecovery) return
        screenAlignment?.let { alignment ->
            if (screenPressedMs < 0 && alignment.canPress(_live.value, nowMs)) {
                screenPressedMs = nowMs
                cues += LabActionCue(nowMs, "开始倒计时")
            }
            refreshAlignment(nowMs)
            return
        }
        beginBuffer(nowMs)
    }

    // 显示和相机都能推进倒计时。缓冲起点锚定按键时刻，不累加回调延迟。
    private fun refreshAlignment(nowMs: Long) {
        val alignment = screenAlignment ?: return
        if (!stageWaiting) return
        if (screenPressedMs >= 0 && nowMs >= screenBufferStartMs) {
            beginBuffer(screenBufferStartMs)
            return
        }
        val live = _live.value
        val seconds = if (screenPressedMs < 0) 0 else ClinicalS1.countdown((nowMs - screenPressedMs).coerceAtLeast(0))
        val guide = if (screenPressedMs < 0 && !alignment.fresh(nowMs)) {
            ClinicalGuide("等待相机画面", false, -1f, "— cm")
        } else alignment.guide(live)
        if (live.alignmentGuide != guide || seconds != live.countdownSec) {
            _live.value = live.copy(alignmentGuide = guide, countdownSec = seconds)
        }
    }

    private fun beginBuffer(nowMs: Long) {
        val stage = _live.value.stage
        stageWaiting = false
        retryPrompt = null
        distanceBadSince = null
        glintWatch.clear()
        readyHoldStartMs = null
        stageBufferMs = config.reactionBufferMs.coerceIn(0L, 2_000L)
        stageConfirmMs = nowMs
        stageStartMs = nowMs + stageBufferMs
        stageStartTimesSec[stage] = stageStartMs / 1000.0
        coverActionWaitStartMs = stageStartMs
        if (stage == LabStage.COVER_TEST) coverDetector.clear()
        if (research) cues += LabActionCue(nowMs, stageRunningPrompt(stage))
        val inBuffer = stageBufferMs > 0L
        _live.value = _live.value.copy(
            stageWaitingConfirm = false,
            countdownSec = 0, alignmentGuide = null,
            retryAvailable = false,
            farWaitingConfirm = false,
            readyHoldProgress = 0f,
            autoStartArmed = false, recoveringDistance = false,
            inReactionBuffer = inBuffer,
            remainingSec = stageNominalDurationSec(stage),
            stageProgress = 0f,
            prompt = if (inBuffer) "进入状态中，请保持注视…" else stageRunningPrompt(stage),
        )
    }

    /** 兼容旧看远确认入口。 */
    fun confirmFarReady(nowMs: Long) = confirmStageReady(nowMs)

    /** 遮盖识别超时或实验需要手动标记下一步时使用，明确记录 source = MANUAL。 */
    fun manualAdvanceCover(nowMs: Long) {
        if (guided) return
        if (_live.value.stage != LabStage.COVER_TEST) return
        if (coverIndex >= coverSteps.size) return
        val spec = coverSteps[coverIndex]
        coverMarks += RecordedCoverMark(coverIndex, spec.label, spec.covered, spec.uncovered, nowMs, nowMs, "MANUAL")
        coverIndex++
        coverHolding = false
        coverActionWaitStartMs = nowMs
        if (coverIndex >= coverSteps.size) {
            advanceStage(nowMs)
        } else {
            _live.value = _live.value.copy(
                coverStepIndex = coverIndex,
                coverInstruction = coverSteps[coverIndex].label,
                coverHolding = false,
            )
        }
    }

    fun skipCurrentStage(nowMs: Long) {
        val stage = _live.value.stage
        if (stage == LabStage.IDLE || stage == LabStage.COMPLETED) return
        if (research) {
            stopReason = "SKIPPED_${stage.name}"
            recordAttempt(stage, nowMs, "SKIPPED", stopReason)
        }
        advanceStage(nowMs)
    }

    fun stopAndBuildReport(nowMs: Long): LabSessionReport {
        val current = _live.value.stage
        val stoppedEarly = current != LabStage.IDLE && current != LabStage.COMPLETED
        if (stoppedEarly) {
            val startSec = stageStartTimesSec[current] ?: (stageStartMs / 1000.0)
            stageDurationsSec[current] = max(0.5, nowMs / 1000.0 - startSec)
        }
        if (research && stoppedEarly) recordAttempt(current, nowMs, "STOPPED", "USER_STOPPED")
        val status = if (stoppedEarly || stopReason != null) LabSessionStatus.STOPPED_EARLY else LabSessionStatus.COMPLETED
        val reason = if (stoppedEarly) "USER_STOPPED_AT_${current.name}" else stopReason
        val report = buildReport(nowMs, status = status, terminationReason = reason)
        _live.value = _live.value.copy(
            stage = LabStage.COMPLETED,
            remainingSec = 0,
            stageProgress = 1f,
            prompt = "采集完成，正在呈现分析工作台",
            warning = null,
        )
        return report
    }

    /**
     * 取消/中断当前采集并生成可追溯的 CANCELLED 归档报告（保留已采帧、丢帧与显示事件时间线）。
     * 若尚未开始有效会话则返回 null。
     */
    fun cancelAndBuildReport(nowMs: Long, reason: String = "USER_CANCELLED"): LabSessionReport? {
        val current = _live.value.stage
        if (sessionId.isBlank() || current == LabStage.IDLE) {
            resetToIdle()
            return null
        }
        if (current != LabStage.COMPLETED) {
            val startSec = stageStartTimesSec[current] ?: (stageStartMs / 1000.0)
            stageDurationsSec[current] = max(0.0, nowMs / 1000.0 - startSec)
            if (research) recordAttempt(current, nowMs, "CANCELLED", reason)
        }
        val report = buildReport(
            endMs = nowMs,
            status = LabSessionStatus.CANCELLED,
            terminationReason = "${reason}_AT_${current.name}",
        )
        resetToIdle()
        return report
    }

    fun resetToIdle() {
        fixedPlan = null
        fullScreenPlan = null
        if (screenAlignment != null) alignmentWindow = null
        screenAlignment = null
        screenPressedMs = -1L
        fixedCamera = null
        fixedReview = null
        activeFixedSlot = 0
        activeScreenPatternMask = 0
        currentStageIdx = -1
        stageWaiting = false
        readyHoldStartMs = null
        coverHolding = false
        stageLeftObs.clear()
        stageRightObs.clear()
        val targetDist = config.targetDistanceCm.coerceIn(18f, 45f)
        _live.value = LabLiveState(
            totalStages = max(1, config.activeStages.size),
            prompt = "保持正面平视，距离约 ${targetDist.toInt()} cm",
            searchRadiusFraction = config.searchRadiusFraction,
            targetDistanceCm = targetDist,
        )
    }

    private fun activeCodingScheme(stage: LabStage): LabCodingScheme =
        if (stage.continuousTracking) LabCodingScheme.STEADY else config.codingScheme

    /** 显示刷新帧回调（由 Compose / SwiftUI 60Hz 帧时钟触发），写入真实绘制时间戳供 v0.8 解调。 */
    fun recordDisplayTick(hostTimeMs: Long, screenBrightness: Double = 1.0): Pair<Float, Double> {
        val stage = _live.value.stage
        val plan = fixedPlan.takeIf { stage == LabStage.NEAR_FIXATION }
        activeFixedSlot = 0
        activeScreenPatternMask = 0
        if (fixedPlan != null && (stage == LabStage.IDLE || stage == LabStage.COMPLETED)) return 0f to -1.0
        if (fullScreenPlan != null && (stage == LabStage.IDLE || stage == LabStage.COMPLETED)) return 0f to -1.0
        if (stageWaiting) refreshAlignment(hostTimeMs)
        if (stageWaiting || hostTimeMs < stageStartMs) {
            if (plan != null) activeFixedSlot = 1
            if (fullScreenPlan != null && stage == LabStage.NEAR_FIXATION) {
                if (_live.value.screenPatternMask != 0) {
                    _live.value = _live.value.copy(screenPatternMask = 0)
                }
                // 缓冲期采用 0.5 灰阶。实际发光亮度和锁曝效果仍需实测。
                return if (!stageWaiting) 0.5f to 0.0 else 0f to 0.0
            }
            return 1f to 1.0
        }
        val elapsedSec = max(0.0, (hostTimeMs - stageStartMs) / 1000.0)
        val chipSec = config.chipDurationMs / 1000.0
        val cover = stage == LabStage.COVER_TEST
        val chip = if (cover) ((hostTimeMs-stageStartMs)/CodedCover.CHIP_MS).toInt() else (elapsedSec / chipSec).toInt()
        val isFullScreenNear = fullScreenPlan != null && stage == LabStage.NEAR_FIXATION
        if (isFullScreenNear) {
            if (chip !in 0 until fullScreenPlan!!.chips) {
                if (_live.value.screenPatternMask != 0) {
                    _live.value = _live.value.copy(screenPatternMask = 0)
                }
                return 0f to -1.0
            }
            activeScreenPatternMask = fullScreenPlan!!.mask(chip)
        }
        if (plan != null) {
            if (chip !in plan.slots.indices) return 0f to -1.0
            activeFixedSlot = plan.slot(chip)
        }
        val scheme = activeCodingScheme(stage)
        val code = when {
            isFullScreenNear -> 1.0
            cover -> if (CodedCover.high(chip)) 1.0 else -1.0
            else -> StimulusCodeV8.codeValue(elapsedSec, chipSec, scheme)
        }
        val intensity = when {
            isFullScreenNear -> 1.0
            cover -> 1.0
            else -> StimulusCodeV8.intensity(elapsedSec, chipSec, scheme)
        }
        if (cover) codedCover.display(hostTimeMs,chip)
        val events = stageDisplayEvents.getOrPut(stage) { mutableListOf() }
        val hostSec = hostTimeMs / 1000.0
        if (events.isEmpty() || events.last().hostTimeSec < hostSec - 0.004) {
            events += LabDisplayEvent(
                hostTimeSec = hostSec,
                callbackHostTimeSec = hostSec,
                intensity = intensity,
                code = code,
                chip = chip,
                elapsedSec = elapsedSec,
                screenBrightness = screenBrightness,
                activeLightSlot = plan?.let { activeFixedSlot },
                activeLightOffsetXMm = plan?.fixationXMm?.takeIf { activeFixedSlot > 0 },
                activeLightOffsetYMm = plan?.yMm(activeFixedSlot)?.takeIf { activeFixedSlot > 0 },
                screenPatternProtocol = fullScreenPlan?.protocolId,
                screenPatternMask = activeScreenPatternMask,
            )
        }
        if (isFullScreenNear && (_live.value.screenPatternMask != activeScreenPatternMask || _live.value.inReactionBuffer)) {
            _live.value = _live.value.copy(screenPatternMask = activeScreenPatternMask, inReactionBuffer = false)
        }
        return intensity.toFloat() to code
    }

    /** 兼容旧单焦距签名：自动构造主点在图像中心的近似内参，并叠加配置中的光源物理偏置。 */
    fun onFrame(frame: FaceLandmarkFrame, focalLengthPx: Float, nowMs: Long): LabSessionReport? {
        val f = focalLengthPx.toDouble()
        val intrinsics = LabCameraIntrinsics(
            fx = f,
            fy = f,
            cx = frame.sourceWidth * 0.5,
            cy = frame.sourceHeight * 0.5,
            lightOffsetXMm = config.lightOffsetXMm,
            lightOffsetYMm = config.lightOffsetYMm,
        )
        return onFrameWithAudit(frame, intrinsics, nowMs, captureMeta = null)
    }

    /** 末帧要执行验码。平台可在这一帧暂停投递，离开界面线程完成计算。 */
    fun analysisDue(nowMs: Long): Boolean {
        if (!research || stageWaiting) return false
        val stage = _live.value.stage
        if (stage != LabStage.NEAR_FIXATION && stage != LabStage.FAR_FIXATION) return false
        return nowMs - stageStartMs >= 1000L * stageNominalDurationSec(stage)
    }

    /** 完整内参入口（向后兼容签名）。 */
    fun onFrameWithIntrinsics(frame: FaceLandmarkFrame, intrinsics: LabCameraIntrinsics, nowMs: Long): LabSessionReport? =
        onFrameWithAudit(frame, intrinsics, nowMs, captureMeta = null)

    /** 预览、录制和快捷数据集共用的单帧 RGB 测距。原始虹膜点与光学反演尺度保持不变。 */
    fun instantDistanceCm(frame: FaceLandmarkFrame, intrinsics: LabCameraIntrinsics): Float {
        val face = frame.faces.singleOrNull() ?: return 0f
        if (!intrinsics.isValid) return 0f
        val cover = _live.value.stage == LabStage.COVER_TEST
        fun visibleEye(eye: EyeLandmarks?, visibility: Float?): EyeLandmarks? {
            if (!cover || eye == null) return eye
            val ear = BlinkDetector.ear(eye.earPoints) ?: 1f
            return eye.takeIf { (visibility ?: 10f) >= 8f && ear >= 0.16f }
        }
        val diameters = DepthFromIris.diametersPx(
            visibleEye(face.leftEye, face.leftOptical?.irisVisibilityContrast),
            visibleEye(face.rightEye, face.rightOptical?.irisVisibilityContrast),
        )
        if (diameters.isEmpty()) return 0f
        val focal = ((intrinsics.fx + intrinsics.fy) * 0.5).toFloat()
        return DepthFromIris.distanceCm(diameters.average().toFloat(), focal).takeIf { it > 8f && it < 120f } ?: 0f
    }

    /** 完整内参 + 单帧硬件采集审计元数据入口（实测曝光、源时间戳、内参来源、镜像与丢帧计数）。 */
    fun onFrameWithAudit(
        frame: FaceLandmarkFrame,
        intrinsics: LabCameraIntrinsics,
        nowMs: Long,
        captureMeta: LabFrameCaptureMeta? = null,
    ): LabSessionReport? {
        screenAlignment?.let { alignment ->
            if (!alignment.observe(frame, nowMs, screenPressedMs < 0)) return null
            if (screenPressedMs >= 0) {
                if (!stageWaiting && nowMs < screenBufferStartMs) return null
                refreshAlignment(nowMs)
            }
        }
        val mergedIntrinsics = intrinsics.copy(
            lightOffsetXMm = config.lightOffsetXMm,
            lightOffsetYMm = config.lightOffsetYMm,
        )
        if (mergedIntrinsics.isValid) lastIntrinsics = mergedIntrinsics
        if (captureMeta != null) {
            if (captureMeta.intrinsicsSource.isNotBlank() && captureMeta.intrinsicsSource != "UNKNOWN") {
                lastIntrinsicsSource = captureMeta.intrinsicsSource
            }
            lastMirrored = captureMeta.mirrored
            if (captureMeta.cropNote.isNotBlank()) lastCropNote = captureMeta.cropNote
        }
        val face = frame.faces.singleOrNull()
        lastSourceW = frame.sourceWidth
        lastSourceH = frame.sourceHeight
        if (frame.fps.isFinite() && frame.fps > 1f) fpsSamples += frame.fps.toDouble()

        val leftEye = face?.leftEye
        val rightEye = face?.rightEye
        val leftOpt = face?.leftOptical
        val rightOpt = face?.rightOptical
        val pose = face?.headPose
        val leftEar = leftEye?.let { BlinkDetector.ear(it.earPoints) }
        val rightEar = rightEye?.let { BlinkDetector.ear(it.earPoints) }

        val stage = _live.value.stage
        // 只保护常规交互测距。研究数据集与校验仍保留每一帧的原始 RGB 距离。
        val blinking = guided && distanceBlinkGate.blinking(nowMs, face, stage == LabStage.COVER_TEST && !stageWaiting)
        val lastDistance = lastDistanceMs
        val wasPaused = blinkPaused
        blinkPaused = blinking && lastDistance != null && nowMs - lastDistance in 0L..IrisBlinkGate.MAX_HOLD_MS
        val rawDist = if (blinking) 0f else instantDistanceCm(frame, mergedIntrinsics)
        val distCm = if (blinkPaused) {
            0f
        } else if (rawDist in 10f..100f) {
            if (wasPaused && lastDistance != null) {
                val gap = nowMs - lastDistance
                if (gap in 1L..CoverDetector.MAX_FRAME_GAP_MS) {
                    readyHoldStartMs = readyHoldStartMs?.plus(gap)
                    distanceBadSince = distanceBadSince?.plus(gap)
                } else {
                    readyHoldStartMs = null
                    distanceBadSince = null
                }
            }
            lastDistanceMs = nowMs
            distanceTracker.add(nowMs, rawDist)
            (if (stageWaiting) alignmentWindow?.observe(nowMs, rawDist) else null)
                ?: distanceTracker.estimate(nowMs)?.distanceCm ?: rawDist
        } else {
            // 当前帧失距或超出跟踪范围时，不沿用上一次测得的合格距离。
            lastDistanceMs = null
            distanceTracker.clear()
            alignmentWindow?.clear()
            rawDist
        }
        val targetDist = config.targetDistanceCm.coerceIn(18f, 45f)
        val distTol = config.distanceToleranceCm.coerceIn(1.5f, 8f)
        val distOk = distCm in (targetDist - distTol)..(targetDist + distTol)

        val leftCands = leftOpt?.reflexCandidates.orEmpty().map {
            LabCandidateSummary(it.point.x, it.point.y, it.contrast, it.snr, it.diameterPx, it.quality, it.brightness, it.shapeScore)
        }
        val rightCands = rightOpt?.reflexCandidates.orEmpty().map {
            LabCandidateSummary(it.point.x, it.point.y, it.contrast, it.snr, it.diameterPx, it.quality, it.brightness, it.shapeScore)
        }

        if (stage == LabStage.IDLE || stage == LabStage.COMPLETED) {
            if (blinkPaused) return null
            _live.value = _live.value.copy(
                faceDetected = leftEye != null && rightEye != null,
                distanceCm = distCm,
                distanceOk = distOk,
                targetDistanceCm = targetDist,
                fps = frame.fps,
                yawDeg = pose?.yawDeg,
                pitchDeg = pose?.pitchDeg,
                rollDeg = pose?.rollDeg,
                sourceWidth = frame.sourceWidth,
                sourceHeight = frame.sourceHeight,
                leftIrisCenter = leftEye?.irisPoints?.firstOrNull(),
                rightIrisCenter = rightEye?.irisPoints?.firstOrNull(),
                leftIrisDiameterPx = leftEye?.irisDiameterPx ?: 0f,
                rightIrisDiameterPx = rightEye?.irisDiameterPx ?: 0f,
                leftVisibilityContrast = leftOpt?.irisVisibilityContrast,
                rightVisibilityContrast = rightOpt?.irisVisibilityContrast,
                leftCandidates = leftCands,
                rightCandidates = rightCands,
                searchRadiusFraction = config.searchRadiusFraction,
            )
            return null
        }

        if (stageWaiting) {
            if (blinkPaused) {
                refreshAlignment(nowMs)
                return null
            }
            val pitchLimitWait = if (stage == LabStage.FAR_FIXATION) 30f else 22f
            val waitPoseOk = pose == null || (abs(pose.yawDeg) <= 20f && abs(pose.pitchDeg) <= pitchLimitWait && abs(pose.rollDeg) <= 18f)
            val canAutoStart = distanceRecovery || (retryPrompt == null && config.autoStartWhenReady &&
                stage != LabStage.FAR_FIXATION && !(research && stage == LabStage.COVER_TEST))
            val eyesVisible = stage != LabStage.COVER_TEST || !distanceRecovery ||
                ((leftOpt?.irisVisibilityContrast ?: 0f) >= 8f && (rightOpt?.irisVisibilityContrast ?: 0f) >= 8f)
            val readyNow = leftEye != null && rightEye != null && eyesVisible && distOk && waitPoseOk
            val holdTargetMs = when {
                distanceRecovery -> 700L
                research -> 1_600L
                currentStageIdx <= 0 -> 800L
                else -> 1_200L
            }
            var holdProgress = 0f
            if (canAutoStart && readyNow) {
                val startHold = readyHoldStartMs ?: nowMs.also { readyHoldStartMs = it }
                val heldMs = max(0L, nowMs - startHold)
                holdProgress = (heldMs.toFloat() / holdTargetMs).coerceIn(0f, 1f)
                if (heldMs >= holdTargetMs) {
                    distanceRecovery = false
                    confirmStageReady(nowMs)
                    return null
                }
            } else {
                readyHoldStartMs = null
            }
            _live.value = _live.value.copy(
                faceDetected = leftEye != null && rightEye != null,
                distanceCm = distCm,
                distanceOk = distOk,
                targetDistanceCm = targetDist,
                stageBriefingBody = if (distanceRecovery) distanceMessage(distCm, targetDist, distOk, eyesVisible && waitPoseOk)
                    else _live.value.stageBriefingBody,
                readyHoldProgress = holdProgress,
                autoStartArmed = canAutoStart,
                fps = frame.fps,
                yawDeg = pose?.yawDeg,
                pitchDeg = pose?.pitchDeg,
                rollDeg = pose?.rollDeg,
                leftIrisDiameterPx = leftEye?.irisDiameterPx ?: 0f,
                rightIrisDiameterPx = rightEye?.irisDiameterPx ?: 0f,
                leftCandidates = leftCands,
                rightCandidates = rightCands,
            )
            refreshAlignment(nowMs)
            return null
        }

        if (captureMeta != null) {
            droppedFramesTotal += max(0, captureMeta.droppedSincePrev)
            if (captureMeta.exposureLocked) exposureLockedStages += stage.name
        }
        val measuredExposure = captureMeta?.exposureSec?.takeIf { it.isFinite() && it in 0.0001..0.25 }
        val approxExposure = 1.0 / max(20.0, frame.fps.toDouble().takeIf { it.isFinite() && it > 10.0 } ?: 30.0) * 0.6
        val effectiveExposureSec = measuredExposure ?: approxExposure
        val frameExposureSource = if (measuredExposure != null) {
            captureMeta?.exposureSource?.takeIf { it.isNotBlank() } ?: "MEASURED"
        } else {
            "FPS_APPROX"
        }
        lastExposureSource = frameExposureSource
        if (fixedPlan != null && stage == LabStage.NEAR_FIXATION && fixedCamera == null) {
            // 冻结确认时的内参，后来的重新对焦或遮盖帧不影响前六秒。
            fixedCamera = mergedIntrinsics
        }

        // 反应缓冲期（默认前 0.5s）：给受试者收手、锁瞳与进入状态的时间，此段帧保持 1:1 视频同步与硬件丢帧审计，但不参与任何分析计算
        val screenNear = fullScreenPlan != null && stage == LabStage.NEAR_FIXATION
        if (nowMs < stageStartMs) {
            frameCounter++
            val bufferLevel = if (screenNear) 0.5 else if (stage.usesOpticalStimulus) 1.0 else 0.0
            val bufferCode = if (screenNear) 0.0 else bufferLevel
            val leftCenterBuf = leftEye?.irisPoints?.firstOrNull()
            val rightCenterBuf = rightEye?.irisPoints?.firstOrNull()
            val leftNormBuf = leftEye?.toNormalized()
            val rightNormBuf = rightEye?.toNormalized()
            frameLogs += LabFrameLog(
                index = frameCounter,
                timestampMs = nowMs,
                elapsedSec = max(0.0, (nowMs - sessionStartMs) / 1000.0),
                stage = stage,
                valid = false,
                rejectionReason = REACTION_BUFFER_REASON,
                distanceCm = distCm,
                fps = frame.fps,
                yawDeg = pose?.yawDeg,
                pitchDeg = pose?.pitchDeg,
                rollDeg = pose?.rollDeg,
                stimulusIntensity = bufferLevel,
                stimulusCode = bufferCode,
                exposureLocked = if (screenNear) captureMeta?.exposureLocked else null,
                leftIrisX = leftCenterBuf?.x,
                leftIrisY = leftCenterBuf?.y,
                leftIrisDiameterPx = leftEye?.irisDiameterPx,
                leftEar = leftEar,
                leftVisibilityContrast = leftOpt?.irisVisibilityContrast,
                rightIrisX = rightCenterBuf?.x,
                rightIrisY = rightCenterBuf?.y,
                rightIrisDiameterPx = rightEye?.irisDiameterPx,
                rightEar = rightEar,
                rightVisibilityContrast = rightOpt?.irisVisibilityContrast,
                leftNormX = leftNormBuf?.first,
                leftNormY = leftNormBuf?.second,
                rightNormX = rightNormBuf?.first,
                rightNormY = rightNormBuf?.second,
                leftCandidateCount = leftCands.size,
                rightCandidateCount = rightCands.size,
                leftCandidates = leftCands,
                rightCandidates = rightCands,
                sourceTimestampMs = captureMeta?.sourceTimestampMs ?: frame.sourceElapsedRealtimeMs,
                exposureSec = effectiveExposureSec,
                exposureSource = frameExposureSource,
            )
            _live.value = _live.value.copy(
                inReactionBuffer = true,
                remainingSec = stageNominalDurationSec(stage),
                stageProgress = 0f,
                prompt = "进入状态中，请保持注视…",
                warning = null,
                faceDetected = leftEye != null && rightEye != null,
                distanceCm = if (blinkPaused) _live.value.distanceCm else distCm,
                distanceOk = if (blinkPaused) _live.value.distanceOk else distOk,
                fps = frame.fps,
                yawDeg = pose?.yawDeg,
                pitchDeg = pose?.pitchDeg,
                rollDeg = pose?.rollDeg,
                sourceWidth = frame.sourceWidth,
                sourceHeight = frame.sourceHeight,
                leftIrisCenter = leftCenterBuf,
                rightIrisCenter = rightCenterBuf,
                leftIrisDiameterPx = leftEye?.irisDiameterPx ?: 0f,
                rightIrisDiameterPx = rightEye?.irisDiameterPx ?: 0f,
                leftVisibilityContrast = leftOpt?.irisVisibilityContrast,
                rightVisibilityContrast = rightOpt?.irisVisibilityContrast,
                leftCandidates = leftCands,
                rightCandidates = rightCands,
                stimulusIntensity = bufferLevel.toFloat(),
                stimulusCode = bufferCode,
                capturedFrames = frameCounter,
                validFrames = validFrameCounter,
            )
            return null
        }

        exposureSamplesSec += effectiveExposureSec

        val elapsedStageSec = max(0.0, (nowMs - stageStartMs) / 1000.0)
        val stageScheme = activeCodingScheme(stage)
        val fixedNear = fixedPlan != null && stage == LabStage.NEAR_FIXATION
        val (stimIntensity, stimCode) = if (stage == LabStage.COVER_TEST || fixedNear || screenNear) {
            val ev = stageDisplayEvents[stage]?.lastOrNull()
            (ev?.intensity ?: 0.0) to (ev?.code ?: 0.0)
        } else if (stage.usesOpticalStimulus) {
            val chipSec = config.chipDurationMs / 1000.0
            StimulusCodeV8.intensity(elapsedStageSec, chipSec, stageScheme) to
                StimulusCodeV8.codeValue(elapsedStageSec, chipSec, stageScheme)
        } else {
            0.0 to 0.0
        }

        val pitchLimit = if (stage == LabStage.FAR_FIXATION) 30f else 25f
        val poseOk = pose == null || (abs(pose.yawDeg) <= 25f && abs(pose.pitchDeg) <= pitchLimit && abs(pose.rollDeg) <= 20f)
        val hardMinDist = (targetDist - 8f).coerceAtLeast(15f)
        val hardMaxDist = (targetDist + 15f).coerceAtMost(55f)
        val rejection = when {
            blinkPaused || ((fixedNear || screenNear) && blinking) -> "眨眼，暂停测距"
            face == null -> "未检测到人脸"
            stage != LabStage.COVER_TEST && (leftEye == null || rightEye == null) -> "双眼关键点不完整"
            screenNear && (leftOpt?.normalizedPatch == null || rightOpt?.normalizedPatch == null) -> "缺少双眼灰度图"
            distCm !in hardMinDist..hardMaxDist -> "距离越界（${fmt1(distCm.toDouble())} cm，目标 ${targetDist.toInt()} cm）"
            !poseOk -> "头姿偏转过大"
            research && !distOk && stage.usesOpticalStimulus -> "当前帧超出目标距离"
            else -> null
        }
        val frameValid = rejection == null
        frameCounter++
        if (frameValid) validFrameCounter++ else rejection?.let { rejectionCounts[it] = (rejectionCounts[it] ?: 0) + 1 }

        val leftCenter = leftEye?.irisPoints?.firstOrNull()
        val rightCenter = rightEye?.irisPoints?.firstOrNull()
        if (leftCenter != null && rightCenter != null) {
            nasalSign = if (rightCenter.x > leftCenter.x) 1f else -1f
        }

        // 超距、眨眼和转头逐帧剔除，保留原始记录，不为单个坏帧重启整段。
        if (stage.usesOpticalStimulus && !blinking && (!research || frameValid)) {
            val hostSec = nowMs / 1000.0
            val keepPatch = activeCodingScheme(stage).usesTemporalCode
            if (leftEye != null && leftCenter != null && leftOpt != null) {
                val eyeOpen = leftEar == null || leftEar >= 0.14f
                val visible = leftOpt.irisDiameterPx >= 12f && (leftOpt.irisVisibilityContrast ?: 0f) >= 8f && eyeOpen
                stageLeftObs.getOrPut(stage) { mutableListOf() } += GlintObservationFrame(
                    frameIndex = frameCounter,
                    hostTimeSec = hostSec,
                    irisCenterX = leftCenter.x.toDouble(),
                    irisCenterY = leftCenter.y.toDouble(),
                    irisRadiusPx = leftOpt.irisDiameterPx * 0.5,
                    distanceCm = distCm.toDouble().takeIf { it > 10.0 } ?: targetDist.toDouble(),
                    exposureSec = effectiveExposureSec,
                    visible = visible,
                    candidates = leftOpt.reflexCandidates,
                    normalizedPatch = if (keepPatch) leftOpt.normalizedPatch else null,
                    eyeOpen = eyeOpen,
                )
            }
            if (rightEye != null && rightCenter != null && rightOpt != null) {
                val eyeOpen = rightEar == null || rightEar >= 0.14f
                val visible = rightOpt.irisDiameterPx >= 12f && (rightOpt.irisVisibilityContrast ?: 0f) >= 8f && eyeOpen
                stageRightObs.getOrPut(stage) { mutableListOf() } += GlintObservationFrame(
                    frameIndex = frameCounter,
                    hostTimeSec = hostSec,
                    irisCenterX = rightCenter.x.toDouble(),
                    irisCenterY = rightCenter.y.toDouble(),
                    irisRadiusPx = rightOpt.irisDiameterPx * 0.5,
                    distanceCm = distCm.toDouble().takeIf { it > 10.0 } ?: targetDist.toDouble(),
                    exposureSec = effectiveExposureSec,
                    visible = visible,
                    candidates = rightOpt.reflexCandidates,
                    normalizedPatch = if (keepPatch) rightOpt.normalizedPatch else null,
                    eyeOpen = eyeOpen,
                )
            }
        }

        if (stage == LabStage.COVER_TEST && frameValid && distOk) {
            val captured = (captureMeta?.sourceTimestampMs ?: frame.sourceElapsedRealtimeMs)
                ?.takeIf { nowMs-it in 0..1000L } ?: nowMs
            if ((leftEar ?: 0f) >= .16f) codedCover.observe(nowMs,captured,true,leftEye,leftOpt,
                mergedIntrinsics,nasalSign.toDouble(),pose?.rollDeg)
            if ((rightEar ?: 0f) >= .16f) codedCover.observe(nowMs,captured,false,rightEye,rightOpt,
                mergedIntrinsics,nasalSign.toDouble(),pose?.rollDeg)
        }

        // 遮盖阶段：CoverDetector 负责实时稳健状态机；精确毫秒级拐点在 buildReport() 双向回溯锁定
        var stageFinished = false
        if (stage == LabStage.COVER_TEST) {
            val coverQuality = face != null && poseOk && !blinking
            // 仅在等待动作且允许学习基线时更新正常基线，绝不在保持遮盖期把单眼遮盖状态学成基线
            val learn = !coverHolding && (coverIndex == 0 || coverSteps.getOrNull(coverIndex)?.covered == null)
            val obs = coverDetector.observe(nowMs, face, coverQuality, learn, tolerateSingleFlicker = coverHolding)
            val target = coverSteps.getOrNull(coverIndex)
            var limbRelease: Long? = null
            var conflict = false
            if (research) {
                coverEvidence.update(nowMs, coverQuality, leftEar, rightEar, leftCands.size, rightCands.size)
                val covered = coverDetector.coveredEye
                if (!coverHolding && covered != null && target?.covered == covered && coverEvidence.conflict(covered)) {
                    // 对比度低但仍持续见到睁眼和候选点，丢弃这段可疑遮盖的起始时间。
                    conflict = true
                    coverDetector.resetCandidate()
                }
                if (!coverHolding && target?.uncovered != null) {
                    val left = target.uncovered == VisionEye.LEFT
                    limbRelease = coverEvidence.release(nowMs, target.uncovered, if (left) leftEar else rightEar,
                        if (left) rightEar else leftEar, if (left) rightOpt?.irisVisibilityContrast else leftOpt?.irisVisibilityContrast,
                        if (!coverQuality) null else if (left) leftOpt?.normalizedPatch else rightOpt?.normalizedPatch)
                }
            }
            if (coverHolding && coverIndex < coverSteps.size) {
                val activeSpec = coverSteps[coverIndex]
                val elapsedHold = nowMs - coverHoldStartMs
                if (elapsedHold >= activeSpec.holdMs) {
                    coverHolding = false
                    coverIndex++
                    coverActionWaitStartMs = nowMs
                    if (coverIndex >= coverSteps.size) {
                        stageFinished = true
                    } else if (research) {
                        coverDetector.resetCandidate()
                        cues += LabActionCue(nowMs, coverSteps[coverIndex].label)
                    }
                }
            } else if (!conflict && coverIndex < coverSteps.size) {
                val spec = coverSteps[coverIndex]
                if ((obs != null && obs.covered == spec.covered) || limbRelease != null) {
                    val rawTime = limbRelease ?: spec.uncovered?.let { obs?.releasedAtMs?.get(it) } ?: requireNotNull(obs).sinceMs
                    val exactTime = if (research) max(rawTime, coverActionWaitStartMs) else rawTime
                    if (research) cues += LabActionCue(nowMs, "保持", exactTime, nowMs,
                        if (limbRelease != null) "CAMERA_LIMB" else "CAMERA")
                    coverMarks += RecordedCoverMark(
                        index = coverIndex,
                        label = spec.label,
                        covered = spec.covered,
                        uncovered = spec.uncovered,
                        eventTimeMs = exactTime,
                        confirmedAtMs = nowMs,
                        source = "CAMERA",
                    )
                    // 执行动作后先进入「保持」阶段（coverIndex 暂不自增），保持满 holdMs 再切至下一步指令
                    coverHolding = true
                    coverHoldStartMs = exactTime
                }
            }
        }

        val leftNorm = leftEye?.toNormalized()
        val rightNorm = rightEye?.toNormalized()

        // 追踪阶段：计算 60Hz 平滑轨迹与双眼相对虹膜坐标
        var targetX = 0.5f
        var targetY = 0.5f
        if (stage == LabStage.PURSUIT) {
            val (tx, ty, seg) = pursuitTargetNorm(elapsedStageSec, config.pursuitDurationSec.toDouble())
            targetX = tx
            targetY = ty
            if (frameValid && leftNorm != null && rightNorm != null && (leftEar ?: 1f) >= 0.16f && (rightEar ?: 1f) >= 0.16f) {
                pursuitSamples += PursuitSample(
                    timeMs = nowMs,
                    segment = seg,
                    targetX = tx.toDouble(),
                    targetY = ty.toDouble(),
                    leftX = (leftNorm.first * nasalSign).toDouble(),
                    leftY = leftNorm.second.toDouble(),
                    rightX = (rightNorm.first * nasalSign).toDouble(),
                    rightY = rightNorm.second.toDouble(),
                )
            }
        }

        val lBest = leftOpt?.cornealReflex
        val rBest = rightOpt?.cornealReflex
        val lRelX = if (lBest != null && leftCenter != null && (leftOpt?.irisDiameterPx ?: 0f) > 0f) {
            (lBest.x - leftCenter.x) / (leftOpt!!.irisDiameterPx * 0.5f)
        } else null
        val lRelY = if (lBest != null && leftCenter != null && (leftOpt?.irisDiameterPx ?: 0f) > 0f) {
            (lBest.y - leftCenter.y) / (leftOpt!!.irisDiameterPx * 0.5f)
        } else null
        val rRelX = if (rBest != null && rightCenter != null && (rightOpt?.irisDiameterPx ?: 0f) > 0f) {
            (rBest.x - rightCenter.x) / (rightOpt!!.irisDiameterPx * 0.5f)
        } else null
        val rRelY = if (rBest != null && rightCenter != null && (rightOpt?.irisDiameterPx ?: 0f) > 0f) {
            (rBest.y - rightCenter.y) / (rightOpt!!.irisDiameterPx * 0.5f)
        } else null

        frameLogs += LabFrameLog(
            index = frameCounter,
            timestampMs = nowMs,
            elapsedSec = max(0.0, (nowMs - sessionStartMs) / 1000.0),
            stage = stage,
            valid = frameValid,
            rejectionReason = rejection,
            distanceCm = distCm,
            fps = frame.fps,
            yawDeg = pose?.yawDeg,
            pitchDeg = pose?.pitchDeg,
            rollDeg = pose?.rollDeg,
            stimulusIntensity = stimIntensity,
            stimulusCode = stimCode,
            targetNormX = if (stage == LabStage.PURSUIT) targetX else null,
            targetNormY = if (stage == LabStage.PURSUIT) targetY else null,
            leftIrisX = leftCenter?.x,
            leftIrisY = leftCenter?.y,
            leftIrisDiameterPx = if (fixedNear) leftOpt?.irisDiameterPx else leftEye?.irisDiameterPx,
            leftEar = leftEar,
            leftVisibilityContrast = leftOpt?.irisVisibilityContrast,
            leftGlintX = lBest?.x,
            leftGlintY = lBest?.y,
            leftGlintConfidence = leftOpt?.reflexConfidence,
            leftGlintSource = if (lBest != null) LabGlintSource.OBSERVED else LabGlintSource.UNAVAILABLE,
            leftRelX = lRelX,
            leftRelY = lRelY,
            rightIrisX = rightCenter?.x,
            rightIrisY = rightCenter?.y,
            rightIrisDiameterPx = if (fixedNear) rightOpt?.irisDiameterPx else rightEye?.irisDiameterPx,
            rightEar = rightEar,
            rightVisibilityContrast = rightOpt?.irisVisibilityContrast,
            rightGlintX = rBest?.x,
            rightGlintY = rBest?.y,
            rightGlintConfidence = rightOpt?.reflexConfidence,
            rightGlintSource = if (rBest != null) LabGlintSource.OBSERVED else LabGlintSource.UNAVAILABLE,
            rightRelX = rRelX,
            rightRelY = rRelY,
            leftNormX = leftNorm?.first,
            leftNormY = leftNorm?.second,
            rightNormX = rightNorm?.first,
            rightNormY = rightNorm?.second,
            coveredEye = coverDetector.coveredEye?.name,
            leftCandidateCount = leftCands.size,
            rightCandidateCount = rightCands.size,
            leftCandidates = leftCands,
            rightCandidates = rightCands,
            sourceTimestampMs = captureMeta?.sourceTimestampMs ?: frame.sourceElapsedRealtimeMs,
            exposureSec = effectiveExposureSec,
            exposureSource = frameExposureSource,
            exposureLocked = if (fixedNear || screenNear) captureMeta?.exposureLocked else null,
            displaySlotAtCallback = if (fixedNear) activeFixedSlot else null,
        )

        val stageTotalSec = when (stage) {
            LabStage.NEAR_FIXATION -> config.nearDurationSec.toDouble()
            LabStage.FAR_FIXATION -> config.farDurationSec.toDouble()
            LabStage.PURSUIT -> config.pursuitDurationSec.toDouble()
            else -> 0.0
        }
        if (stageTotalSec > 0.0 && elapsedStageSec >= stageTotalSec) {
            stageFinished = true
        }

        var researchWarning: String? = null
        if (research && stage.usesOpticalStimulus) {
            val issue = when {
                blinkPaused -> null
                face == null || distCm <= 0f -> "请正对手机，保持面部入镜"
                !poseOk -> "请摆正头部"
                !distOk -> distanceMessage(distCm, targetDist, false, true)
                else -> null
            }
            researchWarning = guard.warning(nowMs, issue, stage == LabStage.COVER_TEST)
            researchWarning?.let { cues += LabActionCue(nowMs, it) }
            val timeout = stage == LabStage.COVER_TEST && !coverHolding && nowMs - coverActionWaitStartMs >= 9_000L
            if (stageFinished || timeout) {
                stageDurationsSec[stage] = elapsedStageSec
                if (fixedNear) {
                    val rows = frameLogs.subList(firstAttemptIndex, frameLogs.size)
                    val review = LabFixedAnalysis.analyze(
                        requireNotNull(fixedPlan), fixedCamera ?: LabCameraIntrinsics(),
                        stageLeftObs[stage].orEmpty(), stageRightObs[stage].orEmpty(), stageDisplayEvents[stage].orEmpty(),
                        rows.mapNotNull { f -> f.sourceTimestampMs?.let { f.index to it } }.toMap(), stageStartMs,
                    )
                    fixedReview = review
                    val passed = review.usable
                    recordAttempt(stage, nowMs, if (passed) "ACCEPTED" else "REVIEW",
                        if (!review.doseComplete) "DISPLAY_INCOMPLETE" else if (passed) null else review.eight.reason,
                        if (passed) null else review.mainLabel)
                    // 完整录制与可读性分开。复核项只写入报告，不打断用户，也不提前出数。
                    return if (advanceStage(nowMs)) buildReport(nowMs) else null
                }
                val problem = if (timeout) "遮盖动作等待超时" else checkCurrentStage(stage)
                if (problem != null) {
                    val reason = when {
                        timeout -> "COVER_TIMEOUT"
                        stage == LabStage.COVER_TEST -> "COVER_UNVERIFIED"
                        stage == LabStage.NEAR_FIXATION -> nearAnalysis?.selected?.quality?.reason ?: "NEAR_UNVERIFIED"
                        else -> "FAR_UNVERIFIED"
                    }
                    // 遮盖仅作研究对照。近、远各只提供一次有明确原因的手动重试，保留已有通过环节。
                    val retry = stage != LabStage.COVER_TEST && attempts.none { it.stage == stage }
                    recordAttempt(stage, nowMs, if (retry) "RETRY" else "REJECTED", reason, problem)
                    if (retry) {
                        requestRetry(stage, nowMs, problem)
                        return null
                    }
                    stopReason = reason
                    _live.value = _live.value.copy(stage = LabStage.COMPLETED, stageProgress = 1f,
                        remainingSec = 0, warning = null, prompt = problem)
                    return buildReport(nowMs, LabSessionStatus.STOPPED_EARLY, reason)
                }
                recordAttempt(stage, nowMs, "ACCEPTED", null)
            }
        } else if (guided && stage.usesOpticalStimulus) {
            if (distOk) distanceBadSince = null
            else if (!blinkPaused && distanceBadSince == null) distanceBadSince = nowMs
            if (!blinkPaused && !distOk && (nowMs - (distanceBadSince ?: nowMs) >= 800L || stageFinished)) {
                requestRetry(stage, nowMs, distanceMessage(distCm, targetDist, false, true), automatic = true)
                return null
            }
            // 光码关闭、眨眼、手遮住一只眼都不能被当作环境反光。
            val cover = stage == LabStage.COVER_TEST
            val event = stageDisplayEvents[stage]?.lastOrNull()
            val openL = (leftEar ?: 0f) >= .16f
            val openR = (rightEar ?: 0f) >= .16f
            val observing = if (cover) openL || openR else openL && openR
            if (distOk && frameValid && observing && event != null && event.intensity > .5 &&
                nowMs - (event.hostTimeSec * 1000).toLong() in 0L..125L &&
                glintWatch.missing(nowMs, event.chip, cover, glintWatch.visible(leftOpt), glintWatch.visible(rightOpt))) {
                requestRetry(stage, nowMs, LOWER_PHONE)
                return null
            }
            if (stageFinished) {
                stageDurationsSec[stage] = elapsedStageSec
                val problem = checkCurrentStage(stage)
                if (problem != null) {
                    requestRetry(stage, nowMs, problem)
                    return null
                }
            }
        }
        if (stageFinished) {
            val done = advanceStage(nowMs)
            if (done) return stopAndBuildReport(nowMs)
        } else {
            val progress = when (stage) {
                LabStage.COVER_TEST -> (coverIndex.toFloat() / coverSteps.size).coerceIn(0f, 1f)
                else -> if (stageTotalSec > 0.0) (elapsedStageSec / stageTotalSec).toFloat().coerceIn(0f, 1f) else 0f
            }
            val remSec = if (stageTotalSec > 0.0) max(0, kotlin.math.ceil(stageTotalSec - elapsedStageSec).toInt()) else 0
            val coverCue = if (stage == LabStage.COVER_TEST) {
                coverSteps.getOrNull(coverIndex)?.label ?: "完成"
            } else ""
            _live.value = _live.value.copy(
                inReactionBuffer = false,
                remainingSec = remSec,
                stageProgress = progress,
                prompt = stageRunningPrompt(stage),
                warning = if (research) guard.activeWarning else if (blinkPaused) null else rejection,
                faceDetected = leftEye != null && rightEye != null,
                distanceCm = if (blinkPaused) _live.value.distanceCm else distCm,
                distanceOk = if (blinkPaused) _live.value.distanceOk else distOk,
                fps = frame.fps,
                yawDeg = pose?.yawDeg,
                pitchDeg = pose?.pitchDeg,
                rollDeg = pose?.rollDeg,
                sourceWidth = frame.sourceWidth,
                sourceHeight = frame.sourceHeight,
                leftIrisCenter = leftCenter,
                rightIrisCenter = rightCenter,
                leftIrisDiameterPx = leftEye?.irisDiameterPx ?: 0f,
                rightIrisDiameterPx = rightEye?.irisDiameterPx ?: 0f,
                leftVisibilityContrast = leftOpt?.irisVisibilityContrast,
                rightVisibilityContrast = rightOpt?.irisVisibilityContrast,
                leftCandidates = leftCands,
                rightCandidates = rightCands,
                stimulusIntensity = stimIntensity.toFloat(),
                stimulusCode = stimCode,
                pursuitTargetX = targetX,
                pursuitTargetY = targetY,
                coverStepIndex = coverIndex,
                coverStepTotal = coverSteps.size,
                coverInstruction = coverCue,
                coverHolding = coverHolding,
                capturedFrames = frameCounter,
                validFrames = validFrameCounter,
            )
        }
        return null
    }

    private fun coverCalibration() = codedCover.finish(coverMarks.zipWithNext().mapNotNull { (on,off) ->
            if (on.source != "CAMERA" || off.source != "CAMERA" || on.covered == null ||
                off.uncovered != on.covered) null
            else MonoHold(on.covered == VisionEye.RIGHT,on.eventTimeMs,off.eventTimeMs)
        })

    private fun recordAttempt(stage: LabStage, now: Long, outcome: String, reason: String?, prompt: String? = null) {
        if (!research || !stage.usesOpticalStimulus) return
        if (stageWaiting && attempts.lastOrNull()?.stage == stage) return
        val rows = frameLogs.subList(firstAttemptIndex, frameLogs.size)
        val result = nearAnalysis.takeIf { stage == LabStage.NEAR_FIXATION }
        val cover = if (stage == LabStage.COVER_TEST) coverCalibration() else null
        fun EyeCode.audit() = LabCoverCodeQuality(lag, train, held, wrong, verified)
        attempts += LabStageAttempt(
            stage = stage, number = attempts.count { it.stage == stage } + 1,
            startMs = stageStartMs, endMs = now, firstFrame = rows.firstOrNull()?.index,
            lastFrame = rows.lastOrNull()?.index, outcome = outcome, reason = reason,
            prompt = prompt, cues = cues.toList(),
            leftVisible = stageLeftObs[stage].orEmpty().count { it.visible },
            rightVisible = stageRightObs[stage].orEmpty().count { it.visible },
            conflictFrames = coverEvidence.conflicts, prefix = result?.prefix,
            windows = result?.windows.orEmpty(), selectedMode = when {
                fullScreenPlan != null && outcome == "ACCEPTED" -> "FULL_SCREEN_8S"
                stage == LabStage.NEAR_FIXATION && fixedReview != null -> "FIXED_8S"
                else -> result?.selected?.quality?.mode
            },
            accepted = outcome == "ACCEPTED", leftCover = cover?.left?.audit(), rightCover = cover?.right?.audit(),
        )
    }

    private fun checkCurrentStage(stage: LabStage): String? {
        if (fullScreenPlan != null && stage == LabStage.NEAR_FIXATION) {
            val events = stageDisplayEvents[stage].orEmpty()
            val timing = fullScreenPlan!!.timing(attempts.count { it.stage == stage } + 1, events)
            val rows = frameLogs.subList(firstAttemptIndex, frameLogs.size)
            return when {
                timing.missing.isNotEmpty() -> "全屏编码显示不完整 · ${timing.summary}"
                rows.count { it.valid && it.timestampMs < stageStartMs + 4000L } < 12 -> "前半段双眼灰度图不足"
                rows.count { it.valid && it.timestampMs in (stageStartMs + 4000L) until (stageStartMs + 8000L) } < 12 ->
                    "后半段双眼灰度图不足"
                else -> null
            }
        }
        if (stage == LabStage.COVER_TEST) {
            if (coverMarks.size != coverSteps.size || coverMarks.any { it.source != "CAMERA" })
                return "请移开遮盖，重新按提示遮眼"
            val result = coverCalibration()
            if (!result.verified || codedCover.verticalShift(true, result.left) == null ||
                codedCover.verticalShift(false, result.right) == null) return LOWER_PHONE
            return if (result.zero == null) "请稳住手机，按提示遮眼" else null
        }
        if (research && stage == LabStage.NEAR_FIXATION && config.codingScheme == LabCodingScheme.M_SEQUENCE &&
            config.nearDurationSec == 8 && config.chipDurationMs == 125L) {
            val rows = frameLogs.subList(firstAttemptIndex, frameLogs.size)
            val result = LabNearAnalysis.analyze(
                stageLeftObs[stage].orEmpty(), stageRightObs[stage].orEmpty(), stageDisplayEvents[stage].orEmpty(),
                rows.mapNotNull { f -> f.sourceTimestampMs?.let { f.index to it } }.toMap(),
                stageStartMs / 1000.0, stageDurationsSec.getValue(stage), effectiveStimulusMm,
                config.searchRadiusFraction, fpsInt,
            )
            nearAnalysis = result
            if (!result.selected.ok) {
                val badDistance = rows.count { it.rejectionReason?.contains("距离") == true }
                val lost = rows.count { it.rejectionReason == "未检测到人脸" }
                return when {
                    lost * 2 > rows.size -> "面部离开画面太久。请正对手机，保持双眼入镜。"
                    badDistance * 2 > rows.size -> "有效测距时间偏短。请稳在 ${config.targetDistanceCm.toInt()} 厘米左右。"
                    else -> result.selected.quality.feedback()
                }
            }
            acceptedPairs[stage] = result.selected.pair
            return null
        }
        val near = acceptedPairs[LabStage.NEAR_FIXATION]
        val prior = listOfNotNull(highConfLag(near?.first), highConfLag(near?.second))
            .takeIf { it.isNotEmpty() }?.average()
        val pair = analyzeStagePair(stage, prior)
        if (pair.first?.codeVerified != true || pair.second?.codeVerified != true) return LOWER_PHONE
        val left = pair.first!!.frames.filter { it.source.measured }.mapTo(mutableSetOf()) { it.frameIndex }
        if (pair.second!!.frames.count { it.source.measured && it.frameIndex in left } < 12)
            return "请稳住手机，再测本环节"
        acceptedPairs[stage] = pair
        return null
    }

    /** 显示时间和相机帧都归档。重测只撤销本次尝试，旧帧不能再次参与解调或运动估算。 */
    private fun requestRetry(stage: LabStage, now: Long, reason: String, automatic: Boolean = false) {
        val msg = if (!research && reason == LOWER_PHONE && glareStage == stage) CHANGE_LIGHT else reason
        if (reason == LOWER_PHONE) glareStage = stage
        for (i in frameLogs.indices.reversed()) {
            val row = frameLogs[i]
            if (row.stage != stage || row.rejectionReason == RETRIED_STAGE) break
            if (row.valid) {
                validFrameCounter--
                rejectionCounts[RETRIED_STAGE] = (rejectionCounts[RETRIED_STAGE] ?: 0) + 1
            }
            frameLogs[i] = row.copy(valid = false, rejectionReason = RETRIED_STAGE,
                originalRejection = if (research) row.rejectionReason else null)
        }
        stageDisplayEvents.remove(stage)?.let { priorAttempts += stage to it }
        stageLeftObs.remove(stage)
        stageRightObs.remove(stage)
        stageDurationsSec.remove(stage)
        acceptedPairs.remove(stage)
        if (stage == LabStage.COVER_TEST) {
            coverMarks.clear()
            codedCover.clear()
        }
        distanceTracker.clear()
        enterStage(stage, now)
        distanceRecovery = automatic
        retryPrompt = msg
        if (research) {
            cues.clear()
            cues += LabActionCue(now, msg)
        }
        _live.value = _live.value.copy(
            stageBriefingTitle = if (research) "还能再试一次" else if (automatic) "调整距离" else "重测本环节",
            retryAvailable = research,
            stageBriefingBody = msg, prompt = msg, autoStartArmed = automatic, recoveringDistance = automatic,
            validFrames = validFrameCounter, capturedFrames = frameCounter,
        )
    }

    /** 以每眼各自估计的曝光时延确定灯位，跨灯的帧不补点。保留相机原始坐标供复算。 */
    private fun compensateLampSwitches(result: CoverResult) {
        fun correct(rows: MutableList<GlintObservationFrame>?, left: Boolean, code: EyeCode?) {
            if (rows == null || code == null) return
            val delta = codedCover.verticalShift(left, code) ?: return
            for (i in rows.indices) {
                val row = rows[i]
                val index = row.frameIndex - 1
                val frame = frameLogs.getOrNull(index) ?: continue
                val captured = frame.sourceTimestampMs?.takeIf { frame.timestampMs - it in 0L..1000L } ?: frame.timestampMs
                val slot = codedCover.position(captured, code.lag.toDouble(), row.exposureSec)
                val dy = if (slot == 2) delta * 2 * row.irisRadiusPx else 0.0
                rows[i] = row.copy(irisCenterY = (if (left) frame.leftIrisY else frame.rightIrisY)?.toDouble()?.plus(dy)
                    ?: row.irisCenterY, visible = row.visible && slot != null,
                    candidates = if (slot == null) emptyList() else row.candidates)
                val shift = dy.takeIf { slot != null }
                frameLogs[index] = if (left) frame.copy(coverLeftShiftPx = shift) else frame.copy(coverRightShiftPx = shift)
            }
        }
        correct(stageLeftObs[LabStage.COVER_TEST], true, result.left)
        correct(stageRightObs[LabStage.COVER_TEST], false, result.right)
    }

    private fun enterStage(stage: LabStage, nowMs: Long) {
        firstAttemptIndex = frameLogs.size
        if (screenAlignment != null) alignmentWindow = null
        screenAlignment = if (fullScreenPlan != null) ClinicalAlignment() else null
        screenPressedMs = -1L
        if (screenAlignment != null) alignmentWindow = AlignmentMedian()
        guard.clear()
        cues.clear()
        coverEvidence = LabCoverEvidence()
        if (stage == LabStage.NEAR_FIXATION) nearAnalysis = null
        lastDistanceMs = null
        distanceBlinkGate.clear()
        blinkPaused = false
        distanceRecovery = false
        retryPrompt = null
        distanceBadSince = null
        glintWatch.clear()
        stageStartMs = nowMs
        stageStartTimesSec[stage] = nowMs / 1000.0
        stageWaiting = stage != LabStage.IDLE && stage != LabStage.COMPLETED
        readyHoldStartMs = null
        coverIndex = 0
        coverHolding = false
        coverActionWaitStartMs = nowMs
        if (stage == LabStage.COVER_TEST) coverDetector.clear()

        val targetDist = config.targetDistanceCm.coerceIn(18f, 45f)
        val distInt = targetDist.toInt()
        val canAuto = config.autoStartWhenReady && stage != LabStage.FAR_FIXATION &&
            !(research && stage == LabStage.COVER_TEST)

        val (briefTitle, briefBody, prompt) = when (stage) {
            LabStage.NEAR_FIXATION -> Triple(
                "看近光码 · ${config.nearDurationSec} 秒",
                when {
                    fullScreenPlan != null -> "台架保持 $distInt 厘米，对准中央蓝点。开始后请勿直视屏幕。"
                    fixedPlan?.dual == true -> "一直看中间的蓝色小点。上下白灯交替时，眼睛不要跟着移动。"
                    fixedPlan != null -> "一直看蓝色小点。白灯闪烁时，小点位置不变。"
                    config.codingScheme == LabCodingScheme.DARK -> "手机保持在眼前 $distInt 厘米，保持正视。"
                    canAuto -> "盯住灯中央的小点，保持 $distInt 厘米，稳住即自动开始。"
                    else -> "手机保持在眼前 $distInt 厘米，全程盯住灯中央的小点。"
                },
                if (canAuto) "调整至 $distInt cm，稳住即自动开始" else "调整至 $distInt cm，准备好后点击开始",
            )
            LabStage.FAR_FIXATION -> Triple(
                "看远越屏 · ${config.farDurationSec} 秒",
                "手机放在眼前 $distInt 厘米，顶边略低于视线。越过手机看 6 米外的固定目标，头和手机不动。",
                "手机稳在 $distInt cm，找好 6 m 目标后点击开始",
            )
            LabStage.COVER_TEST -> Triple(
                "动态遮盖 · ${coverSteps.size} 步",
                "保持 $distInt 厘米，盯住两灯中间的点，按提示遮眼。",
                if (canAuto) "保持 $distInt cm，稳住即自动进入遮盖" else "保持 $distInt cm，准备好后点击开始",
            )
            LabStage.PURSUIT -> Triple(
                "平滑追踪 · ${config.pursuitDurationSec} 秒",
                if (canAuto) "保持 $distInt 厘米且头部不动，双眼平滑跟随橙色圆点。" else "保持 $distInt 厘米且头部不动，眼睛跟着橙点移动。",
                if (canAuto) "保持 $distInt cm 且头部不动，稳住即开始" else "保持 $distInt cm 且头部不动，准备好后点击开始",
            )
            else -> Triple("", "", "")
        }
        if (research) cues += LabActionCue(nowMs, briefBody)
        _live.value = _live.value.copy(
            stage = stage,
            stageIndex = currentStageIdx + 1,
            totalStages = stages.size,
            remainingSec = 0,
            stageProgress = 0f,
            stageWaitingConfirm = stageWaiting,
            alignmentGuide = null, countdownSec = 0,
            retryAvailable = false,
            farWaitingConfirm = stage == LabStage.FAR_FIXATION && stageWaiting,
            inReactionBuffer = false,
            stageBriefingTitle = briefTitle,
            stageBriefingBody = briefBody,
            prompt = prompt,
            warning = null,
            coverStepIndex = 0,
            coverStepTotal = coverSteps.size,
            coverInstruction = if (stage == LabStage.COVER_TEST) coverSteps.first().label else "",
            coverHolding = false,
            searchRadiusFraction = config.searchRadiusFraction,
            targetDistanceCm = targetDist,
            readyHoldProgress = 0f,
            autoStartArmed = canAuto && stageWaiting, recoveringDistance = false,
        )
    }

    private fun advanceStage(nowMs: Long): Boolean {
        val prev = stages.getOrNull(currentStageIdx)
        if (prev != null) {
            val startSec = stageStartTimesSec[prev] ?: (stageStartMs / 1000.0)
            stageDurationsSec[prev] = max(0.5, nowMs / 1000.0 - startSec)
        }
        currentStageIdx++
        if (currentStageIdx >= stages.size) {
            _live.value = _live.value.copy(
                stage = LabStage.COMPLETED,
                stageProgress = 1f,
                remainingSec = 0,
                prompt = "采集完成",
                warning = null,
            )
            return true
        }
        enterStage(stages[currentStageIdx], nowMs)
        return false
    }

    private val medFps get() = median(fpsSamples) ?: 30.0
    private val fpsInt get() = medFps.toInt().coerceIn(15, 60)
    private val chipSec get() = config.chipDurationMs / 1000.0

    // 双端屏幕绘制将白点逻辑直径限制在 <=140 pt/dp（约 22.2 mm），光学预算使用有效显示直径避免高估预期斑径 50%
    private val effectiveStimulusMm get() = min(config.stimulusDiameterMm, 220.0 / 6.05)

    private fun analyzeEye(
        stage: LabStage,
        eye: String,
        obs: List<GlintObservationFrame>,
        lagPriorSec: Double?,
        anchorPrior: Point2f? = null,
    ): CornealCodeV8Result? {
        if (obs.isEmpty()) return null
        val startSec = stageStartTimesSec[stage] ?: obs.first().hostTimeSec
        val durSec = stageDurationsSec[stage] ?: max(2.0, obs.last().hostTimeSec - startSec)
        val events = stageDisplayEvents[stage].orEmpty()
        return CornealCodeV8Analyzer.analyze(
            eye = eye,
            frames = obs,
            displayEvents = events,
            startHostTimeSec = startSec,
            durationSec = durSec,
            chipSec = chipSec,
            scheme = activeCodingScheme(stage),
            stimulusDiameterMm = effectiveStimulusMm,
            searchRadiusFraction = config.searchRadiusFraction,
            fps = fpsInt,
            lagPriorSec = lagPriorSec,
            anchorPrior = anchorPrior,
        )
    }

    private fun highConfLag(res: CornealCodeV8Result?): Double? {
        if (res == null || !res.codeVerified) return null
        if ((res.trainCorrelation ?: 0.0) < 0.45 || (res.heldOutCorrelation ?: 0.0) < 0.40) return null
        return res.lagMs?.div(1000.0)?.takeIf { it in -0.05..0.22 }
    }

    private fun verifiedAnchor(res: CornealCodeV8Result?): Point2f? {
        if (res == null || !res.codeVerified) return null
        val rx = res.referenceRelX ?: return null
        val ry = res.referenceRelY ?: return null
        return Point2f(rx.toFloat(), ry.toFloat())
    }

    /**
     * 同阶段双眼光码解调：
     * - 编码阶段且具备 64×64 归一化眼区小块时，优先运行 v1.0 像素级 PTMF + 双目共享延迟 + OFF 水平虹膜缘精修；
     * - 常亮/全黑对照或无眼区小块的历史回放则无缝走原 v0.8 候选追踪链路，保持完全向后兼容。
     */
    private fun analyzeStagePair(
        stage: LabStage,
        priorLagSec: Double?,
        leftAnchorPrior: Point2f? = null,
        rightAnchorPrior: Point2f? = null,
    ): Pair<CornealCodeV8Result?, CornealCodeV8Result?> {
        acceptedPairs[stage]?.let { return it }
        val lObs = stageLeftObs[stage].orEmpty()
        val rObs = stageRightObs[stage].orEmpty()
        if (lObs.isEmpty() && rObs.isEmpty()) return null to null

        val scheme = activeCodingScheme(stage)
        if (CornealCodePtmfAnalyzer.canAnalyzePair(lObs, rObs, scheme)) {
            val firstTime = min(
                lObs.firstOrNull()?.hostTimeSec ?: Double.POSITIVE_INFINITY,
                rObs.firstOrNull()?.hostTimeSec ?: Double.POSITIVE_INFINITY,
            )
            val lastTime = max(
                lObs.lastOrNull()?.hostTimeSec ?: 0.0,
                rObs.lastOrNull()?.hostTimeSec ?: 0.0,
            )
            val startSec = stageStartTimesSec[stage] ?: firstTime
            val durSec = stageDurationsSec[stage] ?: max(2.0, lastTime - startSec)
            val events = stageDisplayEvents[stage].orEmpty()
            return CornealCodePtmfAnalyzer.analyzePair(
                leftFrames = lObs,
                rightFrames = rObs,
                displayEvents = events,
                startHostTimeSec = startSec,
                durationSec = durSec,
                chipSec = chipSec,
                scheme = scheme,
                stimulusDiameterMm = effectiveStimulusMm,
                searchRadiusFraction = config.searchRadiusFraction,
                fps = fpsInt,
                lagPriorSec = priorLagSec,
            )
        }

        var lRes = analyzeEye(stage, "LEFT", lObs, priorLagSec, leftAnchorPrior)
        var rRes = analyzeEye(stage, "RIGHT", rObs, priorLagSec, rightAnchorPrior)
        val stageLag = highConfLag(lRes) ?: highConfLag(rRes) ?: priorLagSec
        if (stageLag != null) {
            if (lRes != null && !lRes.codeVerified) {
                val retried = analyzeEye(stage, "LEFT", lObs, stageLag, leftAnchorPrior)
                if (retried != null && (retried.codeVerified || (retried.heldOutCorrelation ?: -1.0) > (lRes.heldOutCorrelation ?: -1.0))) {
                    lRes = retried
                }
            }
            if (rRes != null && !rRes.codeVerified) {
                val retried = analyzeEye(stage, "RIGHT", rObs, stageLag, rightAnchorPrior)
                if (retried != null && (retried.codeVerified || (retried.heldOutCorrelation ?: -1.0) > (rRes.heldOutCorrelation ?: -1.0))) {
                    rRes = retried
                }
            }
        }
        return lRes to rRes
    }

    private fun buildReport(
        endMs: Long,
        status: LabSessionStatus = LabSessionStatus.COMPLETED,
        terminationReason: String? = null,
    ): LabSessionReport {
        // 未完成、被拒绝或跳过的阶段不能在生成报告时绕过质量门控。
        fun finishedPair(stage: LabStage, lag: Double?): LabPair = if (research) {
            acceptedPairs[stage] ?: (null to null)
        } else analyzeStagePair(stage, priorLagSec = lag)
        val (nearL, nearR) = finishedPair(LabStage.NEAR_FIXATION, null)
        val hardwareLagPrior = listOfNotNull(highConfLag(nearL), highConfLag(nearR)).takeIf { it.isNotEmpty() }?.average()
        val (farL, farR) = finishedPair(LabStage.FAR_FIXATION, hardwareLagPrior)
        val coverAccepted = !research || attempts.any { it.stage == LabStage.COVER_TEST && it.accepted }
        val calibration = if (coverAccepted) coverCalibration() else CoverResult(null, null, null)
        if (calibration.verified) compensateLampSwitches(calibration)
        val zero = calibration.zero
        val (coverL, coverR) = if (!coverAccepted) null to null else analyzeStagePair(
            stage = LabStage.COVER_TEST,
            priorLagSec = hardwareLagPrior,
            leftAnchorPrior = verifiedAnchor(nearL),
            rightAnchorPrior = verifiedAnchor(nearR),
        )

        val leftEstimateByFrame = buildMap<Int, LabGlintFrameEstimate> {
            listOfNotNull(nearL, farL, coverL).forEach { r -> r.frames.forEach { put(it.frameIndex, it) } }
        }
        val rightEstimateByFrame = buildMap<Int, LabGlintFrameEstimate> {
            listOfNotNull(nearR, farR, coverR).forEach { r -> r.frames.forEach { put(it.frameIndex, it) } }
        }

        val irisRefineByStage = mapOf(
            LabStage.NEAR_FIXATION to ((nearL?.irisRefineRelX ?: 0.0) to (nearL?.irisRefineRelY ?: 0.0) to ((nearR?.irisRefineRelX ?: 0.0) to (nearR?.irisRefineRelY ?: 0.0))),
            LabStage.FAR_FIXATION to ((farL?.irisRefineRelX ?: 0.0) to (farL?.irisRefineRelY ?: 0.0) to ((farR?.irisRefineRelX ?: 0.0) to (farR?.irisRefineRelY ?: 0.0))),
        )

        val intrinsics = (fixedCamera ?: lastIntrinsics)?.takeIf { it.isValid }
        val kPrismPerRadius = StrabismusProtocol.PRISM_PER_IRIS_UNIT * 0.5
        val fixedSlots = fixedReview?.let { review ->
            val stage = LabStage.NEAR_FIXATION
            val t = attempts.first { it.stage == stage }.startMs
            val clock = FixedClock(stageDisplayEvents[stage].orEmpty(),
                frameLogs.mapNotNull { f -> f.sourceTimestampMs?.let { f.index to it } }.toMap(), t, review.plan)
            (clock.align(stageLeftObs[stage].orEmpty(), 0, 8000) + clock.align(stageRightObs[stage].orEmpty(), 0, 8000))
                .associate { it.row.frameIndex to it.slot }
        }.orEmpty()
        val enrichedFrames = frameLogs.map { f ->
            if ((fixedPlan != null || fullScreenPlan != null) && f.stage == LabStage.NEAR_FIXATION) {
                // 候选列表和原始眼区仍在。窗口峰不能冒充每帧都实测到的映光。
                val slot = fixedSlots[f.index]
                val phase = when (slot) {
                    null -> LabEmissionPhase.UNKNOWN
                    0 -> LabEmissionPhase.OFF
                    else -> LabEmissionPhase.ON
                }
                return@map f.copy(
                    alignedSlot = slot, leftEmissionPhase = phase, rightEmissionPhase = phase,
                    leftGlintX = null, leftGlintY = null, leftGlintConfidence = null,
                    rightGlintX = null, rightGlintY = null, rightGlintConfidence = null,
                    leftRelX = null, leftRelY = null, rightRelX = null, rightRelY = null,
                    leftGlintSource = LabGlintSource.UNAVAILABLE, rightGlintSource = LabGlintSource.UNAVAILABLE,
                )
            }
            val le = leftEstimateByFrame[f.index]
            val re = rightEstimateByFrame[f.index]
            val stageRefine = irisRefineByStage[f.stage]
            val lShiftX = stageRefine?.first?.first ?: 0.0
            val lShiftY = stageRefine?.first?.second ?: 0.0
            val rShiftX = stageRefine?.second?.first ?: 0.0
            val rShiftY = stageRefine?.second?.second ?: 0.0
            val registration = if (f.stage == LabStage.NEAR_FIXATION && nearL != null && nearR != null)
                nearAnalysis?.selected else null
            val lFlow = registration?.leftShift?.get(f.index)
            val rFlow = registration?.rightShift?.get(f.index)
            val lAdjustment = if (research && le != null && stageRefine != null) {
                val rad = (f.leftIrisDiameterPx ?: 0f) * .5
                LabCenterAdjustment(lFlow?.x ?: 0.0, lFlow?.y ?: 0.0, lShiftX * rad, lShiftY * rad)
            } else null
            val rAdjustment = if (research && re != null && stageRefine != null) {
                val rad = (f.rightIrisDiameterPx ?: 0f) * .5
                LabCenterAdjustment(rFlow?.x ?: 0.0, rFlow?.y ?: 0.0, rShiftX * rad, rShiftY * rad)
            } else null

            val lRelXRaw = le?.takeIf { it.source.measured }?.irisRelX
            val lRelYRaw = le?.takeIf { it.source.measured }?.irisRelY
            val rRelXRaw = re?.takeIf { it.source.measured }?.irisRelX
            val rRelYRaw = re?.takeIf { it.source.measured }?.irisRelY
            val lRelX = lRelXRaw?.let { (it - lShiftX).toFloat() }
            val lRelY = lRelYRaw?.let { (it - lShiftY).toFloat() }
            val rRelX = rRelXRaw?.let { (it - rShiftX).toFloat() }
            val rRelY = rRelYRaw?.let { (it - rShiftY).toFloat() }
            val lGx = le?.measurementX ?: le?.imageX
            val lGy = le?.measurementY ?: le?.imageY
            val rGx = re?.measurementX ?: re?.imageX
            val rGy = re?.measurementY ?: re?.imageY

            // 1) 旧版线性 175.5 估算（已叠加 OFF 水平虹膜缘精修圆心，保留作论文消融对照）
            val hdeLinear = if (f.valid && lRelX != null && rRelX != null) {
                val leftNasal = lRelX * nasalSign
                val rightNasal = rRelX * (-nasalSign)
                (leftNasal - rightNasal) * kPrismPerRadius
            } else null
            val vdeLinear = if (f.valid && lRelY != null && rRelY != null) {
                (lRelY - rRelY) * kPrismPerRadius
            } else null

            // 2) v1.0 球面角膜镜 3D 光学反演 + OFF 水平虹膜缘精修圆心 + 虹膜连线 Roll 旋正
            val optics3d = if (
                f.valid && intrinsics != null &&
                le?.source?.measured == true && re?.source?.measured == true &&
                lGx != null && lGy != null && rGx != null && rGy != null &&
                f.leftIrisX != null && f.leftIrisY != null && f.leftIrisDiameterPx != null &&
                f.rightIrisX != null && f.rightIrisY != null && f.rightIrisDiameterPx != null
            ) {
                val lRad = f.leftIrisDiameterPx.toDouble() * 0.5
                val rRad = f.rightIrisDiameterPx.toDouble() * 0.5
                CornealOptics3D.solveBinocular(
                    leftIrisX = f.leftIrisX.toDouble() + (lFlow?.x ?: 0.0) + lShiftX * lRad,
                    leftIrisY = f.leftIrisY.toDouble() + (lFlow?.y ?: 0.0) + lShiftY * lRad,
                    leftGlintX = lGx,
                    leftGlintY = lGy,
                    leftIrisDiameterPx = f.leftIrisDiameterPx.toDouble(),
                    rightIrisX = f.rightIrisX.toDouble() + (rFlow?.x ?: 0.0) + rShiftX * rRad,
                    rightIrisY = f.rightIrisY.toDouble() + (rFlow?.y ?: 0.0) + rShiftY * rRad,
                    rightGlintX = rGx,
                    rightGlintY = rGy,
                    rightIrisDiameterPx = f.rightIrisDiameterPx.toDouble(),
                    intrinsics = f.cameraForLamp(intrinsics),
                    nasalSign = nasalSign.toDouble(),
                    farFixation = f.stage == LabStage.FAR_FIXATION,
                )
            } else null

            f.copy(
                leftCenterAdjustment = lAdjustment,
                rightCenterAdjustment = rAdjustment,
                leftGlintX = lGx?.toFloat(),
                leftGlintY = lGy?.toFloat(),
                leftGlintConfidence = le?.confidence?.toFloat(),
                leftGlintSource = le?.source ?: f.leftGlintSource,
                leftEmissionPhase = le?.emissionPhase ?: f.leftEmissionPhase,
                leftRelX = lRelX,
                leftRelY = lRelY,
                rightGlintX = rGx?.toFloat(),
                rightGlintY = rGy?.toFloat(),
                rightGlintConfidence = re?.confidence?.toFloat(),
                rightGlintSource = re?.source ?: f.rightGlintSource,
                rightEmissionPhase = re?.emissionPhase ?: f.rightEmissionPhase,
                rightRelX = rRelX,
                rightRelY = rRelY,
                hdePrism = hdeLinear,
                vdePrism = vdeLinear,
                hde3dPrism = optics3d?.hdeAsymmetryPrism,
                vde3dPrism = optics3d?.vdePrism,
                hdeVergence3dPrism = optics3d?.hdeVergencePrism,
                rollCorrectionDeg = optics3d?.rollCorrectionDeg,
            )
        }

        fun computeAlignment(stage: LabStage, lCode: CornealCodeV8Result?, rCode: CornealCodeV8Result?): LabAlignmentMetrics? {
            val stageRows = enrichedFrames.filter { it.stage == stage }
            if (stageRows.isEmpty() || research && stage !in acceptedPairs) return null
            val settleMs = if (stage == LabStage.FAR_FIXATION) StrabismusProtocol.FAR_SETTLE_MS else 0L
            val firstMs = stageRows.first().timestampMs
            val allMeasured = stageRows.filter { it.timestampMs >= firstMs + settleMs && it.hdePrism != null && it.vdePrism != null }
            val observedBinocular = allMeasured.filter {
                it.leftGlintSource == LabGlintSource.OBSERVED && it.rightGlintSource == LabGlintSource.OBSERVED
            }
            val codeAnyVerified = (lCode?.codeVerified == true) || (rCode?.codeVerified == true)
            val codeBothVerified = (lCode?.codeVerified == true) && (rCode?.codeVerified == true)
            val usedPtmf = (lCode?.analysisMethod == "v1.0-ptmf-limb") || (rCode?.analysisMethod == "v1.0-ptmf-limb")
            // 可信度门控：
            // 1) PTMF 光码模式下严格要求双眼均通过 63 错位码零分布检验，单眼失锁/浓雾遮挡时显式拒判，彻底消除未验证假阳性；
            // 2) 旧版候选模式保留原有至少单眼过码或 >=6 帧高置信 OBSERVED 门控。
            if ((usedPtmf && activeCodingScheme(stage).usesTemporalCode && !codeBothVerified) ||
                (!usedPtmf && !codeAnyVerified && observedBinocular.size < 6)
            ) {
                return LabAlignmentMetrics(
                    stage = stage,
                    stableOnOnly = false,
                    validBinocularFrames = 0,
                    totalStageFrames = stageRows.size,
                    leftCodeVerified = lCode?.codeVerified == true,
                    rightCodeVerified = rCode?.codeVerified == true,
                )
            }
            // 锚点空间一致性过滤：若已有光码锚点，剔除偏离锚点 > 0.20R 的短时跳点帧（防止偶发环境反光拖偏中位数与 SD）
            val lShiftX = lCode?.irisRefineRelX ?: 0.0
            val lShiftY = lCode?.irisRefineRelY ?: 0.0
            val rShiftX = rCode?.irisRefineRelX ?: 0.0
            val rShiftY = rCode?.irisRefineRelY ?: 0.0
            val lRefX = lCode?.referenceRelX?.let { it - lShiftX }
            val lRefY = lCode?.referenceRelY?.let { it - lShiftY }
            val rRefX = rCode?.referenceRelX?.let { it - rShiftX }
            val rRefY = rCode?.referenceRelY?.let { it - rShiftY }
            fun withinAnchor(f: LabFrameLog): Boolean {
                val lOk = if (lRefX != null && lRefY != null && f.leftRelX != null && f.leftRelY != null) {
                    hypot(f.leftRelX - lRefX, f.leftRelY - lRefY) <= 0.20
                } else true
                val rOk = if (rRefX != null && rRefY != null && f.rightRelX != null && f.rightRelY != null) {
                    hypot(f.rightRelX - rRefX, f.rightRelY - rRefY) <= 0.20
                } else true
                return lOk && rOk
            }
            // 优先仅保留稳定 ON 且 OBSERVED 的双目帧，剔除 TRANSITION 过渡帧与弱观测噪点
            val stableOnObserved = observedBinocular.filter {
                it.leftEmissionPhase == LabEmissionPhase.ON && it.rightEmissionPhase == LabEmissionPhase.ON
            }
            val stableOnInlier = stableOnObserved.filter(::withinAnchor)
            val observedInlier = observedBinocular.filter(::withinAnchor)
            val stableOnOnly = stableOnInlier.size >= 12 || stableOnObserved.size >= 12
            val usable = when {
                stableOnInlier.size >= 12 -> stableOnInlier
                stableOnObserved.size >= 12 -> stableOnObserved
                observedInlier.size >= 12 -> observedInlier
                observedBinocular.size >= 12 -> observedBinocular
                else -> allMeasured
            }

            fun robustTrim(values: List<Double>): List<Double> {
                if (values.size < 8) return values
                val med = median(values) ?: return values
                val absDevs = values.map { abs(it - med) }
                val madSigma = (median(absDevs) ?: 0.0) * 1.4826
                if (madSigma < 0.5) return values
                val limit = max(4.0, 2.5 * madSigma)
                val kept = values.filter { abs(it - med) <= limit }
                return if (kept.size >= 6) kept else values
            }

            val hVals = robustTrim(usable.map { it.hdePrism!! })
            val vVals = robustTrim(usable.map { it.vdePrism!! })
            // 保留原始不对称量供对照。正式水平量只使用独立标定后的聚散分量。
            val asym3dVals = robustTrim(usable.mapNotNull { it.hde3dPrism })
            val verg3dVals = robustTrim(usable.mapNotNull { it.hdeVergence3dPrism })
            val v3dVals = robustTrim(usable.mapNotNull { it.vde3dPrism })

            val primaryH3d = asym3dVals
            val effN = max(1.0, usable.size / max(1.0, medFps * 0.2))
            val hSd = stdDev(hVals)
            val vSd = stdDev(vVals)
            val h3dSd = if (zero == null) stdDev(primaryH3d) else stdDev(verg3dVals.mapNotNull(zero::correct))
            val v3dSd = stdDev(v3dVals)

            // v1.0 PTMF 双眼通过时：主会话眼位直接由「全期稳定 (ON−OFF) 差分 DoG 亚像素映光 + OFF 水平虹膜缘精修圆心 + 中位双目虹膜几何」
            // 一次性 3D 反演得到（完全抵消静态顶灯/窗面/镜片偏心），同时保留逐帧 SD / 95% CI 诚实量化不确定性。
            var sessionHde3d = median(primaryH3d)
            var sessionVde3d = median(v3dVals)
            var sessionVerg3d = median(verg3dVals)
            var sessionHdeLin = median(hVals)
            var sessionVdeLin = median(vVals)
            var uncertainty3d: CornealOptics3D.BinocularUncertainty3D? = null
            val geomRows = usable.ifEmpty { stageRows }
            val medLx = median(geomRows.mapNotNull { f -> f.leftIrisX?.plus(f.leftCenterAdjustment?.flowX ?: 0.0) })
            val medLy = median(geomRows.mapNotNull { f -> f.leftIrisY?.plus(f.leftCenterAdjustment?.flowY ?: 0.0) })
            val medLd = median(geomRows.mapNotNull { it.leftIrisDiameterPx?.toDouble() })
            val medRx = median(geomRows.mapNotNull { f -> f.rightIrisX?.plus(f.rightCenterAdjustment?.flowX ?: 0.0) })
            val medRy = median(geomRows.mapNotNull { f -> f.rightIrisY?.plus(f.rightCenterAdjustment?.flowY ?: 0.0) })
            val medRd = median(geomRows.mapNotNull { it.rightIrisDiameterPx?.toDouble() })
            var refLIrisX: Double? = null
            var refLIrisY: Double? = null
            var refLGlintX: Double? = null
            var refLGlintY: Double? = null
            var refRIrisX: Double? = null
            var refRIrisY: Double? = null
            var refRGlintX: Double? = null
            var refRGlintY: Double? = null

            if (usedPtmf && codeBothVerified && lCode?.referenceRelX != null && lCode.referenceRelY != null &&
                rCode?.referenceRelX != null && rCode.referenceRelY != null
            ) {
                val adjLRelX = lCode.referenceRelX - lShiftX
                val adjLRelY = lCode.referenceRelY - lShiftY
                val adjRRelX = rCode.referenceRelX - rShiftX
                val adjRRelY = rCode.referenceRelY - rShiftY
                sessionHdeLin = (adjLRelX * nasalSign - adjRRelX * (-nasalSign)) * kPrismPerRadius
                sessionVdeLin = (adjLRelY - adjRRelY) * kPrismPerRadius
                if (intrinsics != null && medLx != null && medLy != null && medLd != null &&
                    medRx != null && medRy != null && medRd != null
                ) {
                    val lRad = medLd * 0.5
                    val rRad = medRd * 0.5
                    refLIrisX = medLx + lShiftX * lRad
                    refLIrisY = medLy + lShiftY * lRad
                    refLGlintX = medLx + lCode.referenceRelX * lRad
                    refLGlintY = medLy + lCode.referenceRelY * lRad
                    refRIrisX = medRx + rShiftX * rRad
                    refRIrisY = medRy + rShiftY * rRad
                    refRGlintX = medRx + rCode.referenceRelX * rRad
                    refRGlintY = medRy + rCode.referenceRelY * rRad
                    val agg3d = CornealOptics3D.solveBinocular(
                        leftIrisX = refLIrisX,
                        leftIrisY = refLIrisY,
                        leftGlintX = refLGlintX,
                        leftGlintY = refLGlintY,
                        leftIrisDiameterPx = medLd,
                        rightIrisX = refRIrisX,
                        rightIrisY = refRIrisY,
                        rightGlintX = refRGlintX,
                        rightGlintY = refRGlintY,
                        rightIrisDiameterPx = medRd,
                        intrinsics = intrinsics,
                        nasalSign = nasalSign.toDouble(),
                        farFixation = stage == LabStage.FAR_FIXATION,
                    )
                    if (agg3d != null) {
                        sessionHde3d = agg3d.hdeAsymmetryPrism
                        sessionVde3d = agg3d.vdePrism
                        sessionVerg3d = agg3d.hdeVergencePrism
                    }
                }
            } else if (intrinsics != null && medLx != null && medLy != null && medLd != null &&
                medRx != null && medRy != null && medRd != null
            ) {
                refLIrisX = medLx
                refLIrisY = medLy
                refLGlintX = median(geomRows.mapNotNull { it.leftGlintX?.toDouble() })
                refLGlintY = median(geomRows.mapNotNull { it.leftGlintY?.toDouble() })
                refRIrisX = medRx
                refRIrisY = medRy
                refRGlintX = median(geomRows.mapNotNull { it.rightGlintX?.toDouble() })
                refRGlintY = median(geomRows.mapNotNull { it.rightGlintY?.toDouble() })
            }

            if (intrinsics != null && medLd != null && medRd != null &&
                refLIrisX != null && refLIrisY != null && refLGlintX != null && refLGlintY != null &&
                refRIrisX != null && refRIrisY != null && refRGlintX != null && refRGlintY != null
            ) {
                // P0-3：按实际虹膜像素分辨率、OFF 虹膜缘精修质量与光码相关性标定解析雅可比噪声尺度
                val resScale = (0.5 * (medLd + medRd) / 60.0).coerceIn(0.6, 3.0)
                val lRefinedGood = (lCode?.irisRefineScore ?: 0.0) >= 25.0
                val rRefinedGood = (rCode?.irisRefineScore ?: 0.0) >= 25.0
                val minHo = min(lCode?.heldOutCorrelation ?: 0.0, rCode?.heldOutCorrelation ?: 0.0)
                val codeNoiseBoost = if (config.codingScheme.usesTemporalCode && minHo < 0.55) 1.35 else 1.0
                val noiseModel = CornealOptics3D.NoiseModel3D(
                    glintJitterPx = 0.35 * resScale * codeNoiseBoost,
                    irisJitterPx = 0.55 * resScale,
                    sharedDiameterBiasPx = 1.1 * resScale,
                    sharedLightOffsetXMm = 0.8,
                    sharedLightOffsetYMm = 1.0,
                    sharedLeftBiasPx = (if (lRefinedGood) 0.55 else 1.15) * resScale,
                    sharedRightBiasPx = (if (rRefinedGood) 0.55 else 1.15) * resScale,
                    sharedVerticalBiasPx = 0.85 * resScale,
                )
                uncertainty3d = CornealOptics3D.propagateUncertainty(
                    leftIrisX = refLIrisX,
                    leftIrisY = refLIrisY,
                    leftGlintX = refLGlintX,
                    leftGlintY = refLGlintY,
                    leftIrisDiameterPx = medLd,
                    rightIrisX = refRIrisX,
                    rightIrisY = refRIrisY,
                    rightGlintX = refRGlintX,
                    rightGlintY = refRGlintY,
                    rightIrisDiameterPx = medRd,
                    intrinsics = intrinsics,
                    nasalSign = nasalSign.toDouble(),
                    farFixation = stage == LabStage.FAR_FIXATION,
                    effectiveFrames = max(1, usable.size),
                    noise = noiseModel,
                )
            }

            // 融合 σ_geom、光码留出相关与有效双目帧数构成统一物理质量门控分（[0, 1]）
            val lVer = lCode?.codeVerified == true
            val rVer = rCode?.codeVerified == true
            val codeFactor = if (!config.codingScheme.usesTemporalCode) {
                0.55
            } else {
                val minHo = min(lCode?.heldOutCorrelation ?: 0.0, rCode?.heldOutCorrelation ?: 0.0).coerceIn(0.0, 1.0)
                if (lVer && rVer) minHo else 0.25 * minHo
            }
            val geomFactor = uncertainty3d?.sigmaHdePrism?.let { s ->
                kotlin.math.exp(-0.5 * (s / 4.0) * (s / 4.0))
            } ?: 0.0
            val frameFactor = min(1.0, usable.size / 36.0)
            val physicalQuality = if (sessionHde3d != null && uncertainty3d != null) {
                (0.45 * codeFactor + 0.40 * geomFactor + 0.15 * frameFactor).coerceIn(0.0, 1.0)
            } else null

            return LabAlignmentMetrics(
                stage = stage,
                hdePrism = sessionHdeLin,
                vdePrism = sessionVdeLin,
                hdeSdPrism = hSd,
                vdeSdPrism = vSd,
                hdeCi95HalfPrism = hSd?.let { 1.96 * it / sqrt(effN) },
                vdeCi95HalfPrism = vSd?.let { 1.96 * it / sqrt(effN) },
                rawAsymmetryPrism = sessionHde3d,
                calibratedHorizontal = zero != null && sessionVerg3d != null,
                hde3dPrism = sessionVerg3d?.let { zero?.correct(it) },
                vde3dPrism = sessionVde3d,
                hde3dSdPrism = h3dSd,
                vde3dSdPrism = v3dSd,
                hde3dCi95HalfPrism = h3dSd?.let { 1.96 * hypot(it / sqrt(effN),zero?.noise ?: 0.0) },
                vde3dCi95HalfPrism = v3dSd?.let { 1.96 * it / sqrt(effN) },
                hdeVergence3dPrism = sessionVerg3d,
                sigmaGeomHdePrism = uncertainty3d?.sigmaHdePrism,
                sigmaGeomVdePrism = uncertainty3d?.sigmaVdePrism,
                sigmaGeomIndependentPrism = uncertainty3d?.sigmaHdeIndependentPrism,
                sigmaGeomSharedPrism = uncertainty3d?.sigmaHdeSharedPrism,
                physicalQualityScore = physicalQuality,
                stableOnOnly = stableOnOnly,
                validBinocularFrames = usable.size,
                totalStageFrames = stageRows.size,
                leftCodeVerified = lVer,
                rightCodeVerified = rVer,
            )
        }

        val nearMetrics = if (fixedPlan == null) computeAlignment(LabStage.NEAR_FIXATION, nearL, nearR)
            else fixedReview?.takeIf { it.usable }?.eight?.let { e ->
                val value = requireNotNull(e.full)
                LabAlignmentMetrics(
                    stage = LabStage.NEAR_FIXATION, rawAsymmetryPrism = value.h,
                    hdeVergence3dPrism = value.c, vde3dPrism = value.v,
                    stableOnOnly = true, validBinocularFrames = e.jointFrames,
                    totalStageFrames = frameLogs.count { it.stage == LabStage.NEAR_FIXATION },
                    leftCodeVerified = true, rightCodeVerified = true,
                )
            }
        val farMetrics = computeAlignment(LabStage.FAR_FIXATION, farL, farR)
        val nearVerifiedBoth = (nearL?.codeVerified == true && nearR?.codeVerified == true)
        val nearOrthoConfirmed = nearVerifiedBoth &&
            nearMetrics != null &&
            nearMetrics.validBinocularFrames >= 12 &&
            abs(nearMetrics.hde3dPrism ?: 99.0) < 5.0 &&
            abs(nearMetrics.vde3dPrism ?: nearMetrics.vdePrism ?: 99.0) < 5.0
        val leftNearAnchor = if (nearL?.referenceRelX != null && nearL.referenceRelY != null) {
            (nearL.referenceRelX - (nearL.irisRefineRelX ?: 0.0)) to (nearL.referenceRelY - (nearL.irisRefineRelY ?: 0.0))
        } else null
        val rightNearAnchor = if (nearR?.referenceRelX != null && nearR.referenceRelY != null) {
            (nearR.referenceRelX - (nearR.irisRefineRelX ?: 0.0)) to (nearR.referenceRelY - (nearR.irisRefineRelY ?: 0.0))
        } else null
        val coverSummary = computeCoverKinematics(
            enrichedFrames = enrichedFrames,
            kPrismPerRadius = kPrismPerRadius,
            codeConfirmed = nearVerifiedBoth && calibration.verified,
            leftAnchorRel = leftNearAnchor,
            rightAnchorRel = rightNearAnchor,
            nearBinocularOrtho = nearOrthoConfirmed,
        )
        val pursuitMetrics = computePursuit()

        val leftScatter = buildScatter(enrichedFrames, isLeft = true)
        val rightScatter = buildScatter(enrichedFrames, isLeft = false)

        // 综合分级（对齐 ScreeningAssessment 严格统计门控）：
        // 仅当「测量稳定且越线」或「95% 置信区间下界仍越线」才判显著异常；
        // 越线但抖动大导致误差区间覆盖判定线时，判为 INCONCLUSIVE（证据不足/波动大），绝不误报高度斜视。
        val nearHVal = nearMetrics?.hde3dPrism?.takeIf { zero != null }
        val nearVVal = nearMetrics?.vde3dPrism ?: nearMetrics?.vdePrism
        val nearH = abs(nearHVal ?: 0.0)
        val nearV = abs(nearVVal ?: 0.0)
        val nearHSd = nearMetrics?.hde3dSdPrism ?: nearMetrics?.hdeSdPrism ?: Double.MAX_VALUE
        val nearVSd = nearMetrics?.vde3dSdPrism ?: nearMetrics?.vdeSdPrism ?: Double.MAX_VALUE
        val nearHCi = nearMetrics?.hde3dCi95HalfPrism ?: nearMetrics?.hdeCi95HalfPrism ?: 0.0
        val nearVCi = nearMetrics?.vde3dCi95HalfPrism ?: nearMetrics?.vdeCi95HalfPrism ?: 0.0
        val verticalReady = (nearMetrics?.validBinocularFrames ?: 0) >= 12 && nearVVal != null
        val nearReady = verticalReady && nearHVal != null
        val nearVerified = nearMetrics?.let { it.leftCodeVerified && it.rightCodeVerified } == true

        val nearHStable = nearHSd <= StrabismusProtocol.STABLE_SD_H_PRISM
        val nearVStable = nearVSd <= 3.0 // 3D 球面垂直灵敏度略高于线性，稳定 SD 上限取 3.0Δ
        val nearHAbnormal = nearReady && (
            (nearHStable && nearH >= StrabismusProtocol.HIGH_H_PRISM) ||
                (nearH - nearHCi >= StrabismusProtocol.HIGH_H_PRISM)
            )
        // 无头托前置相机下垂直方向受上眼睑非对称遮挡及镜片折射影响（σ_geom VDE ≈ 4.8Δ，健康眼实测假偏斜可达 8–12Δ）：
        // 1) 主高风险判据锚定精度更高的水平偏斜（HDE3D ≥ 10Δ）；
        // 2) 垂直门限提高至 ≥ 16.0Δ（> 3×σ_geom VDE）且扣除 σ_geom 余量后仍显著；
        // 3) 孤立垂直超线（无水平异常且无遮盖复位佐证）最高只报 SUSPECT，绝不单独触发 HIGH_RISK。
        val nearVThreshold = 16.0
        val nearVSigmaFloor = (nearMetrics?.sigmaGeomVdePrism ?: 0.0) * 0.75
        val nearVMargin = max(nearVCi, nearVSigmaFloor)
        val nearVAbnormal = verticalReady && (
            (nearVStable && nearV >= nearVThreshold && nearV - nearVMargin >= 12.0) ||
                (nearV - nearVMargin >= nearVThreshold)
            )
        val nearAbnormal = nearHAbnormal || nearVAbnormal
        val nearHUncertain = nearReady && !nearHAbnormal && nearH >= StrabismusProtocol.HIGH_H_PRISM
        val nearVUncertain = verticalReady && !nearVAbnormal && nearV >= nearVThreshold
        val nearUncertain = nearHUncertain || nearVUncertain

        val coverMedian = coverSummary.overallMedianPrism
        val coverNoise = coverSummary.noiseFloorPrism
        val coverAbnormal = calibration.verified && coverSummary.significant
        val bsiAbnormal = (pursuitMetrics?.bsi ?: 1.0) < StrabismusProtocol.BSI_ABNORMAL

        val verticalCorroborated = nearHAbnormal || coverAbnormal
        val highRiskTriggered = nearHAbnormal || (nearVAbnormal && verticalCorroborated)
        val riskGrade = when {
            fixedPlan != null -> LabRiskGrade.INCONCLUSIVE
            research && zero == null -> LabRiskGrade.INCONCLUSIVE
            guided && (status != LabSessionStatus.COMPLETED ||
                (config.includeCover && (!calibration.verified || zero == null)) ||
                (config.includeNear && !nearVerifiedBoth) ||
                (config.includeFar && (farL?.codeVerified != true || farR?.codeVerified != true))) -> LabRiskGrade.INCONCLUSIVE
            highRiskTriggered && (nearVerified || !config.codingScheme.usesTemporalCode) -> LabRiskGrade.HIGH_RISK
            nearAbnormal || coverAbnormal || bsiAbnormal -> LabRiskGrade.SUSPECT
            nearUncertain -> LabRiskGrade.INCONCLUSIVE
            nearReady && (nearVerified || !config.codingScheme.usesTemporalCode) -> LabRiskGrade.NORMAL
            else -> LabRiskGrade.INCONCLUSIVE
        }

        val triggerDesc = when {
            nearHAbnormal && nearVAbnormal -> "看近 3D HDE ${fmt1(nearH)}Δ / VDE ${fmt1(nearV)}Δ"
            nearHAbnormal -> "看近 3D HDE ${fmt1(nearH)}Δ (±${fmt1(nearHCi)})"
            nearVAbnormal -> "看近 3D VDE ${fmt1(nearV)}Δ (±${fmt1(nearVMargin)})"
            nearHUncertain -> "看近 3D HDE ${fmt1(nearH)}Δ ± ${fmt1(nearHCi)}Δ 波动较大"
            nearVUncertain -> "看近 3D VDE ${fmt1(nearV)}Δ ± ${fmt1(nearVMargin)}Δ 波动较大"
            else -> "看近 3D HDE ${fmt1(nearH)}Δ"
        }

        val codeScore = listOfNotNull(nearL, nearR, farL, farR).let { list ->
            if (list.isEmpty()) 0.0 else list.count { it.codeVerified }.toDouble() / list.size
        }
        val measuredFrameCount = frameLogs.count { it.rejectionReason != REACTION_BUFFER_REASON }
        val validRatio = if (measuredFrameCount > 0) validFrameCounter.toDouble() / measuredFrameCount else 0.0
        val confidenceScore = (0.45 * validRatio + 0.40 * codeScore + 0.15 * (if (nearReady) 1.0 else 0.0)).coerceIn(0.0, 1.0)

        val notes = buildList {
            if (fullScreenPlan != null) {
                add("全屏编码 3×2 · 64 槽 · 125 ms/槽，屏幕中心由双眼灰度图离线定位。")
            } else add("搜索半径 ${fmt2(config.searchRadiusFraction.toDouble())} R · ${config.codingScheme.label} · ${config.chipDurationMs} ms" +
                if (config.includeCover) " · 遮盖上下灯分时编码" else "")
            if (research) {
                if ((fixedPlan != null || zero == null) && nearMetrics != null) add("水平聚散量未做单眼零位校准，仅供研究对照。")
                attempts.filter { it.outcome == "REJECTED" || it.outcome == "RETRY" }.forEach {
                    add("${it.stage.title}第 ${it.number} 次 · ${it.prompt ?: it.reason.orEmpty()}")
                }
            }
            fixedReview?.let {
                add(it.detail)
                if (it.warningLabel.isNotEmpty()) add(it.warningLabel)
                add("灯序回调 ${it.shownChips}/64 · ${it.shadowLabel}")
                if (!it.usable) add(it.mainLabel)
            }
            nearMetrics?.takeIf { fixedPlan == null }?.let { nm ->
                val ver = if (nearVerified) "双眼光码通过" else "光码未全过"
                val onTag = if (nm.stableOnOnly) "稳定ON帧" else "全测帧"
                val sigmaTag = nm.sigmaGeomHdePrism?.let { " ±σ_geom ${fmt1(it)}Δ" } ?: ""
                val qTag = nm.physicalQualityScore?.let { " · 物理质量 ${fmt2(it)}" } ?: ""
                val h3d = nm.hde3dPrism?.let { "3D HDE ${fmt1(it)}Δ$sigmaTag / VDE ${fmt1(nm.vde3dPrism ?: 0.0)}Δ" }
                val hLin = nm.hdePrism?.let { "线性 ${fmt1(it)}Δ" }
                val detail = listOfNotNull(h3d, hLin).let { items ->
                    when {
                        items.isEmpty() -> "有效双目帧不足"
                        h3d != null && hLin != null -> "$h3d（对照 $hLin）"
                        else -> items.joinToString(" / ")
                    }
                }
                add("看近眼位：$detail，有效 ${nm.validBinocularFrames} 帧（$onTag · $ver$qTag）")
                if (!nearVAbnormal && nearV >= 6.0 && !nearHAbnormal) {
                    add("垂直眼位提示：3D VDE ${fmt1(nearVVal ?: 0.0)}Δ；无头托下垂直读数易受上眼睑非对称遮挡影响，不作为独立高风险判据")
                }
            }
            farMetrics?.let { fm ->
                val sigmaTag = fm.sigmaGeomHdePrism?.let { " ±σ ${fmt1(it)}Δ" } ?: ""
                val h3d = fm.hde3dPrism?.let { "3D HDE ${fmt1(it)}Δ$sigmaTag / VDE ${fmt1(fm.vde3dPrism ?: 0.0)}Δ" }
                val hLin = fm.hdePrism?.let { "线性 ${fmt1(it)}Δ" }
                val detail = listOfNotNull(h3d, hLin).joinToString(" / ").ifBlank { "未通过双眼光码验证" }
                add("看远眼位：$detail，有效 ${fm.validBinocularFrames} 帧")
            }
            if (coverSummary.events.isNotEmpty()) {
                val tropiaTxt = coverSummary.tropiaMedianPrism?.let { "显斜对侧 ${fmt1(it)}Δ" } ?: "显斜 —"
                val phoriaTxt = coverSummary.phoriaMedianPrism?.let { "隐斜/IXT 同侧 ${fmt1(it)}Δ" } ?: "隐斜 —"
                add("遮盖动力学：${coverSummary.classification}（$tropiaTxt · $phoriaTxt · 噪声底 ${coverNoise?.let(::fmt1) ?: "—"}Δ）")
            }
            pursuitMetrics?.bsi?.let {
                add("平滑追踪 BSI（400ms 窗）：${fmt2(it)}（r_h ${pursuitMetrics.rHorizontal?.let(::fmt2) ?: "—"}，r_v ${pursuitMetrics.rVertical?.let(::fmt2) ?: "—"}）")
            }
        }

        val allDisplayEvents = (priorAttempts + stageDisplayEvents.map { it.key to it.value })
            .flatMap { (st, list) ->
                list.map { ev ->
                    LabDisplayEventRecord(
                        stage = st,
                        hostTimeSec = ev.hostTimeSec,
                        callbackHostTimeSec = ev.callbackHostTimeSec,
                        intensity = ev.intensity,
                        code = ev.code,
                        chip = ev.chip,
                        elapsedSec = ev.elapsedSec,
                        screenBrightness = ev.screenBrightness,
                        activeLightSlot = ev.activeLightSlot,
                        activeLightOffsetXMm = ev.activeLightOffsetXMm,
                        activeLightOffsetYMm = ev.activeLightOffsetYMm,
                        screenPatternProtocol = ev.screenPatternProtocol,
                        screenPatternMask = ev.screenPatternMask,
                    )
                }
            }
            .sortedBy { it.hostTimeSec }

        val auditMeta = LabCaptureAuditMeta(
            appVersion = auditAppVersion,
            gitCommit = auditGitCommit,
            clockDomain = auditClockDomain,
            displayClockDomain = auditDisplayClockDomain,
            intrinsicsSource = lastIntrinsicsSource,
            mirrored = lastMirrored,
            cropNote = lastCropNote,
            exposureSource = lastExposureSource,
            medianExposureMs = median(exposureSamplesSec)?.let { it * 1000.0 },
            exposureLockedStages = exposureLockedStages.sorted(),
            droppedFramesCount = droppedFramesTotal,
            lightOffsetCalibrationSource = if (config.lightOffsetXMm == 0.0 && config.lightOffsetYMm == 27.0) {
                "CONFIG_DEFAULT"
            } else {
                "CUSTOM_MEASURED"
            },
            stageStartTimesSec = stageStartTimesSec.mapKeys { it.key.name },
            stageDurationsSec = stageDurationsSec.mapKeys { it.key.name },
        )

        return LabSessionReport(
            sessionId = sessionId,
            schemaVersion = if (fixedPlan != null) 4 else if (research) 3 else 2,
            algorithmVersion = if (fixedPlan != null) FIXED_VERSION else if (research) RESEARCH_VERSION else "lab-vergence-m15-v2",
            fixedPlan = fixedPlan,
            fixedReview = fixedReview,
            attempts = attempts.toList(),
            coverCoding = if (config.includeCover) CodedCover.SCHEME else null,
            coverCodeVerified = calibration.verified,
            leftZeroPrism = zero?.left,
            rightZeroPrism = zero?.right,
            zeroNoisePrism = zero?.noise,
            createdAtMs = sessionStartMs,
            sessionStatus = status,
            terminationReason = terminationReason,
            platform = platformName,
            deviceModel = deviceModel,
            sourceWidth = lastSourceW,
            sourceHeight = lastSourceH,
            cameraIntrinsics = intrinsics,
            auditMeta = auditMeta,
            medianFps = medFps,
            durationSec = max(0.0, (endMs - sessionStartMs) / 1000.0),
            config = config,
            riskGrade = riskGrade,
            confidenceScore = confidenceScore,
            headline = when {
                status == LabSessionStatus.CANCELLED -> "本次已取消，保留已采记录"
                fullScreenPlan != null && status == LabSessionStatus.COMPLETED && attempts.lastOrNull()?.accepted == true ->
                    "全屏编码已录满 8 秒 · 待离线定位"
                fullScreenPlan != null -> attempts.lastOrNull()?.prompt ?: "全屏编码未完成，保留已采记录"
                fixedPlan != null && fixedReview == null -> "看近未录满 8 秒，保留原始记录"
                fixedPlan != null && nearMetrics == null -> "看近已录满 8 秒 · 读数待复核"
                fixedPlan != null && config.includeCover && !coverAccepted -> "看近已录满，遮盖对照未完成"
                fixedPlan != null -> "看近已录满 8 秒 · 水平聚散量未校准"
                research && config.includeNear && nearMetrics == null -> attempts.lastOrNull { it.stage == LabStage.NEAR_FIXATION }
                    ?.prompt?.let { "看近未通过 · $it" } ?: "看近未完成，未输出度数"
                research && nearMetrics != null && config.includeFar && farMetrics == null -> "看近通过，看远未完成"
                research && nearMetrics != null && config.includeCover && !coverAccepted -> "看近通过，遮盖对照未完成"
                research && nearMetrics != null && status != LabSessionStatus.COMPLETED -> "看近通过，保留已完成环节"
                research && zero == null && nearMetrics != null -> "看近通过 · 水平聚散量未校准"
                riskGrade == LabRiskGrade.HIGH_RISK -> "检测到持续且显著的眼位偏斜（$triggerDesc）"
                riskGrade == LabRiskGrade.SUSPECT -> {
                    val detail = when {
                        coverAbnormal -> coverSummary.classification ?: triggerDesc
                        nearVAbnormal && !nearHAbnormal -> "$triggerDesc（孤立垂直读数偏大，需排除上眼睑遮挡）"
                        else -> triggerDesc
                    }
                    "存在可疑眼位或遮盖再注视信号（$detail）"
                }
                riskGrade == LabRiskGrade.NORMAL -> "本次科研采集未见显著眼位偏斜（看近 3D HDE ${fmt1(nearH)}Δ）"
                zero == null -> if (config.includeCover) "单眼标定不足，水平量仅供研究" else "未采集单眼零位，仅供研究"
                else -> if (nearUncertain) "测得眼位接近门槛但抖动较大（$triggerDesc），建议复测" else "有效光码或双眼帧不足，请在 Debug 页核查拒判原因"
            },
            summaryNotes = notes,
            nearMetrics = nearMetrics,
            farMetrics = farMetrics,
            coverRefixations = coverSummary.events,
            coverMedianPrism = coverMedian,
            coverTropiaMedianPrism = coverSummary.tropiaMedianPrism,
            coverPhoriaMedianPrism = coverSummary.phoriaMedianPrism,
            coverClassification = if (!config.includeCover || calibration.verified) coverSummary.classification
                else "遮盖光码未通过",
            coverNoiseFloorPrism = coverNoise,
            pursuitMetrics = pursuitMetrics,
            nearLeftCode = nearL,
            nearRightCode = nearR,
            farLeftCode = farL,
            farRightCode = farR,
            leftScatter = leftScatter,
            rightScatter = rightScatter,
            rejectionCounts = rejectionCounts.toMap(),
            totalFrames = frameCounter,
            validFrames = validFrameCounter,
            frames = enrichedFrames,
            displayEvents = allDisplayEvents,
        )
    }

    private data class CoverKinematicsSummary(
        val events: List<LabCoverRefixation>,
        val overallMedianPrism: Double?,
        val tropiaMedianPrism: Double?,
        val phoriaMedianPrism: Double?,
        val classification: String?,
        val noiseFloorPrism: Double?,
        val significant: Boolean = false,
    )

    /**
     * 遮盖动力学核心分析（v1.0.1 抗环境反光跳点与头动伪影加固）：
     * 1. 仅用看近稳定 ON + OBSERVED 帧计算 500ms 稳态窗位移 95% 分位噪声底；
     * 2. 对每次 COVER（遮盖）和 UNCOVER（去遮盖）动作，沿逐帧 visibilityContrast 向前回溯 1200ms 锁定精确拐点；
     * 3. 遮盖阶段常亮映光仅采用 OBSERVED 且处于看近锚点 ±0.32R 内的连续点（坚决屏蔽 WEAK 边缘顶灯跳点）；
     * 4. COVER_CONTRALATERAL 基线窗取遮盖前干净双眼段 [-450, -120]ms（避开手掌横扫与关键点崩坏瞬间），
     *    水平位移与抬头俯仰垂直伪影分轴门控（|Δpitch| > 4° 屏蔽垂直分量），并要求映光与虹膜眼角坐标 normX 同向一致；
     * 5. 若看近光码已双目实锤正位（|HDE3D| < 5Δ && |VDE3D| < 5Δ），对矛盾的高幅对侧显斜信号执行跨阶段物理过滤。
     */
    private fun computeCoverKinematics(
        enrichedFrames: List<LabFrameLog>,
        kPrismPerRadius: Double,
        codeConfirmed: Boolean,
        leftAnchorRel: Pair<Double, Double>? = null,
        rightAnchorRel: Pair<Double, Double>? = null,
        nearBinocularOrtho: Boolean = false,
    ): CoverKinematicsSummary {
        val coverFrames = enrichedFrames.filter { it.stage == LabStage.COVER_TEST && it.rejectionReason != RETRIED_STAGE }
        val nearAll = enrichedFrames.filter { it.stage == LabStage.NEAR_FIXATION && it.valid }
        val nearStable = nearAll.filter {
            it.leftEmissionPhase == LabEmissionPhase.ON && it.leftGlintSource == LabGlintSource.OBSERVED &&
                it.rightEmissionPhase == LabEmissionPhase.ON && it.rightGlintSource == LabGlintSource.OBSERVED
        }.ifEmpty { nearAll }

        // 使用「前 100ms 稳态中位 → 500ms 后 150ms 稳态中位」的差值算噪声底，与去遮盖口径一致
        val noiseSamples = mutableListOf<Double>()
        for (i in nearStable.indices) {
            val t0 = nearStable[i].timestampMs
            val early = nearStable.filter { it.timestampMs in t0..(t0 + 120L) && it.leftRelX != null && it.leftRelY != null }
            val late = nearStable.filter { it.timestampMs in (t0 + 450L)..(t0 + 620L) && it.leftRelX != null && it.leftRelY != null }
            if (early.size >= 2 && late.size >= 2) {
                val dx = median(late.map { it.leftRelX!!.toDouble() })!! - median(early.map { it.leftRelX!!.toDouble() })!!
                val dy = median(late.map { it.leftRelY!!.toDouble() })!! - median(early.map { it.leftRelY!!.toDouble() })!!
                noiseSamples += hypot(dx, dy) * kPrismPerRadius
            }
        }
        val noiseFloor = noiseSamples.sorted().takeIf { it.size >= 5 }?.let { it[(it.size * 0.95).toInt().coerceAtMost(it.lastIndex)] }

        val nearLeftBaseX = leftAnchorRel?.first ?: median(nearStable.mapNotNull { it.leftRelX?.toDouble() })
        val nearRightBaseX = rightAnchorRel?.first ?: median(nearStable.mapNotNull { it.rightRelX?.toDouble() })
        // 若看近无锚点，则用遮盖期该眼所有 OBSERVED 帧的中位数作空间门控参考，拦截边缘静态环境灯跳点
        val fallbackLeftAnchor = run {
            val obs = coverFrames.filter { it.leftGlintSource == LabGlintSource.OBSERVED && it.leftRelX != null && it.leftRelY != null }
            val mx = median(obs.map { it.leftRelX!!.toDouble() })
            val my = median(obs.map { it.leftRelY!!.toDouble() })
            if (mx != null && my != null) mx to my else null
        }
        val fallbackRightAnchor = run {
            val obs = coverFrames.filter { it.rightGlintSource == LabGlintSource.OBSERVED && it.rightRelX != null && it.rightRelY != null }
            val mx = median(obs.map { it.rightRelX!!.toDouble() })
            val my = median(obs.map { it.rightRelY!!.toDouble() })
            if (mx != null && my != null) mx to my else null
        }
        val leftGateAnchor = leftAnchorRel ?: fallbackLeftAnchor
        val rightGateAnchor = rightAnchorRel ?: fallbackRightAnchor

        val baseLeftVis = median(nearAll.mapNotNull { it.leftVisibilityContrast?.toDouble() })
            ?: median(coverFrames.mapNotNull { it.leftVisibilityContrast?.toDouble()?.takeIf { v -> v >= 20.0 } }) ?: 50.0
        val baseRightVis = median(nearAll.mapNotNull { it.rightVisibilityContrast?.toDouble() })
            ?: median(coverFrames.mapNotNull { it.rightVisibilityContrast?.toDouble()?.takeIf { v -> v >= 20.0 } }) ?: 50.0

        fun visOf(f: LabFrameLog, eye: VisionEye): Double? =
            if (eye == VisionEye.LEFT) f.leftVisibilityContrast?.toDouble() else f.rightVisibilityContrast?.toDouble()

        fun baseVisOf(eye: VisionEye): Double = if (eye == VisionEye.LEFT) baseLeftVis else baseRightVis

        /** 向前回溯精确去遮盖拐点（对比度从遮盖低谷首次跨过 35% 阶跃并持续上升的毫秒首帧）。 */
        fun refineUncoverOnsetMs(eye: VisionEye, markTimeMs: Long, confirmedMs: Long): Long {
            val searchEnd = max(markTimeMs, confirmedMs)
            val searchStart = markTimeMs - 1_200L
            val seg = coverFrames.filter { it.timestampMs in searchStart..searchEnd }
            if (seg.size < 4) return markTimeMs
            val visVals = seg.mapNotNull { visOf(it, eye) }
            if (visVals.isEmpty()) return markTimeMs
            val vMin = visVals.min()
            val vHigh = max(baseVisOf(eye), visVals.max())
            if (vHigh - vMin < 10.0) return markTimeMs
            val thresh = vMin + (vHigh - vMin) * 0.35
            var lastLowIdx = -1
            for (i in seg.indices.reversed()) {
                val v = visOf(seg[i], eye) ?: continue
                if (v < thresh) {
                    lastLowIdx = i
                    break
                }
            }
            return if (lastLowIdx in 0 until seg.lastIndex) seg[lastLowIdx + 1].timestampMs else markTimeMs
        }

        /** 向前回溯精确遮盖生效拐点（被遮眼对比度首次跌破 65% 基线的下降沿首帧）。 */
        fun refineCoverOnsetMs(coveredEye: VisionEye, markTimeMs: Long, confirmedMs: Long): Long {
            val searchEnd = max(markTimeMs, confirmedMs)
            val searchStart = markTimeMs - 1_200L
            val seg = coverFrames.filter { it.timestampMs in searchStart..searchEnd }
            if (seg.size < 4) return markTimeMs
            val vBase = baseVisOf(coveredEye)
            val thresh = vBase * 0.65
            var lastHighIdx = -1
            for (i in seg.indices.reversed()) {
                val v = visOf(seg[i], coveredEye) ?: continue
                if (v >= thresh) {
                    lastHighIdx = i
                    break
                }
            }
            return if (lastHighIdx in 0 until seg.lastIndex) seg[lastHighIdx + 1].timestampMs else markTimeMs
        }

        data class RawSample(val timeMs: Long, val x: Double, val y: Double, val fromGlint: Boolean)
        data class AnalyzedCoverEvent(val event: LabCoverRefixation, val reliable: Boolean)

        fun analyzeEyeWindow(
            mark: RecordedCoverMark,
            observedEye: VisionEye,
            eventType: String,
            onsetMs: Long,
        ): AnalyzedCoverEvent? {
            val winStart = if (eventType == "COVER_CONTRALATERAL") onsetMs - 480L else onsetMs - 120L
            val window = coverFrames.filter { it.timestampMs in winStart..(onsetMs + 850L) }
            if (window.size < 5) return null

            val gateAnchor = if (observedEye == VisionEye.LEFT) leftGateAnchor else rightGateAnchor
            val minVisGate = max(18.0, baseVisOf(observedEye) * 0.55)

            // 提取高置信 OBSERVED 角膜映光（彻底排除 WEAK 边缘环境灯跳点与头姿崩坏帧），并与归一化虹膜轨迹对齐融合
            val glintPoints = mutableListOf<Triple<Long, Double, Double>>()
            val irisPoints = mutableListOf<Triple<Long, Double, Double>>()
            // 归一化眼裂坐标到虹膜半径单位的经验换算（眼裂宽约 2.6× 虹膜直径 ≈ 5.2× 虹膜半径）
            val normToRelScale = 5.2
            for (f in window) {
                val yaw = f.yawDeg
                val pitch = f.pitchDeg
                val roll = f.rollDeg
                val framePoseClean = yaw == null || pitch == null || roll == null ||
                    (abs(yaw) <= 18f && abs(pitch) <= 22f && abs(roll) <= 15f)
                if (!framePoseClean) continue

                val ear = (if (observedEye == VisionEye.LEFT) f.leftEar else f.rightEar)?.toDouble() ?: 1.0
                val vis = visOf(f, observedEye) ?: 0.0
                if (ear < 0.14 || vis < minVisGate) continue

                val gx = if (observedEye == VisionEye.LEFT) f.leftRelX?.toDouble() else f.rightRelX?.toDouble()
                val gy = if (observedEye == VisionEye.LEFT) f.leftRelY?.toDouble() else f.rightRelY?.toDouble()
                val src = if (observedEye == VisionEye.LEFT) f.leftGlintSource else f.rightGlintSource
                val ph = if (observedEye == VisionEye.LEFT) f.leftEmissionPhase else f.rightEmissionPhase
                val inAnchorGate = if (gx != null && gy != null && gateAnchor != null) {
                    hypot(gx - gateAnchor.first, gy - gateAnchor.second) <= 0.32
                } else true
                val conf = (if (observedEye == VisionEye.LEFT) f.leftGlintConfidence else f.rightGlintConfidence)?.toDouble() ?: 0.0
                val srcOk = src == LabGlintSource.OBSERVED ||
                    (src == LabGlintSource.WEAK && ph != LabEmissionPhase.TRANSITION && conf >= 0.35)
                if (gx != null && gy != null && srcOk && ph != LabEmissionPhase.OFF && inAnchorGate) {
                    glintPoints += Triple(f.timestampMs, gx, gy)
                }

                val nx = if (observedEye == VisionEye.LEFT) f.leftNormX?.toDouble() else f.rightNormX?.toDouble()
                val ny = if (observedEye == VisionEye.LEFT) f.leftNormY?.toDouble() else f.rightNormY?.toDouble()
                if (nx != null && ny != null) {
                    // 虹膜向右移相当于映光相对虹膜向左移，取负号保持与 glintRel 方向一致
                    irisPoints += Triple(f.timestampMs, -nx * normToRelScale, -ny * normToRelScale)
                }
            }

            // 用重合帧对齐虹膜轨迹与角膜映光的零点偏置
            val glintByT = glintPoints.associateBy { it.first }
            val offsetXs = mutableListOf<Double>()
            val offsetYs = mutableListOf<Double>()
            for ((t, ix, iy) in irisPoints) {
                val g = glintByT[t] ?: continue
                offsetXs += g.second - ix
                offsetYs += g.third - iy
            }
            val offX = median(offsetXs) ?: 0.0
            val offY = median(offsetYs) ?: 0.0

            val irisByT = irisPoints.associateBy { it.first }
            val merged = window.mapNotNull { f ->
                val t = f.timestampMs
                val g = glintByT[t]
                if (g != null) {
                    RawSample(t, g.second, g.third, fromGlint = true)
                } else {
                    val ir = irisByT[t]
                    if (ir != null && (glintPoints.isEmpty() || offsetXs.size >= 2)) {
                        RawSample(t, ir.second + offX, ir.third + offY, fromGlint = false)
                    } else null
                }
            }
            if (merged.size < 4) return null

            // 3 帧滑动中值滤波消除单帧跳点
            val smoothed = merged.indices.map { i ->
                val lo = max(0, i - 1)
                val hi = min(merged.lastIndex, i + 1)
                val sx = median((lo..hi).map { merged[it].x })!!
                val sy = median((lo..hi).map { merged[it].y })!!
                RawSample(merged[i].timeMs, sx, sy, merged[i].fromGlint)
            }

            val postOnset = smoothed.filter { it.timeMs >= onsetMs }
            if (postOnset.size < 3) return null

            // 起始参考点：
            // - COVER_CONTRALATERAL：优先取遮盖前干净双眼稳态 [-450, -120]ms，彻底避开手掌横扫过脸瞬间的关键点崩坏；
            // - UNCOVER_IPSILATERAL：取去遮盖完全露出后的前 100ms 稳态中位。
            val earlyWindow = if (eventType == "COVER_CONTRALATERAL") {
                val cleanPre = smoothed.filter { it.timeMs in (onsetMs - 450L)..(onsetMs - 120L) }
                if (cleanPre.size >= 2) cleanPre
                else smoothed.filter { it.timeMs in (onsetMs - 150L)..(onsetMs + 40L) }.ifEmpty { postOnset.take(3) }
            } else {
                val tFirst = postOnset.first().timeMs
                postOnset.filter { it.timeMs <= tFirst + 100L }.ifEmpty { postOnset.take(2) }
            }
            val lateWindow = postOnset.filter { it.timeMs >= onsetMs + 420L }.ifEmpty { postOnset.takeLast(min(4, postOnset.size)) }
            if (earlyWindow.isEmpty() || lateWindow.isEmpty()) return null

            val x0 = median(earlyWindow.map { it.x })!!
            val y0 = median(earlyWindow.map { it.y })!!
            val x1 = median(lateWindow.map { it.x })!!
            val y1 = median(lateWindow.map { it.y })!!

            // 计算起始与稳态窗口之间的头姿变化，屏蔽抬手遮眼时伴随的抬头/偏头/歪头伪影
            val frameByT = window.associateBy { it.timestampMs }
            val earlyYaws = earlyWindow.mapNotNull { frameByT[it.timeMs]?.yawDeg?.toDouble() }
            val lateYaws = lateWindow.mapNotNull { frameByT[it.timeMs]?.yawDeg?.toDouble() }
            val earlyPitches = earlyWindow.mapNotNull { frameByT[it.timeMs]?.pitchDeg?.toDouble() }
            val latePitches = lateWindow.mapNotNull { frameByT[it.timeMs]?.pitchDeg?.toDouble() }
            val earlyRolls = earlyWindow.mapNotNull { frameByT[it.timeMs]?.rollDeg?.toDouble() }
            val lateRolls = lateWindow.mapNotNull { frameByT[it.timeMs]?.rollDeg?.toDouble() }
            val dYaw = if (earlyYaws.isNotEmpty() && lateYaws.isNotEmpty()) abs(median(lateYaws)!! - median(earlyYaws)!!) else 0.0
            val dPitch = if (earlyPitches.isNotEmpty() && latePitches.isNotEmpty()) abs(median(latePitches)!! - median(earlyPitches)!!) else 0.0
            val dRoll = if (earlyRolls.isNotEmpty() && lateRolls.isNotEmpty()) abs(median(lateRolls)!! - median(earlyRolls)!!) else 0.0

            // 分轴幅度：水平分量始终保留；垂直分量仅在头俯仰极其稳定（|Δpitch| <= 3°）且非刚去遮盖眼睑回弹期才计入，
            // 杜绝抬头 10° 或手指移开瞬间的上睑垂直回弹把 dy 混成假复位。
            val dxRel = x1 - x0
            val horizAmp = abs(dxRel) * kPrismPerRadius
            val vertAmp = if (dPitch <= 3.0 && eventType == "COVER_CONTRALATERAL") abs(y1 - y0) * kPrismPerRadius else 0.0
            var ampPrism = hypot(horizAmp, vertAmp)
            var reliable = true

            // 对侧眼显斜事件（COVER_CONTRALATERAL）附加双源一致性 + 头姿稳定 + 真实映光门控：
            // 1) 抬手造成明显偏头/歪头（dYaw > 4.5° 或 dRoll > 4.5°）或剧烈俯仰（dPitch > 8°）时不可信；
            // 2) 若遮盖前后任一稳态窗缺少 >=2 帧真实 OBSERVED 映光（纯靠半遮脸时畸变的 MediaPipe 眼角 normX 回退），不可判显斜；
            // 3) 真显斜复位时眼球真实转动，虹膜相对眼角位移（irisDx）必然与映光位移同向且具备可观幅度；
            //    若映光位移 >= 8Δ 而虹膜纹丝不动或反向，则说明是常亮映光跳到静态环境反光上（非真眼动）。
            if (eventType == "COVER_CONTRALATERAL") {
                val headArtifact = dYaw > 4.5 || dRoll > 4.5 || dPitch > 8.0
                val earlyGlints = earlyWindow.count { it.fromGlint }
                val lateGlints = lateWindow.count { it.fromGlint }
                if (earlyGlints < 2 || lateGlints < 2) {
                    reliable = false
                }
                val earlyIris = earlyWindow.mapNotNull { irisByT[it.timeMs]?.second }
                val lateIris = lateWindow.mapNotNull { irisByT[it.timeMs]?.second }
                if (earlyIris.size >= 2 && lateIris.size >= 2) {
                    val irisDx = median(lateIris)!! - median(earlyIris)!!
                    val irisHorizAmp = abs(irisDx) * kPrismPerRadius
                    val sameDirection = dxRel * irisDx > 0.0
                    val glintOnlyJump = horizAmp >= 8.0 && (!sameDirection || irisHorizAmp < max(3.5, horizAmp * 0.25))
                    if (glintOnlyJump) {
                        reliable = false
                        // 用双源一致性受限幅度替代单源跳点幅度，避免报告里出现 30–50Δ 虚高假数字
                        ampPrism = min(ampPrism, irisHorizAmp)
                    }
                }
                if (headArtifact && ampPrism >= 6.0) {
                    reliable = false
                }
            }

            // 构建毫秒级位移与瞬时速度曲线（同步屏蔽非稳态垂直俯仰漂移）
            val useVertInTrace = dPitch <= 4.0
            val dispSeries = smoothed.map { s ->
                val d = if (useVertInTrace) {
                    hypot(s.x - x0, s.y - y0) * kPrismPerRadius
                } else {
                    abs(s.x - x0) * kPrismPerRadius
                }
                Triple(s.timeMs - onsetMs, d, s.fromGlint)
            }
            val trace = mutableListOf<LabRefixationTracePoint>()
            var peakVelDeg = 0.0
            for (i in dispSeries.indices) {
                val (dtMs, dPrism, fromGlint) = dispSeries[i]
                val vel = if (i > 0) {
                    val prev = dispSeries[i - 1]
                    val dtSec = (dtMs - prev.first) / 1000.0
                    if (dtSec in 0.015..0.15) abs(dPrism - prev.second) * StrabismusProtocol.DEG_PER_PRISM / dtSec else 0.0
                } else 0.0
                if (dtMs in 0L..700L && vel > peakVelDeg) peakVelDeg = vel
                trace += LabRefixationTracePoint(
                    dtMs = dtMs,
                    displacementPrism = dPrism,
                    velocityDegPerSec = vel,
                    fromGlint = fromGlint,
                )
            }

            val startThresh = max(2.0, ampPrism * 0.15)
            val endThresh = ampPrism * 0.90
            val latencyMs = if (ampPrism >= 3.0) {
                trace.firstOrNull { it.dtMs >= 0L && it.displacementPrism >= startThresh }?.dtMs
            } else null
            val recoveryMs = if (ampPrism >= 3.0 && latencyMs != null) {
                trace.firstOrNull { it.dtMs >= latencyMs && it.displacementPrism >= endThresh }?.let { it.dtMs - latencyMs }
            } else null

            val baseX = if (observedEye == VisionEye.LEFT) nearLeftBaseX else nearRightBaseX
            val residual = baseX?.let { abs(x1 - it) * kPrismPerRadius } ?: 0.0
            val shiftMs = mark.eventTimeMs - onsetMs

            val ev = LabCoverRefixation(
                index = mark.index,
                eye = observedEye.name,
                label = mark.label,
                source = mark.source,
                eventType = eventType,
                uncoveredAtSec = max(0.0, (onsetMs - sessionStartMs) / 1000.0),
                onsetShiftMs = shiftMs,
                amplitudePrism = ampPrism,
                speedDegPerSec = peakVelDeg,
                latencyMs = latencyMs,
                recoveryDurationMs = recoveryMs,
                residualPrism = residual,
                codeConfirmed = codeConfirmed && reliable,
                trace = trace,
            )
            return AnalyzedCoverEvent(ev, reliable)
        }

        val analyzedEvents = mutableListOf<AnalyzedCoverEvent>()
        for (mark in coverMarks) {
            // 1) 遮盖瞬间 → 观察对侧未遮眼（显斜 Tropia 关键信号）
            val coveredEye = mark.covered
            if (coveredEye != null) {
                val contralateral = if (coveredEye == VisionEye.LEFT) VisionEye.RIGHT else VisionEye.LEFT
                val coverOnset = refineCoverOnsetMs(coveredEye, mark.eventTimeMs, mark.confirmedAtMs)
                analyzeEyeWindow(mark, contralateral, "COVER_CONTRALATERAL", coverOnset)?.let { analyzedEvents += it }
            }
            // 2) 去遮盖瞬间 → 观察被解除遮盖的同侧眼（隐斜 Phoria / IXT 关键信号）
            val uncoveredEye = mark.uncovered
            if (uncoveredEye != null) {
                val uncoverOnset = refineUncoverOnsetMs(uncoveredEye, mark.eventTimeMs, mark.confirmedAtMs)
                analyzeEyeWindow(mark, uncoveredEye, "UNCOVER_IPSILATERAL", uncoverOnset)?.let { analyzedEvents += it }
            }
        }

        val events = analyzedEvents.map { it.event }
        val reliableTropiaAmps = analyzedEvents.filter { it.reliable && it.event.eventType == "COVER_CONTRALATERAL" }.map { it.event.amplitudePrism }
        val anyTropiaFiltered = analyzedEvents.any { !it.reliable && it.event.eventType == "COVER_CONTRALATERAL" }
        val phoriaAmps = analyzedEvents.filter { it.reliable && it.event.eventType == "UNCOVER_IPSILATERAL" }.map { it.event.amplitudePrism }
        val tropiaMed = median(reliableTropiaAmps)
        val phoriaMed = median(phoriaAmps)
        // 无头托手持自测下，遮盖期固有噪声底约 7–8.5Δ；提高显著复位下限至 >= 8.5Δ（无噪声底时 9.0Δ），防正常微抖误报
        val sigThresh = max(if (noiseFloor != null) 8.5 else 9.0, max(StrabismusProtocol.REFIX_PRISM, (noiseFloor ?: 0.0)))

        // 跨阶段物理一致性：若看近双目光码实锤正位（|HDE3D|<5Δ 且 |VDE3D|<5Δ），生理上不可能同时存在 >=10Δ 显斜对侧复位
        val tropiaConsistent = tropiaMed != null && tropiaMed >= sigThresh && !nearBinocularOrtho
        val phoriaSignificant = phoriaMed != null && phoriaMed >= sigThresh
        val overallMed = when {
            tropiaConsistent -> tropiaMed
            phoriaSignificant -> phoriaMed
            else -> phoriaMed ?: tropiaMed
        }
        val classification = when {
            events.isEmpty() -> null
            tropiaConsistent -> "显斜倾向（Tropia：遮盖瞬间对侧眼明显复位）"
            phoriaSignificant -> "隐斜 / 间歇性斜视倾向（Phoria / IXT：去遮盖同侧眼复位）"
            tropiaMed != null && tropiaMed >= sigThresh && nearBinocularOrtho -> "遮盖期存在头动或环境反光干扰（与看近正位交叉过滤）"
            anyTropiaFiltered -> "未见显著遮盖复位（已过滤遮盖期反光跳点或头动干扰）"
            else -> "未见显著遮盖复位"
        }

        return CoverKinematicsSummary(
            events = events,
            overallMedianPrism = overallMed,
            tropiaMedianPrism = tropiaMed,
            phoriaMedianPrism = phoriaMed,
            classification = classification,
            noiseFloorPrism = noiseFloor,
            significant = tropiaConsistent || phoriaSignificant,
        )
    }

    /**
     * 平滑追踪 BSI：改用 400 ms 滑动窗口（350–500 ms 配对）计算速度相关，
     * 并先做 3 帧中值滤波抑制 MediaPipe 逐帧关键点抖动（修复 v0.8 1 帧 33ms 差分导致 r_h 崩溃的问题）。
     */
    private fun computePursuit(): LabPursuitMetrics? {
        if (pursuitSamples.size < 12) return null

        fun smoothSegment(rows: List<PursuitSample>): List<PursuitSample> {
            if (rows.size < 3) return rows
            return rows.indices.map { i ->
                val lo = max(0, i - 1)
                val hi = min(rows.lastIndex, i + 1)
                rows[i].copy(
                    leftX = median((lo..hi).map { rows[it].leftX })!!,
                    leftY = median((lo..hi).map { rows[it].leftY })!!,
                    rightX = median((lo..hi).map { rows[it].rightX })!!,
                    rightY = median((lo..hi).map { rows[it].rightY })!!,
                )
            }
        }

        fun velCorr400ms(segments: Set<Int>, axisX: Boolean): Double? {
            val lv = mutableListOf<Double>()
            val rv = mutableListOf<Double>()
            for (seg in segments) {
                val frames = smoothSegment(pursuitSamples.filter { it.segment == seg })
                var start = 0
                for (end in frames.indices) {
                    if (end > 0 && frames[end].timeMs - frames[end - 1].timeMs !in 1L..200L) start = end
                    while (start < end && frames[end].timeMs - frames[start].timeMs > 500L) start++
                    val dtMs = frames[end].timeMs - frames[start].timeMs
                    if (dtMs in 350L..500L) {
                        val dtSec = dtMs / 1000.0
                        lv += (if (axisX) frames[end].leftX - frames[start].leftX else frames[end].leftY - frames[start].leftY) / dtSec
                        rv += (if (axisX) frames[end].rightX - frames[start].rightX else frames[end].rightY - frames[start].rightY) / dtSec
                    }
                }
            }
            if (lv.size < 10) return null
            return CornealCodeV8Analyzer.pearson(lv, rv)
        }

        val rH = velCorr400ms(setOf(0, 2), axisX = true)
        val rV = velCorr400ms(setOf(1, 2), axisX = false)
        val horiz = pursuitSamples.filter { it.segment == 0 || it.segment == 2 }
        val diffs = horiz.map { it.leftX - it.rightX }
        val diffMean = if (diffs.isNotEmpty()) diffs.average() else 0.0
        val rms = if (diffs.size >= 4) sqrt(diffs.map { (it - diffMean) * (it - diffMean) }.average()) else null
        val span = horiz.map { (it.leftX + it.rightX) * 0.5 }.let { xs ->
            if (xs.size >= 4) (xs.max() - xs.min()).coerceAtLeast(1e-4) else null
        }
        val dNorm = if (rms != null && span != null) (rms / span).coerceIn(0.0, 1.0) else null
        val bsi = if (rH != null && rV != null && dNorm != null) 0.5 * rH + 0.3 * rV + 0.2 * (1.0 - dNorm) else null
        val followed = (0..2).count { seg ->
            val segRows = pursuitSamples.filter { it.segment == seg }
            if (segRows.size < 8) false else {
                val tx = segRows.map { it.targetX }
                val ex = segRows.map { (it.leftX + it.rightX) * 0.5 }
                val ty = segRows.map { it.targetY }
                val ey = segRows.map { (it.leftY + it.rightY) * 0.5 }
                val rx = abs(CornealCodeV8Analyzer.pearson(tx, ex) ?: 0.0)
                val ry = abs(CornealCodeV8Analyzer.pearson(ty, ey) ?: 0.0)
                max(rx, ry) >= 0.30
            }
        }
        return LabPursuitMetrics(rH, rV, dNorm, bsi, followed, pursuitSamples.size)
    }

    private fun buildScatter(frames: List<LabFrameLog>, isLeft: Boolean): List<LabGlintScatterPoint> {
        val raw = frames.mapNotNull { f ->
            val rx = if (isLeft) f.leftRelX else f.rightRelX
            val ry = if (isLeft) f.leftRelY else f.rightRelY
            val conf = if (isLeft) f.leftGlintConfidence else f.rightGlintConfidence
            val src = if (isLeft) f.leftGlintSource else f.rightGlintSource
            if (rx != null && ry != null && src.measured) {
                LabGlintScatterPoint(rx, ry, conf ?: 0.5f, f.stage, src)
            } else null
        }
        if (raw.size <= 240) return raw
        val stride = max(1, raw.size / 240)
        return raw.filterIndexed { i, _ -> i % stride == 0 }
    }

    private fun pursuitTargetNorm(elapsedSec: Double, totalSec: Double): Triple<Float, Float, Int> {
        val segDur = max(2.5, totalSec / 3.0)
        val seg = min(2, (elapsedSec / segDur).toInt())
        val local = elapsedSec - seg * segDur
        val periodSec = min(3.5, segDur)
        val phase = 2.0 * PI * (local / periodSec)
        return when (seg) {
            0 -> Triple((0.5 + 0.36 * sin(phase)).toFloat(), 0.5f, 0)
            1 -> Triple(0.5f, (0.5 + 0.28 * sin(phase)).toFloat(), 1)
            else -> Triple((0.5 + 0.32 * sin(phase)).toFloat(), (0.5 + 0.24 * sin(phase)).toFloat(), 2)
        }
    }

    private fun EyeLandmarks.toNormalized(): Pair<Float, Float>? {
        val iris = irisPoints.firstOrNull() ?: return null
        val a = earPoints.getOrNull(0) ?: return null
        val b = earPoints.getOrNull(3) ?: return null
        val dx = b.x - a.x
        val dy = b.y - a.y
        val len = hypot(dx, dy)
        if (len < 4f) return null
        val mx = (a.x + b.x) * 0.5f
        val my = (a.y + b.y) * 0.5f
        val ux = dx / len
        val uy = dy / len
        val rx = ((iris.x - mx) * ux + (iris.y - my) * uy) / len
        val ry = (-(iris.x - mx) * uy + (iris.y - my) * ux) / len
        return rx to ry
    }

    private fun stdDev(values: List<Double>): Double? {
        if (values.size < 2) return null
        val mean = values.average()
        return sqrt(values.sumOf { (it - mean) * (it - mean) } / (values.size - 1))
    }
}
