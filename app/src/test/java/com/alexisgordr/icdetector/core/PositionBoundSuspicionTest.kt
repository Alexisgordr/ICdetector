package com.alexisgordr.icdetector.core

import com.alexisgordr.icdetector.models.CellData
import com.alexisgordr.icdetector.models.HeuristicReport
import com.alexisgordr.icdetector.models.HeuristicStatus.FAILED
import com.alexisgordr.icdetector.models.HeuristicStatus.PASSED
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 3.2.0 (#54) — A suspicion that rests only on the GPS position needs NEW positions to be confirmed.
 * Replays of the two field alarms at the level where they were decided: the temporal confirmation.
 */
class PositionBoundSuspicionTest {

    private fun suspicious(report: HeuristicReport, cid: String = "79362070") = CellData(
        isRegistered = true, networkType = "4G LTE", cellId = cid, mnc = "07", tac = "31601", dbm = -104, mcc = "214",
        isSuspicious = true, suspiciousReason = "Celda detectada a distancia anómala (> 25000m)", securityScore = 60,
        heuristicReport = report
    )
    private val clean = CellData(isRegistered = true, networkType = "4G LTE", cellId = "79362070", mnc = "07", tac = "31601", dbm = -104, mcc = "214")

    private val h11 = HeuristicReport(mobileCellId = FAILED, powerJump = PASSED)
    private val h16 = HeuristicReport(transitionCoherence = FAILED)
    private val h11AndH15 = HeuristicReport(mobileCellId = FAILED, rfStability = FAILED)

    private class Clock { var ms = 0L }
    private fun confirmation(clock: Clock) = TemporalConfidence(elapsedRealtimeMs = { clock.ms })

    /** Feeds [readings] ten seconds apart (screen off) and returns which ones were published as an alarm. */
    private fun run(readings: List<Pair<CellData, Long?>>): List<Boolean> {
        val clock = Clock()
        val confirmation = confirmation(clock)
        return readings.map { (cell, fix) ->
            clock.ms += 10_000
            confirmation.apply(cell, observationToken = clock.ms, positionFixToken = fix).isSuspicious
        }
    }

    // ------------------------------------------------------------------ what is position-bound

    @Test fun `H11 alone, H16 alone and both together are position-bound`() {
        assertTrue(PositionBoundSuspicion.isPositionBound(h11))
        assertTrue(PositionBoundSuspicion.isPositionBound(h16))
        assertTrue(PositionBoundSuspicion.isPositionBound(HeuristicReport(mobileCellId = FAILED, transitionCoherence = FAILED)))
    }

    @Test fun `any other failed evidence rule makes it more than a position`() {
        assertFalse(PositionBoundSuspicion.isPositionBound(h11AndH15))
        assertFalse(PositionBoundSuspicion.isPositionBound(HeuristicReport(mobileCellId = FAILED, powerJump = FAILED)))
        assertFalse(PositionBoundSuspicion.isPositionBound(HeuristicReport(powerJump = FAILED, ghostNeighbors = FAILED)))
        assertFalse("nothing failed", PositionBoundSuspicion.isPositionBound(HeuristicReport()))
    }

    @Test fun `a data-quality failure next to H11 does not count as evidence`() {
        // H8 (channel outside the 3GPP table) is a data-quality notice, not evidence.
        val report = HeuristicReport(mobileCellId = FAILED, arfcnSanity = FAILED)
        assertEquals(setOf(HeuristicCatalog.MOBILE_CELL_ID), PositionBoundSuspicion.failedEvidenceRules(report))
        assertTrue(PositionBoundSuspicion.isPositionBound(report))
    }

    @Test fun `the position rules are H11 and H16`() {
        assertEquals(setOf("H11", "H16"), PositionBoundSuspicion.POSITION_RULES.map { it.id }.toSet())
    }

    // ------------------------------------------------------------------ the field alarms

    @Test fun `2026-12-21 - one bogus fix read in three cycles no longer confirms an alarm`() {
        val bogusFix = 4_712_000L
        val published = run(List(6) { suspicious(h11) to bogusFix })
        assertEquals("before: confirmed on the third reading", List(6) { false }, published)
    }

    @Test fun `three different fixes that all say the same do confirm`() {
        val published = run(listOf(suspicious(h11) to 1_000L, suspicious(h11) to 16_000L, suspicious(h11) to 31_000L))
        assertEquals(listOf(false, false, true), published)
    }

    @Test fun `the same fix repeated between new ones neither advances nor breaks the streak`() {
        val published = run(listOf(
            suspicious(h11) to 1_000L, suspicious(h11) to 1_000L, suspicious(h11) to 16_000L,
            suspicious(h11) to 16_000L, suspicious(h11) to 31_000L
        ))
        assertEquals(listOf(false, false, false, false, true), published)
    }

    @Test fun `H16 alone follows the same rule`() {
        assertEquals(List(4) { false }, run(List(4) { suspicious(h16) to 9_000L }))
    }

    @Test fun `with another rule failing the confirmation counts readings as before`() {
        // H11 + H15: two strong rules, confirmed on the second reading even on one fix.
        assertEquals(listOf(false, true, true), run(List(3) { suspicious(h11AndH15) to 4_712_000L }))
    }

    @Test fun `without a fix identity nothing is held`() {
        // No position token (the caller does not know the fix): behaviour of 3.1.8.
        assertEquals(listOf(false, false, true), run(List(3) { suspicious(h11) to null }))
    }

    @Test fun `a clean reading resets the streak and the fix that counted`() {
        val published = run(listOf(
            suspicious(h11) to 1_000L, suspicious(h11) to 16_000L, clean to 16_000L,
            suspicious(h11) to 16_000L, suspicious(h11) to 16_000L, suspicious(h11) to 16_000L
        ))
        // After the clean reading the count starts again; the old fix counts once, not three times.
        assertEquals(List(6) { false }, published)
    }

    @Test fun `another cell starts its own count with the same fix`() {
        val clock = Clock(); val confirmation = confirmation(clock)
        fun feed(cell: CellData, fix: Long): Boolean { clock.ms += 10_000; return confirmation.apply(cell, clock.ms, positionFixToken = fix).isSuspicious }
        assertFalse(feed(suspicious(h11, "79362070"), 1_000L))
        assertFalse(feed(suspicious(h11, "79362070"), 16_000L))
        // Handover: the streak of the first cell is gone, and the same fix counts for the new one.
        assertFalse(feed(suspicious(h11, "79496980"), 16_000L))
        assertFalse(feed(suspicious(h11, "79496980"), 16_000L))
        assertFalse(feed(suspicious(h11, "79496980"), 31_000L))
        assertTrue(feed(suspicious(h11, "79496980"), 46_000L))
    }

    @Test fun `waitingForNewPosition tells the service to ask for a fix`() {
        val clock = Clock(); val confirmation = confirmation(clock)
        fun feed(cell: CellData, fix: Long?) { clock.ms += 10_000; confirmation.apply(cell, clock.ms, positionFixToken = fix) }
        feed(suspicious(h11), 1_000L)
        assertFalse("the first reading counted", confirmation.waitingForNewPosition)
        feed(suspicious(h11), 1_000L)
        assertTrue(confirmation.waitingForNewPosition)
        feed(suspicious(h11), 16_000L)
        assertFalse("a new fix arrived", confirmation.waitingForNewPosition)
        feed(suspicious(h11), 16_000L)
        assertTrue(confirmation.waitingForNewPosition)
        feed(clean, 16_000L)
        assertFalse(confirmation.waitingForNewPosition)
        feed(suspicious(h11), 16_000L); feed(suspicious(h11), 16_000L)
        assertTrue(confirmation.waitingForNewPosition)
        confirmation.reset()
        assertFalse(confirmation.waitingForNewPosition)
    }

    @Test fun `interrupt clears the fix that counted`() {
        val clock = Clock(); val confirmation = confirmation(clock)
        fun feed(fix: Long): Boolean { clock.ms += 10_000; return confirmation.apply(suspicious(h11), clock.ms, positionFixToken = fix).isSuspicious }
        feed(1_000L); feed(16_000L)
        confirmation.interrupt()
        // After a loss of service the same fix may count again, once.
        assertFalse(feed(16_000L)); assertFalse(feed(16_000L)); assertFalse(feed(31_000L)); assertTrue(feed(46_000L))
    }
}
