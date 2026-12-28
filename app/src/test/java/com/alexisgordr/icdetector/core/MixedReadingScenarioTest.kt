package com.alexisgordr.icdetector.core

import com.alexisgordr.icdetector.core.BandDowngradeRule.Outcome as Band
import com.alexisgordr.icdetector.core.ScenarioHarness.Companion.lte
import com.alexisgordr.icdetector.core.ScenarioHarness.Companion.lteNeighbour
import com.alexisgordr.icdetector.core.ScenarioHarness.Step
import com.alexisgordr.icdetector.models.CellData
import com.alexisgordr.icdetector.models.CellRfStability
import com.alexisgordr.icdetector.models.HeuristicReport
import com.alexisgordr.icdetector.models.HeuristicStatus
import com.alexisgordr.icdetector.models.LocalCellTrustEvidence
import com.alexisgordr.icdetector.models.LocalCellTrustState
import com.alexisgordr.icdetector.models.RadioTech
import com.alexisgordr.icdetector.models.SignalBaseline
import com.alexisgordr.icdetector.ui.localizeTerminalLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 3.2.0 (#51) — The mixed reading after a cell change, replayed through the decision chain with the
 * sequences of the two phones that showed it (Galaxy S22 on Orange RO, reported in #51; the owner's
 * Pixel 9a). What the readings must NOT produce any more: H15 "alternation", H13 "power above
 * history", a changed local-trust identity, an episode. And what must still be caught.
 */
class MixedReadingScenarioTest {
    private val harness = ScenarioHarness()
    private val live = listOf(lteNeighbour(-95), lteNeighbour(-99, pci = 301))
    private fun codes(cell: CellData) = cell.heuristicReport.notEvaluatedIds().split(";").filter { it.contains("sin_asentar") }.toSet()

    /** RF history of a cell as 3.1.8 left it: its real PCI plus the PCI of every cell the phone arrived from. */
    private fun polluted(real: Int, vararg inherited: Int, arfcn: Int = 2950) = CellRfStability(
        totalObservations = 12 + inherited.size * 3,
        distinctPci = listOf(real to 12) + inherited.map { it to 3 },
        distinctArfcn = listOf(arfcn to 12 + inherited.size * 3),
        recentDistinctPci = listOf(real to 6) + inherited.map { it to 3 },
        recentDistinctArfcn = listOf(arfcn to 6 + inherited.size * 3),
        pciByArfcn = mapOf(arfcn to (listOf(real to 12) + inherited.map { it to 3 })),
        recentPciByArfcn = mapOf(arfcn to (listOf(real to 6) + inherited.map { it to 3 })),
        recentPciEpisodesByArfcn = mapOf(arfcn to (listOf(real to 3) + inherited.map { it to 2 }))
    )

    // ------------------------------------------------------------------ Galaxy S22

    /** 15 Nov, case 0155: 12696065/402 -> 12447746/402 -> 12447746/87 -> 11900161/87 -> 11900161/333. */
    @Test fun `S22 15 Nov - the mixed readings fail nothing and say why`() {
        val history12447746 = polluted(real = 87, 402, 333, 232)
        val history11900161 = polluted(real = 333, 87)
        fun cell(cid: String, pci: Int) = lte(cid = cid, dbm = -88, arfcn = 2950, pci = pci)
        val r = harness.run(listOf(
            Step(cell("12696065", 402), live),
            Step(cell("12696065", 402), live),
            Step(cell("12447746", 402), live, rfStability = history12447746),                                   // mixed
            Step(cell("12447746", 87), live, rfStability = history12447746, knownPcisByArfcn = mapOf(2950 to setOf(87))),
            Step(cell("11900161", 87), live, rfStability = history11900161),                                    // mixed
            Step(cell("11900161", 333), live, rfStability = history11900161, knownPcisByArfcn = mapOf(2950 to setOf(333)))
        ))
        listOf(2, 4).forEach { i ->
            val step = r.steps[i]
            assertEquals("reading $i", RfSettleGate.SettleCause.HANDOVER, step.rfUnsettled)
            assertEquals(emptySet<String>(), step.failedRules)
            assertEquals(100, step.analyzed.securityScore)
            assertEquals(HeuristicStatus.NOT_EVALUATED, step.analyzed.heuristicReport.rfStability)
            assertEquals(setOf("H13(handover_sin_asentar)", "H14(handover_sin_asentar)", "H15(handover_sin_asentar)"), codes(step.analyzed))
        }
        assertEquals(0, r.alarms)
        assertEquals(0, r.promotions)
        // The correct readings are judged at once (their pair is known). With the history still
        // polluted H15 would fail there: that is what the one-off repair of schema 27 removes.
        listOf(3, 5).forEach { assertNull("reading $it is settled", r.steps[it].rfUnsettled) }
    }

    @Test fun `S22 - with the history repaired the whole walk is clean`() {
        fun clean(pci: Int) = polluted(real = pci)
        fun cell(cid: String, pci: Int) = lte(cid = cid, dbm = -88, arfcn = 2950, pci = pci)
        val r = harness.run(listOf(
            Step(cell("12696065", 402), live), Step(cell("12696065", 402), live),
            Step(cell("12447746", 402), live, rfStability = clean(87)),
            Step(cell("12447746", 87), live, rfStability = clean(87), knownPcisByArfcn = mapOf(2950 to setOf(87))),
            Step(cell("12447746", 87), live, rfStability = clean(87), knownPcisByArfcn = mapOf(2950 to setOf(87))),
            Step(cell("11900161", 87), live, rfStability = clean(333)),
            Step(cell("11900161", 333), live, rfStability = clean(333), knownPcisByArfcn = mapOf(2950 to setOf(333)))
        ))
        assertEquals(emptySet<String>(), r.failedRules)
        assertEquals(100, r.minScore)
        assertEquals(HeuristicStatus.PASSED, r.steps[3].analyzed.heuristicReport.rfStability)
        assertEquals(HeuristicStatus.PASSED, r.steps[6].analyzed.heuristicReport.rfStability)
    }

    /**
     * 7 Nov, case 0039: the alarm. The mixed reading of 242714375 carried -80 dBm of the previous
     * cell's B3 carrier and was compared with this cell's B7 history (+24 dB): H13, a strong rule,
     * opened an IDENTITY + RF_DOMINANCE episode together with H15.
     */
    @Test fun `S22 7 Nov - no power anomaly, no episode, no alarm`() {
        val b7History = SignalBaseline(sampleCount = 40, meanDbm = -104.0, stdDevDbm = 4.0, minDbm = -112, maxDbm = -96, p95Dbm = -98, p99Dbm = -96)
        val identity = polluted(real = 245, 206, 205, arfcn = 3150)
        val mixed = Step(lte(cid = "242714375", dbm = -80, arfcn = 1600, pci = 206), emptyList(), signalBaseline = b7History, rfStability = identity)
        val before = Step(lte(cid = "242737159", dbm = -80, arfcn = 1600, pci = 206), live)

        // What 3.1.8 did with that reading, shown by judging it as if it were settled.
        val asBefore = ThreatAnalyzer.analyzeThreats(mixed.active, emptyList(), emptyList(), null, signalBaseline = b7History, rfStability = identity)
        assertEquals(HeuristicStatus.FAILED, asBefore.heuristicReport.signalBaseline)

        val r = harness.run(listOf(before, before, mixed, mixed.copy(active = lte(cid = "242714375", dbm = -103, arfcn = 3150, pci = 245), knownPcisByArfcn = mapOf(3150 to setOf(245)))))
        val reading = r.steps[2]
        assertEquals(RfSettleGate.SettleCause.HANDOVER, reading.rfUnsettled)
        assertEquals(HeuristicStatus.NOT_EVALUATED, reading.analyzed.heuristicReport.signalBaseline)
        assertEquals(HeuristicStatus.NOT_EVALUATED, reading.analyzed.heuristicReport.rfStability)
        assertFalse(reading.failedRules.contains("H13") || reading.failedRules.contains("H15"))
        assertEquals(0, r.promotions)
        assertEquals(0, r.alarms)
        // The real reading (-103 on its own carrier) is inside its history.
        assertEquals(HeuristicStatus.PASSED, r.steps[3].analyzed.heuristicReport.signalBaseline)
    }

    // ------------------------------------------------------------------ Pixel 9a

    private val home = mapOf(2850 to setOf(179))
    private val homeB7 = SignalBaseline(sampleCount = 200, meanDbm = -102.0, stdDevDbm = 3.0, minDbm = -110, maxDbm = -95, p95Dbm = -97, p99Dbm = -95)

    /** 79496980 on 1301 -> 79362070 on 1301 for one reading -> 79362070 on 2850. Every cell has PCI 179. */
    @Test fun `Pixel - the new cell on the previous carrier for one reading`() {
        fun s(cid: String, arfcn: Int, dbm: Int) = Step(lte(cid = cid, dbm = dbm, arfcn = arfcn, pci = 179), live, signalBaseline = homeB7.takeIf { cid == "79362070" }, knownPcisByArfcn = if (cid == "79362070") home else mapOf(1301 to setOf(179)))
        val r = harness.run(listOf(s("79496980", 1301, -92), s("79496980", 1301, -92), s("79362070", 1301, -92), s("79362070", 2850, -102), s("79362070", 2850, -102)))
        assertEquals(RfSettleGate.SettleCause.HANDOVER, r.steps[2].rfUnsettled)
        assertEquals(setOf("H13(handover_sin_asentar)", "H14(handover_sin_asentar)", "H15(handover_sin_asentar)"), codes(r.steps[2].analyzed))
        assertNull("the real carrier is a known pair: no extra reading", r.steps[3].rfUnsettled)
        assertEquals(emptySet<String>(), r.failedRules)
    }

    /** No cell change: 79362070 shows 6400 (800 MHz, about 20 dB stronger) for one reading. */
    @Test fun `Pixel - same cell, another carrier for one reading, is not a power anomaly`() {
        fun s(arfcn: Int, dbm: Int) = Step(lte(cid = "79362070", dbm = dbm, arfcn = arfcn, pci = 179), live, signalBaseline = homeB7, knownPcisByArfcn = home)
        // 3.1.8: -80 against a -102 history is "+22 dB".
        assertEquals(HeuristicStatus.FAILED, ThreatAnalyzer.analyzeThreats(s(6400, -80).active, live, emptyList(), null, signalBaseline = homeB7).heuristicReport.signalBaseline)
        val r = harness.run(listOf(s(2850, -102), s(2850, -101), s(6400, -80), s(2850, -102)))
        assertEquals(RfSettleGate.SettleCause.RF_CHANGE, r.steps[2].rfUnsettled)
        assertEquals(setOf("H13(rf_sin_asentar)", "H14(rf_sin_asentar)", "H15(rf_sin_asentar)"), codes(r.steps[2].analyzed))
        assertEquals(emptySet<String>(), r.failedRules)
        assertNull(r.steps[3].rfUnsettled)
    }

    // ------------------------------------------------------------------ local trust

    private fun mature() = LocalCellTrustEvidence(
        cleanObservations = 80, cappedCleanObservations = 35, distinctDays = 14, ageHours = 14L * 24, locatedObservations = 30,
        knownPcis = setOf(179), knownArfcns = setOf(2850), rfObservations = 60, knownPcisByArfcn = home, trustedTransitions = 20
    )
    private fun reading(arfcn: Int, pci: Int = 179, report: HeuristicReport = HeuristicReport()) =
        lte(cid = "79362070", dbm = -92, arfcn = arfcn, pci = pci).copy(heuristicReport = report)

    @Test fun `an unsettled reading does not contradict an established identity`() {
        // Settled: the 29 observation cases of the owner's phone.
        val settled = LocalCellTrustEngine.apply(reading(1301), mature())
        assertEquals(LocalCellTrustState.CHANGED, settled.localCellTrust.state)
        assertEquals(setOf("ARFCN"), settled.localCellTrust.contradictions)
        // The same reading known to be unsettled.
        listOf("handover_sin_asentar", "rf_sin_asentar").forEach { code ->
            val unsettled = LocalCellTrustEngine.apply(reading(1301, report = HeuristicReport(rfUnsettledCode = code)), mature())
            assertEquals(code, LocalCellTrustState.ESTABLISHED, unsettled.localCellTrust.state)
            assertTrue(unsettled.localCellTrust.contradictions.isEmpty())
            assertNull("no reason is added to the row", unsettled.suspiciousReason)
        }
        val wrongPci = LocalCellTrustEngine.apply(reading(2850, pci = 402, report = HeuristicReport(rfUnsettledCode = "handover_sin_asentar")), mature())
        assertEquals(LocalCellTrustState.ESTABLISHED, wrongPci.localCellTrust.state)
    }

    @Test fun `position and handover contradictions do not wait for the RF to settle`() {
        val report = HeuristicReport(mobileCellId = HeuristicStatus.FAILED, rfUnsettledCode = "handover_sin_asentar")
        val out = LocalCellTrustEngine.apply(reading(1301, report = report), mature())
        assertEquals(setOf("GEOMETRY"), out.localCellTrust.contradictions)
        assertFalse("GEOMETRY alone is not an alarm candidate", out.localCellTrust.alarmCandidate)
    }

    // ------------------------------------------------------------------ what must still be caught

    @Test fun `a transmitter that keeps another PCI on a known cell is judged from its second reading`() {
        val alternating = polluted(real = 87, 300)          // both PCIs recurring: what H15 looks for
        fun s(pci: Int) = Step(lte(cid = "12447746", dbm = -88, arfcn = 2950, pci = pci), live, rfStability = alternating, knownPcisByArfcn = mapOf(2950 to setOf(87)))
        val r = harness.run(listOf(s(87), s(87), s(300), s(300), s(300)))
        assertEquals(RfSettleGate.SettleCause.RF_CHANGE, r.steps[2].rfUnsettled)
        assertEquals(HeuristicStatus.NOT_EVALUATED, r.steps[2].analyzed.heuristicReport.rfStability)
        assertEquals("one reading later, not never", HeuristicStatus.FAILED, r.steps[3].analyzed.heuristicReport.rfStability)
        assertEquals(HeuristicStatus.FAILED, r.steps[4].analyzed.heuristicReport.rfStability)
        // And local trust sees the PCI on the settled reading.
        val trust = LocalCellTrustEngine.apply(lte(cid = "79362070", dbm = -92, arfcn = 2850, pci = 300), mature())
        assertEquals(setOf("PCI"), trust.localCellTrust.contradictions)
    }

    @Test fun `a PCI that changes on every reading is judged again from the fourth one`() {
        val alternating = polluted(real = 87, 300, 301)
        val r = harness.run(listOf(87, 87, 300, 301, 300, 301, 300).map { pci ->
            Step(lte(cid = "12447746", dbm = -88, arfcn = 2950, pci = pci), live, rfStability = alternating)
        })
        assertEquals(listOf(2, 3, 4), r.steps.filter { it.rfUnsettled != null }.map { it.index })
        assertEquals("while it waits H15 is not judged; then the gate gives up and H15 fails", listOf(5, 6), r.steps.drop(2).filter { "H15" in it.failedRules }.map { it.index })
    }

    @Test fun `the cell changes are still counted while the RF waits`() {
        // H10 observes the identity before the gate: bouncing every reading, standing still.
        val r = harness.run((1..6).map { i -> Step(lte(cid = if (i % 2 == 0) "79362070" else "79496980", dbm = -90, pci = if (i % 2 == 0) 179 else 41), live, speedMps = 0f) })
        assertTrue("H10" in r.failedRules)
        assertEquals("from the third change on, also on unsettled readings", HeuristicStatus.FAILED, r.steps[3].analyzed.heuristicReport.pingPong)
        assertEquals(RfSettleGate.SettleCause.HANDOVER, r.steps[3].rfUnsettled)
    }

    /**
     * On an affected modem H14 could never fail: the mixed reading stored the OLD band under the NEW
     * cell's base station, so the real reading that followed was compared with "itself" and exempted
     * as the same site. With the context kept from before the change, a real forced downgrade fails.
     */
    @Test fun `H14 sees a forced downgrade that the mixed reading used to hide`() {
        val highBand = Step(lte(cid = "79362070", dbm = -82, arfcn = 1301, pci = 179), live)
        val mixed = Step(lte(cid = "79496980", dbm = -82, arfcn = 1301, pci = 179), live)     // new cell, old band and power
        val real = Step(lte(cid = "79496980", dbm = -70, arfcn = 6400, pci = 41), live)       // 800 MHz, stronger
        val r = harness.run(listOf(highBand, highBand, mixed, real, real))
        assertEquals(Band.NOT_EVALUATED, r.steps[2].bandDowngrade)
        assertEquals("first reading with the real band: still to be repeated", Band.NOT_EVALUATED, r.steps[3].bandDowngrade)
        assertEquals(Band.FAILED, r.steps[4].bandDowngrade)
        assertEquals(HeuristicStatus.FAILED, r.steps[4].analyzed.heuristicReport.bandDowngrade)
    }

    @Test fun `H11 keeps its geography and drops the RF of an unsettled reading`() {
        val analyzer = src("core/ThreatAnalyzer.kt")
        assertTrue(analyzer.contains("val h11Active = if (rfUnsettled != null) active.copy(pci = null, arfcn = null) else active"))
        assertTrue(analyzer.contains("h11Active, h11Location, preloadedHistory, neighbors"))
    }

    // ------------------------------------------------------------------ texts and wiring

    @Test fun `codes, texts and translations`() {
        val handover = HeuristicReport(rfUnsettledCode = RfSettleGate.SettleCause.HANDOVER.code)
        val change = HeuristicReport(rfUnsettledCode = RfSettleGate.SettleCause.RF_CHANGE.code)
        listOf("H13", "H14", "H15").forEach { id ->
            assertEquals("handover_sin_asentar", handover.abstentionCode(id))
            assertEquals(HeuristicReport.RF_UNSETTLED_HANDOVER_TEXT, handover.abstentionText(id))
            assertEquals("rf_sin_asentar", change.abstentionCode(id))
            assertEquals(HeuristicReport.RF_UNSETTLED_CHANGE_TEXT, change.abstentionText(id))
        }
        listOf("H1", "H2", "H10", "H11", "H16").forEach { assertNull(it, handover.abstentionCode(it)) }
        assertEquals(setOf("H13", "H14", "H15"), HeuristicReport.RF_SETTLE_RULES)
        assertEquals(HeuristicReport.RF_UNSETTLED_HANDOVER_CODE, RfSettleGate.SettleCause.HANDOVER.code)
        assertEquals(HeuristicReport.RF_UNSETTLED_CHANGE_CODE, RfSettleGate.SettleCause.RF_CHANGE.code)
        assertEquals(DiagnosticEngine.RF_UNSETTLED_HANDOVER_EXPLANATION, DiagnosticEngine.rfUnsettledExplanation("handover_sin_asentar"))
        assertEquals(DiagnosticEngine.RF_UNSETTLED_CHANGE_EXPLANATION, DiagnosticEngine.rfUnsettledExplanation("rf_sin_asentar"))
        val spanish = listOf(
            RfSettleGate.line(RfSettleGate.SettleCause.HANDOVER), RfSettleGate.line(RfSettleGate.SettleCause.RF_CHANGE), RfSettleGate.EXPIRED_LINE,
            HeuristicReport.RF_UNSETTLED_HANDOVER_TEXT, HeuristicReport.RF_UNSETTLED_CHANGE_TEXT,
            DiagnosticEngine.RF_UNSETTLED_HANDOVER_EXPLANATION, DiagnosticEngine.RF_UNSETTLED_CHANGE_EXPLANATION
        )
        spanish.forEach { line ->
            val english = localizeTerminalLine(line)
            assertFalse(line, english == line)
            assertFalse(english, Regex("[áéíóúñ]|\\b(lectura|celda|frecuencia|potencia|segunda)\\b", RegexOption.IGNORE_CASE).containsMatchIn(english))
        }
        assertEquals("Reading not settled after the cell change: PCI, channel and power waiting for a second equal reading.",
            localizeTerminalLine(RfSettleGate.line(RfSettleGate.SettleCause.HANDOVER)))
    }

    @Test fun `the diagnostics explain the wait for the three rules`() {
        val cell = lte().copy(heuristicReport = HeuristicReport(rfUnsettledCode = "handover_sin_asentar"))
        val inputs = DiagnosticEngine.Inputs(neighborCount = 2, wifiActive = false, locationAvailable = true, historyWithLocation = 10,
            previousBandAvailable = true, signalBaseline = null, rfFingerprint = null, rfStability = null, reputation = null)
        val byId = DiagnosticEngine.explain(cell, inputs).associateBy { it.id }
        listOf(13, 14, 15).forEach { assertEquals("H$it", DiagnosticEngine.RF_UNSETTLED_HANDOVER_EXPLANATION, byId.getValue(it).explanation) }
    }

    private val main = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }
    private fun src(path: String) = main.resolve("com/alexisgordr/icdetector/$path").readText()

    @Test fun `the service observes on delivery, after H10 and H17, and completes with the cell's own evidence`() {
        val service = src("service/MiniICService.kt")
        val delivery = service.substringAfter("cellChanges.observe(").substringBefore("val cellChangeHistory = cellChanges.snapshot()")
        assertTrue(delivery.indexOf("cellChurn.observe(") in 0 until delivery.indexOf("rfSettleGate.observe("))
        assertTrue(delivery.contains("activeRaw?.takeIf { it.cellId != \"N/A\" }"))
        assertTrue(delivery.contains("RadioChannels.physicalIdOrNull(it.radioTech, it.pci)") && delivery.contains("RadioChannels.channelOrNull(it.radioTech, it.arfcn)"))
        assertTrue(service.contains("RfSettleGate.knownPairSettles(observed, localTrustEvidence.knownPcisByArfcn)"))
        assertTrue(service.contains("rfUnsettled = rfSettle?.cause,"))
        // The H14 context and the power trend are taken only from a settled reading.
        val context = service.substringAfter("if (active.heuristicReport.rfUnsettledCode == null) {").substringBefore("\n                        }\n")
        listOf("BandContext.next(bandContext, active)", "prevRegisteredDbm = active.dbm", "powerTrend.record(active.identityKey, active.dbm)")
            .forEach { assertTrue(it, context.contains(it)) }
        assertTrue(service.contains("recentRegisteredDbm = powerTrend.beforeChange(),"))
        assertFalse(service.contains("recentRegisteredDbmTrend"))
        // One terminal line per wait, and a clean start after the history is cleared.
        assertTrue(service.contains("if (unsettledLog != null && unsettledLog != lastUnsettledLog) appendLog(\"[RADIO]\", unsettledLog)"))
        assertTrue(service.substringAfter("private fun forgetHistoryDerivedState() {").substringBefore("\n    }\n").contains("rfSettleGate.reset()"))
        // The power baseline is asked for the carrier of the reading, and cached per carrier.
        assertTrue(service.contains("val signature = activeRaw.identityKey + \"|\" + (baselineChannel ?: \"\")"))
        assertTrue(service.contains("activeRaw.radioTech, currentLocation, arfcn = baselineChannel"))
    }

    @Test fun `rows say whether their RF settled, and a settled row follows an unsettled handover row`() {
        val persistence = src("service/ObservationPersistenceController.kt")
        assertTrue(persistence.contains("rfSettled = cell.heuristicReport.rfUnsettledCode == null"))
        val handover = persistence.substringAfter("fun recordHandover(").substringBefore("\n    }\n")
        assertTrue(handover.contains("awaitingSettledRowFor = cell.identityKey.takeIf { cell.heuristicReport.rfUnsettledCode != null && isRecordable(cell) }"))
        val settled = persistence.substringAfter("fun recordSettledIfAwaited(").substringBefore("\n    }\n")
        assertTrue("another cell cancels the wait", settled.contains("if (cell.identityKey != awaited) {\n            awaitingSettledRowFor = null\n            return"))
        assertTrue(settled.contains("if (cell.heuristicReport.rfUnsettledCode != null) return"))
        assertTrue(settled.indexOf("awaitingSettledRowFor = null\n        record(cell, context)") > 0)
        val service = src("service/MiniICService.kt")
        assertTrue(service.indexOf("observationPersistence.recordSettledIfAwaited(cell, context)") in 0 until service.indexOf("observationPersistence.recordPeriodicIfDue(cell, isScreenOn, context)"))
        assertTrue("the local profile does not learn from an unsettled row",
            src("service/LocalProfileController.kt").substringAfter("fun onRowWritten(").substringBefore("val obs = ").contains("if (cell.heuristicReport.rfUnsettledCode != null) return"))
    }
}
