package com.alexisgordr.icdetector.core

import com.alexisgordr.icdetector.core.BandDowngradeRule.Outcome as Band
import com.alexisgordr.icdetector.core.ScenarioHarness.Companion.lte
import com.alexisgordr.icdetector.core.ScenarioHarness.Companion.lteNeighbour
import com.alexisgordr.icdetector.core.ScenarioHarness.Step
import com.alexisgordr.icdetector.models.CellData
import com.alexisgordr.icdetector.models.CellRfStability
import com.alexisgordr.icdetector.models.RadioTech
import com.alexisgordr.icdetector.models.SignalBaseline
import com.alexisgordr.icdetector.models.TimingAdvanceUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 3.2.0 (#56) — ENVIRONMENT BENCH: everyday radio environments walked through the service's decision
 * chain ([ScenarioHarness]). It is the regression gate for every engine change of 3.2.0: a SAFE
 * environment must stay at zero confirmed alarms with at most one rule failing.
 *
 * The first version of this bench (2026-10-24, on 3.1.2) was never committed. This one is rebuilt
 * from the list in issue #56 on top of 3.1.8, with the same environments.
 *
 *  - 12 SAFE environments: zero alarms, at most one rule failed in any reading, score 75 or more.
 *  - 5 EXPLORATORY environments: each pins what the engine does, right or wrong. Three of them
 *    alarmed until 3.1.8 because two rules of the same evidence group were both subtracted; since
 *    the one decision model of 3.2.0 (issue #44, [ScoreModel]) they do not, and are pinned so.
 *
 * Why H14 "did not fire" in the stadium case of the first bench (question asked in #56): see
 * `stadium pushed to 800 MHz - why H14 fires or not`. Short answer: a cell built without its radio
 * technology (RadioTech.UNKNOWN, the default of CellData) makes H14 not evaluable at all, and the
 * runner of ScenarioTest builds its cells that way. That was a bench artefact. The same test also
 * records a real quirk found on the way and fixed in 3.2.0: a phone bounced between two cells
 * stopped failing H14 after two readings, because the alternating powers read as a falling signal.
 *
 * Limits: synthetic readings, no position (H11/H16 are not walked), no storage. A green bench proves
 * the engine does not fire on what is known to be normal. It proves nothing about a real attacker.
 */
class EnvironmentScenarioTest {

    private val harness = ScenarioHarness()

    // Sites used below. ECI shr 8 = eNodeB: 79362070/79362069 -> 310008, 79496980 -> 310535.
    private val homeSectorA = "79362070"
    private val homeSectorB = "79362069"
    private val otherSite = "79496980"

    private val B3 = 1301    // 1800 MHz, high band
    private val B7 = 2850    // 2600 MHz, high band
    private val B20 = 6400   // 800 MHz, low band

    private fun macros(vararg dbm: Int) = dbm.mapIndexed { i, d -> lteNeighbour(d, pci = 300 + i) }

    // ------------------------------------------------------------------ 12 safe environments

    /** Temporary festival antenna, the usual macros still clearly visible. */
    private fun festivalLiveMacros() = (1..8).map { Step(lte(cid = otherSite, dbm = -62, pci = 41), macros(-85, -92, -97)) }

    /** Same antenna where the macros reach weakly: it dominates by more than 35 dB (H2), nothing else. */
    private fun festivalWeakMacros() = (1..8).map { Step(lte(cid = otherSite, dbm = -60, pci = 41), macros(-98, -104)) }

    /** Stadium: the base station moves the phone between its own carriers, also down to 800 MHz. */
    private fun stadiumLoadBalancing() = listOf(
        Step(lte(cid = homeSectorA, dbm = -78, arfcn = B3), macros(-90, -95)),
        Step(lte(cid = homeSectorA, dbm = -78, arfcn = B3), macros(-90, -95)),
        Step(lte(cid = homeSectorB, dbm = -72, arfcn = B20), macros(-90, -95)),   // high -> low, same eNodeB, stronger
        Step(lte(cid = homeSectorB, dbm = -73, arfcn = B20), macros(-90, -95)),
        Step(lte(cid = homeSectorA, dbm = -73, arfcn = B7), macros(-90, -95)),
        Step(lte(cid = homeSectorA, dbm = -73, arfcn = B7), macros(-90, -95)),
        Step(lte(cid = homeSectorB, dbm = -72, arfcn = B20), macros(-90, -95)),
        Step(lte(cid = homeSectorB, dbm = -72, arfcn = B20), macros(-90, -95))
    )

    /** City bus: a new cell every few readings while moving, none while stopped. */
    private fun busWithStops(): List<Step> {
        val route = listOf("79362070", "79362070", "79410698", "79410698", "79410698", "79362580", "79362580", "79362580", "79453706", "79453706")
        return route.mapIndexed { i, cid ->
            val stopped = i in 3..4 || i in 6..7
            Step(lte(cid = cid, dbm = -86 - (i % 3) * 3, pci = 100 + i / 2), macros(-93, -99), speedMps = if (stopped) 0f else 9f)
        }
    }

    /** Standing still on the border of two legitimate cells: ping-pong (H10), normal signal. */
    private fun stoppedAtCellEdge() = (1..10).map { i ->
        Step(lte(cid = if (i % 2 == 0) homeSectorA else otherSite, dbm = -92, pci = if (i % 2 == 0) 179 else 41), macros(-95, -99, -103), speedMps = 0f)
    }

    /** Train at 30 m/s: a different cell in every reading. Fast movement explains the changes. */
    private fun train() = (0 until 10).map { i ->
        Step(lte(cid = (79362070 + i * 256).toString(), dbm = -88 - (i % 4) * 2, pci = 50 + i), macros(-94, -100), speedMps = 30f)
    }

    /** Driving down into a car park: the signal falls step by step and ends on the coverage layer. */
    private fun parkingIn() = listOf(-70, -76, -83, -90).map { Step(lte(cid = homeSectorA, dbm = it, arfcn = B3), macros(-100)) } +
        listOf(-84, -86, -88).map { Step(lte(cid = otherSite, dbm = it, arfcn = B20, pci = 41), macros(-108)) }

    /** Driving out: from the coverage layer back to a strong high band (never a downgrade). */
    private fun parkingOut() = listOf(-104, -100, -96).map { Step(lte(cid = otherSite, dbm = it, arfcn = B20, pci = 41), macros(-110)) } +
        listOf(-82, -76, -72).map { Step(lte(cid = homeSectorA, dbm = it, arfcn = B3), macros(-95, -99)) }

    /** Lift: the high band is lost in two readings and a weak 800 MHz cell takes over, then it comes back. */
    private fun lift() = listOf(
        Step(lte(cid = homeSectorA, dbm = -74, arfcn = B7), macros(-92, -97)),
        Step(lte(cid = homeSectorA, dbm = -75, arfcn = B7), macros(-92, -97)),
        Step(lte(cid = otherSite, dbm = -112, arfcn = B20, pci = 41), emptyList()),
        Step(lte(cid = otherSite, dbm = -114, arfcn = B20, pci = 41), emptyList()),
        Step(lte(cid = otherSite, dbm = -110, arfcn = B20, pci = 41), emptyList()),
        Step(lte(cid = homeSectorA, dbm = -76, arfcn = B7), macros(-92, -97)),
        Step(lte(cid = homeSectorA, dbm = -74, arfcn = B7), macros(-92, -97))
    )

    private val usualPower = SignalBaseline(sampleCount = 60, meanDbm = -95.0, stdDevDbm = 4.0, minDbm = -104, maxDbm = -86, p95Dbm = -88, p99Dbm = -86)

    /** The operator raises the power of a known cell in a city: H13 alone (+22 dB), neighbours present. */
    private fun operatorPowerBoostCity() = (1..8).map {
        Step(lte(cid = homeSectorA, dbm = -73), macros(-88, -93, -97), signalBaseline = usualPower)
    }

    /** A brand-new antenna near home: strong, never seen, with the usual macros around. */
    private fun newAntenna() = (1..8).map { Step(lte(cid = "79591690", dbm = -68, pci = 77, arfcn = B7), macros(-84, -90, -96)) }

    /** Small cell inside a shopping centre, modem without timing advance: dominant (H2), nothing else. */
    private fun mallSmallCellNoTa() = (1..8).map { Step(lte(cid = "79371796", dbm = -55, pci = 76), macros(-92, -97)) }

    private val safeEnvironments: List<Pair<String, () -> List<Step>>> = listOf(
        "FESTIVAL_LIVE_MACROS" to ::festivalLiveMacros,
        "FESTIVAL_WEAK_MACROS" to ::festivalWeakMacros,
        "STADIUM_LOAD_BALANCING" to ::stadiumLoadBalancing,
        "BUS_WITH_STOPS" to ::busWithStops,
        "STOPPED_AT_CELL_EDGE" to ::stoppedAtCellEdge,
        "TRAIN_30_MPS" to ::train,
        "PARKING_IN" to ::parkingIn,
        "PARKING_OUT" to ::parkingOut,
        "LIFT" to ::lift,
        "OPERATOR_POWER_BOOST_CITY" to ::operatorPowerBoostCity,
        "NEW_ANTENNA" to ::newAntenna,
        "MALL_SMALL_CELL_NO_TA" to ::mallSmallCellNoTa
    )

    private fun assertSafe(name: String, steps: List<Step>, failed: Set<String>, minScore: Int): ScenarioHarness.Outcome {
        val r = harness.run(steps)
        assertEquals("SAFE '$name' confirmed ${r.alarms} alarm(s): ${r.reasons}", 0, r.alarms)
        assertEquals("SAFE '$name' promoted an episode", 0, r.promotions)
        assertTrue("SAFE '$name' had ${r.maxFailedAtOnce} rules failed in one reading: ${r.failedRules}", r.maxFailedAtOnce <= 1)
        assertEquals("rules failed in '$name'", failed, r.failedRules)
        assertEquals("lowest score in '$name'", minScore, r.minScore)
        return r
    }

    @Test fun `safe - festival antenna with live macros`() { assertSafe("FESTIVAL_LIVE_MACROS", festivalLiveMacros(), emptySet(), 100) }
    @Test fun `safe - festival antenna with weak macros`() { assertSafe("FESTIVAL_WEAK_MACROS", festivalWeakMacros(), setOf("H2"), 80) }

    @Test fun `safe - stadium load balancing inside one base station`() {
        val r = assertSafe("STADIUM_LOAD_BALANCING", stadiumLoadBalancing(), emptySet(), 100)
        // The two drops to 800 MHz are seen as downgrades and exempted because the eNodeB is the same.
        // (On the second reading of each visit: the first one of a new cell waits, #51.)
        assertEquals(listOf(3, 7), r.steps.filter { it.bandDowngrade == Band.SAME_SITE }.map { it.index })
        assertEquals(0, r.steps.count { it.bandDowngrade == Band.FAILED })
    }

    @Test fun `safe - bus with stops`() { assertSafe("BUS_WITH_STOPS", busWithStops(), emptySet(), 100) }
    @Test fun `safe - stopped at the edge of two cells`() { assertSafe("STOPPED_AT_CELL_EDGE", stoppedAtCellEdge(), setOf("H10"), 75) }
    @Test fun `safe - train at 30 m per s`() { assertSafe("TRAIN_30_MPS", train(), emptySet(), 100) }

    @Test fun `safe - into a car park`() {
        val r = assertSafe("PARKING_IN", parkingIn(), emptySet(), 100)
        // High band at -90 -> 800 MHz at -84: stronger new cell, another site... and exempt, because
        // the signal had been falling step by step.
        assertEquals(Band.NOT_EVALUATED, r.steps[4].bandDowngrade)   // first reading of the new cell: waits (#51)
        assertEquals(Band.DEGRADING, r.steps[5].bandDowngrade)
    }

    @Test fun `safe - out of a car park`() {
        val r = assertSafe("PARKING_OUT", parkingOut(), emptySet(), 100)
        assertEquals(Band.NOT_A_DOWNGRADE, r.steps[4].bandDowngrade)
    }

    @Test fun `safe - lift`() {
        val r = assertSafe("LIFT", lift(), emptySet(), 100)
        assertEquals(Band.NEW_WEAK, r.steps[3].bandDowngrade)
    }

    @Test fun `safe - operator power boost in a city`() { assertSafe("OPERATOR_POWER_BOOST_CITY", operatorPowerBoostCity(), setOf("H13"), 88) }
    @Test fun `safe - new antenna`() { assertSafe("NEW_ANTENNA", newAntenna(), emptySet(), 100) }
    @Test fun `safe - mall small cell without timing advance`() { assertSafe("MALL_SMALL_CELL_NO_TA", mallSmallCellNoTa(), setOf("H2"), 80) }

    /** The number that matters: confirmed alarms over the whole safe bench. */
    @Test fun `safe bench - zero alarms over all environments`() {
        var cycles = 0
        val offenders = ArrayList<String>()
        var lowest = 100
        safeEnvironments.forEach { (name, build) ->
            val r = harness.run(build())
            cycles += r.cycles
            lowest = minOf(lowest, r.minScore)
            if (r.alarms > 0 || r.promotions > 0 || r.maxFailedAtOnce > 1) offenders += "$name(alarms=${r.alarms}, promoted=${r.promotions}, failed=${r.failedRules})"
        }
        println("[ENVIRONMENT BENCH] ${safeEnvironments.size} safe environments, $cycles readings, lowest score $lowest")
        assertEquals(12, safeEnvironments.size)
        assertEquals("safe environments that are no longer safe", emptyList<String>(), offenders)
        assertTrue("issue #56: safe environments stay at 75 or more", lowest >= 75)
    }

    // ------------------------------------------------------------------ 5 exploratory environments

    /**
     * 1. The operator replaces the PCI of a cell (maintenance). The old PCI stays in the 30-day
     * history, only the new one recurs in the recent window: a replacement, not an alternation.
     */
    @Test fun `exploratory - operator PCI change is a replacement, H15 passes`() {
        val replaced = CellRfStability(
            totalObservations = 40,
            distinctPci = listOf(179 to 28, 233 to 12),
            distinctArfcn = listOf(B3 to 40),
            recentDistinctPci = listOf(233 to 12),
            recentDistinctArfcn = listOf(B3 to 12),
            pciByArfcn = mapOf(B3 to listOf(179 to 28, 233 to 12)),
            recentPciByArfcn = mapOf(B3 to listOf(233 to 12)),
            recentPciEpisodesByArfcn = mapOf(B3 to listOf(233 to 4))
        )
        val r = harness.run((1..6).map { Step(lte(cid = homeSectorA, dbm = -88, pci = 233), macros(-94, -99), rfStability = replaced) })
        assertEquals(0, r.alarms)
        assertEquals(emptySet<String>(), r.failedRules)
        assertEquals(com.alexisgordr.icdetector.models.HeuristicStatus.PASSED, r.steps.last().analyzed.heuristicReport.rfStability)

        // Control: the same history with BOTH PCIs still recurring is the alternation H15 exists for.
        val alternating = replaced.copy(
            recentDistinctPci = listOf(179 to 6, 233 to 6),
            recentPciByArfcn = mapOf(B3 to listOf(179 to 6, 233 to 6)),
            recentPciEpisodesByArfcn = mapOf(B3 to listOf(179 to 3, 233 to 3))
        )
        val control = harness.run((1..6).map { i -> Step(lte(cid = homeSectorA, dbm = -88, pci = if (i % 2 == 0) 233 else 179), macros(-94, -99), rfStability = alternating) })
        assertEquals(setOf("H15"), control.failedRules)
        assertEquals("H15 alone leaves the score at 70: not suspicious", 70, control.minScore)
        assertEquals(0, control.alarms)
    }

    /** Stadium crowd: the phone bounces between a B3 cell and the 800 MHz cell of [lowBandCid]. */
    private fun stadiumPushed(lowBandCid: String, lowDbm: Int, tech: RadioTech = RadioTech.LTE) = (0 until 10).map { i ->
        val low = i % 2 == 1
        val cell: CellData = if (low) lte(cid = lowBandCid, dbm = lowDbm, arfcn = B20, pci = 41) else lte(cid = homeSectorA, dbm = -80, arfcn = B3)
        Step(cell.copy(radioTech = tech), macros(-90, -96).map { it.copy(radioTech = tech) }, speedMps = 0f)
    }

    /**
     * 2. STADIUM PUSHED TO 800 MHz — the question of issue #56: why did only H10 fail?
     *
     * H14 decides on a handful of facts, and each variant below changes one:
     *  a) cells without radio technology (what the first bench used): H14 is not evaluable. Only H10.
     *  b) the 800 MHz cell belongs to the same eNodeB: exempt by design (#10). Only H10.
     *  c) another site, weaker than the cell just left: coverage fallback by design. Only H10.
     *  d) another site and STRONGER: H14 fails on every drop, together with H10 (score 50).
     *
     * So (a) was the bench, and (b) and (c) are intended.
     *
     * The phone changes cell on EVERY reading here, so no reading ever repeats the previous one: the
     * settle gate (#51) waits for three readings and then lets the rules run on raw readings
     * (readings 1 to 3 are not judged by H14; from the fourth on they are).
     *
     * (d) used to hide a quirk, found with this bench and fixed in 3.2.0: after two drops H14 went
     * exempt as DEGRADING, because the "signal was falling" trend mixed the powers of both cells
     * (-70, -80, -70, -80 reads as a fall). The trend is now per cell ([PowerTrend]) and H14 fails on
     * each drop. There is still no confirmed alarm: the readings on the high-band cell in between
     * score 75, which is not suspicious, so three suspicious readings in a row never happen.
     */
    @Test fun `stadium pushed to 800 MHz - why H14 fires or not`() {
        val drops = listOf(5, 7, 9)   // low-band readings once the gate has given up waiting

        // a) No radio technology: the artefact of the first bench.
        val a = harness.run(stadiumPushed(otherSite, lowDbm = -70, tech = RadioTech.UNKNOWN))
        assertEquals(setOf("H10"), a.failedRules)
        assertTrue(a.steps.all { it.bandDowngrade == Band.NOT_EVALUATED })
        assertEquals(0, a.alarms)

        // b) Same eNodeB.
        val b = harness.run(stadiumPushed(homeSectorB, lowDbm = -70))
        assertEquals(setOf("H10"), b.failedRules)
        assertEquals(drops, b.steps.filter { it.bandDowngrade == Band.SAME_SITE }.map { it.index })
        assertEquals(0, b.alarms)

        // c) Another site, weaker.
        val c = harness.run(stadiumPushed(otherSite, lowDbm = -86))
        assertEquals(setOf("H10"), c.failedRules)
        assertEquals(drops, c.steps.filter { it.bandDowngrade == Band.COVERAGE_FALLBACK }.map { it.index })
        assertEquals(0, c.alarms)

        // d) Another site, stronger.
        val d = harness.run(stadiumPushed(otherSite, lowDbm = -70))
        assertEquals(setOf("H10", "H14"), d.failedRules)
        assertEquals(drops, d.steps.filter { it.bandDowngrade == Band.FAILED }.map { it.index })
        assertEquals("H10 + H14 in the same reading", 50, d.minScore)
        drops.forEach { assertEquals(setOf("H10", "H14"), d.steps[it].failedRules) }
        assertEquals("the falling-signal exemption no longer takes two cells for one", 0, d.steps.count { it.bandDowngrade == Band.DEGRADING })
        assertEquals("three suspicious readings in a row never happen: no confirmed alarm", 0, d.alarms)
        assertEquals(0, d.promotions)

        // The settle gate in all three LTE variants: three readings waited for, then raw.
        listOf(b, c, d).forEach { r ->
            assertEquals(listOf(1, 2, 3), r.steps.filter { it.rfUnsettled == RfSettleGate.SettleCause.HANDOVER }.map { it.index })
            assertTrue(r.steps.drop(4).all { it.rfUnsettled == null })
        }
    }

    /**
     * 3-5. The three environments that alarmed until 3.1.8 because two rules of the RF-dominance
     * group were both subtracted for what is one physical fact (issue #44): 55, 67 and 65 points.
     * With the one decision model only the larger penalty of the group counts. Both rules still fail
     * and are stored with their reasons; there is no alarm.
     */
    @Test fun `festival antenna with dead macros - H2 and H7 are one fact, no alarm (issue 44)`() {
        val r = harness.run((1..6).map { Step(lte(cid = otherSite, dbm = -60, pci = 41), macros(-112, -115)) })
        assertEquals(setOf("H2", "H7"), r.failedRules)
        assertEquals(75, r.minScore)
        assertEquals(0, r.alarms)
        assertEquals(0, r.promotions)
    }

    @Test fun `rural power boost - H1 and H13 are one fact, no alarm (issue 44)`() {
        val rural = SignalBaseline(sampleCount = 60, meanDbm = -96.0, stdDevDbm = 4.0, minDbm = -105, maxDbm = -87, p95Dbm = -89, p99Dbm = -87)
        val r = harness.run((1..6).map { Step(lte(cid = homeSectorA, dbm = -72), emptyList(), signalBaseline = rural) })
        assertEquals(setOf("H1", "H13"), r.failedRules)
        assertEquals(82, r.minScore)
        assertEquals(0, r.alarms)
        assertEquals(0, r.promotions)
    }

    @Test fun `mall small cell with timing advance - H2 and H6 are one fact, no alarm (issue 44)`() {
        val r = harness.run((1..6).map {
            Step(lte(cid = "79371796", dbm = -55, pci = 76, ta = 0, taUnit = TimingAdvanceUnit.LTE_INDEX), macros(-92, -97))
        })
        assertEquals(setOf("H2", "H6"), r.failedRules)
        assertEquals(80, r.minScore)
        assertEquals(0, r.alarms)
        assertEquals(0, r.promotions)
    }
}
