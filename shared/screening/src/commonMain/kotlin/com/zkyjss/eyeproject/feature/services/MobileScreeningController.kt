package com.zkyjss.eyeproject.feature.services

import com.zkyjss.eyeproject.core.camera.GrayImage
import com.zkyjss.eyeproject.core.camera.LandmarkGeometry
import com.zkyjss.eyeproject.core.model.FaceLandmarkFrame
import com.zkyjss.eyeproject.core.model.FaceMetrics
import com.zkyjss.eyeproject.strabismuslab.EyeNetworks
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

/**
 * 苹果相机每帧给出的内参焦距随对焦、防抖有千分之几的抖动；只有超过 2% 的自然变化（如换镜头）
 * 才视为新的相机标定。否则每帧都会清空测距窗口，近视力题永远凑不够稳定样本而拒收作答。
 */
internal fun focalChanged(current: Float, next: Float): Boolean =
    next.isFinite() && next > 0f && (current <= 0f || kotlin.math.abs(next - current) / current > 0.02f)

/** 苹果界面通过轻量快照与事件连接共用引擎；不在界面中复制流程与分级规则。 */
class MobileScreeningController(
    private val systemEvent: (String) -> Unit,
    private val recordSaved: (String, String) -> Unit,
    private val checkpointSaved: (String, String) -> Unit = { _, _ -> },
    private val checkpointCleared: (String) -> Unit = {},
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var networks: EyeNetworks? = null
    fun setEyeNetworks(value: EyeNetworks?) { networks = value }
    private var diagnosticObserver: ((String) -> Unit)? = null
    fun setDiagnosticObserver(observer: ((String) -> Unit)?) { diagnosticObserver = observer }
    private var display = DisplayGeometry(0,0,0f,0f)
    private var focalPx = 0f
    private var currentDistanceScale = 1f
    private var cameraVersion = 0L
    private var cameraFrame: ((FaceLandmarkFrame) -> Unit)? = null
    private var cameraError: ((Throwable) -> Unit)? = null
    private var kind = "DRY_EYE"
    private var closed = false
    private var captureStartedMs = 0L
    private var lastCameraFaceMs = 0L
    private var observedFps = 0f
    private val feedbackSession = ScreeningFeedbackSession()
    private val platform = object : ScreeningPlatform {
        override fun eyeNetworks() = networks
        override val display get() = this@MobileScreeningController.display
        override val platformName = "iOS"
        override val displaySizeSource = "USER_RULER_SCREEN_CALIBRATION"
        override fun nowMs() = SharedClock.nowMs()
        override fun epochMs() = SharedClock.epochMs()
        override val distanceSource get() = if (currentDistanceScale != 1f) "RULER_CALIBRATED_FRONT_CAMERA_IRIS"
            else super.distanceSource
        override fun cameraGeometry(width: Int,height: Int) =
            CameraGeometry(width, height, focalPx, cameraVersion, currentDistanceScale)
        override fun startCamera(onFrame: (FaceLandmarkFrame) -> Unit,onError: (Throwable) -> Unit) {
            focalPx = 0f
            captureStartedMs = nowMs(); lastCameraFaceMs = 0L; observedFps = 0f
            cameraFrame = onFrame; cameraError = onError; systemEvent("camera:start")
        }
        override fun stopCamera() { cameraFrame = null; cameraError = null; systemEvent("camera:stop") }
        override fun setExposureLocked(locked: Boolean) { systemEvent(if (locked) "camera:lockExposure" else "camera:unlockExposure") }
        override fun feedback(cue: ScreeningFeedbackCue) = feedbackSession.offer(cue)
        override fun startLight(onLux: (Float) -> Unit) = false
        override suspend fun saveRecord(name: String,json: String) { recordSaved(name,json) }
        override suspend fun saveCheckpoint(sessionId: String, json: String) { checkpointSaved(sessionId, json) }
        override suspend fun clearCheckpoint(sessionId: String) { checkpointCleared(sessionId) }
        override fun diagnosticEvent(json: String) { diagnosticObserver?.invoke(json) }
        override suspend fun compareHistory(state: ScreeningState,assessment: ScreeningAssessment) = emptyList<String>()
    }
    private var screening = ScreeningEngine(platform,scope)
    private var dry = DryEyeEngine(platform,scope, theaterMode = false)
    private var color = ColorVisionEngine(platform,scope)

    fun configureDisplay(widthPixels: Int,heightPixels: Int,pixelsPerMm: Float) {
        require(widthPixels > 0 && heightPixels > 0 && pixelsPerMm.isFinite() && pixelsPerMm > 0)
        display = DisplayGeometry(widthPixels,heightPixels,pixelsPerMm * 25.4f,pixelsPerMm * 25.4f)
    }
    fun selectTest(name: String) {
        require(name in listOf("DRY_EYE","PRESBYOPIA","STRABISMUS","COLOR_VISION"))
        dry.close(); screening.close()
        dry = DryEyeEngine(platform,scope, theaterMode = false); screening = ScreeningEngine(platform,scope); color = ColorVisionEngine(platform,scope)
        kind = name
        if (kind == "PRESBYOPIA" || kind == "STRABISMUS") screening.configure(ScreeningKind.valueOf(kind))
    }

    /**
     * 选定被测者（[profileJson] 为 [SubjectProfiles.toJson] 数组中的一个对象），带入其资料。
     * 有测前快问的测试（老视的戴镜问卷、干眼、眼位）答完调用 [confirmCheck]；其余直接进入准备页。返回是否已进入准备页。
     */
    fun useSubject(profileJson: String): Boolean {
        val profile = SubjectProfiles.fromJson("[$profileJson]").firstOrNull() ?: return false
        when (kind) {
            "DRY_EYE" -> dry.useSubject(profile)
            "COLOR_VISION" -> color.useSubject(profile)
            else -> screening.useSubject(profile)
        }
        return false // 选定成员不自动离开选择页
    }

    /** 当前测试的测前快问（应显示的题目，JSON）；为空数组表示没有这一步。[answersJson] 为已选答案。 */
    fun checkQuestionsJson(answersJson: String): String = PreTestCheck.questionsJson(kind, answersJson)

    fun checkWelcome(): String = PreTestCheck.welcome(kind)
    fun chooseCheck(answersJson: String, key: String, option: String): String =
        RecordObject(PreTestCheck.choose(kind, PreTestCheck.decode(answersJson), key, option)).toString()

    fun confirmGuestCheck(answersJson: String): Boolean = kind == "DRY_EYE" &&
        dry.confirmGuestCheck(PreTestCheck.decode(answersJson)) && proceedFromProfile()

    fun checkNeeded(): Boolean = PreTestCheck.needed(kind)

    fun checkComplete(answersJson: String): Boolean = PreTestCheck.completeJson(kind, answersJson)

    /** 测前快问的预填答案（老视换镜重测时只保留看远清晰度），JSON 对象。 */
    fun checkInitialJson(): String =
        if (kind == "PRESBYOPIA") RecordObject(PreTestCheck.clean(kind, screening.state.value.fields)).toString() else "{}"

    /** 测前快问答完：答案写入本次记录并进入准备页。干眼支持访客模式直接填问卷进入。 */
    fun confirmCheck(answersJson: String): Boolean {
        val answers = PreTestCheck.decode(answersJson)
        val ok = if (kind == "DRY_EYE") {
            if (dry.uiState.value.subject != null) dry.confirmCheck(answers) else dry.confirmGuestCheck(answers)
        } else {
            screening.confirmCheck(answers)
        }
        return ok && proceedFromProfile()
    }

    /** 这位成员做当前测试还缺的资料项（JSON 字符串数组）；为空可以开始。 */
    fun missingJson(profileJson: String): String {
        val profile = SubjectProfiles.fromJson("[$profileJson]").firstOrNull() ?: return RecordArray(listOf("资料无法读取")).toString()
        return RecordArray(SubjectProfiles.missing(kind, profile, platform.epochMs())).toString()
    }

    /** 离开选人页进入准备页并启动相机；老视没答完戴镜问卷或资料不全时返回 false。 */
    fun proceedFromProfile(): Boolean {
        if (kind == "COLOR_VISION") { color.continueProfile(); return color.uiState.value.phase == ColorVisionPhase.Setup }
        if (display.xdpi <= 0) return false
        if (kind == "DRY_EYE") {
            if (dry.uiState.value.phase != DryEyePhase.Setup) return false
            dry.startMonitoring(); return true
        }
        if (screening.state.value.step == ScreeningStep.PROFILE) screening.nextFromProfile()
        if (screening.state.value.step != ScreeningStep.ENVIRONMENT) return false
        screening.startCamera()
        return true
    }
    fun action(name: String) {
        when(name) {
            "continueProfile" -> proceedFromProfile()
            "begin" -> if (kind == "DRY_EYE") dry.startTest() else screening.begin()
            "practice" -> dry.confirmPracticeGuide()
            "formal" -> dry.confirmFormalGuide()
            "confirmOpenCue" -> dry.confirmOpenCue()
            "guide" -> screening.confirmGuide()
            "glassesConfirmed" -> screening.confirmGlasses()
            "skipFlipper" -> screening.skipFlipper()
            "skipCurve67" -> screening.skipCurrentCurveDistance()
            "resumeBackground" -> if (kind == "DRY_EYE") { dry.startMonitoring(); dry.resumeFromPause() } else screening.resumeFromBackground()
            "otherGlasses" -> screening.retestWithOtherGlasses()
            "eyeReady" -> screening.readyForNearEye()
            "pushStart" -> screening.startPushTrial()
            "blur" -> screening.markPushBlur()
            "skipPushUp" -> screening.skipPushUp()
            "retryNearQuestion" -> screening.retryNearQuestion()
            "advanceAfterDisplayLimit" -> screening.advanceAfterDisplayLimit()
            "cover" -> screening.markCover()
            "retryCover" -> screening.retryCoverDetection()
            "restartStableStage" -> screening.restartStableStage()
            "farStart" -> screening.startFarCountdown()
            "extended" -> if (kind == "DRY_EYE" && dry.uiState.value.canExtend) {
                dry.startMonitoring()
                dry.startExtended()
            }
            "rest" -> if (kind == "DRY_EYE" && dry.uiState.value.canRestRetest) {
                dry.startMonitoring()
                dry.startRestRetest()
            }
            "distanceCalibrated" -> {
                // 尺量确认后即使倍率只变了 1% 也要采用新标定，并排除相机队列里已拍好的旧帧。
                captureStartedMs = platform.nowMs() + 1L
                focalPx = 0f
                cameraVersion++
                if (kind == "DRY_EYE") dry.resetDistance() else screening.resetDistance()
            }
            "resume" -> dry.resumeFromPause()
            "restart" -> when (kind) { "DRY_EYE" -> { dry.restartAll(); dry.startMonitoring() }; "COLOR_VISION" -> color.restart(); else -> screening.restart() }
            "colorStart" -> color.start()
            "skipProfile" -> if (kind == "COLOR_VISION") color.skipProfile() else if (display.xdpi > 0) {
                if (kind == "DRY_EYE") { dry.skipProfile(); dry.startMonitoring() } else { screening.skipProfile(); screening.startCamera() }
            }
            "retryCamera" -> if (kind == "DRY_EYE") { dry.stopMonitoring(); dry.startMonitoring() } else screening.retryCamera()
        }
    }
    fun resetGestureAnswers() {
        if (kind == "DRY_EYE") dry.resetGestureAnswers() else screening.resetGestureAnswers()
    }

    fun gestureSample(direction: Int, capturedAt: Long) {
        val now = platform.nowMs()
        if (kind == "DRY_EYE") dry.gestureSample(direction, capturedAt, now)
        else screening.gestureSample(direction, capturedAt, now)
    }

    fun answer(direction: Int,byVoice: Boolean) {
        if (kind == "DRY_EYE") dry.answer(direction,byVoice) else screening.answer(direction,byVoice)
    }
    /**
     * 语音作答。[echoOf] 为正在（或刚刚）播报的文本：提示语里也出现的指令视为回声，不作答。
     * 返回 1 已作答、0 没有指令、-1 回声（苹果端据此丢弃本次识别会话里已累积的文字）。
     */
    fun voiceAnswer(text: String, echoOf: String?): Int {
        val state = screening.state.value
        val moving = state.step == ScreeningStep.PUSH_UP && state.pushStage == PushStage.APPROACH
        if (moving && echoOf != null && VoiceCommandParser.mentions(echoOf, VoiceCommand.Blur) &&
            VoiceCommandParser.mentions(text, VoiceCommand.Blur)) return -1
        val parsed = if (moving) VoiceCommandParser.parsePush(text) else VoiceCommandParser.parse(text)
        if (parsed != null && echoOf != null && VoiceCommandParser.mentions(echoOf, parsed)) return -1
        when(val command = parsed) {
            is VoiceCommand.Direction -> answer(command.direction,true)
            VoiceCommand.Unsure -> answer(-1,true)
            VoiceCommand.Blur -> if (moving && state.pushDistanceReady) action("blur") else return 0
            VoiceCommand.Ready -> {
                val s = screening.state.value
                if (s.step == ScreeningStep.PUSH_UP) action("pushStart")
                else if (s.nearAwaitingEyeReady) action("eyeReady")
            }
            null -> return 0
        }
        return 1
    }
    // region 色觉自测

    /** 选了一个选项（数字或「看不出」）。 */
    fun colorAnswer(option: String) = color.answer(option)

    /** 苹果端画出这张图后回报，反应时从这里算起。 */
    fun colorPlateShown() = color.markPlateShown(platform.nowMs())

    /** 一张图的色点：扁平数组 [x, y, r, argb, …]（图半径 1）。每张图只取一次，界面缓存。 */
    fun colorPlateDotsJson(plateId: String): String =
        ColorVisionProtocol.plates.firstOrNull { it.id == plateId }?.let { plate ->
            RecordArray(plate.dots.flatMap { listOf(it.x.toDouble(), it.y.toDouble(), it.r.toDouble(), it.argb.toLong().and(0xFFFFFFFFL).toDouble()) })
        }?.toString() ?: "[]"

    // endregion

    fun markPresented(trialId: Int) {
        if (kind == "DRY_EYE") dry.markTrialPresented(trialId,platform.nowMs()) else screening.markTrialPresented(trialId,platform.nowMs())
    }
    fun reflectionChip(): Int = screening.reflectionChip()
    fun reflectionLightOn(chip: Int): Boolean = screening.reflectionLightOn(chip)
    fun reportReflectionLight(chip: Int) = screening.reportReflectionLight(chip)
    fun symmetricChip(): Int = screening.symmetricChip()
    fun symmetricSlot(chip: Int): Int = screening.symmetricSlot(chip)
    fun symmetricReticleDirection(): Int = screening.symmetricReticleCue().first
    fun symmetricReticleRed(): Boolean = screening.symmetricReticleCue().second
    fun symmetricProgress(): Float = screening.symmetricProgress()
    fun reportSymmetricLight(chip: Int, slot: Int) = screening.reportSymmetricLight(chip, slot)
    fun feedbackJson(enabled: Boolean): String {
        val frame = when (kind) {
            "DRY_EYE" -> screeningFeedbackFrame(dry.uiState.value)
            "COLOR_VISION" -> color.uiState.value.let { c -> ScreeningFeedbackFrame("${c.phase}:${c.plateIndex}",
                taskActive = c.phase == ColorVisionPhase.Demo || c.phase == ColorVisionPhase.Plates, complete = c.phase == ColorVisionPhase.Result) }
            else -> screeningFeedbackFrame(screening.state.value, screening.coverRemainingMs())
        }
        val events = feedbackSession.poll(frame, platform.nowMs(), enabled && !closed)
        return RecordArray(events.map { cue -> RecordObject().apply {
            put("name", cue.name); put("sound", cue.sound); put("microphonePauseMs", cue.microphonePauseMs)
        } }).toString()
    }
    /** 送给 TTS 的口语化文本与距离提醒短句，与安卓共用同一套读法。 */
    fun speechText(text: String) = screeningSpeechText(text)
    fun distancePrompt(zone: Int, count: Int): String? = SpokenPrompts.distance(zone, count)
    val distanceOkPrompt: String get() = SpokenPrompts.DISTANCE_OK
    fun pursuitTargetNow(): GazePoint = screening.pursuitTargetAt(platform.nowMs())
    fun reportTarget(xPx: Float,yPx: Float) = screening.reportGazeTarget(xPx,yPx)
    fun reportPursuitCapacity(xDeg: Float,yDeg: Float) = screening.reportPursuitCapacity(xDeg,yDeg)
    /** 与安卓一致：问卷和结果页切后台不丢内容，只有进行中的任务回到准备页。 */
    fun setHelpPresented(presented: Boolean) {
        when (kind) {
            "DRY_EYE" -> dry.setHelpPresented(presented)
            "COLOR_VISION" -> color.setHelpPresented(presented)
            else -> screening.setHelpPresented(presented)
        }
    }

    fun interrupt() {
        if (kind == "COLOR_VISION") return
        if (kind == "DRY_EYE") {
            val phase = dry.uiState.value.phase
            if (phase in setOf(DryEyePhase.Practice, DryEyePhase.Natural, DryEyePhase.OpenCue, DryEyePhase.Open)) {
                dry.pauseForBackground()
            } else if (phase != DryEyePhase.Profile && phase != DryEyePhase.Result && phase != DryEyePhase.Setup) {
                dry.backToSetup()
            }
            dry.stopMonitoring()
        } else {
            screening.pauseForBackground()
        }
    }
    /** 回到前台后重新挂接相机；问卷阶段尚未需要相机。 */
    fun resume() {
        if (closed || kind == "COLOR_VISION") return
        if (kind == "DRY_EYE") {
            if (dry.uiState.value.phase != DryEyePhase.Profile && dry.uiState.value.phase != DryEyePhase.Result) dry.startMonitoring()
        } else {
            val s = screening.state.value
            if (s.step == ScreeningStep.ENVIRONMENT) screening.startCamera()
        }
    }
    fun close() { if (!closed) { closed = true; dry.close(); screening.close(); scope.cancel() } }
    /** 当前测试的完整记录 JSON（结果页导出用）。 */
    fun lastRecordJson(): String? = when (kind) { "DRY_EYE" -> dry.lastRecordJson; "COLOR_VISION" -> color.lastRecordJson; else -> null }
    fun cameraFailed(message: String) { cameraError?.invoke(IllegalStateException(message)) }
    fun cameraSample(points: FloatArray,matrix: FloatArray,image: GrayImage,focalLengthPx: Float,timeMs: Long,brightness: Float) =
        cameraFace(LandmarkGeometry.face(points,matrix,image),image.width,image.height,focalLengthPx,timeMs,brightness)

    /**
     * 已在相机线程算好关键点几何与光学测量的帧。苹果端在相机队列调用 [LandmarkGeometry.face]，
     * 主线程只做状态更新，避免逐帧图像计算拖慢界面与分析帧率。
     */
    fun cameraFace(face: FaceMetrics?, imageWidth: Int, imageHeight: Int, focalLengthPx: Float,
                   timeMs: Long, brightness: Float, sourceTimestampMs: Long = -1, exposureSec: Double = 0.0,
                   distanceScale: Float = 1f) {
        if (closed || cameraFrame == null || timeMs < captureStartedMs) return
        val scale = distanceScale.takeIf { it.isFinite() && it > 0f } ?: 1f
        if (focalChanged(focalPx, focalLengthPx) || scale != currentDistanceScale) {
            // 换倍率的首帧可能还没有内参。用 0 等待下一帧，NaN 会让后续焦距变化判断永远失败。
            focalPx = focalLengthPx.takeIf { it.isFinite() && it > 0f } ?: 0f
            currentDistanceScale = scale
            cameraVersion++
        }
        val delta = timeMs-lastCameraFaceMs
        if (lastCameraFaceMs>0 && delta in 1L..1_000L) {
            val current = 1_000f/delta
            observedFps = if (observedFps<=0f) current else observedFps*0.85f+current*0.15f
        } else observedFps = 0f
        lastCameraFaceMs = timeMs
        cameraFrame?.invoke(FaceLandmarkFrame(
            listOfNotNull(face), imageWidth, imageHeight, timeMs, 0, observedFps, brightness, timeMs,
            sourceTimestampMs = sourceTimestampMs.takeIf { it >= captureStartedMs && it > 0L },
            exposureSec = exposureSec.takeIf { it.isFinite() && it > 0.0 },
        ))
    }
    fun snapshotJson(): String {
        val result = RecordObject().apply { put("kind",kind) }
        if (kind == "COLOR_VISION") {
            val s = color.uiState.value
            result.apply {
                put("phase",s.phase.name); put("title","色觉自测"); put("subjectName",s.subject?.name)
                s.plate?.let { plate -> put("plateId",plate.id); put("options",RecordArray(plate.options)) }
                put("demo",s.phase == ColorVisionPhase.Demo); put("plateNumber",s.answers.size + 1); put("plateCount",s.plateCount)
                put("savedFile",s.savedFile); put("saveError",s.saveError)
                if (s.phase == ColorVisionPhase.Plates) {
                    val p = TestProgress(s.progress, (s.plateCount - s.answers.size) * 5)
                    put("overallProgress",p.fraction); put("remainingText",p.remainingText)
                }
                s.result?.let { put("report",it.toRecordObject()) }
            }
        } else if (kind == "DRY_EYE") {
            val s = dry.uiState.value
            result.apply {
                put("phase",s.phase.name); put("title","干眼自测"); put("instruction",s.instruction)
                put("subjectName",s.subject?.name)
                put("distanceCm",s.distanceCm); put("gateReady",s.gateReady); put("warning",s.error ?: s.qualityWarning)
                put("faceDetected",s.faceDetected)
                put("faceCenterX",s.faceCenterX); put("faceCenterY",s.faceCenterY)
                put("headYawDeg",s.headYawDeg); put("headPitchDeg",s.headPitchDeg); put("headRollDeg",s.headRollDeg)
                put("restTip",if (s.phase == DryEyePhase.Rest) DryEyeProtocol.restTipFor(s.remainingSeconds) else null)
                put("paused",s.paused); put("pauseReason",s.pauseReason)
                val distanceVisible = s.phase in setOf(DryEyePhase.Setup, DryEyePhase.PracticeGuide, DryEyePhase.OpenCue, DryEyePhase.FormalGuide, DryEyePhase.Countdown,
                    DryEyePhase.Practice, DryEyePhase.Natural, DryEyePhase.Open)
                put("distanceZone",spokenDistanceZone(s.distanceCm,s.faceDetected,
                    if (distanceVisible) DryEyeProtocol.TARGET_DISTANCE_CM to DryEyeProtocol.DISTANCE_TOLERANCE_CM else null))
                put("targetDistanceCm",if (distanceVisible) DryEyeProtocol.TARGET_DISTANCE_CM else null)
                put("distanceToleranceCm",if (distanceVisible) DryEyeProtocol.DISTANCE_TOLERANCE_CM else null)
                put("distanceInRange", distanceVisible && s.gateReady)
                put("guideReferenceWidth", s.guideReferenceWidth)
                put("distanceLabel", DistanceGuide.label(s.distanceCm))
                put("distancePosition", DistanceGuide.position(s.distanceCm, DryEyeProtocol.TARGET_DISTANCE_CM, DryEyeProtocol.DISTANCE_TOLERANCE_CM))
                put("secondsLeft",s.remainingSeconds); put("trialVisible",s.trialVisible); put("trialId",s.trialId)
                put("direction",s.direction); put("optotypePx",s.optotypePx); put("savedFile",s.savedFile); put("saveError",s.saveError)
                put("risk",s.report?.riskLevel?.name); put("findings",RecordArray(s.report?.indicators.orEmpty() + s.report?.abnormal.orEmpty()))
                put("advice",s.report?.advice)
                // 干眼视标限时作答，整个作答阶段持续收听，避免逐题启动识别的延迟。
                val directionTask = s.phase in setOf(DryEyePhase.Practice, DryEyePhase.Natural, DryEyePhase.Open)
                put("voiceActive",directionTask)
                put("gestureActive",directionTask && !s.paused)
                put("gestureDirection",s.gestureFeedback.direction)
                put("gestureProgress",s.gestureFeedback.progress.toDouble())
                put("gestureNeedsRelease",s.gestureFeedback.needsRelease)
                put("naturalSeconds",s.naturalSeconds); put("afterRest",s.afterRest); put("canExtend",s.canExtend); put("canRest",s.canRestRetest); put("progress",s.progressFraction)
                put("playWateringMusic", s.playWateringMusic)
                put("phase1BlinkCount", s.phase1BlinkCount)
                put("phase2BlinkCount", s.phase2BlinkCount)
                put("trialCount", s.trialCount)
                put("correctCount", s.correctCount)
                put("wrongCount", s.wrongCount)
                put("lastAnswerCorrect", s.lastAnswerCorrect)
                dryEyeProgress(s).let { p -> put("overallProgress",p?.fraction); put("remainingText",p?.remainingText) }
                ResultReports.dryEye(s)?.let { put("report",it.toRecordObject()) }
            }
        } else {
            val s = screening.state.value
            result.apply {
                put("phase",s.step.name); put("title",if (s.kind == ScreeningKind.PRESBYOPIA) "老视自测" else "眼位自测")
                put("gestureActive",s.kind == ScreeningKind.PRESBYOPIA && !s.guidePending && s.step.acceptsGestureDirection() &&
                    !s.nearAwaitingEyeReady && !s.stabilityInterrupted)
                put("gestureDirection",s.gestureFeedback.direction)
                put("gestureProgress",s.gestureFeedback.progress.toDouble())
                put("gestureNeedsRelease",s.gestureFeedback.needsRelease)
                put("instruction",s.instruction); put("stepTitle",stepTitle(s.step)); put("guidePending",s.guidePending)
                put("subjectName",s.subject?.name); put("subjectId",s.subject?.id); put("mode",s.mode)
                put("voiceCue", screeningVoiceCue(s))
                put("pushAlignmentHint", s.pushAlignmentHint)
                put("guideText",screeningGuideText(s)); put("glassesCheck",s.glassesCheckPending)
                PresbyopiaIntake.glassesCheck(s.fields).let { put("glassesTitle",it.title); put("glassesButton",it.button) }
                put("flipperCheck",s.flipperCheck); put("pushEye",s.visionEye.label); put("pushDone",s.nearPoints.count { it.eye == s.visionEye })
                put("stabilityInterrupted",s.stabilityInterrupted); put("stabilityReason",s.stabilityReason); put("stabilityReady",s.stabilityReady)
                put("cameraSourceWidth",s.cameraSourceWidth); put("cameraSourceHeight",s.cameraSourceHeight); put("analysisFps",s.analysisFps)
                put("distanceCm",s.distanceCm); put("faceDetected",s.faceDetected); put("warning",s.gazeWarning ?: s.warning ?: screeningGuidance(s)?.takeUnless { it == "保持稳定" || it.startsWith("请移动到") })
                put("faceCenterX",s.faceCenterX); put("faceCenterY",s.faceCenterY)
                put("headYawDeg",s.headPose?.yawDeg); put("headPitchDeg",s.headPose?.pitchDeg); put("headRollDeg",s.headPose?.rollDeg)
                put("leftEyeVisible",s.leftEyeVisible); put("rightEyeVisible",s.rightEyeVisible)
                put("pausedForBackground",s.pausedForBackground)
                put("canSkipCurve67",s.step == ScreeningStep.DISTANCE_CURVE && !s.resolutionAdvancePending && PresbyopiaProtocol.CURVE_DISTANCES.getOrNull(s.curveIndex)?.let { it >= 60f } == true)
                val monocularEye = if (s.step == ScreeningStep.NEAR_VISION && s.visionEye != VisionEye.BOTH) s.visionEye else null
                put("monocularEye",monocularEye?.name)
                put("secondsLeft",s.secondsLeft); put("trialVisible",s.trialVisible); put("trialId",s.trialId)
                val target = distanceGuideTarget(s)
                val minimumOnly = s.step == ScreeningStep.PUSH_UP
                put("minimumOnly", minimumOnly)
                put("guideReferenceWidth", s.guideReferenceWidth)
                put("distanceLabel", DistanceGuide.label(s.distanceCm))
                put("distancePosition", target?.let { DistanceGuide.position(s.distanceCm, it.first, it.second, minimumOnly) })
                put("targetDistanceCm", target?.first)
                if (s.kind == ScreeningKind.STRABISMUS) {
                    put("alignmentCountdown", s.alignmentCountdown)
                    put("alignmentDistanceRequired", s.alignmentDistanceRequired)
                    put("alignmentDistanceReady", s.alignmentDistanceReady)
                    put("alignmentDistanceCue", s.alignmentDistanceCue())
                }
                put("distanceMoveToCm",s.distanceMoveToCm)
                // 移动到新目标距离途中由主提示播报「请移动到 xx 厘米处」，不播报太近 / 太远
                val muteDistance = minimumOnly || (s.guidePending && !s.alignmentDistanceRequired) || s.pausedForBackground ||
                    (s.kind != ScreeningKind.STRABISMUS && (s.gazeWarning != null || s.warning != null)) || s.distanceMoveToCm != null
                val visible = s.faceDetected || (!s.guidePending &&
                    s.step in setOf(ScreeningStep.NEAR_VISION, ScreeningStep.COVER, ScreeningStep.PUSH_UP) && s.distanceCm > 0f)
                put("distanceZone", if (muteDistance) null else spokenDistanceZone(s.distanceCm, visible, target,
                    monocularEye, extraToleranceCm = DistanceGuide.REMINDER_MARGIN_CM))
                put("distanceToleranceCm", target?.second)
                put("distanceInRange", visible && target != null && s.distanceMoveToCm == null &&
                    (if (minimumOnly) s.distanceCm >= target.first else kotlin.math.abs(s.distanceCm - target.first) <= target.second))
                put("direction",s.direction); put("optotypePx",s.trialOptotypePx); put("eye",s.visionEye.name)
                put("nearAwaitingEyeReady",s.nearAwaitingEyeReady); put("pushStage",s.pushStage.name)
                put("presbyopiaCoverReady", s.presbyopiaCoverReady)
                put("presbyopiaCoverHint", when {
                    s.guidePending -> null
                    s.step == ScreeningStep.NEAR_VISION && (s.nearAwaitingEyeReady || !s.presbyopiaCoverReady || s.nearRetryRequired) -> s.coverPreparationCue()
                    s.step == ScreeningStep.PUSH_UP && s.pushStage == PushStage.READY -> s.coverPreparationCue()
                    else -> s.presbyopiaCoverHint
                })
                put("nearRetryRequired", s.nearRetryRequired)
                put("resolutionAdvancePending", s.resolutionAdvancePending)
                put("resolutionLimitMessage", s.nearStopReason)
                put("visionRound", if (s.step == ScreeningStep.DISTANCE_CURVE) s.curveIndex + 1 else s.visionEye.ordinal + 1)
                put("visionQuestion", s.trialIndex + 1)
                put("pushDistanceReady", s.pushDistanceReady)
                put("pushDistanceRetry", s.pushDistanceRetry)
                put("pushRepeats", PresbyopiaProtocol.PUSH_REPEATS)
                put("pushSpeedCmPerSec", s.pushSpeedCmPerSec?.toDouble())
                put("pushStartCm", s.pushStartCm?.toDouble())
                put("correctCount", s.answers.count { it.correct })
                put("wrongCount", s.answers.count { !it.correct })
                put("lastAnswerCorrect", s.answers.lastOrNull()?.correct)
                put("targetX",s.targetX); put("targetY",s.targetY); put("savedFile",s.savedFile); put("saveError",s.saveError)
                put("targetDiameterMm",StrabismusProtocol.targetDiameterMm(s.fields["年龄"]?.toIntOrNull()))
                put("farTargetM",StrabismusProtocol.FAR_TARGET_M); put("farWaiting",s.farWaiting)
                put("coverSelf",usesSelfCover(s.fields)); put("coverHolding",s.coverHolding)
                put("coverRetryAvailable",s.coverRetryAvailable)
                put("coverDone",s.coverMarks.size); put("coverNext",StrabismusProtocol.COVER_SEQUENCE.getOrNull(s.coverMarks.size)?.label)
                put("coverRemainingMs",screening.coverRemainingMs())
                StrabismusProtocol.COVER_SEQUENCE.getOrNull(s.coverMarks.size - 1)?.let { put("coverCurrent",it.label); put("coverHoldMs",it.holdMs) }
                put("coverPrompt",coverSpokenPrompt(s))
                put("risk",s.riskLevel.name); put("category",s.category); put("findings",RecordArray(s.findings + s.limitations))
                put("voiceActive", s.kind == ScreeningKind.PRESBYOPIA && !s.guidePending &&
                    !s.pausedForBackground && !s.stabilityInterrupted &&
                    if (s.step == ScreeningStep.PUSH_UP) s.pushStage == PushStage.READY || s.pushDistanceReady
                    else s.trialVisible || s.nearAwaitingEyeReady)
                screeningProgress(s).let { p -> put("overallProgress",p?.fraction); put("remainingText",p?.remainingText) }
                ResultReports.screening(s)?.let { put("report",it.toRecordObject()) }
            }
        }
        val help = when (kind) { "DRY_EYE" -> dryEyeHelp(dry.uiState.value); "COLOR_VISION" -> colorVisionHelp(); else -> screeningHelp(screening.state.value) }
        result.put("helpMotion", help.motion); result.put("helpTitle", help.title); result.put("helpCue", help.cue)
        return result.toString()
    }
}
