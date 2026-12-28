package com.alexisgordr.icdetector.core

import com.alexisgordr.icdetector.models.CellData
import com.alexisgordr.icdetector.models.HeuristicReport
import com.alexisgordr.icdetector.models.HeuristicStatus
import com.alexisgordr.icdetector.ui.localizeTerminalLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 3.2.0 (#54) — H11 does not use a fix that was accepted with nothing to compare it with:
 * `H11(fix_sin_confirmar)`. As in MobileCellIdFixAccuracyTest, the JVM cannot create a Location; the
 * rule is tested on the report and the wiring of the analyzer and the service is read from the source.
 */
class MobileCellIdFixCorroborationTest {
    private val main = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }
    private fun src(path: String) = main.resolve("com/alexisgordr/icdetector/$path").readText()

    @Test fun `only a fix accepted without reference is uncorroborated`() {
        assertFalse(MobileCellIdFixAge.corroborated(acceptedWithoutReference = true))
        assertTrue(MobileCellIdFixAge.corroborated(acceptedWithoutReference = false))
    }

    @Test fun `the abstention is stored as H11(fix_sin_confirmar) with its own text`() {
        val report = HeuristicReport(mobileCellIdFixUncorroborated = true)
        assertTrue(report.notEvaluatedIds().split(";").contains("H11(fix_sin_confirmar)"))
        assertEquals("fix_sin_confirmar", report.abstentionCode("H11"))
        assertEquals(HeuristicReport.H11_FIX_UNCORROBORATED_TEXT, report.abstentionText("H11"))
        assertNull("no other rule takes the code", report.abstentionCode("H13"))
        // The older codes keep their priority and their text.
        assertEquals("fix_viejo", HeuristicReport(mobileCellIdFixTooOld = true, mobileCellIdFixUncorroborated = true).abstentionCode("H11"))
        assertEquals("fix_impreciso", HeuristicReport(mobileCellIdFixImprecise = true, mobileCellIdFixUncorroborated = true).abstentionCode("H11"))
    }

    @Test fun `the diagnostic explains it and it is translated`() {
        val cell = CellData(isRegistered = true, networkType = "4G LTE", cellId = "1", mnc = "07", tac = "1", dbm = -90, mcc = "214",
            heuristicReport = HeuristicReport(mobileCellId = HeuristicStatus.NOT_EVALUATED, mobileCellIdFixUncorroborated = true))
        val inputs = DiagnosticEngine.Inputs(neighborCount = 2, wifiActive = false, locationAvailable = true, historyWithLocation = 10,
            previousBandAvailable = false, signalBaseline = null, rfFingerprint = null, rfStability = null, reputation = null)
        assertEquals(DiagnosticEngine.H11_FIX_UNCORROBORATED_EXPLANATION, DiagnosticEngine.explain(cell, inputs).first { it.id == 11 }.explanation)
        val english = localizeTerminalLine(DiagnosticEngine.H11_FIX_UNCORROBORATED_EXPLANATION)
        assertTrue(english, english.startsWith("N/A: the position rests on a single GPS fix"))
        assertEquals("position resting on a single GPS fix, with no other to back it", localizeTerminalLine(HeuristicReport.H11_FIX_UNCORROBORATED_TEXT))
        assertEquals("GPS fix on hold: jump of 129.0 km not confirmed by a second fix.",
            localizeTerminalLine(GpsFixContinuity.rejectionLine(GpsFixContinuity.Decision.JUMP_UNCONFIRMED, 129_000.0)!!))
        assertEquals("GPS fix on hold: jump of 40.3 km with no cell change.",
            localizeTerminalLine(GpsFixContinuity.rejectionLine(GpsFixContinuity.Decision.JUMP_SAME_CELL, 40_260.0)!!))
    }

    @Test fun `the analyzer drops the position for H11 and reports why`() {
        val analyzer = src("core/ThreatAnalyzer.kt")
        assertTrue(analyzer.contains("val h11FixUncorroborated = currentLocation != null && !h11FixTooOld && !h11FixImprecise && !locationFixCorroborated"))
        assertTrue(analyzer.contains("val h11Location = currentLocation.takeUnless { h11FixTooOld || h11FixImprecise || h11FixUncorroborated }"))
        assertTrue(analyzer.contains("mobileCellIdFixUncorroborated = h11FixUncorroborated,"))
        assertTrue("tests and scenarios keep working without a controller", analyzer.contains("locationFixCorroborated: Boolean = true,"))
    }

    @Test fun `the service and the location controller are wired`() {
        val service = src("service/MiniICService.kt")
        assertTrue(service.contains("locationFixCorroborated = com.alexisgordr.icdetector.core.MobileCellIdFixAge.corroborated(\n                                locationController.acceptedWithoutReference(currentLocation)"))
        assertTrue(service.contains("positionFixToken = currentLocation?.elapsedRealtimeNanos?.takeIf { it > 0 }?.let { it / 1_000_000L }"))
        assertTrue(service.contains("if (temporalConfidence.waitingForNewPosition) locationController.requestPreciseFix()"))
        assertTrue("Stable-Site learns only from a fix of 60 s or less", service.contains(
            "it.accuracy <= 50f && com.alexisgordr.icdetector.core.MobileCellIdFixAge.usable(deliveryFixAgeMs)"))

        val controller = src("service/LocationCollectionController.kt")
        val accept = controller.substringAfter("private fun acceptCandidate(").substringBefore("private fun bootCount()")
        assertTrue("monotonic time, not the civil clock", accept.contains("GpsFixContinuity.Fix(latitude, longitude, elapsedRealtimeNanos / 1_000_000L, accuracy)"))
        assertFalse(accept.contains("GpsFixContinuity.Fix(latitude, longitude, time, accuracy)"))
        assertTrue(accept.contains("sameCellSinceReference = reference != null && handoversSinceAccepted == 0"))
        assertTrue(accept.contains(".takeIf { decision == GpsFixContinuity.Decision.ACCEPTED_NO_REFERENCE }"))
        assertTrue("a rejected fix is logged once", accept.contains("candidate.elapsedRealtimeNanos != lastLoggedJumpNanos"))
        assertTrue(controller.substringAfter("fun onHandover(").substringBefore("updateOnMain()").contains("handoversSinceAccepted++"))
        assertTrue("an unknown past is not 'same cell'", controller.substringAfter("private fun restoreReference()").substringBefore("\n    }\n").contains("handoversSinceAccepted = 1"))
        assertTrue(controller.substringAfter("fun forgetLastAccepted()").substringBefore("\n    }\n").contains("continuity.reset()"))
    }
}
