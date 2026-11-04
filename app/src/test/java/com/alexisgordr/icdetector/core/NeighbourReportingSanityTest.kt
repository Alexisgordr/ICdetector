package com.alexisgordr.icdetector.core

import com.alexisgordr.icdetector.core.NeighbourReportingSanity.Verdict
import com.alexisgordr.icdetector.models.CellData
import com.alexisgordr.icdetector.models.HeuristicReport
import com.alexisgordr.icdetector.models.HeuristicStatus
import com.alexisgordr.icdetector.models.RadioTech
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 3.1.8 — H1 con módems que nunca dan vecinas (Galaxy S22, `Neighbours raw=0` en todas las entregas).
 * Ventana por tecnología: NO_NEIGHBOURS con ≥ 3 emplazamientos y 0 entregas con vecinas; REAL con
 * más del 5 % con vecinas; si no, se mantiene. Solo con REAL se evalúa H1.
 */
class NeighbourReportingSanityTest {

    private fun lte(cid: String, dbm: Int = -70) = CellData(
        isRegistered = true, networkType = "4G LTE", cellId = cid, mnc = "10", tac = "7001",
        dbm = dbm, mcc = "226", radioTech = RadioTech.LTE, arfcn = 2950, pci = 259
    )
    private val neighbour = CellData(
        isRegistered = false, networkType = "4G LTE", cellId = "999", mnc = "10", tac = "7001",
        dbm = -100, mcc = "226", radioTech = RadioTech.LTE
    )

    /** Tres eNB distintos (48624, 48625, 48626) y dos sectores del primero. */
    private val sites = listOf("12447750", "12447746", "12448000", "12448256")
    private val threeSites = listOf(sites[0], sites[2], sites[3])

    @Test fun `no neighbours on three distinct sites is NO_NEIGHBOURS`() {
        val s = NeighbourReportingSanity()
        repeat(20) { s.observe(lte(sites[0]), emptyList()) }
        repeat(20) { s.observe(lte(sites[1]), emptyList()) }
        assertEquals("dos sectores del mismo eNB son un emplazamiento", Verdict.UNKNOWN, s.verdict(RadioTech.LTE))
        repeat(20) { s.observe(lte(sites[2]), emptyList()) }
        assertEquals(Verdict.UNKNOWN, s.verdict(RadioTech.LTE))
        assertTrue("el cambio de veredicto pide guardar", s.observe(lte(sites[3]), emptyList()))
        assertEquals(Verdict.NO_NEIGHBOURS, s.verdict(RadioTech.LTE))
        assertEquals(3, s.distinctSites(RadioTech.LTE))
        assertEquals("cada tecnología por separado", Verdict.UNKNOWN, s.verdict(RadioTech.NR))
    }

    @Test fun `a long stretch on one site without neighbours decides nothing`() {
        val s = NeighbourReportingSanity()
        repeat(500) { s.observe(lte(sites[0]), emptyList()) }
        assertEquals(Verdict.UNKNOWN, s.verdict(RadioTech.LTE))
        assertEquals(NeighbourReportingSanity.WINDOW, s.windowSize(RadioTech.LTE))
    }

    @Test fun `deliveries with neighbours are REAL`() {
        val s = NeighbourReportingSanity()
        s.observe(lte(sites[0]), listOf(neighbour))
        assertEquals(Verdict.REAL, s.verdict(RadioTech.LTE))
    }

    @Test fun `verdicts move both ways when the window justifies it`() {
        val s = NeighbourReportingSanity()
        repeat(50) { s.observe(lte(threeSites[it % 3]), listOf(neighbour)) }
        assertEquals(Verdict.REAL, s.verdict(RadioTech.LTE))
        // Una ventana entera sin vecinas en tres emplazamientos: NO_NEIGHBOURS.
        repeat(NeighbourReportingSanity.WINDOW) { s.observe(lte(threeSites[it % 3]), emptyList()) }
        assertEquals(Verdict.NO_NEIGHBOURS, s.verdict(RadioTech.LTE))
        // Una vecina suelta (≤ 5 %) no basta para volver a REAL, pero sí deja la ventana indecisa.
        s.observe(lte(sites[0]), listOf(neighbour))
        assertEquals(Verdict.NO_NEIGHBOURS, s.verdict(RadioTech.LTE))
        // Más del 5 %: REAL de nuevo (p. ej. tras una actualización del módem).
        repeat(10) { s.observe(lte(sites[0]), listOf(neighbour)) }
        assertEquals(Verdict.REAL, s.verdict(RadioTech.LTE))
    }

    @Test fun `the window is persisted and restored`() {
        val prefs = MemoryPrefs()
        val s = NeighbourReportingSanity()
        repeat(30) { s.observe(lte(threeSites[it % 3]), emptyList()) }
        assertEquals(Verdict.NO_NEIGHBOURS, s.verdict(RadioTech.LTE))
        NeighbourReportingEvidenceStore(prefs).persist(s)
        assertTrue(prefs.values.getValue("nb_window_LTE").startsWith("v1|NO_NEIGHBOURS|"))

        val restored = NeighbourReportingSanity()
        NeighbourReportingEvidenceStore(prefs).restore(restored)
        assertEquals(Verdict.NO_NEIGHBOURS, restored.verdict(RadioTech.LTE))
        assertEquals(30, restored.windowSize(RadioTech.LTE))
        assertEquals(s.summary(RadioTech.LTE), restored.summary(RadioTech.LTE))
        assertEquals(Verdict.UNKNOWN, restored.verdict(RadioTech.GSM))
    }

    @Test fun `an undecided window keeps the stored verdict, a deciding one wins`() {
        val s = NeighbourReportingSanity()
        assertTrue(s.restore(RadioTech.LTE, "v1|REAL|5,0,site:LTE:226-10-48624"))
        assertEquals("la ventana no decide: se conserva el guardado", Verdict.REAL, s.verdict(RadioTech.LTE))
        assertTrue(s.restore(RadioTech.LTE, "v1|REAL|5,0,a;5,0,b;5,0,c"))
        assertEquals("la ventana decide por sí sola", Verdict.NO_NEIGHBOURS, s.verdict(RadioTech.LTE))
    }

    @Test fun `an unreadable summary is ignored`() {
        val s = NeighbourReportingSanity()
        listOf("", "v0|REAL|", "v1|MAYBE|", "v1|REAL|x,0,a", "v1|REAL|3,2,a", "v1|REAL|999,1,a").forEach {
            assertFalse(it, s.restore(RadioTech.LTE, it))
        }
        assertEquals(Verdict.UNKNOWN, s.verdict(RadioTech.LTE))
    }

    // --- H1 en el analizador ------------------------------------------------------------------

    private fun h1(verdict: Verdict, neighbours: List<CellData> = emptyList()) = ThreatAnalyzer.analyzeThreats(
        active = lte(sites[0]), neighbors = neighbours, cellChangeHistory = emptyList(),
        currentLocation = null, neighbourReporting = verdict
    )

    @Test fun `with NO_NEIGHBOURS, H1 is N-A with its reason`() {
        val r = h1(Verdict.NO_NEIGHBOURS)
        assertEquals(HeuristicStatus.NOT_EVALUATED, r.heuristicReport.isolatedCell)
        assertTrue("H1(sin_vecinas_modem)" in r.heuristicReport.notEvaluatedIds().split(";"))
        assertEquals(HeuristicReport.H1_NO_NEIGHBOURS_TEXT, r.heuristicReport.abstentionText("H1"))
        assertEquals(100, r.securityScore)
    }

    @Test fun `while undecided, H1 also abstains`() {
        val r = h1(Verdict.UNKNOWN)
        assertEquals(HeuristicStatus.NOT_EVALUATED, r.heuristicReport.isolatedCell)
        assertTrue("H1(vecinas_sin_verificar)" in r.heuristicReport.notEvaluatedIds().split(";"))
        assertEquals(100, r.securityScore)
    }

    @Test fun `with REAL, H1 is evaluated as before`() {
        val isolated = h1(Verdict.REAL)
        assertEquals(HeuristicStatus.FAILED, isolated.heuristicReport.isolatedCell)
        assertEquals(85, isolated.securityScore)
        assertEquals(HeuristicStatus.PASSED, h1(Verdict.REAL, listOf(neighbour)).heuristicReport.isolatedCell)
    }

    @Test fun `a stream without neighbours on three sites ends with H1 N-A, one with neighbours evaluates`() {
        val none = NeighbourReportingSanity()
        sites.forEach { cid -> repeat(10) { none.observe(lte(cid), emptyList()) } }
        assertEquals(HeuristicStatus.NOT_EVALUATED, h1(none.verdict(RadioTech.LTE)).heuristicReport.isolatedCell)
        assertTrue(h1(none.verdict(RadioTech.LTE)).heuristicReport.isolatedCellNoNeighbours)

        val some = NeighbourReportingSanity()
        sites.forEach { cid -> repeat(10) { some.observe(lte(cid), if (it % 2 == 0) listOf(neighbour) else emptyList()) } }
        assertEquals(Verdict.REAL, some.verdict(RadioTech.LTE))
        assertEquals(HeuristicStatus.FAILED, h1(some.verdict(RadioTech.LTE)).heuristicReport.isolatedCell)
    }

    @Test fun `the CSG reason still wins over the neighbour verdict`() {
        val csg = lte(sites[0]).copy(csg = com.alexisgordr.icdetector.models.CsgInfo(true, 7, null))
        val known = com.alexisgordr.icdetector.models.CellReputation(observations = 40, distinctDays = 5, cleanRatio = 1.0, trustScore = 50)
        val r = ThreatAnalyzer.analyzeThreats(active = csg, neighbors = emptyList(), cellChangeHistory = emptyList(),
            currentLocation = null, reputation = known, neighbourReporting = Verdict.NO_NEIGHBOURS)
        assertEquals("csg", r.heuristicReport.abstentionCode("H1"))
    }

    @Test fun `diagnostics explain both abstentions`() {
        fun explain(c: CellData) = DiagnosticEngine.explain(c, DiagnosticEngine.Inputs(
            neighborCount = 0, wifiActive = false, locationAvailable = false, historyWithLocation = 0,
            previousBandAvailable = false, signalBaseline = null, rfFingerprint = null, rfStability = null, reputation = null
        )).first { it.id == 1 }.explanation
        assertEquals(DiagnosticEngine.H1_NO_NEIGHBOURS_EXPLANATION, explain(h1(Verdict.NO_NEIGHBOURS)))
        assertEquals(DiagnosticEngine.H1_NEIGHBOURS_UNVERIFIED_EXPLANATION, explain(h1(Verdict.UNKNOWN)))
    }

    @Test fun `the service observes every delivery before the analysis and passes the verdict`() {
        val main = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }
        val service = main.resolve("com/alexisgordr/icdetector/service/MiniICService.kt").readText()
        val observe = service.indexOf("neighbourSanity.observe(serving, neighbors)")
        val analysis = service.indexOf("ThreatAnalyzer.analyzeThreats(")
        assertTrue(observe in 1 until analysis)
        assertTrue(service.contains("neighbourReporting = neighbourVerdict"))
        assertTrue(service.contains("restoreNeighbourSanityEvidence()"))
        assertTrue(service.contains("persistNeighbourSanityEvidence()"))
    }

    @Test fun `the terminal lines`() {
        assertEquals(
            "Vecinas LTE: el módem no informa de celdas vecinas (3 emplazamientos distintos sin ninguna); H1 no se evalúa.",
            NeighbourReportingSanity.logLine(RadioTech.LTE, Verdict.NO_NEIGHBOURS, 3)
        )
        assertEquals("Vecinas NR: el módem informa de celdas vecinas; H1 se evalúa.",
            NeighbourReportingSanity.logLine(RadioTech.NR, Verdict.REAL, 0))
        assertEquals(null, NeighbourReportingSanity.logLine(RadioTech.LTE, Verdict.UNKNOWN, 0))
    }

    private class MemoryPrefs : TimingAdvanceEvidenceStore.Prefs {
        val values = HashMap<String, String>()
        override fun getString(key: String): String? = values[key]
        override fun getStringSet(key: String): Set<String>? = null
        override fun contains(key: String): Boolean = key in values
        override fun write(put: Map<String, String>, remove: Set<String>) {
            remove.forEach { values.remove(it) }
            values.putAll(put)
        }
    }
}
