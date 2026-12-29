package com.zkyjss.eyeproject.feature.services

import com.zkyjss.eyeproject.core.domain.*
import com.zkyjss.eyeproject.core.model.*
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.random.Random
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*

/** 干眼共用流程。相机帧串行进入流程协程，眨眼仍按到达的逐帧序列判断。 */
class DryEyeEngine(platform: ScreeningPlatform, private val scope: CoroutineScope,
    private val recordScope: CoroutineScope = ScreeningPersistence.scope,
    private val recordDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val theaterMode: Boolean = false) {
    internal val helpSession = TestHelpSession(platform)
    private val platform: ScreeningPlatform = helpSession
    fun setHelpPresented(presented: Boolean) = helpSession.setPresented(presented)

    private val sessionId = newScreeningSessionId("DRY_EYE", platform.epochMs())
    private val sessionStartedAtMs = platform.epochMs()
    private val sessionContext = ScreeningSessionContext(platform, scope, "DRY_EYE", sessionId)
    private val _uiState = MutableStateFlow(DryEyeTestUiState(
        sessionId = sessionId,
        sessionStartedAtMs = sessionStartedAtMs,
        contextEvent = "SESSION_CREATED",
        contextEventAtMs = sessionStartedAtMs,
    ))
    val uiState: StateFlow<DryEyeTestUiState> = _uiState.asStateFlow()

    /** 按时间判定眨眼（与帧率无关）+ 个人自适应阈值，见 [BlinkDetector]。 */
    private val blinkDetector = BlinkDetector.dryEyeEar()
    private val distanceTracker = ScreeningDistanceTracker()
    private val distanceBlinkGate = IrisBlinkGate()
    private val blinkEvents = TimeEventQueue()

    private var lastDistanceCm = 0f
    private var eyesVisible = false
    private var headTurned = false
    private var lastFrameMs = 0L
    private var lastGateUpdateMs = 0L
    private var monitoringGate = true

    private var testJob: Job? = null
    private var cameraAttached = false
    private var watchdog: Job? = null
    private data class TrialAnswer(val direction: Int, val byVoice: Boolean, val byGesture: Boolean)
    private var pendingAnswer: CompletableDeferred<TrialAnswer>? = null
    private val gestureGate = GestureAnswerGate()
    private var gesturePresentedAt: Long? = null
    private val voiceGuard = VoiceRepeatGuard()
    private var nextTrialId = 0
    private var staircase = DryEyeStaircase()
    private var baselineLevel: Float = DryEyeProtocol.LEVELS[DryEyeProtocol.START_LEVEL_INDEX]
    private var lastSession: DryEyeSession? = null

    /** 正式测试开始时刻（0 表示不在正式测试中）；期间记录每帧时间与 EAR，用于帧率门控和导出。 */
    private var formalStartMs = 0L
    private val formalFrameTimes = mutableListOf<Long>()
    private val earTrace = mutableListOf<FloatArray>()

    /** 最近一次保存的完整记录 JSON（含判定依据），供结果页导出。 */
    var lastRecordJson: String? = null
        private set

    // 相机帧统一进入单一消费者，保证 EAR、眨眼事件和距离状态按时间顺序更新。
    private val frames = Channel<FaceLandmarkFrame>(capacity = 64)
    private var receivedFrames = 0
    private var droppedFrames = 0
    private var processedFrames = 0
    private val frameObserver: (FaceLandmarkFrame) -> Unit = { frame ->
        receivedFrames += 1
        if (frames.trySend(frame).isFailure) droppedFrames += 1
    }
    private val errorObserver: (Throwable) -> Unit = { error ->
        _uiState.update { it.copy(error = error.message ?: "相机不可用", gateReady = false) }
    }

    private fun recordContextEvent(type: String, phase: DryEyePhase = _uiState.value.phase,
        status: String = "ACTIVE", reason: String? = null) {
        val now = platform.epochMs()
        _uiState.update { it.copy(contextEvent = type, contextEventAtMs = now,
            receivedFrameCount = receivedFrames, droppedFrameCount = droppedFrames) }
        sessionContext.record(type, phase.name, status, reason, mapOf(
            "subjectId" to _uiState.value.subject?.id,
            "profileSkipped" to _uiState.value.profileSkipped,
            "trialCount" to _uiState.value.trialCount,
            "phase1Blinks" to _uiState.value.phase1BlinkCount,
            "phase2Blinks" to _uiState.value.phase2BlinkCount,
            "receivedFrames" to receivedFrames,
            "droppedFrames" to droppedFrames,
        ))
    }

    // region 被测者

    init {
        sessionContext.record("SESSION_CREATED", DryEyePhase.Profile.name, "ACTIVE")
        scope.launch { for (frame in frames) handleFrame(frame) }
    }

    /** 选定被测者：带入其资料（含由出生年份换算的年龄），不再逐题填写问卷。 */
    /** 选定被测者：带入长期资料，留在开始页回答测前快问（[PreTestCheck]），答完 [confirmCheck] 再进入准备。 */
    fun useSubject(profile: SubjectProfile) = _uiState.update {
        it.copy(fields = SubjectProfiles.testFields(profile, platform.epochMs()),
            subject = TestSubject(profile.id, profile.nickname, profile.relation), profileSkipped = false, error = null)
    }.also { recordContextEvent("SUBJECT_SELECTED") }

    /** 测前快问答完：本次答案并入测试字段（只写入这次记录），进入准备。没答完返回 false。 */
    fun confirmCheck(answers: Map<String, String>): Boolean {
        val state = _uiState.value
        if (state.phase != DryEyePhase.Profile || state.subject == null || !PreTestCheck.complete("DRY_EYE", answers)) return false
        _uiState.update { it.copy(phase = DryEyePhase.Setup, fields = it.fields + PreTestCheck.clean("DRY_EYE", answers), error = null) }
        recordContextEvent("PRETEST_CONFIRMED", DryEyePhase.Setup)
        return true
    }

    /** 不选成员直接测试；症状相关的风险判断按「未报告症状」处理，记录中注明跳过。 */
    fun skipProfile() = _uiState.update {
        it.copy(phase = DryEyePhase.Setup, fields = emptyMap(), subject = null, profileSkipped = true, error = null)
    }.also { recordContextEvent("PROFILE_SKIPPED", DryEyePhase.Setup) }

    /** 访客模式填完干眼症状快问后进入准备页：保留症状字段，记录仍标记未选成员。 */
    fun confirmGuestCheck(answers: Map<String, String>): Boolean {
        val state = _uiState.value
        if (state.phase != DryEyePhase.Profile || !PreTestCheck.complete("DRY_EYE", answers)) return false
        _uiState.update {
            it.copy(
                phase = DryEyePhase.Setup,
                fields = PreTestCheck.clean("DRY_EYE", answers),
                subject = null,
                profileSkipped = true,
                error = null,
            )
        }
        recordContextEvent("GUEST_PRETEST_CONFIRMED", DryEyePhase.Setup)
        return true
    }

    /** 切后台或短暂熄屏时暂停而不是丢弃进度：保留当前已测题数、眨眼与计时，回前台点继续即可接续。 */
    fun pauseForBackground() {
        val phase = _uiState.value.phase
        if (phase == DryEyePhase.Profile || phase == DryEyePhase.Result) return
        stopMonitoring()
        if (phase in setOf(DryEyePhase.Practice, DryEyePhase.Natural, DryEyePhase.Open, DryEyePhase.OpenCue)) {
            backgroundPaused = true
            pause("已切回后台或熄屏，测试已自动暂停；回到约 ${DryEyeProtocol.TARGET_DISTANCE_CM.toInt()} cm 后点「继续测试」接着测")
            recordContextEvent("BACKGROUND_PAUSED", phase, "PAUSED", "应用进入后台或屏幕熄灭")
        } else {
            recordContextEvent("BACKGROUND_INTERRUPTED", phase, "INTERRUPTED", "当前阶段不可跨后台恢复")
        }
    }

    // endregion

    // region 相机

    internal fun resetDistance() {
        distanceTracker.clear()
        distanceBlinkGate.clear()
        lastDistanceCm = 0f
        eyesVisible = false
        _uiState.update { it.copy(gateReady = false, faceDetected = false, distanceCm = 0f) }
    }

    /** 与首页共享帧流，退出时仅释放本页持有的相机。 */
    fun startMonitoring() {
        if (cameraAttached) return
        cameraAttached = true; lastFrameMs = 0L
        resetDistance()
        blinkDetector.reset()
        blinkDetector.onBlink = { blinkEvents.add(platform.nowMs()) }
        platform.startLight { lux -> _uiState.update { it.copy(lux = lux) } }
        recordContextEvent("CAMERA_STARTED")
        platform.startCamera(frameObserver, errorObserver)
        watchdog = scope.launch {
            while (isActive) {
                helpSession.delay(1_000)
                if (platform.nowMs() - lastFrameMs > 2_500L) {
                    eyesVisible = false
                    _uiState.update { it.copy(faceDetected = false, distanceCm = 0f, gateReady = false) }
                }
            }
        }
    }
    fun stopMonitoring() { watchdog?.cancel(); platform.stopCamera(); cameraAttached = false }
    fun permissionDenied() { _uiState.update { it.copy(error = "请允许相机权限后重试") } }

    // endregion

    // region 流程

    /** 准备页门禁通过后进入下一步（小剧场模式直接进入正式说明，无需 E 字练习）。 */
    fun startTest() {
        if (!_uiState.value.gateReady || testJob != null) return
        platform.feedback(ScreeningFeedbackCue.START)
        val next = if (theaterMode) DryEyePhase.FormalGuide else DryEyePhase.PracticeGuide
        _uiState.update { it.copy(phase = next, naturalSeconds = DryEyeProtocol.NATURAL_SECONDS, afterRest = false, error = null) }
        recordContextEvent("TEST_STARTED", next)
    }

    fun confirmPracticeGuide() {
        if (_uiState.value.phase != DryEyePhase.PracticeGuide || testJob != null) return
        testJob = scope.launch { try { runPractice() } finally { testJob = null } }
    }

    /** 正式说明确认后开始：倒计时 → 自然眨眼 → 持续睁眼。 */
    fun confirmFormalGuide() {
        if (_uiState.value.phase != DryEyePhase.FormalGuide || testJob != null) return
        if (!_uiState.value.gateReady) {
            _uiState.update { it.copy(error = "请先回到约 ${DryEyeProtocol.TARGET_DISTANCE_CM.toInt()} cm 并正对屏幕") }
            return
        }
        testJob = scope.launch { try { runFormal() } finally { testJob = null } }
    }

    /** 结果页：延长自然眨眼至 3 分钟（不重复练习，沿用本次基线）。 */
    fun startExtended() {
        if (_uiState.value.canExtend) restartFormal(DryEyeProtocol.EXTENDED_NATURAL_SECONDS, afterRest = false)
    }

    /** 结果页：闭眼休息 1 分钟后，以同样流程复测并与本次结果对比。 */
    fun startRestRetest() {
        if (testJob != null || !_uiState.value.canRestRetest) return
        _uiState.update { it.copy(previousReport = it.report, report = null, afterRest = true, error = null) }
        testJob = scope.launch {
            try {
                runRest()
                _uiState.update { it.copy(phase = DryEyePhase.FormalGuide, naturalSeconds = DryEyeProtocol.NATURAL_SECONDS) }
            } finally { testJob = null }
        }
    }

    private fun restartFormal(naturalSeconds: Int, afterRest: Boolean) {
        if (testJob != null) return
        _uiState.update {
            it.copy(phase = DryEyePhase.FormalGuide, naturalSeconds = naturalSeconds, afterRest = afterRest,
                previousReport = it.report, report = null, error = null)
        }
    }

    /** 当前等待界面回报「已画出」的题号与回报通道。 */
    private var pendingPresentation: Pair<Int, CompletableDeferred<Long>>? = null
    /** 持续睁眼前的手动确认通道：用户点击「我明白了」后才进入持续睁眼计时。 */
    private var openCueGate: CompletableDeferred<Unit>? = null

    /** 用户点击「我明白了」确认进入持续睁眼阶段。 */
    fun confirmOpenCue() {
        if (_uiState.value.phase != DryEyePhase.OpenCue) return
        platform.feedback(ScreeningFeedbackCue.START)
        openCueGate?.complete(Unit)
    }

    /** 界面完成 [trialId] 题的首帧绘制后回报（安卓两次 withFrameNanos、苹果两次 CADisplayLink）；旧题号与重复回报忽略。 */
    fun markTrialPresented(trialId: Int, timestampMs: Long) {
        val pending = pendingPresentation?.takeIf { it.first == trialId }?.second ?: return
        if (pending.isActive && _uiState.value.trialVisible) {
            gesturePresentedAt = timestampMs
            pending.complete(helpSession.presentationTime(timestampMs))
        }
    }

    /** 回答当前视标；只接受每题第一次作答。[direction] 为 -1 表示「看不清」（记为错误）。 */
    fun answer(direction: Int, byVoice: Boolean = false) = submitAnswer(direction, byVoice, byGesture = false)

    fun resetGestureAnswers() {
        gestureGate.reset()
        updateGestureFeedback(GestureFeedback())
    }

    fun gestureSample(direction: Int, capturedAt: Long, now: Long) {
        val s = _uiState.value
        if (helpSession.paused || s.paused) {
            updateGestureFeedback(GestureFeedback())
            return
        }
        val presentedAt = gesturePresentedAt.takeIf { s.trialVisible && pendingAnswer?.isActive == true }
        val answer = gestureGate.offer(direction, capturedAt, now, s.trialId, presentedAt)
        updateGestureFeedback(if (answer != null || !s.trialVisible) GestureFeedback() else gestureGate.feedback)
        if (answer != null) submitAnswer(answer, byVoice = false, byGesture = true)
    }

    private fun updateGestureFeedback(next: GestureFeedback) {
        val current = _uiState.value.gestureFeedback
        if (current.direction == next.direction && current.needsRelease == next.needsRelease &&
            abs(current.progress - next.progress) < 0.05f && (next.progress == 0f) == (current.progress == 0f)) return
        _uiState.update { it.copy(gestureFeedback = next) }
    }

    private fun submitAnswer(direction: Int, byVoice: Boolean, byGesture: Boolean) {
        if (helpSession.paused) return
        if (byVoice && !voiceGuard.accept(platform.nowMs())) return
        if (pendingAnswer?.takeIf { it.isActive }?.complete(TrialAnswer(direction, byVoice, byGesture)) == true)
            platform.feedback(ScreeningFeedbackCue.ANSWER)
    }

    /** 停止并回到准备页；已完成的问卷保留。 */
    fun backToSetup(message: String? = null) {
        testJob?.cancel()
        testJob = null
        pendingAnswer?.cancel()
        formalStartMs = 0L
        monitoringGate = true
        _uiState.update {
            DryEyeTestUiState(phase = DryEyePhase.Setup, sessionId = it.sessionId,
                sessionStartedAtMs = it.sessionStartedAtMs, fields = it.fields, subject = it.subject,
                profileSkipped = it.profileSkipped, lux = it.lux, error = message,
                contextEvent = "BACK_TO_SETUP", contextEventAtMs = platform.epochMs(),
                receivedFrameCount = receivedFrames, droppedFrameCount = droppedFrames)
        }
        recordContextEvent("BACK_TO_SETUP", DryEyePhase.Setup, "ACTIVE", message)
    }

    fun restartAll() {
        backToSetup()
        lastSession = null
        staircase = DryEyeStaircase()
        recordContextEvent("SESSION_RESTARTED", DryEyePhase.Setup)
    }

    fun close() {
        testJob?.cancel()
        stopMonitoring()
        recordContextEvent("SESSION_CLOSED", _uiState.value.phase, "CLOSED")
        frames.close()
    }

    private suspend fun runPractice() {
        staircase = DryEyeStaircase()
        gateLostSinceMs = 0L
        _uiState.update { it.copy(phase = DryEyePhase.Practice, instruction = "练习：${ScreeningInstructions.trialCue}", error = null,
            progressFraction = 0f, remainingSeconds = DryEyeProtocol.PRACTICE_SECONDS,
            wateredThisStage = false, lastAnswerCorrect = null, trialCount = 0, correctCount = 0, wrongCount = 0) }
        val start = platform.nowMs()
        val trials = mutableListOf<DryEyeTrial>()
        var pausedTotal = 0L
        var pausedAt = 0L
        val activeSec: (Long) -> Float = { t -> (t - start - pausedTotal) / 1000f }
        coroutineScope {
            var loop = launch { trialLoop(DryEyeStage.PRACTICE, activeSec, trials) }
            while (isActive) {
                val now = platform.nowMs()
                if (pausedAt > 0L) {
                    if (takeResume()) {
                        pausedTotal += now - pausedAt; pausedAt = 0L
                        loop = launch { trialLoop(DryEyeStage.PRACTICE, activeSec, trials) }
                    }
                    helpSession.delay(100); continue
                }
                val elapsed = now - start - pausedTotal
                if (elapsed >= DryEyeProtocol.PRACTICE_SECONDS * 1000L) break
                val reason = if (backgroundPaused) _uiState.value.pauseReason else anomalyPersisted()
                if (reason != null) {
                    pausedAt = now; loop.cancel(); if (!backgroundPaused) pause(reason)
                    continue
                }
                updateTimer(elapsed, DryEyeProtocol.PRACTICE_SECONDS)
                helpSession.delay(100)
            }
            loop.cancel()
        }
        if (_uiState.value.phase != DryEyePhase.Practice) return
        baselineLevel = staircase.level
        _uiState.update {
            it.copy(phase = DryEyePhase.FormalGuide, trialVisible = false, lastAnswerCorrect = null,
                naturalSeconds = DryEyeProtocol.NATURAL_SECONDS, afterRest = false)
        }
    }

    private suspend fun runRest() {
        _uiState.update { it.copy(phase = DryEyePhase.Rest, instruction = "请闭上眼睛休息，听到提示后再睁开",
            progressFraction = 0f, remainingSeconds = DryEyeProtocol.REST_SECONDS) }
        val start = platform.nowMs()
        while (true) {
            val elapsed = platform.nowMs() - start
            if (elapsed >= DryEyeProtocol.REST_SECONDS * 1000L) break
            updateTimer(elapsed, DryEyeProtocol.REST_SECONDS)
            helpSession.delay(200)
        }
    }

    private suspend fun runFormal() {
        val naturalSeconds = _uiState.value.naturalSeconds
        val afterRest = _uiState.value.afterRest
        // 倒计时
        for (s in 3 downTo 1) {
            _uiState.update { it.copy(phase = DryEyePhase.Countdown, instruction = ScreeningInstructions.countdownCue, remainingSeconds = s) }
            helpSession.delay(1000)
        }
        staircase = DryEyeStaircase(DryEyeProtocol.LEVELS.indexOf(baselineLevel).coerceAtLeast(0))
        // 上一段遗留的丢失计时与像素封顶标记不能带入本次正式测试。
        gateLostSinceMs = 0L
        resolutionLimited = false
        val start = platform.nowMs()
        formalStartMs = start; formalFrameTimes.clear(); earTrace.clear()
        val naturalMs = naturalSeconds * 1000L
        val totalMs = naturalMs + DryEyeProtocol.OPEN_SECONDS * 1000L
        val trials = mutableListOf<DryEyeTrial>()
        val blinks = mutableListOf<Float>()
        val distances = mutableListOf<DryEyeDistanceSample>()
        var frames = 0
        var validFrames = 0
        var inRange = 0
        var turned = 0
        var lastDistanceSampleMs = 0L
        blinkEvents.clear()
        _uiState.update {
            // 进入新阶段先清零阶段进度，避免沿用上一阶段的满值。
            it.copy(phase = DryEyePhase.Natural,
                instruction = if (theaterMode) DryEyeStoryScript.sceneAt(0).narration else "看 E 选方向，同时像平时一样自然眨眼",
                progressFraction = 0f, remainingSeconds = naturalSeconds,
                phase1Blinks = emptyList(), phase2Blinks = emptyList(), phase1BlinkCount = 0, phase2BlinkCount = 0,
                trialCount = 0, correctCount = 0, wrongCount = 0, wateredThisStage = false, lastAnswerCorrect = null,
                distanceSamples = emptyList(), error = null)
        }
        var completed = false
        var pausedTotal = 0L
        var pausedAt = 0L
        val pauses = mutableListOf<Pair<Float, Float>>()
        // 正式计时：去掉暂停时长，暂停前后的试次与眨眼时刻接得上
        val activeSec: (Long) -> Float = { t -> (t - start - pausedTotal) / 1000f }
        coroutineScope {
            var openStarted = false
            var loop: Job? = if (theaterMode) null else launch { trialLoop(DryEyeStage.NATURAL, activeSec, trials) }
            while (isActive) {
                val now = platform.nowMs()
                if (pausedAt > 0L) {
                    // 暂停中：不计时、不出题、暂停期间的眨眼不计入
                    blinkEvents.clear()
                    if (takeResume()) {
                        pauses += activeSec(pausedAt) to (now - pausedAt) / 1000f
                        pausedTotal += now - pausedAt; pausedAt = 0L
                        val stage = if (openStarted) DryEyeStage.OPEN else DryEyeStage.NATURAL
                        if (!theaterMode) loop = launch { trialLoop(stage, activeSec, trials) }
                    }
                    helpSession.delay(100); continue
                }
                val elapsed = now - start - pausedTotal
                while (true) {
                    val t = blinkEvents.poll() ?: break
                    if (t >= start && t <= now && (openStarted || activeSec(t) < naturalSeconds))
                        blinks += activeSec(t)
                }
                if (!openStarted && elapsed >= naturalMs) {
                    loop?.cancelAndJoin()
                    loop = null
                    pendingAnswer?.cancel()
                    pendingPresentation = null
                    val gate = CompletableDeferred<Unit>()
                    openCueGate = gate
                    _uiState.update {
                        it.copy(
                            phase = DryEyePhase.OpenCue,
                            trialVisible = false,
                            remainingSeconds = 0,
                            instruction = ScreeningInstructions.openTransition,
                            progressFraction = 1f,
                        )
                    }
                    try {
                        gate.await()
                    } finally {
                        if (openCueGate === gate) openCueGate = null
                    }
                    blinkEvents.clear()
                    blinkDetector.interrupt()
                    pausedTotal = platform.nowMs() - start - naturalMs
                    openStarted = true
                    _uiState.update { it.copy(phase = DryEyePhase.Open, wateredThisStage = false, lastAnswerCorrect = null, progressFraction = 0f, remainingSeconds = DryEyeProtocol.OPEN_SECONDS,
                        instruction = if (theaterMode) "稳住水膜，尽量保持睁眼 ${DryEyeProtocol.OPEN_SECONDS} 秒" else "尽量保持睁眼，继续看 E 选方向") }
                    if (!theaterMode) loop = launch { trialLoop(DryEyeStage.OPEN, activeSec, trials) }
                    continue
                }
                if (elapsed >= totalMs) { completed = true; break }
                val reason = if (backgroundPaused) _uiState.value.pauseReason else anomalyPersisted()
                if (reason != null) {
                    pausedAt = now; loop?.cancel(); loop = null; if (!backgroundPaused) pause(reason)
                    continue
                }
                frames++
                if (eyesVisible) validFrames++
                if (abs(lastDistanceCm - DryEyeProtocol.TARGET_DISTANCE_CM) <= DryEyeProtocol.DISTANCE_TOLERANCE_CM) inRange++
                if (headTurned) turned++
                if (now - lastDistanceSampleMs >= 500) {
                    lastDistanceSampleMs = now
                    distances += DryEyeDistanceSample(elapsed / 1000f, lastDistanceCm)
                }
                val inNatural = elapsed < naturalSeconds * 1000L
                val phaseElapsed = if (inNatural) elapsed else elapsed - naturalSeconds * 1000L
                val phaseSeconds = if (inNatural) naturalSeconds else DryEyeProtocol.OPEN_SECONDS
                val naturalBlinks = blinks.filter { it < naturalSeconds }
                val openBlinks = blinks.filter { it >= naturalSeconds }.map { it - naturalSeconds }
                val theaterInstruction = if (theaterMode) {
                    val elapsedSec = (phaseElapsed / 1000L).toInt()
                    if (inNatural) DryEyeStoryScript.sceneAt(elapsedSec).narration
                    else DryEyeStoryScript.openNarration(elapsedSec)
                } else null
                _uiState.update {
                    it.copy(
                        phase = if (inNatural) DryEyePhase.Natural else DryEyePhase.Open,
                        instruction = theaterInstruction ?: it.instruction,
                        remainingSeconds = (((phaseSeconds * 1000L - phaseElapsed) + 999) / 1000L).toInt(),
                        progressFraction = (phaseElapsed.toFloat() / (phaseSeconds * 1000L)).coerceIn(0f, 1f),
                        phase1Blinks = naturalBlinks, phase1BlinkCount = naturalBlinks.size,
                        phase2Blinks = openBlinks, phase2BlinkCount = openBlinks.size,
                        trialCount = trials.size,
                        qualityWarning = qualityWarning(),
                    )
                }
                helpSession.delay(100)
            }
            loop?.cancel()
            if (completed) finishFormal(naturalSeconds, trials, blinks, distances, frames, validFrames, inRange, turned, true, afterRest, pauses)
        }
    }

    private fun finishFormal(
        naturalSeconds: Int, trials: List<DryEyeTrial>, blinks: List<Float>, distances: List<DryEyeDistanceSample>,
        frames: Int, validFrames: Int, inRange: Int, turned: Int, completed: Boolean, afterRest: Boolean,
        pauses: List<Pair<Float, Float>> = emptyList(),
    ) {
        pendingAnswer?.cancel()
        formalStartMs = 0L
        val session = DryEyeSession(
            naturalSeconds = naturalSeconds,
            baselineLevel = baselineLevel,
            trials = trials.filter { it.stage != DryEyeStage.PRACTICE },
            blinks = blinks.toList(),
            validFrameRatio = if (frames > 0) validFrames.toDouble() / frames else 0.0,
            distanceInRangeRatio = if (frames > 0) inRange.toDouble() / frames else 0.0,
            headTurnRatio = if (frames > 0) turned.toDouble() / frames else 0.0,
            resolutionLimited = resolutionLimited,
            completed = completed,
            afterRest = afterRest,
            analysisFps = medianFps(formalFrameTimes),
            distanceSamplesCm = distances.map { it.cm },
            pauses = pauses.toList(),
        )
        lastSession = session
        val report = DryEyeAssessment.evaluate(session, _uiState.value.fields)
        _uiState.update {
            it.copy(phase = DryEyePhase.Result, report = report, trialVisible = false,
                distanceSamples = distances.toList(), error = if (!completed) "距离或跟踪中断，测试未完成" else null)
        }
        save(session, report)
    }

    /** 视标循环：每题按协议限时，作答或超时后间隔 [DryEyeProtocol.INTER_TRIAL_MS] 再出题。 */
    private suspend fun trialLoop(stage: DryEyeStage, activeSec: (Long) -> Float, out: MutableList<DryEyeTrial>) {
        while (true) {
            val distance = lastDistanceCm.takeIf { it > 0f } ?: DryEyeProtocol.TARGET_DISTANCE_CM
            val maxIndex = maxDisplayableIndex(distance)
            staircase.clampTo(maxIndex)
            val level = staircase.level
            val spec = OptotypeGeometry.calculate(platform.display, level, distance)
            val direction = Random.nextInt(4)
            val deferred = CompletableDeferred<TrialAnswer>()
            gesturePresentedAt = null
            pendingAnswer = deferred
            val id = ++nextTrialId
            val presented = CompletableDeferred<Long>()
            pendingPresentation = id to presented
            val requestedAt = platform.nowMs()
            _uiState.update { it.copy(trialVisible = true, trialId = id, direction = direction, level = level, optotypePx = spec.sizePx) }
            // 界面真正画出本题后才开始计时（两端用显示刷新回调回报），渲染卡顿不再算进反应时、也不提前消耗作答时限。
            // 回报前已作答或一直没有回报时（切后台、测试替身）以发出时刻计。
            val presentedAt = if (deferred.isCompleted) null else helpSession.withTimeoutOrNull(DryEyeProtocol.PRESENT_WAIT_MS) {
                select<Long?> { presented.onAwait { it }; deferred.onAwait { null } }
            }
            val onset = presentedAt?.coerceAtLeast(requestedAt) ?: requestedAt
            val remaining = (DryEyeProtocol.TRIAL_TIMEOUT_MS - (platform.nowMs() - onset)).coerceAtLeast(0L)
            val answer = if (deferred.isCompleted) deferred.await() else helpSession.withTimeoutOrNull(remaining) { deferred.await() }
            pendingPresentation = null
            val rt = if (answer != null) platform.nowMs() - onset else null
            val onsetSec = activeSec(onset)
            val trial = DryEyeTrial(stage, onsetSec, level, direction, answer?.direction, rt, distance, spec.sizePx, answer?.byVoice == true,
                presentDelayMs = presentedAt?.let { (it - requestedAt).coerceAtLeast(0L) }, byGesture = answer?.byGesture == true)
            out += trial
            staircase.record(trial.correct, maxIndex)
            _uiState.update {
                it.copy(
                    trialVisible = false,
                    lastAnswerCorrect = trial.correct,
                    wateredThisStage = it.wateredThisStage || trial.correct,
                    trialCount = out.size,
                    correctCount = out.count { t -> t.correct },
                    wrongCount = out.count { t -> !t.correct },
                )
            }
            helpSession.delay(DryEyeProtocol.INTER_TRIAL_MS)
        }
    }

    private var resolutionLimited = false

    /** 本机当前距离下可可靠显示的最小视标档位下标。 */
    private fun maxDisplayableIndex(distanceCm: Float): Int {
        val metrics = platform.display
        val idx = DryEyeProtocol.LEVELS.indexOfLast { OptotypeGeometry.calculate(metrics, it, distanceCm).displayable }
        if (idx < DryEyeProtocol.LEVELS.lastIndex) resolutionLimited = true
        return idx.coerceAtLeast(0)
    }

    private fun updateTimer(elapsed: Long, seconds: Int) {
        _uiState.update {
            it.copy(
                remainingSeconds = (((seconds * 1000L - elapsed) + 999) / 1000L).toInt(),
                progressFraction = (elapsed.toFloat() / (seconds * 1000L)).coerceIn(0f, 1f),
                qualityWarning = qualityWarning(),
            )
        }
    }

    /** 距离与人脸可见性由界面的红/蓝距离横幅负责，这里只给其他质量提示（低照度仅作提示）。 */
    private fun qualityWarning(): String? {
        val s = _uiState.value
        val poseHint = headPoseDirectionHint(s.headYawDeg, s.headPitchDeg, s.headRollDeg, pitchLimitDeg = HEAD_LIMIT_DEG, yawLimitDeg = HEAD_LIMIT_DEG)
        return when {
            poseHint != null -> poseHint
            headTurned -> "请把头摆正"
            (s.lux ?: 100f) < DistanceGuide.LOW_LUX -> DistanceGuide.LIGHT_HINT
            else -> null
        }
    }

    private var gateLostSinceMs = 0L
    private var resumeRequested = false
    private var backgroundPaused = false

    /**
     * 异常持续片刻才暂停：看不到双眼 1 秒、或距离超出 35±5 cm 达 1.5 秒，
     * 避免眨眼瞬间关键点丢失或距离轻微抖动就打断。返回给用户看的原因。
     */
    private fun anomalyPersisted(): String? {
        val now = platform.nowMs()
        val off = lastDistanceCm - DryEyeProtocol.TARGET_DISTANCE_CM
        val reason = when {
            !eyesVisible -> "没有检测到双眼，请正对屏幕"
            off < -DryEyeProtocol.DISTANCE_TOLERANCE_CM -> "太近了，请拿远到${DryEyeProtocol.TARGET_DISTANCE_CM.toInt()}cm"
            off > DryEyeProtocol.DISTANCE_TOLERANCE_CM -> "太远了，请拿近到${DryEyeProtocol.TARGET_DISTANCE_CM.toInt()}cm"
            else -> null
        }
        if (reason == null) { gateLostSinceMs = 0L; return null }
        if (gateLostSinceMs == 0L) gateLostSinceMs = now
        val limit = if (!eyesVisible) EYES_GRACE_MS else DISTANCE_GRACE_MS
        return reason.takeIf { now - gateLostSinceMs > limit }
    }

    /** 暂停：收起当前视标（本题不计），计时冻结，弹窗说明原因。 */
    private fun pause(reason: String) {
        pendingAnswer?.cancel()
        resumeRequested = false
        platform.feedback(ScreeningFeedbackCue.WARNING)
        _uiState.update { it.copy(paused = true, pauseReason = reason, trialVisible = false) }
    }

    /** 弹窗里点「继续」：恢复正常（双眼可见且在 35±5 cm）才接受，接着计时与作答。 */
    fun resumeFromPause() {
        val s = _uiState.value
        if (!s.paused || !s.gateReady) return
        resumeRequested = true
    }

    /** 流程协程取走「继续」请求并恢复界面状态。 */
    private fun takeResume(): Boolean {
        if (!resumeRequested || !_uiState.value.gateReady) return false
        resumeRequested = false
        backgroundPaused = false
        gateLostSinceMs = 0L
        platform.feedback(ScreeningFeedbackCue.RECOVER)
        _uiState.update { it.copy(paused = false, pauseReason = null) }
        recordContextEvent("MEASUREMENT_RESUMED", _uiState.value.phase)
        return true
    }

    // endregion

    /** 分析线程回调：只写 字段；准备阶段按「翻转立即、否则 500ms 节流」刷新门禁状态。 */
    private fun handleFrame(frame: FaceLandmarkFrame) {
        if (helpSession.paused) return
        processedFrames += 1
        if (processedFrames % 15 == 0) {
            _uiState.update { it.copy(processedFrameCount = processedFrames, receivedFrameCount = receivedFrames, droppedFrameCount = droppedFrames) }
        }
        lastFrameMs = platform.nowMs()
        val face = frame.faces.firstOrNull()
        val eyesDetected = face != null && face.leftEye != null && face.rightEye != null
        var distanceCm = 0f
        val frameMs = frame.analysisElapsedRealtimeMs ?: lastFrameMs
        val collecting = formalStartMs > 0L && frameMs >= formalStartMs &&
            !_uiState.value.paused && _uiState.value.phase != DryEyePhase.OpenCue
        if (collecting && formalFrameTimes.size < MAX_TRACE_FRAMES) formalFrameTimes += frameMs
        val geometry = platform.cameraGeometry(frame.sourceWidth, frame.sourceHeight)
        val blinking = distanceBlinkGate.blinking(frameMs, face, cover = false)
        if (eyesDetected) {
            blinkDetector.update(BlinkDetector.averageEar(face.leftEye, face.rightEye), frameMs)
            val diameters = if (blinking) emptyList() else DepthFromIris.diametersPx(face.leftEye, face.rightEye)
            if (diameters.size == 2) {
                distanceCm = geometry.distanceCm(diameters.average().toFloat())
            }
        } else {
            blinkDetector.interrupt()
        }
        val pose = face?.headPose
        headTurned = pose != null && (abs(pose.yawDeg) > HEAD_LIMIT_DEG || abs(pose.pitchDeg) > HEAD_LIMIT_DEG)
        eyesVisible = eyesDetected
        // 与老视、眼位相同的三帧中位数，抑制虹膜关键点逐帧跳动造成的距离抖动
        val now0 = platform.nowMs()
        if (distanceCm > 0f) distanceTracker.add(now0, distanceCm)
        distanceCm = when {
            !eyesDetected -> 0f
            blinking -> distanceTracker.heldDistance(now0) ?: 0f
            else -> distanceTracker.estimate(now0)?.distanceCm ?: distanceCm
        }
        lastDistanceCm = distanceCm
        if (collecting && earTrace.size < MAX_TRACE_FRAMES) {
            earTrace += floatArrayOf((frameMs - formalStartMs) / 1000f,
                face?.leftEye?.let { BlinkDetector.ear(it.earPoints) } ?: Float.NaN,
                face?.rightEye?.let { BlinkDetector.ear(it.earPoints) } ?: Float.NaN, distanceCm)
        }

        val gate = eyesDetected && abs(distanceCm - DryEyeProtocol.TARGET_DISTANCE_CM) <= DryEyeProtocol.DISTANCE_TOLERANCE_CM
        val now = platform.nowMs()
        val s = _uiState.value
        // 容差内距离浮动时视标随实测距离实时缩放，保持视角不变；超出容差由暂停弹窗提醒
        if (gate && s.trialVisible && !s.paused && s.optotypePx > 0f) {
            val size = OptotypeGeometry.calculate(platform.display, s.level, distanceCm).sizePx
            if (size > 0f && abs(size - s.optotypePx) / s.optotypePx > RESIZE_STEP) _uiState.update { it.copy(optotypePx = size) }
        }
        val flipped = gate != s.gateReady || eyesDetected != s.faceDetected
        val center = face?.faceBox?.let { ((it.left + it.right) / 2f) to ((it.top + it.bottom) / 2f) }
        val normCx = center?.first?.takeIf { frame.sourceWidth > 0 }?.let { (it / frame.sourceWidth).coerceIn(0f, 1f) }
        val normCy = center?.second?.takeIf { frame.sourceHeight > 0 }?.let { (it / frame.sourceHeight).coerceIn(0f, 1f) }
        if (flipped || now - lastGateUpdateMs >= DistanceGuide.REFRESH_MS) {
            lastGateUpdateMs = now
            _uiState.update {
                it.copy(
                    faceDetected = eyesDetected,
                    distanceCm = distanceCm,
                    guideReferenceWidth = DistanceGuide.referenceWidth(geometry),
                    gateReady = gate,
                    headTurned = headTurned,
                    faceCenterX = normCx,
                    faceCenterY = normCy,
                    headYawDeg = pose?.yawDeg,
                    headPitchDeg = pose?.pitchDeg,
                    headRollDeg = pose?.rollDeg,
                )
            }
        }
    }

    private fun save(session: DryEyeSession, report: DryEyeReport) {
        val snapshot = _uiState.value
        val fields = snapshot.fields
        val savedReport = ResultReports.dryEye(snapshot)?.toRecordObject()
        val trace = earTrace.toList()
        recordScope.launch(recordDispatcher) {
            runCatching {
                val data = RecordObject().apply {
                    put("protocolVersion", DryEyeProtocol.VERSION)
                    put("targetDistanceCm", DryEyeProtocol.TARGET_DISTANCE_CM)
                    put("distanceToleranceCm", DryEyeProtocol.DISTANCE_TOLERANCE_CM)
                    put("trialTimeoutMs", DryEyeProtocol.TRIAL_TIMEOUT_MS)
                    put("interTrialMs", DryEyeProtocol.INTER_TRIAL_MS)
                    put("practiceSeconds", DryEyeProtocol.PRACTICE_SECONDS)
                    put("kind", "DRY_EYE")
                    put("sessionId", snapshot.sessionId)
                    put("sessionStartedAtMs", snapshot.sessionStartedAtMs)
                    put("contextEvent", snapshot.contextEvent ?: RecordObject.NULL)
                    put("receivedFrameCount", receivedFrames)
                    put("processedFrameCount", processedFrames)
                    put("droppedFrameCount", droppedFrames)
                    put("assessmentVersion", DryEyeAssessment.VERSION)
                    savedReport?.let { put("report", it) }
                    put("platform", platform.platformName)
                    put("displaySizeSource", platform.displaySizeSource)
                    put("distanceSource", platform.distanceSource)
                    put("displayXdpi", platform.display.xdpi)
                    put("displayWidthPx", platform.display.widthPixels)
                    put("displayHeightPx", platform.display.heightPixels)
                    put("profile", RecordObject(fields))
                    snapshot.subject?.let { put("subject", it.toRecordObject()) }
                    put("profileSkipped", snapshot.profileSkipped)
                    put("naturalSeconds", session.naturalSeconds)
                    put("openCueMs", DryEyeProtocol.OPEN_CUE_MS)
                    put("afterRest", session.afterRest)
                    put("completed", session.completed)
                    put("baselineDecimal", session.baselineLevel.toDouble())
                    put("ambientLux", snapshot.lux?.toDouble() ?: RecordObject.NULL)
                    put("screenBrightness", "测试期间窗口亮度设为最高")
                    put("riskLevel", report.riskLevel.name)
                    put("valid", report.valid)
                    put("validityReasons", RecordArray(report.validityReasons))
                    put("distanceSamples", RecordArray(session.distanceSamplesCm.map { it.toDouble() }))
                    put("optotypeScaling", "容差内视标随实测距离实时缩放，保持视角不变；optotypePx 为出题时的尺寸")
                    put("pauseCount", session.pauses.size)
                    put("pausedSeconds", session.pauses.sumOf { it.second.toDouble() })
                    put("pauses", RecordArray(session.pauses.map { (at, sec) -> RecordArray(listOf(at.toDouble(), sec.toDouble())) }))
                    put("abnormal", RecordArray(report.abnormal))
                    put("evidence", report.evidence.toRecordArray())
                    put("analysisFps", report.analysisFps ?: RecordObject.NULL)
                    // 逐帧 [秒, 左眼 EAR, 右眼 EAR, 距离 cm]：可离线复算眨眼与数据质量
                    put("earTrace", RecordArray(trace.map { f -> RecordArray(f.map { v -> v.toDouble() }) }))
                    put("features", RecordObject().apply {
                        report.features.forEach { (k, v) -> put(k, v?.takeIf(Double::isFinite) ?: RecordObject.NULL) }
                    })
                    put("blinksSec", RecordArray(session.blinks.map { it.toDouble() }))
                    put("trials", RecordArray().apply {
                        session.trials.forEach { t -> put(RecordObject().apply {
                            put("stage", t.stage.name); put("onsetSec", t.onsetSec.toDouble())
                            put("decimal", t.level.toDouble()); put("direction", t.direction)
                            put("answer", t.answer ?: RecordObject.NULL); put("correct", t.correct)
                            put("rtMs", t.rtMs ?: RecordObject.NULL); put("distanceCm", t.distanceCm.toDouble())
                            put("optotypePx", t.optotypePx.toDouble()); put("byVoice", t.byVoice); put("byGesture", t.byGesture)
                            put("presentDelayMs", t.presentDelayMs ?: RecordObject.NULL)
                        }) }
                    })
                }
                val name = "dryeye_${platform.epochMs()}.json"
                val json = data.toString()
                if (_uiState.value.report === snapshot.report) lastRecordJson = json
                platform.saveRecord(name, json)
                name
            }.onSuccess { name ->
                _uiState.update { if (it.report === snapshot.report) it.copy(savedFile = name) else it }
                recordContextEvent("RECORD_SAVED", DryEyePhase.Result, "COMPLETED")
                sessionContext.clear()
            }.onFailure { error ->
                _uiState.update { if (it.report === snapshot.report) it.copy(saveError = saveFailureText(error)) else it }
                recordContextEvent("RECORD_SAVE_FAILED", DryEyePhase.Result, "SAVE_FAILED", error.message)
            }
        }
    }

    companion object {
        /** 门禁距离（cm）：35±5 cm 才能开始。 */
        const val TARGET_DISTANCE_CM = DryEyeProtocol.TARGET_DISTANCE_CM
        private const val EYES_GRACE_MS = 1_000L
        private const val DISTANCE_GRACE_MS = DistanceGuide.GRACE_MS
        /** 视标尺寸变化超过这个比例才刷新，避免随距离抖动频繁重画 */
        private const val RESIZE_STEP = 0.02f
        private const val HEAD_LIMIT_DEG = 18f
        /** 逐帧轨迹上限（约 4 分钟 × 60 fps），防止异常情况下内存无限增长。 */
        private const val MAX_TRACE_FRAMES = 15_000

        /** 逐秒帧数的中位数：比「总帧数 / 时长」更不受个别卡顿影响。 */
        internal fun medianFps(times: List<Long>): Double? {
            if (times.size < 10) return null
            val first = times.first()
            val buckets = times.groupingBy { (it - first) / 1000L }.eachCount()
            val last = buckets.keys.max()
            val counts = (0 until last).map { (buckets[it] ?: 0).toDouble() } // 最后一秒不完整，不计
            return ScreeningAssessmentModel.median(counts.ifEmpty { listOf(times.size.toDouble()) })
        }
    }
}
