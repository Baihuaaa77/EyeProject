package com.zkyjss.eyeproject.strabismuslab

import com.zkyjss.eyeproject.core.camera.EyeOpticalAlgorithm
import com.zkyjss.eyeproject.core.camera.GrayImage
import com.zkyjss.eyeproject.core.camera.ScreenPointOptics
import com.zkyjss.eyeproject.core.model.BoundingBox
import com.zkyjss.eyeproject.core.model.EyeLandmarks
import com.zkyjss.eyeproject.core.model.FaceLandmarkFrame
import com.zkyjss.eyeproject.core.model.FaceMetrics
import com.zkyjss.eyeproject.core.model.HeadPoseEstimate
import com.zkyjss.eyeproject.core.model.NormalizedEyePatch
import com.zkyjss.eyeproject.core.model.OpticalEyeMeasurement
import com.zkyjss.eyeproject.core.model.Point2f
import com.zkyjss.eyeproject.core.model.ReflexCandidate
import com.zkyjss.eyeproject.feature.services.CoverDetector
import com.zkyjss.eyeproject.feature.services.VisionEye
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StrabismusLabAlgorithmTest {
    private val eye = EyeLandmarks(
        label = "LEFT",
        earPoints = listOf(
            Point2f(2f, 32f), Point2f(18f, 12f), Point2f(46f, 12f),
            Point2f(62f, 32f), Point2f(46f, 52f), Point2f(18f, 52f),
        ),
        irisPoints = listOf(Point2f(32f, 32f)),
        irisDiameterPx = 48f, // radius = 24px -> 0.60R = 14.4px, 0.80R = 19.2px
    )

    private fun syntheticImage(points: List<Triple<Int, Int, Int>>) = object : GrayImage {
        override val width = 64
        override val height = 64
        override fun grayRegion(left: Int, top: Int, width: Int, height: Int) = IntArray(width * height) { i ->
            val x = left + i % width
            val y = top + i / width
            points.firstOrNull { it.first == x && it.second == y }?.third ?: 36
        }
    }

    @Test
    fun researchSearchRadius080CapturesLargeAngleStrabismusGlintRejectedBy060() {
        // 偏离虹膜中心 18 px = 0.75R：旧版 0.60R 会裁掉，新版 0.80R 应稳定检出。
        val image = syntheticImage(listOf(Triple(50, 32, 248)))
        val legacy = EyeOpticalAlgorithm.measureScreenPoint(image, eye, searchRadiusFraction = 0.60f)
        val research = EyeOpticalAlgorithm.measureScreenPoint(image, eye, searchRadiusFraction = ScreenPointOptics.RESEARCH_SEARCH_RADIUS)
        assertNull(legacy?.cornealReflex)
        assertNotNull(research?.cornealReflex)
        assertEquals(50f, research.cornealReflex!!.x, 0.5f)
        assertTrue(research.reflexCandidates.first().snr > 4.5f)
        assertTrue(research.reflexCandidates.first().diameterPx > 0f)
        // 超出 0.80R（21px = 0.875R）仍应拒绝
        val outside = EyeOpticalAlgorithm.measureScreenPoint(syntheticImage(listOf(Triple(53, 32, 248))), eye, searchRadiusFraction = 0.80f)
        assertNull(outside?.cornealReflex)
    }

    @Test
    fun glintDetectorSeparatesBrightScreenGlintOverlappingWideCeilingBand() {
        // 模拟实测宿舍环境：瞳孔上方横贯一条 24×5 px 浅亮白灯带（灰度 145），
        // 在灯带边缘 (32, 26) 叠加一颗 2×2 屏幕白点（灰度 250）：二次核心阈值 0.65 应将其精准摘出。
        val image = object : GrayImage {
            override val width = 64
            override val height = 64
            override fun grayRegion(left: Int, top: Int, width: Int, height: Int) = IntArray(width * height) { i ->
                val x = left + i % width
                val y = top + i / width
                when {
                    x in 31..32 && y in 25..26 -> 250
                    x in 20..44 && y in 23..27 -> 145
                    else -> 36
                }
            }
        }
        val measured = EyeOpticalAlgorithm.measureScreenPoint(image, eye, searchRadiusFraction = 0.80f)
        assertNotNull(measured?.cornealReflex, "叠加在浅亮灯带上的高亮屏幕白点不应被误杀")
        assertTrue(abs(measured.cornealReflex!!.x - 31.5f) < 1.5f, "x=${measured.cornealReflex!!.x}")
        assertTrue(abs(measured.cornealReflex!!.y - 25.5f) < 1.5f, "y=${measured.cornealReflex!!.y}")
    }

    @Test
    fun v8AnalyzerSeparatesCodedGlintFromBrighterConstantWindowReflectionAndFindsLag() {
        val chipSec = 0.25
        val durationSec = 16.0
        val startSec = 100.0
        val trueLagSec = 2.0 / 30.0 // 约 66.7ms 延迟
        val scheme = LabCodingScheme.M_SEQUENCE

        val events = mutableListOf<LabDisplayEvent>()
        var t = 0.0
        while (t < durationSec) {
            val code = StimulusCodeV8.codeValue(t, chipSec, scheme)
            val intensity = StimulusCodeV8.intensity(t, chipSec, scheme)
            events += LabDisplayEvent(
                hostTimeSec = startSec + t,
                callbackHostTimeSec = startSec + t,
                intensity = intensity,
                code = code,
                chip = (t / chipSec).toInt(),
                elapsedSec = t,
            )
            t += 1.0 / 60.0
        }

        val obsFrames = mutableListOf<GlintObservationFrame>()
        val totalFrames = (durationSec * 30).toInt()
        for (i in 0 until totalFrames) {
            val host = startSec + i / 30.0
            val codeAtCam = StimulusCodeV8.codeValue((host - startSec - trueLagSec).coerceAtLeast(0.0), chipSec, scheme)
            val lightOn = codeAtCam > 0.0
            val cands = mutableListOf<ReflexCandidate>()
            // 始终存在的更亮窗户干扰反光（偏右下角，对比度高达 140）
            cands += ReflexCandidate(
                point = Point2f(118f, 112f),
                contrast = 140f,
                brightness = 240f,
                quality = 0.90f,
                snr = 22f,
                diameterPx = 3.2f,
                shapeScore = 0.90f,
            )
            // 随屏幕光码亮灭的真实角膜映光（偏上方）
            if (lightOn) {
                cands += ReflexCandidate(
                    point = Point2f(102f, 92f),
                    contrast = 85f,
                    brightness = 205f,
                    quality = 0.78f,
                    snr = 15f,
                    diameterPx = 2.6f,
                    shapeScore = 0.88f,
                )
            }
            obsFrames += GlintObservationFrame(
                frameIndex = i + 1,
                hostTimeSec = host,
                irisCenterX = 100.0,
                irisCenterY = 100.0,
                irisRadiusPx = 30.0,
                distanceCm = 33.0,
                exposureSec = 0.015,
                visible = true,
                candidates = cands,
            )
        }

        val result = CornealCodeV8Analyzer.analyze(
            eye = "LEFT",
            frames = obsFrames,
            displayEvents = events,
            startHostTimeSec = startSec,
            durationSec = durationSec,
            chipSec = chipSec,
            scheme = scheme,
            stimulusDiameterMm = 34.0,
            searchRadiusFraction = 0.80f,
            fps = 30,
        )

        assertTrue(result.codeVerified, "应通过 v0.8 编码校验: train=${result.trainCorrelation}, held=${result.heldOutCorrelation}, wrong=${result.maxWrongCodeCorrelation}")
        assertTrue((result.heldOutCorrelation ?: 0.0) > 0.80)
        assertTrue((result.maxWrongCodeCorrelation ?: 1.0) < 0.45)
        assertEquals(63, result.shiftNullCorrelations.size)
        // 验证延迟拟合命中真实延迟（误差 <= 35ms）
        assertTrue(abs((result.lagMs ?: -999.0) - trueLagSec * 1000.0) <= 35.0, "lagMs=${result.lagMs}")
        // 验证锚点落在真实编码点 (relX≈0.067, relY≈-0.267)，而非恒定更亮的窗户反光 (relX=0.6, relY=0.4)
        assertTrue(abs((result.referenceRelX ?: 1.0) - 2.0 / 30.0) < 0.12)
        assertTrue(abs((result.referenceRelY ?: 1.0) - (-8.0 / 30.0)) < 0.12)
        // 发射审计中灭灯帧经过门控后不应再计为最终测量
        assertEquals(0, result.emissionAudit?.finalOffMeasurements)
    }

    @Test
    fun darkControlNeverPassesCodeVerification() {
        val chipSec = 0.25
        val durationSec = 10.0
        val startSec = 50.0
        val events = (0 until 300).map { i ->
            val t = i / 30.0
            LabDisplayEvent(startSec + t, startSec + t, 0.0, -1.0, (t / chipSec).toInt(), t)
        }
        val obs = (0 until 300).map { i ->
            GlintObservationFrame(
                frameIndex = i + 1,
                hostTimeSec = startSec + i / 30.0,
                irisCenterX = 100.0,
                irisCenterY = 100.0,
                irisRadiusPx = 30.0,
                distanceCm = 33.0,
                exposureSec = 0.015,
                visible = true,
                candidates = listOf(ReflexCandidate(Point2f(104f, 96f), 60f, 180f, 0.7f, 12f, 2.5f, 0.8f)),
            )
        }
        val result = CornealCodeV8Analyzer.analyze(
            eye = "RIGHT",
            frames = obs,
            displayEvents = events,
            startHostTimeSec = startSec,
            durationSec = durationSec,
            chipSec = chipSec,
            scheme = LabCodingScheme.DARK,
            stimulusDiameterMm = 34.0,
        )
        assertFalse(result.codeVerified)
        assertEquals(0, result.emissionAudit?.finalOffMeasurements)
    }

    @Test
    fun reportJsonAndCsvExportRoundTrip() {
        val cfg = LabProtocolConfig(subjectId = "AE-TEST", searchRadiusFraction = 0.80f)
        val report = LabSessionReport(
            sessionId = "AE-TEST_1",
            createdAtMs = 1_700_000_000_000L,
            config = cfg,
            riskGrade = LabRiskGrade.NORMAL,
            confidenceScore = 0.91,
            headline = "测试通过",
            summaryNotes = listOf("备注 1"),
            frames = listOf(
                LabFrameLog(
                    index = 1,
                    timestampMs = 1000L,
                    elapsedSec = 0.5,
                    stage = LabStage.NEAR_FIXATION,
                    valid = true,
                    distanceCm = 33.2f,
                    fps = 30f,
                    hdePrism = 1.2,
                    vdePrism = 0.3,
                ),
            ),
            totalFrames = 1,
            validFrames = 1,
        )
        val decoded = LabSessionReport.fromJson(report.toJson())
        assertEquals(report.sessionId, decoded.sessionId)
        assertEquals(0.80f, decoded.config.searchRadiusFraction)
        assertTrue(report.toFramesJsonl().contains("\"stage\":\"NEAR_FIXATION\""))
        assertTrue(report.toFramesCsv().contains("hde_prism,vde_prism,hde_3d_prism,vde_3d_prism"))
    }

    @Test
    fun optics3dCompensatesOffAxisLightLargeAngleAndHeadRoll() {
        val intrinsics = LabCameraIntrinsics(
            fx = 2600.0,
            fy = 2600.0,
            cx = 1080.0,
            cy = 1920.0,
            lightOffsetXMm = 0.0,
            lightOffsetYMm = 22.0,
        )
        val rc = CornealOptics3D.CORNEA_RADIUS_MM
        val dc = CornealOptics3D.LIMBUS_TO_CORNEA_CENTER_MM
        val light = doubleArrayOf(intrinsics.lightOffsetXMm, intrinsics.lightOffsetYMm, 0.0)

        fun norm(v: DoubleArray): DoubleArray {
            val l = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
            return doubleArrayOf(v[0] / l, v[1] / l, v[2] / l)
        }

        // 正向 3D 球面镜仿真：给定角膜曲率中心 C 与眼球光轴方向 g，求出精确图像映光与虹膜像素坐标
        fun project(p: DoubleArray): Pair<Double, Double> =
            (intrinsics.fx * p[0] / p[2] + intrinsics.cx) to (intrinsics.fy * p[1] / p[2] + intrinsics.cy)

        fun simulateEye(c: DoubleArray, devNasalRad: Double, nasalSign: Double): Pair<Pair<Double, Double>, Pair<Double, Double>> {
            // 反射点近似在 C + Rc * norm(norm(L - C) + norm(-C))
            val toL = norm(doubleArrayOf(light[0] - c[0], light[1] - c[1], light[2] - c[2]))
            val toO = norm(doubleArrayOf(-c[0], -c[1], -c[2]))
            var gPt = doubleArrayOf(c[0], c[1], c[2] - rc)
            for (k in 0 until 5) {
                val vl = norm(doubleArrayOf(light[0] - gPt[0], light[1] - gPt[1], light[2] - gPt[2]))
                val vo = norm(doubleArrayOf(-gPt[0], -gPt[1], -gPt[2]))
                val m = norm(doubleArrayOf(vl[0] + vo[0], vl[1] + vo[1], vl[2] + vo[2]))
                gPt = doubleArrayOf(c[0] + rc * m[0], c[1] + rc * m[1], c[2] + rc * m[2])
            }
            // 预期注视白点方向 + 水平偏斜（外斜为光轴向颞侧 -nasalSign 旋转 devNasalRad）
            val expDir = norm(doubleArrayOf(light[0] - c[0], light[1] - c[1], light[2] - c[2]))
            val baseYaw = kotlin.math.atan2(expDir[0], -expDir[2])
            val basePitch = kotlin.math.atan2(expDir[1], -expDir[2])
            val yaw = baseYaw - nasalSign * devNasalRad
            val gx = sin(yaw) * cos(basePitch)
            val gy = sin(basePitch)
            val gz = -cos(yaw) * cos(basePitch)
            val limbus = doubleArrayOf(c[0] + dc * gx, c[1] + dc * gy, c[2] + dc * gz)
            return project(limbus) to project(gPt)
        }

        val z = 330.0
        val leftC = doubleArrayOf(-31.5, 0.0, z)
        val rightC = doubleArrayOf(31.5, 0.0, z)
        val irisPx = CornealOptics3D.CORNEA_DIAMETER_MM * intrinsics.fx / (z - dc)

        // 1) 正视双眼 + 22mm 离轴光源：3D HDE/VDE 应接近 0
        val (lI0, lG0) = simulateEye(leftC, 0.0, nasalSign = 1.0)
        val (rI0, rG0) = simulateEye(rightC, 0.0, nasalSign = -1.0)
        val res0 = CornealOptics3D.solveBinocular(
            lI0.first, lI0.second, lG0.first, lG0.second, irisPx,
            rI0.first, rI0.second, rG0.first, rG0.second, irisPx,
            intrinsics = intrinsics, nasalSign = 1.0, farFixation = false,
        )
        assertNotNull(res0)
        assertTrue(abs(res0.hdeAsymmetryPrism) < 1.0, "ortho hde3d=${res0.hdeAsymmetryPrism}")
        assertTrue(abs(res0.vdePrism) < 1.0, "ortho vde3d=${res0.vdePrism}")

        // 2) 大角度单眼 25°（46.63Δ）外斜：验证 3D 球面反演精准恢复大角度非线性
        val exoRad = 25.0 * PI / 180.0
        val expectedPrism = 100.0 * tan(exoRad) // 46.63Δ
        val (lI25, lG25) = simulateEye(leftC, exoRad, nasalSign = 1.0)
        val res25 = CornealOptics3D.solveBinocular(
            lI25.first, lI25.second, lG25.first, lG25.second, irisPx,
            rI0.first, rI0.second, rG0.first, rG0.second, irisPx,
            intrinsics = intrinsics, nasalSign = 1.0, farFixation = false,
        )
        assertNotNull(res25)
        assertTrue(abs(res25.hdeAsymmetryPrism - expectedPrism) < 3.5, "got=${res25.hdeAsymmetryPrism}, expected=$expectedPrism")
        assertTrue(abs(res25.vdePrism) < 2.0, "vde should remain small under pure horizontal exo: ${res25.vdePrism}")
    }

    @Test
    fun pursuitBsiUses400msWindowResilientToFrameJitter() {
        val engine = StrabismusLabEngine(platformName = "Test", deviceModel = "Sim")
        val cfg = LabProtocolConfig(
            includeNear = false,
            includeFar = false,
            includeCover = false,
            includePursuit = true,
            pursuitDurationSec = 10,
        )
        engine.startSession(cfg, nowMs = 1_000L)
        assertTrue(engine.live.value.stageWaitingConfirm, "进入每个阶段前应先展示准备确认页")
        engine.confirmStageReady(nowMs = 1_000L)
        assertFalse(engine.live.value.stageWaitingConfirm)
        val totalFrames = 300
        for (i in 0 until totalFrames) {
            val tMs = 1_000L + i * 33L
            val sec = (i * 33L) / 1000.0
            val phase = 2.0 * PI * (sec / 3.5)
            // 叠加明显高频逐帧抖动（±0.015），模拟 MediaPipe 33ms 抖动
            val jitterL = if (i % 2 == 0) 0.012f else -0.012f
            val jitterR = if (i % 2 == 0) -0.012f else 0.012f
            val dx = (14.0 * sin(phase)).toFloat()
            val dy = (10.0 * sin(phase)).toFloat()

            fun makeEye(label: String, cx: Float, cy: Float, jx: Float, jy: Float): EyeLandmarks {
                val ear = listOf(
                    Point2f(cx - 50f, cy), Point2f(cx - 25f, cy - 16f), Point2f(cx + 25f, cy - 16f),
                    Point2f(cx + 50f, cy), Point2f(cx + 25f, cy + 16f), Point2f(cx - 25f, cy + 16f),
                )
                return EyeLandmarks(label, ear, listOf(Point2f(cx + dx + jx * 100f, cy + dy + jy * 100f)), 90f)
            }
            val lEye = makeEye("LEFT", 400f, 500f, jitterL, jitterL * 0.5f)
            val rEye = makeEye("RIGHT", 700f, 500f, jitterR, jitterR * 0.5f)
            val face = FaceMetrics(
                faceBox = BoundingBox(200f, 300f, 900f, 900f),
                leftEye = lEye,
                rightEye = rEye,
                leftOptical = OpticalEyeMeasurement(lEye.irisPoints.first(), null, 90f, 30f, 0f, null, irisVisibilityContrast = 60f),
                rightOptical = OpticalEyeMeasurement(rEye.irisPoints.first(), null, 90f, 30f, 0f, null, irisVisibilityContrast = 60f),
                headPose = HeadPoseEstimate(0f, 0f, 0f),
            )
            val frame = FaceLandmarkFrame(
                faces = listOf(face),
                sourceWidth = 1080,
                sourceHeight = 1920,
                timestampMillis = tMs,
                detectionLatencyMillis = 8L,
                fps = 30f,
                analysisElapsedRealtimeMs = tMs,
            )
            engine.onFrame(frame, focalLengthPx = 2200f, nowMs = tMs)
        }
        val report = engine.stopAndBuildReport(1_000L + totalFrames * 33L)
        val pm = report.pursuitMetrics
        assertNotNull(pm)
        assertTrue((pm.rHorizontal ?: 0.0) > 0.75, "rH=${pm.rHorizontal}")
        assertTrue((pm.rVertical ?: 0.0) > 0.75, "rV=${pm.rVertical}")
        assertTrue((pm.bsi ?: 0.0) > 0.75, "bsi=${pm.bsi}")
    }

    @Test
    fun coverUsesAlternatingSlotsAndRefinesUncoverOnsetWithTrace() {
        val engine = StrabismusLabEngine(platformName = "Test", deviceModel = "Sim")
        val cfg = LabProtocolConfig(
            codingScheme = LabCodingScheme.M_SEQUENCE,
            includeNear = false,
            includeFar = false,
            includeCover = true,
            includePursuit = false,
        )
        engine.startSession(cfg, nowMs = 10_000L)
        assertTrue(engine.live.value.stageWaitingConfirm)
        engine.confirmStageReady(nowMs = 10_000L)
        // 两个位置连续分时，光强恒定，点亮的灯由码值指定。
        val seen = mutableSetOf<Double>()
        for (step in 0 until 20) {
            val (intensity, code) = engine.recordDisplayTick(10_500L + step * 100L)
            assertEquals(1f, intensity)
            seen += code
        }
        assertEquals(setOf(1.0, -1.0), seen)

        // 模拟：0-1s 双眼基线 → 1-3.5s 遮右眼（左眼保持稳态）→ 3.5-5.5s 移开右眼（右眼从 +0.25R 复位到 0.0R，模拟隐斜 22Δ）
        var tMs = 10_000L
        for (i in 0 until 180) {
            tMs = 10_000L + i * 33L
            val sec = (i * 33L) / 1000.0
            val rightCovered = sec in 1.0..3.5
            // 在 3.50s 移开遮盖，3.56s 故意加 1 帧单帧眨眼测试向前回溯精确拐点
            val singleBlink = sec in 3.55..3.59
            val rVis = when {
                rightCovered -> 2f
                singleBlink -> 10f
                else -> 60f
            }
            val rEarOffset = if (singleBlink) 4f else 18f
            val rRelX = when {
                sec < 3.5 -> 0.0f
                sec < 3.65 -> 0.24f // 刚去遮盖时偏心 0.24R (≈21Δ)
                sec < 3.85 -> (0.24f * (1.0 - (sec - 3.65) / 0.20)).toFloat() // 200ms 复位扫视
                else -> 0.0f
            }
            val lEye = EyeLandmarks(
                "LEFT",
                listOf(Point2f(350f, 500f), Point2f(375f, 482f), Point2f(425f, 482f), Point2f(450f, 500f), Point2f(425f, 518f), Point2f(375f, 518f)),
                listOf(Point2f(400f, 500f)),
                90f,
            )
            val rEye = EyeLandmarks(
                "RIGHT",
                listOf(Point2f(650f, 500f), Point2f(675f, 500f - rEarOffset), Point2f(725f, 500f - rEarOffset), Point2f(750f, 500f), Point2f(725f, 500f + rEarOffset), Point2f(675f, 500f + rEarOffset)),
                listOf(Point2f(700f, 500f)),
                90f,
            )
            val lGlint = Point2f(400f, 495f)
            val rGlint = if (!rightCovered && !singleBlink) Point2f(700f + rRelX * 45f, 495f) else null
            val face = FaceMetrics(
                faceBox = BoundingBox(200f, 300f, 900f, 900f),
                leftEye = lEye,
                rightEye = rEye,
                leftOptical = OpticalEyeMeasurement(
                    pupilCenter = lEye.irisPoints.first(),
                    cornealReflex = lGlint,
                    irisDiameterPx = 90f,
                    pupilContrast = 30f,
                    reflexContrast = 90f,
                    rejectionReason = null,
                    irisVisibilityContrast = 60f,
                    reflexCandidates = listOf(ReflexCandidate(lGlint, 90f, 220f, 0.85f, 16f, 3.0f, 0.9f)),
                    reflexConfidence = 0.85f,
                ),
                rightOptical = OpticalEyeMeasurement(
                    pupilCenter = rEye.irisPoints.first(),
                    cornealReflex = rGlint,
                    irisDiameterPx = 90f,
                    pupilContrast = 30f,
                    reflexContrast = if (rGlint != null) 90f else 0f,
                    rejectionReason = if (rGlint == null) "遮盖" else null,
                    irisVisibilityContrast = rVis,
                    reflexCandidates = rGlint?.let { listOf(ReflexCandidate(it, 90f, 220f, 0.85f, 16f, 3.0f, 0.9f)) } ?: emptyList(),
                    reflexConfidence = if (rGlint != null) 0.85f else null,
                ),
                headPose = HeadPoseEstimate(0f, 0f, 0f),
            )
            val frame = FaceLandmarkFrame(
                faces = listOf(face),
                sourceWidth = 1080,
                sourceHeight = 1920,
                timestampMillis = tMs,
                detectionLatencyMillis = 8L,
                fps = 30f,
                analysisElapsedRealtimeMs = tMs,
            )
            engine.onFrame(frame, focalLengthPx = 2200f, nowMs = tMs)
        }
        val report = engine.stopAndBuildReport(tMs + 33L)
        val coverEvent = report.coverRefixations.firstOrNull { it.eventType == "COVER_CONTRALATERAL" }
        val uncoverEvent = report.coverRefixations.firstOrNull { it.eventType == "UNCOVER_IPSILATERAL" }
        assertNotNull(coverEvent, "应记录遮盖瞬间对侧眼事件（显斜特征）")
        assertNotNull(uncoverEvent, "应记录去遮盖同侧眼事件（隐斜/IXT 特征）")
        assertTrue(coverEvent.amplitudePrism < 3.0, "对侧眼无显斜移动，amplitude=${coverEvent.amplitudePrism}")
        assertTrue(uncoverEvent.amplitudePrism > 14.0, "去遮盖同侧眼应捕获 ~21Δ 隐斜复位，amplitude=${uncoverEvent.amplitudePrism}")
        assertTrue(uncoverEvent.trace.size >= 8, "应生成完整毫秒级再注视轨迹曲线")
        assertEquals("遮盖光码未通过", report.coverClassification, "classification=${report.coverClassification}")
    }

    @Test
    fun briefEnvironmentalVdeGlitchDoesNotFalselyTriggerHighRisk() {
        // 复现 v0.9.1 真机误报场景：正视眼在 60 帧稳态采集期间出现 8 帧短时环境反光垂直跳变（约 -26Δ），
        // v0.9.2 的锚点空间离群过滤 + 2.5×MAD 截尾 + 95%CI 下界/稳定性门控应杜绝将其误判为 HIGH_RISK。
        val engine = StrabismusLabEngine(platformName = "Test", deviceModel = "Sim")
        val cfg = LabProtocolConfig(
            codingScheme = LabCodingScheme.STEADY,
            includeNear = true,
            includeFar = false,
            includeCover = false,
            includePursuit = false,
            nearDurationSec = 4,
            lightOffsetXMm = 0.0,
            lightOffsetYMm = 22.0,
        )
        val intr = LabCameraIntrinsics(fx = 2600.0, fy = 2600.0, cx = 540.0, cy = 960.0, lightOffsetXMm = 0.0, lightOffsetYMm = 22.0)
        engine.startSession(cfg, nowMs = 20_000L)
        assertTrue(engine.live.value.stageWaitingConfirm)
        engine.confirmStageReady(nowMs = 20_000L)

        var tMs = 20_000L
        for (i in 0 until 80) {
            tMs = 20_000L + i * 33L
            engine.recordDisplayTick(tMs, screenBrightness = 1.0)
            // 前 68 帧双眼映光垂直对称（正视，VDE≈0），中间 8 帧模拟右眼短时环境反光向下跳变 +12px（≈-26Δ）
            val glitch = i in 30..37
            val lEye = EyeLandmarks(
                "LEFT",
                listOf(Point2f(240f, 800f), Point2f(270f, 782f), Point2f(310f, 782f), Point2f(340f, 800f), Point2f(310f, 818f), Point2f(270f, 818f)),
                listOf(Point2f(290f, 800f)),
                90f,
            )
            val rEye = EyeLandmarks(
                "RIGHT",
                listOf(Point2f(740f, 800f), Point2f(770f, 782f), Point2f(810f, 782f), Point2f(840f, 800f), Point2f(810f, 818f), Point2f(770f, 818f)),
                listOf(Point2f(790f, 800f)),
                90f,
            )
            val lGlint = Point2f(291f, 796f)
            val rGlint = if (glitch) Point2f(780f, 808f) else Point2f(789f, 796f)
            val face = FaceMetrics(
                faceBox = BoundingBox(150f, 500f, 930f, 1300f),
                leftEye = lEye,
                rightEye = rEye,
                leftOptical = OpticalEyeMeasurement(
                    pupilCenter = lEye.irisPoints.first(),
                    cornealReflex = lGlint,
                    irisDiameterPx = 90f,
                    pupilContrast = 30f,
                    reflexContrast = 95f,
                    rejectionReason = null,
                    irisVisibilityContrast = 60f,
                    reflexCandidates = listOf(ReflexCandidate(lGlint, 95f, 230f, 0.88f, 18f, 2.8f, 0.9f)),
                    reflexConfidence = 0.88f,
                ),
                rightOptical = OpticalEyeMeasurement(
                    pupilCenter = rEye.irisPoints.first(),
                    cornealReflex = rGlint,
                    irisDiameterPx = 90f,
                    pupilContrast = 30f,
                    reflexContrast = 95f,
                    rejectionReason = null,
                    irisVisibilityContrast = 60f,
                    reflexCandidates = listOf(ReflexCandidate(rGlint, 95f, 230f, 0.88f, 18f, 2.8f, 0.9f)),
                    reflexConfidence = 0.88f,
                ),
                headPose = HeadPoseEstimate(0f, 0f, 0f),
            )
            val frame = FaceLandmarkFrame(
                faces = listOf(face),
                sourceWidth = 1080,
                sourceHeight = 1920,
                timestampMillis = tMs,
                detectionLatencyMillis = 8L,
                fps = 30f,
                analysisElapsedRealtimeMs = tMs,
            )
            engine.onFrameWithIntrinsics(frame, intr, nowMs = tMs)
        }
        val report = engine.stopAndBuildReport(tMs + 33L)
        assertTrue(report.riskGrade != LabRiskGrade.HIGH_RISK, "短时环境反光跳变绝不应触发 HIGH_RISK，实际=${report.riskGrade}, headline=${report.headline}")
        val vde = abs(report.nearMetrics?.vde3dPrism ?: 0.0)
        assertTrue(vde < 4.0, "MAD/锚点过滤后正视眼 3D VDE 应保持在 4Δ 内，实际=$vde")
    }

    @Test
    fun symmetricPhysiologicalAngleKappaDoesNotTriggerStrabismus() {
        // 复现 v0.9.2 实测发现：健康人双眼存在对称正 Kappa 角（两眼映光同时偏鼻侧约 0.10 R），
        // 导致 3D 聚散分量 verg3d = leftNasal + rightNasal ≈ +18Δ~20Δ；
        // v0.9.3 主 3D HDE 必须采用抵消双目对称 κ 角的 3D 不对称分量，健康正视眼应稳定判为 NORMAL。
        val engine = StrabismusLabEngine(platformName = "Test", deviceModel = "Sim")
        val cfg = LabProtocolConfig(
            codingScheme = LabCodingScheme.STEADY,
            includeNear = true,
            includeFar = false,
            includeCover = false,
            includePursuit = false,
            nearDurationSec = 4,
            lightOffsetXMm = 0.0,
            lightOffsetYMm = 22.0,
        )
        val intr = LabCameraIntrinsics(fx = 2595.0, fy = 2595.0, cx = 1080.0, cy = 1920.0, lightOffsetXMm = 0.0, lightOffsetYMm = 22.0)
        engine.startSession(cfg, nowMs = 30_000L)
        engine.confirmStageReady(nowMs = 30_000L)

        var tMs = 30_000L
        for (i in 0 until 60) {
            tMs = 30_000L + i * 33L
            engine.recordDisplayTick(tMs, screenBrightness = 1.0)
            // 非镜像前摄坐标系（与 iPhone 一致）：leftIrisX=1440 > rightIrisX=900，nasalSign = -1
            // 双目对称正 κ 角：左眼映光偏鼻侧（-x，-0.10R = -5.4px），右眼映光偏鼻侧（+x，+0.10R = +5.4px）
            val lEye = EyeLandmarks(
                "LEFT",
                listOf(Point2f(1390f, 1600f), Point2f(1420f, 1580f), Point2f(1460f, 1580f), Point2f(1490f, 1600f), Point2f(1460f, 1620f), Point2f(1420f, 1620f)),
                listOf(Point2f(1440f, 1600f)),
                108f,
            )
            val rEye = EyeLandmarks(
                "RIGHT",
                listOf(Point2f(850f, 1600f), Point2f(880f, 1580f), Point2f(920f, 1580f), Point2f(950f, 1600f), Point2f(920f, 1620f), Point2f(880f, 1620f)),
                listOf(Point2f(900f, 1600f)),
                108f,
            )
            val lGlint = Point2f(1440f - 5.4f, 1600f - 10.0f)
            val rGlint = Point2f(900f + 5.4f, 1600f - 10.0f)
            val face = FaceMetrics(
                faceBox = BoundingBox(600f, 1200f, 1740f, 2400f),
                leftEye = lEye,
                rightEye = rEye,
                leftOptical = OpticalEyeMeasurement(
                    pupilCenter = lEye.irisPoints.first(),
                    cornealReflex = lGlint,
                    irisDiameterPx = 108f,
                    pupilContrast = 30f,
                    reflexContrast = 95f,
                    rejectionReason = null,
                    irisVisibilityContrast = 60f,
                    reflexCandidates = listOf(ReflexCandidate(lGlint, 95f, 230f, 0.90f, 18f, 2.8f, 0.9f)),
                    reflexConfidence = 0.90f,
                ),
                rightOptical = OpticalEyeMeasurement(
                    pupilCenter = rEye.irisPoints.first(),
                    cornealReflex = rGlint,
                    irisDiameterPx = 108f,
                    pupilContrast = 30f,
                    reflexContrast = 95f,
                    rejectionReason = null,
                    irisVisibilityContrast = 60f,
                    reflexCandidates = listOf(ReflexCandidate(rGlint, 95f, 230f, 0.90f, 18f, 2.8f, 0.9f)),
                    reflexConfidence = 0.90f,
                ),
                headPose = HeadPoseEstimate(0f, 0f, 0f),
            )
            val frame = FaceLandmarkFrame(
                faces = listOf(face),
                sourceWidth = 2160,
                sourceHeight = 3840,
                timestampMillis = tMs,
                detectionLatencyMillis = 8L,
                fps = 30f,
                analysisElapsedRealtimeMs = tMs,
            )
            engine.onFrameWithIntrinsics(frame, intr, nowMs = tMs)
        }
        val report = engine.stopAndBuildReport(tMs + 33L)
        val nm = report.nearMetrics
        assertNotNull(nm)
        assertTrue(abs(nm.hdeVergence3dPrism ?: 0.0) > 12.0, "应能复现对称 κ 角引起的聚散分量偏置，实际=${nm.hdeVergence3dPrism}")
        assertTrue(abs(nm.rawAsymmetryPrism ?: 99.0) < 3.0, "不对称对照量应抵消双目对称 κ 角")
        assertEquals(LabRiskGrade.INCONCLUSIVE, report.riskGrade, "缺少单眼标定，不从双眼不对称量判正常，实际=${report.riskGrade}, headline=${report.headline}")
    }

    @Test
    fun manchester250msAtRealisticIphoneLagDecodesWithoutTransitionCollapse() {
        // 复现 Run #2 真机故障：250ms 曼彻斯特双相（半码元 125ms）在 83.3ms 真实硬件延迟 + 更亮恒定窗面反光下，
        // 旧版固定 33ms 种子延迟导致正负抵消且 96% 帧被吞成 TRANSITION；v0.9.4 延迟网格搜索 + 短脉宽时间线应稳过。
        val chipSec = 0.25
        val durationSec = 16.0
        val startSec = 200.0
        val trueLagSec = 2.5 / 30.0 // 83.3ms，贴近真机 iPhone 实测延迟
        val scheme = LabCodingScheme.MANCHESTER

        val events = mutableListOf<LabDisplayEvent>()
        var t = 0.0
        while (t < durationSec) {
            val code = StimulusCodeV8.codeValue(t, chipSec, scheme)
            val intensity = StimulusCodeV8.intensity(t, chipSec, scheme)
            events += LabDisplayEvent(
                hostTimeSec = startSec + t,
                callbackHostTimeSec = startSec + t,
                intensity = intensity,
                code = code,
                chip = (t / chipSec).toInt(),
                elapsedSec = t,
            )
            t += 1.0 / 60.0
        }

        val obsFrames = mutableListOf<GlintObservationFrame>()
        val totalFrames = (durationSec * 30).toInt()
        for (i in 0 until totalFrames) {
            val host = startSec + i / 30.0
            val codeAtCam = StimulusCodeV8.codeValue((host - startSec - trueLagSec).coerceAtLeast(0.0), chipSec, scheme)
            val lightOn = codeAtCam > 0.0
            val cands = mutableListOf<ReflexCandidate>()
            // 恒定更亮且稍大的环境窗面反光（右偏）
            cands += ReflexCandidate(
                point = Point2f(122f, 102f),
                contrast = 135f,
                brightness = 240f,
                quality = 0.85f,
                snr = 20f,
                diameterPx = 5.6f,
                shapeScore = 0.80f,
            )
            if (lightOn) {
                cands += ReflexCandidate(
                    point = Point2f(96f, 92f),
                    contrast = 78f,
                    brightness = 205f,
                    quality = 0.78f,
                    snr = 14f,
                    diameterPx = 3.5f,
                    shapeScore = 0.90f,
                )
            }
            obsFrames += GlintObservationFrame(
                frameIndex = i + 1,
                hostTimeSec = host,
                irisCenterX = 100.0,
                irisCenterY = 100.0,
                irisRadiusPx = 50.0,
                distanceCm = 33.0,
                exposureSec = 0.015,
                visible = true,
                candidates = cands,
            )
        }

        val result = CornealCodeV8Analyzer.analyze(
            eye = "LEFT",
            frames = obsFrames,
            displayEvents = events,
            startHostTimeSec = startSec,
            durationSec = durationSec,
            chipSec = chipSec,
            scheme = scheme,
            stimulusDiameterMm = 22.0,
            searchRadiusFraction = 0.80f,
            fps = 30,
        )

        assertTrue(result.codeVerified, "250ms 曼彻斯特应通过 63 错位码验证: train=${result.trainCorrelation}, held=${result.heldOutCorrelation}, wrong=${result.maxWrongCodeCorrelation}")
        assertTrue((result.heldOutCorrelation ?: 0.0) > 0.65, "heldOut=${result.heldOutCorrelation}")
        assertTrue(abs((result.lagMs ?: -999.0) - trueLagSec * 1000.0) <= 35.0, "lagMs=${result.lagMs}")
        assertTrue(abs((result.referenceRelX ?: 1.0) - (-4.0 / 50.0)) < 0.10, "refX=${result.referenceRelX}")
        assertTrue(abs((result.referenceRelY ?: 1.0) - (-8.0 / 50.0)) < 0.10, "refY=${result.referenceRelY}")
        val audit = assertNotNull(result.emissionAudit)
        assertTrue(audit.stableOnFrames >= 80, "稳定 ON 帧不应被吞成 TRANSITION，实际=${audit.stableOnFrames}, trans=${audit.transitionFrames}")
        assertTrue(audit.stableOffFrames >= 80, "稳定 OFF 帧不应被吞成 TRANSITION，实际=${audit.stableOffFrames}")
        assertEquals(0, audit.finalOffMeasurements)
    }

    @Test
    fun partialFingerOcclusionSuppressesFalseHighVisibilityAndKeepsCoverDetected() {
        // 复现 Run #1 #1117 / 71.3s 半遮盖故障：手指覆盖左眼外侧并切入虹膜一半（亮肤色 145），
        // 另一侧残留暗虹膜阴影（灰度 14）；旧版 visibilityContrast 算出虚假高值 ~95 误判为已移开遮盖。
        val testEye = EyeLandmarks(
            label = "LEFT",
            earPoints = listOf(
                Point2f(20f, 40f), Point2f(40f, 26f), Point2f(80f, 26f),
                Point2f(100f, 40f), Point2f(80f, 54f), Point2f(40f, 54f),
            ),
            irisPoints = listOf(Point2f(60f, 40f)),
            irisDiameterPx = 28f,
        )
        val openImage = object : GrayImage {
            override val width = 120
            override val height = 80
            override fun grayRegion(left: Int, top: Int, width: Int, height: Int) = IntArray(width * height) { i ->
                val x = left + i % width
                val y = top + i / width
                val d = sqrt(((x - 60) * (x - 60) + (y - 40) * (y - 40)).toDouble())
                when {
                    d <= 14.0 -> 24
                    else -> 115
                }
            }
        }
        val partialFingerImage = object : GrayImage {
            override val width = 120
            override val height = 80
            override fun grayRegion(left: Int, top: Int, width: Int, height: Int) = IntArray(width * height) { i ->
                val x = left + i % width
                when {
                    // 右半边被亮肤色手指覆盖（切入虹膜中心 x >= 60）
                    x >= 60 -> 148
                    // 左半边被指缝阴影与残余虹膜占据
                    x >= 46 -> 14
                    else -> 48
                }
            }
        }

        val openOpt = assertNotNull(EyeOpticalAlgorithm.measureScreenPoint(openImage, testEye, 0.80f))
        val partialOpt = assertNotNull(EyeOpticalAlgorithm.measureScreenPoint(partialFingerImage, testEye, 0.80f))
        assertTrue((openOpt.irisVisibilityContrast ?: 0f) > 50f, "正常睁眼可见性应高: ${openOpt.irisVisibilityContrast}")
        assertTrue((partialOpt.irisVisibilityContrast ?: 99f) < 5f, "手指半遮盖可见性应归零: ${partialOpt.irisVisibilityContrast}")

        // 喂入 CoverDetector 验证不会把半遮盖误判为「移开遮盖」
        val detector = CoverDetector()
        fun makeFace(lVis: Float, rVis: Float) = FaceMetrics(
            faceBox = BoundingBox(0f, 0f, 300f, 300f),
            leftEye = testEye,
            rightEye = testEye.copy(label = "RIGHT"),
            leftOptical = openOpt.copy(irisVisibilityContrast = lVis),
            rightOptical = openOpt.copy(irisVisibilityContrast = rVis),
            headPose = HeadPoseEstimate(0f, 0f, 0f),
        )
        repeat(6) { detector.observe(it * 100L, makeFace(openOpt.irisVisibilityContrast!!, openOpt.irisVisibilityContrast!!), true, learn = true) }
        detector.resetCandidate()
        var obs: CoverDetector.Observation? = null
        repeat(6) {
            obs = detector.observe(1_000L + it * 100L, makeFace(partialOpt.irisVisibilityContrast!!, openOpt.irisVisibilityContrast!!), true, learn = false)
        }
        assertEquals(VisionEye.LEFT, obs?.covered, "半遮盖左眼应稳定识别为遮盖 LEFT，绝不能误判成未遮盖")
    }

    @Test
    fun steadyModePrefersCompactScreenGlintOverOversizedCeilingLampAndReusesVerifiedAnchorInCover() {
        // 复现 Run #3 常亮右眼误锁 6.5px 天花板大灯，以及 Run #1 遮盖阶段常亮跳点问题
        val chipSec = 0.25
        val durationSec = 6.0
        val startSec = 300.0
        val events = (0 until 180).map { i ->
            val t = i / 30.0
            LabDisplayEvent(startSec + t, startSec + t, 1.0, 1.0, (t / chipSec).toInt(), t)
        }
        // 在 STEADY 模式下，天花板大灯（直径 6.5px）比真实白点（直径 3.5px）对比度更高，但非对称斑径惩罚应锁定真实白点
        val steadyFrames = (0 until 180).map { i ->
            GlintObservationFrame(
                frameIndex = i + 1,
                hostTimeSec = startSec + i / 30.0,
                irisCenterX = 100.0,
                irisCenterY = 100.0,
                irisRadiusPx = 54.0,
                distanceCm = 33.0,
                exposureSec = 0.015,
                visible = true,
                candidates = listOf(
                    ReflexCandidate(Point2f(92f, 91f), contrast = 115f, brightness = 245f, quality = 0.72f, snr = 18f, diameterPx = 6.5f, shapeScore = 0.55f),
                    ReflexCandidate(Point2f(102f, 90f), contrast = 88f, brightness = 225f, quality = 0.75f, snr = 15f, diameterPx = 3.5f, shapeScore = 0.88f),
                ),
            )
        }
        val steadyRes = CornealCodeV8Analyzer.analyze(
            eye = "RIGHT",
            frames = steadyFrames,
            displayEvents = events,
            startHostTimeSec = startSec,
            durationSec = durationSec,
            chipSec = chipSec,
            scheme = LabCodingScheme.STEADY,
            stimulusDiameterMm = 22.0,
            fps = 30,
        )
        assertTrue(abs((steadyRes.referenceRelX ?: -1.0) - (2.0 / 54.0)) < 0.08, "常亮模式应锁定 3.5px 真实白点而非 6.5px 天花板灯: refX=${steadyRes.referenceRelX}")

        // 在遮盖常亮阶段，即便干扰点尺寸相近且更亮，传入看近已验证光码锚点 anchorPrior 后应牢牢锁定真实白点
        val coverFrames = (0 until 180).map { i ->
            GlintObservationFrame(
                frameIndex = i + 1,
                hostTimeSec = startSec + i / 30.0,
                irisCenterX = 100.0,
                irisCenterY = 100.0,
                irisRadiusPx = 54.0,
                distanceCm = 33.0,
                exposureSec = 0.015,
                visible = true,
                candidates = listOf(
                    ReflexCandidate(Point2f(78f, 91f), contrast = 150f, brightness = 250f, quality = 0.90f, snr = 22f, diameterPx = 3.6f, shapeScore = 0.90f),
                    ReflexCandidate(Point2f(102f, 90f), contrast = 85f, brightness = 220f, quality = 0.76f, snr = 15f, diameterPx = 3.5f, shapeScore = 0.88f),
                ),
            )
        }
        val coverRes = CornealCodeV8Analyzer.analyze(
            eye = "RIGHT",
            frames = coverFrames,
            displayEvents = events,
            startHostTimeSec = startSec,
            durationSec = durationSec,
            chipSec = chipSec,
            scheme = LabCodingScheme.STEADY,
            stimulusDiameterMm = 22.0,
            fps = 30,
            anchorPrior = Point2f((2.0 / 54.0).toFloat(), (-10.0 / 54.0).toFloat()),
        )
        assertTrue(abs((coverRes.referenceRelX ?: -1.0) - (2.0 / 54.0)) < 0.08, "复用看近锚点后遮盖阶段应抵抗更亮干扰点: refX=${coverRes.referenceRelX}")
    }

    /**
     * 冻结前验收 1：成功例归档 JSON 离线重放与在线报告完全一致，
     * 且可在不重采的前提下对同一数据包执行 0.80R vs 0.60R、光码 vs 常亮、线性 vs 3D 球面配对消融。
     */
    @Test
    fun archivedSessionSupportsExactOfflineReplayAndControlledAblation() {
        val intrinsics = LabCameraIntrinsics(
            fx = 2600.0,
            fy = 2600.0,
            cx = 1080.0,
            cy = 1920.0,
            lightOffsetXMm = 1.5,
            lightOffsetYMm = 21.0,
        )
        val cfg = LabProtocolConfig(
            subjectId = "REPLAY-OK",
            codingScheme = LabCodingScheme.M_SEQUENCE,
            searchRadiusFraction = 0.80f,
            chipDurationMs = 250L,
            nearDurationSec = 10,
            includeNear = true,
            includeFar = false,
            includeCover = false,
            includePursuit = false,
            lightOffsetXMm = 1.5,
            lightOffsetYMm = 21.0,
            reactionBufferMs = 0L,
        )
        val engine = StrabismusLabEngine(platformName = "TestOS", deviceModel = "RefPhone-1")
        engine.configureAuditContext(
            appVersion = "0.9.5-lab (2)",
            gitCommit = "test123",
            clockDomain = "monotonic_ms",
            displayClockDomain = "monotonic_ms",
        )
        val t0 = 100_000L
        engine.startSession(cfg, t0)
        engine.confirmStageReady(t0)

        val chipSec = cfg.chipDurationMs / 1000.0
        val lagMs = 33L
        val leftIris = Point2f(820f, 1500f)
        val rightIris = Point2f(1340f, 1500f)
        val irisD = 92f // radius = 46px; 0.60R = 27.6px, 0.80R = 36.8px
        val leftEar = listOf(
            Point2f(750f, 1500f), Point2f(790f, 1465f), Point2f(850f, 1465f),
            Point2f(890f, 1500f), Point2f(850f, 1535f), Point2f(790f, 1535f),
        )
        val rightEar = listOf(
            Point2f(1270f, 1500f), Point2f(1310f, 1465f), Point2f(1370f, 1465f),
            Point2f(1410f, 1500f), Point2f(1370f, 1535f), Point2f(1310f, 1535f),
        )

        var report: LabSessionReport? = null
        val totalTicks = cfg.nearDurationSec * 30 + 2
        for (i in 0..totalTicks) {
            val nowMs = t0 + (i * 1000L) / 30L
            engine.recordDisplayTick(nowMs, screenBrightness = 1.0)
            val camElapsedSec = ((nowMs - t0 - lagMs).coerceAtLeast(0L)) / 1000.0
            val lightOn = StimulusCodeV8.codeValue(camElapsedSec, chipSec, LabCodingScheme.M_SEQUENCE) > 0.0

            // 左眼大偏心编码映光（偏鼻侧 32px = 0.695R，落在 0.60R 外、0.80R 内）+ 恒定更亮干扰反光
            val lCands = buildList {
                add(ReflexCandidate(Point2f(leftIris.x - 10f, leftIris.y + 12f), contrast = 150f, brightness = 248f, quality = 0.90f, snr = 22f, diameterPx = 3.2f, shapeScore = 0.90f))
                if (lightOn) {
                    add(ReflexCandidate(Point2f(leftIris.x + 32f, leftIris.y - 4f), contrast = 92f, brightness = 220f, quality = 0.80f, snr = 16f, diameterPx = 2.8f, shapeScore = 0.88f))
                }
            }
            // 右眼近中心编码映光 + 恒定更亮干扰反光
            val rCands = buildList {
                add(ReflexCandidate(Point2f(rightIris.x + 14f, rightIris.y + 12f), contrast = 148f, brightness = 248f, quality = 0.90f, snr = 22f, diameterPx = 3.2f, shapeScore = 0.90f))
                if (lightOn) {
                    add(ReflexCandidate(Point2f(rightIris.x - 2f, rightIris.y - 4f), contrast = 90f, brightness = 218f, quality = 0.80f, snr = 16f, diameterPx = 2.8f, shapeScore = 0.88f))
                }
            }
            val face = FaceMetrics(
                faceBox = BoundingBox(600f, 1100f, 1560f, 2100f),
                leftEye = EyeLandmarks("LEFT", leftEar, listOf(leftIris), irisD),
                rightEye = EyeLandmarks("RIGHT", rightEar, listOf(rightIris), irisD),
                headPose = HeadPoseEstimate(0f, 0f, 0f),
                leftOptical = OpticalEyeMeasurement(
                    pupilCenter = leftIris,
                    cornealReflex = lCands.firstOrNull()?.point,
                    irisDiameterPx = irisD,
                    pupilContrast = 30f,
                    reflexContrast = 92f,
                    rejectionReason = null,
                    irisVisibilityContrast = 68f,
                    reflexCandidates = lCands,
                    reflexConfidence = 0.8f,
                ),
                rightOptical = OpticalEyeMeasurement(
                    pupilCenter = rightIris,
                    cornealReflex = rCands.firstOrNull()?.point,
                    irisDiameterPx = irisD,
                    pupilContrast = 30f,
                    reflexContrast = 90f,
                    rejectionReason = null,
                    irisVisibilityContrast = 68f,
                    reflexCandidates = rCands,
                    reflexConfidence = 0.8f,
                ),
            )
            val frame = FaceLandmarkFrame(
                faces = listOf(face),
                sourceWidth = 2160,
                sourceHeight = 3840,
                timestampMillis = 1_700_000_000_000L + i * 33L,
                detectionLatencyMillis = 12L,
                fps = 30f,
                analysisElapsedRealtimeMs = nowMs,
                sourceElapsedRealtimeMs = nowMs - 8L,
            )
            val meta = LabFrameCaptureMeta(
                exposureSec = 0.012,
                exposureSource = "CAMERA2_CAPTURE_RESULT",
                sourceTimestampMs = nowMs - 8L,
                intrinsicsSource = "CALIBRATED_CHESSBOARD",
                mirrored = false,
                cropNote = "4K_16_9_FULL",
                exposureLocked = true,
                droppedSincePrev = if (i % 50 == 0 && i > 0) 1 else 0,
            )
            report = engine.onFrameWithAudit(frame, intrinsics, nowMs, meta)
            if (report != null) break
        }
        val online = assertNotNull(report)
        assertEquals(LabSessionStatus.COMPLETED, online.sessionStatus)
        assertEquals(2, online.schemaVersion)
        assertEquals("0.9.5-lab (2)", online.auditMeta.appVersion)
        assertEquals("test123", online.auditMeta.gitCommit)
        assertEquals("CALIBRATED_CHESSBOARD", online.auditMeta.intrinsicsSource)
        assertEquals("CAMERA2_CAPTURE_RESULT", online.auditMeta.exposureSource)
        assertEquals("CUSTOM_MEASURED", online.auditMeta.lightOffsetCalibrationSource)
        assertTrue(online.auditMeta.droppedFramesCount > 0)
        assertTrue(online.displayEvents.isNotEmpty())
        assertTrue(online.toDisplayEventsJsonl().contains("\"stage\":\"NEAR_FIXATION\""))
        assertTrue(online.frames.any { it.leftCandidates.size >= 2 && it.exposureSource == "CAMERA2_CAPTURE_RESULT" })

        // 1) JSON 序列化往返后，纯离线重放结果应与在线报告严格一致
        val restored = LabSessionReport.fromJson(online.toJson(pretty = false))
        val replayed = StrabismusLabReplay.replaySession(restored)
        val onlineNear = assertNotNull(online.nearMetrics)
        val replayNear = assertNotNull(replayed.near?.metrics)
        assertTrue(onlineNear.leftCodeVerified && onlineNear.rightCodeVerified)
        assertEquals(onlineNear.leftCodeVerified, replayNear.leftCodeVerified)
        assertEquals(onlineNear.rightCodeVerified, replayNear.rightCodeVerified)
        assertNull(onlineNear.hde3dPrism)
        assertNull(replayNear.hde3dPrism)
        assertEquals(onlineNear.rawAsymmetryPrism!!, replayNear.rawAsymmetryPrism!!, 1e-6)
        assertEquals(onlineNear.hdePrism!!, replayNear.hdePrism!!, 1e-6)
        val onlineSigma = assertNotNull(onlineNear.sigmaGeomHdePrism, "在线引擎必须输出解析雅可比 σ_geom")
        assertTrue(onlineSigma > 0.2 && onlineSigma.isFinite(), "sigmaGeom=$onlineSigma")
        assertTrue((onlineNear.physicalQualityScore ?: -1.0) in 0.0..1.0)

        // 2) 配对消融：离线将搜索半径从 0.80R 收窄至 0.60R，左眼 0.695R 编码真映光应被裁掉导致左眼光码不再通过
        val replay060 = StrabismusLabReplay.replaySession(restored, LabReplayOptions(searchRadiusOverride = 0.60f))
        assertFalse(replay060.near?.leftCode?.codeVerified == true, "0.60R 应裁掉位于 0.695R 的大偏角真映光")
        assertTrue(replay060.near?.rightCode?.codeVerified == true, "右眼近中心映光在 0.60R 下仍应通过")

        // 3) 配对消融：离线强制改为 STEADY 常亮对照，恒定更亮干扰反光应把锚点拖偏，与光码真值显著分离
        val replaySteady = StrabismusLabReplay.replaySession(restored, LabReplayOptions(codingSchemeOverride = LabCodingScheme.STEADY))
        assertNotNull(replaySteady.near?.metrics?.rawAsymmetryPrism)
        assertTrue(
            abs(replaySteady.near!!.metrics!!.rawAsymmetryPrism!! - replayNear.rawAsymmetryPrism!!) > 20.0,
            "常亮对照应被更亮干扰反光拖偏: steady=${replaySteady.near!!.metrics!!.rawAsymmetryPrism}, coded=${replayNear.rawAsymmetryPrism}",
        )
    }

    /**
     * 冻结前验收 2 & 3：镜片/干扰拒判例可离线追溯候选与相关性，中途取消会话亦可落盘留痕（含丢帧与显示事件）。
     */
    @Test
    fun cancelledAndRejectedSessionsRemainAuditableAndReplayable() {
        val intrinsics = LabCameraIntrinsics(fx = 2400.0, fy = 2400.0, cx = 960.0, cy = 1280.0)
        val cfg = LabProtocolConfig(
            subjectId = "CANCEL-TEST",
            codingScheme = LabCodingScheme.M_SEQUENCE,
            nearDurationSec = 16,
            includeNear = true,
            includeFar = false,
            includeCover = false,
            includePursuit = false,
            reactionBufferMs = 0L,
        )
        val engine = StrabismusLabEngine(platformName = "iOS 18.2", deviceModel = "iPhone16,2")
        engine.configureAuditContext(appVersion = "0.9.5 (6)", gitCommit = "ios-bundle", clockDomain = "ProcessInfo.systemUptime")
        val t0 = 50_000L
        engine.startSession(cfg, t0)
        engine.confirmStageReady(t0)

        // 模拟 4 秒采集期间仅存在静态镜片/背景反光（无编码响应），并夹杂丢帧，随后用户中途取消
        val leftIris = Point2f(700f, 1200f)
        val rightIris = Point2f(1220f, 1200f)
        val irisD = 88f
        val lEar = listOf(
            Point2f(640f, 1200f), Point2f(675f, 1170f), Point2f(725f, 1170f),
            Point2f(760f, 1200f), Point2f(725f, 1230f), Point2f(675f, 1230f),
        )
        val rEar = listOf(
            Point2f(1160f, 1200f), Point2f(1195f, 1170f), Point2f(1245f, 1170f),
            Point2f(1280f, 1200f), Point2f(1245f, 1230f), Point2f(1195f, 1230f),
        )
        for (i in 0 until 120) {
            val nowMs = t0 + i * 33L
            engine.recordDisplayTick(nowMs, 1.0)
            val lCand = ReflexCandidate(Point2f(708f, 1192f), 110f, 230f, 0.82f, 16f, 3.0f, 0.85f)
            val rCand = ReflexCandidate(Point2f(1212f, 1192f), 110f, 230f, 0.82f, 16f, 3.0f, 0.85f)
            val face = FaceMetrics(
                faceBox = BoundingBox(500f, 900f, 1400f, 1700f),
                leftEye = EyeLandmarks("LEFT", lEar, listOf(leftIris), irisD),
                rightEye = EyeLandmarks("RIGHT", rEar, listOf(rightIris), irisD),
                headPose = HeadPoseEstimate(0f, 0f, 0f),
                leftOptical = OpticalEyeMeasurement(
                    pupilCenter = leftIris,
                    cornealReflex = lCand.point,
                    irisDiameterPx = irisD,
                    pupilContrast = 30f,
                    reflexContrast = 110f,
                    rejectionReason = null,
                    irisVisibilityContrast = 60f,
                    reflexCandidates = listOf(lCand),
                    reflexConfidence = 0.82f,
                ),
                rightOptical = OpticalEyeMeasurement(
                    pupilCenter = rightIris,
                    cornealReflex = rCand.point,
                    irisDiameterPx = irisD,
                    pupilContrast = 30f,
                    reflexContrast = 110f,
                    rejectionReason = null,
                    irisVisibilityContrast = 60f,
                    reflexCandidates = listOf(rCand),
                    reflexConfidence = 0.82f,
                ),
            )
            val frame = FaceLandmarkFrame(
                faces = listOf(face),
                sourceWidth = 1920,
                sourceHeight = 2560,
                timestampMillis = 1_700_000_000_000L + i * 33L,
                detectionLatencyMillis = 10L,
                fps = 30f,
                analysisElapsedRealtimeMs = nowMs,
                sourceElapsedRealtimeMs = nowMs - 4L,
            )
            engine.onFrameWithAudit(
                frame = frame,
                intrinsics = intrinsics,
                nowMs = nowMs,
                captureMeta = LabFrameCaptureMeta(
                    exposureSec = 0.016,
                    exposureSource = "AVCAPTURE_DEVICE",
                    sourceTimestampMs = nowMs - 4L,
                    intrinsicsSource = "AVCAPTURE_INTRINSIC_MATRIX",
                    cropNote = "AVCAPTURE_1080P_FALLBACK_1920x2560",
                    exposureLocked = true,
                    droppedSincePrev = if (i % 20 == 0) 2 else 0,
                ),
            )
        }
        val cancelled = assertNotNull(engine.cancelAndBuildReport(t0 + 4_000L, "USER_CANCELLED"))
        assertEquals(LabSessionStatus.CANCELLED, cancelled.sessionStatus)
        assertEquals("USER_CANCELLED_AT_NEAR_FIXATION", cancelled.terminationReason)
        assertEquals(12, cancelled.auditMeta.droppedFramesCount)
        assertEquals("AVCAPTURE_1080P_FALLBACK_1920x2560", cancelled.auditMeta.cropNote)
        assertEquals("AVCAPTURE_INTRINSIC_MATRIX", cancelled.auditMeta.intrinsicsSource)
        assertFalse(cancelled.nearMetrics?.leftCodeVerified == true)
        assertFalse(cancelled.nearMetrics?.rightCodeVerified == true)
        assertTrue(cancelled.displayEvents.isNotEmpty())

        // 归档后仍可离线重放确认拒判与候选完整保留
        val replayed = StrabismusLabReplay.replaySession(LabSessionReport.fromJson(cancelled.toJson()))
        assertFalse(replayed.near?.leftCode?.codeVerified == true)
        assertEquals(120, replayed.near?.frames?.size)
        assertTrue(replayed.near!!.frames.all { it.leftCandidates.size == 1 && it.exposureSource == "AVCAPTURE_DEVICE" })
    }

    @Test
    fun ptmfDetectsWeakCodedGlintUnderStaticGlareAndRefinesDecenteredIris() {
        val chipSec = 0.125
        val durationSec = 8.0
        val startSec = 200.0
        val trueLagSec = 0.0833
        val scheme = LabCodingScheme.M_SEQUENCE
        val n = 64
        val halfRadius = 1.45f
        val rPx = (n * 0.5) / halfRadius.toDouble()

        val events = mutableListOf<LabDisplayEvent>()
        var t = 0.0
        while (t <= durationSec + 0.05) {
            events += LabDisplayEvent(
                hostTimeSec = startSec + t,
                callbackHostTimeSec = startSec + t,
                intensity = StimulusCodeV8.intensity(t, chipSec, scheme),
                code = StimulusCodeV8.codeValue(t, chipSec, scheme),
                chip = (t / chipSec).toInt(),
                elapsedSec = t,
            )
            t += 1.0 / 60.0
        }

        // 模拟戴镜场景：MediaPipe 虹膜中心向右拉偏 +0.14R（即真实暗虹膜中心在 -0.14R），
        // 紧邻真映光 3.5px 处有一颗更亮的静态顶灯反光（+55），上方还有一片大面积同步闪烁的镜片弥散光斑（+18），
        // 而真实角膜映光很弱（仅 +12 灰度级，低于旧版 signal>=14 硬阈值）且叠加 ±1px 帧间抖动。
        val trueIrisShiftRelX = -0.14
        val trueGlintRelX = -0.10
        val trueGlintRelY = -0.12

        fun renderPatch(lightOn: Boolean, jitterX: Double, jitterY: Double): NormalizedEyePatch {
            val pixels = ByteArray(n * n)
            val halfN = n * 0.5
            val irisCx = halfN + trueIrisShiftRelX * rPx
            val irisCy = halfN
            val glintX = halfN + trueGlintRelX * rPx + jitterX
            val glintY = halfN + trueGlintRelY * rPx + jitterY
            val staticX = glintX + 4.0
            val staticY = glintY - 2.0
            val broadLensX = halfN + 0.15 * rPx
            val broadLensY = halfN - 0.55 * rPx
            for (y in 0 until n) {
                for (x in 0 until n) {
                    val dIris = kotlin.math.hypot(x - irisCx, y - irisCy)
                    var v = if (dIris <= rPx) 52.0 else 175.0
                    // 静态强顶灯亮点
                    val ds2 = (x - staticX) * (x - staticX) + (y - staticY) * (y - staticY)
                    v += 55.0 * kotlin.math.exp(-ds2 / (2.0 * 1.1 * 1.1))
                    if (lightOn) {
                        // 紧凑弱真角膜映光（仅 +12 灰度级）
                        val dg2 = (x - glintX) * (x - glintX) + (y - glintY) * (y - glintY)
                        v += 12.0 * kotlin.math.exp(-dg2 / (2.0 * 1.0 * 1.0))
                        // 大面积同步闪烁镜片弥散反光（sigma = 7px，应被 DoG 带通抑制）
                        val dl2 = (x - broadLensX) * (x - broadLensX) + (y - broadLensY) * (y - broadLensY)
                        v += 18.0 * kotlin.math.exp(-dl2 / (2.0 * 7.0 * 7.0))
                    }
                    pixels[y * n + x] = v.toInt().coerceIn(0, 255).toByte()
                }
            }
            return NormalizedEyePatch(size = n, halfRadius = halfRadius, pixels = pixels)
        }

        val leftObs = mutableListOf<GlintObservationFrame>()
        val rightObs = mutableListOf<GlintObservationFrame>()
        for (i in 0 until 240) {
            val host = startSec + i / 30.0
            val codeAtCam = StimulusCodeV8.codeValue((host - startSec - trueLagSec).coerceAtLeast(0.0), chipSec, scheme)
            val on = codeAtCam > 0.0
            val jx = if (i % 3 == 0) 0.9 else if (i % 3 == 1) -0.9 else 0.0
            val jy = if (i % 2 == 0) 0.5 else -0.5
            val patch = renderPatch(lightOn = on, jitterX = jx, jitterY = jy)
            leftObs += GlintObservationFrame(
                frameIndex = i + 1,
                hostTimeSec = host,
                irisCenterX = 1400.0,
                irisCenterY = 1600.0,
                irisRadiusPx = 54.0,
                distanceCm = 33.0,
                exposureSec = 0.018,
                visible = true,
                candidates = emptyList(),
                normalizedPatch = patch,
                eyeOpen = true,
            )
            rightObs += GlintObservationFrame(
                frameIndex = i + 1,
                hostTimeSec = host,
                irisCenterX = 880.0,
                irisCenterY = 1600.0,
                irisRadiusPx = 54.0,
                distanceCm = 33.0,
                exposureSec = 0.018,
                visible = true,
                candidates = emptyList(),
                normalizedPatch = patch,
                eyeOpen = true,
            )
        }

        val (lRes, rRes) = CornealCodePtmfAnalyzer.analyzePair(
            leftFrames = leftObs,
            rightFrames = rightObs,
            displayEvents = events,
            startHostTimeSec = startSec,
            durationSec = durationSec,
            chipSec = chipSec,
            scheme = scheme,
            stimulusDiameterMm = 22.0,
            searchRadiusFraction = 0.80f,
            fps = 30,
        )
        assertNotNull(lRes)
        assertNotNull(rRes)
        assertEquals("v1.0-ptmf-limb", lRes.analysisMethod)
        assertTrue(
            lRes.codeVerified,
            "弱真映光应通过 PTMF 63 错码验码: tr=${lRes.trainCorrelation}, ho=${lRes.heldOutCorrelation}, wr=${lRes.maxWrongCodeCorrelation}, gate=${lRes.opticalGateRejection}, amb=${lRes.competingCodeAmbiguity}, obs=${lRes.opticalBudget?.observedMedianDiameterPx}, exp=${lRes.opticalBudget?.expectedDiameterPx}",
        )
        assertTrue(rRes.codeVerified)
        assertTrue((lRes.heldOutCorrelation ?: 0.0) > 0.70, "heldOutR=${lRes.heldOutCorrelation}")
        assertTrue(abs((lRes.lagMs ?: 0.0) - trueLagSec * 1000.0) <= 25.0, "lagMs=${lRes.lagMs}")
        assertTrue(abs((lRes.referenceRelX ?: 1.0) - trueGlintRelX) < 0.07, "refX=${lRes.referenceRelX}")
        assertTrue(abs((lRes.referenceRelY ?: 1.0) - trueGlintRelY) < 0.07, "refY=${lRes.referenceRelY}")
        assertTrue(abs((lRes.irisRefineRelX ?: 0.0) - trueIrisShiftRelX) < 0.05, "irisShiftX=${lRes.irisRefineRelX}")
    }

    @Test
    fun compact25cmProtocolAutoStartsOnSteadyHoldAndKeepsFarManual() {
        val defaultCfg = LabProtocolConfig()
        assertEquals(25f, defaultCfg.targetDistanceCm)
        assertEquals(125L, defaultCfg.chipDurationMs)
        assertEquals(8, defaultCfg.nearDurationSec)
        assertEquals(8, defaultCfg.farDurationSec)
        assertEquals(9, defaultCfg.pursuitDurationSec)
        assertEquals(LabProtocolPreset.FAST_SCREEN, defaultCfg.matchedPreset)
        assertEquals(18, defaultCfg.estimatedDurationSec)
        assertEquals(26, defaultCfg.withPreset(LabProtocolPreset.CLINICAL_CORE).estimatedDurationSec)
        assertEquals(35, defaultCfg.withPreset(LabProtocolPreset.FULL_LAB).estimatedDurationSec)

        // 默认关闭自动抢跑（autoStartWhenReady=false），每个环节均需点击确认，且包含 500ms 反应缓冲期
        assertFalse(defaultCfg.autoStartWhenReady)
        assertEquals(500L, defaultCfg.reactionBufferMs)

        val engine = StrabismusLabEngine(platformName = "Test", deviceModel = "Sim")
        val cfg = defaultCfg.withPreset(LabProtocolPreset.CLINICAL_CORE)
        engine.startSession(cfg, nowMs = 1_000L)
        assertEquals(LabStage.NEAR_FIXATION, engine.live.value.stage)
        assertTrue(engine.live.value.stageWaitingConfirm)
        assertFalse(engine.live.value.autoStartArmed)
        assertEquals(4, engine.live.value.coverStepTotal)

        // irisDiameter = 11.7mm * f / 250mm -> f=2200 => irisPx ≈ 103px 对应 25.0 cm
        val lEye = EyeLandmarks(
            "LEFT",
            listOf(Point2f(340f, 500f), Point2f(370f, 482f), Point2f(430f, 482f), Point2f(460f, 500f), Point2f(430f, 518f), Point2f(370f, 518f)),
            listOf(Point2f(400f, 500f)),
            103f,
        )
        val rEye = EyeLandmarks(
            "RIGHT",
            listOf(Point2f(640f, 500f), Point2f(670f, 482f), Point2f(730f, 482f), Point2f(760f, 500f), Point2f(730f, 518f), Point2f(670f, 518f)),
            listOf(Point2f(700f, 500f)),
            103f,
        )
        fun frameAt(tMs: Long) = FaceLandmarkFrame(
            faces = listOf(
                FaceMetrics(
                    faceBox = BoundingBox(200f, 300f, 900f, 900f),
                    leftEye = lEye,
                    rightEye = rEye,
                    leftOptical = OpticalEyeMeasurement(lEye.irisPoints.first(), null, 103f, 30f, 0f, null, irisVisibilityContrast = 60f),
                    rightOptical = OpticalEyeMeasurement(rEye.irisPoints.first(), null, 103f, 30f, 0f, null, irisVisibilityContrast = 60f),
                    headPose = HeadPoseEstimate(0f, 0f, 0f),
                ),
            ),
            sourceWidth = 1080,
            sourceHeight = 1920,
            timestampMillis = tMs,
            detectionLatencyMillis = 8L,
            fps = 30f,
            analysisElapsedRealtimeMs = tMs,
        )

        // 默认即使连续 40 帧（~1.3s）稳在 25cm，看近也不应自动抢跑，必须等受试者点击确认
        for (i in 0 until 40) {
            engine.onFrame(frameAt(1_000L + i * 33L), focalLengthPx = 2200f, nowMs = 1_000L + i * 33L)
        }
        assertTrue(engine.live.value.stageWaitingConfirm, "默认流程下，看近在点击确认前绝不因距离到位而直接开始")

        // 点击确认后，进入 500ms 反应缓冲期（不记录到显示事件，也不计入有效分析帧）
        val confirmMs = 2_400L
        engine.confirmStageReady(nowMs = confirmMs)
        assertFalse(engine.live.value.stageWaitingConfirm)
        assertTrue(engine.live.value.inReactionBuffer)
        for (i in 0 until 15) {
            val tMs = confirmMs + i * 33L // +0..462ms，全在 500ms 反应缓冲期内
            engine.recordDisplayTick(tMs, 1.0)
            engine.onFrame(frameAt(tMs), focalLengthPx = 2200f, nowMs = tMs)
            assertTrue(engine.live.value.inReactionBuffer)
            assertEquals(0, engine.live.value.validFrames)
        }
        // 越过 500ms 缓冲后，正式开始计测
        val activeStartMs = confirmMs + 500L
        engine.recordDisplayTick(activeStartMs, 1.0)
        engine.onFrame(frameAt(activeStartMs), focalLengthPx = 2200f, nowMs = activeStartMs)
        assertFalse(engine.live.value.inReactionBuffer)
        assertEquals(1, engine.live.value.validFrames)

        // 切至看远与遮盖阶段：均须等待手动确认
        engine.skipCurrentStage(nowMs = 3_000L)
        assertEquals(LabStage.FAR_FIXATION, engine.live.value.stage)
        assertTrue(engine.live.value.stageWaitingConfirm)
        assertFalse(engine.live.value.autoStartArmed)
        for (i in 0 until 40) {
            engine.onFrame(frameAt(3_100L + i * 33L), focalLengthPx = 2200f, nowMs = 3_100L + i * 33L)
        }
        assertTrue(engine.live.value.stageWaitingConfirm, "看远阶段未手动确认前不应自动开始")

        // 验证显式开启 autoStartWhenReady=true 时仍兼容稳态自动开测（看远除外）
        val autoEngine = StrabismusLabEngine(platformName = "Test", deviceModel = "Sim")
        autoEngine.startSession(cfg.copy(autoStartWhenReady = true), nowMs = 1_000L)
        assertTrue(autoEngine.live.value.autoStartArmed)
        for (i in 0 until 30) {
            autoEngine.onFrame(frameAt(1_000L + i * 33L), focalLengthPx = 2200f, nowMs = 1_000L + i * 33L)
        }
        assertFalse(autoEngine.live.value.stageWaitingConfirm, "显式开启 autoStartWhenReady=true 时稳态 0.8s 应自动开始")

        val interim = engine.stopAndBuildReport(nowMs = 4_500L)
        assertTrue(interim.frames.any { it.stage == LabStage.NEAR_FIXATION && it.rejectionReason == "反应缓冲期" && !it.valid })
        assertTrue(interim.displayEvents.none { it.stage == LabStage.NEAR_FIXATION && it.hostTimeSec < activeStartMs / 1000.0 - 0.001 })
    }

    @Test
    fun coverStepIndexStaysDuringHoldThenAdvancesToNextActionAfterHoldExpires() {
        val engine = StrabismusLabEngine(platformName = "Test", deviceModel = "Sim")
        val cfg = LabProtocolConfig(
            includeNear = false,
            includeFar = false,
            includeCover = true,
            includePursuit = false,
            reactionBufferMs = 0L,
        )
        engine.startSession(cfg, nowMs = 10_000L)
        assertTrue(engine.live.value.stageWaitingConfirm)
        engine.confirmStageReady(nowMs = 10_000L)
        assertEquals(0, engine.live.value.coverStepIndex)
        assertFalse(engine.live.value.coverHolding)
        assertEquals("请遮住右眼", engine.live.value.coverInstruction)

        fun buildFrame(tMs: Long, rightCovered: Boolean): FaceLandmarkFrame {
            val lEye = EyeLandmarks(
                "LEFT",
                listOf(Point2f(350f, 500f), Point2f(375f, 482f), Point2f(425f, 482f), Point2f(450f, 500f), Point2f(425f, 518f), Point2f(375f, 518f)),
                listOf(Point2f(400f, 500f)),
                90f,
            )
            val rEye = EyeLandmarks(
                "RIGHT",
                listOf(Point2f(650f, 500f), Point2f(675f, 482f), Point2f(725f, 482f), Point2f(750f, 500f), Point2f(725f, 518f), Point2f(675f, 518f)),
                listOf(Point2f(700f, 500f)),
                90f,
            )
            return FaceLandmarkFrame(
                faces = listOf(
                    FaceMetrics(
                        faceBox = BoundingBox(200f, 300f, 900f, 900f),
                        leftEye = lEye,
                        rightEye = rEye,
                        leftOptical = OpticalEyeMeasurement(lEye.irisPoints.first(), Point2f(400f, 495f), 90f, 30f, 90f, null, irisVisibilityContrast = 60f),
                        rightOptical = OpticalEyeMeasurement(
                            rEye.irisPoints.first(),
                            if (rightCovered) null else Point2f(700f, 495f),
                            90f,
                            30f,
                            if (rightCovered) 0f else 90f,
                            if (rightCovered) "遮盖" else null,
                            irisVisibilityContrast = if (rightCovered) 0f else 60f,
                        ),
                        headPose = HeadPoseEstimate(0f, 0f, 0f),
                    ),
                ),
                sourceWidth = 1080,
                sourceHeight = 1920,
                timestampMillis = tMs,
                detectionLatencyMillis = 8L,
                fps = 30f,
                analysisElapsedRealtimeMs = tMs,
            )
        }

        // 先建立双眼正常基线（0..900ms）
        var tMs = 10_000L
        for (i in 0 until 28) {
            tMs = 10_000L + i * 33L
            engine.onFrame(buildFrame(tMs, rightCovered = false), focalLengthPx = 2200f, nowMs = tMs)
        }
        assertEquals(0, engine.live.value.coverStepIndex)
        assertFalse(engine.live.value.coverHolding)

        // 用户按提示遮住右眼 -> 识别后立即进入 coverHolding=true（播报"保持"），且 coverStepIndex 仍停在 0 不抢先切步
        var enteredHoldAtMs: Long? = null
        for (i in 0 until 25) {
            tMs += 33L
            engine.onFrame(buildFrame(tMs, rightCovered = true), focalLengthPx = 2200f, nowMs = tMs)
            if (engine.live.value.coverHolding && enteredHoldAtMs == null) {
                enteredHoldAtMs = tMs
                assertEquals(0, engine.live.value.coverStepIndex, "识别遮盖进入保持时 stepIndex 不应提前自增")
                assertEquals("请遮住右眼", engine.live.value.coverInstruction)
            }
        }
        assertNotNull(enteredHoldAtMs, "应稳定识别右眼遮盖并进入保持态")

        // 持续保持直到 1500ms 结束，此时才切到下一步“移开遮盖，双眼注视”
        for (i in 0 until 60) {
            tMs += 33L
            engine.onFrame(buildFrame(tMs, rightCovered = true), focalLengthPx = 2200f, nowMs = tMs)
            if (!engine.live.value.coverHolding && engine.live.value.coverStepIndex == 1) break
        }
        assertFalse(engine.live.value.coverHolding)
        assertEquals(1, engine.live.value.coverStepIndex)
        assertEquals("移开遮盖，双眼注视", engine.live.value.coverInstruction)
    }

    @Test
    fun coverContralateralRejectsGlintJumpAndPitchArtifactWhileDetectingTrueTropia() {
        fun runCoverCase(moveRealEye: Boolean, coded: Boolean = true): LabSessionReport {
            val engine = StrabismusLabEngine(platformName = "Test", deviceModel = "Sim")
            val cfg = LabProtocolConfig(
                codingScheme = LabCodingScheme.M_SEQUENCE,
                targetDistanceCm = 29f,
                includeNear = false,
                includeFar = false,
                includeCover = true,
                includePursuit = false,
            )
            engine.startSession(cfg, nowMs = 50_000L)
            engine.confirmStageReady(nowMs = 50_000L)

            var tMs = 50_000L
            for (i in 0 until 280) {
                tMs = 50_000L + i * 33L
                val (_, code) = engine.recordDisplayTick(tMs, screenBrightness = 1.0)
                val dy = if (coded && code < 0) 3.6f else 0f
                val contrast = 90f
                val sec = (i * 33L) / 1000.0
                val rightCovered = sec in 1.2..3.5
                val pitch = if (!moveRealEye && rightCovered) 11.5f else 0f

                // 左眼：
                // - 伪影病例（正视眼）：眼球不动（iris=400），但抬手导致抬头 +11.5° 且映光跳到左侧边缘顶灯 (-0.65R)
                // - 真显斜病例：遮右眼后左眼真实向右旋转 +10px（normX 同步移动，映光相对虹膜左移 -0.22R ≈ 19Δ）
                val lIrisShift = if (moveRealEye && sec >= 1.45) 10f else 0f
                val lIrisCenter = Point2f(400f + lIrisShift, 500f)
                val lGlint = when {
                    !rightCovered -> Point2f(400f, 495f)
                    moveRealEye && sec >= 1.45 -> Point2f(lIrisCenter.x - 10f, 495f) // -0.22R 同向真转动
                    !moveRealEye && sec >= 1.45 -> Point2f(lIrisCenter.x - 29f, 488f) // -0.65R 环境灯跳点 + 抬头垂直漂移
                    else -> Point2f(400f, 495f)
                }.let { it.copy(y = it.y + dy) }
                val lEye = EyeLandmarks(
                    "LEFT",
                    listOf(Point2f(350f, 500f), Point2f(375f, 482f), Point2f(425f, 482f), Point2f(450f, 500f), Point2f(425f, 518f), Point2f(375f, 518f)),
                    listOf(lIrisCenter),
                    90f,
                )
                val rEye = EyeLandmarks(
                    "RIGHT",
                    listOf(Point2f(650f, 500f), Point2f(675f, 482f), Point2f(725f, 482f), Point2f(750f, 500f), Point2f(725f, 518f), Point2f(675f, 518f)),
                    listOf(Point2f(700f, 500f)),
                    90f,
                )
                val rGlint = if (!rightCovered) Point2f(700f, 495f + dy) else null
                val face = FaceMetrics(
                    faceBox = BoundingBox(200f, 300f, 900f, 900f),
                    leftEye = lEye,
                    rightEye = rEye,
                    leftOptical = OpticalEyeMeasurement(
                        pupilCenter = lIrisCenter,
                        cornealReflex = lGlint,
                        irisDiameterPx = 90f,
                        pupilContrast = 30f,
                        reflexContrast = contrast,
                        rejectionReason = null,
                        irisVisibilityContrast = 58f,
                        reflexCandidates = listOf(ReflexCandidate(lGlint, 90f, 225f, 0.85f, 16f, 2.8f, 0.9f)),
                        reflexConfidence = 0.85f,
                    ),
                    rightOptical = OpticalEyeMeasurement(
                        pupilCenter = rEye.irisPoints.first(),
                        cornealReflex = rGlint,
                        irisDiameterPx = 90f,
                        pupilContrast = 30f,
                        reflexContrast = if (rGlint != null) contrast else 0f,
                        rejectionReason = if (rGlint == null) "遮盖" else null,
                        irisVisibilityContrast = if (rightCovered) 0f else 58f,
                        reflexCandidates = rGlint?.let { listOf(ReflexCandidate(it, 90f, 225f, 0.85f, 16f, 2.8f, 0.9f)) } ?: emptyList(),
                        reflexConfidence = if (rGlint != null) 0.85f else null,
                    ),
                    headPose = HeadPoseEstimate(0f, pitch, 0f),
                )
                val frame = FaceLandmarkFrame(
                    faces = listOf(face),
                    sourceWidth = 1080,
                    sourceHeight = 1920,
                    timestampMillis = tMs,
                    detectionLatencyMillis = 8L,
                    fps = 30f,
                    analysisElapsedRealtimeMs = tMs,
                )
                engine.onFrame(frame, focalLengthPx = 2200f, nowMs = tMs)
            }
            return engine.stopAndBuildReport(tMs + 33L)
        }

        val artifactReport = runCoverCase(moveRealEye = false)
        assertFalse(
            artifactReport.coverClassification?.contains("显斜") == true,
            "正视眼抬头+边缘顶灯跳点绝不应误判显斜: class=${artifactReport.coverClassification}, tropia=${artifactReport.coverTropiaMedianPrism}",
        )
        assertTrue(artifactReport.riskGrade != LabRiskGrade.SUSPECT && artifactReport.riskGrade != LabRiskGrade.HIGH_RISK)

        val unverified = runCoverCase(moveRealEye = true, coded = false)
        assertFalse(unverified.coverCodeVerified)
        assertEquals("遮盖光码未通过", unverified.coverClassification)
        val trueTropiaReport = runCoverCase(moveRealEye = true)
        assertTrue(trueTropiaReport.coverCodeVerified)
        assertEquals(CodedCover.SCHEME, trueTropiaReport.coverCoding)
        assertTrue(trueTropiaReport.frames.any { it.coverLeftShiftPx == 0.0 })
        assertTrue(trueTropiaReport.frames.any { (it.coverLeftShiftPx ?: 0.0) in 3.5..3.7 })
        assertTrue(trueTropiaReport.frames.any { it.coverLeftShiftPx == null })
        assertTrue(trueTropiaReport.toFramesCsv().lineSequence().first().endsWith("cover_r_shift_y_px"))
        assertTrue(
            trueTropiaReport.coverClassification?.contains("显斜") == true,
            "真实对侧眼同向复位应稳健检出显斜: class=${trueTropiaReport.coverClassification}, tropia=${trueTropiaReport.coverTropiaMedianPrism}",
        )
        assertTrue((trueTropiaReport.coverTropiaMedianPrism ?: 0.0) >= 12.0, "tropia=${trueTropiaReport.coverTropiaMedianPrism}")
    }

    @Test
    fun ptmfResistsUpperEyelidBrightEdgeAndBlinkTransitionSpikesWhileRejectingNullCode() {
        // 复现真机 SUBJ-001_863865115 看近右眼场景：
        // 真实角膜映光位于 y = -0.265R（紧贴亮上眼睑边缘下方仅 2.5px），后半段上眼睑略微下探 1.5px 且夹杂半闭眼眨眼过渡帧，
        // 旧版裸 ±4px localDogMax 会被静态眼睑亮边抢峰导致 heldOutR 崩塌至 ~0；
        // 修复后的静态亮干扰剔除 + cleanRing + ±3.5 MAD Winsorize 应稳健通过且不误过全暗阴性对照。
        val chipSec = 0.125
        val durationSec = 8.0
        val startSec = 500.0
        val trueLagSec = 0.100
        val scheme = LabCodingScheme.M_SEQUENCE
        val n = 96
        val halfRadius = 1.45f
        val rPx = (n * 0.5) / halfRadius.toDouble()
        val halfN = n * 0.5

        val events = mutableListOf<LabDisplayEvent>()
        var t = 0.0
        while (t <= durationSec + 0.05) {
            events += LabDisplayEvent(
                hostTimeSec = startSec + t,
                callbackHostTimeSec = startSec + t,
                intensity = StimulusCodeV8.intensity(t, chipSec, scheme),
                code = StimulusCodeV8.codeValue(t, chipSec, scheme),
                chip = (t / chipSec).toInt(),
                elapsedSec = t,
            )
            t += 1.0 / 60.0
        }

        val glintRelX = 0.0
        val glintRelY = -0.265

        fun renderEyePatch(lightOn: Boolean, lidDropPx: Double, halfBlink: Boolean): NormalizedEyePatch {
            val pixels = ByteArray(n * n)
            val gx = halfN + glintRelX * rPx
            val gy = halfN + glintRelY * rPx
            // 上眼睑亮边在前半段位于映光上方 4.8px（进入 ±4px localMax 窗与 4.3..7.2px 外环），
            // 后半段下探 1.2px 至映光上方 3.6px（但不物理遮死映光中心本身）
            val lidEdgeY = gy - 4.8 + lidDropPx
            for (y in 0 until n) {
                for (x in 0 until n) {
                    val dIris = kotlin.math.hypot(x - halfN, y - halfN)
                    var v = if (dIris <= rPx) 36.0 else 150.0
                    // 上眼睑亮皮肤及亮缘脊（紧贴真映光上方，ON/OFF 帧均恒亮）
                    if (halfBlink) {
                        v = 148.0
                    } else if (y <= lidEdgeY) {
                        v = 152.0 + 14.0 * kotlin.math.exp(-((y - lidEdgeY) * (y - lidEdgeY)) / (2.0 * 1.1 * 1.1))
                    } else if (y <= lidEdgeY + 1.5) {
                        val alpha = (lidEdgeY + 1.5 - y) / 1.5
                        v = v * (1.0 - alpha) + 152.0 * alpha
                    }
                    if (lightOn && !halfBlink) {
                        val dg2 = (x - gx) * (x - gx) + (y - gy) * (y - gy)
                        v += 16.0 * kotlin.math.exp(-dg2 / (2.0 * 1.1 * 1.1))
                    }
                    pixels[y * n + x] = v.toInt().coerceIn(0, 255).toByte()
                }
            }
            return NormalizedEyePatch(size = n, halfRadius = halfRadius, pixels = pixels)
        }

        fun buildSeries(hasRealGlint: Boolean): List<GlintObservationFrame> = (0 until 240).map { i ->
            val host = startSec + i / 30.0
            val on = hasRealGlint && StimulusCodeV8.codeValue((host - startSec - trueLagSec).coerceAtLeast(0.0), chipSec, scheme) > 0.0
            val lidDrop = if (i >= 120) 1.2 else 0.0
            val halfBlink = (i == 98 || i == 99 || i == 202 || i == 203)
            GlintObservationFrame(
                frameIndex = i + 1,
                hostTimeSec = host,
                irisCenterX = 920.0,
                irisCenterY = 2100.0,
                irisRadiusPx = 59.0,
                distanceCm = 25.8,
                exposureSec = 0.016,
                visible = true,
                candidates = emptyList(),
                normalizedPatch = renderEyePatch(lightOn = on, lidDropPx = lidDrop, halfBlink = halfBlink),
                eyeOpen = true,
            )
        }

        val (_, rightReal) = CornealCodePtmfAnalyzer.analyzePair(
            leftFrames = buildSeries(hasRealGlint = true),
            rightFrames = buildSeries(hasRealGlint = true),
            displayEvents = events,
            startHostTimeSec = startSec,
            durationSec = durationSec,
            chipSec = chipSec,
            scheme = scheme,
            stimulusDiameterMm = 22.0,
            searchRadiusFraction = 0.80f,
            fps = 30,
        )
        assertNotNull(rightReal)
        assertTrue(
            rightReal.codeVerified,
            "紧贴上眼睑亮边 + 后半程眼睑下探 + 半闭眼眨眼帧下仍应通过 63 错码检验: tr=${rightReal.trainCorrelation}, ho=${rightReal.heldOutCorrelation}, wr=${rightReal.maxWrongCodeCorrelation}",
        )
        assertTrue((rightReal.heldOutCorrelation ?: 0.0) >= 0.70, "heldOut=${rightReal.heldOutCorrelation}")
        assertTrue(abs((rightReal.referenceRelY ?: 0.0) - glintRelY) < 0.06, "refY=${rightReal.referenceRelY}")

        // 阴性对照：无编码真映光，仅存在静态亮眼睑下探与半闭眼尖峰，绝不能误通过
        val (_, rightNull) = CornealCodePtmfAnalyzer.analyzePair(
            leftFrames = buildSeries(hasRealGlint = false),
            rightFrames = buildSeries(hasRealGlint = false),
            displayEvents = events,
            startHostTimeSec = startSec,
            durationSec = durationSec,
            chipSec = chipSec,
            scheme = scheme,
            stimulusDiameterMm = 22.0,
            searchRadiusFraction = 0.80f,
            fps = 30,
        )
        assertFalse(
            rightNull?.codeVerified == true,
            "无真映光阴性对照绝不能误过光码校验: tr=${rightNull?.trainCorrelation}, ho=${rightNull?.heldOutCorrelation}, wr=${rightNull?.maxWrongCodeCorrelation}",
        )
    }

    @Test
    fun jacobianUncertaintyMatchesMonteCarloAndSeparatesIndependentFromSharedNoise() {
        // P0-3 验收：25 cm 下验证解析雅可比不确定度 σ_geom
        // 1) 与 1000 次蒙特卡洛仿真标准差吻合；
        // 2) 帧数从 N=1 增至 N=64 时，帧独立项按 1/sqrt(N) 缩小，而会话共享项保持不变。
        val intr = LabCameraIntrinsics(
            fx = 1295.87,
            fy = 1295.87,
            cx = 539.51,
            cy = 959.99,
            lightOffsetXMm = 7.3,
            lightOffsetYMm = 27.0,
        )
        val noise = CornealOptics3D.NoiseModel3D(
            glintJitterPx = 0.35,
            irisJitterPx = 0.55,
            sharedDiameterBiasPx = 1.1,
            sharedLightOffsetXMm = 0.8,
            sharedLightOffsetYMm = 1.0,
            sharedLeftBiasPx = 0.65,
            sharedRightBiasPx = 0.65,
            sharedVerticalBiasPx = 0.85,
        )
        val u1 = assertNotNull(
            CornealOptics3D.propagateUncertainty(
                leftIrisX = 383.5, leftIrisY = 964.5, leftGlintX = 383.3, leftGlintY = 963.9, leftIrisDiameterPx = 60.0,
                rightIrisX = 706.8, rightIrisY = 964.5, rightGlintX = 702.4, rightGlintY = 963.9, rightIrisDiameterPx = 60.0,
                intrinsics = intr, nasalSign = 1.0, farFixation = false, effectiveFrames = 1, noise = noise,
            ),
        )
        val u16 = assertNotNull(
            CornealOptics3D.propagateUncertainty(
                leftIrisX = 383.5, leftIrisY = 964.5, leftGlintX = 383.3, leftGlintY = 963.9, leftIrisDiameterPx = 60.0,
                rightIrisX = 706.8, rightIrisY = 964.5, rightGlintX = 702.4, rightGlintY = 963.9, rightIrisDiameterPx = 60.0,
                intrinsics = intr, nasalSign = 1.0, farFixation = false, effectiveFrames = 16, noise = noise,
            ),
        )
        val u64 = assertNotNull(
            CornealOptics3D.propagateUncertainty(
                leftIrisX = 383.5, leftIrisY = 964.5, leftGlintX = 383.3, leftGlintY = 963.9, leftIrisDiameterPx = 60.0,
                rightIrisX = 706.8, rightIrisY = 964.5, rightGlintX = 702.4, rightGlintY = 963.9, rightIrisDiameterPx = 60.0,
                intrinsics = intr, nasalSign = 1.0, farFixation = false, effectiveFrames = 64, noise = noise,
            ),
        )

        // 独立项严格按 1/sqrt(N) 缩小，共享项严格不随帧数改变
        assertTrue(abs(u1.sigmaHdeIndependentPrism / u16.sigmaHdeIndependentPrism - 4.0) < 0.01)
        assertTrue(abs(u1.sigmaHdeIndependentPrism / u64.sigmaHdeIndependentPrism - 8.0) < 0.01)
        assertTrue(abs(u1.sigmaHdeSharedPrism - u64.sigmaHdeSharedPrism) < 1e-6)
        assertTrue(u16.sigmaHdePrism > u16.sigmaHdeSharedPrism && u16.sigmaHdePrism < u1.sigmaHdePrism)

        // 用 Box-Muller 伪随机在纯 KMP commonTest 中跑 600 次蒙特卡洛（N=16），校核解析 σ_geom 准确度
        val rng = kotlin.random.Random(20261130)
        fun nextGauss(): Double {
            val a = rng.nextDouble().coerceAtLeast(1e-12)
            val b = rng.nextDouble()
            return sqrt(-2.0 * kotlin.math.ln(a)) * kotlin.math.cos(2.0 * kotlin.math.PI * b)
        }
        val mcSamples = DoubleArray(600) {
            val sDiam = nextGauss() * noise.sharedDiameterBiasPx
            val sLx = nextGauss() * noise.sharedLightOffsetXMm
            val sLy = nextGauss() * noise.sharedLightOffsetYMm
            val sLB = nextGauss() * noise.sharedLeftBiasPx
            val sRB = nextGauss() * noise.sharedRightBiasPx
            val sLV = nextGauss() * noise.sharedVerticalBiasPx
            val sRV = nextGauss() * noise.sharedVerticalBiasPx
            val pertIntr = intr.copy(lightOffsetXMm = intr.lightOffsetXMm + sLx, lightOffsetYMm = intr.lightOffsetYMm + sLy)
            var sum = 0.0
            repeat(16) {
                val res = CornealOptics3D.solveBinocular(
                    leftIrisX = 383.5 + nextGauss() * noise.irisJitterPx,
                    leftIrisY = 964.5 + nextGauss() * noise.irisJitterPx + sLV,
                    leftGlintX = 383.3 + nextGauss() * noise.glintJitterPx + sLB,
                    leftGlintY = 963.9 + nextGauss() * noise.glintJitterPx,
                    leftIrisDiameterPx = 60.0 + sDiam,
                    rightIrisX = 706.8 + nextGauss() * noise.irisJitterPx,
                    rightIrisY = 964.5 + nextGauss() * noise.irisJitterPx + sRV,
                    rightGlintX = 702.4 + nextGauss() * noise.glintJitterPx + sRB,
                    rightGlintY = 963.9 + nextGauss() * noise.glintJitterPx,
                    rightIrisDiameterPx = 60.0 + sDiam,
                    intrinsics = pertIntr,
                    nasalSign = 1.0,
                    farFixation = false,
                )!!
                sum += res.hdeAsymmetryPrism / 16.0
            }
            sum
        }
        val mcMean = mcSamples.average()
        val mcSd = sqrt(mcSamples.sumOf { (it - mcMean) * (it - mcMean) } / (mcSamples.size - 1))
        val relErr = abs(u16.sigmaHdePrism - mcSd) / mcSd
        assertTrue(
            relErr < 0.12,
            "雅可比预测 σ_geom=${u16.sigmaHdePrism} 应贴合蒙特卡洛 SD=$mcSd（相对误差=${relErr * 100}%）",
        )

        // 同时确认 P0-2 新默认配置值
        val defaultCfg = LabProtocolConfig()
        assertEquals(32.0, defaultCfg.stimulusDiameterMm)
        assertEquals(2.8, defaultCfg.fixationDotDiameterMm)
        assertEquals(27.0, defaultCfg.lightOffsetYMm)
    }

    @Test
    fun ptmfTopKTemporalSelectionBeatsStrongerNonCodedArcAndLocksVerticalRefine() {
        // 复现真机 SUBJ-002 戴镜看远左眼故障场景：
        // 1) 在 0.80R 内存在更强的非编码慢漂移亮斑（如镜框/上眼睑在前半段偶然 ON 偏多的亮弧，幅值 26）；
        // 2) 同时在 (-0.05, +0.18) 存在稍弱但严格遵循 m-序列的真实角膜映光（幅值 14）；
        // 要求 Top-5 前半段时域相关甄别准确选中真映光，且水平虹膜精修严格锁死 dy = 0 不乱推垂直眼位。
        val n = 96
        val halfRadius = 1.6f
        val halfN = n * 0.5
        val rPx = halfN / halfRadius.toDouble()
        val startSec = 20.0
        val durationSec = 8.0
        val chipSec = 0.125
        val scheme = LabCodingScheme.M_SEQUENCE
        val trueLagSec = 5.0 / 60.0

        val events = (0 until 480).map { i ->
            val elapsed = i / 60.0
            val code = StimulusCodeV8.codeValue(elapsed, chipSec, scheme)
            LabDisplayEvent(
                hostTimeSec = startSec + elapsed,
                callbackHostTimeSec = startSec + elapsed,
                intensity = if (code > 0.0) 1.0 else 0.0,
                code = code,
                chip = (elapsed / chipSec).toInt(),
                elapsedSec = elapsed,
            )
        }

        val glintRelX = -0.05
        val glintRelY = +0.18
        val fakeRelX = -0.34
        val fakeRelY = -0.15

        fun renderPatch(lightOn: Boolean, fakeDriftAmp: Double): NormalizedEyePatch {
            val pixels = ByteArray(n * n)
            val gx = halfN + glintRelX * rPx
            val gy = halfN + glintRelY * rPx
            val fx = halfN + fakeRelX * rPx
            val fy = halfN + fakeRelY * rPx
            for (y in 0 until n) {
                for (x in 0 until n) {
                    val dIris = kotlin.math.hypot(x - halfN, y - halfN)
                    var v = if (dIris <= rPx) 40.0 else 150.0
                    // 模拟非编码强漂移亮斑（随缓慢头动起伏，不遵循 8Hz m-序列）
                    val df2 = (x - fx) * (x - fx) + (y - fy) * (y - fy)
                    v += fakeDriftAmp * kotlin.math.exp(-df2 / (2.0 * 1.4 * 1.4))
                    if (lightOn) {
                        val dg2 = (x - gx) * (x - gx) + (y - gy) * (y - gy)
                        v += 14.0 * kotlin.math.exp(-dg2 / (2.0 * 1.2 * 1.2))
                    }
                    pixels[y * n + x] = v.toInt().coerceIn(0, 255).toByte()
                }
            }
            return NormalizedEyePatch(size = n, halfRadius = halfRadius, pixels = pixels)
        }

        fun buildSeries(hasRealGlint: Boolean): List<GlintObservationFrame> = (0 until 240).map { i ->
            val host = startSec + i / 30.0
            val elapsed = host - startSec
            val on = hasRealGlint && StimulusCodeV8.codeValue((elapsed - trueLagSec).coerceAtLeast(0.0), chipSec, scheme) > 0.0
            // 构造强非编码慢漂移（让它在前半段恰好在 1.5..3.5s 明显变亮，拉高其 ON-OFF 均值差但 8Hz 编码相关性低）
            val fakeAmp = if (elapsed in 1.5..3.5) 28.0 else 4.0
            GlintObservationFrame(
                frameIndex = i + 1,
                hostTimeSec = host,
                irisCenterX = 920.0,
                irisCenterY = 2100.0,
                irisRadiusPx = 60.0,
                distanceCm = 24.0,
                exposureSec = 0.020,
                visible = true,
                candidates = emptyList(),
                normalizedPatch = renderPatch(lightOn = on, fakeDriftAmp = fakeAmp),
                eyeOpen = true,
            )
        }

        val (leftReal, _) = CornealCodePtmfAnalyzer.analyzePair(
            leftFrames = buildSeries(hasRealGlint = true),
            rightFrames = buildSeries(hasRealGlint = true),
            displayEvents = events,
            startHostTimeSec = startSec,
            durationSec = durationSec,
            chipSec = chipSec,
            scheme = scheme,
            stimulusDiameterMm = 32.0,
            searchRadiusFraction = 0.80f,
            fps = 30,
        )
        assertNotNull(leftReal)
        assertTrue(
            leftReal.codeVerified,
            "存在更强非编码漂移亮斑时，Top-5 时域筛选应锁定真映光并通过 63 错码留出验证: tr=${leftReal.trainCorrelation}, ho=${leftReal.heldOutCorrelation}, wr=${leftReal.maxWrongCodeCorrelation}",
        )
        assertTrue(abs((leftReal.referenceRelX ?: 0.0) - glintRelX) < 0.06, "refX=${leftReal.referenceRelX}")
        assertTrue(abs((leftReal.referenceRelY ?: 0.0) - glintRelY) < 0.06, "refY=${leftReal.referenceRelY}")
        assertEquals(0.0, leftReal.irisRefineRelY ?: 0.0, 1e-9, "水平虹膜精修必须严格锁死 dy=0")

        // 阴性对照：仅有强非编码慢漂移亮斑、无真映光时，绝不可误通过
        val (leftNull, _) = CornealCodePtmfAnalyzer.analyzePair(
            leftFrames = buildSeries(hasRealGlint = false),
            rightFrames = buildSeries(hasRealGlint = false),
            displayEvents = events,
            startHostTimeSec = startSec,
            durationSec = durationSec,
            chipSec = chipSec,
            scheme = scheme,
            stimulusDiameterMm = 32.0,
            searchRadiusFraction = 0.80f,
            fps = 30,
        )
        assertNotNull(leftNull)
        assertFalse(leftNull.codeVerified, "无真映光阴性对照绝不应误通过: ho=${leftNull.heldOutCorrelation}, wr=${leftNull.maxWrongCodeCorrelation}")

        // 问题一新增回归 1：仅有宽大弥散的同码镜片虚像（sigma=5.2px，无真角膜小斑）时，实测 FWHM 斑径显著超出近轴预算，应触发 BROAD_GLARE_SPOT 拒判
        fun buildBroadOrDualSeries(
            broadOnly: Boolean,
            dualEqual: Boolean,
            spuriousSecondary: Boolean = false,
        ): List<GlintObservationFrame> = (0 until 240).map { i ->
            val host = startSec + i / 30.0
            val elapsed = host - startSec
            val effElapsed = (elapsed - trueLagSec).coerceAtLeast(0.0)
            val on = StimulusCodeV8.codeValue(effElapsed, chipSec, scheme) > 0.0
            val wrongOn = StimulusCodeV8.codeValue(effElapsed, chipSec, scheme, shift = 17) > 0.0
            val pixels = ByteArray(n * n)
            val gx1 = halfN + (-0.08) * rPx
            val gy1 = halfN + (-0.22) * rPx
            val gx2 = halfN + 0.34 * rPx
            val gy2 = halfN + 0.16 * rPx
            for (y in 0 until n) {
                for (x in 0 until n) {
                    val dIris = kotlin.math.hypot(x - halfN, y - halfN)
                    var v = if (dIris <= rPx) 38.0 else 148.0
                    val d1 = (x - gx1) * (x - gx1) + (y - gy1) * (y - gy1)
                    val d2 = (x - gx2) * (x - gx2) + (y - gy2) * (y - gy2)
                    if (broadOnly && on) {
                        v += 28.0 * kotlin.math.exp(-d1 / (2.0 * 5.4 * 5.4))
                    } else if (dualEqual && on) {
                        v += 18.0 * kotlin.math.exp(-d1 / (2.0 * 1.25 * 1.25))
                        v += 16.0 * kotlin.math.exp(-d2 / (2.0 * 1.25 * 1.25))
                    } else if (spuriousSecondary) {
                        if (on) {
                            v += 22.0 * kotlin.math.exp(-d1 / (2.0 * 1.25 * 1.25))
                        }
                        val secAmp = (if (on) 8.0 else 0.0) + (if (wrongOn) 13.0 else 0.0)
                        if (secAmp > 0.0) {
                            v += secAmp * kotlin.math.exp(-d2 / (2.0 * 1.25 * 1.25))
                        }
                    }
                    pixels[y * n + x] = v.toInt().coerceIn(0, 255).toByte()
                }
            }
            GlintObservationFrame(
                frameIndex = i + 1,
                hostTimeSec = host,
                irisCenterX = 920.0,
                irisCenterY = 2100.0,
                irisRadiusPx = 60.0,
                distanceCm = 25.0,
                exposureSec = 0.020,
                visible = true,
                candidates = emptyList(),
                normalizedPatch = NormalizedEyePatch(size = n, halfRadius = halfRadius, pixels = pixels),
                eyeOpen = true,
            )
        }

        val (broadRes, _) = CornealCodePtmfAnalyzer.analyzePair(
            leftFrames = buildBroadOrDualSeries(broadOnly = true, dualEqual = false),
            rightFrames = buildSeries(hasRealGlint = true),
            displayEvents = events,
            startHostTimeSec = startSec,
            durationSec = durationSec,
            chipSec = chipSec,
            scheme = scheme,
            stimulusDiameterMm = 32.0,
            searchRadiusFraction = 0.80f,
            fps = 30,
        )
        assertNotNull(broadRes)
        assertFalse(broadRes.codeVerified, "宽弥散同码镜片斑不应通过光学预算门控: ratio=${broadRes.opticalBudget?.observedToExpectedRatio}")
        assertEquals("BROAD_GLARE_SPOT", broadRes.opticalGateRejection)
        assertTrue((broadRes.opticalBudget?.observedToExpectedRatio ?: 0.0) > 2.6)

        // 问题一新增回归 2：同眼内存在两个位置分离（>0.16R）且均严格通过 63 错码验证的同码竞争峰，应触发 DUAL_CODED_AMBIGUITY 拒判
        val (dualRes, _) = CornealCodePtmfAnalyzer.analyzePair(
            leftFrames = buildBroadOrDualSeries(broadOnly = false, dualEqual = true),
            rightFrames = buildSeries(hasRealGlint = true),
            displayEvents = events,
            startHostTimeSec = startSec,
            durationSec = durationSec,
            chipSec = chipSec,
            scheme = scheme,
            stimulusDiameterMm = 32.0,
            searchRadiusFraction = 0.80f,
            fps = 30,
        )
        assertNotNull(dualRes)
        assertFalse(dualRes.codeVerified, "同眼双同码竞争峰必须触发模糊拒判: amb=${dualRes.competingCodeAmbiguity}")
        assertEquals("DUAL_CODED_AMBIGUITY", dualRes.opticalGateRejection)
        assertTrue((dualRes.competingCodeAmbiguity ?: 0.0) >= 0.75)

        // 问题一新增回归 3：次峰虽与主码有部分正相关、但其自身 63 错位码零分布更强（未通过次峰独立错码检验），不应误触发 DUAL_CODED_AMBIGUITY
        val (spuriousRes, _) = CornealCodePtmfAnalyzer.analyzePair(
            leftFrames = buildBroadOrDualSeries(broadOnly = false, dualEqual = false, spuriousSecondary = true),
            rightFrames = buildSeries(hasRealGlint = true),
            displayEvents = events,
            startHostTimeSec = startSec,
            durationSec = durationSec,
            chipSec = chipSec,
            scheme = scheme,
            stimulusDiameterMm = 32.0,
            searchRadiusFraction = 0.80f,
            fps = 30,
        )
        assertNotNull(spuriousRes)
        assertTrue(spuriousRes.codeVerified, "次峰未通过独立63错码检验时不应误杀主映光: rej=${spuriousRes.opticalGateRejection}, amb=${spuriousRes.competingCodeAmbiguity}")
        assertEquals(null, spuriousRes.opticalGateRejection)
    }

    @Test
    fun isolatedMildVerticalOffsetFromEyelidDoesNotTriggerHighRisk() {
        fun runWithVerticalGlintShiftPx(shiftPx: Float): LabSessionReport {
            val engine = StrabismusLabEngine(platformName = "Test", deviceModel = "Sim")
            val cfg = LabProtocolConfig(
                codingScheme = LabCodingScheme.STEADY,
                includeNear = true,
                includeFar = false,
                includeCover = false,
                includePursuit = false,
                nearDurationSec = 4,
                reactionBufferMs = 0L,
                lightOffsetXMm = 0.0,
                lightOffsetYMm = 27.0,
            )
            val intr = LabCameraIntrinsics(fx = 2600.0, fy = 2600.0, cx = 540.0, cy = 960.0, lightOffsetXMm = 0.0, lightOffsetYMm = 27.0)
            engine.startSession(cfg, nowMs = 30_000L)
            engine.confirmStageReady(nowMs = 30_000L)

            var tMs = 30_000L
            for (i in 0 until 70) {
                tMs = 30_000L + i * 33L
                engine.recordDisplayTick(tMs, screenBrightness = 1.0)
                val lEye = EyeLandmarks(
                    "LEFT",
                    listOf(Point2f(240f, 960f), Point2f(270f, 942f), Point2f(310f, 942f), Point2f(340f, 960f), Point2f(310f, 978f), Point2f(270f, 978f)),
                    listOf(Point2f(290f, 960f)),
                    116f,
                )
                val rEye = EyeLandmarks(
                    "RIGHT",
                    listOf(Point2f(740f, 960f), Point2f(770f, 942f), Point2f(810f, 942f), Point2f(840f, 960f), Point2f(810f, 978f), Point2f(770f, 978f)),
                    listOf(Point2f(790f, 960f)),
                    116f,
                )
                // 双眼水平完全对称，仅垂直相差 shiftPx（模拟无头托下 MediaPipe 上眼睑非对称拽偏）
                val lGlint = Point2f(290f, 946f - shiftPx)
                val rGlint = Point2f(790f, 946f)
                val face = FaceMetrics(
                    faceBox = BoundingBox(150f, 600f, 930f, 1320f),
                    leftEye = lEye,
                    rightEye = rEye,
                    leftOptical = OpticalEyeMeasurement(
                        pupilCenter = lEye.irisPoints.first(),
                        cornealReflex = lGlint,
                        irisDiameterPx = 116f,
                        pupilContrast = 30f,
                        reflexContrast = 95f,
                        rejectionReason = null,
                        irisVisibilityContrast = 60f,
                        reflexCandidates = listOf(ReflexCandidate(lGlint, 95f, 230f, 0.90f, 18f, 2.8f, 0.9f)),
                        reflexConfidence = 0.90f,
                    ),
                    rightOptical = OpticalEyeMeasurement(
                        pupilCenter = rEye.irisPoints.first(),
                        cornealReflex = rGlint,
                        irisDiameterPx = 116f,
                        pupilContrast = 30f,
                        reflexContrast = 95f,
                        rejectionReason = null,
                        irisVisibilityContrast = 60f,
                        reflexCandidates = listOf(ReflexCandidate(rGlint, 95f, 230f, 0.90f, 18f, 2.8f, 0.9f)),
                        reflexConfidence = 0.90f,
                    ),
                    headPose = HeadPoseEstimate(0f, 0f, 0f),
                )
                val frame = FaceLandmarkFrame(
                    faces = listOf(face),
                    sourceWidth = 1080,
                    sourceHeight = 1920,
                    timestampMillis = tMs,
                    detectionLatencyMillis = 8L,
                    fps = 30f,
                    analysisElapsedRealtimeMs = tMs,
                )
                engine.onFrameWithIntrinsics(frame, intr, nowMs = tMs)
            }
            return engine.stopAndBuildReport(tMs + 33L)
        }

        // 1) 约 10–12Δ 孤立垂直偏移（未采集单眼基准）：无法综合分级，且在摘要注明眼睑提示
        val mild = runWithVerticalGlintShiftPx(5.5f)
        val mildVde = abs(mild.nearMetrics?.vde3dPrism ?: 0.0)
        assertTrue(mildVde in 8.0..15.5, "预期孤立垂直偏斜落在 8..15.5Δ，实际=$mildVde")
        assertEquals(
            LabRiskGrade.INCONCLUSIVE,
            mild.riskGrade,
            "缺少单眼基准时的孤立 8–15Δ 垂直偏斜不应误报 HIGH_RISK/SUSPECT，实际=${mild.riskGrade}, headline=${mild.headline}",
        )
        assertTrue(mild.summaryNotes.any { it.contains("垂直眼位提示") }, "notes=${mild.summaryNotes}")

        // 2) 极大孤立垂直偏移（≥18Δ 且无水平/遮盖佐证）：最高报 SUSPECT，不直接报 HIGH_RISK
        val large = runWithVerticalGlintShiftPx(11.0f)
        val largeVde = abs(large.nearMetrics?.vde3dPrism ?: 0.0)
        assertTrue(largeVde >= 17.0, "预期极大垂直偏斜 >=17Δ，实际=$largeVde")
        assertEquals(
            LabRiskGrade.SUSPECT,
            large.riskGrade,
            "孤立极大垂直读数（无水平/遮盖佐证）应降为 SUSPECT 而非 HIGH_RISK，实际=${large.riskGrade}, headline=${large.headline}",
        )
    }
}
