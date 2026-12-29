package com.zkyjss.eyeproject.feature.services

import com.zkyjss.eyeproject.core.domain.*
import com.zkyjss.eyeproject.core.model.*
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.random.Random
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*

/** 老视任务状态机：近视力、多距离、移近法与远近切换。 */
internal class PresbyopiaStateMachine(private val host: ScreeningEngine) {
    private var lastPushReadingMs = 0L
    /** 遮盖中断与移近测距丢失分别处理。 */
    private var approachUncoveredSinceMs: Long? = null
    /** 近视力出题期间遮盖失锁的起始时刻：防单帧手部抖动/丢脸误判「遮盖中断」陷入死循环。 */
    private var nearCoverLostSinceMs: Long? = null
    private var nearExplicitWrongSinceMs: Long? = null

    /** 与眼位自测共用像素证据，并按当前测试眼核对遮盖方向。 */
    fun superviseCover(time: Long, face: FaceMetrics?, quality: Boolean) = with(host) {
        val s = _state.value
        val requiresCoverCheck = needsCoverCheck(s)
        val learn = !requiresCoverCheck || s.glassesCheckPending || !coverDetector.hasBaseline || s.visionEye == VisionEye.BOTH
        coverDetector.observe(time, face, quality, learn, tolerateSingleFlicker = true)
        if (!requiresCoverCheck || s.guidePending || s.glassesCheckPending || s.pausedForBackground) return@with
        // 移近法进行中：贴近屏幕时摄像头常仅见半脸或丢单眼，不再把丢脸误判为「遮盖中断」；
        // 只有明确确认松手变成双眼同时睁开持续 ≥ 1.2 秒才判遮盖中断。
        if (s.step == ScreeningStep.PUSH_UP && s.pushStage == PushStage.APPROACH) {
            val clearlyBothOpen = coverDetector.matchesCover(null, time)
            if (clearlyBothOpen) {
                val since = approachUncoveredSinceMs ?: time.also { approachUncoveredSinceMs = it }
                if (time - since >= 1_200L) {
                    approachUncoveredSinceMs = null
                    invalidateUnsupervisedTrial()
                }
            } else {
                approachUncoveredSinceMs = null
            }
            return@with
        }
        approachUncoveredSinceMs = null
        val ready = coverIsCurrent(s, time)
        val hint = if (!ready && !coverDetector.hasBaseline) "请露出双眼" else null
        if (ready) {
            nearCoverLostSinceMs = null
            nearExplicitWrongSinceMs = null
        }
        // 近视力单眼出题中：短时间手部抖动或单帧丢脸不立刻判中断，只有明确摘开遮盖/遮错眼持续 ≥ 900 ms
        // 或连续完全失锁 ≥ 1,800 ms 才判「遮盖中断」；避免反复弹出中断并卡死在「重做本题」。
        val inNearActiveTrial = s.step == ScreeningStep.NEAR_VISION && s.trialVisible
        val effectiveReady = if (!ready && inNearActiveTrial) {
            val expectedCover = when (s.visionEye) {
                VisionEye.RIGHT -> VisionEye.LEFT
                VisionEye.LEFT -> VisionEye.RIGHT
                VisionEye.BOTH -> null
            }
            val explicitWrong = coverDetector.matchesCover(null, time) && expectedCover != null ||
                (expectedCover == VisionEye.LEFT && coverDetector.matchesCover(VisionEye.RIGHT, time)) ||
                (expectedCover == VisionEye.RIGHT && coverDetector.matchesCover(VisionEye.LEFT, time)) ||
                (expectedCover == null && (coverDetector.matchesCover(VisionEye.LEFT, time) || coverDetector.matchesCover(VisionEye.RIGHT, time)))
            val lostSince = nearCoverLostSinceMs ?: time.also { nearCoverLostSinceMs = it }
            if (explicitWrong) {
                val wrongSince = nearExplicitWrongSinceMs ?: time.also { nearExplicitWrongSinceMs = it }
                if (time - wrongSince >= 900L) false else true
            } else {
                nearExplicitWrongSinceMs = null
                if (time - lostSince >= 1_800L) false else true
            }
        } else {
            if (!inNearActiveTrial) { nearCoverLostSinceMs = null; nearExplicitWrongSinceMs = null }
            ready
        }
        if (!effectiveReady && s.presbyopiaCoverReady) distanceTracker.clear()
        if (effectiveReady != s.presbyopiaCoverReady || hint != s.presbyopiaCoverHint) {
            _state.update { it.copy(presbyopiaCoverReady = effectiveReady, presbyopiaCoverHint = if (effectiveReady) null else hint) }
        }
        // 只重出中断的这一题。原眼别、档位、题号与此前答案都保留，重新对准后无需再点一次。
        if (ready && s.nearRetryRequired) retryNearQuestion()
        else if (ready && s.nearAwaitingEyeReady) readyForNearEye()
        else if (!effectiveReady) invalidateUnsupervisedTrial()
    }

    fun needsCoverCheck(s: ScreeningState): Boolean =
        s.kind == ScreeningKind.PRESBYOPIA && (s.step == ScreeningStep.NEAR_VISION || s.step == ScreeningStep.PUSH_UP)

    private fun coverIsCurrent(s: ScreeningState, time: Long) = with(host) {
        if (!needsCoverCheck(s)) return@with true
        val covered = when (s.visionEye) {
            VisionEye.RIGHT -> VisionEye.LEFT
            VisionEye.LEFT -> VisionEye.RIGHT
            VisionEye.BOTH -> null
        }
        coverDetector.matchesCover(covered, time)
    }

    fun invalidateUnsupervisedTrial() = with(host) {
        val s = _state.value
        if (!needsCoverCheck(s) || !s.trialVisible) return@with
        questionStartMs = 0L
        if (s.step == ScreeningStep.PUSH_UP) pushTrace.clear()
        _state.update {
            it.copy(trialVisible = false, pushStage = PushStage.READY, pushDistanceReady = false, pushSpeedCmPerSec = null,
                invalidTrialCount = it.invalidTrialCount + 1,
                nearRetryRequired = it.step == ScreeningStep.NEAR_VISION,
                direction = if (it.step == ScreeningStep.NEAR_VISION) (it.direction + Random.nextInt(1, 4)) % 4 else it.direction,
                warning = if (it.step == ScreeningStep.NEAR_VISION) "已保留进度，对准后只重做本题" else "遮盖中断，请重新遮好再测")
        }
    }

    fun retryNearQuestion() = with(host) {
        val s = _state.value
        if (s.step != ScreeningStep.NEAR_VISION || !s.nearRetryRequired) return@with
        nearCoverLostSinceMs = null
        nearExplicitWrongSinceMs = null
        val readyNow = coverIsCurrent(s, platform.nowMs())
        // 若当前尚未稳定遮盖，不静默忽略点击，直接切回遮盖对准引导态（遮好即自动继续出题），彻底避免按钮卡死。
        _state.update {
            it.copy(
                nearRetryRequired = false,
                nearAwaitingEyeReady = !readyNow,
                presbyopiaCoverReady = readyNow,
                warning = null,
            )
        }
    }

    fun advanceAfterDisplayLimit() = with(host) {
        val s = _state.value
        if (!s.resolutionAdvancePending || s.step !in setOf(ScreeningStep.NEAR_VISION, ScreeningStep.DISTANCE_CURVE)) return@with
        _state.update { it.copy(resolutionAdvancePending = false) }
        if (s.step == ScreeningStep.NEAR_VISION) advanceNearEye()
        else finishCurveDistance(limitedNow = true)
    }

    fun startNearVision() {
        with(host) {
            timer?.cancel()
            coverDetector.resetCandidate()
            distanceTracker.clear()
            // 先确认已按本次戴镜状态戴好或摘下眼镜：同一组测试的矫正状态必须一致
            val check = PresbyopiaIntake.glassesCheck(_state.value.fields)
            _state.update { it.copy(step = ScreeningStep.NEAR_VISION, guidePending = true, visionEye = VisionEye.RIGHT,
                nearAwaitingEyeReady = true, nearDescending = false, trialVisible = false,
                trialIndex = 0, direction = Random.nextInt(4), visionLevel = 0.2f, glassesCheckPending = true,
                answers = emptyList(), nearPoints = emptyList(), curvePoints = emptyList(), curveSkippedDistances = emptySet(),
                flipperCheck = false, flipperIncomplete = null, pausedForBackground = false,
                warning = null, instruction = check.prompt) }
        }
    }

    fun readyForNearEye() {
        with(host) {
            val s = _state.value
            if (s.step != ScreeningStep.NEAR_VISION || !s.nearAwaitingEyeReady || s.guidePending ||
                !coverIsCurrent(s, platform.nowMs())) return
            platform.feedback(ScreeningFeedbackCue.PHASE)
            _state.update { it.copy(nearAwaitingEyeReady = false, warning = null,
                instruction = "${s.visionEye.label}测试：保持约 40 cm，点按显示视标后选择 E 开口方向。") }
        }
    }

    fun showTrial() {
        with(host) {
            if (helpSession.paused || _state.value.guidePending) return
            val s = _state.value
            if (s.trialVisible || s.nearAwaitingEyeReady || s.nearRetryRequired || s.resolutionAdvancePending ||
                !coverIsCurrent(s, platform.nowMs())) return
            val target = trialTargetCm(s) ?: return
            val tolerance = nearDistanceToleranceCm
            if (!distanceStable(target, tolerance)) {
                _state.update { it.copy(warning = "请在 ${decimalString(target.toDouble(), 1)}±${decimalString(tolerance.toDouble(), 1)} cm 附近停稳约 1 秒后重试") }; return
            }
            val measuredDistance = distanceTracker.estimate(platform.nowMs())?.distanceCm ?: return
            val level = s.visionLevel
            // 近视力、多距离与远近切换按各题实测距离确定角尺寸。
            val spec = OptotypeGeometry.calculate(platform.display, level, measuredDistance)
            if (!spec.displayable) {
                if (s.step == ScreeningStep.NEAR_VISION) {
                    val index = nearLevels.indexOf(s.visionLevel)
                    val passedLower = s.answers.any { it.step == ScreeningStep.NEAR_VISION &&
                        it.eye == s.visionEye && it.level < s.visionLevel }
                    _state.update { it.copy(nearResolutionLimitedEyes = it.nearResolutionLimitedEyes + s.visionEye) }
                    if (!passedLower && index > 0) {
                        _state.update { it.copy(visionLevel = nearLevels[index - 1], nearDescending = true,
                            nearStopReason = "本机无法呈现更小视标，改测较大视标", warning = null) }
                    } else {
                        _state.update { it.copy(resolutionAdvancePending = true,
                            nearStopReason = "${s.visionEye.label}已测到本机能显示的最小视标，当前轮结束", warning = null) }
                    }
                } else if (s.step == ScreeningStep.DISTANCE_CURVE) {
                    // 与近视力一致：起始档在这个距离画不出来时先改测较大视标，而不是整个距离记为空
                    val index = nearLevels.indexOf(s.visionLevel)
                    val passedLower = s.answers.any { it.step == ScreeningStep.DISTANCE_CURVE &&
                        it.targetCm == target && it.level < s.visionLevel }
                    curveResolutionLimited = true
                    if (!passedLower && index > 0) _state.update { it.copy(visionLevel = nearLevels[index - 1],
                        nearDescending = true, trialIndex = 0, nearStopReason = "本机无法呈现更小视标，改测较大视标", warning = null) }
                    else _state.update { it.copy(resolutionAdvancePending = true,
                        nearStopReason = "已测到本机在此距离能显示的最小视标，当前轮结束", warning = null) }
                } else _state.update { it.copy(warning = "当前距离下视标笔画像素不足，不能可靠测量") }
                return
            }
            nextTrialId++
            questionStartMs = 0L
            _state.update { it.copy(trialVisible = true, trialId = nextTrialId,
                trialOptotypePx = spec.sizePx, trialDistanceCm = measuredDistance,
                trialDistanceSpreadCm = distanceSpread(),
                trialMovementMs = if (s.step == ScreeningStep.FLIPPER) platform.nowMs() - flipperMoveStartMs else null,
                warning = null) }
        }
    }

    fun markTrialPresented(trialId: Int, timestampMs: Long): Boolean = with(host) {
        if (!_state.value.trialVisible || _state.value.trialId != trialId || questionStartMs != 0L) return false
        questionStartMs = timestampMs
        true
    }

    fun answer(direction: Int, byVoice: Boolean = false, byGesture: Boolean = false) {
        with(host) {
            val s = _state.value
            if (helpSession.paused || !s.trialVisible || questionStartMs == 0L ||
                (s.step != ScreeningStep.NEAR_VISION && s.step != ScreeningStep.FLIPPER && s.step != ScreeningStep.DISTANCE_CURVE)) return
            val target = trialTargetCm(s) ?: return
            val now = platform.nowMs()
            if (needsCoverCheck(s) && !s.presbyopiaCoverReady && !coverIsCurrent(s, now)) { invalidateUnsupervisedTrial(); return }
            // 明确遮错眼的宽限期仅保留题面，不能用双眼看到的方向作答。
            if (s.step == ScreeningStep.NEAR_VISION && nearExplicitWrongSinceMs != null) return
            if (byVoice && !voiceGuard.accept(now)) return
            val answerDistance = distanceTracker.estimate(now)?.distanceCm
            if (!distanceTracker.acceptableAnswer(target, s.trialDistanceCm, PresbyopiaProtocol.ANSWER_TOLERANCE_CM, now)) {
                _state.update { it.copy(warning = if (answerDistance == null) "暂时测不到距离，请正对屏幕后再次作答"
                    else "距离变化较大，请回到 ${target.toInt()} cm 附近后再次作答") }
                return
            }
            val latency = now - questionStartMs
            if (s.step == ScreeningStep.FLIPPER && s.flipperCheck) {
                platform.feedback(ScreeningFeedbackCue.ANSWER)
                questionStartMs = 0L
                answerFlipperCheck(s, direction == s.direction, now)
                return
            }
            val answer = VisionAnswer(s.step, s.trialDistanceCm, s.visionLevel, s.direction, direction,
                direction == s.direction, latency, s.trialOptotypePx, s.visionEye, questionStartMs,
                s.trialMovementMs, if (s.step == ScreeningStep.FLIPPER) latency else null,
                s.trialDistanceSpreadCm, answerDistance ?: s.trialDistanceCm,
                targetCm = if (s.step == ScreeningStep.DISTANCE_CURVE) target else null, byVoice = byVoice, byGesture = byGesture)
            val answers = s.answers + answer
            platform.feedback(ScreeningFeedbackCue.ANSWER)
            questionStartMs = 0L
            if (s.step == ScreeningStep.NEAR_VISION) {
                val next = s.trialIndex + 1
                if (next >= 4) {
                    val passed = answers.count { it.step == ScreeningStep.NEAR_VISION &&
                        it.eye == s.visionEye && it.level == s.visionLevel && it.correct } >= 3
                    val index = nearLevels.indexOf(s.visionLevel)
                    val previousPass = answers.filter { it.step == ScreeningStep.NEAR_VISION &&
                        it.eye == s.visionEye && it.level != s.visionLevel }
                        .groupBy { it.level }.values.any { group -> group.size == 4 && group.count { it.correct } >= 3 }
                    _state.update { it.copy(answers = answers, trialVisible = false, warning = null) }
                    when {
                        passed && !s.nearDescending && index < nearLevels.lastIndex -> {
                            _state.update { it.copy(visionLevel = nearLevels[index + 1], trialIndex = 0,
                                direction = Random.nextInt(4)) }
                        }
                        !passed && !previousPass && index > 0 -> {
                            _state.update { it.copy(visionLevel = nearLevels[index - 1], nearDescending = true,
                                trialIndex = 0, direction = Random.nextInt(4)) }
                        }
                        else -> advanceNearEye()
                    }
                } else {
                    _state.update { it.copy(answers = answers, trialIndex = next, trialVisible = false,
                        direction = Random.nextInt(4), warning = null) }
                }
            } else if (s.step == ScreeningStep.DISTANCE_CURVE) {
                answerCurve(s, answers, target)
            } else {
                val next = s.trialIndex + 1
                flipperMoveStartMs = now
                _state.update { it.copy(answers = answers, trialIndex = next, trialVisible = false,
                    direction = Random.nextInt(4), warning = null) }
            }
        }
    }

    fun advanceNearEye() {
        with(host) {
            val next = when (_state.value.visionEye) {
                VisionEye.RIGHT -> VisionEye.LEFT
                VisionEye.LEFT -> VisionEye.BOTH
                VisionEye.BOTH -> null
            }
            if (next == null) startDistanceCurve()
            else {
                coverDetector.resetCandidate()
                distanceTracker.clear()
                _state.update { it.copy(visionEye = next, nearAwaitingEyeReady = true,
                    presbyopiaCoverReady = false, presbyopiaCoverHint = null,
                nearDescending = false, trialVisible = false, trialIndex = 0, visionLevel = 0.2f,
                direction = Random.nextInt(4), nearStopReason = null, instruction = ScreeningInstructions.coverCueFor(next, PresbyopiaProtocol.NEAR_DISTANCE_CM)) }
            }
        }
    }

    fun trialTargetCm(s: ScreeningState): Float? = with(host) { when (s.step) {
        ScreeningStep.NEAR_VISION -> PresbyopiaProtocol.NEAR_DISTANCE_CM
        ScreeningStep.DISTANCE_CURVE -> PresbyopiaProtocol.CURVE_DISTANCES.getOrNull(s.curveIndex)
        ScreeningStep.FLIPPER -> if (s.trialIndex % 2 == 0) PresbyopiaProtocol.FLIPPER_FAR_CM else PresbyopiaProtocol.FLIPPER_NEAR_CM
        else -> null
    }
    }

    fun bestNearLevel(answers: List<VisionAnswer>, eye: VisionEye): Float? = with(host) {
        answers.filter { it.step == ScreeningStep.NEAR_VISION && it.eye == eye }
            .groupBy { it.level }.filterValues { g -> g.size >= 4 && g.count { it.correct } >= 3 }.keys.maxOrNull()
    }

    fun bestBinocularLevel(answers: List<VisionAnswer>): Float? = with(host) { bestNearLevel(answers, VisionEye.BOTH)
    }

    fun pushLevel(eye: VisionEye): Float = with(host) {
        (bestNearLevel(_state.value.answers, eye) ?: 0.3f).coerceAtMost(PresbyopiaProtocol.PUSH_MAX_LEVEL)
    }

    fun startPushUp() {
        with(host) {
            pushInterruptions.clear()
            stepStartMs = platform.nowMs()
            coverDetector.resetCandidate()
            distanceTracker.clear()
            _state.update { it.copy(step = ScreeningStep.PUSH_UP, presbyopiaCoverReady = false, presbyopiaCoverHint = null, guidePending = true, nearPoints = emptyList(), trialIndex = 0,
                pushStage = PushStage.READY, pushDistanceReady = false, pushDistanceRetry = false, pushSkipped = false,
                trialVisible = false, visionEye = VisionEye.RIGHT, visionLevel = pushLevel(VisionEye.RIGHT),
                pushSpeedCmPerSec = null, instruction = pushInstruction(VisionEye.RIGHT), warning = null) }
        }
    }

    fun pushInstruction(eye: VisionEye) =
        ScreeningInstructions.coverCueFor(eye, PresbyopiaProtocol.PUSH_START_MIN_CM)

    fun startPushTrial() {
        with(host) {
            val s = _state.value
            if (s.step != ScreeningStep.PUSH_UP || s.pushStage != PushStage.READY || s.guidePending || s.pausedForBackground || helpSession.paused) return
            val now = platform.nowMs()
            if (pushFramePending || !coverIsCurrent(s, now)) return
            val distance = distanceTracker.pushDistance(now)
            if (distance == null || distance < PresbyopiaProtocol.PUSH_START_MIN_CM) {
                _state.update { it.copy(warning = "${ScreeningInstructions.pushReady} 再开始") }
                return
            }
            // 视标物理尺寸固定：按 40 cm 处的角大小换算一次
            val spec = OptotypeGeometry.calculate(platform.display, s.visionLevel, PresbyopiaProtocol.NEAR_DISTANCE_CM)
            nextTrialId++
            questionStartMs = 0L
            approachUncoveredSinceMs = null
            lastPushReadingMs = now
            _state.update { it.copy(pushStage = PushStage.APPROACH, pushAlignmentHint = null, pushDistanceReady = true, pushDistanceRetry = false,
                trialVisible = true, trialId = nextTrialId, distanceCm = distance, instruction = ScreeningInstructions.pushMove,
                trialOptotypePx = spec.sizePx, trialDistanceCm = distance, pushStartCm = distance, direction = 0, warning = null) }
            pushRejects.clear(); pushTrace.clear(); pushTraceStartMs = now
            pushTrace += 0f to distance
            platform.feedback(ScreeningFeedbackCue.START)
        }
    }

    /** 相机有帧但测不到，或完全停帧，都不能用轨迹末点代替点按时的读数。 */
    fun checkPushDistance(now: Long, fromFrame: Boolean = false) = with(host) {
        val s = _state.value
        if (s.step != ScreeningStep.PUSH_UP || s.pushStage != PushStage.APPROACH) return@with
        if (now - lastPushReadingMs >= PresbyopiaProtocol.PUSH_DISTANCE_LOSS_MS) {
            retryMissingDistance()
            return@with
        }
        val cm = distanceTracker.pushDistance(now)
        if (cm != null && fromFrame) lastPushReadingMs = now
        if (s.pushDistanceReady != (cm != null)) {
            _state.update { it.copy(pushDistanceReady = cm != null, distanceCm = cm ?: 0f,
                pushSpeedCmPerSec = null, warning = null) }
        }
    }

    private fun retryMissingDistance() = with(host) {
        val state = _state.value
        val now = platform.nowMs()
        val staleCamera = now - lastCameraFrameMs > CoverDetector.MAX_FRAME_GAP_MS
        if (pushInterruptions.size < 40) pushInterruptions += RecordObject().apply {
            put("eye", state.visionEye.name)
            put("round", state.trialIndex + 1)
            put("elapsedMs", now - pushTraceStartMs)
            put("lastValidCm", pushTrace.lastOrNull()?.second?.toDouble() ?: RecordObject.NULL)
            put("nearestCm", pushTrace.minOfOrNull { it.second }?.toDouble() ?: RecordObject.NULL)
            put("lostMs", now - lastPushReadingMs)
            put("cameraStalled", staleCamera)
            put("rejectedFrames", RecordObject(pushRejects.toMap()))
        }
        distanceTracker.clear()
        coverDetector.resetCandidate()
        pushTrace.clear()
        questionStartMs = 0L
        _state.update { it.copy(pushStage = PushStage.READY, trialVisible = false, pushAlignmentHint = null, pushDistanceReady = false,
            pushDistanceRetry = true, pushSpeedCmPerSec = null, pushStartCm = null, distanceCm = 0f,
            presbyopiaCoverReady = false, presbyopiaCoverHint = null, invalidTrialCount = it.invalidTrialCount + 1,
            instruction = pushInstruction(it.visionEye), warning = null) }
        platform.feedback(ScreeningFeedbackCue.RETRY)
    }

    fun skipPushUp() = with(host) {
        val s = _state.value
        if (s.step != ScreeningStep.PUSH_UP || s.pushStage != PushStage.READY || !s.pushDistanceRetry ||
            s.pausedForBackground || helpSession.paused) return@with
        distanceTracker.clear()
        _state.update { it.copy(pushDistanceRetry = false, pushSkipped = true) }
        startFlipper()
    }

    fun markPushBlur() = confirmPushPoint(stillClear = false)

    fun markPushStillClear() = confirmPushPoint(stillClear = true)

    private fun confirmPushPoint(stillClear: Boolean) = with(host) {
        val s = _state.value
        if (s.step != ScreeningStep.PUSH_UP || s.pushStage != PushStage.APPROACH || !s.trialVisible ||
            s.pausedForBackground || helpSession.paused) return@with
        val now = platform.nowMs()
        if (approachUncoveredSinceMs?.let { now - it >= 1_200L } == true) { invalidateUnsupervisedTrial(); return@with }
        val distance = distanceTracker.pushDistance(now)
        if (!s.pushDistanceReady || distance == null) {
            retryMissingDistance()
            return@with
        }
        if (pushFramePending) return@with
        if (questionStartMs == 0L || now - questionStartMs < 1_000L) {
            _state.update { it.copy(warning = "请先看清 E 再慢慢移近") }
            return@with
        }
        if (stillClear && distance > PresbyopiaProtocol.PUSH_MIN_CM) return@with
        val speed = recentApproachSpeed(now)
        if (!stillClear && speed != null && speed > PresbyopiaProtocol.PUSH_MAX_SPEED_CM_S) {
            _state.update { it.copy(warning = "移动过快（约 ${decimalString(speed.toDouble(), 1)} cm/秒），本次不计，请放慢重做",
                pushStage = PushStage.READY, pushDistanceReady = false, trialVisible = false,
                pushSpeedCmPerSec = null, instruction = pushInstruction(it.visionEye), invalidTrialCount = it.invalidTrialCount + 1) }
            return@with
        }
        platform.feedback(ScreeningFeedbackCue.ANSWER)
        val endpoint = if (stillClear) PresbyopiaProtocol.PUSH_MIN_CM else distance
        finishPushTrial(NearPoint(endpoint, speed, s.pushStartCm, censored = stillClear, eye = s.visionEye))
    }

    fun recentApproachSpeed(now: Long): Float? = with(host) { distanceTracker.velocityCmPerSec(now)?.let { -it }
    }

    fun finishPushTrial(point: NearPoint) {
        with(host) {
            val eye = _state.value.visionEye
            val points = _state.value.nearPoints + point.copy(trace = pushTrace.toList(), eye = eye)
            val done = points.count { it.eye == eye }
            _state.update { it.copy(nearPoints = points, trialIndex = done,
                pushStage = PushStage.READY, pushDistanceReady = false, trialVisible = false,
                pushSpeedCmPerSec = null, instruction = pushInstruction(eye),
                warning = if (point.censored) "移近到 ${PresbyopiaProtocol.PUSH_MIN_CM.toInt()} cm 仍未模糊，已记为「近点 < ${PresbyopiaProtocol.PUSH_MIN_CM.toInt()} cm」" else null) }
            if (done < PresbyopiaProtocol.PUSH_REPEATS) return
            val next = PresbyopiaProtocol.PUSH_EYES.getOrNull(PresbyopiaProtocol.PUSH_EYES.indexOf(eye) + 1)
            if (next == null) startFlipper()
            else {
                coverDetector.resetCandidate()
                distanceTracker.clear()
                _state.update { it.copy(visionEye = next, trialIndex = 0, visionLevel = pushLevel(next),
                    presbyopiaCoverReady = false, presbyopiaCoverHint = null, instruction = pushInstruction(next)) }
            }
        }
    }

    fun startDistanceCurve() {
        with(host) {
            stepStartMs = platform.nowMs()
            questionStartMs = 0L
            val start = bestBinocularLevel(_state.value.answers) ?: 0.3f
            curveResolutionLimited = false
            _state.update { it.copy(step = ScreeningStep.DISTANCE_CURVE, guidePending = true, curveIndex = 0, curvePoints = emptyList(),
                curveSkippedDistances = emptySet(),
                trialIndex = 0, visionLevel = start, nearDescending = false, visionEye = VisionEye.BOTH, trialVisible = false,
                direction = Random.nextInt(4), nearStopReason = null,
                instruction = "双眼同时观看（无需遮眼），依次在 67、50、33 cm 停稳看 E 选方向。", warning = null) }
        }
    }

    /** 单人手持够不到 67 cm 时，允许一键跳过 67 cm 直接测 50 cm 与 33 cm（保留 ≥2 个有效距离）。 */
    fun skipCurrentCurveDistance() {
        with(host) {
            val s = _state.value
            if (s.step != ScreeningStep.DISTANCE_CURVE || s.resolutionAdvancePending) return
            val target = PresbyopiaProtocol.CURVE_DISTANCES.getOrNull(s.curveIndex) ?: return
            if (target < 60f) return
            val nextIndex = s.curveIndex + 1
            if (nextIndex >= PresbyopiaProtocol.CURVE_DISTANCES.size) return
            curveResolutionLimited = false
            questionStartMs = 0L
            platform.feedback(ScreeningFeedbackCue.PHASE)
            _state.update {
                it.copy(
                    curveIndex = nextIndex,
                    guidePending = false,
                    distanceMoveToCm = PresbyopiaProtocol.CURVE_DISTANCES[nextIndex],
                    curveSkippedDistances = it.curveSkippedDistances + target,
                    trialIndex = 0,
                    nearDescending = false,
                    visionLevel = bestBinocularLevel(it.answers) ?: 0.3f,
                    direction = Random.nextInt(4),
                    trialVisible = false,
                    nearStopReason = null,
                    warning = null,
                    instruction = "已跳过 ${target.toInt()} cm，请双眼同时观看并移动到 ${PresbyopiaProtocol.CURVE_DISTANCES[nextIndex].toInt()} cm 处。",
                )
            }
        }
    }

    fun answerCurve(s: ScreeningState, answers: List<VisionAnswer>, target: Float) {
        with(host) {
            val next = s.trialIndex + 1
            if (next < PresbyopiaProtocol.CURVE_TRIALS_PER_LEVEL) {
                _state.update { it.copy(answers = answers, trialIndex = next, trialVisible = false, direction = Random.nextInt(4), warning = null) }
                return
            }
            val atDistance = answers.filter { it.step == ScreeningStep.DISTANCE_CURVE && it.targetCm == target }
            val passed = atDistance.count { it.level == s.visionLevel && it.correct } >= PresbyopiaProtocol.CURVE_PASS
            val passedOther = atDistance.filter { it.level != s.visionLevel }.groupBy { it.level }
                .values.any { g -> g.size >= PresbyopiaProtocol.CURVE_TRIALS_PER_LEVEL && g.count { it.correct } >= PresbyopiaProtocol.CURVE_PASS }
            val index = nearLevels.indexOf(s.visionLevel)
            _state.update { it.copy(answers = answers, trialVisible = false, warning = null) }
            when {
                passed && !s.nearDescending && index < nearLevels.lastIndex ->
                    _state.update { it.copy(visionLevel = nearLevels[index + 1], trialIndex = 0, direction = Random.nextInt(4)) }
                !passed && !passedOther && index > 0 ->
                    _state.update { it.copy(visionLevel = nearLevels[index - 1], nearDescending = true, trialIndex = 0, direction = Random.nextInt(4)) }
                else -> finishCurveDistance(limitedNow = false)
            }
        }
    }

    fun finishCurveDistance(limitedNow: Boolean) {
        with(host) {
            val s = _state.value
            val target = PresbyopiaProtocol.CURVE_DISTANCES.getOrNull(s.curveIndex) ?: return
            val resolutionLimited = limitedNow || curveResolutionLimited
            curveResolutionLimited = false
            val threshold = s.answers.filter { it.step == ScreeningStep.DISTANCE_CURVE && it.targetCm == target }
                .groupBy { it.level }
                .filterValues { g -> g.size >= PresbyopiaProtocol.CURVE_TRIALS_PER_LEVEL && g.count { it.correct } >= PresbyopiaProtocol.CURVE_PASS }
                .keys.maxOrNull()
            val points = s.curvePoints + CurvePoint(target, threshold, resolutionLimited)
            val nextIndex = s.curveIndex + 1
            if (nextIndex >= PresbyopiaProtocol.CURVE_DISTANCES.size) {
                _state.update { it.copy(curvePoints = points) }
                // 只有满足标准调节幅度条件（A1 / A2）才做单眼移近法与远近切换，其余路径到此结束
                if (s.presbyopiaPath?.standardAmplitude == true) startPushUp() else finish()
            } else {
                _state.update { it.copy(curvePoints = points, curveIndex = nextIndex, trialIndex = 0, nearDescending = false,
                    visionLevel = bestBinocularLevel(it.answers) ?: 0.3f, direction = Random.nextInt(4), trialVisible = false,
                    nearStopReason = if (resolutionLimited) "上一距离更小视标受屏幕像素限制" else null,
                    warning = null) }
            }
        }
    }

    fun startFlipper() {
        with(host) {
            stepStartMs = platform.nowMs()
            flipperMoveStartMs = stepStartMs
            questionStartMs = 0L
            flipperCheckMisses = 0
            _state.update { it.copy(step = ScreeningStep.FLIPPER, guidePending = true, trialIndex = 0, direction = Random.nextInt(4),
                visionLevel = PresbyopiaProtocol.FLIPPER_LEVEL, trialVisible = false, visionEye = VisionEye.BOTH,
                secondsLeft = PresbyopiaProtocol.FLIPPER_SECONDS, flipperCheck = false, flipperIncomplete = null,
                instruction = "可选：在 50 cm 与 25 cm 之间来回移动手机，停稳后点选 E 的开口方向，限时 60 秒。", warning = null) }
        }
    }

    fun skipFlipper() {
        with(host) {
            val s = _state.value
            if (s.step != ScreeningStep.FLIPPER || !s.guidePending) return
            _state.update { it.copy(guidePending = false, flipperIncomplete = "选择跳过") }
            finish()
        }
    }

    fun answerFlipperCheck(s: ScreeningState, correct: Boolean, now: Long) {
        with(host) {
            flipperMoveStartMs = now
            if (!correct && ++flipperCheckMisses < PresbyopiaProtocol.FLIPPER_CHECK_TRIES) {
                _state.update { it.copy(trialVisible = false, direction = Random.nextInt(4), warning = null) }
                return
            }
            if (!correct) {
                val target = trialTargetCm(s)?.toInt()
                _state.update { it.copy(trialVisible = false, flipperCheck = false,
                    flipperIncomplete = "未达到测试条件：$target cm 处看不清视标") }
                finish(); return
            }
            flipperCheckMisses = 0
            if (s.trialIndex == 0) {
                _state.update { it.copy(trialIndex = 1, trialVisible = false, direction = Random.nextInt(4), warning = null) }
                return
            }
            // 两个距离都看得清：回到 50 cm 开始计时
            platform.feedback(ScreeningFeedbackCue.PHASE)
            _state.update { it.copy(flipperCheck = false, trialIndex = 0, trialVisible = false, direction = Random.nextInt(4), warning = null) }
            timer?.cancel()
            timer = scope.launch {
                repeat(PresbyopiaProtocol.FLIPPER_SECONDS) { index -> helpSession.delay(1000); _state.update { it.copy(secondsLeft = PresbyopiaProtocol.FLIPPER_SECONDS - 1 - index) } }
                finish()
            }
        }
    }

    fun confirmGlasses() {
        with(host) {
            if (!_state.value.glassesCheckPending) return
            platform.feedback(ScreeningFeedbackCue.ANSWER)
            _state.update { it.copy(glassesCheckPending = false, glassesConfirmed = true,
                instruction = ScreeningInstructions.coverCueFor(VisionEye.RIGHT, PresbyopiaProtocol.NEAR_DISTANCE_CM)) }
        }
    }

    fun retestWithOtherGlasses() {
        with(host) {
            val current = _state.value
            if (current.kind != ScreeningKind.PRESBYOPIA || current.subject == null) { restart(); return }
            timer?.cancel(); coverHoldJob?.cancel(); stopCamera(); samples.clear(); distanceTracker.clear(); coverDetector.clear()
            _state.value = ScreeningState(kind = current.kind, subject = current.subject,
                fields = current.fields - (PresbyopiaIntake.keys - PresbyopiaIntake.DISTANCE_NEED))
        }
    }
}
