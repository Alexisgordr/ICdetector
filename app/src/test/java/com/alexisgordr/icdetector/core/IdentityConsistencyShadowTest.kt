package com.alexisgordr.icdetector.core

import com.alexisgordr.icdetector.core.CellBandwidthConsistency.BandwidthSighting
import com.alexisgordr.icdetector.core.CellTacConsistency.TacSighting
import com.alexisgordr.icdetector.core.IdentityConsistencyShadow.Reading
import com.alexisgordr.icdetector.models.RadioTech
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 3.2.1 — What the shadow writes, and how often it reads the history. Invented identities. */
class IdentityConsistencyShadowTest {

    private val home = Reading("214", "07", "40000", "8000001", RadioTech.LTE, 1301, 20_000, rfSettled = true)
    private val homeTacs = listOf(TacSighting("40000", 2_600, 60))
    private val homeWidths = listOf(BandwidthSighting(20_000, 2_600, 60))

    private class Run(val tacs: List<TacSighting>, val widths: List<BandwidthSighting>) {
        val shadow = IdentityConsistencyShadow()
        var tacReads = 0; var widthReads = 0; var widthChannel: Int? = null
        fun see(r: Reading, at: Long = 1_790_000_000_000L) =
            shadow.observe(r, { tacReads++; tacs }, { ch -> widthReads++; widthChannel = ch; widths }, nowWallMs = at)
    }

    @Test fun `the home cell writes nothing`() {
        val run = Run(homeTacs, homeWidths)
        val o = run.see(home)
        assertTrue(o.newLines.isEmpty())
        assertEquals(CellTacConsistency.Verdict.CONSISTENT, o.tac.verdict)
        assertEquals(CellBandwidthConsistency.Verdict.CONSISTENT, o.bandwidth.verdict)
        assertEquals(1301, run.widthChannel)
    }

    @Test fun `everything copied but the TAC writes one line once`() {
        // The copy is a new identity for the engine: it has no bandwidth history of its own.
        val run = Run(homeTacs, emptyList())
        val copy = home.copy(tac = "40001")
        assertEquals(
            listOf("misma celda con otro TAC: ahora 40001, habitual 40000 (en sombra, no puntúa)"),
            run.see(copy).newLines
        )
        repeat(5) { assertTrue(run.see(copy).newLines.isEmpty()) }
        assertEquals("the history is read once for the same reading", 1, run.tacReads)
        assertEquals(1, run.widthReads)
        assertTrue("the verdict is still there on repeated readings", run.see(copy).tac.anomalous)
    }

    @Test fun `a copied cell at 5 MHz writes the bandwidth line`() {
        val run = Run(homeTacs, homeWidths)
        assertEquals(
            listOf("celda conocida con otro ancho de banda: ahora 5 MHz, habitual 20 MHz (en sombra, no puntúa)"),
            run.see(home.copy(bandwidthKhz = 5_000)).newLines
        )
    }

    @Test fun `capture and release - the line is written again on the next visit`() {
        val run = Run(homeTacs, emptyList())
        val copy = home.copy(tac = "40001")
        assertEquals(1, run.see(copy).newLines.size)
        assertTrue(run.see(home).newLines.isEmpty())
        assertEquals(1, run.see(copy).newLines.size)
        assertEquals(3, run.tacReads)
    }

    @Test fun `an unsettled reading is marked for the TAC and not judged for the bandwidth`() {
        val run = Run(homeTacs, homeWidths)
        val o = run.see(home.copy(tac = "40001", bandwidthKhz = 5_000, rfSettled = false))
        assertEquals(listOf("misma celda con otro TAC: ahora 40001, habitual 40000 [lectura sin asentar] (en sombra, no puntúa)"), o.newLines)
        assertEquals(CellBandwidthConsistency.Verdict.UNSETTLED, o.bandwidth.verdict)
        assertEquals("no bandwidth history is read for an unsettled reading", 0, run.widthReads)
        // Once settled it is a different reading: judged again, and the line without the mark is new.
        val settled = run.see(home.copy(tac = "40001", bandwidthKhz = 5_000, rfSettled = true))
        assertEquals(2, settled.newLines.size)
    }

    @Test fun `nothing is read when there is nothing to compare`() {
        val run = Run(homeTacs, homeWidths)
        run.see(home.copy(tac = "N/A", bandwidthKhz = null))
        run.see(home.copy(cellId = "N/A"))
        run.see(home.copy(radio = RadioTech.NR, tac = " "))
        assertEquals(0, run.tacReads); assertEquals(0, run.widthReads)
        // No channel: the TAC is still judged, the bandwidth has no reference.
        val o = run.see(home.copy(channel = null, bandwidthKhz = 5_000))
        assertEquals(1, run.tacReads); assertEquals(0, run.widthReads)
        assertEquals(CellBandwidthConsistency.Verdict.NO_REFERENCE, o.bandwidth.verdict)
        assertFalse(o.bandwidth.anomalous)
    }

    @Test fun `both anomalies at once give two lines and only the new one is repeated`() {
        val run = Run(listOf(TacSighting("40000", 2_600, 60)), homeWidths)
        val both = run.see(home.copy(tac = "40001", bandwidthKhz = 5_000))
        assertEquals(2, both.newLines.size)
        // Same cell, the bandwidth changes again: the TAC line is not written twice.
        val next = run.see(home.copy(tac = "40001", bandwidthKhz = 10_000))
        assertEquals(listOf("celda conocida con otro ancho de banda: ahora 10 MHz, habitual 20 MHz (en sombra, no puntúa)"), next.newLines)
    }

    @Test fun `reset makes the same reading be judged and written again`() {
        val run = Run(homeTacs, emptyList())
        val copy = home.copy(tac = "40001")
        run.see(copy); run.shadow.reset()
        assertEquals(1, run.see(copy).newLines.size)
        assertEquals(2, run.tacReads)
    }

    @Test fun `each new line comes with what backs it`() {
        val run = Run(homeTacs, homeWidths)
        val o = run.see(home.copy(tac = "40001", bandwidthKhz = 5_000))
        assertEquals(o.newLines.size, o.newEvidence.size)
        val (tac, width) = o.newEvidence
        val cell = IdentitySignalEvidence.Cell("214", "07", "40001", "8000001", "LTE", 1301)
        assertEquals(IdentitySignalEvidence(IdentitySignalEvidence.Kind.TAC, "40001", "40000", 2_600, 60, rfSettled = true, cell = cell, readingWallMs = 1_790_000_000_000L), tac)
        assertEquals(IdentitySignalEvidence(IdentitySignalEvidence.Kind.BANDWIDTH_KHZ, "5000", "20000", 2_600, 60, rfSettled = true, cell = cell, readingWallMs = 1_790_000_000_000L), width)
        // Nothing new on a repeated reading, and only the new one when one of the two changes.
        assertTrue(run.see(home.copy(tac = "40001", bandwidthKhz = 5_000)).newEvidence.isEmpty())
        val next = run.see(home.copy(tac = "40001", bandwidthKhz = 10_000))
        assertEquals(listOf(IdentitySignalEvidence.Kind.BANDWIDTH_KHZ), next.newEvidence.map { it.kind })
        assertEquals("10000", next.newEvidence.single().seen)
        assertTrue(run.see(home).newEvidence.isEmpty())
    }

    @Test fun `the evidence names the cell and the time of its own reading, whatever comes next`() {
        val run = Run(
            listOf(TacSighting("40000", 2_600, 60, "2026-10-24 09:00:00", "2026-12-31 12:44:00"), TacSighting("40001", 2, 1)),
            emptyList()
        )
        val visit = run.see(home.copy(tac = "40001", channel = 2850), at = 1_790_000_005_000L).newEvidence.single()
        // Back home at once: nothing new, and the evidence of the visit is not rewritten.
        assertTrue(run.see(home, at = 1_790_000_008_000L).newEvidence.isEmpty())
        assertEquals(IdentitySignalEvidence.Cell("214", "07", "40001", "8000001", "LTE", 2850), visit.cell)
        assertEquals(1_790_000_005_000L, visit.readingWallMs)
        assertEquals("no monotonic time given, none invented", null, visit.readingElapsedMs)
        val timed = IdentityConsistencyShadow().observe(home.copy(tac = "40001"), { homeTacs }, { emptyList() }, nowWallMs = 5L, nowElapsedMs = 777L)
        assertEquals(777L, timed.newEvidence.single().readingElapsedMs)
        assertEquals("the new TAC had been seen twice", 2, visit.seenObservations)
        assertEquals("2026-10-24 09:00:00" to "2026-12-31 12:44:00", visit.usualFirstSeen to visit.usualLastSeen)
        // The time is not part of the comparison: the same reading later is not a new line.
        val again = Run(homeTacs, emptyList())
        assertEquals(1, again.see(home.copy(tac = "40001"), at = 1L).newLines.size)
        assertTrue(again.see(home.copy(tac = "40001"), at = 999_999L).newLines.isEmpty())
        assertEquals(1, again.tacReads)
    }

    @Test fun `two different cells with the same discrepancy are two signals`() {
        // Cell A and then cell B, both known under TAC 40000 and both now under 40001: the words are
        // identical, the cells are not. Until this fix the second one was dropped as a repetition.
        val run = Run(homeTacs, emptyList())
        val a = run.see(home.copy(tac = "40001"))
        val b = run.see(home.copy(tac = "40001", cellId = "8000002"))
        assertEquals(a.newLines, b.newLines)
        assertEquals("the second cell is reported too", 1, b.newLines.size)
        assertEquals(listOf("8000001", "8000002"), (a.newEvidence + b.newEvidence).map { it.cell.cellId })
        // Same for the bandwidth: same words, another cell.
        val widths = Run(homeTacs, homeWidths)
        assertEquals(1, widths.see(home.copy(bandwidthKhz = 5_000)).newEvidence.size)
        assertEquals(1, widths.see(home.copy(bandwidthKhz = 5_000, cellId = "8000002")).newEvidence.size)
        // And the same cell on another channel is another reading of another carrier.
        assertEquals(1, widths.see(home.copy(bandwidthKhz = 5_000, cellId = "8000002", channel = 2850)).newEvidence.size)
        // The same cell, unchanged, is still written once.
        assertTrue(widths.see(home.copy(bandwidthKhz = 5_000, cellId = "8000002", channel = 2850)).newEvidence.isEmpty())
    }

    @Test fun `megahertz are written without a locale`() {
        assertEquals("20", IdentityConsistencyShadow.mhz(20_000))
        assertEquals("1.4", IdentityConsistencyShadow.mhz(1_400))
        assertEquals("5", IdentityConsistencyShadow.mhz(5_000))
        assertEquals("0", IdentityConsistencyShadow.mhz(0))
    }
}
