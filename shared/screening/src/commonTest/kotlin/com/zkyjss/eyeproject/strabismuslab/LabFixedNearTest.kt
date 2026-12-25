package com.zkyjss.eyeproject.strabismuslab

import com.zkyjss.eyeproject.core.model.BoundingBox
import com.zkyjss.eyeproject.core.model.EyeLandmarks
import com.zkyjss.eyeproject.core.model.FaceLandmarkFrame
import com.zkyjss.eyeproject.core.model.FaceMetrics
import com.zkyjss.eyeproject.core.model.NormalizedEyePatch
import com.zkyjss.eyeproject.core.model.OpticalEyeMeasurement
import com.zkyjss.eyeproject.core.model.Point2f
import kotlinx.serialization.json.Json
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertFails

class LabFixedNearTest {
    private val intr = LabCameraIntrinsics(1000.0, 1000.0, 540.0, 960.0, 7.3, 47.0)
    private val cfg = LabProtocolConfig(reactionBufferMs = 0, includeCover = false, targetDistanceCm = 33f, lightOffsetXMm = 7.3)
    private val plan = LabFixedPlan(true, 7.3)

    private fun patch(light: Boolean, movement: Double, rival: Boolean = false, dx: Double = 0.0): NormalizedEyePatch {
        return NormalizedEyePatch(FN, 1.45f, ByteArray(FN * FN) { i ->
            val x = i % FN - FM
            val y = i / FN - FM
            val base = 42 + 115 / (1 + exp((FR - hypot(x - dx, y)) / 1.1))
            fun dot(a: Double, b: Double) = 58 * exp(-((x - a) * (x - a) + (y - b) * (y - b)) / 3.0)
            val peak = if (!light) 0.0 else dot(-4.0, 2.0 + movement) + if (rival) dot(12.0, 2.0 + movement) else 0.0
            (base + peak).roundToInt().toByte()
        })
    }
    private val off = patch(false, 0.0)
    private val upper = patch(true, -1.31)
    private val lower = patch(true, 1.31)
    private fun frame(p: NormalizedEyePatch, q: NormalizedEyePatch = p): FaceLandmarkFrame {
        fun eye(label: String, x: Float) = EyeLandmarks(label, emptyList(), listOf(Point2f(x, 910f)), 35.45f, 35.45f)
        fun opt(image: NormalizedEyePatch) = OpticalEyeMeasurement(null, null, 35.45f, 0f, 0f, null,
            irisVisibilityContrast = 25f, normalizedPatch = image)
        val face = FaceMetrics(BoundingBox(100f, 150f, 800f, 900f), eye("LEFT", 636f), eye("RIGHT", 444f), opt(p), opt(q))
        return FaceLandmarkFrame(listOf(face), 1080, 1920, 0L, 1L, 30f)
    }

    private fun runClip(
        dual: Boolean = true, drop: Int = -1, wrongAfterSix: Boolean = false,
        swapEyes: Boolean = false, fail: Boolean = false,
    ): Pair<LabSessionReport, String> {
        val engine = StrabismusLabEngine()
        val t = 10000L
        engine.startFixedNearSession(cfg, t - 500, dual)
        engine.confirmStageReady(t)
        val journal = StringBuilder()
        var completed: LabSessionReport? = null
        for (ms in 0..8000 step 10) {
            val chip = ms / 125
            if (chip != drop) engine.recordDisplayTick(t + ms)
            if (ms == 8000) assertEquals(0, engine.activeFixedSlot)
            if (ms % 30 != 0 && ms != 8000) continue
            val label = if (ms >= 76) plan.slot((ms - 76) / 125) else 0
            val pixel = when {
                fail || label == 0 || (wrongAfterSix && ms >= 6000) -> off
                label == 1 || !dual -> upper
                else -> lower
            }
            val input = if (!swapEyes) frame(pixel) else frame(if (label == 2) off else pixel, if (label == 1) off else pixel)
            completed = engine.onFrameWithAudit(input, intr, t + ms,
                LabFrameCaptureMeta(exposureSec = .020, sourceTimestampMs = t + ms - 30, exposureLocked = true))
            journal.appendLine(assertNotNull(engine.eyePatchRecord(input)))
            if (ms < 8000) assertNull(completed)
        }
        return assertNotNull(completed) to journal.toString()
    }

    @Test
    fun fixedTargetAndEmissionHaveSeparateCoordinates() {
        val engine = StrabismusLabEngine()
        for (dual in listOf(true, false)) {
            engine.startFixedNearSession(cfg.copy(nearDurationSec = 6, reactionBufferMs = 500), 9000L, dual)
            engine.confirmStageReady(9500L)
            engine.recordDisplayTick(9999L)
            val lit = mutableListOf<Int>()
            for (j in 0..64) {
                val val1 = engine.recordDisplayTick(10000L + j * 125L)
                val s = engine.activeFixedSlot
                assertEquals(s > 0, val1.first > .5)
                if (s > 0) lit += s
            }
            assertEquals(List(32) { if (dual) 1 + it % 2 else 1 }, lit)
            val r = engine.stopAndBuildReport(18000L)
            assertEquals(64, r.displayEvents.size)
            assertEquals(8, r.config.nearDurationSec)
            for (e in r.displayEvents) {
                val y = when (e.activeLightSlot) { 0 -> null; 2 -> 67.0; else -> if (dual) 27.0 else 47.0 }
                assertEquals(y, e.activeLightOffsetYMm)
            }
        }
        engine.startResearchSession(cfg, 19000L)
        engine.confirmStageReady(19000L)
        engine.recordDisplayTick(19001L)
        val legacy = engine.stopAndBuildReport(19002L)
        assertNull(legacy.fixedPlan)
        assertEquals(RESEARCH_VERSION, legacy.algorithmVersion)
    }

    @Test
    fun exposureCutoffsAndExactReplay() {
        val (r, eyes) = runClip()
        val review = assertNotNull(r.fixedReview)
        assertTrue(review.usable, review.eight.toString())
        assertEquals(listOf(1, 2), review.eight.commonSlots)
        assertNull(r.nearMetrics?.hde3dPrism)
        assertNotNull(r.nearMetrics?.hdeVergence3dPrism)
        assertEquals(1, r.attempts.size)
        assertTrue(r.frames.any { it.alignedSlot == 2 && it.displaySlotAtCallback != 2 })
        assertEquals(r, LabSessionReport.fromJson(r.toJson(false)))
        val replay = LabFixedReplay.analyzeJson(r.toJson(false), eyes)
        assertEquals(review, Json.decodeFromString<LabFixedReview>(replay))
        assertNotNull(review.eight.full)
        val badGeometry = r.copy(displayEvents = r.displayEvents.map {
            if (it.activeLightSlot == 2) it.copy(activeLightOffsetYMm = 27.0) else it
        })
        val invalid = Json.decodeFromString<LabFixedReview>(
            LabFixedReplay.analyzeJson(badGeometry.toJson(false), eyes))
        assertFalse(invalid.usable)
        assertFalse(invalid.suggestStopAtSix)
        assertEquals(0, invalid.shownLower)
        assertFails { LabFixedReplay.analyzeJson(r.toJson(false), eyes.substringAfter('\n')) }
        val tail = assertNotNull(runClip(wrongAfterSix = true).first.fixedReview)
        assertEquals(review.six, tail.six)
        assertEquals(review.stopReason, tail.stopReason)
        assertEquals(review.suggestStopAtSix, tail.suggestStopAtSix)
        assertTrue(review.eight != tail.eight)
        assertFalse(review.actualStopEnabled)
        assertEquals(listOf(32, 16, 16), listOf(review.shownUpper + review.shownLower, review.shownUpper, review.shownLower))
    }

    @Test
    fun qualityFailureNeverTriggersRetryOrEarlyStop() {
        val r = runClip(fail = true).first
        assertEquals("REVIEW", r.attempts.single().outcome)
        assertEquals(LabSessionStatus.COMPLETED, r.sessionStatus)
        assertNull(r.nearMetrics)
        assertFalse(assertNotNull(r.fixedReview).suggestStopAtSix)
        val missing = runClip(drop = 6).first
        assertEquals("DISPLAY_INCOMPLETE", missing.attempts.single().reason)
        assertNull(missing.nearMetrics)
        assertFalse(assertNotNull(missing.fixedReview).suggestStopAtSix)
        val paired = runClip(swapEyes = true).first
        assertTrue(assertNotNull(paired.fixedReview).eight.commonSlots.isEmpty())
        assertNull(paired.nearMetrics)
        val single = assertNotNull(runClip(dual = false).first.fixedReview)
        assertTrue(single.usable)
        assertEquals(listOf(1), single.eight.commonSlots)
        assertEquals(32, single.shownUpper)
        assertEquals(0, single.shownLower)
    }

    @Test
    fun staticReverseAndCompetingReflectionsAreNotCrossEvidence() {
        fun stack(one: NormalizedEyePatch, two: NormalizedEyePatch) = FixedStack(plan.slots.mapIndexed { i, slot ->
            val p = listOf(off, one, two)[slot]
            FixedChip(i, slot, FloatArray(p.pixels.size) { (p.pixels[it].toInt() and 255).toFloat() }, setOf(i))
        }, FixedPoint(636.0, 910.0), 17.725, 64, 0)
        fun witness(a: NormalizedEyePatch, b: NormalizedEyePatch): LabEyeWitness {
            val z = stack(a, b)
            return FixedGlints.evaluate(z, FixedIris.review(z, 1000.0).iris, plan, intr)
        }
        assertEquals("CROSS", witness(upper, lower).state)
        assertEquals("SINGLE", witness(off, lower).state)
        assertEquals("MOTION_CONFLICT", witness(upper, upper).state)
        assertEquals("MOTION_CONFLICT", witness(lower, upper).state)
        assertEquals("RIVAL_PATHS", witness(patch(true, -1.31, true), patch(true, 1.31, true)).state)
        val shifted = stack(patch(true, -1.31, dx = 4.0), patch(true, 1.31, dx = 4.0))
        assertTrue("IRIS_PHASE" in FixedIris.review(shifted, 1000.0).iris.warnings)
    }

    @Test
    fun cancelledPilotOnlyCountsAfterTheFirstFormalFrame() {
        fun abort(delay: Long): LabSessionReport {
            val e = StrabismusLabEngine()
            val c = cfg.copy(subjectId = " p16-n02 ", includeCover = true, reactionBufferMs = 500)
            e.startFixedNearSession(c, 500, true, 1)
            e.confirmStageReady(1000)
            e.recordDisplayTick(1000 + delay)
            e.onFrameWithAudit(frame(off), intr, 1000 + delay, LabFrameCaptureMeta(exposureSec = .02))
            return e.stopAndBuildReport(1010 + delay)
        }
        assertEquals(0, abort(100).pilotBit)
        val after = abort(800)
        assertEquals(2, after.pilotBit)
        assertEquals("P16-N02", after.config.subjectId)
        assertTrue(assertNotNull(after.fixedPlan).dual)
        assertFalse(after.config.includeCover)
        assertNull(after.nearMetrics)
        assertNull(after.fixedReview)
        assertEquals(LabSessionStatus.STOPPED_EARLY, after.sessionStatus)
    }

    @Test
    fun codedPeakWithoutAnIrisCannotSupplyAReading() {
        val chips = plan.slots.mapIndexed { i, slot ->
            val image = FloatArray(FN * FN) { j ->
                val x = j % FN - FM + 3
                val y = j / FN - FM - (if (slot == 1) -1.31 else 1.31)
                (35 + if (slot == 0) 0.0 else 58 * exp(-(x*x + y*y) / 3)).toFloat()
            }
            FixedChip(i, slot, image, setOf(i))
        }
        val stack = FixedStack(chips, FixedPoint(636.0, 910.0), 17.725, 64, 0)
        val iris = FixedIris.review(stack, 1000.0).iris
        assertTrue("IRIS_UNRESOLVED" in iris.warnings)
        assertEquals("CROSS", FixedGlints.evaluate(stack, iris, plan, intr).state)
        val broad = FloatArray(FN * FN) { i -> if (i % FN in 27..58 && i / FN in 11..40) 200f else 35f }
        val field = FixedGlare.clean(broad, FloatArray(FN * FN) { 35f })
        assertTrue(field.fraction > .05)
        assertTrue(field.pixels[20 * FN + 35] < 40f)
        assertEquals(200f, broad[20 * FN + 35])
    }

    @Test
    fun counterbalanceIsExplicitAndUsesRecordedAttempts() {
        for (group in listOf("G", "N")) for (n in 1..4) {
            val key = "P16-${group}0$n"
            val order = (0..3).map { i ->
                val step = assertNotNull(LabPilot.next(key, (1 shl i) - 1))
                assertEquals(i + 1, step.index)
                assertTrue(step.ready(if (group == "G") "框架眼镜" else "裸眼"))
                assertFalse(step.ready("隐形眼镜"))
                step.dual
            }
            assertEquals(listOf(true, false, false, true).map { it == (n % 2 == 1) }, order)
            assertTrue(assertNotNull(LabPilot.next(key, 15)).finished)
            assertEquals(2, assertNotNull(LabPilot.next(key, 5)).index)
        }
        assertNull(LabPilot.next("SUBJ-001", 0))
        assertTrue(LabPilot.invalidId("p16n1"))
        assertFalse(LabPilot.invalidId(" p16-n01 "))
        assertNull(LabSessionReport.fromJsonOrNull("{"))
    }
}
