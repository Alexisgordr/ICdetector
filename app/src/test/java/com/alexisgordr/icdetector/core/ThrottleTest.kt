package com.alexisgordr.icdetector.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 3.2.1 (#68, point 6) — The throttle that does not stall when the clock goes back. */
class ThrottleTest {
    @Test fun `never done is due`() {
        assertTrue(Throttle.due(nowMs = 0L, lastMs = null, intervalMs = 60_000L))
        assertTrue(Throttle.due(nowMs = 5L, lastMs = null, intervalMs = 60_000L))
    }

    @Test fun `inside the interval is not due and the boundary is`() {
        assertFalse(Throttle.due(100_000L, 100_000L, 60_000L))
        assertFalse(Throttle.due(159_999L, 100_000L, 60_000L))
        assertTrue(Throttle.due(160_000L, 100_000L, 60_000L))
        assertTrue(Throttle.due(900_000L, 100_000L, 60_000L))
    }

    @Test fun `a clock that went back is due at once instead of waiting to catch up`() {
        assertTrue(Throttle.due(nowMs = 10_000L, lastMs = 3_600_000L, intervalMs = 2_000L))
        assertTrue(Throttle.due(nowMs = 3_599_999L, lastMs = 3_600_000L, intervalMs = 2_000L))
    }

    @Test fun `zero is an instant, not never - the first minute after boot on a monotonic clock`() {
        assertFalse(Throttle.due(nowMs = 30_000L, lastMs = 0L, intervalMs = 60_000L))
        assertTrue(Throttle.due(nowMs = 60_000L, lastMs = 0L, intervalMs = 60_000L))
    }

    @Test fun `a zero interval never holds`() {
        assertTrue(Throttle.due(5L, 5L, 0L))
    }
}
