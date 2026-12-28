package com.zkyjss.eyeproject.strabismuslab

import com.zkyjss.eyeproject.core.model.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.*

class ClinicalS1Test {
    private val intr = LabCameraIntrinsics(1000.0, 1000.0, 540.0, 960.0, 7.3, 47.0)
    private fun run(take: Int = 1) = ClinicalRun("S1-0ABC-0001", true, take, "iOS", "TEST", "1.7.1", "TEST", 7.3, 1000)
    private val visible = run {
        fun eye(label: String, x: Float) = EyeLandmarks(label, emptyList(), listOf(Point2f(x, 910f)), 35.45f, 35.45f)
        val face = FaceMetrics(BoundingBox(100f, 150f, 800f, 900f), eye("LEFT", 636f), eye("RIGHT", 444f),
            OpticalEyeMeasurement(null, null, 35.45f, 0f, 0f, null, irisVisibilityContrast = 25f),
            OpticalEyeMeasurement(null, null, 35.45f, 0f, 0f, null, irisVisibilityContrast = 25f))
        FaceLandmarkFrame(listOf(face), 1080, 1920, 0L, 1L, 30f)
    }
    private val absent = visible.copy(faces = emptyList())
    private val meta = LabFrameCaptureMeta(exposureSec = .020, exposureLocked = true)
    private fun ready(run: ClinicalRun) {
        for (time in 1000L..6000L step 50L) {
            run.display(time, 1.0)
            assertNull(run.frame(visible, intr, time, meta))
        }
        assertTrue(run.guide.ready)
        assertEquals(-1L, run.pressedMs)
        assertEquals(0, run.frameCount)
    }

    @Test fun spctStaysWithOneVisit() {
        val first = run()
        val entry = ClinicalSpct.blank().choose(false, "外").enter(false, "12,5").choose(true, "0")
        assertTrue(entry.ready)
        first.attachSpct(entry)
        val meta = first.metadata()
        val restored = assertNotNull(ClinicalSpct.restore(meta, first.subject, true))
        assertEquals("12.5", restored.hAmount)
        assertEquals("0", restored.vAmount)
        val repeat = run(2)
        repeat.attachSpct(restored)
        assertEquals(entry.json(), Json.parseToJsonElement(repeat.metadata()).jsonObject["spct"])
        assertNull(ClinicalSpct.restore(meta, "S1-0ABC-0002", true))
        assertNull(ClinicalSpct.restore(meta, first.subject, false))
        assertNull(ClinicalSpct.restore(run().metadata(), first.subject, true))
    }

    @Test fun spctMissingAndZeroAreDifferent() {
        val blank = ClinicalSpct.blank()
        assertTrue(blank.skipped)
        assertTrue(blank.ready)
        assertEquals("null", blank.json()["horizontalPrism"].toString())
        val partial = blank.choose(false, "未测").choose(true, "右高")
        for (bad in listOf("", "0", "-1", "1.234", "NaN", "8."))
            assertFalse(partial.enter(true, bad).ready)
        val done = partial.enter(true, "0.25")
        assertTrue(done.ready)
        assertFalse(done.skipped)
        assertEquals("null", done.json()["horizontalPrism"].toString())
        assertEquals("0", done.choose(true, "0").vAmount)
        assertFalse(done.choose(true, "内").ready)
        assertFalse(blank.choose(false, "0").ready)
        val zero = blank.choose(false, "0").choose(true, "0")
        assertTrue(zero.ready)
        assertFalse(zero.skipped)
        assertEquals("0.0", zero.json()["verticalPrism"].toString())
    }

    @Test fun historyGroupsAttemptsWithoutPredictions() {
        val index = ClinicalIndex()
        fun add(id: String, ms: Long, take: Int, sealedOk: Boolean, entry: SpctInput?) {
            val record = ClinicalRun(id, true, take, "Android", "TEST", "1.7.2", "TEST", 0.0, 1000)
            entry?.let { record.attachSpct(it) }
            ready(record)
            assertTrue(record.press(6000, ms))
            val status = """{"sampleId":"${record.sampleId}","take":$take,"complete":true}"""
            index.add(record.sampleId, record.metadata(), status, sealedOk)
        }
        val entry = ClinicalSpct.blank().choose(false, "外").enter(false, "12.5").choose(true, "0")
        add("S1-0ABC-0001", 1777000000000, 1, false, entry)
        add("S1-0ABC-0001", 1777000001000, 1, true, entry)
        add("S1-0ABC-0001", 1777000002000, 2, true, entry)
        add("S1-0ABC-0002", 1777000003000, 1, true, ClinicalSpct.blank())
        add("S1-0ABC-0003", 1777000004000, 1, true, null)
        val rows = index.rows()
        assertEquals(3, rows.size)
        assertEquals("SPCT 未登记", rows[0].reference)
        assertEquals("SPCT 已跳过", rows[1].reference)
        assertEquals("水平 外 12.5Δ     垂直 0Δ", rows[2].reference)
        assertEquals(2, rows[2].count)
        assertEquals(3, rows[2].folders.size)
        assertEquals("未完成", rows[2].attempts[0].label)
    }

    @Test fun threeFramesForAlignmentOnly() {
        val meter = AlignmentMedian()
        assertEquals(33f, meter.observe(0, 33f))
        assertEquals(33f, meter.observe(33, 33f))
        assertEquals(33f, meter.observe(66, 42f))
        assertEquals(42f, meter.observe(99, 42f))
        assertEquals(30f, meter.observe(4000, 30f))
        val run = run()
        ready(run)
        val far = intr.copy(fx = 1300.0, fy = 1300.0)
        run.frame(visible, far, 6050, meta)
        assertTrue(run.guide.ready)
        run.frame(visible, far, 6100, meta)
        assertFalse(run.guide.ready)
        assertFalse(run.press(6101, 3600L))
    }

    @Test fun manualAndFrozen() {
        val run = run()
        assertFalse(run.press(1000, 10))
        ready(run)
        assertFalse(run.press(6700, 10))
        assertTrue(run.press(6001, 123))
        assertFalse(run.press(6002, 124))
        assertEquals("S1-0ABC-0001_33cm_glasses_123", run.sampleId)
        assertEquals(listOf(0, 5, 5, 4, 3, 2, 1, 1, 0),
            listOf(-1L, 0L, 999L, 1000L, 2000L, 3000L, 4000L, 4999L, 5000L).map(ClinicalS1::countdown))
        assertEquals(15700L, ClinicalS1.timeoutMs())
        val meta = Json.parseToJsonElement(run.metadata()).jsonObject
        assertEquals("5000", meta["countdownMs"]!!.jsonPrimitive.content)
        assertEquals("11501", meta["startHostMs"]!!.jsonPrimitive.content)
        assertEquals(listOf(LabStage.NEAR_FIXATION), run.config.activeStages)
        assertFalse(run.config.autoStartWhenReady)
        assertEquals(32, (0..63).count { ClinicalS1.illuminated(5500L + it * 125) })
        assertFalse(ClinicalS1.illuminated(13500L))
        assertFails { run(3) }
        assertFails { ClinicalS1.configuration("P16-G01", true, 0.0) }
    }

    @Test fun completeRefusalReplaysWithoutInventingEyes() {
        val r = run(2)
        ready(r)
        assertTrue(r.press(6000, 123))
        val journal = StringBuilder()
        for (elapsed in 0L..13500L step 10L) {
            val t = 6000 + elapsed
            r.display(t, 1.0)
            if (elapsed % 50L == 0L) {
                val patch = r.frame(absent, intr, t, meta.copy(sourceTimestampMs = t - 28))
                if (elapsed < 5000) assertNull(patch) else journal.appendLine(assertNotNull(patch))
            }
        }
        val report = assertNotNull(r.report)
        assertTrue(r.fullDuration())
        assertEquals(171, report.frames.size)
        assertEquals(64, report.displayEvents.distinctBy { it.chip }.size)
        assertEquals("REVIEW", report.attempts.single().outcome)
        assertFalse(report.fixedPlan!!.dual)
        report.displayEvents.forEach { event ->
            val ms = kotlin.math.round(event.hostTimeSec * 1000).toLong() - 6000
            assertEquals(ClinicalS1.illuminated(ms), event.intensity > 0.5)
            assertTrue(report.fixedPlan!!.matches(event.toDisplayEvent()))
        }
        assertNotNull(r.videoRow(0, 1, 11000, 0))
        assertNull(r.videoRow(0, 1, 11001, 0))
        assertTrue(Json.parseToJsonElement(r.status(171, 171, 1080, 1920, "")).jsonObject["complete"]!!.jsonPrimitive.content.toBoolean())
        assertFalse(Json.parseToJsonElement(r.status(170, 171, 1080, 1920, "")).jsonObject["complete"]!!.jsonPrimitive.content.toBoolean())
        val replay = LabFixedReplay.analyzeJson(report.toJson(false), journal.toString())
        assertTrue(replay.contains("reason"))
        assertFalse(assertNotNull(report.fixedReview).usable)
    }

    @Test fun interruptKeepsRows() {
        val r = run()
        ready(r)
        assertTrue(r.press(6000, 123))
        r.display(11500, 1.0)
        assertNotNull(r.frame(visible, intr, 11510, meta))
        r.interrupt(11650, "BACKGROUND")
        assertFalse(r.fullDuration())
        assertEquals(1, r.report!!.frames.size)
        assertEquals(LabSessionStatus.CANCELLED, r.report!!.sessionStatus)
    }

    @Test fun analysisClockNeverReplacesMissingSensorTime() {
        val r = run()
        ready(r)
        assertTrue(r.press(6000, 123))
        val arrived = visible.copy(analysisElapsedRealtimeMs = 11650L, sourceElapsedRealtimeMs = 11650L)
        assertNotNull(r.frame(arrived, intr, 11650L, meta))
        assertNotNull(r.frame(arrived, intr, 11700L, meta.copy(sourceTimestampMs = 11660L)))
        r.interrupt(11750L, "BACKGROUND")
        assertEquals(listOf(null, 11660L), r.report!!.frames.map { it.sourceTimestampMs })
    }

    @Test fun croppedEyeBlocksPressButCannotInterruptRecording() {
        val r = run()
        ready(r)
        val cropped = visible.copy(sourceWidth = 600)
        r.frame(cropped, intr, 6100, meta)
        assertFalse(r.press(6110, 123))
        assertTrue(r.guide.hint.contains("双眼"))
        r.frame(visible, intr, 6150, meta)
        assertTrue(r.press(6160, 123))
        assertNotNull(r.frame(cropped, intr, 11700, meta))
        assertNull(r.report)
    }

    @Test fun guideDirectionAndBlink() {
        fun guide(cm: Float) = ClinicalS1.guidance(LabLiveState(faceDetected = true, distanceCm = cm, distanceOk = cm in 30f..36f))
        assertTrue(guide(29f).hint.contains("后退"))
        assertTrue(guide(37f).hint.contains("靠近"))
        assertEquals(0.5f, guide(33f).position)
        assertFalse(guide(0f).ready)
        assertEquals(-1f, guide(0f).position)
    }
}
