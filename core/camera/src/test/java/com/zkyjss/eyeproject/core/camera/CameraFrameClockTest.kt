package com.zkyjss.eyeproject.core.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CameraFrameClockTest {
    @Test fun alignsUptimeOrRealtimeBeforeMatchingExposure() {
        val clock = CameraFrameClock()
        val elapsed = 9_000_000_000L
        val uptime = 5_000_000_000L
        val expected = elapsed - 48_000_000L
        assertEquals(expected, clock.exposureStartNanos(uptime - 48_000_000L, elapsed, uptime))
        assertEquals(expected, clock.exposureStartNanos(expected, elapsed, uptime))
        assertNull(clock.exposureStartNanos(0L, elapsed, uptime))
        assertNull(clock.exposureStartNanos(1_000_000L, elapsed, uptime))
        clock.realtime = true
        assertEquals(expected, clock.exposureStartNanos(expected, elapsed, uptime))
        assertNull(clock.exposureStartNanos(uptime - 48_000_000L, elapsed, uptime))
        assertNull(clock.exposureStartNanos(elapsed + 10_000_000L, elapsed, uptime))
    }

    @Test fun exposureIsMatchedByExactSensorTimestampAndExpires() {
        val clock = CameraFrameClock()
        clock.recordExposure(10, 20)
        clock.recordExposure(11, 30)
        assertEquals(20L, clock.takeExposure(10))
        assertNull(clock.takeExposure(10))
        for (i in 12L..55L) clock.recordExposure(i, i)
        assertNull(clock.takeExposure(11))
        assertEquals(55L, clock.takeExposure(55))
    }
}
