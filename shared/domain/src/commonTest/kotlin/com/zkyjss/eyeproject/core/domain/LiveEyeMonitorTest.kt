package com.zkyjss.eyeproject.core.domain

import com.zkyjss.eyeproject.core.model.BoundingBox
import com.zkyjss.eyeproject.core.model.EyeLandmarks
import com.zkyjss.eyeproject.core.model.FaceMetrics
import com.zkyjss.eyeproject.core.model.Point2f
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 首页实时视窗：与干眼测试同一眨眼判据、曲线窗口裁剪、帧率与断流判断。 */
class LiveEyeMonitorTest {
    @Test fun staleCameraDoesNotKeepPublishingOldMeasurements() {
        val monitor = LiveEyeMonitor()
        var t = 1_000L
        repeat(30) { monitor.update(face(0.3f), 720, 1280, t, 600f); t += 33 }
        repeat(3) { monitor.update(face(0.05f), 720, 1280, t, 600f); t += 33 }
        monitor.update(face(0.3f), 720, 1280, t, 600f)
        assertEquals(1, monitor.snapshot(t).blinkCount)
        val stale = monitor.snapshot(t + 61_000)
        assertTrue(stale.stale)
        assertFalse(stale.faceFound)
        assertFalse(stale.eyesFound)
        assertNull(stale.ear)
        assertNull(stale.distanceCm)
        assertEquals(0f, stale.fps)
        assertEquals(0, stale.blinksLastMinute)
        assertTrue(stale.samples.isEmpty())
        assertEquals(1, stale.blinkCount, "累计眨眼数保留，滚动指标按当前时间过期")
    }

    @Test fun liveDistanceUsesCurrentRefinementAndAppliesRulerScaleOnlyOnce() {
        val monitor = LiveEyeMonitor()
        val source = face(0.3f)
        val refined = source.copy(
            leftEye = source.leftEye!!.copy(refinedIrisDiameterPx = 18f),
            rightEye = source.rightEye!!.copy(refinedIrisDiameterPx = 18f),
        )
        monitor.update(refined, 720, 1280, 1_000, 600f, distanceScale = 1.05f)
        assertEquals(39f * 1.05f, monitor.snapshot(1_000).distanceCm!!, 0.01f)
        assertEquals(20f, refined.leftEye!!.irisDiameterPx)
    }

    @Test fun missingIrisMeasurementsDoNotReuseTheOldDistance() {
        val monitor = LiveEyeMonitor()
        val good = face(0.3f)
        monitor.update(good, 720, 1280, 1_000, 600f)
        assertEquals(35.1f, monitor.snapshot(1_000).distanceCm!!, 0.1f)
        val missing = good.copy(leftEye = good.leftEye!!.copy(irisDiameterPx = 0f),
            rightEye = good.rightEye!!.copy(irisDiameterPx = 0f))
        monitor.update(missing, 720, 1280, 1_033, 600f)
        assertNull(monitor.snapshot(1_033).distanceCm)
        monitor.update(good, 720, 1280, 1_066, 600f)
        assertEquals(35.1f, monitor.snapshot(1_066).distanceCm!!, 0.1f)
    }

    /** 眼裂宽 1、上下各偏 h 的 6 点，EAR = 2h。 */
    private fun eye(ear: Float, label: String) = EyeLandmarks(label, listOf(
        Point2f(0f, 0f), Point2f(0.3f, -ear / 2), Point2f(0.7f, -ear / 2),
        Point2f(1f, 0f), Point2f(0.7f, ear / 2), Point2f(0.3f, ear / 2)), emptyList(), 20f)

    private fun face(ear: Float) = FaceMetrics(BoundingBox(0f, 0f, 1f, 1f), eye(ear, "LEFT"), eye(ear, "RIGHT"))

    @Test fun countsBlinksWithTheDryEyeRuleAndKeepsAWindow() {
        val monitor = LiveEyeMonitor(windowMs = 2_000)
        var t = 0L
        repeat(30) { monitor.update(face(0.3f), 720, 1280, t); t += 33 }
        assertTrue(monitor.snapshot(t).ready)
        // 闭眼 3 帧（约 100 ms）后睁开：记一次
        repeat(3) { monitor.update(face(0.05f), 720, 1280, t); t += 33 }
        assertTrue(monitor.snapshot(t).closed)
        monitor.update(face(0.3f), 720, 1280, t)
        val afterBlink = monitor.snapshot(t)
        assertEquals(1, afterBlink.blinkCount)
        assertEquals(listOf(t), afterBlink.blinkTimesMs)
        assertEquals(99L, afterBlink.lastClosedMs)
        assertFalse(afterBlink.closed)
        // 窗口只留最近 2 秒，帧率按最近 1 秒计
        t += 33
        repeat(90) { monitor.update(face(0.3f), 720, 1280, t); t += 33 }
        val later = monitor.snapshot(t)
        assertTrue(later.samples.first().timeMs >= later.samples.last().timeMs - 2_000)
        assertTrue(later.blinkTimesMs.isEmpty(), "眨眼已移出曲线窗口")
        assertEquals(1, later.blinksLastMinute)
        assertTrue(later.fps in 29f..31f)
    }

    @Test fun summarisesTheSessionForEyeCare() {
        val monitor = LiveEyeMonitor()
        // 虹膜 20 px、焦距 600 px → 11.7 × 600 / 20 / 10 = 35.1 cm
        val focal = 600f
        var t = 0L
        repeat(30) { monitor.update(face(0.3f), 720, 1280, t, focal); t += 33 }
        assertNull(monitor.session(), "不足 20 秒不计入统计")
        // 约 30 秒里眨 6 次 → 约 12 次/分钟
        repeat(6) {
            repeat(3) { monitor.update(face(0.05f), 720, 1280, t, focal); t += 33 }
            repeat(150) { monitor.update(face(0.3f), 720, 1280, t, focal); t += 33 }
        }
        val session = monitor.session()!!
        assertEquals(6, session.blinks)
        assertTrue(session.blinksPerMinute in 11f..13f, "实际 ${session.blinksPerMinute}")
        assertEquals(35.1f, session.meanDistanceCm!!, 0.1f)
        assertEquals(0f, session.closeFraction)
        assertEquals(35.1f, monitor.snapshot(t).distanceCm!!, 0.1f)
        assertNull(session.meanHeadOffsetDeg, "没有头姿矩阵时不估计")
        // 中途看不到双眼的时段不计入时长
        repeat(300) { monitor.update(null, 720, 1280, t, focal); t += 33 }
        assertEquals(session.trackedMs, monitor.session()!!.trackedMs)
        // 后台长时间检测时分段记账：取出后从零开始下一段，界面累计次数不清
        assertEquals(6, monitor.takeSession()!!.blinks)
        assertNull(monitor.session(), "刚分段，新一段还没有数据")
        assertEquals(6, monitor.snapshot(t).blinkCount)
        repeat(3) { monitor.update(face(0.05f), 720, 1280, t, focal); t += 33 }
        repeat(700) { monitor.update(face(0.3f), 720, 1280, t, focal); t += 33 }
        assertEquals(1, monitor.session()!!.blinks)
    }

    @Test fun reportsMissingEyesAndStaleCamera() {
        val monitor = LiveEyeMonitor()
        assertTrue(monitor.snapshot(0).waiting)
        monitor.update(null, 720, 1280, 1_000)
        val noFace = monitor.snapshot(1_100)
        assertFalse(noFace.faceFound); assertFalse(noFace.eyesFound); assertNull(noFace.ear)
        assertFalse(noFace.stale)
        assertTrue(monitor.snapshot(1_000 + LiveEyeMonitor.STALE_MS + 1).stale, "超过 1.5 秒没有新帧视为画面中断")
        monitor.reset()
        assertTrue(monitor.snapshot(5_000).waiting)
    }
}
