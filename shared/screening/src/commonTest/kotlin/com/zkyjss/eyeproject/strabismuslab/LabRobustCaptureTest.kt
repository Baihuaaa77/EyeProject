package com.zkyjss.eyeproject.strabismuslab

import com.zkyjss.eyeproject.core.model.BoundingBox
import com.zkyjss.eyeproject.core.model.EyeLandmarks
import com.zkyjss.eyeproject.core.model.FaceLandmarkFrame
import com.zkyjss.eyeproject.core.model.FaceMetrics
import com.zkyjss.eyeproject.core.model.NormalizedEyePatch
import com.zkyjss.eyeproject.core.model.OpticalEyeMeasurement
import com.zkyjss.eyeproject.core.model.Point2f
import com.zkyjss.eyeproject.feature.services.VisionEye
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LabRobustCaptureTest {
    private val engine = StrabismusLabEngine()
    private val intrinsics = LabCameraIntrinsics(fx = 1000.0, fy = 1000.0, cx = 540.0, cy = 960.0)
    private val config = LabProtocolConfig(targetDistanceCm = 33f, includeCover = false, reactionBufferMs = 0)
    private val n = 96
    private val r = n / (2.0 * 1.45)
    private fun image(dx: Double = 0.0, dy: Double = 0.0, peak: Double = 0.0, dual: Boolean = false) =
        NormalizedEyePatch(n, 1.45f, ByteArray(n * n) { i ->
            val x = i % n - 47.5 - dx
            val y = i / n - 47.5 - dy
            val base = 38 + 110 / (1 + exp((r - hypot(x, y)) / 1.2))
            fun point(a: Double, b: Double) = peak * exp(-((x - a) * (x - a) + (y - b) * (y - b)) / 3.125)
            (base + point(-3.0, -7.0) + if (dual) point(11.0, 5.0) * .95 else 0.0).roundToInt().toByte()
        })
    private val off = image()
    private val on = image(peak = 28.0)

    private fun frame(patch: NormalizedEyePatch? = null, diameter: Float = 35.45f): FaceLandmarkFrame {
        fun eye(label: String, x: Float) = EyeLandmarks(label, emptyList(), listOf(Point2f(x, 910f)), diameter, diameter)
        val opt = OpticalEyeMeasurement(null, null, diameter, 0f, 0f, null, irisVisibilityContrast = 20f, normalizedPatch = patch)
        val face = FaceMetrics(BoundingBox(100f, 150f, 800f, 900f), eye("LEFT", 636f), eye("RIGHT", 444f), opt, opt)
        return FaceLandmarkFrame(listOf(face), 1080, 1920, 0L, 1L, 30f)
    }

    private fun row(i: Int, patch: NormalizedEyePatch) =
        GlintObservationFrame(i, i / 30.0, 200.0, 220.0, r, 33.0, .02, true, emptyList(), patch)

    @Test
    fun onlySustainedProblemPromptsOnceAndDataGapResetsTimer() {
        val guard = LabCaptureGuard()
        for (i in 0..10) assertNull(guard.warning(100L * i, "距离", false))
        assertNull(guard.warning(1100, null, false))
        assertNull(guard.warning(1200, "距离", false))
        for (i in 20..31) assertNull(guard.warning(100L * i, "距离", false))
        assertEquals("距离", guard.warning(3200, "距离", false))
        assertNull(guard.warning(3300, "距离", false))
        for (i in 34..51) assertNull(guard.warning(100L * i, "头姿", true))
        assertEquals("头姿", guard.warning(5200, "头姿", true))
    }

    @Test
    fun alignmentUsesOnlyTrainingReferenceAndRejectsBlankTexture() {
        val series = List(20) { row(it, if (it < 15) off else image(2.0, -1.5)) }
        val track = assertNotNull(LabEyeRegistration.stabilize(series, .5))
        val shift = assertNotNull(track.shifts[18])
        assertEquals(2.0, shift.x, .15)
        assertEquals(-1.5, shift.y, .15)
        assertEquals(0.0, assertNotNull(track.shifts[1]).x, .01)
        assertEquals(200.0, series[18].irisCenterX)
        val blank = NormalizedEyePatch(n, 1.45f, ByteArray(n * n))
        assertNull(LabEyeRegistration.stabilize(List(24) { row(it, blank) }, .5))
    }

    @Test
    fun prefixNeedsBothDarkFailureAndMissingRepeatedPeakAndIgnoresLaterFrames() {
        val ticks = List(64) { i ->
            val t = i * .125
            val y = if (i % 2 == 0) 1.0 else 0.0
            LabDisplayEvent(t, t, y, y * 2 - 1, i, t)
        }
        val clocks = List(240) { it }.associateWith { it * 33L }
        fun probe(visible: Boolean, peak: Boolean, limit: Int = 60, source: Map<Int, Long> = clocks): LabPrefixQuality {
            val rows = List(limit) { i ->
                val lit = (i * 33L - 46L) / 125 % 2L == 0L
                row(i, if (peak && lit) on else off).copy(visible = visible || lit || i >= 60)
            }
            return LabPrefixProbe.evaluate(rows, rows, ticks, source, 0.0, .8f)
        }
        val bad = probe(false, false)
        assertTrue(bad.tryTail)
        assertEquals(bad, probe(false, false, 240))
        assertFalse(probe(false, true).tryTail)
        assertFalse(probe(true, false).tryTail)
        assertFalse(probe(false, false, source = emptyMap()).tryTail)
    }

    @Test
    fun coverNeedsDisappearanceThenSustainedTextureNotJustCandidates() {
        val guard = LabCoverEvidence()
        val side = VisionEye.LEFT
        fun step(i: Int, count: Int, p: NormalizedEyePatch?): Long? {
            val time = i * 50L
            guard.update(time, true, .3f, .3f, count, 4)
            return guard.release(time, side, .3f, .3f, 20f, p)
        }
        for (i in 0..15) assertNull(step(i, 4, off))
        assertTrue(guard.conflict(side))
        for (i in 16..24) assertNull(step(i, 0, null))
        assertFalse(guard.conflict(side))
        for (i in 25..40) assertNull(step(i, 4, NormalizedEyePatch(n, 1.45f, ByteArray(n * n))))
        for (i in 41..47) assertNull(step(i, 4, off))
        assertEquals(2050L, step(48, 4, off))
        assertNull(step(70, 4, off))
    }

    /** 走完整引擎，模拟屏幕到相机回调约 83 ms。首尾短暂偏离距离不应重启。 */
    private fun take(start: Long, bright: NormalizedEyePatch?, excursion: Boolean = false): LabSessionReport? {
        val firstIndex = engine.lastLoggedFrameIndex + 1
        engine.confirmStageReady(start)
        var result: LabSessionReport? = null
        for (i in 0..480) {
            val t = start + (i * 1000.0 / 60).roundToInt()
            engine.recordDisplayTick(t)
            if (i % 2 != 0) continue
            assertEquals(i == 480, engine.analysisDue(t))
            val active = StimulusCodeV8.codeValue((i / 60.0 - .083).coerceAtLeast(0.0), .125, config.codingScheme) > 0
            val p = if (bright == null || active) bright else off
            val d = if (excursion && (i in 60..122 || i > 462)) 26f else 35.45f
            val input = frame(p, d)
            result = engine.onFrameWithAudit(input, intrinsics, t, LabFrameCaptureMeta(exposureSec = .02, sourceTimestampMs = t - 37))
            if (i < 480) {
                assertNull(result)
                assertFalse(engine.live.value.stageWaitingConfirm)
            }
            if (i == 20) {
                val line = assertNotNull(engine.eyePatchRecord(input))
                assertTrue(line.contains("\"engineFrameIndex\":${firstIndex + 10},"))
                assertTrue(line.contains(if (bright == null) "\"left\":null" else "\"gray8\":\""))
            }
        }
        return result
    }

    @Test
    fun onlyOneManualRetryArchivesBothFailuresAndOriginalReasons() {
        engine.startResearchSession(config.copy(autoStartWhenReady = true), 1000L)
        engine.recordDisplayTick(1400L)
        assertNull(take(2000L, null, excursion = true))
        assertTrue(engine.live.value.retryAvailable)
        assertFalse(engine.live.value.autoStartArmed)
        repeat(25) { engine.onFrameWithIntrinsics(frame(), intrinsics, 10100L + it * 100L) }
        assertTrue(engine.live.value.stageWaitingConfirm)
        val result = assertNotNull(take(13000L, null))
        assertEquals(LabSessionStatus.STOPPED_EARLY, result.sessionStatus)
        assertEquals(listOf("RETRY", "REJECTED"), result.attempts.map { it.outcome })
        assertEquals(482, result.totalFrames)
        assertTrue(result.frames.take(241).any { it.originalRejection?.contains("距离") == true })
        assertEquals(962, result.displayEvents.size)
        assertNull(result.nearMetrics)
        assertEquals(result.attempts, LabSessionReport.fromJson(result.toJson(false)).attempts)
    }

    @Test
    fun successfulNearSurvivesSkippedCoverAndNeverInventsZero() {
        engine.startResearchSession(config.copy(includeCover = true, autoStartWhenReady = true), 500L)
        assertNull(take(1000L, on, excursion = true))
        assertEquals(LabStage.COVER_TEST, engine.live.value.stage)
        assertFalse(engine.live.value.autoStartArmed)
        engine.skipCurrentStage(9200L)
        val report = engine.stopAndBuildReport(9201L)
        assertEquals(listOf("ACCEPTED", "SKIPPED"), report.attempts.map { it.outcome })
        assertFalse(report.captureComplete)
        assertEquals("部分完成", report.captureLabel)
        assertNull(report.leftZeroPrism)
        val metrics = assertNotNull(report.nearMetrics)
        assertNull(metrics.hde3dPrism)
        assertNotNull(metrics.hdeVergence3dPrism)
        assertTrue(report.frames.any { it.rejectionReason?.contains("距离") == true && !it.valid })
    }

    @Test
    fun doubleReflectionCannotBeRescuedByAnotherWindow() {
        engine.startResearchSession(config, 0L)
        assertNull(take(1000, image(peak = 28.0, dual = true)))
        val first = engine.stopAndBuildReport(9400L).attempts.single()
        assertFalse(first.accepted)
        assertEquals("DUAL_CODED_AMBIGUITY", first.windows.single().reason)
    }

    @Test
    fun optionalCoverTimesOutWithoutRepeatingOrDiscardingTheNearMeasurement() {
        engine.startResearchSession(config.copy(includeCover = true), 0L)
        assertNull(take(1000L, on))
        assertTrue(engine.live.value.stageWaitingConfirm)
        engine.confirmStageReady(10000L)
        for (i in 0..89) {
            val t = 10000L + 100L * i
            engine.recordDisplayTick(t)
            assertNull(engine.onFrameWithIntrinsics(frame(off), intrinsics, t))
        }
        val result = assertNotNull(engine.onFrameWithIntrinsics(frame(off), intrinsics, 19000L))
        assertEquals("COVER_TIMEOUT", result.attempts.last().reason)
        assertEquals(LabSessionStatus.STOPPED_EARLY, result.sessionStatus)
        assertNotNull(result.nearMetrics)
        assertNull(result.leftZeroPrism)
        assertNull(result.nearMetrics?.hde3dPrism)
    }

    @Test
    fun nearAloneHasAnUncalibratedValueAndCanCompleteWithoutCover() {
        engine.startResearchSession(config, 0L)
        val result = assertNotNull(take(1000, on))
        assertTrue(result.captureComplete)
        assertEquals("采集完成", result.captureLabel)
        assertEquals("FULL", result.attempts.single().selectedMode)
        assertNull(result.nearMetrics?.hde3dPrism)
        assertNotNull(result.nearMetrics?.hdeVergence3dPrism)
        assertTrue(LabSessionReport.fromJson(result.toJson(false)).captureComplete)
    }

    @Test
    fun previewAndBufferNeverEnterDisplayLogAndCoverNeverStartsOnItsOwn() {
        engine.startResearchSession(config.copy(autoStartWhenReady = true, reactionBufferMs = 500), 500L)
        for (i in 0..16) {
            engine.recordDisplayTick(500L + 100L * i)
            engine.onFrameWithIntrinsics(frame(), intrinsics, 500L + 100L * i)
        }
        assertFalse(engine.live.value.stageWaitingConfirm)
        assertTrue(engine.live.value.inReactionBuffer)
        engine.recordDisplayTick(2500L)
        engine.recordDisplayTick(2600L)
        engine.onFrameWithIntrinsics(frame(), intrinsics, 2610L)
        assertEquals(1, engine.stopAndBuildReport(2620L).displayEvents.size)
        engine.startResearchSession(config.copy(includeNear = false, includeCover = true, autoStartWhenReady = true), 3000L)
        assertFalse(engine.live.value.autoStartArmed)
        assertTrue(engine.live.value.stageWaitingConfirm)
    }
}
