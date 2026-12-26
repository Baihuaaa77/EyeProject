package com.zkyjss.strabismusclinical

import org.junit.Assert.*
import org.junit.Test

class CaptureClockTest {
    @Test fun realtimeIsNeverRebased() {
        assertEquals(970L, CaptureClock.resolve(970, 1000, true, 800).sourceMs)
        assertNull(CaptureClock.resolve(170, 1000, true, 800).sourceMs)
    }

    @Test fun rebaseOnlyWithPlausibleSleepOffset() {
        val adjusted = CaptureClock.resolve(170, 1000, false, 800)
        assertEquals(170L, adjusted.rawMs)
        assertEquals(970L, adjusted.sourceMs)
        assertEquals("UNKNOWN_UPTIME_ESTIMATE", adjusted.basis)
        assertEquals(950L, CaptureClock.resolve(950, 1000, false, 30).sourceMs)
    }

    @Test fun lateMissingAndFutureFramesKeepRawOnly() {
        listOf(0L, -10L, 749L, 1001L).forEach {
            val stamp = CaptureClock.resolve(it, 1000, false, 0)
            assertEquals(it, stamp.rawMs)
            assertNull(stamp.sourceMs)
        }
        assertEquals(750L, CaptureClock.resolve(750, 1000, false, 0).sourceMs)
    }
}
