package com.zkyjss.eyeproject.feature.services

import com.zkyjss.eyeproject.core.domain.*
import com.zkyjss.eyeproject.core.model.*
import com.zkyjss.eyeproject.strabismuslab.*
import kotlin.concurrent.Volatile
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.random.Random
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*

/** 视标尺寸变化超过这个比例才刷新，避免随距离抖动频繁重画。 */
internal const val RESIZE_STEP = 0.02f
internal const val BACK_TO_DISTANCE = "距离超出范围，请回到约"

/** 双端统一入口：病种状态转移委托各自状态机，此处只持有共享会话、采集与生命周期。 */
class ScreeningEngine(platform: ScreeningPlatform, internal val scope: CoroutineScope,
    internal val recordScope: CoroutineScope = ScreeningPersistence.scope,
    internal val recordDispatcher: CoroutineDispatcher = Dispatchers.IO) {
    internal val helpSession = TestHelpSession(platform)
    internal val diagnostics = StrabismusDiagnostics(platform)
    internal val platform: ScreeningPlatform = helpSession
    private var sessionContext: ScreeningSessionContext? = null
    fun setHelpPresented(presented: Boolean) {
        helpSession.setPresented(presented)
        // 演示会冻结计时，返回时不能把暂停前的距离当作刚刚采集到的。
        if (presented && _state.value.step == ScreeningStep.PUSH_UP) {
            distanceTracker.clear()
            _state.update { it.copy(distanceCm = 0f, pushDistanceReady = false, pushSpeedCmPerSec = null) }
        }
    }

    internal val _state = MutableStateFlow(ScreeningState())
    val state: StateFlow<ScreeningState> = _state.asStateFlow()
    // 相机回调不能无限堆积。满载时拒收新帧，质量统计会把丢帧写入结果。
    internal val frames = Channel<Triple<Long, ScreeningStep, FaceLandmarkFrame>>(capacity = 64)
    internal val samples = mutableListOf<EyeMotionSample>()
    internal val voiceGuard = VoiceRepeatGuard()
    private val gestureGate = GestureAnswerGate()
    private var gesturePresentedAt: Long? = null
    internal data class RenderedTarget(val timeMs: Long, val step: ScreeningStep, val point: GazePoint)
    internal val renderedTargets = ArrayDeque<RenderedTarget>()
    internal var gazeBadSinceMs: Long? = null
    internal var lastGazeFrameMs = 0L
    internal var lastPursuitCheckMs = 0L
    internal var pursuitFollowing: Boolean? = null
    internal var nasalSign = -1f
    internal var timer: Job? = null
    internal var questionStartMs = 0L
    internal val nearLevels = listOf(0.1f, 0.2f, 0.3f, 0.4f, 0.5f, 0.6f, 0.8f, 1.0f)
    internal var nextTrialId = 0
    internal var flipperMoveStartMs = 0L
    /** 远近切换看清确认：当前距离答错的次数。 */
    internal var flipperCheckMisses = 0
    internal val distanceTracker = ScreeningDistanceTracker()
    internal val alignmentDistance = StrabismusDistance()
    internal val nearDistanceToleranceCm = PresbyopiaProtocol.DISTANCE_TOLERANCE_CM
    /** 上一帧的目标距离；变化时进入「请移动到 xx 厘米处」。 */
    internal var lastDistanceTargetCm: Float? = null
    /** 多距离视力：当前距离因屏幕像素不足改测过较大视标。 */
    internal var curveResolutionLimited = false
    internal var stepStartMs = 0L
    internal var totalFrames = 0
    internal var validFrames = 0
    internal var qualityEligibleFrames = 0
    internal var qualityEligibleValidFrames = 0
    internal var lastUiFrameMs = 0L
    internal val coverDetector = CoverDetector()
    internal val reflectionCode = ReflectionCodeVerifier()
    /** StrabismusLab 上下对称双灯编码采集缓存（看近 / 看远）。 */
    internal val nearSymFrames = mutableListOf<SymmetricObsFrame>()
    internal val nearSymTicks = mutableListOf<SymmetricDisplayTick>()
    internal var nearSymStartMs = 0L
    internal val farSymFrames = mutableListOf<SymmetricObsFrame>()
    internal val farSymTicks = mutableListOf<SymmetricDisplayTick>()
    internal var farSymStartMs = 0L
    internal var nearAnalysis: Deferred<SymmetricStageAnalysis?>? = null
    internal var farAnalysis: Deferred<SymmetricStageAnalysis?>? = null

    /** 阶段结束立即转移缓存并异步分析，不在相机队列或 UI 线程运行网络。 */
    internal fun analyzeLights(far: Boolean): Deferred<SymmetricStageAnalysis?>? {
        val frames = if (far) farSymFrames else nearSymFrames
        val ticks = if (far) farSymTicks else nearSymTicks
        val start = if (far) farSymStartMs else nearSymStartMs
        val images = frames.toList()
        val lights = ticks.toList()
        frames.clear()
        ticks.clear()
        val g = cachedGeometry?.takeIf { it.focalLengthPx > 10f } ?: return null
        if (images.isEmpty() || lights.isEmpty()) return null
        val f = g.focalLengthPx.toDouble()
        val camera = LabCameraIntrinsics(f,f,g.imageWidth*0.5,g.imageHeight*0.5)
        return scope.async(Dispatchers.Default) {
            try {
                val networks = platform.eyeNetworks() ?: return@async null
                SymmetricDualCodeAnalyzer.analyzeStage(
                    images, lights, start, camera, far, networks,
                    if (far) StrabismusProtocol.FAR_SETTLE_MS else 0L,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // 模型缺失或推理失败时，该段按缺测处理，绝不回退到未验真的单帧值。
                null
            }
        }
    }

    internal fun cancelAnalysis() {
        nearAnalysis?.cancel()
        farAnalysis?.cancel()
        nearAnalysis = null
        farAnalysis = null
    }
    internal var coverIndex = 0
    internal var coverStageStartMs = 0L
    internal var coverHoldJob: Job? = null
    internal var coverMonitorJob: Job? = null
    internal var headStep: ScreeningStep? = null
    internal var faceCenterBaseline: Pair<Float, Float>? = null
    internal val glintWatch = GlintWatch()
    internal val stability = StrabismusStability()
    internal var stabilityStep: ScreeningStep? = null
    internal data class StabilityCounts(val total: Int, val valid: Int, val eligible: Int, val eligibleValid: Int, val optical: Int)
    internal var stabilityCounts: StabilityCounts? = null
    internal var cameraAttached = false
    internal var cameraFrameCount = 0
    internal var lastCameraFrameMs = 0L
    internal var cachedFocalWidth = 0
    internal var cachedFocalPx = 0f
    internal var cachedCalibrationVersion = 0L
    internal var cameraWatchdog: Job? = null
    internal var opticalValidFrames = 0
    /** 瞳孔对比度不足、改用虹膜中心作映光参照的帧数（两眼合计）。 */
    internal var opticalIrisReferenceFrames = 0
    internal val opticalRejectionCounts = mutableMapOf<String, Int>()
    /** 当前一次移近的距离轨迹（相对开始移近的秒数, cm）。 */
    internal val pushTrace = mutableListOf<Pair<Float, Float>>()
    internal var pushTraceStartMs = 0L

    /** 最近一次保存的完整记录 JSON（含判定依据），供结果页导出。 */
    var lastRecordJson: String? = null
        internal set
    /** 斜视测试期间每帧的瞳孔对比度与虹膜像素直径（双眼），写入记录用于排查光学测量为何不可用。 */
    internal val opticalContrasts = mutableListOf<Float>()
    internal val opticalIrisPx = mutableListOf<Float>()
    internal var cachedGeometry: CameraGeometry? = null
    private var receivedFrames = 0
    private var droppedFrames = 0
    internal var processedFrames = 0
    // Android 在分析线程投递。若点按赶在最新帧处理之前，不能拿上一帧作答。
    @Volatile private var latestPushFrameMs = 0L
    internal val pushFramePending get() = latestPushFrameMs > lastCameraFrameMs
    internal val frameObserver: (FaceLandmarkFrame) -> Unit = { frame ->
        val time = frame.analysisElapsedRealtimeMs ?: platform.nowMs()
        val step = _state.value.step
        if (step == ScreeningStep.PUSH_UP) latestPushFrameMs = time
        receivedFrames += 1
        if (frames.trySend(Triple(time, step, frame)).isFailure) droppedFrames += 1
    }
    internal val cameraErrorObserver: (Throwable) -> Unit = { error ->
        _state.update { it.copy(warning = "相机错误：${error.message}", trackingStatus = "相机启动失败") }
    }
    internal val codedCover = CodedCover()
    internal val leftCoverTrack = CoverGlintTrack()
    internal val rightCoverTrack = CoverGlintTrack()

    @OptIn(ExperimentalCoroutinesApi::class)
    internal fun readyNearReference(): SymmetricStageAnalysis? =
        nearAnalysis?.takeIf { it.isCompleted && !it.isCancelled }?.getCompleted()
            ?.takeIf { it.bothCodeVerified && it.bothSpatialVerified && it.effectiveFrames >= 12 }
    internal val coverSequence = StrabismusProtocol.COVER_SEQUENCE

    internal val presbyopia = PresbyopiaStateMachine(this)
    private val strabismus = StrabismusStateMachine(this)
    private val frameProcessor = ScreeningFrameProcessor(this)
    private val resultWriter = ScreeningResultWriter(this)

    init {
        scope.launch { for ((time, step, frame) in frames) processFrame(time, step, frame) }
    }

    fun configure(kind: ScreeningKind) {
        if (_state.value.kind != kind || _state.value.sessionId.isBlank()) {
            sessionContext?.clear()
            receivedFrames = 0
            droppedFrames = 0
            processedFrames = 0
            val now = platform.epochMs()
            val id = newScreeningSessionId(kind.name, now)
            _state.value = ScreeningState(kind = kind, sessionId = id, sessionStartedAtMs = now,
                contextEvent = "SESSION_CREATED", contextEventAtMs = now)
            sessionContext = ScreeningSessionContext(platform, scope, kind.name, id)
            recordContextEvent("SESSION_CREATED", ScreeningStep.PROFILE.name, "ACTIVE")
        }
    }

    internal fun recordContextEvent(type: String, phase: String, status: String, reason: String? = null) {
        val now = platform.epochMs()
        _state.update { it.copy(contextEvent = type, contextEventAtMs = now,
            receivedFrameCount = receivedFrames, droppedFrameCount = droppedFrames) }
        sessionContext?.record(type, phase, status, reason, mapOf(
            "subjectId" to _state.value.subject?.id,
            "profileSkipped" to _state.value.profileSkipped,
            "answers" to _state.value.answers.size,
            "nearPoints" to _state.value.nearPoints.size,
            "curvePoints" to _state.value.curvePoints.size,
            "receivedFrames" to receivedFrames,
            "droppedFrames" to droppedFrames,
        ))
    }

    internal fun clearSessionCheckpoint() { sessionContext?.clear() }

    fun setField(key: String, value: String) = _state.update { it.copy(fields = it.fields + (key to value)) }

    internal fun resetDistance() {
        lastUiFrameMs = 0L
        distanceTracker.clear()
        alignmentDistance.clear()
        _state.update { it.copy(faceDetected = false, distanceCm = 0f, alignmentDistanceReady = false) }
    }

    fun startCamera() {
        if (cameraAttached) return
        cameraAttached = true
        cameraFrameCount = 0; lastCameraFrameMs = 0L; latestPushFrameMs = 0L
        resetDistance()
        opticalRejectionCounts.clear(); opticalContrasts.clear(); opticalIrisPx.clear()
        opticalIrisReferenceFrames = 0
        val light = platform.startLight { lux -> _state.update { it.copy(lux = lux) } }
        _state.update { it.copy(lightSensorAvailable = light, trackingStatus = "等待相机帧") }
        recordContextEvent("CAMERA_STARTED", _state.value.step.name, "ACTIVE")
        platform.startCamera(frameObserver, cameraErrorObserver)
        cameraWatchdog?.cancel()
        cameraWatchdog = scope.launch {
            while (isActive && cameraAttached) {
                val monitoringPush = _state.value.step == ScreeningStep.PUSH_UP && _state.value.pushStage == PushStage.APPROACH
                helpSession.delay(if (monitoringPush) 100L else 1_000L)
                presbyopia.checkPushDistance(platform.nowMs())
                if ((lastCameraFrameMs == 0L || platform.nowMs() - lastCameraFrameMs > 2_500) && _state.value.step != ScreeningStep.RESULT && !_state.value.pausedForBackground) {
                    val current = _state.value
                    val pushApproaching = current.step == ScreeningStep.PUSH_UP && current.pushStage == PushStage.APPROACH
                    if (presbyopia.needsCoverCheck(current) && !pushApproaching) {
                        coverDetector.resetCandidate()
                        presbyopia.invalidateUnsupervisedTrial()
                        _state.update { it.copy(presbyopiaCoverReady = false, presbyopiaCoverHint = "等待相机重新确认遮盖") }
                    }
                    _state.update { it.copy(stabilityReason = "相机帧短暂中断，继续保持当前动作") }
                    _state.update { it.copy(faceDetected = false, distanceCm = 0f, alignmentDistanceReady = false, leftOpticalX = null, leftOpticalY = null,
                        rightOpticalX = null, rightOpticalY = null, opticalStatus = "相机帧中断", trackingStatus = "相机未收到新帧",
                        warning = "未收到相机数据，请检查相机权限并重试。") }
                }
            }
        }
    }
    fun retryCamera() { stopCamera(); startCamera() }
    fun stopCamera() {
        if (!cameraAttached) return
        cameraAttached = false; cameraWatchdog?.cancel(); cameraWatchdog = null
        platform.stopCamera()
    }
    fun cameraPermissionDenied() = _state.update {
        it.copy(warning = "未授予相机权限，无法测距或定位双眼。请允许相机权限后重试。")
    }

    /**
     * 选定被测者：带入其资料（含由出生年份换算的年龄），不再逐题填写问卷。
     * 选定后停留本页；有测前快问的答完 [confirmCheck] 再继续，其余显式继续。
     */
    fun useSubject(profile: SubjectProfile) {
        _state.update { it.copy(fields = SubjectProfiles.testFields(profile, platform.epochMs()),
            subject = TestSubject(profile.id, profile.nickname, profile.relation), profileSkipped = false, warning = null) }
        recordContextEvent("SUBJECT_SELECTED", _state.value.step.name, "ACTIVE")
    }

    /** 测前快问答完：本次答案并入测试字段（只写入这次记录），进入环境检查。没答完返回 false。 */
    fun confirmCheck(answers: Map<String, String>): Boolean {
        val kind = _state.value.kind.name
        if (_state.value.step != ScreeningStep.PROFILE || _state.value.subject == null || !PreTestCheck.complete(kind, answers)) return false
        _state.update { it.copy(fields = it.fields + PreTestCheck.clean(kind, answers)) }
        recordContextEvent("PRETEST_CONFIRMED", _state.value.step.name, "ACTIVE")
        nextFromProfile()
        return _state.value.step == ScreeningStep.ENVIRONMENT
    }

    fun nextFromProfile() {
        val age = _state.value.fields["年龄"]?.toIntOrNull()
        val range = SubjectProfiles.ageRange(_state.value.kind.name)
        if (age == null || age !in range) {
            _state.update { it.copy(warning = "请先在「我的」填写出生年份（本测试适合 ${range.first} 岁以上）") }; return
        }
        if (_state.value.kind == ScreeningKind.PRESBYOPIA) {
            if (!PreTestCheck.complete(_state.value.kind.name, _state.value.fields)) {
                _state.update { it.copy(warning = "请先回答测试前的几个戴镜问题") }; return
            }
            val path = PresbyopiaIntake.route(_state.value.fields)
            _state.update { it.copy(presbyopiaPath = path, mode = path.modeLabel) }
        }
        _state.update { it.copy(step = ScreeningStep.ENVIRONMENT, warning = null) }
    }

    /** 不选成员直接测试：老视没有戴镜问卷，按限制性筛查（C）；年龄缺失时评估会如实说明无法与同龄对照。 */
    fun skipProfile() {
        val path = if (_state.value.kind == ScreeningKind.PRESBYOPIA) PresbyopiaPath.C else null
        _state.update { it.copy(step = ScreeningStep.ENVIRONMENT, fields = emptyMap(), subject = null, profileSkipped = true, warning = null,
            presbyopiaPath = path, mode = path?.modeLabel.orEmpty()) }
    }

    /**
     * 老视结果页「换一种戴镜方式再测」（专家：允许同一用户在不同戴镜状态下重复检查，各次独立记录、分别解释）：
     * 回到开始页，保留被测者和前几题答案，只重新选择本次戴镜状态。未选成员时等同重新测试。
     */
    fun retestWithOtherGlasses() = presbyopia.retestWithOtherGlasses()

    fun begin() {
        val state = _state.value
        if (!state.faceDetected || state.distanceCm <= 0f) {
            _state.update { it.copy(warning = "请先让前置摄像头检测到双眼和距离") }; return
        }
        if (state.kind == ScreeningKind.PRESBYOPIA && !distanceStable(40f, nearDistanceToleranceCm)) {
            _state.update { it.copy(warning = "请保持 40±${nearDistanceToleranceCm.toInt()} cm 约 1 秒") }; return
        }
        if (state.kind == ScreeningKind.STRABISMUS && !alignmentReady()) return
        if (state.kind != ScreeningKind.STRABISMUS && state.lux != null && state.lux < 15f) {
            _state.update { it.copy(warning = "当前环境偏暗（贴防窥膜可忽略），建议稍增照明") }
        }
        platform.feedback(ScreeningFeedbackCue.START)
        samples.clear(); totalFrames = 0; validFrames = 0
        qualityEligibleFrames = 0; qualityEligibleValidFrames = 0; opticalValidFrames = 0
        if (state.kind == ScreeningKind.PRESBYOPIA) startNearVision() else startFixation()
    }

    internal fun startNearVision() = presbyopia.startNearVision()

    fun readyForNearEye() = presbyopia.readyForNearEye()

    /** 只有距离稳定后才锁定该题的距离、像素尺寸与方向。 */
    fun showTrial() = presbyopia.showTrial()

    /** Compose 完成首帧呈现后调用，避免把移动与渲染时间算进辨认反应。 */
    fun markTrialPresented(trialId: Int, timestampMs: Long) {
        if (presbyopia.markTrialPresented(trialId, helpSession.presentationTime(timestampMs))) {
            gesturePresentedAt = timestampMs
        }
    }

    fun resetGestureAnswers() {
        gestureGate.reset()
        updateGestureFeedback(GestureFeedback())
    }

    fun gestureSample(direction: Int, capturedAt: Long, now: Long) {
        val s = state.value
        if (helpSession.paused || s.kind != ScreeningKind.PRESBYOPIA || !s.step.acceptsGestureDirection()) {
            updateGestureFeedback(GestureFeedback())
            return
        }
        val presentedAt = gesturePresentedAt.takeIf { s.trialVisible && questionStartMs != 0L }
        val answer = gestureGate.offer(direction, capturedAt, now, s.trialId, presentedAt)
        updateGestureFeedback(if (answer != null || !s.trialVisible) GestureFeedback() else gestureGate.feedback)
        if (answer != null) presbyopia.answer(answer, byGesture = true)
    }

    private fun updateGestureFeedback(next: GestureFeedback) {
        val current = _state.value.gestureFeedback
        if (current.direction == next.direction && current.needsRelease == next.needsRelease &&
            abs(current.progress - next.progress) < 0.05f && (next.progress == 0f) == (current.progress == 0f)) return
        _state.update { it.copy(gestureFeedback = next) }
    }

    /** [direction] 为 -1 表示「看不清」，记为错误作答。 */
    fun answer(direction: Int, byVoice: Boolean = false) = presbyopia.answer(direction, byVoice)

    internal fun advanceNearEye() = presbyopia.advanceNearEye()

    internal fun trialTargetCm(s: ScreeningState): Float? = presbyopia.trialTargetCm(s)

    /** 某只眼 40 cm 近视力通过的最高等级。 */
    internal fun bestNearLevel(answers: List<VisionAnswer>, eye: VisionEye): Float? = presbyopia.bestNearLevel(answers, eye)

    internal fun bestBinocularLevel(answers: List<VisionAnswer>): Float? = presbyopia.bestBinocularLevel(answers)

    /** 移近视标：该眼 40 cm 近视力阈值，不小于 0.5 档的物理尺寸。 */
    internal fun pushLevel(eye: VisionEye): Float = presbyopia.pushLevel(eye)

    /**
     * 单眼移近法（专家 2026-11-02，仅 A1 / A2）：遮住另一只眼，手机由远向近以 1–2 cm/秒移动，
     * 视标首次持续模糊时确认；视标物理尺寸固定。每只眼 3 次有效测量，先右眼后左眼。
     */
    internal fun startPushUp() = presbyopia.startPushUp()

    internal fun pushInstruction(eye: VisionEye) = presbyopia.pushInstruction(eye)

    fun startPushTrial() = presbyopia.startPushTrial()

    /** 受试者确认「开始持续模糊」。 */
    fun markPushBlur() = presbyopia.markPushBlur()
    fun markPushStillClear() = presbyopia.markPushStillClear()
    fun skipPushUp() = presbyopia.skipPushUp()
    fun retryNearQuestion() = presbyopia.retryNearQuestion()
    fun advanceAfterDisplayLimit() = presbyopia.advanceAfterDisplayLimit()

    /** 最近 1 秒的靠近速度（cm/秒，靠近为正）。 */
    internal fun recentApproachSpeed(now: Long): Float? = presbyopia.recentApproachSpeed(now)

    internal fun finishPushTrial(point: NearPoint) = presbyopia.finishPushTrial(point)

    /** 距离—视觉表现曲线：在 67 / 50 / 33 cm 分别测双眼阈值（40 cm 已由近视力任务覆盖）。 */
    internal fun startDistanceCurve() = presbyopia.startDistanceCurve()

    /** 单人测试够不到 67 cm 时一键跳过 67 cm，直接测 50 / 33 cm。 */
    fun skipCurrentCurveDistance() = presbyopia.skipCurrentCurveDistance()

    internal fun answerCurve(s: ScreeningState, answers: List<VisionAnswer>, target: Float) = presbyopia.answerCurve(s, answers, target)

    internal fun finishCurveDistance(limitedNow: Boolean) = presbyopia.finishCurveDistance(limitedNow)

    /** 远近切换（可选）：引导页可选择跳过；开始后先在两个距离确认看得清，再计时 60 秒。 */
    internal fun startFlipper() = presbyopia.startFlipper()

    /** 远近切换引导页选择跳过：直接出结果，记录未完成原因。 */
    fun skipFlipper() = presbyopia.skipFlipper()

    /** 看清确认中答了一题：答对进入下一距离（近端也对就开始计时），同一距离答错 [PresbyopiaProtocol.FLIPPER_CHECK_TRIES] 次记为未达到测试条件。 */
    internal fun answerFlipperCheck(s: ScreeningState, correct: Boolean, now: Long) = presbyopia.answerFlipperCheck(s, correct, now)

    internal fun startFixation() = strabismus.startFixation()

    /** 看远眼位：受试者越过手机看 6 米外的目标；只记录双眼映光，不做屏幕注视监督（目标不在屏幕上）。 */
    internal fun startFarFixation() = strabismus.startFarFixation()

    /** 看远：协助者确认受试者已经在看 6 米外的目标后，才开始倒计时和采集眼位。 */
    fun startFarCountdown() = strabismus.startFarCountdown()

    internal fun startCover() = strabismus.startCover()

    /** 识别超时后可人工确认动作；记录来源与相机识别区分。 */
    fun markCover() = strabismus.markCover()

    internal fun observeCover(time: Long, face: FaceMetrics?, quality: Boolean, step: ScreeningStep) = strabismus.observeCover(time, face, quality, step)

    internal fun startPursuit() = strabismus.startPursuit()

    /** 老视：受试者确认已按本次戴镜状态戴好或摘下眼镜后，才进入近视力示范。 */
    fun confirmGlasses() = presbyopia.confirmGlasses()

    /** 示范结束后才开始采样和计时，避免将阅读时间计入测试。 */
    fun confirmGuide() {
        val s = _state.value
        if (!s.guidePending || s.glassesCheckPending || s.stabilityInterrupted) return
        if (s.alignmentDistanceRequired && !alignmentReady()) return
        stepStartMs = platform.nowMs()
        flipperMoveStartMs = stepStartMs
        coverStageStartMs = stepStartMs
        faceCenterBaseline = null
        // 距离已在确认时检查。看远由 beginFarFixation 在光码就绪后一次性切换到采集状态。
        if (s.step == ScreeningStep.FAR_FIXATION) {
            strabismus.beginFarFixation()
            return
        }
        _state.update { it.copy(guidePending = false) }
        when (s.step) {
            ScreeningStep.NEAR_VISION -> readyForNearEye()
            // 先确认两个距离都看得清，确认通过后才开始计时（见 answerFlipperCheck）
            ScreeningStep.FLIPPER -> { flipperCheckMisses = 0; _state.update { it.copy(flipperCheck = true, trialIndex = 0) } }
            ScreeningStep.FIXATION -> strabismus.beginFixation()
            ScreeningStep.PURSUIT -> runTimedStep(StrabismusProtocol.PURSUIT_SECONDS) { finish() }
            ScreeningStep.COVER -> {
                strabismus.monitorCover()
            }
            else -> Unit
        }
    }

    /** 记录实际画出的目标，而非未考虑画布缩放、滚动和布局位置的理论轨迹。 */
    fun reportGazeTarget(xPx: Float, yPx: Float) = strabismus.reportGazeTarget(xPx, yPx)

    internal fun resetGazeWindow() {
        strabismus.resetGazeWindow()
    }

    /** 按实际显示时刻计算追踪轨迹；界面逐帧绘制，不依赖 50 ms 的状态快照。 */
    fun pursuitTargetAt(timeMs: Long): GazePoint {
        val current = _state.value
        if (current.step != ScreeningStep.PURSUIT || current.guidePending || current.stabilityInterrupted || stepStartMs <= 0L)
            return GazePoint(current.targetX, current.targetY)
        val elapsed = (helpSession.presentationTime(timeMs) - stepStartMs).coerceIn(0L, StrabismusProtocol.PURSUIT_SECONDS * 1_000L) / 1_000f
        val target = StrabismusProtocol.pursuitTarget(elapsed)
        return GazePoint(target.first, target.second)
    }

    internal fun runTimedStep(seconds: Int, after: suspend () -> Unit) = strabismus.runTimedStep(seconds, after)

    internal fun finish(near: SymmetricStageAnalysis? = null, far: SymmetricStageAnalysis? = null) =
        resultWriter.finish(near, far)

    /** 追踪画布在当前距离下能显示的最大视角（度），用于报告原文 ±10° 是否被屏幕限制。 */
    fun reportPursuitCapacity(maxXDeg: Float, maxYDeg: Float) = strabismus.reportPursuitCapacity(maxXDeg, maxYDeg)

    fun coverRemainingMs(): Long = strabismus.coverRemainingMs()

    fun retryCoverDetection() = strabismus.retryCoverDetection()

    internal fun reflectionCoding(step: ScreeningStep, now: Long): Boolean =
        _state.value.let { it.step == step && !it.guidePending && !it.farWaiting && !it.stabilityInterrupted } &&
            reflectionCode.active(step) && now - stepStartMs in 0L until ReflectionCodeVerifier.DURATION_MS

    /**
     * StrabismusLab 上下对称双灯实时槽位：
     * - `FIXATION` / `FAR_FIXATION`：按 64 码元 × 125 ms 平衡 m-序列返回 0=OFF / 1=上灯 L1 / 2=下灯 L2；
     * - `COVER`：遮盖阶段连续分时，槽 1 为上灯、2 为下灯，不插入全灭码元。
     */
    fun symmetricChip(): Int {
        val s = _state.value
        if (helpSession.paused || s.guidePending || s.farWaiting || s.stabilityInterrupted || s.alignmentChecking) return -1
        if (s.step != ScreeningStep.FIXATION && s.step != ScreeningStep.FAR_FIXATION && s.step != ScreeningStep.COVER) return -1
        val elapsed = platform.nowMs() - stepStartMs
        if (elapsed < 0L) return -1
        return if (s.step == ScreeningStep.COVER) {
            (elapsed / CodedCover.CHIP_MS).toInt()
        } else if (elapsed < SymmetricDualCodeProtocol.DURATION_MS) {
            SymmetricDualCodeProtocol.chipAt(elapsed)
        } else -1
    }

    fun symmetricSlot(chip: Int = symmetricChip()): Int {
        if (_state.value.step == ScreeningStep.COVER && chip >= 0)
            return CodedCover.slot(chip)
        return SymmetricDualCodeProtocol.PER_ON_CHIP_SLOTS.getOrNull(chip) ?: 0
    }

    /** 中央动态准星靶：每 500 ms 切换四向箭头方向（0..3）与等灰红/绿配色。 */
    fun symmetricReticleCue(): Pair<Int, Boolean> {
        val elapsed = (platform.nowMs() - stepStartMs).coerceAtLeast(0L)
        return SymmetricDualCodeProtocol.reticleCue(elapsed)
    }

    /** 8 秒对称采集的平滑进度（0..1），驱动向心连续缩圈动画（遮盖阶段按 8 秒周期循环）。 */
    fun symmetricProgress(): Float {
        val s = _state.value
        if (s.step != ScreeningStep.FIXATION && s.step != ScreeningStep.FAR_FIXATION && s.step != ScreeningStep.COVER) return 0f
        if (s.guidePending || s.farWaiting) return 0f
        val elapsed = (platform.nowMs() - stepStartMs).coerceAtLeast(0L)
        val inCycle = if (s.step == ScreeningStep.COVER) elapsed % SymmetricDualCodeProtocol.DURATION_MS else elapsed
        return (inCycle.toFloat() / SymmetricDualCodeProtocol.DURATION_MS).coerceIn(0f, 1f)
    }

    /** 界面实际画出某码元槽位后上报精确单调钟，供曝光窗口硬件延迟对齐。 */
    fun reportSymmetricLight(chip: Int, slot: Int) {
        if (helpSession.paused) return
        val s = _state.value
        if (s.guidePending || s.farWaiting || s.stabilityInterrupted || s.alignmentChecking) return
        val now = platform.nowMs()
        diagnostics.reportLight(s.step, now, chip, slot != 0, slot)
        if (chip < 0) return
        if (s.step == ScreeningStep.COVER && slot == symmetricSlot(chip)) codedCover.display(now,chip)
        val targetList = when (s.step) {
            ScreeningStep.FIXATION -> nearSymTicks
            ScreeningStep.FAR_FIXATION -> farSymTicks
            else -> return
        }
        val last = targetList.lastOrNull()
        if (last == null || last.chip != chip || last.slot != slot) {
            if (targetList.size < 600) targetList += SymmetricDisplayTick(now, chip, slot)
        }
    }

    fun reflectionChip(): Int {
        val now = platform.nowMs()
        return if (!helpSession.paused && reflectionCoding(_state.value.step, now))
            ((now - stepStartMs) / ReflectionCodeVerifier.CHIP_MS).toInt() else -1
    }

    fun reflectionLightOn(chip: Int): Boolean =
        chip < 0 || ReflectionCodeVerifier.lightOn(chip * ReflectionCodeVerifier.CHIP_MS)

    /** 以实际绘制的码元及回报时刻解码。 */
    fun reportReflectionLight(chip: Int) {
        if (helpSession.paused) return
        val now = platform.nowMs()
        val step = _state.value.step
        diagnostics.reportLight(step, now, chip, reflectionLightOn(chip))
        if (reflectionCoding(step, now)) reflectionCode.present(step, now, chip)
    }

    internal fun interruptStability(
        reason: String, timeMs: Long = platform.nowMs(), distanceCm: Float = _state.value.distanceCm,
        manual: Boolean = false,
    ) {
        val current = _state.value
        if (current.kind != ScreeningKind.STRABISMUS || current.stabilityInterrupted || current.guidePending ||
            current.step !in setOf(ScreeningStep.FIXATION,ScreeningStep.FAR_FIXATION,ScreeningStep.COVER,ScreeningStep.PURSUIT)) return
        timer?.cancel(); coverHoldJob?.cancel(); coverMonitorJob?.cancel()
        platform.setExposureLocked(false)
        samples.removeAll { it.step == current.step }
        renderedTargets.clear()
        when (current.step) {
            ScreeningStep.FIXATION -> {
                nearAnalysis?.cancel(); nearAnalysis = null
                nearSymFrames.clear(); nearSymTicks.clear()
            }
            ScreeningStep.FAR_FIXATION -> {
                farAnalysis?.cancel(); farAnalysis = null
                farSymFrames.clear(); farSymTicks.clear()
            }
            ScreeningStep.COVER -> {
                coverDetector.clear(); codedCover.clear()
                leftCoverTrack.clear(); rightCoverTrack.clear()
            }
            else -> Unit
        }
        if (stabilityStep == current.step || stabilityStep == null) stabilityCounts?.let { count ->
            totalFrames = count.total; validFrames = count.valid; qualityEligibleFrames = count.eligible
            qualityEligibleValidFrames = count.eligibleValid; opticalValidFrames = count.optical
        }
        stability.clear(); stabilityStep = null; stabilityCounts = null
        faceCenterBaseline = null
        alignmentDistance.clear()
        glintWatch.clear()
        val reflection = reason == AlignmentGuidance.LOWER
        val message = when {
            !manual -> AlignmentGuidance.distance(distanceCm)
            reflection && current.reflectionRetryStep == current.step -> AlignmentGuidance.LIGHT
            else -> reason
        }
        platform.feedback(ScreeningFeedbackCue.RETRY)
        _state.update { it.copy(stabilityInterrupted = true, stabilityReason = message, stabilityReady = false,
            alignmentChecking = false, alignmentDistanceReady = false, coverHolding = false,
            coverRetryAvailable = false, gazeWarning = null,
            reflectionRetryStep = if (reflection) current.step else it.reflectionRetryStep,
            alignmentRetryLabel = if (manual) "重测本环节" else null,
            stabilityInterruptions = it.stabilityInterruptions+1, warning = null,
            stabilityEvents = it.stabilityEvents+AcquisitionInterruption(current.step,timeMs,reason,distanceCm),
            instruction = message) }
    }

    /** 恢复只重做当前段，不把中断前后的样本或剩余计时拼接。 */
    fun restartStableStage() {
        val current = _state.value
        if (!current.stabilityInterrupted || !current.stabilityReady || helpSession.paused) return
        if (current.alignmentRetryLabel != null && !alignmentReady()) return
        stability.clear(); stabilityStep = null; faceCenterBaseline = null
        _state.update { it.copy(stabilityInterrupted = false, stabilityReason = null, stabilityReady = false,
            alignmentRetryLabel = null, gazeWarning = null, warning = null) }
        when (current.step) {
            ScreeningStep.FIXATION -> strabismus.beginFixation()
            ScreeningStep.FAR_FIXATION -> strabismus.beginFarFixation()
            ScreeningStep.COVER -> {
                coverIndex = 0
                strabismus.monitorCover()
            }
            ScreeningStep.PURSUIT -> startPursuit()
            else -> Unit
        }
        platform.feedback(ScreeningFeedbackCue.START)
    }

    /**
     * 切后台或锁屏时的温和处理：老视进行中暂停并保留全部已完成进度，回前台一键续测；
     * 斜视或准备页则释放相机（斜视连续采集仍走中断重做）。
     */
    fun pauseForBackground() {
        val current = _state.value
        if (current.step == ScreeningStep.PROFILE || current.step == ScreeningStep.RESULT) return
        if (current.kind != ScreeningKind.PRESBYOPIA || current.step == ScreeningStep.ENVIRONMENT) {
            recordContextEvent("BACKGROUND_INTERRUPTED", current.step.name, "INTERRUPTED", "连续测量不能跨后台恢复")
            interruptTest()
            return
        }
        timer?.cancel(); timer = null
        stopCamera()
        questionStartMs = 0L
        alignmentDistance.clear()
        distanceTracker.clear()
        _state.update {
            it.copy(
                pausedForBackground = true,
                trialVisible = false,
                pushStage = if (it.step == ScreeningStep.PUSH_UP) PushStage.READY else it.pushStage,
                pushSpeedCmPerSec = null, pushDistanceReady = false,
                warning = "已暂停并保留当前进度，点击「继续测试」即可接续当前环节",
            )
        }
        recordContextEvent("BACKGROUND_PAUSED", current.step.name, "PAUSED", "应用进入后台或屏幕熄灭")
    }

    /** 从后台/锁屏暂停中恢复当前老视测试环节，不丢失已测成绩。 */
    fun resumeFromBackground() {
        val current = _state.value
        if (!current.pausedForBackground) return
        startCamera()
        _state.update { it.copy(pausedForBackground = false, warning = null) }
        recordContextEvent("BACKGROUND_RESUMED", current.step.name, "ACTIVE")
        if (current.step == ScreeningStep.FLIPPER && !current.guidePending && !current.flipperCheck && current.secondsLeft > 0) {
            val remaining = current.secondsLeft
            timer?.cancel()
            timer = scope.launch {
                repeat(remaining) { index ->
                    helpSession.delay(1000)
                    _state.update { it.copy(secondsLeft = remaining - 1 - index) }
                }
                finish()
            }
        }
    }

    fun interruptTest() {
        diagnostics.finish("测试中断")
        val current = _state.value
        if (current.step == ScreeningStep.PROFILE || current.step == ScreeningStep.RESULT) return
        timer?.cancel(); coverHoldJob?.cancel(); coverMonitorJob?.cancel(); coverDetector.clear()
        platform.setExposureLocked(false)
        stopCamera()
        cancelAnalysis()
        samples.clear(); nearSymFrames.clear(); nearSymTicks.clear(); farSymFrames.clear(); farSymTicks.clear()
        renderedTargets.clear(); reflectionCode.clear(); resetGazeWindow()
        alignmentDistance.clear()
        distanceTracker.clear()
        stability.clear(); stabilityStep = null; stabilityCounts = null
        // 环境检查尚未开始计时，切后台只需释放相机，不提示「测试已中断」。
        _state.value = ScreeningState(kind = current.kind, fields = current.fields, subject = current.subject,
            profileSkipped = current.profileSkipped, mode = current.mode, presbyopiaPath = current.presbyopiaPath,
            sessionId = current.sessionId, sessionStartedAtMs = current.sessionStartedAtMs,
            step = ScreeningStep.ENVIRONMENT,
            warning = if (current.step == ScreeningStep.ENVIRONMENT) null else "测试已中断，请重新开始")
        recordContextEvent("SESSION_INTERRUPTED", ScreeningStep.ENVIRONMENT.name, "INTERRUPTED", current.warning)
    }

    fun restart() {
        diagnostics.finish("重新开始测试")
        timer?.cancel(); coverHoldJob?.cancel(); coverMonitorJob?.cancel(); platform.setExposureLocked(false); stopCamera()
        cancelAnalysis()
        samples.clear(); nearSymFrames.clear(); nearSymTicks.clear(); farSymFrames.clear(); farSymTicks.clear()
        alignmentDistance.clear()
        distanceTracker.clear(); coverDetector.clear()
        renderedTargets.clear(); reflectionCode.clear(); resetGazeWindow()
        stability.clear(); stabilityStep = null; stabilityCounts = null
        val current = _state.value
        _state.value = ScreeningState(kind = current.kind, sessionId = current.sessionId,
            sessionStartedAtMs = current.sessionStartedAtMs)
        recordContextEvent("SESSION_RESTARTED", ScreeningStep.PROFILE.name, "ACTIVE")
    }

    /**
     * 多距离视力与远近切换换目标距离时，先提示「请移动到 xx 厘米处」；到达提示容差内后清空，
     * 恢复「太近了 / 太远了」监督。其余步骤目标不变，不进入移动提示。
     */
    internal fun trackDistanceMove(distanceCm: Float) {
        val s = _state.value
        val target = if (s.step == ScreeningStep.DISTANCE_CURVE || s.step == ScreeningStep.FLIPPER) screeningDistanceTarget(s) else null
        var moveTo = s.distanceMoveToCm
        if (target == null) moveTo = null
        else if (target.first != lastDistanceTargetCm) moveTo = target.first
        lastDistanceTargetCm = target?.first
        if (moveTo != null && target != null && distanceCm > 0f && abs(distanceCm - target.first) <= target.second) moveTo = null
        if (moveTo != s.distanceMoveToCm) _state.update { it.copy(distanceMoveToCm = moveTo) }
    }

    /** 按下按钮时也检查最新相机帧，避免沿用上一次界面刷新的就位状态。 */
    internal fun alignmentReady(): Boolean =
        _state.value.alignmentDistanceReady && alignmentDistance.ready(platform.nowMs())

    internal fun distanceSpread(): Float =
        distanceTracker.estimate(platform.nowMs())?.spreadCm ?: 0f

    internal fun distanceStable(target: Float, tolerance: Float): Boolean =
        distanceTracker.stable(target, tolerance, platform.nowMs())

    private fun processFrame(time: Long, step: ScreeningStep, frame: FaceLandmarkFrame) {
        if (helpSession.paused) return
        frameProcessor.processFrame(time, step, frame)
        processedFrames += 1
        if (processedFrames % 15 == 0) {
            _state.update { it.copy(processedFrameCount = processedFrames, receivedFrameCount = receivedFrames, droppedFrameCount = droppedFrames) }
        }
    }



    fun close() {
        cancelAnalysis()
        diagnostics.finish("离开测试")
        timer?.cancel(); coverHoldJob?.cancel(); coverMonitorJob?.cancel(); stopCamera(); frames.close()
    }
}
