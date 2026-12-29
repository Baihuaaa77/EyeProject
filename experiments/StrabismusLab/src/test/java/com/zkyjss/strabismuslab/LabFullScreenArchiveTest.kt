package com.zkyjss.strabismuslab

import com.zkyjss.eyeproject.core.model.BoundingBox
import com.zkyjss.eyeproject.core.model.EyeLandmarks
import com.zkyjss.eyeproject.core.model.FaceLandmarkFrame
import com.zkyjss.eyeproject.core.model.FaceMetrics
import com.zkyjss.eyeproject.core.model.NormalizedEyePatch
import com.zkyjss.eyeproject.core.model.OpticalEyeMeasurement
import com.zkyjss.eyeproject.core.model.Point2f
import com.zkyjss.eyeproject.strabismuslab.LabCameraIntrinsics
import com.zkyjss.eyeproject.strabismuslab.LabFrameCaptureMeta
import com.zkyjss.eyeproject.strabismuslab.LabProtocolConfig
import com.zkyjss.eyeproject.strabismuslab.LabSessionReport
import com.zkyjss.eyeproject.strabismuslab.StrabismusLabEngine
import java.io.File
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 合成传感器数据经过真实 KMP 显示、逐帧和报告接口，产物可直接交给 Python 复算。 */
class LabFullScreenArchiveTest {
    @Test
    fun exportForOfflineReplay() {
        val engine = StrabismusLabEngine()
        val intrinsics = LabCameraIntrinsics(1000.0, 1000.0, 540.0, 960.0)
        val cfg = LabWorkspace.FULL_SCREEN.preset(LabProtocolConfig(subjectId = "SYNTHETIC-FS"))
        val start = 10_000L
        engine.startFullScreenCodedSession(cfg, start - 6000)
        val rng = Random(225)
        fun eye(side: String, x: Float) = EyeLandmarks(side, emptyList(), listOf(Point2f(x, 910f)), 35.45f, 35.45f)
        val preview = FaceMetrics(BoundingBox(100f, 150f, 800f, 900f), eye("LEFT", 636f), eye("RIGHT", 444f))
        engine.onFrameWithIntrinsics(FaceLandmarkFrame(listOf(preview), 1080, 1920, 0L, 1L, 30f), intrinsics, start - 5600)
        engine.confirmStageReady(start - 5500)
        fun optical(mask: Int, cx: Double): OpticalEyeMeasurement {
            val pixels = ByteArray(48 * 48) { offset ->
                val x = offset % 48 - cx
                val y = offset / 48 - 23.5
                var level = 45.0 + rng.nextInt(-3, 4)
                for (tile in 0 until 6) {
                    if (mask and (1 shl tile) == 0) continue
                    val dx = x - (tile % 2 - 0.5) * 3
                    val dy = y - (tile / 2 - 1) * 4.3
                    level += 60 * exp(-(dx * dx + dy * dy) / 2)
                }
                level.roundToInt().toByte()
            }
            return OpticalEyeMeasurement(null, null, 35.45f, 0f, 0f, null,
                irisVisibilityContrast = 25f, normalizedPatch = NormalizedEyePatch(48, 1.5f, pixels))
        }
        val journal = mutableListOf<String>()
        val display = mutableListOf<Pair<Long, Int>>()
        var completed: LabSessionReport? = null
        for (tick in -30..480) {
            val now = start + (tick * 1000.0 / 60).roundToInt()
            engine.recordDisplayTick(now, 1.0)
            display += now to engine.activeScreenPatternMask
            if (tick % 2 != 0) continue
            val mask = display.lastOrNull { it.first <= now - 45 }?.second ?: 0
            val face = FaceMetrics(BoundingBox(100f, 150f, 800f, 900f),
                eye("LEFT", 636f), eye("RIGHT", 444f), optical(mask, 25.0), optical(mask, 22.0))
            val frame = FaceLandmarkFrame(listOf(face), 1080, 1920, 0L, 1L, 30f)
            completed = engine.onFrameWithAudit(frame, intrinsics, now,
                LabFrameCaptureMeta(exposureSec = .012, sourceTimestampMs = now - 45, exposureLocked = now >= start - 250))
            journal += requireNotNull(engine.eyePatchRecord(frame))
        }
        val report = requireNotNull(completed)
        assertTrue(report.captureComplete)
        assertEquals(480, report.displayEvents.size)
        assertEquals(256, journal.size)
        assertEquals(report.totalFrames, journal.size)
        val dir = File("build/full-screen-kmp-synthetic").apply { mkdirs() }
        File(dir, "session_summary.json").writeText(report.toJson())
        File(dir, "frames.jsonl").writeText(report.toFramesJsonl())
        File(dir, "frames.csv").writeText(report.toFramesCsv())
        File(dir, "display_events.jsonl").writeText(report.toDisplayEventsJsonl())
        File(dir, "eye_patches.jsonl").writeText(journal.joinToString("\n", postfix = "\n"))
    }
}
