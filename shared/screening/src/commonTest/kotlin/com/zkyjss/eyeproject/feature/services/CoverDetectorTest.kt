package com.zkyjss.eyeproject.feature.services

import com.zkyjss.eyeproject.core.model.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class CoverDetectorTest {
    private fun face(left: Float = 60f, right: Float = 60f, closed: Boolean = false, leftClosed: Boolean = false, rightClosed: Boolean = false): FaceMetrics {
        fun eye(label: String): EyeLandmarks {
            val h = if (closed || label == "LEFT" && leftClosed || label == "RIGHT" && rightClosed) 0f else 10f
            return EyeLandmarks(label, listOf(Point2f(0f, 0f), Point2f(20f, -h), Point2f(60f, -h),
                Point2f(80f, 0f), Point2f(60f, h), Point2f(20f, h)), listOf(Point2f(40f, 0f)), 14.2f)
        }
        fun optical(contrast: Float) = OpticalEyeMeasurement(null, null, 14.2f, 0f, 0f,
            "无可靠反光点", irisVisibilityContrast = contrast)
        return FaceMetrics(BoundingBox(0f, 0f, 300f, 300f), eye("LEFT"), eye("RIGHT"), optical(left), optical(right), HeadPoseEstimate(0f, 0f, 0f))
    }

    @Test fun usesPixelsAndBackdatesStableDetectionWithoutDependingOnGlints() {
        val detector = CoverDetector()
        repeat(6) { detector.observe(it * 100L, face(), true, learn = true) }
        detector.resetCandidate()
        repeat(4) { assertNull(detector.observe(1_000L + it * 100L, face(right = 0f), true, false)) }
        val observed = assertNotNull(detector.observe(1_400L, face(right = 0f), true, false))
        assertEquals(VisionEye.RIGHT, observed.covered)
        assertEquals(1_000L, observed.sinceMs, "用持续证据的第一帧，不用晚到的确认时刻")
        assertEquals(1_400L, observed.confirmedAtMs)
        assertTrue(detector.matchesCover(VisionEye.RIGHT, 1_400L))
        assertFalse(detector.matchesCover(VisionEye.RIGHT, 2_000L), "超过半秒的相机断流不能完成保持")
    }

    @Test fun doesNotTreatBlinksLostFacesOrBothEyesHiddenAsCover() {
        val detector = CoverDetector()
        repeat(6) { detector.observe(it * 100L, face(), true, true) }
        for (bad in listOf(null, face(closed = true), face(0f, 0f))) {
            detector.resetCandidate()
            repeat(10) { assertNull(detector.observe(2_000L + it * 100L, bad, true, false)) }
        }
        detector.resetCandidate()
        repeat(10) { assertNull(detector.observe(4_000L + it * 100L, face(right = 0f), false, false)) }
        detector.resetCandidate()
        assertNull(detector.observe(6_000L, face(right = 0f), true, false))
        assertNull(detector.observe(6_500L, face(right = 0f), true, false), "长帧间隔重新累计证据")
    }

    @Test fun coveredEyeCanLoseItsOpenLandmarksButTheOtherEyeMustStayVisible() {
        val detector = CoverDetector()
        repeat(6) { detector.observe(it * 100L, face(), true, true) }
        detector.resetCandidate()
        repeat(7) { assertNull(detector.observe(1_000L + it * 100L, face(right = 0f, rightClosed = true), true, false)) }
        assertEquals(VisionEye.RIGHT, detector.observe(1_700L, face(right = 0f, rightClosed = true), true, false)?.covered)
        detector.resetCandidate()
        repeat(10) { assertNull(detector.observe(3_000L + it * 100L, face(left = 0f, right = 0f, rightClosed = true), true, false)) }
    }

    @Test fun threeFpsAndWeakButMeasurableIrisContrastCanStillConfirmCover() {
        val detector = CoverDetector()
        repeat(6) { detector.observe(it * 100L, face(left = 9f, right = 10f), true, true) }
        assertTrue(detector.hasBaseline)
        detector.resetCandidate()
        repeat(2) { assertNull(detector.observe(1_000L + it * 333L, face(left = 9f, right = 0f), true, false)) }
        val result = assertNotNull(detector.observe(1_666L, face(left = 9f, right = 0f), true, false))
        assertEquals(VisionEye.RIGHT, result.covered)
        assertEquals(1_000L, result.sinceMs)
    }

    @Test fun shortUnilateralBlinkAndGlobalDimmingAreNotCover() {
        val detector = CoverDetector()
        repeat(6) { detector.observe(it * 100L, face(), true, true) }
        detector.resetCandidate()
        repeat(5) { assertNull(detector.observe(1_000L + it * 100L, face(right = 0f, rightClosed = true), true, false)) }
        detector.observe(1_500L, face(), true, false)
        detector.resetCandidate()
        repeat(10) { assertNull(detector.observe(2_000L + it * 100L, face(10f, 10f), true, false)) }
    }

    @Test fun partialCoverCannotPolluteTheOpenBaselineAndSingleBadFrameDoesNotEraseEvidence() {
        val detector = CoverDetector()
        repeat(6) { detector.observe(it * 100L, face(), true, true) }
        detector.resetCandidate()
        repeat(5) { detector.observe(1_000L + it * 100L, face(right = 20f), true, true) }
        assertTrue(detector.matchesCover(VisionEye.RIGHT, 1_400L))
        assertNull(detector.observe(1_500L, null, false, false))
        assertTrue(detector.matchesCover(VisionEye.RIGHT, 1_500L))
        assertFalse(detector.matchesCover(VisionEye.RIGHT, 2_000L), "旧证据超过容差后不可放行")
    }

    private data class Session(val engine: ScreeningEngine, val feed: (FaceMetrics?) -> Unit)

    private fun TestScope.cameraSession(kind: ScreeningKind): Session {
        var onFrame: ((FaceLandmarkFrame) -> Unit)? = null
        val platform = object : ScreeningPlatform {
            override val display = if (kind == ScreeningKind.PRESBYOPIA) DisplayGeometry(1080, 2400, 420f, 420f)
                else DisplayGeometry(400, 800, 160f, 160f)
            override fun nowMs() = 1_000L + testScheduler.currentTime
            override fun epochMs() = nowMs()
            override fun cameraGeometry(width: Int, height: Int) = CameraGeometry(width, height, 400f)
            override fun startCamera(listener: (FaceLandmarkFrame) -> Unit, onError: (Throwable) -> Unit) { onFrame = listener }
            override fun stopCamera() = Unit
            override fun startLight(onLux: (Float) -> Unit) = false
            override suspend fun saveRecord(name: String, json: String) = Unit
            override suspend fun compareHistory(state: ScreeningState, assessment: ScreeningAssessment) = emptyList<String>()
        }
        val engine = ScreeningEngine(platform, backgroundScope)
        engine.configure(kind)
        engine._state.value = engine.state.value.copy(step =
            if (kind == ScreeningKind.STRABISMUS) ScreeningStep.FIXATION else ScreeningStep.ENVIRONMENT)
        engine.startCamera()
        return Session(engine) { sample ->
            val now = platform.nowMs()
            onFrame!!(FaceLandmarkFrame(listOfNotNull(sample), 400, 400, now, 0L, 10f, 150f, now))
        }
    }

    private suspend fun TestScope.readyCoverSession(): Session {
        val session = cameraSession(ScreeningKind.STRABISMUS)
        val engine = session.engine
        feedFor(session, face(), 800L)
        engine.startCover(); engine.confirmGuide()
        assertFalse(engine.state.value.guidePending)
        assertFalse(engine.state.value.reflectionPreparing)
        feedFor(session, face(), 600L)
        return session
    }

    private suspend fun TestScope.feedFor(session: Session, sample: FaceMetrics?, duration: Long) {
        repeat((duration / 100).toInt()) { session.feed(sample); runCurrent(); advanceTimeBy(100); runCurrent() }
    }


    private fun atDistance(face: FaceMetrics, irisPx: Float) = face.copy(
        leftEye = face.leftEye?.copy(irisDiameterPx = irisPx),
        rightEye = face.rightEye?.copy(irisDiameterPx = irisPx),
    )

    @Test fun recheckDistanceAfterInstructionsAndBeforeFarCountdown() = runTest {
        val session = cameraSession(ScreeningKind.STRABISMUS)
        val engine = session.engine
        engine._state.value = engine.state.value.copy(step = ScreeningStep.ENVIRONMENT)
        fun at(cm: Float) = atDistance(face(), 400f * 1.17f / cm)
        feedFor(session, at(37.67f), 1_000)
        engine.begin()
        assertEquals(ScreeningStep.ENVIRONMENT, engine.state.value.step)
        assertEquals("手机拿近至33cm", engine.state.value.alignmentDistanceCue())
        feedFor(session, at(33f), 900)
        engine.begin()
        assertEquals(3, engine.state.value.alignmentCountdown)
        feedFor(session, at(37.67f), 3_200)
        assertEquals(ScreeningStep.ENVIRONMENT, engine.state.value.step)
        assertEquals(0, engine.state.value.alignmentCountdown)
        assertNull(engine.diagnostics.sessionId)
        feedFor(session, at(33f), 900)
        engine.begin()
        feedFor(session, at(33f), 3_200)
        assertEquals(ScreeningStep.FIXATION, engine.state.value.step)
        assertFalse(engine.state.value.guidePending)
        // 本测试没有提供光码图像，直接从看远引导验证该段的测距。
        engine.timer?.cancel()
        engine.startFarFixation()
        assertEquals(ScreeningStep.FAR_FIXATION, engine.state.value.step)
        feedFor(session, at(38.52f), 400)
        engine.confirmGuide()
        assertTrue(engine.state.value.guidePending)
        assertEquals(0L, engine.farSymStartMs)
        feedFor(session, at(33f), 900)
        // 就位后等用户确认，预演不能启动光码、计时或采集。
        assertEquals(-1, engine.symmetricChip())
        assertEquals(0L, engine.farSymStartMs)
        engine.confirmGuide()
        assertFalse(engine.state.value.guidePending || engine.state.value.farWaiting)
        assertTrue(engine.farSymStartMs > 0L)
        feedFor(session, at(38.52f), 1_900)
        assertTrue(engine.state.value.stabilityInterrupted)
        assertFalse(engine.state.value.stabilityReady)
        val firstStart = engine.farSymStartMs
        feedFor(session, at(33f), 1_300)
        assertFalse(engine.state.value.stabilityInterrupted)
        assertFalse(engine.state.value.guidePending || engine.state.value.farWaiting)
        assertTrue(engine.farSymStartMs > firstStart)
        assertEquals(8, engine.state.value.secondsLeft)
        engine.close()
    }

    @Test fun coverGuideRequiresCurrentFramesEvenAfterSuccessfulFarFixation() = runTest {
        val session = cameraSession(ScreeningKind.STRABISMUS)
        val engine = session.engine
        feedFor(session, face(), 800)
        engine.startCover()
        advanceTimeBy(900)
        engine.confirmGuide()
        assertTrue(engine.state.value.guidePending)
        feedFor(session, face(), 400)
        engine.confirmGuide()
        assertTrue(engine.state.value.guidePending)
        feedFor(session, face(), 400)
        engine.confirmGuide()
        assertFalse(engine.state.value.guidePending)
        engine.close()
    }

    @Test fun presbyopiaRequiresTheCorrectCoverAndDiscardsAnExposedOptotype() = runTest {
        val session = cameraSession(ScreeningKind.PRESBYOPIA)
        val engine = session.engine
        val both = atDistance(face(), 11.7f)
        val leftHidden = atDistance(face(left = 0f, leftClosed = true), 11.7f)
        val rightHidden = atDistance(face(right = 0f, rightClosed = true), 11.7f)
        feedFor(session, both, 1_400)
        engine.begin()
        engine.confirmGlasses()
        engine.confirmGuide()
        engine.readyForNearEye()
        feedFor(session, rightHidden, 1_200)
        assertTrue(engine.state.value.nearAwaitingEyeReady)
        assertFalse(engine.state.value.trialVisible)
        feedFor(session, leftHidden, 2_000)
        assertTrue(engine.state.value.presbyopiaCoverReady)
        assertTrue(engine.state.value.trialVisible)
        val first = engine.state.value
        engine.markTrialPresented(first.trialId, 1_000L + testScheduler.currentTime)
        feedFor(session, leftHidden, 500)
        engine.answer(first.direction)
        feedFor(session, leftHidden, 300)
        val previous = engine.state.value.answers
        assertEquals(1, previous.size)
        val interrupted = engine.state.value
        val shown = interrupted.trialId
        engine.markTrialPresented(shown, 1_000L + testScheduler.currentTime)
        // 短暂单帧抖动不误中断；持续明确松手露出双眼 ≥ 900 ms 才判遮盖中断。
        feedFor(session, both, 100)
        assertTrue(engine.state.value.trialVisible)
        feedFor(session, both, 1_500)
        assertFalse(engine.state.value.trialVisible)
        engine.answer(0)
        assertEquals(previous, engine.state.value.answers)
        assertTrue(engine.state.value.nearRetryRequired)
        feedFor(session, leftHidden, 2_000)
        assertFalse(engine.state.value.nearRetryRequired)
        assertEquals(1, engine.state.value.trialIndex)
        assertEquals(interrupted.visionLevel, engine.state.value.visionLevel)
        assertEquals(interrupted.visionEye, engine.state.value.visionEye)
        assertEquals(previous, engine.state.value.answers)
        assertNotEquals(interrupted.direction, engine.state.value.direction)
        assertTrue(engine.state.value.trialVisible)
        assertNotEquals(shown, engine.state.value.trialId)
        engine.close()
    }

    @Test fun pushStartsWithBothEyesAndNeedsNoCover() = runTest {
        val session = cameraSession(ScreeningKind.PRESBYOPIA)
        val engine = session.engine
        feedFor(session, face(), 800)
        engine.startPushUp()
        engine.confirmGuide()
        feedFor(session, atDistance(face(), 9f), 1_600)
        engine.startPushTrial()
        assertEquals(VisionEye.BOTH, engine.state.value.visionEye)
        assertEquals(PushStage.APPROACH, engine.state.value.pushStage)
        feedFor(session, atDistance(face(), 9f), 1_800)
        assertEquals(PushStage.APPROACH, engine.state.value.pushStage)
        engine.close()
    }

    private fun rightEyeAt(cm: Float) =
        atDistance(face().copy(leftEye = null, leftOptical = null), 400f * 1.17f / cm)

    private suspend fun TestScope.pushTrialAt(
        cm: Float,
        session: Session = cameraSession(ScreeningKind.PRESBYOPIA),
    ): Session {
        val engine = session.engine
        if (engine.state.value.step == ScreeningStep.ENVIRONMENT) {
            feedFor(session, face(), 800)
            engine.startPushUp()
            engine.confirmGuide()
        }
        feedFor(session, atDistance(face(), 400f * 1.17f / 42f), 1_600)
        engine.startPushTrial()
        assertEquals(PushStage.APPROACH, engine.state.value.pushStage)
        // 从 42 cm 缓慢移近，停稳后再测试丢帧或点按。
        for (i in 1..100) feedFor(session, atDistance(face(), 400f * 1.17f / (42f + (cm - 42f) * i / 100f)), 100)
        feedFor(session, atDistance(face(), 400f * 1.17f / cm), 1_200)
        if (cm >= 12f) assertTrue(engine.state.value.pushDistanceReady)
        return session
    }

    @Test fun nearIrisEdgesCanRecoverMissingScleraButNotClosedOrClippedEyes() = runTest {
        val session = pushTrialAt(18f)
        val measured = rightEyeAt(18f)
        val visible = measured.rightEye!!.copy(irisPoints = listOf(Point2f(40f, 38f)),
            refinedIrisDiameterPx = 400f * 1.17f / 18f)
        val edge = measured.copy(rightEye = visible, rightOptical = measured.rightOptical!!.copy(irisVisibilityContrast = null))
        feedFor(session, edge, 600)
        assertTrue(session.engine.state.value.pushDistanceReady)
        assertEquals(18f, session.engine.state.value.distanceCm, 0.01f)
        feedFor(session, edge.copy(rightEye = visible.copy(irisPoints = listOf(Point2f(-1f, 38f)))), 200)
        assertFalse(session.engine.state.value.pushDistanceReady)
        feedFor(session, edge.copy(rightEye = visible.copy(earPoints = visible.earPoints.map { Point2f(it.x, 0f) })), 300)
        assertFalse(session.engine.state.value.pushDistanceReady)
        feedFor(session, edge, 800)
        assertTrue(session.engine.state.value.pushDistanceReady)
        session.engine.close()
    }

    @Test fun pushBlinkFreezesOnlyDisplayAndCannotTriggerEndpoint() = runTest {
        val session = pushTrialAt(18f)
        val engine = session.engine
        val traceSize = engine.pushTrace.size
        for (blink in listOf(face(leftClosed = true), face(closed = true), face(rightClosed = true))) {
            session.feed(atDistance(blink, 400f * 1.17f / 11f))
            runCurrent()
            assertEquals(18f, engine.state.value.distanceCm, 0.01f)
            assertTrue(engine.state.value.pushDistanceReady)
            engine.markPushBlur()
            advanceTimeBy(100)
        }
        assertEquals(traceSize, engine.pushTrace.size)
        assertTrue(engine.state.value.nearPoints.isEmpty())
        assertEquals(PushStage.APPROACH, engine.state.value.pushStage)
        val close = atDistance(face(), 400f * 1.17f / 11f)
        feedFor(session, close, 300)
        assertTrue(engine.state.value.nearPoints.isEmpty())
        feedFor(session, close, 100)
        assertTrue(engine.state.value.nearPoints.single().censored)
        engine.close()
    }

    @Test fun pushLongClosureExpiresInsteadOfRefreshingDisplay() = runTest {
        val session = pushTrialAt(18f)
        feedFor(session, face(closed = true), 600)
        assertFalse(session.engine.state.value.pushDistanceReady)
        assertEquals(0f, session.engine.state.value.distanceCm)
        assertTrue(session.engine.state.value.nearPoints.isEmpty())
        session.engine.close()
    }

    @Test fun pushUsesVisibleEyeWhenOtherEyeIsLost() = runTest {
        val session = pushTrialAt(23.5f)
        val sample = rightEyeAt(21f)
        val refined = sample.copy(
            leftEye = face().leftEye!!.copy(irisPoints = listOf(Point2f(-1f, 38f)), refinedIrisDiameterPx = 36f),
            rightEye = sample.rightEye!!.copy(refinedIrisDiameterPx = 400f * 1.17f / 23.5f),
        )
        feedFor(session, refined, 1_200)
        session.engine.markPushBlur()
        assertEquals(23.5f, session.engine.state.value.nearPoints.single().distanceCm, 0.01f)
        session.engine.close()
    }

    @Test fun pushBlurCannotUsePreviousDistanceWhenCurrentFrameIsUnmeasurable() = runTest {
        val measured = rightEyeAt(23.5f)
        val outside = measured.rightEye!!.copy(irisPoints = listOf(Point2f(40f, -1f)))
        for (lost in listOf(null, measured.copy(rightEye = null), rightEyeAt(9f),
            measured.copy(rightEye = outside), measured.copy(rightOptical = null),
            measured.copy(rightOptical = measured.rightOptical!!.copy(irisVisibilityContrast = null)))) {
            val session = pushTrialAt(23.5f)
            val engine = session.engine
            feedFor(session, lost, 100)
            assertEquals(PushStage.APPROACH, engine.state.value.pushStage)
            assertFalse(engine.state.value.pushDistanceReady)
            engine.markPushBlur()
            assertEquals(PushStage.READY, engine.state.value.pushStage)
            assertTrue(engine.state.value.pushDistanceRetry)
            assertEquals(1, engine.state.value.invalidTrialCount)
            assertTrue(engine.state.value.nearPoints.isEmpty())
            engine.close()
        }
    }

    @Test fun pushBlurWaitsForQueuedFramesAndDropsReadingsFromBeforeHelp() = runTest {
        val session = pushTrialAt(23.5f)
        val engine = session.engine
        session.feed(null)
        engine.markPushBlur()
        assertTrue(engine.state.value.nearPoints.isEmpty())
        runCurrent()
        feedFor(session, rightEyeAt(17.9f), 600)
        assertTrue(engine.state.value.pushDistanceReady)
        engine.setHelpPresented(true)
        advanceTimeBy(3_000)
        engine.setHelpPresented(false)
        assertFalse(engine.state.value.pushDistanceReady)
        engine.markPushBlur()
        assertTrue(engine.state.value.nearPoints.isEmpty())
        engine.close()
    }

    @Test fun pushBlurRechecksAgeEvenWhenTheCameraStopsSendingFrames() = runTest {
        val engine = pushTrialAt(17.9f).engine
        advanceTimeBy(800); runCurrent()
        engine.markPushBlur()
        assertTrue(engine.state.value.pushDistanceRetry)
        assertTrue(engine.state.value.nearPoints.isEmpty())
        engine.close()
    }

    @Test fun closeRangeCanRecoverAfterAThreeSecondTrackingGap() = runTest {
        val session = pushTrialAt(17.9f)
        val engine = session.engine
        feedFor(session, null, 3500)
        assertEquals(PushStage.APPROACH, engine.state.value.pushStage)
        assertFalse(engine.state.value.pushDistanceReady)
        feedFor(session, rightEyeAt(15.8f), 800)
        assertTrue(engine.state.value.pushDistanceReady)
        assertTrue(engine.pushInterruptions.isEmpty())
        engine.markPushBlur()
        assertEquals(15.8f, engine.state.value.nearPoints.single().distanceCm, 0.01f)
        engine.close()
    }

    @Test fun pushRecoveryUsesOnlyNewReadingsAndRetainsPreviousTrialsOnRetry() = runTest {
        val session = pushTrialAt(23.5f)
        val engine = session.engine
        feedFor(session, null, 100)
        // 只有测试眼入镜也能恢复，旧的一秒窗口此时仍以 23.5 cm 为主。
        val recovered = rightEyeAt(17.9f).copy(leftEye = null)
        feedFor(session, recovered, 100)
        assertFalse(engine.state.value.pushDistanceReady, "单帧恢复不应复用丢失前的距离")
        feedFor(session, recovered, 300)
        assertTrue(engine.state.value.pushDistanceReady)
        engine.markPushBlur()
        val first = engine.state.value.nearPoints.single()
        assertEquals(17.9f, first.distanceCm, 0.01f)
        assertEquals(VisionEye.BOTH, first.eye)
        assertFalse(first.censored)
        engine.skipPushUp()
        assertEquals(ScreeningStep.PUSH_UP, engine.state.value.step)

        pushTrialAt(23.5f, session)
        feedFor(session, null, PresbyopiaProtocol.PUSH_DISTANCE_LOSS_MS - 200L)
        assertEquals(PushStage.APPROACH, engine.state.value.pushStage)
        feedFor(session, null, 400)
        assertTrue(engine.state.value.pushDistanceRetry)
        assertEquals(PushStage.READY, engine.state.value.pushStage)
        engine.markPushBlur()
        assertEquals(1, engine.state.value.invalidTrialCount)
        assertEquals(listOf(first), engine.state.value.nearPoints)
        val diagnosis = engine.pushInterruptions.single().toString()
        assertTrue("NO_SINGLE_FACE" in diagnosis && "lastValidCm" in diagnosis, diagnosis)
        assertEquals(1, engine.state.value.trialIndex)

        pushTrialAt(17.9f, session)
        assertFalse(engine.state.value.pushDistanceRetry)
        engine.markPushBlur()
        assertEquals(2, engine.state.value.nearPoints.size)
        assertEquals(first, engine.state.value.nearPoints.first())
        engine.close()
    }

    @Test fun twoAutomaticNearPointsMoveOnWithoutTaps() = runTest {
        val session = pushTrialAt(11.8f)
        assertEquals(PushStage.READY, session.engine.state.value.pushStage)
        assertEquals(1, session.engine.state.value.nearPoints.size)
        pushTrialAt(11.7f, session)
        val state = session.engine.state.value
        assertEquals(ScreeningStep.FLIPPER, state.step)
        assertEquals(2, state.nearPoints.size)
        assertTrue(state.nearPoints.all { it.censored && it.eye == VisionEye.BOTH && it.distanceCm == 12f })
        session.engine.close()
    }

    @Test fun stillClearRequiresALiveReadingAndOnlyFailedTrialsOfferSkip() = runTest {
        val session = pushTrialAt(11.8f)
        val engine = session.engine
        engine.skipPushUp()
        assertEquals(ScreeningStep.PUSH_UP, engine.state.value.step)
        val first = engine.state.value.nearPoints.single()
        assertTrue(first.censored)
        assertEquals(PresbyopiaProtocol.PUSH_MIN_CM, first.distanceCm)

        pushTrialAt(18f, session)
        feedFor(session, null, 100)
        engine.markPushBlur()
        assertTrue(engine.state.value.pushDistanceRetry)
        assertEquals(listOf(first), engine.state.value.nearPoints)
        val diagnosis = engine.pushInterruptions.single().toString()
        assertTrue("NO_SINGLE_FACE" in diagnosis && "lastValidCm" in diagnosis, diagnosis)
        engine.skipPushUp()
        assertEquals(ScreeningStep.FLIPPER, engine.state.value.step)
        assertFalse(engine.state.value.pushDistanceRetry)
        engine.close()
    }

    /** 用固定宽度的暗带模拟虹膜，关键点直径可独立变化。 */
    private fun patchedFace(
        hidden: VisionEye? = null,
        rawDiameter: Float = 14.2f,
        edgeWidth: Int = 14,
    ): FaceMetrics {
        val source = atDistance(face(left = if (hidden == VisionEye.LEFT) 0f else 60f,
            right = if (hidden == VisionEye.RIGHT) 0f else 60f), rawDiameter)
        val w = EyeRegion.WIDTH
        val pixels = ByteArray(w * EyeRegion.HEIGHT) { i ->
            if (i % w in (w - edgeWidth) / 2 until (w + edgeWidth) / 2) 20 else 100
        }
        val patch = EyeRegion(0, 0, 1f, pixels)
        return source.copy(
            leftOptical = source.leftOptical!!.copy(eyeRegion = patch),
            rightOptical = source.rightOptical!!.copy(eyeRegion = patch),
        )
    }

    @Test fun blinkCannotChangeTheReadingOrCreateAnOpticalSample() = runTest {
        val session = cameraSession(ScreeningKind.STRABISMUS)
        val engine = session.engine
        feedFor(session, face(), 1_300)
        val before = engine.state.value
        val n = engine.samples.size
        assertTrue(before.alignmentDistanceReady)
        feedFor(session, atDistance(face(closed = true), 8f), 200)
        assertEquals(before.distanceCm, engine.state.value.distanceCm)
        assertEquals(n, engine.samples.size)
        assertTrue(engine.alignmentDistance.blinkPaused)
        feedFor(session, face(), 300)
        assertEquals(before.distanceCm, engine.state.value.distanceCm)
        assertTrue(engine.state.value.alignmentDistanceReady)
        assertFalse(engine.state.value.stabilityInterrupted)
        feedFor(session, atDistance(face(), 9f), 1_900)
        assertTrue(engine.state.value.stabilityInterrupted)
        assertTrue("过远" in engine.state.value.instruction)
        engine.close()
    }

    @Test fun blinkWhileOneEyeIsCoveredDoesNotResetDistanceOrTheAction() = runTest {
        val session = readyCoverSession()
        val engine = session.engine
        // 100 ms 一帧，首末帧相隔至少 700 ms 才确认手遮盖。
        feedFor(session, face(right = 0f, rightClosed = true), 1_000)
        val before = engine.state.value
        assertEquals(VisionEye.RIGHT, before.coverMarks.single().covered)
        feedFor(session, atDistance(face(right = 0f, closed = true), 24f), 200)
        assertTrue(engine.alignmentDistance.blinkPaused)
        assertEquals(before.distanceCm, engine.state.value.distanceCm)
        feedFor(session, face(right = 0f, rightClosed = true), 400)
        assertFalse(engine.state.value.stabilityInterrupted)
        assertEquals(before.coverMarks, engine.state.value.coverMarks)
        engine.close()
    }

    @Test fun missingFaceAndSustainedClosureDoNotFreezeAnOldDistance() = runTest {
        for (lost in listOf(null, face(closed = true))) {
            val session = cameraSession(ScreeningKind.STRABISMUS)
            feedFor(session, face(), 900)
            feedFor(session, lost, 600)
            assertEquals(0f, session.engine.state.value.distanceCm)
            assertFalse(session.engine.state.value.alignmentDistanceReady)
            assertFalse(session.engine.alignmentDistance.blinkPaused)
            session.engine.close()
        }
    }

    @Test fun predictedDiameterCanJumpOnTheVisibleSideDuringEitherCoverAction() = runTest {
        val session = readyCoverSession()
        feedFor(session, patchedFace(), 1_000L)
        for ((index, action) in StrabismusProtocol.COVER_SEQUENCE.withIndex()) {
            // 预测直径变大时，真实虹膜边缘没有靠近，两个遮盖方向都应能完成。
            val raw = if (action.covered == null) 14.2f else 16.0f
            feedFor(session, patchedFace(action.covered, raw), 1_800L)
            val state = session.engine.state.value
            assertTrue(state.stabilityEvents.none { "距离" in it.reason })
            assertFalse(state.stabilityInterrupted)
            if (index == 3) assertEquals(ScreeningStep.RESULT, state.step)
            assertEquals(index + 1, state.coverMarks.size)
            assertEquals("CAMERA", state.coverMarks.last().source)
            if (action.covered != null) assertTrue(state.distanceCm in 32f..34f)
        }
        session.engine.close()
    }

    @Test fun realChangesInVisibleIrisSizeStillInterruptDuringCoverInBothDirections() = runTest {
        for (width in listOf(16, 12)) {
            val session = readyCoverSession()
            feedFor(session, patchedFace(), 1_000L)
            // 关键点仍显示 33 cm，当前帧的虹膜边缘明确变宽或变窄。
            feedFor(session, patchedFace(VisionEye.RIGHT, edgeWidth = width), 1_900L)
            val state = session.engine.state.value
            assertTrue(state.stabilityInterrupted)
            val event = state.stabilityEvents.single()
            if (width > 14) assertTrue(event.distanceCm < 30f) else assertTrue(event.distanceCm > 37f)
            session.engine.close()
        }
    }

    @Test fun distanceRecoveryReplaysJustCoverAndRequiresNewActions() = runTest {
        val session = readyCoverSession()
        val engine = session.engine
        val near = kotlinx.coroutines.CompletableDeferred(verifiedStage())
        val far = kotlinx.coroutines.CompletableDeferred(verifiedStage())
        engine.nearAnalysis = near
        engine.farAnalysis = far
        feedFor(session, patchedFace(), 1_000)
        feedFor(session, patchedFace(VisionEye.RIGHT), 600)
        assertTrue(engine.state.value.coverMarks.isNotEmpty())
        feedFor(session, patchedFace(VisionEye.RIGHT, edgeWidth = 16), 1_900)
        val paused = engine.state.value
        assertTrue(paused.stabilityInterrupted)
        assertTrue(paused.instruction.contains("过近"))
        feedFor(session, patchedFace(), 400)
        assertTrue(engine.state.value.stabilityInterrupted)
        feedFor(session, patchedFace(), 1_000)
        val resumed = engine.state.value
        assertFalse(resumed.stabilityInterrupted)
        assertEquals(ScreeningStep.COVER, resumed.step)
        assertTrue(resumed.coverMarks.isEmpty())
        assertFalse(resumed.guidePending)
        assertEquals(0, engine.coverIndex)
        assertSame(near, engine.nearAnalysis)
        assertSame(far, engine.farAnalysis)
        engine.close()
    }

    @Test fun distanceRecoveryRestartsFarTimerAndDoesNotReopenGuide() = runTest {
        val session = cameraSession(ScreeningKind.STRABISMUS)
        val engine = session.engine
        feedFor(session, face(), 1_000)
        engine.startFarFixation()
        feedFor(session, face(), 1_000)
        engine.confirmGuide()
        engine.startFarCountdown()
        feedFor(session, face(), 1_500)
        feedFor(session, atDistance(face(), 10f), 1_900)
        assertTrue(engine.state.value.stabilityInterrupted)
        assertTrue("过远" in engine.state.value.instruction)
        feedFor(session, face(), 1_300)
        val resumed = engine.state.value
        assertEquals(ScreeningStep.FAR_FIXATION, resumed.step)
        assertFalse(resumed.stabilityInterrupted || resumed.farWaiting || resumed.guidePending)
        assertEquals(StrabismusProtocol.FAR_FIXATION_SECONDS, resumed.secondsLeft)
        engine.close()
    }

    @Test fun skippingTheFirstCurveGuideMovesStraightToFiftyWithoutRecordingAnAnswer() = runTest {
        val session = cameraSession(ScreeningKind.PRESBYOPIA)
        val engine = session.engine
        engine.startDistanceCurve()
        assertTrue(engine.state.value.guidePending)
        engine.skipCurrentCurveDistance()
        val state = engine.state.value
        assertFalse(state.guidePending)
        assertEquals(50f, distanceGuideTarget(state)?.first)
        assertEquals(setOf(67f), state.curveSkippedDistances)
        assertTrue(state.answers.isEmpty())
        engine.skipCurrentCurveDistance()
        assertEquals(1, engine.state.value.curveIndex)
        engine.close()
    }

    @Test fun missingGlintsCannotInterruptFixationOrBlockTheNextGuide() = runTest {
        val session = cameraSession(ScreeningKind.STRABISMUS)
        val engine = session.engine
        feedFor(session, face(), 1_000)
        engine.startFarFixation()
        engine.confirmGuide()
        feedFor(session, face(), StrabismusProtocol.FAR_FIXATION_SECONDS * 1000L + 200L)
        assertEquals(ScreeningStep.COVER, engine.state.value.step)
        assertTrue(engine.state.value.guidePending)
        assertFalse(engine.state.value.stabilityInterrupted)
        engine.close()
    }

    @Test fun singleEyeRefinementIsNotAdjustedTwiceAndFallbackKeepsTheSameScale() {
        val scale = CoverIrisScale()
        val both = patchedFace(rawDiameter = 15f)
        val refined = both.copy(
            leftEye = both.leftEye!!.copy(refinedIrisDiameterPx = 14f),
            rightEye = both.rightEye!!.copy(refinedIrisDiameterPx = 14f),
        )
        repeat(6) { assertEquals(listOf(14f, 14f), scale.diameters(100L * it, refined, null)) }
        val hidden = patchedFace(VisionEye.LEFT, 16f)
        val visible = hidden.copy(rightEye = hidden.rightEye!!.copy(refinedIrisDiameterPx = 15.4f))
        assertEquals(15.4f, scale.diameters(600, visible, VisionEye.LEFT).single(), 0.01f)
        assertEquals(14f, scale.diameters(700, hidden, VisionEye.LEFT).single(), 0.01f)
    }

    @Test fun noOldDistanceIsSubstitutedForWeakPixelsOrMissingEyes() {
        val scale = CoverIrisScale()
        repeat(6) { scale.diameters(100L * it, patchedFace(), null) }
        val distorted = patchedFace(VisionEye.LEFT, 16f)
        assertEquals(14.2f, scale.diameters(600, distorted, null).single(), 0.01f)
        val flat = patchedFace(VisionEye.LEFT, 16f, edgeWidth = 0)
        assertEquals(16f, scale.diameters(700, flat, VisionEye.LEFT).single())
        assertEquals(16f, scale.diameters(800, atDistance(face(left = 0f), 16f), VisionEye.LEFT).single())
        assertTrue(scale.diameters(900, face(0f, 0f), VisionEye.LEFT).isEmpty())
        assertTrue(scale.diameters(1_000, null, VisionEye.LEFT).isEmpty())
        assertEquals(16f, scale.diameters(2_000, distorted, VisionEye.LEFT).single())
    }

    @Test fun coveredIrisDiameterAndCollapsedLandmarksDoNotBreakDistanceGate() = runTest {
        val session = readyCoverSession()
        val hidden = face(right = 0f, rightClosed = true)
        val distorted = hidden.copy(rightEye = hidden.rightEye!!.copy(irisDiameterPx = 60f))
        feedFor(session, distorted, 1_000L)
        assertEquals(1, session.engine.state.value.coverMarks.size)
        assertEquals(VisionEye.RIGHT, session.engine.state.value.coverMarks.single().covered)
        assertTrue(session.engine.state.value.distanceCm in 32f..34f)
        session.engine.close()
    }

    @Test fun shortDropAtHoldDeadlineDoesNotForceRedoButLongCameraLossCannotComplete() = runTest {
        val session = readyCoverSession()
        feedFor(session, face(right = 0f), 1_400L)
        feedFor(session, null, 200L)
        assertEquals(1, session.engine.state.value.coverMarks.size)
        assertFalse(session.engine.state.value.coverHolding)
        session.engine.close()

        val lost = readyCoverSession()
        feedFor(lost, face(right = 0f), 500L)
        advanceTimeBy(3_000L); runCurrent()
        assertTrue(lost.engine.state.value.coverMarks.isEmpty())
        assertEquals(ScreeningStep.COVER, lost.engine.state.value.step)
        lost.engine.close()
    }


    @Test fun singleVisibilityFlickerAtTheHoldDeadlineDoesNotRestartTheAction() = runTest {
        val session = readyCoverSession()
        feedFor(session, face(right = 0f), 1_400L)
        feedFor(session, face(), 100L)
        feedFor(session, face(right = 0f), 300L)
        assertEquals(1, session.engine.state.value.coverMarks.size)
        assertEquals("CAMERA", session.engine.state.value.coverMarks.single().source)
        assertFalse(session.engine.state.value.coverHolding)
        session.engine.close()
    }

    @Test fun coverTimeoutReportsMissingEvidenceWithoutInventingEvents() = runTest {
        val session = readyCoverSession()
        feedFor(session, face(right = 0f), 600L)
        advanceTimeBy(15_000L)
        runCurrent()
        assertTrue(session.engine.state.value.coverMarks.isEmpty())
        assertFalse(session.engine.state.value.coverHolding)
        assertFalse(session.engine.state.value.stabilityInterrupted)
        assertEquals(ScreeningStep.RESULT, session.engine.state.value.step)
        assertEquals(ScreeningRiskLevel.UNKNOWN, session.engine.state.value.riskLevel)
        session.engine.close()
    }

    @Test fun earlyReleaseIsRejectedEvenWhenItsConfirmationArrivesAfterHoldDeadline() = runTest {
        val session = readyCoverSession()
        feedFor(session, face(right = 0f), 1_300L)
        feedFor(session, face(), 600L)
        assertTrue(session.engine.state.value.coverMarks.isEmpty())
        session.engine.close()
    }

    @Test fun wrongEyeNeverAdvancesAndWaitingOffersRestartWithoutFakeEvents() = runTest {
        val session = readyCoverSession()
        feedFor(session, face(left = 0f), 1_000L)
        assertTrue(session.engine.state.value.coverMarks.isEmpty())
        feedFor(session, face(), 7_500L)
        assertTrue(session.engine.state.value.coverRetryAvailable)
        val framesBeforeRetry = session.engine.totalFrames
        session.engine.retryCoverDetection()
        assertFalse(session.engine.state.value.coverRetryAvailable)
        assertTrue(session.engine.state.value.coverMarks.isEmpty())
        assertEquals(ScreeningStep.COVER, session.engine.state.value.step)
        assertTrue(session.engine.totalFrames < framesBeforeRetry, "重新识别不能残留本段旧质量计数")
        assertEquals(8, session.engine.totalFrames, "重新识别应回到进入动态遮盖前的八帧")
        feedFor(session, face(), 1_000L)
        feedFor(session, face(right = 0f, rightClosed = true), 1_200L)
        assertEquals(1, session.engine.state.value.coverMarks.size)
        session.engine.close()
    }

    @Test fun reacquiringAfterALongGapRequiresANewFullHold() = runTest {
        val session = readyCoverSession()
        feedFor(session, face(right = 0f), 500L)
        advanceTimeBy(900L); runCurrent()
        feedFor(session, face(right = 0f), 1_000L)
        assertEquals(1, session.engine.state.value.coverMarks.size)
        assertTrue(session.engine.state.value.coverHolding, "恢复后的少量帧不能补算丢失期间的保持时长")
        assertTrue(session.engine.state.value.coverMarks.single().timeMs >= 2_500L)
        session.engine.close()
    }

    @Test fun fourActionsAtThreeFpsWithoutGlintsFinishWithoutForcedRetry() = runTest {
        val session = readyCoverSession()
        for ((index, action) in StrabismusProtocol.COVER_SEQUENCE.withIndex()) {
            val sample = when (action.covered) {
                VisionEye.LEFT -> face(left = 0f, leftClosed = true)
                VisionEye.RIGHT -> face(right = 0f, rightClosed = true)
                else -> face()
            }
            repeat(6) {
                session.feed(sample); runCurrent(); advanceTimeBy(333L); runCurrent()
            }
            assertEquals(index + 1, session.engine.state.value.coverMarks.size, "低帧率下第 ${index + 1} 个动作仍应推进")
        }
        advanceTimeBy(800L); runCurrent()
        assertFalse(session.engine.state.value.stabilityInterrupted)
        assertEquals(ScreeningStep.RESULT, session.engine.state.value.step)
        assertEquals(ScreeningRiskLevel.UNKNOWN, session.engine.state.value.riskLevel)
        session.engine.close()
    }

    @Test fun missingReleaseDoesNotRepeatThePairOrReportNormal() = runTest {
        val session = readyCoverSession()
        val engine = session.engine
        val raw = verifiedStage().copy(horizontalConsistent = false)
        engine.nearAnalysis = kotlinx.coroutines.CompletableDeferred(raw)
        engine.farAnalysis = kotlinx.coroutines.CompletableDeferred(raw)
        for (left in listOf(false, true)) {
            val covered = if (left) face(left = 0f) else face(right = 0f)
            feedFor(session, covered, 1_800L)
            feedFor(session, face(), 1_600L)
            assertEquals(if (left) 4 else 2, engine.state.value.coverMarks.size)
        }
        assertEquals(ScreeningStep.RESULT, engine.state.value.step)
        assertFalse(engine.state.value.stabilityInterrupted)
        assertEquals(ScreeningRiskLevel.UNKNOWN, engine.state.value.riskLevel)
        session.engine.close()
    }

    @Test fun readingHelpDoesNotConsumeTheRecoveryTimeout() = runTest {
        val session = readyCoverSession()
        feedFor(session, face(), 4_000L)
        session.engine.setHelpPresented(true)
        advanceTimeBy(20_000L); runCurrent()
        assertFalse(session.engine.state.value.coverRetryAvailable)
        session.engine.setHelpPresented(false)
        feedFor(session, face(), 4_500L)
        assertTrue(session.engine.state.value.coverRetryAvailable)
        session.engine.close()
    }

    @Test fun repeatedUnstableAttemptsCannotPostponeRecoveryForever() = runTest {
        val session = readyCoverSession()
        repeat(5) {
            feedFor(session, face(right = 0f), 1_000L)
            feedFor(session, face(), 700L)
        }
        assertTrue(session.engine.state.value.coverRetryAvailable, "反复识别后回退也应提供恢复入口")
        session.engine.close()
    }

    @Test fun cameraSequenceAdvancesWithoutTapsAndStopsOnInterruption() = runTest {
        var onFrame: ((FaceLandmarkFrame) -> Unit)? = null
        val platform = object : ScreeningPlatform {
            override val display = DisplayGeometry(400, 800, 160f, 160f)
            override fun nowMs() = 1_000L + testScheduler.currentTime
            override fun epochMs() = nowMs()
            override fun cameraGeometry(width: Int, height: Int) = CameraGeometry(width, height, 400f)
            override fun startCamera(listener: (FaceLandmarkFrame) -> Unit, onError: (Throwable) -> Unit) { onFrame = listener }
            override fun stopCamera() = Unit
            override fun startLight(onLux: (Float) -> Unit) = false
            override suspend fun saveRecord(name: String, json: String) = Unit
            override suspend fun compareHistory(state: ScreeningState, assessment: ScreeningAssessment) = emptyList<String>()
        }
        val engine = ScreeningEngine(platform, backgroundScope)
        engine.configure(ScreeningKind.STRABISMUS)
        engine._state.value = engine.state.value.copy(step = ScreeningStep.FIXATION)
        engine.startCamera(); runCurrent()
        fun feed(sample: FaceMetrics) {
            val now = platform.nowMs()
            onFrame!!(FaceLandmarkFrame(listOf(sample), 400, 400, now, 0L, 10f, 150f, now))
        }
        repeat(8) { feed(face()); advanceTimeBy(100); runCurrent() }
        engine.startCover(); engine.confirmGuide(); engine.markCover()
        assertTrue(engine.state.value.coverMarks.isEmpty(), "点屏幕不再冒充遮盖")
        repeat(6) { feed(face()); advanceTimeBy(100); runCurrent() }
        for ((index, action) in StrabismusProtocol.COVER_SEQUENCE.withIndex()) {
            val sample = when (action.covered) { VisionEye.LEFT -> face(left = 0f); VisionEye.RIGHT -> face(right = 0f); else -> face() }
            repeat(5) { feed(sample); advanceTimeBy(100); runCurrent() }
            assertEquals(index + 1, engine.state.value.coverMarks.size)
            if (action.holdMs > 0) {
                repeat((action.holdMs / 100).toInt() + 3) {
                    feed(sample)
                    advanceTimeBy(100); runCurrent()
                }
                assertFalse(engine.state.value.coverHolding)
            }
        }
        assertTrue(engine.state.value.coverMarks.all { it.source == "CAMERA" && it.timeMs < it.confirmedAtMs })
        advanceTimeBy(800); runCurrent()
        assertFalse(engine.state.value.stabilityInterrupted)
        assertEquals(ScreeningStep.RESULT, engine.state.value.step)
        assertEquals(ScreeningRiskLevel.UNKNOWN, engine.state.value.riskLevel)
        engine.close()
    }

    @Test fun helperChoiceNeverChangesSelfCover() {
        assertTrue(usesSelfCover(mapOf("协助测试者" to "自己完成")))
        assertTrue(coverGuideCue(mapOf("协助测试者" to "自己完成")).contains("4 步"))
        for (helper in listOf("家长", "医生或护士", "其他")) {
            val fields = mapOf("协助测试者" to helper)
            assertTrue(usesSelfCover(fields))
            assertTrue(coverGuideCue(fields).contains("按提示完成 4 步"))
            assertFalse(coverGuideCue(fields).contains("不压眼球"))
            assertFalse(coverGuideCue(fields).contains("协助者按提示真实遮盖"))
            assertFalse(coverGuideCue(fields).contains("同时点按"))
        }
    }
}
