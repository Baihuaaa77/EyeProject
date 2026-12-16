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
                    run.add(ms+dt,ms+dt,left,signal,if (left) 3.0 else 5.0)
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
        assertEquals(2,(0 until 15).map { CodedCover.intensity(it) }.distinct().size)
        assertTrue((0 until 15).all { CodedCover.intensity(it)>0 })
    }
}
