package com.alexisgordr.icdetector.core

import com.alexisgordr.icdetector.core.CellBandwidthConsistency.BandwidthSighting
import com.alexisgordr.icdetector.core.CellBandwidthConsistency.Verdict
import com.alexisgordr.icdetector.models.RadioTech
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 3.2.1 — A known LTE cell at another bandwidth. Invented histories. */
class CellBandwidthConsistencyTest {

    private val home = BandwidthSighting(20_000, observations = 2_600, days = 60)
    private fun judge(khz: Int?, vararg seen: BandwidthSighting, settled: Boolean = true, radio: RadioTech = RadioTech.LTE) =
        CellBandwidthConsistency.evaluate(radio, khz, settled, seen.toList())

    @Test fun `a cell at its usual bandwidth is consistent`() {
        val r = judge(20_000, home)
        assertEquals(Verdict.CONSISTENT, r.verdict)
        assertEquals(20_000, r.usualKhz)
        assertFalse(r.anomalous)
    }

    @Test fun `a copied cell sent by a 5 MHz transmitter is reported`() {
        // Devilray's commercial unit: identity, PCI and channel of the real cell, fixed at 5 MHz.
        val r = judge(5_000, home)
        assertEquals(Verdict.CHANGED, r.verdict)
        assertEquals(20_000, r.usualKhz)
        assertEquals("and the result says how much history backs it", 2_600 to 60, r.usualObservations to r.usualDays)
        assertTrue(r.anomalous)
    }

    @Test fun `it is not about 5 MHz - any width the cell never used is reported`() {
        for (khz in listOf(1_400, 3_000, 5_000, 10_000, 15_000)) assertTrue("$khz", judge(khz, home).anomalous)
        // A real 5 MHz cell copied at 20 MHz is reported just the same.
        assertTrue(judge(20_000, BandwidthSighting(5_000, 400, 20)).anomalous)
        assertFalse(judge(5_000, BandwidthSighting(5_000, 400, 20)).anomalous)
    }

    @Test fun `the mixed reading after a cell change is not judged`() {
        val r = judge(10_000, home, settled = false)
        assertEquals(Verdict.UNSETTLED, r.verdict)
        assertFalse(r.anomalous)
    }

    @Test fun `without enough history there is no reference`() {
        assertEquals(Verdict.NO_REFERENCE, judge(5_000).verdict)
        assertNull(judge(5_000).usualKhz)
        assertEquals(Verdict.NO_REFERENCE, judge(5_000, BandwidthSighting(20_000, 9, 4)).verdict)
        assertEquals(Verdict.NO_REFERENCE, judge(5_000, BandwidthSighting(20_000, 300, 1)).verdict)
        assertTrue(judge(5_000, BandwidthSighting(20_000, 10, 2)).anomalous)
    }

    @Test fun `a refarmed cell stops being reported once the new width is established`() {
        assertTrue(judge(10_000, home, BandwidthSighting(10_000, 9, 2)).anomalous)
        val r = judge(10_000, home, BandwidthSighting(10_000, 10, 2))
        assertEquals(Verdict.CONSISTENT, r.verdict)
        assertEquals(20_000, r.usualKhz)
    }

    @Test fun `the result says how far the new width is from being accepted and since when the usual one is known`() {
        val known = BandwidthSighting(20_000, 2_600, 60, firstSeen = "2026-10-24 09:00:00", lastSeen = "2026-12-31 12:44:00")
        val r = judge(5_000, known, BandwidthSighting(5_000, 7, 1))
        assertTrue(r.anomalous)
        assertEquals(7, r.currentObservations)
        assertEquals("2026-10-24 09:00:00" to "2026-12-31 12:44:00", r.usualFirstSeen to r.usualLastSeen)
        assertEquals(0, judge(5_000, known).currentObservations)
        assertEquals(2_600, judge(20_000, known).currentObservations)
    }

    @Test fun `only LTE with a reported and defined bandwidth is judged`() {
        assertEquals(Verdict.NOT_APPLICABLE, judge(null, home).verdict)
        assertEquals(Verdict.NOT_APPLICABLE, judge(7_000, home).verdict)
        assertEquals(Verdict.NOT_APPLICABLE, judge(0, home).verdict)
        for (radio in RadioTech.values().filter { it != RadioTech.LTE }) {
            assertEquals(radio.name, Verdict.NOT_APPLICABLE, judge(5_000, home, radio = radio).verdict)
        }
        // Not applicable comes before unsettled: nothing to wait for.
        assertEquals(Verdict.NOT_APPLICABLE, judge(null, home, settled = false).verdict)
    }

    @Test fun `an undefined width in the history is not a reference`() {
        assertEquals(Verdict.NO_REFERENCE, judge(5_000, BandwidthSighting(7_000, 900, 30)).verdict)
    }

    @Test fun `entries for the same width add up but their days do not`() {
        assertEquals(Verdict.CONSISTENT, judge(20_000, BandwidthSighting(20_000, 6, 2), BandwidthSighting(20_000, 4, 1)).verdict)
        assertEquals(Verdict.NO_REFERENCE, judge(5_000, BandwidthSighting(20_000, 6, 1), BandwidthSighting(20_000, 6, 1)).verdict)
        assertEquals(Verdict.NO_REFERENCE, judge(5_000, BandwidthSighting(20_000, -3, 9)).verdict)
    }

    @Test fun `the six LTE widths and no other`() {
        assertEquals(setOf(1_400, 3_000, 5_000, 10_000, 15_000, 20_000), CellBandwidthConsistency.LTE_BANDWIDTHS_KHZ)
    }
}
