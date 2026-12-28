package com.alexisgordr.icdetector.core

import com.alexisgordr.icdetector.core.BandDowngradeRule.Outcome as Band
import com.alexisgordr.icdetector.core.ScenarioHarness.Companion.lte
import com.alexisgordr.icdetector.core.ScenarioHarness.Companion.lteNeighbour
import com.alexisgordr.icdetector.core.ScenarioHarness.Step
import com.alexisgordr.icdetector.models.HeuristicStatus
import com.alexisgordr.icdetector.models.RadioTech
import com.alexisgordr.icdetector.models.identityKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 3.2.0 (#56) — The harness itself: a bench is only worth what its runner does. */
class ScenarioHarnessTest {

    private val harness = ScenarioHarness()
    private val dead = listOf(lteNeighbour(-112), lteNeighbour(-115, pci = 301))
    private val live = listOf(lteNeighbour(-92), lteNeighbour(-97, pci = 301))
    /**
     * 3.2.0 (#44) — A suspicious reading needs two kinds of evidence: a dominant cell (H2 and H7, one
     * fact, 25 points) that also announces another country without roaming (H3, 30 points). Score 45.
     */
    private val suspicious = Step(lte(dbm = -60).copy(mcc = "208"), dead, service = ScenarioHarness.homeService("20801"))

    @Test fun `lte builds an LTE cell whose eNodeB can be read`() {
        val c = lte(cid = "79362070")
        assertEquals(RadioTech.LTE, c.radioTech)
        assertTrue(c.isRegistered)
        assertEquals("214-07-310008", LteSite.key(c))
        assertEquals(LteSite.key(c), LteSite.key(lte(cid = "79362069")))
        assertFalse(LteSite.key(c) == LteSite.key(lte(cid = "79496980")))
        assertEquals("214-07-31601-79362070-LTE", c.identityKey)
    }

    @Test fun `lteNeighbour is an unregistered LTE reading without identity`() {
        val n = lteNeighbour(-95, pci = 12, arfcn = 2850)
        assertFalse(n.isRegistered)
        assertEquals(RadioTech.LTE, n.radioTech)
        assertEquals("N/A", n.cellId)
        assertEquals(12, n.pci)
        assertEquals(2850, n.arfcn)
        assertNull(LteSite.key(n))
    }

    @Test fun `homeService is the SIM operator registered without roaming by default`() {
        val s = ScenarioHarness.homeService()
        assertEquals("21407", s.operatorNumeric)
        assertEquals("21407", s.simOperator)
        assertFalse(s.roaming)
        assertTrue(ScenarioHarness.homeService(network = "20801", roaming = true).roaming)
    }

    @Test fun `failedRuleIds lists only failed rules`() {
        val clean = harness.run(listOf(Step(lte(dbm = -88), live))).steps.single()
        assertEquals(emptySet<String>(), clean.failedRules)
        val dominant = harness.run(listOf(Step(lte(dbm = -60), dead))).steps.single()
        assertEquals(setOf("H2", "H7"), dominant.failedRules)
        assertEquals(setOf("H2", "H7"), ScenarioHarness.failedRuleIds(dominant.analyzed))
        assertEquals("one fact: only the larger penalty counts (#44)", 75, dominant.analyzed.securityScore)
        assertEquals(setOf("H2", "H3", "H7"), harness.run(listOf(suspicious)).steps.single().failedRules)
        assertEquals(45, harness.run(listOf(suspicious)).steps.single().analyzed.securityScore)
    }

    @Test fun `an empty run of clean readings has no alarms and score 100`() {
        val r = harness.run((1..5).map { Step(lte(dbm = -88), live) })
        assertEquals(5, r.cycles)
        assertEquals(0, r.alarms)
        assertEquals(0, r.promotions)
        assertEquals(100, r.minScore)
        assertEquals(0, r.maxFailedAtOnce)
        assertTrue(r.reasons.isEmpty())
    }

    @Test fun `a suspicious cell is confirmed on the third consecutive reading, not before`() {
        val r = harness.run((1..5).map { suspicious })
        assertEquals(listOf(false, false, true, true, true), r.steps.map { it.published.isSuspicious })
        assertEquals(3, r.alarms)
        assertEquals(3, r.reasons.size)
        // The analyzer already flags every reading; only the publication waits for three.
        assertTrue(r.steps.all { it.analyzed.isSuspicious })
        assertEquals(3, r.maxFailedAtOnce)
        // The dominant cell alone is never suspicious, however long it lasts.
        val dominant = harness.run((1..5).map { Step(lte(dbm = -60), dead) })
        assertEquals(0, dominant.alarms)
        assertTrue(dominant.steps.none { it.analyzed.isSuspicious })
    }

    @Test fun `the band context is derived from the previous reading`() {
        val low = Step(lte(cid = "79496980", dbm = -70, arfcn = 6400, pci = 41), live)  // B20, another site, stronger
        val r = harness.run(listOf(Step(lte(cid = "79362070", dbm = -80, arfcn = 1301), live), low, low, low))
        assertEquals("nothing before the first reading", Band.NOT_EVALUATED, r.steps[0].bandDowngrade)
        // 3.2.0 (#51) — The first reading of the new cell is not settled: H14 waits, and the context
        // stays the one of the cell just left.
        assertEquals(RfSettleGate.SettleCause.HANDOVER, r.steps[1].rfUnsettled)
        assertEquals(Band.NOT_EVALUATED, r.steps[1].bandDowngrade)
        assertEquals(HeuristicStatus.NOT_EVALUATED, r.steps[1].analyzed.heuristicReport.bandDowngrade)
        assertEquals("H14(handover_sin_asentar)", r.steps[1].analyzed.heuristicReport.notEvaluatedIds().split(";").first { it.startsWith("H14") })
        assertEquals(Band.FAILED, r.steps[2].bandDowngrade)
        assertEquals(HeuristicStatus.FAILED, r.steps[2].analyzed.heuristicReport.bandDowngrade)
        // The context is now the low band itself: H14 fails only in the first settled reading.
        assertEquals(Band.NOT_A_DOWNGRADE, r.steps[3].bandDowngrade)
        assertEquals(HeuristicStatus.PASSED, r.steps[3].analyzed.heuristicReport.bandDowngrade)
    }

    @Test fun `the step outcome is the one the analyzer reported`() {
        // Each cell twice: the first reading of a new cell waits (#51), the second is judged.
        val steps = listOf(
            Step(lte(cid = "79362070", dbm = -80, arfcn = 1301), live),
            Step(lte(cid = "79362069", dbm = -70, arfcn = 6400), live),            // same eNodeB
            Step(lte(cid = "79362070", dbm = -80, arfcn = 2850), live),
            Step(lte(cid = "79496980", dbm = -86, arfcn = 6400, pci = 41), live)   // weaker: fallback
        ).flatMap { listOf(it, it) }
        harness.run(steps).steps.forEach { s ->
            val expected = when {
                s.bandDowngrade.failed -> HeuristicStatus.FAILED
                s.bandDowngrade.evaluated -> HeuristicStatus.PASSED
                else -> HeuristicStatus.NOT_EVALUATED
            }
            assertEquals("reading ${s.index}", expected, s.analyzed.heuristicReport.bandDowngrade)
        }
        assertEquals(
            listOf(Band.NOT_EVALUATED, Band.NOT_A_DOWNGRADE, Band.NOT_EVALUATED, Band.SAME_SITE,
                Band.NOT_EVALUATED, Band.NOT_A_DOWNGRADE, Band.NOT_EVALUATED, Band.COVERAGE_FALLBACK),
            harness.run(steps).steps.map { it.bandDowngrade })
    }

    @Test fun `a coverage gap drops the band context and restarts the confirmation`() {
        val high = Step(lte(cid = "79362070", dbm = -80, arfcn = 1301), live)
        val low = Step(lte(cid = "79496980", dbm = -70, arfcn = 6400, pci = 41), live)
        assertEquals(Band.FAILED, harness.run(listOf(high, low, low)).steps[2].bandDowngrade)
        assertEquals(Band.NOT_EVALUATED, harness.run(listOf(high, low.copy(afterCoverageGap = true), low)).steps[2].bandDowngrade)

        // Two suspicious readings, a gap, two more: never three in a row.
        val broken = harness.run(listOf(suspicious, suspicious, suspicious.copy(afterCoverageGap = true), suspicious))
        assertEquals(0, broken.alarms)
        assertEquals(1, harness.run(listOf(suspicious, suspicious, suspicious)).alarms)
    }

    @Test fun `ping-pong while standing still fails H10 and keeps one streak across both cells`() {
        val r = harness.run((1..8).map { i ->
            Step(lte(cid = if (i % 2 == 0) "79362070" else "79496980", dbm = -60, pci = if (i % 2 == 0) 179 else 41), dead, speedMps = 0f)
        })
        assertTrue("H10" in r.failedRules)
        // H2 + H7 on every reading: the alternation must not reset the three-reading confirmation.
        assertTrue(r.alarms > 0)
    }

    @Test fun `each run starts from a clean state`() {
        val suspicious = Step(lte(dbm = -60), dead)
        assertEquals(0, harness.run(listOf(suspicious, suspicious)).alarms)
        // If state leaked between runs, this third suspicious reading would confirm.
        assertEquals(0, harness.run(listOf(suspicious)).alarms)
    }

    /**
     * The adversarial FORCED_DOWNGRADE of ScenarioTest, with real LTE cells and a derived context.
     * There, the cells have no radio technology (H14 is N/A) and the previous band is typed in for
     * all five readings; the alarm has always come from H2 + H7. Here H14 does fail, but only in the
     * first settled reading after the handover.
     */
    @Test fun `forced downgrade with LTE cells - H14 fails once, and RF dominance alone does not alarm`() {
        val r = harness.run(
            listOf(Step(lte(cid = "79362070", dbm = -85, arfcn = 1301), live)) +
                (1..5).map { Step(lte(cid = "79496980", dbm = -60, arfcn = 6400, pci = 41), dead) }
        )
        // 3.2.0 (#51) — One reading later than before: the first reading of the new cell waits.
        assertEquals(listOf(2), r.steps.filter { it.bandDowngrade == Band.FAILED }.map { it.index })
        assertEquals("H2 and H7 do not wait: they do not read the PCI or the channel", setOf("H2", "H7"), r.steps[1].failedRules)
        assertEquals(setOf("H14", "H2", "H7"), r.steps[2].failedRules)
        // 3.2.0 (#44) — The three rules are the RF-dominance group: 25 points, not 70.
        assertEquals(75, r.steps[2].analyzed.securityScore)
        assertEquals(setOf("H2", "H7"), r.steps[3].failedRules)
        assertEquals(75, r.steps[3].analyzed.securityScore)
        assertEquals(0, r.alarms)
    }
}
