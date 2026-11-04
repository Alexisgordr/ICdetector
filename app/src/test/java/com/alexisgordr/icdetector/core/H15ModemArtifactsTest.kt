package com.alexisgordr.icdetector.core

import com.alexisgordr.icdetector.models.CellConnectionState
import com.alexisgordr.icdetector.models.CellData
import com.alexisgordr.icdetector.models.CellRfStability
import com.alexisgordr.icdetector.models.HeuristicReport
import com.alexisgordr.icdetector.models.HeuristicStatus
import com.alexisgordr.icdetector.models.RadioTech
import com.alexisgordr.icdetector.models.SecondaryCarrier
import com.alexisgordr.icdetector.models.StoredReasons
import com.alexisgordr.icdetector.storage.SiblingPciSharing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 3.1.8 — H15 con dos artefactos del módem (Galaxy S22, 226-10, 5G NSA). Celda 12447750 (eNB 48624,
 * sector 6) con PCI 87 y 259 en el mismo EARFCN 2950: H15 fallaba en 97 de 100 muestras.
 *  a) La servidora 2950/259 llevaba como secundaria LTE:2950:87 en la misma lectura → `H15(agregacion)`.
 *  b) El PCI 87 también se atribuía a 12447746 (sector 2 del mismo eNB) → `H15(emparejamiento_modem)`.
 */
class H15ModemArtifactsTest {

    private fun serving(pci: Int = 259, secondaries: List<SecondaryCarrier> = emptyList(), cid: String = "12447750") = CellData(
        isRegistered = true, networkType = "5G NR (NSA)", cellId = cid, mnc = "10", tac = "7001",
        dbm = -95, mcc = "226", radioTech = RadioTech.LTE, arfcn = 2950, pci = pci,
        secondaryCarriers = secondaries
    )

    private fun secondary(arfcn: Int?, pci: Int?, radio: RadioTech = RadioTech.LTE) =
        SecondaryCarrier(radio, arfcn, pci, null, CellConnectionState.SECONDARY_SERVING)

    /** El historial del informe: 87 y 259 sólidos y alternando en la ventana reciente del 2950. */
    private fun history(shared: Map<Int, Set<Int>> = emptyMap(), extraPci: Int? = null): CellRfStability {
        val counts = listOf(87 to 50, 259 to 50) + listOfNotNull(extraPci?.let { it to 40 })
        val episodes = listOf(87 to 6, 259 to 6) + listOfNotNull(extraPci?.let { it to 4 })
        return CellRfStability(
            totalObservations = counts.sumOf { it.second },
            distinctPci = counts,
            distinctArfcn = listOf(2950 to counts.sumOf { it.second }),
            pciByArfcn = mapOf(2950 to counts),
            recentPciByArfcn = mapOf(2950 to counts),
            recentPciEpisodesByArfcn = mapOf(2950 to episodes),
            pciSharedWithSiblings = shared
        )
    }

    private fun analyze(active: CellData, st: CellRfStability) = ThreatAnalyzer.analyzeThreats(
        active = active,
        neighbors = emptyList(),
        cellChangeHistory = emptyList(),
        currentLocation = null,
        rfStability = st,
        // El módem del informe no da vecinas: H1 no debe sumarse aquí (ver NeighbourReportingSanity).
        neighbourReporting = NeighbourReportingSanity.Verdict.NO_NEIGHBOURS
    )

    @Test fun `the report case - PCI 87 is a same-frequency secondary carrier - H15 does not fail`() {
        val r = analyze(serving(secondaries = listOf(secondary(2950, 87))), history())
        assertEquals(HeuristicStatus.NOT_EVALUATED, r.heuristicReport.rfStability)
        assertTrue(r.heuristicReport.rfStabilityAggregation)
        assertTrue("H15(agregacion)" in r.heuristicReport.notEvaluatedIds().split(";"))
        assertEquals(HeuristicReport.H15_AGGREGATION_TEXT, r.heuristicReport.abstentionText("H15"))
        assertEquals(100, r.securityScore)
        assertFalse(r.isSuspicious)
        assertEquals(null, r.suspiciousReason)
    }

    @Test fun `the same reading with the roles swapped also abstains`() {
        val r = analyze(serving(pci = 87, secondaries = listOf(secondary(2950, 259))), history())
        assertEquals(HeuristicStatus.NOT_EVALUATED, r.heuristicReport.rfStability)
        assertTrue(r.heuristicReport.rfStabilityAggregation)
    }

    @Test fun `without the secondary but with PCI 87 on a sibling sector - H15 does not fail`() {
        val r = analyze(serving(), history(shared = mapOf(2950 to setOf(87))))
        assertEquals(HeuristicStatus.NOT_EVALUATED, r.heuristicReport.rfStability)
        assertTrue(r.heuristicReport.rfStabilityModemPairing)
        assertFalse(r.heuristicReport.rfStabilityAggregation)
        assertTrue("H15(emparejamiento_modem)" in r.heuristicReport.notEvaluatedIds().split(";"))
        assertEquals(100, r.securityScore)
    }

    @Test fun `two PCIs alternating on one carrier without aggregation or siblings still fail`() {
        val r = analyze(serving(), history())
        assertEquals(HeuristicStatus.FAILED, r.heuristicReport.rfStability)
        assertTrue(r.suspiciousReason!!.contains(StoredReasons.H15_REASON))
        assertEquals(70, r.securityScore)
        assertFalse(r.heuristicReport.rfStabilityAggregation || r.heuristicReport.rfStabilityModemPairing)
    }

    @Test fun `a secondary on another frequency or technology does not excuse the alternation`() {
        listOf(secondary(3350, 87), secondary(2950, 87, RadioTech.NR), secondary(null, 87), secondary(2950, null)).forEach { sc ->
            val r = analyze(serving(secondaries = listOf(sc)), history())
            assertEquals("$sc", HeuristicStatus.FAILED, r.heuristicReport.rfStability)
        }
    }

    @Test fun `a shared PCI on another carrier does not excuse the alternation`() {
        val r = analyze(serving(), history(shared = mapOf(3350 to setOf(87))))
        assertEquals(HeuristicStatus.FAILED, r.heuristicReport.rfStability)
    }

    @Test fun `if two PCIs still alternate after the exclusion, H15 fails as before`() {
        // 87 es secundaria, pero 259 y 300 siguen alternando en el 2950.
        val r = analyze(serving(secondaries = listOf(secondary(2950, 87))), history(extraPci = 300))
        assertEquals(HeuristicStatus.FAILED, r.heuristicReport.rfStability)
        assertFalse(r.heuristicReport.rfStabilityAggregation)
    }

    @Test fun `a stable cell keeps passing, with or without secondaries`() {
        val stable = CellRfStability(
            totalObservations = 40, distinctPci = listOf(259 to 40), distinctArfcn = listOf(2950 to 40),
            pciByArfcn = mapOf(2950 to listOf(259 to 40)), recentPciEpisodesByArfcn = mapOf(2950 to listOf(259 to 1))
        )
        assertEquals(HeuristicStatus.PASSED, analyze(serving(), stable).heuristicReport.rfStability)
        assertEquals(HeuristicStatus.PASSED, analyze(serving(secondaries = listOf(secondary(2950, 87))), stable).heuristicReport.rfStability)
    }

    @Test fun `diagnostics explain both abstentions`() {
        fun explain(c: CellData) = DiagnosticEngine.explain(c, DiagnosticEngine.Inputs(
            neighborCount = 0, wifiActive = false, locationAvailable = false, historyWithLocation = 0,
            previousBandAvailable = false, signalBaseline = null, rfFingerprint = null, rfStability = null, reputation = null
        )).first { it.id == 15 }.explanation
        assertEquals(DiagnosticEngine.H15_AGGREGATION_EXPLANATION,
            explain(analyze(serving(secondaries = listOf(secondary(2950, 87))), history())))
        assertEquals(DiagnosticEngine.H15_MODEM_PAIRING_EXPLANATION,
            explain(analyze(serving(), history(shared = mapOf(2950 to setOf(87))))))
    }

    @Test fun `the secondary carriers are read per frequency, valid values only`() {
        val active = serving(secondaries = listOf(
            secondary(2950, 87), secondary(2950, 88), secondary(3350, 12),
            secondary(2950, 87, RadioTech.NR), secondary(null, 5), secondary(2950, 9999)
        ))
        assertEquals(mapOf(2950 to setOf(87, 88), 3350 to setOf(12)), RfStabilityExclusions.secondaryPcisByArfcn(active))
        assertEquals(mapOf(1 to setOf(2, 3), 4 to setOf(5)),
            RfStabilityExclusions.merge(mapOf(1 to setOf(2)), mapOf(1 to setOf(3), 4 to setOf(5))))
    }

    // --- Emparejamiento del módem en la base (storage/SiblingPciSharing) ----------------------

    private val recent = mapOf(2950 to setOf(87, 259))

    @Test fun `the report rows - PCI 87 also on 12447746 of the same eNB 48624`() {
        assertEquals(48624L, LteSite.enodeB("12447750"))
        assertEquals(48624L, LteSite.enodeB("12447746"))
        val rows = listOf(
            SiblingPciSharing.Row("12447746", 87, 2950),    // sector 2 del mismo eNB
            SiblingPciSharing.Row("N/A", 87, 2950),         // la fila N/A-N/A-0-0: sin emplazamiento
            SiblingPciSharing.Row("0", 87, 2950),
            SiblingPciSharing.Row("12447750", 87, 2950)     // la propia celda no cuenta
        )
        assertEquals(mapOf(2950 to setOf(87)), SiblingPciSharing.compute("12447750", RadioTech.LTE, recent, rows))
    }

    @Test fun `only another sector of the same eNB on the same carrier counts`() {
        val rows = listOf(
            SiblingPciSharing.Row("12447746", 87, 3350),    // otra portadora
            SiblingPciSharing.Row("12460000", 87, 2950),    // otro eNB (48671)
            SiblingPciSharing.Row("12447746", 300, 2950),   // otro PCI
            SiblingPciSharing.Row("12447746", null, 2950),
            SiblingPciSharing.Row("12447746", 87, null)
        )
        assertTrue(SiblingPciSharing.compute("12447750", RadioTech.LTE, recent, rows).isEmpty())
        val sibling = listOf(SiblingPciSharing.Row("12447746", 87, 2950))
        assertTrue("solo LTE", SiblingPciSharing.compute("12447750", RadioTech.NR, recent, sibling).isEmpty())
        assertTrue("CID no ECI", SiblingPciSharing.compute("N/A", RadioTech.LTE, recent, sibling).isEmpty())
    }

    @Test fun `the query pairs leave out rows without carrier`() {
        val st = CellRfStability(
            totalObservations = 10, distinctPci = emptyList(), distinctArfcn = emptyList(),
            recentPciByArfcn = mapOf(2950 to listOf(87 to 3, 259 to 2), CellRfStability.UNKNOWN_ARFCN to listOf(5 to 1))
        )
        assertEquals(mapOf(2950 to setOf(87, 259)), SiblingPciSharing.recentPairs(st))
    }
}
