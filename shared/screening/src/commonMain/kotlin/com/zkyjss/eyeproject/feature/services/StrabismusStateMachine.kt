package com.zkyjss.eyeproject.feature.services

import com.zkyjss.eyeproject.core.domain.*
import com.zkyjss.eyeproject.core.model.*
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.random.Random
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*

/** 眼位任务状态机：看近、看远、相机遮盖与追踪。 */
internal class StrabismusStateMachine(private val host: ScreeningEngine) {
    private var lastHeldEvidenceMs = 0L
    private var actionWaitStartMs = 0L
    private val retriedReleases = mutableSetOf<VisionEye>()
    private data class CoverCounts(val total: Int, val valid: Int, val eligible: Int, val eligibleValid: Int, val optical: Int)
    private var countsBeforeCover: CoverCounts? = null
    fun startFixation() {
        with(host) {
            cancelAnalysis()
            renderedTargets.clear()
            nearSymFrames.clear(); nearSymTicks.clear(); nearSymStartMs = 0L
            farSymFrames.clear(); farSymTicks.clear(); farSymStartMs = 0L
            stepStartMs = platform.nowMs()
            _state.update { it.copy(step = ScreeningStep.FIXATION, guidePending = true,
                gazeWarning = null, secondsLeft = StrabismusProtocol.FIXATION_SECONDS, instruction = "盯住屏幕中央红绿准星，上下双灯会交替闪烁 ${StrabismusProtocol.FIXATION_SECONDS} 秒。", warning = null) }

        }
    }

    fun startFarFixation() {
        with(host) {
            platform.setExposureLocked(false)
            resetGazeWindow()
            stepStartMs = platform.nowMs()
            _state.update { it.copy(step = ScreeningStep.FAR_FIXATION, guidePending = true, farWaiting = false,
                secondsLeft = StrabismusProtocol.FAR_FIXATION_SECONDS, instruction = FAR_WAIT_PROMPT, warning = null) }
        }
    }

    fun startFarCountdown() {
        with(host) {
            val s = _state.value
            if (s.step != ScreeningStep.FAR_FIXATION || s.guidePending || s.stabilityInterrupted || !s.farWaiting || !alignmentReady()) return
            beginFarFixation()
        }
    }

    fun beginFarFixation() {
        with(host) {
            stepStartMs = platform.nowMs()
            farSymStartMs = stepStartMs
            farSymFrames.clear(); farSymTicks.clear()
            faceCenterBaseline = null
            platform.setExposureLocked(true)
            reflectionCode.begin(ScreeningStep.FAR_FIXATION)
            _state.update { it.copy(guidePending = false, farWaiting = false, instruction = "${ScreeningInstructions.farTarget}，头和手机保持不动（${StrabismusProtocol.FAR_FIXATION_SECONDS} 秒）。", warning = null) }
            runTimedStep(StrabismusProtocol.FAR_FIXATION_SECONDS) {
                checkLights(far = true)
            }
        }
    }

    /** 本段先验码，再进入下一段，避免用户做完遮盖才发现看近或看远不可用。 */
    private suspend fun checkLights(far: Boolean) = with(host) {
        val phase = if (far) ScreeningStep.FAR_FIXATION else ScreeningStep.FIXATION
        if (_state.value.step != phase || _state.value.stabilityInterrupted) return@with
        platform.setExposureLocked(false)
        val frames = if (far) farSymFrames else nearSymFrames
        val ticks = if (far) farSymTicks else nearSymTicks
        val hasInput = frames.isNotEmpty() && ticks.isNotEmpty()
        _state.update { it.copy(alignmentChecking = true, instruction = AlignmentGuidance.CHECK) }
        val job = analyzeLights(far)
        if (far) farAnalysis = job else nearAnalysis = job
        val result = job?.await()
        currentCoroutineContext().ensureActive()
        if (_state.value.step != phase || !_state.value.alignmentChecking) return@with
        val problem = if (!hasInput) AlignmentGuidance.CAMERA else AlignmentGuidance.problem(result)
        if (problem != null) {
            interruptStability(problem, manual = true)
            return@with
        }
        _state.update { it.copy(alignmentChecking = false, reflectionRetryStep = null) }
        when {
            _state.value.recheckingAlignment -> finish(nearAnalysis?.await(), farAnalysis?.await())
            far -> startCover()
            else -> startFarFixation()
        }
    }

    fun startCover() {
        with(host) {
            platform.setExposureLocked(false)
            if (_state.value.step != ScreeningStep.COVER) countsBeforeCover =
                CoverCounts(totalFrames, validFrames, qualityEligibleFrames, qualityEligibleValidFrames, opticalValidFrames)
            resetGazeWindow()
            coverIndex = 0
            retriedReleases.clear()
            coverHoldJob?.cancel(); coverMonitorJob?.cancel()
            coverDetector.clear()
            coverStageStartMs = platform.nowMs()
            stepStartMs = platform.nowMs()
            _state.update { it.copy(step = ScreeningStep.COVER, guidePending = true, coverMarks = emptyList(), coverHolding = false,
                coverRetryAvailable = false, reflectionPreparing = false, instruction = coverGuideCue(it.fields), warning = null) }
        }
    }

    /** 兼容旧客户端动作，不允许点按替代光学证据。 */
    fun markCover() = retryCoverDetection()

    /** 上下灯连续分时，去遮盖按实际灯位折算到同一参考系。 */
    fun monitorCover() = with(host) {
        coverMonitorJob?.cancel()
        retriedReleases.clear()
        glintWatch.clear()
        codedCover.clear()
        leftCoverTrack.clear()
        rightCoverTrack.clear()
        platform.setExposureLocked(true)
        val now = platform.nowMs()
        stepStartMs = now
        coverStageStartMs = now
        actionWaitStartMs = coverStageStartMs
        coverDetector.resetCandidate()
        _state.update { it.copy(coverMarks = emptyList(), reflectionPreparing = false, instruction = "下一步：${coverSequence[coverIndex].label}") }
        coverMonitorJob = scope.launch {
            while (isActive && _state.value.step == ScreeningStep.COVER) {
                helpSession.delay(250L)
                val s = _state.value
                if (s.step == ScreeningStep.COVER && !s.guidePending && !s.coverHolding &&
                    coverIndex < coverSequence.size && platform.nowMs() - actionWaitStartMs >= 8_000L && !s.coverRetryAvailable) {
                    _state.update { it.copy(coverRetryAvailable = true, warning =
                        if (!coverDetector.hasBaseline) "请先移开遮盖、睁开双眼约 1 秒，再按提示遮眼。"
                        else "请露出另一只眼") }
                }
                // 单个动作的等待上限也约束「识别后反复回退」，避免一直卡在保持倒计时。
                if (!s.guidePending && !s.reflectionPreparing && coverIndex < coverSequence.size &&
                    platform.nowMs() - actionWaitStartMs >= 15_000L) {
                    if (s.coverHolding) {
                        coverHoldJob?.cancel()
                        retryHeldAction("保持中断", platform.nowMs())
                    }
                    interruptStability(AlignmentGuidance.COVER, manual = true)
                }
            }
        }
    }

    fun retryCoverDetection() = with(host) {
        if (_state.value.stabilityInterrupted) return@with
        val s = _state.value
        if (s.step != ScreeningStep.COVER || s.guidePending || !s.coverRetryAvailable) return
        coverDetector.clear()
        samples.removeAll { it.step == ScreeningStep.COVER }
        countsBeforeCover?.let { counts ->
            totalFrames = counts.total; validFrames = counts.valid
            qualityEligibleFrames = counts.eligible; qualityEligibleValidFrames = counts.eligibleValid
            opticalValidFrames = counts.optical
        }
        startCover()
        host.confirmGuide()
        _state.update { it.copy(warning = "请先移开遮盖、睁开双眼约 1 秒，再按提示遮眼。") }
    }

    private fun retryHeldAction(message: String, time: Long) = with(host) {
        coverIndex--
        coverStageStartMs = time
        coverDetector.resetCandidate()
        _state.update { it.copy(coverMarks = it.coverMarks.dropLast(1), coverHolding = false,
            warning = message, instruction = "等待相机识别：${coverSequence[coverIndex].label}") }
    }

    /** 不用延迟出现的反光补算早期眼动。保留已完成的另一眼，每眼最多补采一轮。 */
    private fun retryMissingRelease(): Boolean = with(host) {
        val state = _state.value
        val marks = state.coverMarks
        val release = marks.lastOrNull() ?: return false
        val eye = release.uncovered ?: return false
        if (eye in retriedReleases || marks.size != coverIndex || !state.coverHolding ||
            marks.getOrNull(marks.size - 2)?.let { it.covered == eye && it.source == "CAMERA" } != true) return false
        val near = readyNearReference() ?: return false
        if (!StrabismusMeasures.needsReleaseRetry(samples, release, near)) return false
        retriedReleases += eye
        coverIndex -= 2
        coverStageStartMs = platform.nowMs()
        actionWaitStartMs = coverStageStartMs
        coverDetector.resetCandidate()
        _state.update { it.copy(coverMarks = marks.dropLast(2), coverHolding = false,
            coverRetryAvailable = false, instruction = coverSequence[coverIndex].label,
            warning = "没看清${eye.label}，再试一次") }
        true
    }

    private fun completeHold(deadline: Long) = with(host) {
        if (retryMissingRelease()) return@with
        // 保留已开始的下一动作证据，不能因提示/定时任务晚一帧运行而永远拒绝它。
        coverStageStartMs = deadline
        actionWaitStartMs = platform.nowMs()
        _state.update { it.copy(coverHolding = false, coverRetryAvailable = false, warning = null,
            instruction = "下一步：${coverSequence[coverIndex].label}") }
    }

    fun observeCover(time: Long, face: FaceMetrics?, quality: Boolean, step: ScreeningStep) {
        with(host) {
            var current = _state.value
            val learn = step != ScreeningStep.COVER || coverIndex == 0 || coverSequence.getOrNull(coverIndex)?.covered == null
            val observation = coverDetector.observe(time, face, quality, learn,
                tolerateSingleFlicker = step == ScreeningStep.COVER && current.coverHolding) ?: return
            if (step != ScreeningStep.COVER || current.step != step || current.guidePending || current.reflectionPreparing) return
            if (current.coverHolding) {
                val held = current.coverMarks.lastOrNull() ?: return
                val deadline = coverStageStartMs + coverSequence[coverIndex - 1].holdMs
                if (observation.covered == held.covered) {
                    if (observation.sinceMs - lastHeldEvidenceMs > CoverDetector.MAX_FRAME_GAP_MS) {
                        coverHoldJob?.cancel()
                        retryHeldAction("识别曾中断，请重新保持：${held.label}", time)
                    } else lastHeldEvidenceMs = time
                    return
                }
                if (observation.sinceMs < deadline || deadline - lastHeldEvidenceMs > CoverDetector.MAX_FRAME_GAP_MS) {
                    coverHoldJob?.cancel()
                    retryHeldAction("保持时间不足，请重新${coverSequence[coverIndex - 1].label}", time)
                    return
                }
                coverHoldJob?.cancel()
                completeHold(deadline)
                current = _state.value
            }
            val action = coverSequence.getOrNull(coverIndex) ?: return
            if (observation.covered != action.covered || observation.sinceMs < coverStageStartMs) return
            val release = action.uncovered?.let { observation.releasedAtMs[it] }
            val eventTime = release?.takeIf { it >= coverStageStartMs } ?: observation.sinceMs
            acceptCover(eventTime, observation.confirmedAtMs)
        }
    }

    private fun acceptCover(eventTime: Long, confirmedAt: Long) = with(host) {
            val current = _state.value
            val action = coverSequence.getOrNull(coverIndex) ?: return@with
            if (current.step != ScreeningStep.COVER || current.coverHolding) return@with
            val marks = current.coverMarks + CoverMark(action.label, eventTime, action.uncovered, action.covered,
                source = "CAMERA", confirmedAtMs = confirmedAt)
            platform.feedback(ScreeningFeedbackCue.ANSWER)
            coverIndex++
            // 进度条从动作证据首帧起算，确认延迟不会额外拖慢流程；用户看到的是剩余保持进度。
            coverStageStartMs = eventTime
            lastHeldEvidenceMs = confirmedAt
            _state.update { it.copy(coverMarks = marks, coverHolding = action.holdMs > 0,
                coverRetryAvailable = false, instruction = "保持：${action.label}", warning = null) }
            coverHoldJob?.cancel()
            coverHoldJob = scope.launch {
                if (coverIndex >= coverSequence.size) {
                    // 精简三环节（看近 → 看远 → 4 步动态遮盖），完成后直接结算，删去追视环节。
                    helpSession.delay(StrabismusProtocol.REFIX_SEARCH_MS + 150L)
                    if (_state.value.step == ScreeningStep.COVER) {
                        if (retryMissingRelease()) return@launch
                        _state.update { it.copy(coverHolding = false) }
                        platform.setExposureLocked(false)
                        val near = nearAnalysis?.await()
                        val far = farAnalysis?.await()
                        if (isActive && _state.value.step == ScreeningStep.COVER && !_state.value.stabilityInterrupted)
                            finish(near,far)
                    }
                } else {
                    helpSession.delay((action.holdMs - (platform.nowMs() - eventTime)).coerceAtLeast(0L))
                    val deadline = coverStageStartMs + action.holdMs
                    // 截止点恰遇单帧反常时等一帧验证，保持中途真正松手仍从首帧判定。
                    val conflictUntil = deadline + CoverDetector.MAX_FRAME_GAP_MS
                    while (coverDetector.awaitingConflictingFrame && platform.nowMs() < conflictUntil) helpSession.delay(50)
                    if (_state.value.step == ScreeningStep.COVER && _state.value.coverMarks.size == marks.size && _state.value.coverHolding) {
                        if (coverDetector.matchesCover(action.covered, platform.nowMs())) completeHold(deadline)
                        else retryHeldAction("保持证据暂时中断，请重新${action.label}", platform.nowMs())
                    }
                }
            }
    }

    fun startPursuit() {
        with(host) {
            resetGazeWindow()
            stepStartMs = platform.nowMs()
            _state.update { it.copy(step = ScreeningStep.PURSUIT, guidePending = true, secondsLeft = StrabismusProtocol.PURSUIT_SECONDS, pursuitMaxDeg = null,
                instruction = guideCue(ScreeningStep.PURSUIT), warning = null) }

        }
    }

    fun beginFixation() = with(host) {
        diagnostics.start()
        stepStartMs = platform.nowMs()
        nearSymStartMs = stepStartMs
        nearSymFrames.clear(); nearSymTicks.clear()
        faceCenterBaseline = null
        renderedTargets.clear()
        platform.setExposureLocked(true)
        reflectionCode.begin(ScreeningStep.FIXATION)
        _state.update { it.copy(secondsLeft = StrabismusProtocol.FIXATION_SECONDS,
            instruction = "盯住中央红绿准星，保持约 ${StrabismusProtocol.DISTANCE_CM.toInt()} 厘米不动。", warning = null) }
        runTimedStep(StrabismusProtocol.FIXATION_SECONDS) {
            checkLights(far = false)
        }
    }

    fun reportGazeTarget(xPx: Float, yPx: Float) {
        with(host) {
            val s = _state.value
            val display = platform.display
            if (!xPx.isFinite() || !yPx.isFinite() || xPx <= 0f || yPx <= 0f ||
                xPx >= display.widthPixels || yPx >= display.heightPixels) return
            val now = platform.nowMs()
            diagnostics.reportTarget(s.step, xPx, yPx, now)
            if (s.guidePending || s.stabilityInterrupted || s.step !in setOf(ScreeningStep.FIXATION, ScreeningStep.FAR_FIXATION, ScreeningStep.COVER, ScreeningStep.PURSUIT)) return
            val point = GazePoint(xPx / display.widthPixels, yPx / display.heightPixels)
            renderedTargets.addLast(ScreeningEngine.RenderedTarget(now, s.step, point))
            while (renderedTargets.isNotEmpty() && renderedTargets.first().timeMs < now - 2_000L) renderedTargets.removeFirst()
        }
    }

    fun resetGazeWindow() {
        with(host) {
            gazeBadSinceMs = null; lastGazeFrameMs = 0L; lastPursuitCheckMs = 0L; pursuitFollowing = null
            _state.update { it.copy(gazeWarning = null) }
        }
    }

    fun runTimedStep(seconds: Int, after: suspend () -> Unit) {
        with(host) {
            timer?.cancel()
            timer = scope.launch {
                while (isActive) {
                    val elapsed = ((platform.nowMs() - stepStartMs).coerceAtLeast(0L) / 1_000f).coerceAtMost(seconds.toFloat())
                    val target = if (_state.value.step == ScreeningStep.PURSUIT) StrabismusProtocol.pursuitTarget(elapsed).let { it.first to it.second }
                        else 1f to 0f
                    _state.update { it.copy(secondsLeft = kotlin.math.ceil(seconds - elapsed).toInt().coerceAtLeast(0), targetX = target.first, targetY = target.second) }
                    if (elapsed >= seconds) break
                    helpSession.delay(50)
                }
                if (isActive) after()
            }
        }
    }

    fun reportPursuitCapacity(maxXDeg: Float, maxYDeg: Float) {
        with(host) {
            if (!maxXDeg.isFinite() || !maxYDeg.isFinite() || maxXDeg <= 0f || maxYDeg <= 0f) return
            val previous = _state.value.pursuitMaxDeg
            if (previous == null || abs(previous.first - maxXDeg) > 0.1f || abs(previous.second - maxYDeg) > 0.1f)
                _state.update { it.copy(pursuitMaxDeg = maxXDeg to maxYDeg) }
        }
    }

    fun coverRemainingMs(): Long = with(host) { if (_state.value.step != ScreeningStep.COVER) 0L else
        ((coverSequence.getOrNull(coverIndex - 1)?.holdMs ?: 0L) - (platform.nowMs() - coverStageStartMs)).coerceAtLeast(0L)
    }
}
