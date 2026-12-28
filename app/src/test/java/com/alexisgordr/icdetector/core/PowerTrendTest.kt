package com.alexisgordr.icdetector.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 3.2.0 — The H14 power trend is the trend of ONE cell, the one being left. */
class PowerTrendTest {

    @Test fun `readings of one cell come back oldest first`() {
        val t = PowerTrend()
        listOf(-60, -68, -78, -86).forEach { t.record("A", it) }
        assertEquals(listOf(-60, -68, -78, -86), t.beforeChange())
        assertTrue("driving into a garage is still a falling signal", BandDowngradeRule.isSignalDegrading(t.beforeChange()))
    }

    @Test fun `only the trailing run of the last cell counts`() {
        val t = PowerTrend()
        t.record("A", -60); t.record("A", -61); t.record("B", -90); t.record("B", -91)
        assertEquals(listOf(-90, -91), t.beforeChange())
    }

    @Test fun `bouncing between two cells is not a falling signal`() {
        val t = PowerTrend()
        listOf("B" to -70, "A" to -80, "B" to -70, "A" to -80).forEach { (cell, dbm) -> t.record(cell, dbm) }
        assertEquals(listOf(-80), t.beforeChange())
        assertFalse(BandDowngradeRule.isSignalDegrading(t.beforeChange()))
        // What the service used to pass: the powers of both cells, read as a fall.
        assertTrue(BandDowngradeRule.isSignalDegrading(listOf(-70, -80, -70, -80)))
    }

    @Test fun `it keeps the last six readings`() {
        val t = PowerTrend()
        (1..9).forEach { t.record("A", -60 - it) }
        assertEquals(listOf(-64, -65, -66, -67, -68, -69), t.beforeChange())
        assertEquals(6, PowerTrend.CAPACITY)
    }

    @Test fun `invalid powers are skipped and clear empties it`() {
        val t = PowerTrend()
        t.record("A", Int.MAX_VALUE); t.record("A", -999)
        assertEquals(emptyList<Int>(), t.beforeChange())
        t.record("A", -80)
        t.clear()
        assertEquals(emptyList<Int>(), t.beforeChange())
    }
}
