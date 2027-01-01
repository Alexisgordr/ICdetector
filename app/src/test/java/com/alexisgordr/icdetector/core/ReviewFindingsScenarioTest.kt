package com.alexisgordr.icdetector.core

import com.alexisgordr.icdetector.core.ScenarioHarness.Companion.lte
import com.alexisgordr.icdetector.core.ScenarioHarness.Companion.lteNeighbour
import com.alexisgordr.icdetector.core.ScenarioHarness.Step
import com.alexisgordr.icdetector.models.CellData
import com.alexisgordr.icdetector.models.CellRfStability
import com.alexisgordr.icdetector.models.HeuristicReport
import com.alexisgordr.icdetector.models.HeuristicStatus
import com.alexisgordr.icdetector.models.RadioTech
import com.alexisgordr.icdetector.models.identityKey
import com.alexisgordr.icdetector.models.SignalBaseline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Scenarios for the review findings of #68 and for the capture-and-release idea of #67.
 *
 * These are CHARACTERISATION tests: each one pins what 3.2.0 does today in a situation the review
 * described, so that the behaviour is on record and the fix, when it comes, has a test to turn
 * round. A comment on every test says what is expected to change. None of them asserts that the
 * current behaviour is the desired one.
 *
 * Every identity, channel and position here is invented. The harness limits apply (no position, no
 * local trust, no storage): see [ScenarioHarness].
 */
class ReviewFindingsScenarioTest {
    private val harness = ScenarioHarness()
    private val live = listOf(lteNeighbour(-95), lteNeighbour(-99, pci = 301))

    private fun key(cell: String, pci: Int = 100, arfcn: Int = 2950) = RfSettleGate.Key(cell, pci, arfcn)

    /** RF history of a cell that has only ever shown [pci] on [arfcn]. */
    private fun clean(pci: Int, arfcn: Int = 2950) = CellRfStability(
        totalObservations = 12, distinctPci = listOf(pci to 12), distinctArfcn = listOf(arfcn to 12),
        recentDistinctPci = listOf(pci to 6), recentDistinctArfcn = listOf(arfcn to 6),
        pciByArfcn = mapOf(arfcn to listOf(pci to 12)), recentPciByArfcn = mapOf(arfcn to listOf(pci to 6)),
        recentPciEpisodesByArfcn = mapOf(arfcn to listOf(pci to 3))
    )

    // ------------------------------------------------------------ #68-5: settle gate expiry

    /**
     * #68-5 — The counters of the gate are cleared when a reading settles, not when the Cell ID
     * changes again. With a new cell on every reading the fourth one is judged on its first
     * reading. When the wait restarts on a change of Cell ID, readings 4 and 5 become unsettled.
     */
    @Test fun `gate - a new cell on every reading runs out the wait at the fourth`() {
        val gate = RfSettleGate()
        var t = 0L
        fun next(cell: String) = gate.observe(key(cell), t, t).also { t += 3_000L }
        assertTrue("first reading of the run", next("A").settled)
        val changes = listOf("B", "C", "D", "E", "F").map { next(it) }
        assertEquals(listOf(false, false, false, true, true), changes.map { it.settled })
        assertEquals(listOf(false, false, false, true, true), changes.map { it.expired })
        assertEquals(RfSettleGate.SettleCause.HANDOVER, changes[2].cause)
        assertNull("an expired wait gives no abstention code", changes[3].unsettledCode)
    }

    /** #68-5 — The other way to run out: 30 s since the first unsettled reading, with only two readings. */
    @Test fun `gate - two changes thirty seconds apart run out the wait by time`() {
        val gate = RfSettleGate()
        assertTrue(gate.observe(key("A"), 0L, 0L).settled)
        assertFalse(gate.observe(key("B"), 10_000L, 10_000L).settled)
        val second = gate.observe(key("C"), 40_000L, 40_000L)
        assertTrue(second.settled)
        assertTrue(second.expired)
        // One second less and it is still an ordinary unsettled handover.
        val other = RfSettleGate()
        other.observe(key("A"), 0L, 0L); other.observe(key("B"), 10_000L, 10_000L)
        assertFalse(other.observe(key("C"), 39_000L, 39_000L).settled)
    }

    /** #68-5 — What clears the counters today: a cell kept for two equal readings. */
    @Test fun `gate - a cell kept for two readings restarts the wait`() {
        val gate = RfSettleGate()
        var t = 0L
        fun next(cell: String) = gate.observe(key(cell), t, t).also { t += 3_000L }
        next("A"); next("B"); next("C")
        assertTrue("C twice settles", next("C").let { it.settled && !it.expired })
        assertEquals(listOf(false, false, false, true), listOf("D", "E", "F", "G").map { next(it).settled })
    }

    /**
     * #68-5 through the whole chain — Six cells that each have a clean history, one reading per
     * cell, every reading carrying the PCI of the cell before it (the mixed reading of #51).
     * Readings 2 to 4 wait; from the fifth the wait has run out and the mixed reading is judged.
     *
     * With an RF history alone nothing fails: one live PCI that the history does not have is not an
     * alternation for H15. With the power of the previous cell on top (26 dB above this cell's
     * history) H13 fails: a sub-threshold observation, score 82, never an alarm. That is the worst
     * case the review described, and it is the 3.1.8 behaviour for those readings.
     */
    @Test fun `train - from the fourth chained change the mixed reading is judged, and it is an observation, not an alarm`() {
        val cells = listOf("1000001" to 101, "1000002" to 102, "1000003" to 103, "1000004" to 104, "1000005" to 105, "1000006" to 106)
        fun walk(dbm: Int, baseline: SignalBaseline?) = buildList {
            repeat(2) { add(Step(lte(cid = cells[0].first, dbm = -88, arfcn = 2950, pci = cells[0].second), live, speedMps = 30f)) }
            for (i in 1 until cells.size) add(Step(
                lte(cid = cells[i].first, dbm = dbm, arfcn = 2950, pci = cells[i - 1].second), live, speedMps = 30f,
                rfStability = clean(cells[i].second), signalBaseline = baseline, knownPcisByArfcn = mapOf(2950 to setOf(cells[i].second))
            ))
        }

        val identityOnly = harness.run(walk(dbm = -88, baseline = null))
        assertEquals(listOf(null, null, "HANDOVER", "HANDOVER", "HANDOVER", null, null), identityOnly.steps.map { it.rfUnsettled?.name })
        assertEquals(emptySet<String>(), identityOnly.failedRules)
        assertEquals(HeuristicStatus.PASSED, identityOnly.steps[5].analyzed.heuristicReport.rfStability)
        assertEquals(100, identityOnly.minScore)

        val history = SignalBaseline(sampleCount = 40, meanDbm = -104.0, stdDevDbm = 4.0, minDbm = -112, maxDbm = -96, p95Dbm = -98, p99Dbm = -96)
        val withPower = harness.run(walk(dbm = -78, baseline = history))
        listOf(2, 3, 4).forEach { assertEquals("reading $it waits", emptySet<String>(), withPower.steps[it].failedRules) }
        listOf(5, 6).forEach {
            assertEquals("reading $it is judged raw", setOf("H13"), withPower.steps[it].failedRules)
            assertEquals(82, withPower.steps[it].analyzed.securityScore)
        }
        assertEquals(0, withPower.alarms)
        assertEquals(0, withPower.promotions)
    }

    // ------------------------------------------------------------ #68-4: H10

    /**
     * #68-4 — H10 counts fast changes; it does not ask for a return to a cell seen before. Four
     * different cells in a row fail it exactly like a real A-B-A-B alternation.
     */
    @Test fun `H10 - four different cells in a row fail like a real alternation`() {
        fun run(order: List<String>) = harness.run(order.map {
            Step(lte(cid = "900000$it", dbm = -90, arfcn = 1301, pci = 179), live, speedMps = 0f, knownPcisByArfcn = mapOf(1301 to setOf(179)))
        })
        val straight = run(listOf("1", "1", "2", "3", "4", "4"))
        val alternating = run(listOf("1", "1", "2", "1", "2", "2"))
        assertEquals(setOf("H10"), straight.failedRules)
        assertEquals(setOf("H10"), alternating.failedRules)
        assertEquals(straight.steps.map { it.failedRules }, alternating.steps.map { it.failedRules })
        assertEquals(75, straight.minScore)
        assertEquals(0, straight.alarms)
    }

    /**
     * #68-4 — The speed that excuses the changes is "above 8 m s", 28.8 km h. At 7 and at exactly 8
     * the phone counts as at rest and H10 fails; at 9 it passes. A vehicle at 25 km h is in the
     * first group. With no speed at all the rule abstains.
     */
    @Test fun `H10 - up to 8 metres per second counts as at rest`() {
        fun run(speed: Float?) = harness.run(listOf("1", "1", "2", "3", "4", "4").map {
            Step(lte(cid = "900000$it", dbm = -90, arfcn = 1301, pci = 179), live, speedMps = speed, knownPcisByArfcn = mapOf(1301 to setOf(179)))
        })
        assertEquals(setOf("H10"), run(0f).failedRules)
        assertEquals(setOf("H10"), run(7f).failedRules)
        assertEquals(setOf("H10"), run(8f).failedRules)
        assertEquals(emptySet<String>(), run(9f).failedRules)
        val unknown = run(null)
        assertEquals(emptySet<String>(), unknown.failedRules)
        assertEquals(HeuristicStatus.NOT_EVALUATED, unknown.steps[3].analyzed.heuristicReport.pingPong)
    }

    // ------------------------------------------------------------ #68-2: shared position

    private fun suspicious(report: HeuristicReport) = CellData(
        isRegistered = true, networkType = "4G LTE", cellId = "1000001", mnc = "07", tac = "1", dbm = -70, mcc = "214",
        radioTech = RadioTech.LTE, isSuspicious = true, suspiciousReason = "motivo", heuristicReport = report
    )

    /**
     * #68-2 — Two of H11, H13, H15 and H16 failing lower the confirmation from three readings to
     * two. H11 and H13 can both come from one position (H13 picks its baseline by zone), and H13 is
     * not in [PositionBoundSuspicion.POSITION_RULES]. If H13's zone branch joins the position-bound
     * set, the second assertion is the one to revisit.
     */
    @Test fun `H11 with H13 confirms in two readings, H11 alone in three`() {
        fun required(report: HeuristicReport): Int {
            var now = 0L
            val confidence = TemporalConfidence(confirmationCycles = 3, elapsedRealtimeMs = { now })
            now += 3_000L
            return confidence.apply(suspicious(report), now).temporalProgress.required
        }
        assertEquals(3, required(HeuristicReport(mobileCellId = HeuristicStatus.FAILED)))
        assertEquals(2, required(HeuristicReport(mobileCellId = HeuristicStatus.FAILED, signalBaseline = HeuristicStatus.FAILED)))
        assertEquals(setOf("MOBILE_CELL_ID", "TRANSITION_COHERENCE"), PositionBoundSuspicion.POSITION_RULES.map { it.name }.toSet())
    }

    // ------------------------------------------------------------ #68-7: GPS reference after a reboot

    /**
     * #68-7 — A reference restored from another boot has no monotonic time: it arrives as 0, so the
     * time since the reference is the uptime. In the first two minutes after boot it counts as a
     * recent reference and a 4 km jump is accepted with no second fix. The same jump from a
     * reference that is known to be ten minutes old waits. When a reference without monotonic time
     * stops counting as recent, the first assertion becomes false.
     */
    @Test fun `GPS - a reference from another boot counts as recent for two minutes`() {
        fun fix(lat: Double, atMs: Long) = GpsFixContinuity.Fix(lat, -3.0, atMs, 20f)
        val fourKmNorth = 40.0 + 4_000.0 / 111_320.0

        val afterReboot = GpsFixContinuity().evaluate(reference = fix(40.0, 0L), candidate = fix(fourKmNorth, 90_000L))
        assertEquals(GpsFixContinuity.Decision.ACCEPTED, afterReboot)

        val sameBoot = GpsFixContinuity().evaluate(reference = fix(40.0, 1_000_000L), candidate = fix(fourKmNorth, 1_600_000L))
        assertFalse("ten minutes later the same jump waits for a second fix", sameBoot.accepted)

        val lateAfterReboot = GpsFixContinuity().evaluate(reference = fix(40.0, 0L), candidate = fix(fourKmNorth, 600_000L))
        assertFalse("past the two minutes it waits as well", lateAfterReboot.accepted)
    }

    // ------------------------------------------------------------ #68-6: wall clock

    /**
     * #68-6 — The notification throttle measures with whatever clock it is given, and the service
     * gives it the wall clock. Until 3.2.0, set back, every update was dropped until the clock
     * passed the last one shown. Fixed in 3.2.1 (Throttle): this test now pins the fix.
     */
    @Test fun `notification - a clock set back no longer holds the text`() {
        val text = MonitoringNotificationText(minIntervalMs = 2_000L)
        fun show(nowMs: Long, force: Boolean = false) = text.next(
            requested = "t$nowMs", kind = MonitoringNotificationText.TextKind.OTHER, force = force,
            analysisUnavailable = false, unavailableText = "n/a", nowMs = nowMs
        )
        assertEquals("t3600000", show(3_600_000L))
        // 3.2.1 — One hour back: shown at once (until 3.2.0 nothing was shown for the next hour),
        // and the two-second limit goes on from the new time.
        assertEquals("t10000", show(10_000L))
        assertNull(show(11_000L))
        assertEquals("t12000", show(12_000L))
        assertEquals("forced updates are not held", "t12500", show(12_500L, force = true))
    }

    // ------------------------------------------------------------ #67: capture and release

    private val anchor = Step(lte(cid = "8000001", dbm = -95, arfcn = 1301, pci = 179), live, speedMps = 0f, knownPcisByArfcn = mapOf(1301 to setOf(179)))

    /**
     * [readings] readings of another base station and another TAC, 35 dB stronger, with no
     * neighbours and no history. H1 is fed as the service feeds it: the real [IsolatedCellConfidence]
     * decides, reading by reading, whether the isolation is confirmed (three fresh deliveries in a
     * row on the same cell). The harness default (confirmed from the first reading) would make a
     * short visit look more visible than it is.
     */
    private fun visit(readings: Int): List<Step> {
        val isolation = IsolatedCellConfidence()
        val cell = lte(cid = "5550001", dbm = -60, arfcn = 1301, pci = 44).copy(tac = "40000")
        return (1..readings).map { n ->
            Step(cell, emptyList(), speedMps = 0f,
                isolatedCellConfirmed = isolation.observe(cell.identityKey, candidate = true, observationToken = n.toLong()))
        }
    }

    /**
     * #67 — The sequence of the proposal, as a phone without root would see it: a known cell, a
     * short visit to a strong cell of another tracking area that reports no neighbours, and back.
     * Today the engine says NOTHING about a visit of one or two readings: score 100, no rule
     * failed. H1 needs three readings without neighbours, with no neighbours H2 and H7 have nothing
     * to compare, the cell has no history for H13 and H15, and the TAC is only looked at against
     * neighbours that carry one. This is the gap a sequence rule would cover.
     */
    @Test fun `capture and release - a visit of one or two readings leaves no trace`() {
        listOf(1, 2).forEach { readings ->
            val r = harness.run(List(6) { anchor } + visit(readings) + List(4) { anchor })
            val seen = r.steps.subList(6, 6 + readings)
            seen.forEach {
                assertEquals(emptySet<String>(), it.failedRules)
                assertEquals(100, it.analyzed.securityScore)
                assertFalse(it.published.isSuspicious)
                assertEquals(HeuristicStatus.NOT_EVALUATED, it.analyzed.heuristicReport.isolatedCell)
            }
            assertEquals(HeuristicStatus.NOT_EVALUATED, seen.first().analyzed.heuristicReport.tacDeviation)
            assertEquals(HeuristicStatus.NOT_EVALUATED, seen.first().analyzed.heuristicReport.powerJump)
            assertEquals(100, r.minScore)
            assertEquals(0, r.alarms)
            assertEquals(0, r.promotions)
        }
    }

    /**
     * #67 — Capture and HOLD with the same cell: from the third reading the isolation is confirmed
     * and H1 fails. One evidence group: an observation at 85 for as long as it lasts, never an alarm.
     */
    @Test fun `capture and hold - from the third reading it is one isolated-cell observation, never an alarm`() {
        val r = harness.run(List(6) { anchor } + visit(6))
        val held = r.steps.drop(6)
        assertEquals(listOf(100, 100, 85, 85, 85, 85), held.map { it.analyzed.securityScore })
        held.take(2).forEach { assertEquals(emptySet<String>(), it.failedRules) }
        held.drop(2).forEach { assertEquals(setOf("H1"), it.failedRules) }
        assertEquals(0, r.alarms)
        assertEquals(0, r.promotions)
    }
}
