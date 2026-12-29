package com.zkyjss.eyeproject.strabismuslab

import com.zkyjss.eyeproject.core.model.BoundingBox
import com.zkyjss.eyeproject.core.model.EyeLandmarks
import com.zkyjss.eyeproject.core.model.FaceLandmarkFrame
import com.zkyjss.eyeproject.core.model.FaceMetrics
import com.zkyjss.eyeproject.core.model.NormalizedEyePatch
import com.zkyjss.eyeproject.core.model.OpticalEyeMeasurement
import com.zkyjss.eyeproject.core.model.Point2f
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LabFullScreenProtocolTest {
    private val lens = LabCameraIntrinsics(1000.0, 1000.0, 540.0, 960.0)

    private fun preview(cm: Float = 33f, x: Float = 636f): FaceLandmarkFrame {
        val diameter = 1170f / cm
        fun eye(side: String, cx: Float) =
            EyeLandmarks(side, emptyList(), listOf(Point2f(cx, 910f)), diameter, diameter)
        val face = FaceMetrics(BoundingBox(100f, 150f, 800f, 900f), eye("LEFT", x), eye("RIGHT", 444f))
        return FaceLandmarkFrame(listOf(face), 1080, 1920, 0L, 1L, 30f)
    }

    @Test
    fun fullScreenMatchesClinicalAlignmentAndCannotBypassCountdown() {
        val engine = StrabismusLabEngine()
        val clinical = ClinicalRun("S1-ABCD-0001", false, 1, "iOS", "test", "test", "test", 0.0, 1000)
        engine.startFullScreenCodedSession(LabProtocolConfig(subjectId = "FS"), 1000)
        fun both(ms: Long, frame: FaceLandmarkFrame) {
            engine.onFrameWithIntrinsics(frame, lens, ms)
            clinical.frame(frame, lens, ms, LabFrameCaptureMeta())
            assertEquals(clinical.guide, engine.live.value.alignmentGuide)
        }
        engine.confirmStageReady(1000)
        assertEquals(-1L, engine.screenBufferStartMs)
        for (i in 1..9) both(1000L + i * 30, preview(41f))
        engine.confirmStageReady(1270)
        assertEquals(-1L, engine.screenBufferStartMs)
        both(1300, preview())
        assertTrue(!clinical.guide.ready)
        both(1330, preview())
        assertTrue(clinical.guide.ready)
        both(1360, preview(x = 3f))
        assertTrue(!clinical.guide.ready)
        engine.confirmStageReady(1360)
        assertEquals(-1L, engine.screenBufferStartMs)
        both(1390, preview())
        engine.recordDisplayTick(2041)
        assertTrue(engine.live.value.alignmentGuide?.ready == false)
        engine.confirmStageReady(2041)
        assertTrue(!clinical.press(2041, 10000))
        assertEquals(-1L, engine.screenBufferStartMs)
        both(2070, preview())
        engine.confirmStageReady(2720)
        assertTrue(clinical.press(2720, 11000))
        assertEquals(5, engine.live.value.countdownSec)
        engine.confirmStageReady(3000)
        assertEquals(7720L, engine.screenBufferStartMs)
        engine.recordDisplayTick(7719)
        assertEquals(1, engine.live.value.countdownSec)
        engine.recordDisplayTick(7720)
        assertTrue(engine.live.value.inReactionBuffer)
        engine.onFrameWithIntrinsics(preview(), lens, 7710)
        assertEquals(0, engine.lastLoggedFrameIndex)
        engine.recordDisplayTick(8219)
        assertEquals(0, engine.activeScreenPatternMask)
        engine.recordDisplayTick(8220)
        assertTrue(engine.activeScreenPatternMask != 0)
    }

    @Test
    fun masksAre3Of6BalancedAcrossFullAndSplitHalvesWithLowCrossAndShiftCorrelation() {
        val plan = LabFullScreenPlan()
        assertEquals(3, plan.rows)
        assertEquals(2, plan.columns)
        assertEquals(64, plan.tileMasks.size)
        assertTrue(plan.tileMasks.all { it.countOneBits() == 3 })

        val vectors = Array(plan.tileCount) { tile ->
            DoubleArray(plan.chips) { chip -> if (plan.isOn(chip, tile)) 1.0 else -1.0 }
        }
        for (tile in 0 until plan.tileCount) {
            val fullOn = (0 until 64).count { plan.isOn(it, tile) }
            val firstOn = (0 until 32).count { plan.isOn(it, tile) }
            val secondOn = (32 until 64).count { plan.isOn(it, tile) }
            assertEquals(32, fullOn, "tile=$tile fullOn")
            assertEquals(16, firstOn, "tile=$tile firstOn")
            assertEquals(16, secondOn, "tile=$tile secondOn")

            var run = 1
            var maxRun = 1
            for (c in 1 until 64) {
                if (vectors[tile][c] == vectors[tile][c - 1]) {
                    run += 1
                    if (run > maxRun) maxRun = run
                } else {
                    run = 1
                }
            }
            assertTrue(maxRun <= 4, "tile=$tile maxRun=$maxRun")
        }

        for (i in 0 until plan.tileCount) {
            for (j in 0 until plan.tileCount) {
                if (i != j) {
                    val cc = (0 until 64).sumOf { vectors[i][it] * vectors[j][it] } / 64.0
                    assertTrue(cc in -0.26..-0.10, "crossCorr($i,$j)=$cc")
                }
                val shift1 = (0 until 64).sumOf { vectors[i][it] * vectors[j][(it + 63) % 64] } / 64.0
                assertTrue(abs(shift1) <= 0.13, "shift1($i,$j)=$shift1")
                val rev = (0 until 64).sumOf { vectors[i][it] * vectors[j][63 - it] } / 64.0
                assertTrue(rev <= 0.20, "reverse($i,$j)=$rev")
            }
        }
    }

    @Test
    fun delayedCallbacksKeepTheirRealSlotsAndExposePartialTrials() {
        val engine = StrabismusLabEngine()
        val lens = this.lens
        engine.startFullScreenCodedSession(LabProtocolConfig(subjectId = "STALL"), 1000)
        val plan = LabFullScreenPlan()
        for (attempt in 0..1) {
            val start = 8000L + 16000L * attempt
            engine.onFrameWithIntrinsics(preview(), lens, start - 5600)
            engine.confirmStageReady(start - 5500)
            // 首轮第 5 秒停顿，重试第 6 秒停顿。两次相加覆盖全码本，也必须分别拒判。
            val skipped = if (attempt == 0) 41 else 49
            val stall = (skipped - 1) * 125
            for (ms in 0..7999 step 5) {
                if (ms !in (stall + 25)..(stall + 300)) {
                    engine.recordDisplayTick(start + ms)
                    assertEquals(plan.mask(ms / 125), engine.activeScreenPatternMask)
                }
            }
            val result = engine.onFrameWithIntrinsics(preview(), lens, start + 8001)
            if (attempt == 0) {
                assertTrue(result == null && engine.live.value.retryAvailable)
            } else {
                val report = LabSessionReport.fromJson(requireNotNull(result).toJson(false))
                assertTrue(!report.captureComplete)
                assertEquals(listOf("RETRY", "REJECTED"), report.attempts.map { it.outcome })
                assertEquals(listOf(listOf(41), listOf(49)), report.fullScreenTimings.map { it.missing })
                assertTrue(report.fullScreenTimings.all { it.covered == 63 && it.longestGapMs == 285L })
                assertTrue(report.attempts.last().prompt.orEmpty().contains("缺 49"))
            }
        }
    }

    @Test
    fun engineArchivesFullScreenPatternWithConstantIntensityAndMidGrayBuffer() {
        val engine = StrabismusLabEngine()
        val start = 10_000L
        engine.startFullScreenCodedSession(
            LabProtocolConfig(subjectId = "FS-TEST", includeCover = false), start - 6000,
        )
        engine.onFrameWithIntrinsics(preview(), lens, start - 5100)
        engine.confirmStageReady(start - 5000)
        // 0.5 秒反应缓冲期返回 0.5 中灰，避免自动曝光阶跃
        val (bufIntensity, _) = engine.recordDisplayTick(start + 200L)
        assertEquals(0.5f, bufIntensity)
        assertEquals(0, engine.activeScreenPatternMask)

        for (chip in 0 until 64) {
            val (intensity, _) = engine.recordDisplayTick(start + 500L + chip * 125L)
            assertEquals(1.0f, intensity, "chip=$chip 编码期间全屏包络应恒为 1.0")
        }
        val report = engine.stopAndBuildReport(start + 8_700L)
        assertEquals(LabStimulusLayout.FULL_SCREEN_CODED, report.config.stimulusLayout)
        assertTrue(report.displayEvents.isNotEmpty())
        assertTrue(report.displayEvents.all { it.screenPatternProtocol == "FULLSCREEN-CODED-3X2-V1" })
        assertTrue(report.displayEvents.all { it.screenPatternMask.countOneBits() == 3 })
        assertTrue(report.displayEvents.all { it.intensity == 1.0 })
        assertTrue(report.fixedPlan == null)
        assertTrue(!report.captureComplete)
    }

    @Test
    fun completeCaptureNeedsBothPatchesButDoesNotRequirePointMetrics() {
        fun eye(label: String, x: Float) = EyeLandmarks(label, emptyList(), listOf(Point2f(x, 910f)), 35.45f, 35.45f)
        fun optical(patch: NormalizedEyePatch?) = OpticalEyeMeasurement(null, null, 35.45f, 0f, 0f, null,
            irisVisibilityContrast = 25f, normalizedPatch = patch)
        val patch = NormalizedEyePatch(32, 1.45f, ByteArray(32 * 32))
        val intrinsics = LabCameraIntrinsics(1000.0, 1000.0, 540.0, 960.0)
        val engine = StrabismusLabEngine()
        engine.startFullScreenCodedSession(LabProtocolConfig(subjectId = "FS-TEST"), 9000L)
        // 首轮右眼灰度图缺失，次轮两眼都存在。常量图只证明已归档，不能证明光学定位通过。
        for (attempt in 0..1) {
            val face = FaceMetrics(BoundingBox(100f, 150f, 800f, 900f),
                eye("LEFT", 636f), eye("RIGHT", 444f), optical(patch), optical(if (attempt == 0) null else patch))
            val frame = FaceLandmarkFrame(listOf(face), 1080, 1920, 0L, 1L, 30f)
            val start = 15000L + 15000L * attempt
            assertEquals(-1L, engine.screenBufferStartMs)
            engine.onFrameWithIntrinsics(preview(), lens, start - 5600L)
            engine.confirmStageReady(start - 5500L)
            var report: LabSessionReport? = null
            for (ms in -500..8000 step 25) {
                val now = start + ms
                engine.recordDisplayTick(now)
                if (ms == 0) assertTrue(!engine.live.value.inReactionBuffer)
                report = engine.onFrameWithAudit(frame, intrinsics, now, LabFrameCaptureMeta(exposureLocked = true))
            }
            if (attempt == 0) {
                assertTrue(report == null && engine.live.value.retryAvailable)
            } else {
                val result = LabSessionReport.fromJson(requireNotNull(report).toJson(false))
                assertTrue(result.fullScreenTimings.all { it.covered == 64 && it.longestGapMs == 25L })
                assertTrue(result.captureComplete && result.nearMetrics == null && result.nearLeftCode == null)
                assertTrue(result.headline.contains("离线定位") && result.captureLabel.contains("已录满"))
                assertEquals(listOf("RETRY", "ACCEPTED"), result.attempts.map { it.outcome })
                assertTrue(result.frames.first().stimulusIntensity == 0.5 && result.frames.first().stimulusCode == 0.0)
                assertTrue(result.frames.filter { it.valid }.all {
                    it.stimulusIntensity == 1.0 && it.stimulusCode == 1.0 && it.exposureLocked == true && it.leftGlintX == null
                })
                assertTrue(result.toFramesCsv().lineSequence().first().endsWith(",exposure_locked"))
                engine.startFixedNearSession(result.config, start + 9000L, dual = false)
                assertEquals(LabStimulusLayout.POINT, engine.stopAndBuildReport(start + 9500L).config.stimulusLayout)
            }
        }
    }
}
