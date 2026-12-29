package com.zkyjss.eyeproject.feature.services

import com.zkyjss.eyeproject.core.model.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 视标作答计时从界面回报「已画出」时开始（借鉴同学工程的呈现确认）；没有回报时仍按发出时刻计。 */
class DryEyeTimingTest {
    private class Platform(private val time: () -> Long) : ScreeningPlatform {
        override val display = DisplayGeometry(1080, 2400, 420f, 420f)
        var onFrame: ((FaceLandmarkFrame) -> Unit)? = null
        override fun nowMs() = time()
        override fun epochMs() = time()
        override fun cameraGeometry(width: Int, height: Int) = CameraGeometry(width, height, 400f)
        override fun startCamera(onFrame: (FaceLandmarkFrame) -> Unit, onError: (Throwable) -> Unit) { this.onFrame = onFrame }
        override fun stopCamera() { onFrame = null }
        override fun startLight(onLux: (Float) -> Unit) = false
        override fun feedback(cue: ScreeningFeedbackCue) = Unit
        override suspend fun saveRecord(name: String, json: String) = Unit
        override suspend fun compareHistory(state: ScreeningState, assessment: ScreeningAssessment) = emptyList<String>()
    }

    /** 约 35 cm、双眼可见、头位端正的相机帧（虹膜 13.37 px、焦距 400 px）。 */
    private fun frame(now: Long): FaceLandmarkFrame {
        val eye = EyeLandmarks("LEFT", listOf(Point2f(0f, 0f), Point2f(20f, -10f), Point2f(60f, -10f), Point2f(80f, 0f),
            Point2f(60f, 10f), Point2f(20f, 10f)), listOf(Point2f(40f, 0f)), 13.37f)
        return FaceLandmarkFrame(listOf(FaceMetrics(BoundingBox(0f, 0f, 300f, 300f), eye, eye, headPose = HeadPoseEstimate(0f, 0f, 0f))),
            400, 400, now, 0, 30f, 150f, now)
    }

    @Test fun blinkFramesCannotMoveTheDistanceOrRefreshItsAge() = runTest {
        val platform = Platform { 1_000 + testScheduler.currentTime }
        val engine = DryEyeEngine(platform, backgroundScope)
        engine.skipProfile()
        engine.startMonitoring()
        suspend fun feed(closed: Boolean, count: Int) {
            repeat(count) {
                val normal = frame(platform.nowMs())
                val face = normal.faces.single()
                val open = face.leftEye!!
                val eye = if (!closed) open else open.copy(
                    earPoints = open.earPoints.map { Point2f(it.x, 0f) }, irisDiameterPx = 24f)
                platform.onFrame?.invoke(normal.copy(faces = listOf(face.copy(leftEye = eye, rightEye = eye))))
                advanceTimeBy(50)
                runCurrent()
            }
        }
        feed(false, 16)
        val stable = engine.uiState.value.distanceCm
        assertTrue(stable in 34f..36f)
        feed(true, 4)
        assertEquals(stable, engine.uiState.value.distanceCm)
        feed(false, 5)
        assertEquals(stable, engine.uiState.value.distanceCm)
        feed(true, 12)
        assertEquals(0f, engine.uiState.value.distanceCm)
        assertFalse(engine.uiState.value.gateReady)
        engine.close()
    }

    @Test fun wateringMusicStaysInTheActiveStage() {
        val ready = DryEyeTestUiState(phase = DryEyePhase.Natural)
        assertFalse(ready.playWateringMusic)
        val watered = ready.copy(wateredThisStage = true)
        assertTrue(watered.playWateringMusic)
        assertTrue(watered.copy(lastAnswerCorrect = false).playWateringMusic)
        assertFalse(watered.copy(paused = true).playWateringMusic)
        assertFalse(watered.copy(phase = DryEyePhase.OpenCue).playWateringMusic)
        assertFalse(watered.copy(phase = DryEyePhase.Result).playWateringMusic)
    }

    @Test fun timeLimitStartsWhenTheOptotypeIsDrawn() = runTest {
        val platform = Platform { 1_000 + testScheduler.currentTime }
        val engine = DryEyeEngine(platform, backgroundScope)
        engine.skipProfile(); engine.startMonitoring()
        backgroundScope.launch { while (true) { platform.onFrame?.invoke(frame(platform.nowMs())); delay(33) } }
        advanceTimeBy(1_500); runCurrent()
        engine.startTest(); engine.confirmPracticeGuide(); runCurrent()
        val first = engine.uiState.value
        assertTrue(first.trialVisible, "练习开始后出第一题")
        assertTrue(first.distanceCm in 34f..36f && first.gateReady)
        assertEquals(35f, DryEyeProtocol.TARGET_DISTANCE_CM)
        assertEquals(8, DryEyeProtocol.PRACTICE_SECONDS)
        assertEquals(500L, DryEyeProtocol.INTER_TRIAL_MS)

        assertTrue(first.instruction.contains(ScreeningInstructions.trialCue))
        assertEquals(ScreeningInstructions.practiceCue, dryEyeHelp(first).cue)
        assertTrue(dryEyeHelp(first).cue.contains("「看不清」"))
        // 界面 200 ms 后才画出，作答时限应从画出时起算。
        advanceTimeBy(200); engine.markTrialPresented(first.trialId, platform.nowMs()); runCurrent()
        engine.markTrialPresented(first.trialId - 1, platform.nowMs()) // 旧题号回报被忽略
        advanceTimeBy(DryEyeProtocol.TRIAL_TIMEOUT_MS - 50L); runCurrent()
        assertEquals(first.trialId, engine.uiState.value.trialId)
        assertTrue(engine.uiState.value.trialVisible)
        advanceTimeBy(100); runCurrent()
        assertFalse(engine.uiState.value.trialVisible && engine.uiState.value.trialId == first.trialId, "画出后满时限超时")

        // 下一题界面一直不回报：仍在发出后满时限结束，不会无限等待
        advanceTimeBy(400); runCurrent()
        assertFalse(engine.uiState.value.trialVisible, "超时后也留足题间间隔")
        assertFalse(engine.uiState.value.playWateringMusic)
        advanceTimeBy(50); runCurrent()
        val second = engine.uiState.value
        assertTrue(second.trialVisible && second.trialId == first.trialId + 1)
        advanceTimeBy(DryEyeProtocol.TRIAL_TIMEOUT_MS + 50L); runCurrent()
        assertFalse(engine.uiState.value.trialVisible && engine.uiState.value.trialId == second.trialId)
        engine.close()
    }

    @Test fun gestureAnswersTheRenderedPracticeQuestionOnlyOnce() = runTest {
        val platform = Platform { 1_000 + testScheduler.currentTime }
        val engine = DryEyeEngine(platform, backgroundScope)
        engine.skipProfile(); engine.startMonitoring()
        backgroundScope.launch { while (true) { platform.onFrame?.invoke(frame(platform.nowMs())); delay(33) } }
        advanceTimeBy(1_500); runCurrent()
        engine.startTest(); engine.confirmPracticeGuide(); runCurrent()
        val first = engine.uiState.value
        assertTrue(first.trialVisible)

        fun sample(direction: Int) {
            val now = platform.nowMs()
            engine.gestureSample(direction, now, now)
            advanceTimeBy(90); runCurrent()
        }
        repeat(3) { sample(-1) }
        repeat(3) { sample(first.direction) }
        assertTrue(engine.uiState.value.trialVisible, "界面尚未回报呈现")
        engine.markTrialPresented(first.trialId, platform.nowMs()); runCurrent()
        repeat(3) { sample(first.direction) }
        assertEquals(true, engine.uiState.value.lastAnswerCorrect)
        assertFalse(engine.uiState.value.trialVisible)
        assertTrue(engine.uiState.value.playWateringMusic)
        repeat(18) {
            val s = engine.uiState.value
            if (s.trialVisible) engine.markTrialPresented(s.trialId, platform.nowMs())
            sample(first.direction)
        }
        assertEquals(first.trialId + 1, engine.uiState.value.trialId)
        assertTrue(engine.uiState.value.trialVisible, "持续举手不能自动回答下一题")
        engine.close()
    }

    @Test fun reviewingHelpFreezesTheCurrentQuestionAndSampling() = runTest {
        val platform = Platform { 1_000 + testScheduler.currentTime }
        val engine = DryEyeEngine(platform, backgroundScope)
        engine.skipProfile(); engine.startMonitoring()
        backgroundScope.launch { while (true) { platform.onFrame?.invoke(frame(platform.nowMs())); delay(33) } }
        advanceTimeBy(1_500); runCurrent()
        engine.startTest(); engine.confirmPracticeGuide(); runCurrent()
        val first = engine.uiState.value
        engine.markTrialPresented(first.trialId, platform.nowMs()); runCurrent()
        advanceTimeBy(500); runCurrent()
        val before = engine.uiState.value
        engine.setHelpPresented(true)
        advanceTimeBy(8_000); runCurrent()
        assertEquals(before, engine.uiState.value, "查看说明不推进计时、题目与质量状态")
        engine.setHelpPresented(false)
        advanceTimeBy(DryEyeProtocol.TRIAL_TIMEOUT_MS - 600L); runCurrent()
        assertTrue(engine.uiState.value.trialVisible && engine.uiState.value.trialId == first.trialId)
        advanceTimeBy(150); runCurrent()
        assertFalse(engine.uiState.value.trialVisible && engine.uiState.value.trialId == first.trialId)
        assertFalse(engine.uiState.value.paused, "恢复相机不会把查看演示误判为丢失双眼")
        engine.close()
    }

    /** 方案二：看不到双眼持续 1 秒即暂停（计时冻结、收起视标），恢复后点「继续」才接着计时。 */
    @Test fun lostEyesPauseTheTimerUntilTheUserContinues() = runTest {
        val platform = Platform { 1_000 + testScheduler.currentTime }
        val engine = DryEyeEngine(platform, backgroundScope)
        engine.skipProfile(); engine.startMonitoring()
        var eyes = true
        backgroundScope.launch {
            while (true) {
                val now = platform.nowMs()
                platform.onFrame?.invoke(if (eyes) frame(now) else FaceLandmarkFrame(emptyList(), 400, 400, now, 0, 30f, 150f, now))
                delay(33)
            }
        }
        advanceTimeBy(1_500); runCurrent()
        engine.startTest(); engine.confirmPracticeGuide(); runCurrent()
        advanceTimeBy(3_000); runCurrent()
        val before = engine.uiState.value.remainingSeconds
        eyes = false
        advanceTimeBy(1_400); runCurrent()
        val paused = engine.uiState.value
        assertTrue(paused.paused, "看不到双眼 1 秒后暂停")
        assertFalse(paused.trialVisible, "暂停时不出题")
        advanceTimeBy(5_000); runCurrent()
        assertEquals(paused.remainingSeconds, engine.uiState.value.remainingSeconds, "暂停期间计时不走")
        engine.resumeFromPause(); runCurrent()
        assertTrue(engine.uiState.value.paused, "还没恢复正常时点继续无效")
        eyes = true
        advanceTimeBy(1_000); runCurrent()
        engine.resumeFromPause(); advanceTimeBy(200); runCurrent()
        assertFalse(engine.uiState.value.paused)
        assertTrue(engine.uiState.value.remainingSeconds <= before, "继续后接着原来的时间倒数")
        advanceTimeBy(1_000); runCurrent()
        assertTrue(engine.uiState.value.trialVisible, "继续后接着出题")
        engine.close()
    }
    @Test fun formalHelpIncludesTheSelectedDurationAndManualConfirmation() {
        assertEquals("4 秒", ScreeningInstructions.trialWindow)
        for (duration in listOf(DryEyeProtocol.NATURAL_SECONDS, DryEyeProtocol.EXTENDED_NATURAL_SECONDS)) {
            val state = DryEyeTestUiState(phase = DryEyePhase.FormalGuide, naturalSeconds = duration)
            val cue = dryEyeHelp(state).cue
            assertEquals(ScreeningInstructions.formalCue(duration), cue)
            assertTrue(cue.contains("$duration 秒"))
            assertTrue(cue.contains("${DryEyeProtocol.OPEN_SECONDS} 秒"))
            assertTrue(cue.contains(ScreeningInstructions.trialWindow))
            assertTrue(cue.contains("我明白了"))
        }
    }

    @Test fun openPhaseStartsAfterTheVisualCue() = runTest {
        val platform = Platform { 1_000 + testScheduler.currentTime }
        val engine = DryEyeEngine(platform, backgroundScope)
        engine.skipProfile()
        engine.startMonitoring()
        backgroundScope.launch {
            while (true) { platform.onFrame?.invoke(frame(platform.nowMs())); delay(33) }
        }
        advanceTimeBy(1_500)
        engine.startTest()
        engine.confirmPracticeGuide()
        advanceTimeBy(DryEyeProtocol.PRACTICE_SECONDS * 1_000L)
        runCurrent()
        assertEquals(DryEyePhase.FormalGuide, engine.uiState.value.phase)
        engine.confirmFormalGuide()
        advanceTimeBy(3_000 + DryEyeProtocol.NATURAL_SECONDS * 1_000L)
        runCurrent()
        assertEquals(DryEyePhase.OpenCue, engine.uiState.value.phase)
        assertFalse(engine.uiState.value.trialVisible)
        assertEquals("下面${DryEyeProtocol.OPEN_SECONDS}s请尽量保持睁眼", engine.uiState.value.instruction)
        assertEquals("下面${DryEyeProtocol.OPEN_SECONDS}秒请尽量保持睁眼", ScreeningInstructions.openTransitionSpeech)
        assertTrue(dryEyeHelp(engine.uiState.value).cue.contains("我明白了"))
        // 等待用户点击「我明白了」确认进入持续睁眼阶段。
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(DryEyePhase.OpenCue, engine.uiState.value.phase)
        engine.confirmOpenCue()
        runCurrent()
        assertEquals(DryEyePhase.Open, engine.uiState.value.phase)
        assertEquals(DryEyeProtocol.OPEN_SECONDS, engine.uiState.value.remainingSeconds)
        assertTrue(engine.uiState.value.trialVisible)
        advanceTimeBy(DryEyeProtocol.OPEN_SECONDS * 1_000L - 100L)
        runCurrent()
        assertEquals(1, engine.uiState.value.remainingSeconds)
        advanceTimeBy(100)
        runCurrent()
        assertEquals(DryEyePhase.Result, engine.uiState.value.phase)
        engine.close()
    }

}
