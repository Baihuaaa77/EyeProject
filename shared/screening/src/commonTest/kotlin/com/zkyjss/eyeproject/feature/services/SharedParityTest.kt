package com.zkyjss.eyeproject.feature.services

import com.zkyjss.eyeproject.core.camera.*
import com.zkyjss.eyeproject.core.model.*
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*

/** 同一组验收输入在 JVM 和 iOS Simulator 运行；验证的是记录到结论的共同规则。 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedParityTest {
    @Test fun dryEyeGoldenSessionProducesHighRisk() {
        val trials = List(10) { DryEyeTrial(DryEyeStage.NATURAL,it * 6f,0.4f,0,0,600,40f,20f) } +
            List(5) { DryEyeTrial(DryEyeStage.OPEN,60f + it * 4,if (it == 0) 0.4f else 0.25f,1,1,600,40f,20f) }
        val session = DryEyeSession(60,0.5f,trials,List(20) { it * 3f } + listOf(61f,66f,71f,76f),
            0.95,0.95,0.05,false,true)
        val report = DryEyeAssessment.evaluate(session,mapOf("干眼症状" to "眼睛发干、发涩","症状频率" to "经常"))
        assertTrue(report.valid)
        assertEquals(ScreeningRiskLevel.HIGH,report.riskLevel)
        assertEquals(20.0,report.blinkRatePerMin)
        assertEquals(5.0,report.longestOpenSec)
        assertTrue(report.vmr!! < 0.85)
    }
    @Test fun presbyopiaGoldenSessionProducesLowRisk() {
        val answers = VisionEye.entries.flatMap { eye -> List(4) { VisionAnswer(ScreeningStep.NEAR_VISION,40f,0.8f,0,0,true,500,20f,eye) } } +
            List(8) { VisionAnswer(ScreeningStep.FLIPPER,if (it % 2 == 0) 50f else 25f,0.2f,1,1,true,500,20f) }
        val state = ScreeningState(fields = mapOf("年龄" to "50"),presbyopiaPath = PresbyopiaPath.A1,answers = answers,
            nearPoints = PresbyopiaProtocol.PUSH_EYES.flatMap { eye -> List(2) { NearPoint(20f,eye = eye) } },
            curvePoints = listOf(CurvePoint(67f,0.8f),CurvePoint(50f,0.8f),CurvePoint(33f,0.8f)))
        val result = ScreeningAssessmentModel.presbyopia(state)
        assertEquals(ScreeningRiskLevel.LOW,result.riskLevel)
        assertEquals(5.0,result.features["amplitude_d"])
        assertEquals(0.0,result.features["add_d"])
        // 8 题全对：50→25→50 完整循环 3 个
        assertEquals(30.0, result.features["flipper_seconds"])
        assertEquals(3.0, result.features["flipper_cycles"])
        assertEquals(6.0, result.features["flipper_cycles_per_min"])
    }
    @Test fun presbyopiaGestureHonorsDistanceAndRecordsAnswerSource() = runTest {
        var now = 1_000L
        val platform = TestPlatform { now }
        val engine = ScreeningEngine(platform, backgroundScope)
        engine.configure(ScreeningKind.PRESBYOPIA)
        val distance = PresbyopiaProtocol.CURVE_DISTANCES.first()
        engine._state.value = engine.state.value.copy(step = ScreeningStep.DISTANCE_CURVE,
            direction = 2, trialVisible = true, trialId = 1, trialDistanceCm = distance,
            visionLevel = 0.3f, trialOptotypePx = OptotypeGeometry.calculate(platform.display, 0.3f, distance).sizePx)
        engine.markTrialPresented(1, now)

        fun sample(direction: Int) {
            now += 90
            engine.gestureSample(direction, now, now)
        }
        repeat(3) { sample(-1) }
        repeat(3) { sample(2) }
        assertTrue(engine.state.value.answers.isEmpty(), "没有有效距离，不提交作答")

        engine.distanceTracker.add(now, distance)
        repeat(3) { sample(-1) }
        repeat(3) { sample(2) }
        val answer = engine.state.value.answers.single()
        assertTrue(answer.correct)
        assertTrue(answer.byGesture)
        assertFalse(answer.byVoice)
        assertFalse(engine.state.value.trialVisible)
        engine.close()
    }

    @Test fun missingMeasurementsNeverBecomeNormal() {
        assertEquals(ScreeningRiskLevel.UNKNOWN,ScreeningAssessmentModel.presbyopia(ScreeningState()).riskLevel)
        assertEquals(ScreeningRiskLevel.UNKNOWN,ScreeningAssessmentModel.strabismus(ScreeningState(),emptyList(),0,0).riskLevel)
    }
    @Test fun strabismusGoldenSessionProducesHighRisk() {
        val result = ScreeningAssessmentModel.strabismus(ScreeningState(kind = ScreeningKind.STRABISMUS,
            coverMarks = releaseMarks()),releaseFrames(),100,90,verifiedStage(h = 14.04),verifiedStage())
        assertEquals(ScreeningRiskLevel.HIGH,result.riskLevel)
        assertEquals("高风险",result.category)
        assertEquals(14.04,result.features["fixation_hde_prism"]!!,0.05)
    }
    @Test fun opticalPixelsAreProcessedByTheSameAlgorithm() {
        val image = object : GrayImage {
            override val width = 40; override val height = 40
            override fun grayRegion(left: Int,top: Int,width: Int,height: Int) = IntArray(width * height) { i ->
                val x = left + i % width; val y = top + i / width
                when { x == 22 && y == 18 -> 255; (x - 20) * (x - 20) + (y - 20) * (y - 20) <= 16 -> 10; else -> 100 }
            }
        }
        val eye = EyeLandmarks("LEFT",emptyList(),listOf(Point2f(20f,20f)),20f)
        val measurement = assertNotNull(EyeOpticalAlgorithm.measure(image,eye))
        assertTrue(measurement.usable)
        assertEquals(Point2f(22f,18f),measurement.cornealReflex)
    }
    @Test fun optotypeGeometryUsesPhysicalDistanceAndDensity() {
        val display = DisplayGeometry(1170,2532,460f,460f)
        val far = OptotypeGeometry.calculate(display,0.5f,40f)
        val near = OptotypeGeometry.calculate(display,0.5f,20f)
        assertTrue(far.displayable)
        assertEquals(far.sizePx / 2,near.sizePx,0.001f)
        assertFalse(OptotypeGeometry.calculate(DisplayGeometry(0,0,0f,0f),0.5f,40f).displayable)
    }
    @Test fun nonFiniteRecordCoordinatesAreNull() {
        val record = RecordObject().apply { put("leftX",Float.NaN); put("rightX",0.5f); put("missing",RecordObject.NULL) }
        val json = Json.parseToJsonElement(record.toString()).jsonObject
        assertEquals(JsonNull,json["leftX"])
        assertEquals(JsonNull,json["missing"])
        assertEquals(0.5f,json["rightX"]!!.jsonPrimitive.float)
    }
    @Test fun confirmedRulerCalibrationClearsOldFramesEvenForSmallCorrections() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val controller = MobileScreeningController({}, { _, _ -> })
        try {
            controller.configureDisplay(1170, 2532, 18f)
            val eye = EyeLandmarks("LEFT", listOf(Point2f(0f,0f), Point2f(20f,-10f), Point2f(60f,-10f),
                Point2f(80f,0f), Point2f(60f,10f), Point2f(20f,10f)), listOf(Point2f(40f,0f)), 11.7f)
            val face = FaceMetrics(BoundingBox(0f,0f,300f,300f), eye, eye, headPose = HeadPoseEstimate(0f,0f,0f))
            fun snapshot() = Json.parseToJsonElement(controller.snapshotJson()).jsonObject
            for (kind in listOf("DRY_EYE", "PRESBYOPIA", "STRABISMUS")) {
                controller.selectTest(kind)
                controller.action("skipProfile")
                val cm = if (kind == "STRABISMUS") 33f else 40f
                val time = SharedClock.nowMs()
                controller.cameraFace(face, 400, 400, cm * 10 + 4, time, 150f)
                runCurrent()
                assertEquals(cm + 0.4f, snapshot()["distanceCm"]!!.jsonPrimitive.float, 0.01f, kind)
                controller.action("distanceCalibrated")
                controller.cameraFace(face, 400, 400, cm * 10 + 4, time, 150f)
                runCurrent()
                assertFalse(snapshot()["distanceInRange"]!!.jsonPrimitive.boolean, kind)
                assertEquals(0f, snapshot()["distanceCm"]!!.jsonPrimitive.float, kind)
                // 校准仅改变测距倍率。切换时第一帧未取得内参，不能污染后续有效帧。
                val ratio = cm / (cm + 0.4f)
                val next = SharedClock.nowMs() + 50
                controller.cameraFace(null, 400, 400, Float.NaN, next, 150f, distanceScale = ratio)
                runCurrent()
                assertEquals(0f, snapshot()["distanceCm"]!!.jsonPrimitive.float, kind)
                controller.cameraFace(face, 400, 400, cm * 10 + 4, next + 250, 150f, distanceScale = ratio)
                runCurrent()
                assertEquals(cm, snapshot()["distanceCm"]!!.jsonPrimitive.float, 0.01f, kind)
                assertTrue(snapshot()["distanceInRange"]!!.jsonPrimitive.boolean, kind)
            }
        } finally { controller.close(); Dispatchers.resetMain() }
    }

    @Test fun mobileRulerScaleCalibratesRefinedDistanceWithoutChangingOpticalFocalLength() = runTest {
        val geometry = CameraGeometry(400, 400, 400f, distanceScale = 1.05f)
        assertEquals(42f, geometry.distanceCm(11.7f), 0.01f)
        assertEquals(400f, geometry.focalLengthPx)
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val controller = MobileScreeningController({}, { _, _ -> })
        try {
            controller.configureDisplay(1170, 2532, 18f)
            val eye = EyeLandmarks("LEFT", listOf(Point2f(0f,0f), Point2f(20f,-10f), Point2f(60f,-10f),
                Point2f(80f,0f), Point2f(60f,10f), Point2f(20f,10f)), listOf(Point2f(40f,0f)),
                irisDiameterPx = 13f, refinedIrisDiameterPx = 11.7f)
            val face = FaceMetrics(BoundingBox(0f,0f,300f,300f), eye, eye, headPose = HeadPoseEstimate(0f,0f,0f))
            for (kind in listOf("DRY_EYE", "PRESBYOPIA", "STRABISMUS")) {
                controller.selectTest(kind)
                controller.action("skipProfile")
                controller.cameraFace(face, 400, 400, 400f, SharedClock.nowMs(), 150f, distanceScale = 1.05f)
                runCurrent()
                val snapshot = Json.parseToJsonElement(controller.snapshotJson()).jsonObject
                assertEquals(42f, snapshot["distanceCm"]!!.jsonPrimitive.float, 0.01f, kind)
            }
        } finally { controller.close(); Dispatchers.resetMain() }
    }

    @Test fun mobileBridgeStartsEveryTestAtTheSharedQuestionnaire() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val controller = MobileScreeningController({}, { _, _ -> })
        try {
            controller.configureDisplay(1170,2532,18f)
            for (kind in listOf("DRY_EYE","PRESBYOPIA","STRABISMUS")) {
                controller.selectTest(kind)
                val state = Json.parseToJsonElement(controller.snapshotJson()).jsonObject
                assertEquals(kind,state["kind"]!!.jsonPrimitive.content)
                assertTrue(state["phase"]!!.jsonPrimitive.content in setOf("Profile","PROFILE"))
                assertFalse(controller.proceedFromProfile(), "未选被测者不能进入测量")
                assertEquals(0, controller.voiceAnswer("无关内容", null))
            }
        } finally { controller.close(); Dispatchers.resetMain() }
    }
    @Test fun confirmedGuideStartsTimedFixationWithoutCalibrationFrames() = runTest {
        val platform = TestPlatform { 1_000 + testScheduler.currentTime }
        val engine = ScreeningEngine(platform,backgroundScope)
        engine.configure(ScreeningKind.STRABISMUS); engine.setField("年龄","6"); engine.nextFromProfile(); engine.startCamera()
        engine.begin()
        assertTrue(platform.feedbackEvents.isEmpty(), "没有满足门控时不确认开始")
        runCurrent()
        suspend fun feedEyes() {
            val now = platform.nowMs()
            val eye = EyeLandmarks("LEFT",listOf(Point2f(0f,0f),Point2f(20f,-10f),Point2f(60f,-10f),Point2f(80f,0f),Point2f(60f,10f),Point2f(20f,10f)),
                listOf(Point2f(40f,0f)),11.7f * 400 / 330)
            platform.onFrame!!(FaceLandmarkFrame(listOf(FaceMetrics(BoundingBox(0f,0f,300f,300f),eye,eye,
                headPose = HeadPoseEstimate(0f,0f,0f))),400,400,now,0,15f,150f,now))
            advanceTimeBy(100); runCurrent()
        }
        repeat(8) { feedEyes() }
        engine.begin(); runCurrent()
        advanceTimeBy(3100); runCurrent()
        assertEquals(0, engine.state.value.alignmentCountdown)
        assertEquals(ScreeningStep.ENVIRONMENT, engine.state.value.step)
        assertNull(engine.diagnostics.sessionId)
        repeat(8) { feedEyes() }
        val feedback = ScreeningFeedbackSession()
        feedback.poll(screeningFeedbackFrame(engine.state.value), platform.nowMs(), true)
        engine.begin(); runCurrent()
        for (remaining in 3 downTo 1) {
            val frame = screeningFeedbackFrame(engine.state.value)
            assertEquals(remaining, frame.countdown)
            assertEquals(listOf(ScreeningFeedbackCue.TICK), feedback.poll(frame, platform.nowMs(), true))
            assertTrue(feedback.poll(frame, platform.nowMs() + 50, true).isEmpty())
            assertEquals(ScreeningStep.ENVIRONMENT, engine.state.value.step)
            assertTrue(platform.feedbackEvents.isEmpty())
            assertNull(engine.diagnostics.sessionId)
            assertEquals(-1, engine.symmetricChip())
            engine.begin()
            repeat(10) { feedEyes() }
        }
        assertEquals(0, engine.state.value.alignmentCountdown)
        assertEquals(listOf(ScreeningFeedbackCue.START), platform.feedbackEvents)
        engine.answer(0); engine.markCover()
        assertEquals(listOf(ScreeningFeedbackCue.START), platform.feedbackEvents, "非作答与遮盖阶段不确认输入")
        assertEquals(ScreeningStep.FIXATION, engine.state.value.step)
        assertFalse(engine.state.value.guidePending)
        assertEquals(StrabismusProtocol.FIXATION_SECONDS, engine.state.value.secondsLeft)
        assertNotNull(engine.diagnostics.sessionId)
        advanceTimeBy((StrabismusProtocol.FIXATION_SECONDS - 1) * 1_000L); runCurrent()
        assertEquals(ScreeningStep.FIXATION, engine.state.value.step)
        assertEquals(1, engine.state.value.secondsLeft)
        advanceTimeBy(1_000); runCurrent()
        // 缺少光码证据只影响判读，不拦截阶段切换。
        assertEquals(ScreeningStep.FAR_FIXATION, engine.state.value.step)
        assertFalse(engine.state.value.stabilityInterrupted)
        assertTrue(engine.state.value.guidePending)
        engine.interruptTest()
        advanceTimeBy(30_000); runCurrent()
        assertEquals(ScreeningStep.ENVIRONMENT,engine.state.value.step)
        engine.close()
    }
    @Test fun presbyopiaRoutesFromIntakeAndConfirmsGlassesFirst() = runTest {
        val platform = TestPlatform { 1_000 + testScheduler.currentTime }
        val engine = ScreeningEngine(platform,backgroundScope)
        engine.configure(ScreeningKind.PRESBYOPIA); engine.setField("年龄","55")
        engine.nextFromProfile()
        assertEquals(ScreeningStep.PROFILE,engine.state.value.step, "没答戴镜问卷不能开始")
        mapOf(PresbyopiaIntake.REFRACTION to PresbyopiaIntake.REFRACTION_NO, PresbyopiaIntake.GLASSES_USE to PresbyopiaIntake.USE_READING,
            PresbyopiaIntake.DISTANCE_NEED to PresbyopiaIntake.NEED_NONE, PresbyopiaIntake.TEST_STATE to PresbyopiaIntake.STATE_NONE,
            PresbyopiaIntake.READING to "从不")
            .forEach { (k, v) -> engine.setField(k, v) }
        engine.nextFromProfile(); engine.startCamera(); runCurrent()
        assertEquals(PresbyopiaPath.A2,engine.state.value.presbyopiaPath)
        assertEquals("标准模式（A2）",engine.state.value.mode)
        repeat(20) {
            val now = platform.nowMs()
            val eye = EyeLandmarks("LEFT",listOf(Point2f(0f,0f),Point2f(20f,-10f),Point2f(60f,-10f),Point2f(80f,0f),Point2f(60f,10f),Point2f(20f,10f)),
                listOf(Point2f(40f,0f)),11.7f * 400 / 400)
            platform.onFrame!!(FaceLandmarkFrame(listOf(FaceMetrics(BoundingBox(0f,0f,300f,300f),eye,eye,
                headPose = HeadPoseEstimate(0f,0f,0f))),400,400,now,0,30f,150f,now))
            advanceTimeBy(100); runCurrent()
        }
        engine.begin(); runCurrent()
        assertEquals(ScreeningStep.NEAR_VISION,engine.state.value.step)
        assertTrue(engine.state.value.glassesCheckPending)
        assertTrue(screeningGuideText(engine.state.value).contains("不戴眼镜测试"))
        engine.confirmGuide()
        assertTrue(engine.state.value.guidePending, "确认戴镜状态前不能跳过")
        engine.confirmGlasses()
        assertFalse(engine.state.value.glassesCheckPending); assertTrue(engine.state.value.glassesConfirmed)
        engine.confirmGuide()
        assertFalse(engine.state.value.guidePending)
        engine.close()
    }
    @Test fun backgroundingDuringEnvironmentCheckOnlyReleasesTheCamera() = runTest {
        val platform = TestPlatform { 1_000 + testScheduler.currentTime }
        val engine = ScreeningEngine(platform,backgroundScope)
        engine.configure(ScreeningKind.STRABISMUS); engine.setField("年龄","6"); engine.nextFromProfile(); engine.startCamera()
        engine.interruptTest(); runCurrent()
        assertEquals(ScreeningStep.ENVIRONMENT,engine.state.value.step)
        assertNull(engine.state.value.warning, "尚未开始的环境检查不应提示测试已中断")
        assertNull(platform.onFrame)
        engine.close()
    }
    @Test fun dryEyeFollowUpsOnlyStartFromEligibleResults() = runTest {
        val report = DryEyeReport(true,emptyList(),ScreeningRiskLevel.MEDIUM,emptyList(),emptyList(),"",false,
            null,null,null,null,null,null,null,emptyMap())
        val result = DryEyeTestUiState(phase = DryEyePhase.Result,report = report)
        assertTrue(result.canExtend); assertTrue(result.canRestRetest)
        assertFalse(result.copy(naturalSeconds = DryEyeProtocol.EXTENDED_NATURAL_SECONDS).canExtend, "已延长过不再延长")
        assertFalse(result.copy(afterRest = true).canRestRetest, "休息复测只做一次")
        assertFalse(result.copy(report = report.copy(valid = false)).canExtend)
        assertFalse(result.copy(phase = DryEyePhase.Setup).canRestRetest)
        val engine = DryEyeEngine(TestPlatform { testScheduler.currentTime },backgroundScope)
        engine.startExtended(); engine.startRestRetest(); runCurrent()
        assertEquals(DryEyePhase.Profile,engine.uiState.value.phase, "没有结果时不能进入延长或复测")
        engine.close()
    }
    @Test fun mobileBridgeKeepsQuestionnaireWhenBackgrounded() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val events = mutableListOf<String>()
        val controller = MobileScreeningController({ events += it }, { _, _ -> })
        try {
            controller.configureDisplay(1170,2532,18f)
            controller.selectTest("DRY_EYE")
            controller.interrupt(); controller.resume()
            val state = Json.parseToJsonElement(controller.snapshotJson()).jsonObject
            assertEquals("Profile",state["phase"]!!.jsonPrimitive.content, "问卷阶段切后台不能跳到准备页")
            assertFalse("camera:start" in events, "问卷阶段回到前台不启动相机")
        } finally { controller.close(); Dispatchers.resetMain() }
    }
    private class TestPlatform(private val time: () -> Long) : ScreeningPlatform {
        val feedbackEvents = mutableListOf<ScreeningFeedbackCue>()
        override fun feedback(cue: ScreeningFeedbackCue) { feedbackEvents += cue }
        override val display = DisplayGeometry(400,800,160f,160f)
        var onFrame: ((FaceLandmarkFrame) -> Unit)? = null
        override fun nowMs() = time()
        override fun epochMs() = time()
        override fun cameraGeometry(width: Int,height: Int) = CameraGeometry(width,height,400f)
        override fun startCamera(onFrame: (FaceLandmarkFrame) -> Unit,onError: (Throwable) -> Unit) { this.onFrame = onFrame }
        override fun stopCamera() { onFrame = null }
        override fun startLight(onLux: (Float) -> Unit) = false
        override suspend fun saveRecord(name: String,json: String) = Unit
        override suspend fun compareHistory(state: ScreeningState,assessment: ScreeningAssessment) = emptyList<String>()
    }
}
