package com.alexisgordr.icdetector.core

import com.alexisgordr.icdetector.models.HeuristicReport
import com.alexisgordr.icdetector.models.HeuristicStatus
import com.alexisgordr.icdetector.models.StoredReasons
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 3.2.0 (#58) — English text for the forensic export: what is translated and what never is. */
class ExportEnglishTest {
    private val spanish = Regex("[áéíóúñ¿¡]|\\b(celda|vecinas|potencia|lectura|aviso|servidora|señal|sin|con el|del|una|por)\\b", RegexOption.IGNORE_CASE)

    @Test fun `empty and absent stay empty`() {
        assertEquals("", ExportEnglish.of(null))
        assertEquals("", ExportEnglish.of(""))
        assertEquals("", ExportEnglish.ofCell(null))
        assertEquals("", ExportEnglish.ofCell(""))
        assertEquals("3", ExportEnglish.ofCell(3))
    }

    @Test fun `the reasons a row can store come out in English`() {
        val reasons = listOf(
            "Celda aislada", "Salto potencia (>35dB)", "Multitud de MNCs", "Desviación TAC", "Proximidad anómala (TA)", "Vecinos fantasma",
            "Efecto Ping-Pong (Cambios rápidos en parado)", "Transición celular incoherente",
            MccConsistencyRule.failReason(208, 214), MccConsistencyRule.testPlmnReason(1, 226),
            StoredReasons.H15_REASON, StoredReasons.H13_RF_REASON, StoredReasons.h13PowerReason(24),
            "${com.alexisgordr.icdetector.models.SUBTHRESHOLD_PREFIX} Vecinos fantasma"
        )
        reasons.forEach { reason ->
            val english = ExportEnglish.of(reason)
            assertFalse("not translated: $reason", english == reason)
            assertFalse("Spanish left in: $english", spanish.containsMatchIn(english))
        }
        assertEquals("MCC inconsistency: serving 001 is a test or unallocated code (SIM 226)", ExportEnglish.of(MccConsistencyRule.testPlmnReason(1, 226)))
    }

    @Test fun `the lines 3_2_0 writes to the terminal come out in English`() {
        val lines = listOf(
            RfSettleGate.line(RfSettleGate.SettleCause.HANDOVER), RfSettleGate.line(RfSettleGate.SettleCause.RF_CHANGE), RfSettleGate.EXPIRED_LINE,
            GpsFixContinuity.rejectionLine(GpsFixContinuity.Decision.JUMP_UNCONFIRMED, 129_000.0)!!,
            LegacyNetworkCallLabel.LOG_CALL_STARTED_AFTER,
            MaintenanceReport.pruneLine(MaintenanceReport.Prune.Partial(50, 900, 1_000), 120)!!,
            MonitoringControl.STOPPED_LINE
        )
        lines.forEach { line -> assertFalse("Spanish left in: ${ExportEnglish.of(line)}", spanish.containsMatchIn(ExportEnglish.of(line))) }
        val log = ExportEnglish.terminalLog(lines)
        assertEquals("one line per line, same order", lines.map(ExportEnglish::of), log.trimEnd().lines())
        assertTrue(log.endsWith("\n"))
        assertEquals("", ExportEnglish.terminalLog(emptyList()))
    }

    /** `heuristics.csv`: the name and the explanation of each of the 17 rules, as the app writes them. */
    @Test fun `every rule name and explanation of a reading comes out in English`() {
        val inputs = DiagnosticEngine.Inputs(neighborCount = 0, wifiActive = false, locationAvailable = false, historyWithLocation = 0,
            previousBandAvailable = false, signalBaseline = null, rfFingerprint = null, rfStability = null, reputation = null)
        val base = com.alexisgordr.icdetector.models.CellData(isRegistered = true, networkType = "4G LTE", cellId = "1", mnc = "07", tac = "1", dbm = -90, mcc = "214")
        val allFailed = HeuristicCatalog.entries.fold(HeuristicReport()) { r, _ -> r }.copy(
            isolatedCell = HeuristicStatus.FAILED, powerJump = HeuristicStatus.FAILED, mccConsistency = HeuristicStatus.FAILED, mncCount = HeuristicStatus.FAILED,
            tacDeviation = HeuristicStatus.FAILED, taDistance = HeuristicStatus.FAILED, ghostNeighbors = HeuristicStatus.FAILED, arfcnSanity = HeuristicStatus.FAILED,
            pingPong = HeuristicStatus.FAILED, mobileCellId = HeuristicStatus.FAILED, signalBaseline = HeuristicStatus.FAILED, bandDowngrade = HeuristicStatus.FAILED,
            rfStability = HeuristicStatus.FAILED, transitionCoherence = HeuristicStatus.FAILED)
        listOf(HeuristicReport(), allFailed, allFailed.copy(mccTestPlmn = true)).forEach { report ->
            val diagnostics = DiagnosticEngine.explain(base.copy(heuristicReport = report), inputs)
            assertEquals(17, diagnostics.size)
            diagnostics.forEach { d ->
                listOf(d.name, d.explanation).forEach { text ->
                    assertFalse("H${d.id} Spanish left in: ${ExportEnglish.of(text)}", spanish.containsMatchIn(ExportEnglish.of(text)))
                }
            }
        }
    }

    @Test fun `the main card shows the reason in English, or the generic label if nothing could be translated`() {
        assertEquals("Ghost neighbours", com.alexisgordr.icdetector.ui.englishOrFallback("Vecinos fantasma", "Audit updated"))
        assertEquals("Audit updated", com.alexisgordr.icdetector.ui.englishOrFallback("frase que no está en la tabla", "Audit updated"))
        assertEquals("", com.alexisgordr.icdetector.ui.englishOrFallback("", "Audit updated"))
        val screen = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }.resolve("com/alexisgordr/icdetector/ui/MainScreen.kt").readText()
        assertEquals(2, Regex("englishOrFallback\\(").findAll(screen).count())
        assertFalse(screen.contains("if (englishUi) stringResource(R.string.audit_updated) else"))
    }

    /** The codes are data: the same on every phone and in every language. */
    @Test fun `rule codes and identifiers are never translated`() {
        val everyCode = HeuristicReport(
            isolatedCell = HeuristicStatus.NOT_EVALUATED, mobileCellId = HeuristicStatus.NOT_EVALUATED,
            mobileCellIdFixTooOld = true, csgCell = true, rfUnsettledCode = "handover_sin_asentar"
        ).notEvaluatedIds()
        assertTrue(everyCode, everyCode.contains("H11(fix_viejo)") && everyCode.contains("H13(handover_sin_asentar)") && everyCode.contains("(csg)"))
        assertEquals(everyCode, ExportEnglish.of(everyCode))
        listOf("H1(sin_vecinas_modem)", "H15(agregacion)", "H15(emparejamiento_modem)", "H11(fix_sin_confirmar)", "H11(fix_impreciso)", "H13(rf_sin_asentar)",
            "H3(roaming)", "H3(frontera)", "H3(sin_sim)", "H6(ta_gsm)", "H17(sombra)", "H12(retirada)",
            "H1=NOT_EVALUATED(csg);H8=FAILED", "214-07-31601-79362070-LTE", "ICD-2026-12-21-0001", "NEW_SERVING_WHILE_STATIC_AT_MATURE_SITE"
        ).forEach { assertEquals(it, ExportEnglish.of(it)) }
    }

    @Test fun `the exporter adds English at the end and keeps the Spanish file as it was`() {
        val exporter = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }
            .resolve("com/alexisgordr/icdetector/forensics/ForensicExporter.kt").readText()
        assertTrue(exporter.contains("\"required_phases,data_quality_reason,heuristics,reason_en,data_quality_reason_en\")"))
        assertTrue(exporter.contains("appendLine(\"timestamp_utc,heuristic_id,name,status,explanation,name_en,explanation_en\")"))
        assertTrue(exporter.contains("files[\"terminal.log\"] = buildString { terminalLines.forEach { appendLine(it) } }.toByteArray()"))
        val english = exporter.indexOf("files[\"terminal_en.log\"] = english.terminalLog(terminalLines).toByteArray()")
        assertTrue("after the original and before the checksums", english in exporter.indexOf("files[\"terminal.log\"]") until exporter.indexOf("files[\"SHA256SUMS.txt\"]"))
        assertFalse("the heuristics column is data", exporter.contains("english.of(j.optString(\"heuristics\"))"))
    }
}
