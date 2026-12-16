package com.zkyjss.eyeproject.strabismuslab

import com.zkyjss.eyeproject.core.model.Point2f
import com.zkyjss.eyeproject.core.model.ReflexCandidate
import kotlin.test.*

class CoverGlintTrackTest {
    private val track = CoverGlintTrack()
    private val center = Point2f(100f, 100f)

    private fun peak(x: Float, y: Float, q: Float) = ReflexCandidate(
        Point2f(100f+x, 100f+y), 26f, 90f, q, 9f, 3f, .75f)

    private fun select(t: Long, vararg peaks: ReflexCandidate) =
        track.select(t, center, 100f, .0, -.2, peaks.toList())

    @Test fun favorsTheSameSourceAndDoesNotFillOcclusions() {
        val real = peak(4f, -9f, .38f)
        val lamp = peak(-10f, -18f, .47f)
        assertEquals(real, select(0, lamp, real))
        assertNull(select(33, peak(-13f, -19f, .45f)))
        assertNull(select(66))
        val moved = peak(1f, -10f, .21f)
        assertEquals(moved, select(100, lamp, moved))
        assertNull(select(100, real))
        assertNull(select(133, peak(0f, -10f, .2f).copy(snr = 2f)))
        assertNull(select(165, peak(0f, -10f, .2f).copy(shapeScore = .2f)))
    }

    @Test fun ambiguousOrRemoteWeakEvidenceCannotAcquireLock() {
        assertNull(select(0, peak(3f,-10f,.30f),peak(-3f,-10f,.30f)))
        assertNull(select(33, peak(11f,-10f,.25f)))
        assertNull(select(65, peak(0f, -10f, .5f).copy(contrast = 0f)))
        assertNull(select(100, peak(Float.NaN, -10f, .5f)))
        assertNull(track.select(150,center,100f,Double.NaN,0.0,listOf(peak(0f,-10f,.5f))))
    }

    @Test fun movementIsMeasuredNotSnappedAndPhoneTranslationIsRemoved() {
        val start = peak(-6f,-10f,.43f)
        val end = peak(6f,-10f,.46f)
        assertEquals(start, select(10, start))
        assertNull(select(43, end))
        assertNotNull(select(76, peak(0f,-10f,.43f)))
        assertEquals(end, select(109, end))
        val translated = end.copy(point = Point2f(232f, 180f))
        assertEquals(translated, track.select(140, Point2f(220f,200f), 200f, 0.0,-.2,listOf(translated)))
        assertEquals(start, select(400, start))
        track.clear()
        assertEquals(end, select(0, end))
    }
}
