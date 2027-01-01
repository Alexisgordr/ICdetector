package com.alexisgordr.icdetector.core

import com.alexisgordr.icdetector.core.ScenarioHarness.Companion.lte
import com.alexisgordr.icdetector.core.ScenarioHarness.Companion.lteNeighbour
import com.alexisgordr.icdetector.core.ScenarioHarness.Step
import com.alexisgordr.icdetector.models.CellData
import com.alexisgordr.icdetector.models.CellRfStability
import com.alexisgordr.icdetector.models.SignalBaseline
import com.alexisgordr.icdetector.models.identityKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * The adversary of the Devilray study (Oh, Kim et al., arXiv 2605.19232, 2026) through the engine.
 *
 * The study analysed a commercial fake base station and derived, from it and from the 3GPP
 * specifications, the ways an operator can vary an attack while staying inside the standard. Each
 * scenario here is one of those behaviours as a phone WITHOUT root would see it: a known cell, the
 * fake one, and (when the attack releases the phone) the known cell again.
 *
 * These are CHARACTERISATION tests, like [ReviewFindingsScenarioTest]: they pin what 3.2.0 does
 * today so that a future rule has a result to move. None of them says the result is the desired one.
 * The summary is that no variant reaches an alarm; the best case is an amber observation from one
 * evidence group.
 *
 * What the harness cannot show: the messages that expose the identity, the reject and the release
 * (no app without root sees them), the loss of service after a reject, a redirection to 2G, Stable
 * Site and local trust. Powers follow the study's measurements: a reselection succeeds with about
 * 10 dB of advantage, jamming needs 20 to 30 dB, and the commercial unit works at 2 to 10 metres.
 * Every identity and value is invented.
 */
class AdaptiveAdversaryScenarioTest {
    private val harness = ScenarioHarness()

    /** Two real macro cells the phone keeps hearing. */
    private val heard = listOf(lteNeighbour(-95), lteNeighbour(-99, pci = 301))

    private fun rfHistory(pci: Int, arfcn: Int) = CellRfStability(
        totalObservations = 12, distinctPci = listOf(pci to 12), distinctArfcn = listOf(arfcn to 12),
        recentDistinctPci = listOf(pci to 6), recentDistinctArfcn = listOf(arfcn to 6),
        pciByArfcn = mapOf(arfcn to listOf(pci to 12)), recentPciByArfcn = mapOf(arfcn to listOf(pci to 6)),
        recentPciEpisodesByArfcn = mapOf(arfcn to listOf(pci to 3))
    )

    /** The cell the phone lives on: -95 dBm, 20 MHz, with a power and an RF history. */
    private val home = Step(
        lte(cid = "8000001", dbm = -95, arfcn = 1301, pci = 179).copy(bandwidthKhz = 20_000), heard, speedMps = 0f,
        rfStability = rfHistory(179, 1301), knownPcisByArfcn = mapOf(1301 to setOf(179)),
        signalBaseline = SignalBaseline(sampleCount = 40, meanDbm = -95.0, stdDevDbm = 3.0, minDbm = -102, maxDbm = -89, p95Dbm = -90, p99Dbm = -89)
    )
    private val before = List(6) { home }
    private val after = List(4) { home }

    /**
     * [readings] readings on [cell]. H1 is fed as the service feeds it, through the real
     * [IsolatedCellConfidence]. [like] carries the history when the fake cell passes for a known one.
     */
    private fun on(cell: CellData, readings: Int, neighbours: List<CellData>, like: Step? = null): List<Step> {
        val isolation = IsolatedCellConfidence()
        return (1..readings).map { n ->
            val confirmed = isolation.observe(cell.identityKey, candidate = neighbours.isEmpty() && cell.dbm >= -80, observationToken = n.toLong())
            (like ?: Step(cell, neighbours, speedMps = 0f)).copy(active = cell, neighbors = neighbours, isolatedCellConfirmed = confirmed)
        }
    }

    private fun scores(outcome: ScenarioHarness.Outcome, readings: Int) = outcome.steps.drop(before.size).take(readings).map { it.analyzed.securityScore }

    private fun assertNoAlarm(outcome: ScenarioHarness.Outcome) {
        assertEquals(0, outcome.alarms)
        assertEquals(0, outcome.promotions)
        outcome.steps.forEach { assertFalse(it.published.isSuspicious) }
    }

    // ------------------------------------------------- the commercial unit as it comes

    /** Random Cell ID, PCI and TAC, a 5 MHz carrier, 40 dB above the cell it replaces. */
    private val asShipped = lte(cid = "5550001", dbm = -55, arfcn = 1301, pci = 44).copy(tac = "40000", bandwidthKhz = 5_000)

    /**
     * The phone still hears the real cells: H2 fails at once (40 dB over the best neighbour), also
     * on the unsettled first reading, and that is all. Nothing looks at the other TAC, at a cell
     * never seen before or at a 5 MHz carrier where there were always 20.
     */
    @Test fun `as shipped, neighbours still heard - one power observation, catch and release or held`() {
        val released = harness.run(before + on(asShipped, 2, heard) + after)
        assertEquals(listOf(80, 80), scores(released, 2))
        assertEquals(setOf("H2"), released.failedRules)
        assertEquals(100, released.steps.last().analyzed.securityScore)
        assertNoAlarm(released)

        val held = harness.run(before + on(asShipped, 6, heard) + after)
        assertEquals(List(6) { 80 }, scores(held, 6))
        assertEquals(setOf("H2"), held.failedRules)
        assertNoAlarm(held)
    }

    /** The fake cell drowns the neighbours: nothing for two readings, then H1 from the third. */
    @Test fun `as shipped, no neighbour heard - nothing if released, an isolated cell if held`() {
        val released = harness.run(before + on(asShipped, 2, emptyList()) + after)
        assertEquals(listOf(100, 100), scores(released, 2))
        assertEquals(emptySet<String>(), released.failedRules)
        assertNoAlarm(released)

        val held = harness.run(before + on(asShipped, 6, emptyList()) + after)
        assertEquals(listOf(100, 100, 85, 85, 85, 85), scores(held, 6))
        assertEquals(setOf("H1"), held.failedRules)
        assertNoAlarm(held)
    }

    // ------------------------------------------------- V1: adapting to the environment

    /**
     * "UE-recovery": everything copied from the real cell except the TAC, which is changed on
     * purpose so that the phone registers and can go back afterwards. With 10 dB of advantage the
     * engine says nothing, released or held. The identity includes the TAC, so the same Cell ID
     * under another TAC is simply a different, unknown cell: no rule compares the two.
     */
    @Test fun `everything copied but the TAC - no trace at all`() {
        val recovery = home.active.copy(tac = "40000", dbm = -85)
        listOf(harness.run(before + on(recovery, 2, heard, like = home) + after), harness.run(before + on(recovery, 6, heard, like = home))).forEach {
            assertEquals(emptySet<String>(), it.failedRules)
            assertEquals(100, it.minScore)
            assertNoAlarm(it)
        }
    }

    /**
     * Full adaptation: the real cell copied whole, TAC included. What is left is the power, and
     * H13 asks for 18 dB over the cell's own history: 10 dB pass unseen, 20 dB are an observation
     * at 88, 30 dB at 75. One group, no alarm.
     */
    @Test fun `the whole cell copied - only the power shows, and from 18 dB`() {
        fun held(gainDb: Int) = harness.run(before + on(home.active.copy(dbm = -95 + gainDb), 6, heard, like = home))
        val plus10 = held(10); val plus20 = held(20); val plus30 = held(30)
        assertEquals(emptySet<String>(), plus10.failedRules)
        assertEquals(100, plus10.minScore)
        assertEquals(setOf("H13"), plus20.failedRules)
        assertEquals(88, plus20.minScore)
        assertEquals(setOf("H13"), plus30.failedRules)
        assertEquals(75, plus30.minScore)
        listOf(plus10, plus20, plus30).forEach(::assertNoAlarm)
    }

    // ------------------------------------------------- V3: hijacking without much power

    /**
     * Cell reselection: a new cell on a carrier with the highest priority, another PCI, 10 dB
     * stronger. The study measured 70 % of success at that margin. Nothing fails.
     */
    @Test fun `reselection with 10 dB of advantage - no trace at all`() {
        val reselected = lte(cid = "5550002", dbm = -85, arfcn = 2850, pci = 61).copy(tac = "40000")
        listOf(harness.run(before + on(reselected, 2, heard) + after), harness.run(before + on(reselected, 6, heard))).forEach {
            assertEquals(emptySet<String>(), it.failedRules)
            assertEquals(100, it.minScore)
            assertNoAlarm(it)
        }
    }

    /**
     * Jamming, the loud way in: 30 dB and no neighbour left. On a copy of the known cell H13 fails
     * and, from the third reading, H1 with it: both belong to the RF-dominance group, so the score
     * is that of the larger one, 75. With a new identity there is no history and only H1 is left.
     */
    @Test fun `jamming - the loudest case is still one group`() {
        val copied = harness.run(before + on(home.active.copy(dbm = -65), 6, emptyList(), like = home))
        assertEquals(setOf("H1", "H13"), copied.failedRules)
        assertEquals(List(6) { 75 }, scores(copied, 6))
        assertNoAlarm(copied)

        val unknown = harness.run(before + on(lte(cid = "5550003", dbm = -65, arfcn = 1301, pci = 44).copy(tac = "40000"), 6, emptyList()))
        assertEquals(setOf("H1"), unknown.failedRules)
        assertEquals(listOf(100, 100, 85, 85, 85, 85), scores(unknown, 6))
        assertNoAlarm(unknown)
    }
}
