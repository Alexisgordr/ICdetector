package com.alexisgordr.icdetector.core

import com.alexisgordr.icdetector.core.ScenarioHarness.Companion.lte
import com.alexisgordr.icdetector.core.ScenarioHarness.Companion.lteNeighbour
import com.alexisgordr.icdetector.models.HeuristicStatus
import com.alexisgordr.icdetector.models.MccAbstention
import com.alexisgordr.icdetector.models.ServiceRegistrationState
import com.alexisgordr.icdetector.models.ServiceStateSnapshot
import com.alexisgordr.icdetector.ui.localizeTerminalLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 3.2.0 (#59) — H3 on a test, private or unallocated MCC. Before, a commercial SIM on 001-01 was
 * `H3(roaming)` whenever Android declared roaming (expected on a registration with another MCC) and
 * `H3(frontera)` on a rig with two cells: the default network code of a home-made base station was
 * the one case H3 could not see.
 */
class TestPlmnRuleTest {
    private fun service(sim: String = "22610", network: String = "00101", roaming: Boolean = false) = ServiceStateSnapshot(
        timestampMs = 1L, state = ServiceRegistrationState.IN_SERVICE, roaming = roaming, operatorNumeric = network, simOperator = sim
    )
    private fun cell(mcc: String, mnc: String = "01") = lte().copy(mcc = mcc, mnc = mnc)

    @Test fun `which codes can never be a roaming partner`() {
        listOf(0, 1, 2, 100, 199, 800, 850, 899, 999).forEach { assertTrue("$it", TestPlmn.isNeverRoamable(it)) }
        // Geographic codes, and the shared 9xx block except 999 (901: international networks).
        listOf(200, 202, 214, 226, 310, 460, 799, 900, 901, 991, 998).forEach { assertFalse("$it", TestPlmn.isNeverRoamable(it)) }
        assertEquals("001", TestPlmn.format(1)); assertEquals("000", TestPlmn.format(0)); assertEquals("214", TestPlmn.format(214))
        assertEquals(1, TestPlmn.TEST_MCC); assertEquals(999, TestPlmn.PRIVATE_MCC)
    }

    @Test fun `001-01 with roaming declared fails - it used to abstain`() {
        val r = MccConsistencyRule.evaluate(cell("001"), emptyList(), service(roaming = true))
        assertEquals(HeuristicStatus.FAILED, r.status)
        assertTrue(r.testPlmn)
        assertNull(r.abstention)
        assertEquals("Inconsistencia MCC: servidora 001 es un código de pruebas o no asignado (SIM 226)", r.failReason)
        assertTrue(r.failReason!!.startsWith(MccConsistencyRule.REASON_PREFIX))
    }

    @Test fun `a second cell of the rig announcing 001 is not a border`() {
        val twin = lteNeighbour(-80).copy(mcc = "001", mnc = "01")
        val r = MccConsistencyRule.evaluate(cell("001"), listOf(twin), service())
        assertEquals(HeuristicStatus.FAILED, r.status)
        assertTrue(r.testPlmn)
    }

    @Test fun `private and unallocated codes, and a serving MCC known only from the service state`() {
        listOf("999", "000", "150", "850").forEach { mcc ->
            assertEquals(mcc, HeuristicStatus.FAILED, MccConsistencyRule.evaluate(cell(mcc), emptyList(), service(roaming = true)).status)
        }
        val fromService = MccConsistencyRule.evaluate(cell("N/A"), emptyList(), service(network = "99901", roaming = true))
        assertEquals(HeuristicStatus.FAILED, fromService.status)
        assertEquals("Inconsistencia MCC: servidora 999 es un código de pruebas o no asignado (SIM 226)", fromService.failReason)
    }

    @Test fun `a lab SIM on its own test network passes`() {
        val r = MccConsistencyRule.evaluate(cell("001"), emptyList(), service(sim = "00101"))
        assertEquals(HeuristicStatus.PASSED, r.status)
        assertFalse(r.testPlmn)
    }

    @Test fun `real countries are judged as before`() {
        val abroad = MccConsistencyRule.evaluate(cell("208"), emptyList(), service(network = "20801", roaming = true))
        assertEquals(MccAbstention.ROAMING, abroad.abstention)
        val border = MccConsistencyRule.evaluate(cell("208"), listOf(lteNeighbour(-80).copy(mcc = "208")), service(network = "20801"))
        assertEquals(MccAbstention.BORDER, border.abstention)
        val plain = MccConsistencyRule.evaluate(cell("208"), emptyList(), service(network = "20801"))
        assertEquals(HeuristicStatus.FAILED, plain.status)
        assertFalse(plain.testPlmn)
        assertEquals(MccConsistencyRule.failReason(208, 226), plain.failReason)
        // 901, the shared international code: roaming there is real.
        assertEquals(MccAbstention.ROAMING, MccConsistencyRule.evaluate(cell("901"), emptyList(), service(network = "90128", roaming = true)).abstention)
        // Without a SIM or a service state there is nothing to compare, test code or not.
        assertEquals(MccAbstention.NO_SERVICE_STATE, MccConsistencyRule.evaluate(cell("001"), emptyList(), null).abstention)
        assertEquals(MccAbstention.NO_SIM, MccConsistencyRule.evaluate(cell("001"), emptyList(), service(sim = "")).abstention)
    }

    @Test fun `through the analyzer - minus 30, not suspicious alone, and the row says why`() {
        val out = ThreatAnalyzer.analyzeThreats(cell("001"), emptyList(), emptyList(), null, serviceState = service(roaming = true))
        assertEquals(HeuristicStatus.FAILED, out.heuristicReport.mccConsistency)
        assertTrue(out.heuristicReport.mccTestPlmn)
        assertNull(out.heuristicReport.mccAbstention)
        assertEquals(70, out.securityScore)
        assertFalse("one rule alone never alarms", out.isSuspicious)
        assertTrue(out.suspiciousReason.orEmpty().contains("servidora 001 es un código de pruebas o no asignado (SIM 226)"))
        // A real foreign network with roaming still abstains through the analyzer.
        val abroad = ThreatAnalyzer.analyzeThreats(cell("208"), emptyList(), emptyList(), null, serviceState = service(network = "20801", roaming = true))
        assertEquals(HeuristicStatus.NOT_EVALUATED, abroad.heuristicReport.mccConsistency)
        assertFalse(abroad.heuristicReport.mccTestPlmn)
    }

    /** The lab case of #59: a 2G test network with roaming declared. H3 plus the 2G rules alarm. */
    @Test fun `with a second rule the test network alarms`() {
        val live = listOf(lteNeighbour(-95), lteNeighbour(-99, pci = 301))
        val catcher = cell("001").copy(dbm = -55)              // far above its neighbours: H2
        val out = ThreatAnalyzer.analyzeThreats(catcher, live, emptyList(), null, serviceState = service(roaming = true))
        assertTrue(ScenarioHarness.failedRuleIds(out).containsAll(setOf("H2", "H3")))
        assertTrue(out.isSuspicious)
    }

    @Test fun `texts - diagnostics and English`() {
        val failed = ThreatAnalyzer.analyzeThreats(cell("001"), emptyList(), emptyList(), null, serviceState = service(roaming = true))
        val inputs = DiagnosticEngine.Inputs(neighborCount = 0, wifiActive = false, locationAvailable = true, historyWithLocation = 10,
            previousBandAvailable = true, signalBaseline = null, rfFingerprint = null, rfStability = null, reputation = null)
        assertEquals(DiagnosticEngine.H3_TEST_PLMN_EXPLANATION, DiagnosticEngine.explain(failed, inputs).first { it.id == 3 }.explanation)
        val plain = ThreatAnalyzer.analyzeThreats(cell("208"), emptyList(), emptyList(), null, serviceState = service(network = "20801"))
        assertEquals(DiagnosticEngine.H3_FAILED_EXPLANATION, DiagnosticEngine.explain(plain, inputs).first { it.id == 3 }.explanation)
        assertEquals("MCC inconsistency: serving 001 is a test or unallocated code (SIM 226)", localizeTerminalLine(MccConsistencyRule.testPlmnReason(1, 226)))
        assertEquals("The serving cell's MCC is a test or unallocated code: no SIM can be roaming on it.", localizeTerminalLine(DiagnosticEngine.H3_TEST_PLMN_EXPLANATION))
    }
}
