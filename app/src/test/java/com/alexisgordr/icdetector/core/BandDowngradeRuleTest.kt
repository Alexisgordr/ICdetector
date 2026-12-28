package com.alexisgordr.icdetector.core

import com.alexisgordr.icdetector.core.BandDowngradeRule.Outcome
import com.alexisgordr.icdetector.models.CellData
import com.alexisgordr.icdetector.models.HeuristicStatus
import com.alexisgordr.icdetector.models.RadioTech
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 3.2.0 (#56) — H14 as a pure rule: every outcome, for LTE and for 5G SA, and the proof that the
 * analyzer reports exactly what the rule decides (the extraction changed no result).
 */
class BandDowngradeRuleTest {

    private fun lte(cid: String = "79496980", dbm: Int = -75, arfcn: Int? = 6400, band: Int? = null) = CellData(
        isRegistered = true, networkType = "4G LTE", cellId = cid, mnc = "07", tac = "31601",
        dbm = dbm, mcc = "214", radioTech = RadioTech.LTE, arfcn = arfcn, band = band
    )

    private fun nr(dbm: Int = -75, arfcn: Int? = 152_600) = CellData(   // 763 MHz, n28 (low)
        isRegistered = true, networkType = "5G NR", cellId = "4660000001", mnc = "07", tac = "31601",
        dbm = dbm, mcc = "214", radioTech = RadioTech.NR, arfcn = arfcn
    )

    private fun lteOutcome(
        active: CellData = lte(), previousBand: Int? = 3, previousDbm: Int? = -80,
        site: String? = null, recent: List<Int> = emptyList()
    ) = BandDowngradeRule.evaluateLte(active, previousBand, previousDbm, site, recent)

    // ---------------------------------------------------------------- LTE

    @Test fun `LTE - high band to low band with a stronger new cell fails`() {
        val r = lteOutcome()
        assertEquals(Outcome.FAILED, r.outcome)
        val from = BandPlan.approxFreqMhz(3); val to = BandPlan.approxFreqMhz(20)
        assertEquals("Downgrade de banda forzado (${from}MHz→${to}MHz, B3→B20)", r.failReason)
        assertTrue(r.outcome.failed)
        assertTrue(r.outcome.evaluated)
    }

    @Test fun `LTE - without previous band, previous power or channel it is not evaluated`() {
        assertEquals(Outcome.NOT_EVALUATED, lteOutcome(previousBand = null).outcome)
        assertEquals(Outcome.NOT_EVALUATED, lteOutcome(previousDbm = null).outcome)
        assertEquals(Outcome.NOT_EVALUATED, lteOutcome(active = lte(arfcn = null)).outcome)
        assertFalse(Outcome.NOT_EVALUATED.evaluated)
        assertNull(lteOutcome(previousBand = null).failReason)
    }

    @Test fun `LTE - the band field of the cell wins over the channel`() {
        // No channel, but the modem gave the band: still evaluated.
        assertEquals(Outcome.FAILED, lteOutcome(active = lte(arfcn = null, band = 20)).outcome)
    }

    @Test fun `LTE - a step that is not high to low is not a downgrade`() {
        assertEquals(Outcome.NOT_A_DOWNGRADE, lteOutcome(previousBand = 20).outcome)              // low -> low
        assertEquals(Outcome.NOT_A_DOWNGRADE, lteOutcome(active = lte(arfcn = 2850)).outcome)     // high -> high (B7)
        assertEquals(Outcome.NOT_A_DOWNGRADE, lteOutcome(active = lte(arfcn = 1301), previousBand = 20).outcome) // low -> high
        assertTrue(Outcome.NOT_A_DOWNGRADE.evaluated)
        assertFalse(Outcome.NOT_A_DOWNGRADE.failed)
    }

    @Test fun `LTE - previous cell already weak`() {
        assertEquals(Outcome.PREVIOUS_WEAK, lteOutcome(previousDbm = -91).outcome)
        // Boundary: -90 still counts as strong.
        assertEquals(Outcome.FAILED, lteOutcome(active = lte(dbm = -90), previousDbm = -90).outcome)
    }

    @Test fun `LTE - new cell weak in absolute terms`() {
        assertEquals(Outcome.NEW_WEAK, lteOutcome(active = lte(dbm = -96), previousDbm = -80).outcome)
    }

    @Test fun `LTE - new cell weaker than the previous one is a coverage fallback`() {
        assertEquals(Outcome.COVERAGE_FALLBACK, lteOutcome(active = lte(dbm = -85), previousDbm = -80).outcome)
        // Boundary: equal power is not a fallback.
        assertEquals(Outcome.FAILED, lteOutcome(active = lte(dbm = -80), previousDbm = -80).outcome)
        // Boundary of the absolute floor: -95 is still strong, so with a previous -90 it is a fallback, not NEW_WEAK.
        assertEquals(Outcome.COVERAGE_FALLBACK, lteOutcome(active = lte(dbm = -95), previousDbm = -90).outcome)
    }

    @Test fun `LTE - signal that was falling step by step`() {
        assertEquals(Outcome.DEGRADING, lteOutcome(active = lte(dbm = -70), previousDbm = -86, recent = listOf(-60, -68, -78, -86)).outcome)
    }

    @Test fun `LTE - same eNodeB is exempt, another eNodeB is not`() {
        val high = lte(cid = "79362070", arfcn = 1301)          // eNodeB 310008
        val sibling = lte(cid = "79362069", arfcn = 6400)       // same eNodeB, B20
        val other = lte(cid = "79496980", arfcn = 6400)         // eNodeB 310535
        assertEquals(Outcome.SAME_SITE, lteOutcome(active = sibling, site = LteSite.key(high)).outcome)
        assertEquals(Outcome.FAILED, lteOutcome(active = other, site = LteSite.key(high)).outcome)
        assertEquals("an unknown previous site exempts nothing", Outcome.FAILED, lteOutcome(active = sibling, site = null).outcome)
    }

    @Test fun `when several exemptions hold the reported one follows a fixed order`() {
        // Weak before, weak now, weaker than before, degrading and same site: PREVIOUS_WEAK is reported.
        val high = lte(cid = "79362070", arfcn = 1301)
        val all = lteOutcome(
            active = lte(cid = "79362069", dbm = -110), previousDbm = -100,
            site = LteSite.key(high), recent = listOf(-70, -80, -90, -100)
        )
        assertEquals(Outcome.PREVIOUS_WEAK, all.outcome)
        // Without the first one, the next in order.
        assertEquals(Outcome.NEW_WEAK, lteOutcome(active = lte(dbm = -110), previousDbm = -80).outcome)
    }

    @Test fun `LTE rule does not judge another technology`() {
        assertEquals(Outcome.NOT_EVALUATED, BandDowngradeRule.evaluateLte(nr(), 3, -80, null, emptyList()).outcome)
        val unknownTech = lte().copy(radioTech = RadioTech.UNKNOWN)
        assertEquals(Outcome.NOT_EVALUATED, BandDowngradeRule.evaluate(unknownTech, 3, -80, null, null, emptyList()).outcome)
        val gsm = lte().copy(radioTech = RadioTech.GSM)
        assertEquals(Outcome.NOT_EVALUATED, BandDowngradeRule.evaluate(gsm, 3, -80, null, null, emptyList()).outcome)
    }

    // ---------------------------------------------------------------- NR (5G SA)

    private val nrHigh = 636_666   // 3549.99 MHz, n78

    @Test fun `NR - high to low with a stronger new cell fails`() {
        val r = BandDowngradeRule.evaluateNr(nr(), nrHigh, -80, emptyList())
        assertEquals(Outcome.FAILED, r.outcome)
        assertTrue(r.failReason!!.startsWith("${BandDowngradeRule.REASON_PREFIX} (5G "))
    }

    @Test fun `NR - missing context is not evaluated and other steps are not downgrades`() {
        assertEquals(Outcome.NOT_EVALUATED, BandDowngradeRule.evaluateNr(nr(), null, -80, emptyList()).outcome)
        assertEquals(Outcome.NOT_EVALUATED, BandDowngradeRule.evaluateNr(nr(), nrHigh, null, emptyList()).outcome)
        assertEquals(Outcome.NOT_EVALUATED, BandDowngradeRule.evaluateNr(nr(arfcn = null), nrHigh, -80, emptyList()).outcome)
        assertEquals(Outcome.NOT_A_DOWNGRADE, BandDowngradeRule.evaluateNr(nr(arfcn = nrHigh), 152_600, -80, emptyList()).outcome)
        assertEquals(Outcome.NOT_EVALUATED, BandDowngradeRule.evaluateNr(lte(), nrHigh, -80, emptyList()).outcome)
    }

    @Test fun `NR - same exemptions as LTE except the base station`() {
        assertEquals(Outcome.PREVIOUS_WEAK, BandDowngradeRule.evaluateNr(nr(), nrHigh, -91, emptyList()).outcome)
        assertEquals(Outcome.NEW_WEAK, BandDowngradeRule.evaluateNr(nr(dbm = -96), nrHigh, -80, emptyList()).outcome)
        assertEquals(Outcome.COVERAGE_FALLBACK, BandDowngradeRule.evaluateNr(nr(dbm = -85), nrHigh, -80, emptyList()).outcome)
        assertEquals(Outcome.DEGRADING, BandDowngradeRule.evaluateNr(nr(dbm = -70), nrHigh, -86, listOf(-60, -68, -78, -86)).outcome)
        // evaluate() dispatches by technology and never applies the LTE site exemption to NR.
        assertEquals(Outcome.FAILED, BandDowngradeRule.evaluate(nr(), 3, -80, "214-07-310008", nrHigh, emptyList()).outcome)
    }

    // ---------------------------------------------------------------- signal trend

    @Test fun `isSignalDegrading needs four readings and a real drop`() {
        assertFalse(BandDowngradeRule.isSignalDegrading(emptyList()))
        assertFalse(BandDowngradeRule.isSignalDegrading(listOf(-60, -70, -80)))
        assertTrue(BandDowngradeRule.isSignalDegrading(listOf(-60, -68, -78, -86)))
        assertFalse("flat", BandDowngradeRule.isSignalDegrading(listOf(-80, -81, -80, -81)))
        assertFalse("rising", BandDowngradeRule.isSignalDegrading(listOf(-90, -85, -80, -75)))
        assertTrue("only the last four count", BandDowngradeRule.isSignalDegrading(listOf(-90, -90, -60, -68, -78, -86)))
        assertFalse("a drop of less than 6 dB is noise", BandDowngradeRule.isSignalDegrading(listOf(-80, -81, -82, -84)))
    }

    // ---------------------------------------------------------------- the analyzer reports the rule

    @Test fun `the analyzer status, reason and penalty are those of the rule`() {
        data class Case(val active: CellData, val band: Int?, val dbm: Int?, val site: String?, val nrArfcn: Int?, val recent: List<Int>)
        val high = lte(cid = "79362070", arfcn = 1301)
        val cases = listOf(
            Case(lte(), 3, -80, null, null, emptyList()),                                  // FAILED
            Case(lte(), null, -80, null, null, emptyList()),                               // NOT_EVALUATED
            Case(lte(), 20, -80, null, null, emptyList()),                                 // NOT_A_DOWNGRADE
            Case(lte(dbm = -85), 3, -80, null, null, emptyList()),                         // COVERAGE_FALLBACK
            Case(lte(dbm = -96), 3, -80, null, null, emptyList()),                         // NEW_WEAK
            Case(lte(), 3, -91, null, null, emptyList()),                                  // PREVIOUS_WEAK
            Case(lte(dbm = -70), 3, -86, null, null, listOf(-60, -68, -78, -86)),          // DEGRADING
            Case(lte(cid = "79362069"), 3, -80, LteSite.key(high), null, emptyList()),     // SAME_SITE
            Case(nr(), null, -80, null, nrHigh, emptyList()),                              // NR FAILED
            Case(nr(dbm = -85), null, -80, null, nrHigh, emptyList()),                     // NR COVERAGE_FALLBACK
            Case(nr(), null, -80, null, null, emptyList())                                 // NR NOT_EVALUATED
        )
        val seen = HashSet<Outcome>()
        cases.forEach { c ->
            val rule = BandDowngradeRule.evaluate(c.active, c.band, c.dbm, c.site, c.nrArfcn, c.recent)
            seen += rule.outcome
            val analyzed = ThreatAnalyzer.analyzeThreats(
                active = c.active, neighbors = emptyList(), cellChangeHistory = emptyList(), currentLocation = null,
                previousBand = c.band, previousDbm = c.dbm, previousBandSite = c.site,
                previousNrArfcn = c.nrArfcn, recentRegisteredDbm = c.recent,
                // No neighbours here: keep H1 out so the score isolates H14.
                neighbourReporting = NeighbourReportingSanity.Verdict.NO_NEIGHBOURS
            )
            val expected = when {
                rule.outcome.failed -> HeuristicStatus.FAILED
                rule.outcome.evaluated -> HeuristicStatus.PASSED
                else -> HeuristicStatus.NOT_EVALUATED
            }
            assertEquals("status for ${rule.outcome}", expected, analyzed.heuristicReport.bandDowngrade)
            assertEquals("score for ${rule.outcome}", if (rule.outcome.failed) 100 - BandDowngradeRule.PENALTY else 100, analyzed.securityScore)
            if (rule.outcome.failed) assertTrue(analyzed.suspiciousReason.orEmpty().contains(rule.failReason!!))
        }
        assertEquals("every outcome is covered", Outcome.values().toSet(), seen)
        assertEquals(25, BandDowngradeRule.PENALTY)
        // Stored rows and tools/check_export.py match on this text: it must not change.
        assertEquals("Downgrade de banda forzado", BandDowngradeRule.REASON_PREFIX)
    }
}
