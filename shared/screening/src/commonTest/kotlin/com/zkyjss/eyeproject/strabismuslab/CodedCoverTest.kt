package com.zkyjss.eyeproject.strabismuslab

import kotlin.math.*
import kotlin.test.*

class CodedCoverTest {
    @Test fun commonMotionCancelsAndTrueRelativeAngleSurvives() {
        fun prism(degrees: Double) = 100*tan(degrees*PI/180)
        val zero = HorizontalZero(prism(3.0),prism(5.0),0.0)
        for (common in -12..12) for (relative in listOf(-8.0,0.0,7.0)) {
            val left = 3.0 + common + relative
            val right = 5.0 - common
            assertEquals(prism(relative),zero.correct(prism(left+right))!!,1e-7)
        }
        assertNull(zero.correct(Double.NaN))
    }

    @Test fun actualTicksAndIndependentVisibleEyesRequired() {
        fun replay(mode: Int): CoverResult {
            val run = CodedCover()
            for (i in 0 until 96) {
                val ms = i * CodedCover.CHIP_MS
                if (mode != 2) run.display(ms,i)
                for (dt in listOf(20L,55L,90L)) for (left in listOf(false,true)) {
                    if ((i in 8..23 && !left) || (i in 56..71 && left)) continue
                    val signal = when {
                        mode == 1 || (mode == 5 && i in 8..23) -> 40.0
                        mode == 3 && i >= 48 -> if (CodedCover.high(i+3)) 92.0 else 42.0
                        CodedCover.high(i) -> 92.0
                        else -> 42.0
                    }
                    val angle = if (left) 3.0 else 5.0
                    run.add(ms+dt, ms+dt, left, signal / 1000,
                        if (CodedCover.slot(i) == 1) angle else 80.0,
                        if (CodedCover.slot(i) == 2) angle else 80.0)
                }
            }
            return run.finish(if (mode == 4) emptyList() else listOf(
                MonoHold(true,1000,3000),MonoHold(false,7000,9000)))
        }
        val ok = replay(0)
        assertTrue(ok.verified)
        assertEquals(3.0,ok.zero?.left)
        assertEquals(5.0,ok.zero?.right)
        for (mode in 1..5) assertNull(replay(mode).zero)
        assertEquals(setOf(1,2), (0 until 60).map { CodedCover.slot(it) }.toSet())
        assertEquals(0, CodedCover.slot(-1))
    }

    @Test fun exposureCrossingAChangeOfLampIsNeverAMeasurement() {
        val code = CodedCover()
        code.display(1000,3)
        code.display(1125,4)
        assertEquals(1,code.position(1090,40.0,.016))
        assertNull(code.position(1160,40.0,.016))
        assertNull(code.position(1170,40.0,.016))
        assertEquals(2,code.position(1190,40.0,.016))
        assertNull(code.position(1400,40.0,.016))
        code.clear()
        assertNull(code.position(1190,40.0,.016))
    }
}
