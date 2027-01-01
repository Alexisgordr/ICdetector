package com.alexisgordr.icdetector.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v2.10.6 — Con la interfaz en inglés el terminal mostraba líneas a medio traducir: frases largas
 * rotas por entradas cortas aplicadas antes ("La condición anómala…") y mensajes sin entrada.
 * Cada línea es la que generan hoy el servicio, la auditoría y los diagnósticos; tras traducir no
 * debe quedar ninguna palabra en castellano.
 */
class TerminalLocalizationCoverageTest {
    private val spanish = Regex(
        "[áéíóúñ¿¡]|\\b(de|del|la|las|el|los|en|con|sin|por|para|que|una|se|es|ya|al|hay|celda|celdas|" +
            "antena|ciclo|ciclos|muestras|registro|registrado|sitio|movimiento|vecinos|vecina|capacidad|" +
            "madurez|datos|red|respuesta|origen|destino|pero|zonas|recorridos|centros|todavía|aún|sobre|" +
            "fantasma|cifrado|potencia|espectro|portadoras|ubicación|alimentación|verificar|pendiente|" +
            "resultado|alarma|observaciones|reglas|frecuencia|sospechosa|huella|identidad|confirmando)\\b",
        RegexOption.IGNORE_CASE
    )

    private val lines = listOf(
        // 3.2.1 (#69) — La «o» suelta y los errores de export.
        "⚠ Recolección interrumpida 2h 5min — sin registrar nada desde la última escritura. Revisa si el servicio se detuvo (reinicio del móvil, OTA o batería agotada).",
        "El destino no permitió abrir el archivo",
        "No se pudo abrir el destino del caso forense",
        "No se pudo abrir el destino de la topología",
        "No se pudo abrir el destino de Geometry",
        "Export incompleto: la base de datos declara 10 filas y se escribieron 8. No se da por bueno un export parcial.",
        // 3.2.1 — Identidad en sombra.
        com.alexisgordr.icdetector.core.IdentityConsistencyShadow.LOG_TAG + " " +
            com.alexisgordr.icdetector.core.IdentityConsistencyShadow.tacLine("40001", "40000", rfSettled = true),
        com.alexisgordr.icdetector.core.IdentityConsistencyShadow.LOG_TAG + " " +
            com.alexisgordr.icdetector.core.IdentityConsistencyShadow.tacLine("40001", "40000", rfSettled = false),
        com.alexisgordr.icdetector.core.IdentityConsistencyShadow.LOG_TAG + " " +
            com.alexisgordr.icdetector.core.IdentityConsistencyShadow.bandwidthLine(5_000, 20_000),
        // 3.0 (corte de campaña) — H8, aviso de calidad de dato.
        "[HEUR] 8. Calidad de dato ARFCN: FAILED",
        "Calidad de dato: EARFCN 4G fuera de la tabla 3GPP",
        "[sub-umbral] Inconsistencia MCC | Calidad de dato: NR-ARFCN 5G fuera de la tabla 3GPP",
        "Calidad de dato: el módem informa un canal fuera de la tabla 3GPP. No es evidencia de ataque y no resta puntos.",
        // 3.0 — Poda omitida por la guardia del reloj.
        "[SYS] ⚠️ Poda de histórico omitida: el reloj del teléfono va por delante de la última observación guardada; no se ha borrado nada.",
        "[SYS] ⚠️ Poda de histórico omitida: borraría 900 registros (de 1000; más del 25 %); ¿reloj adelantado? No se ha borrado nada.",
        // 3.0 — Watchdog de callbacks.
        "[SYS] Watchdog: callbacks de telefonía reiniciados; 45 s sin entregas de celdas.",
        // 3.1.7 (#49) — Recuperación de los callbacks de telefonía.
        "[SYS] Sin celdas: la ubicación del sistema está apagada; no se reinician los callbacks de telefonía.",
        "[SYS] Sin celdas: falta el permiso de ubicación precisa; no se reinician los callbacks de telefonía.",
        "[SYS] Tope de callbacks de telefonía: se desregistran los anteriores antes de registrar.",
        // 3.2.0 (#62) — Detenido por el usuario.
        "[SYS] " + com.alexisgordr.icdetector.core.MonitoringControl.STOPPED_LINE,
        // 3.2.0 (#64) — Por qué no hay celdas, y el hueco al volver.
        "[SYS] " + com.alexisgordr.icdetector.core.NoCellsLog.LOCATION_OFF,
        "[SYS] " + com.alexisgordr.icdetector.core.NoCellsLog.NO_PRECISE_LOCATION,
        "[SYS] " + com.alexisgordr.icdetector.core.NoCellsLog.LOCATION_BACK,
        "[SYS] " + com.alexisgordr.icdetector.core.NoCellsLog.PERMISSION_BACK,
        "[SYS] " + com.alexisgordr.icdetector.core.NoCellsLog.resumed(600_000L, com.alexisgordr.icdetector.core.NoCellsCause.Cause.LOCATION_OFF),
        "[SYS] " + com.alexisgordr.icdetector.core.NoCellsLog.resumed(11_100_000L, com.alexisgordr.icdetector.core.NoCellsCause.Cause.NO_PRECISE_LOCATION),
        "[SYS] Watchdog: 5 reinicios seguidos sin celdas; no se reinicia más hasta que cambie la ubicación, el permiso o la red.",
        "[SYS] No se pudo registrar DisplayInfo (IllegalStateException); se sigue sin ese callback.",
        "[SYS] No se pudo pedir celdas (IllegalStateException); se reintenta en el siguiente ciclo.",
        // 3.1.8 — H1 con módems que no dan vecinas y H15 con agregación o emparejamiento del módem.
        "[RADIO] " + com.alexisgordr.icdetector.core.NeighbourReportingSanity.logLine(
            com.alexisgordr.icdetector.models.RadioTech.LTE, com.alexisgordr.icdetector.core.NeighbourReportingSanity.Verdict.NO_NEIGHBOURS, 3),
        "[RADIO] " + com.alexisgordr.icdetector.core.NeighbourReportingSanity.logLine(
            com.alexisgordr.icdetector.models.RadioTech.NR, com.alexisgordr.icdetector.core.NeighbourReportingSanity.Verdict.REAL, 0),
        com.alexisgordr.icdetector.core.DiagnosticEngine.H1_NO_NEIGHBOURS_EXPLANATION,
        com.alexisgordr.icdetector.core.DiagnosticEngine.H1_NEIGHBOURS_UNVERIFIED_EXPLANATION,
        com.alexisgordr.icdetector.core.DiagnosticEngine.H15_AGGREGATION_EXPLANATION,
        com.alexisgordr.icdetector.core.DiagnosticEngine.H15_MODEM_PAIRING_EXPLANATION,
        "[HEUR] 1. Celda Aislada: N/A (${com.alexisgordr.icdetector.models.HeuristicReport.H1_NO_NEIGHBOURS_TEXT})",
        "[HEUR] 1. Celda Aislada: N/A (${com.alexisgordr.icdetector.models.HeuristicReport.H1_NEIGHBOURS_UNVERIFIED_TEXT})",
        "[HEUR] 15. Estabilidad de Identidad RF (PCI): N/A (${com.alexisgordr.icdetector.models.HeuristicReport.H15_AGGREGATION_TEXT})",
        "[HEUR] 15. Estabilidad de Identidad RF (PCI): N/A (${com.alexisgordr.icdetector.models.HeuristicReport.H15_MODEM_PAIRING_TEXT})",
        // 3.1.6 (#49) — Lista de celdas nula.
        "[SYS] El sistema no entrega celdas (lista nula); ¿ubicación apagada?",
        // 3.0 (corte de campaña) — Celda CSG.
        "N/A: celda CSG (femtocelda): las reglas de dominancia, proximidad e identidad local no aplican a una celda diseñada para ser aislada.",
        "[HEUR] 1. Celda Aislada: N/A (celda CSG (femtocelda))",
        "[HEUR] 7. Espectro Fantasma: N/A (celda CSG (femtocelda))",
        // 3.0 (corte de campaña) — H9 reservada.
        "N/A: Android no expone el estado de cifrado a aplicaciones sin privilegios; regla reservada.",
        // 3.0 (corte de campaña) — H3: servidora frente a SIM (motivo, abstenciones, diagnóstico).
        "Inconsistencia MCC: servidora 208 ≠ SIM 214, sin roaming ni vecinas con ese MCC",
        "[sub-umbral] Inconsistencia MCC",
        "[HEUR] 3. Consistencia MCC: N/A (sin ServiceState, no se sabe si hay roaming)",
        "[HEUR] 3. Consistencia MCC: N/A (sin MCC de la SIM)",
        "[HEUR] 3. Consistencia MCC: N/A (sin MCC de la servidora)",
        "[HEUR] 3. Consistencia MCC: N/A (MCC distinto del de la SIM con roaming declarado)",
        "[HEUR] 3. Consistencia MCC: N/A (PLMN extranjero con vecinas coherentes (frontera))",
        "El MCC de la servidora coincide con el de la SIM.",
        "El MCC de la servidora no es el de la SIM, sin roaming y sin vecinas con ese MCC.",
        "N/A: faltan datos de la SIM o de la servidora.",
        // 3.0 — H16: posición respecto a las zonas aprendidas.
        "N/A: falta la posición del fix de la celda nueva.",
        "N/A: la posición está fuera de las zonas aprendidas de ambas celdas; entre dos celdas grandes ese salto puede ser normal.",
        "N/A: la posición está en la zona aprendida de la celda nueva, no en la de la anterior.",
        "N/A: la zona aprendida de la celda nueva no queda lo bastante lejos de la posición.",
        "[AUDIT] --- CICLO DE AUDITORÍA (16 REGLAS) · Celda 1234 (214-7-2801) ---",
        // 3.1.0 — H17 en sombra y H12 retirada.
        "[AUDIT] --- CICLO DE AUDITORÍA (17 REGLAS) · Celda 1234 (214-7-2801) ---",
        "[HEUR] 17. Churn de celdas (sombra): N/A (en sombra hasta calibrarla con datos de campaña)",
        "[H17 sombra] 15 min: 3 celdas distintas, 4 cambios; movimiento MOVING (sin evaluar)",
        com.alexisgordr.icdetector.core.DiagnosticEngine.H17_SHADOW_EXPLANATION,
        com.alexisgordr.icdetector.core.DiagnosticEngine.H12_RETIRED_EXPLANATION,
        // 3.1.0 (#47) — H6 con TA de GSM.
        com.alexisgordr.icdetector.core.DiagnosticEngine.H6_GSM_TA_EXPLANATION,
        // 3.1.0 (#43) — H6 con STUB_ZERO y con la unidad sin veredicto.
        com.alexisgordr.icdetector.core.DiagnosticEngine.H6_TA_STUB_EXPLANATION,
        com.alexisgordr.icdetector.core.DiagnosticEngine.H6_TA_UNVERIFIED_EXPLANATION,
        "[HEUR] 6. Proximidad por Timing Advance: N/A (el módem devuelve 0 sin medir el TA)",
        "[HEUR] 6. Proximidad por Timing Advance: N/A (TA aún sin verificar: no se sabe si el módem lo mide)",
        "[HEUR] 6. Proximidad por Timing Advance: N/A (TA de GSM: el paso es de 554 m y no permite afirmar menos de 100 m)",
        "[HEUR] 12. Correlación Latencia + RF: N/A (regla retirada en 3.1.0)",
        "[AUDIT] 6. Proximidad por Timing Advance: NO EVALUADA",
        "[AUDIT] 7. Espectro Fantasma: SUPERADA",
        "[AUDIT] 9. Cifrado Hardware: NO EVALUADA",
        "[AUDIT] 11. Consistencia Geográfica (Cell ID móvil): SUPERADA",
        "[AUDIT] 13. Potencia vs Histórico (Baseline + huella RSRQ/SINR): FALLIDA",
        "[AUDIT] 15. Estabilidad de Identidad RF (PCI): SUPERADA",
        "[SYS] Sin alarma, pero con observaciones: Vecinos fantasma",
        "[SYS] ✅ Sin anomalías en las reglas que pudieron evaluarse.",
        "[TA] El módem no reporta Timing Advance en esta celda (H6 no juzga geometría).",
        "[TA] El módem devuelve 0 en todas las celdas (4 distintas comprobadas): no es una medida, es un campo sin rellenar. No se deduce distancia.",
        "[TA] TA=0 (LTE) → a menos de un paso de TA de la antena (< 78 m). No es una medida de 0 m: es el escalón mínimo.",
        "[TA] TA=3 (LTE) → ~234 m de la antena.",
        "[TA] TA=3 (UNKNOWN) — sin conversión defendible; no se usa para geometría.",
        "[TA] Diagnóstico de TA recuperado del arranque anterior: el módem no rellena el campo (4 celdas distintas con 0). No se deduce distancia.",
        "[RADIO] Primaria declarada sin señal utilizable: ciclo en abstención.",
        "[RADIO] Servidora LTE 1301/48 · portadoras secundarias=[LTE 3350]",
        "[SYS] Ubicación continua activa (24/7). Consumo de batería elevado por diseño: las coordenadas son necesarias para H11, H13 y H16.",
        "[SYS] ⚠ Batería crítica (<10 %): ubicación continua en pausa hasta conectar el cargador.",
        "[SYS] Alimentación recuperada: ubicación continua y recolección 24/7 reanudadas.",
        "[GPS] Incidente localizado: 2 registro(s) con coordenadas precisas",
        "[GPS] Fix preciso obtenido (sin registros pendientes de coordenadas)",
        "[GPS] Coordenadas frescas rellenadas en 3 registro(s)",
        "[SITE] Protección=SHADOW, sitio=detectado, movimiento=STATIONARY (SPEED), vecinos=3 días, capacidad=FULL_IDENTITY, madurez=MATURE, aplicación=SOMBRA: aplicaría SITE_UNVERIFIED",
        "[SITE] Protección=OFF, sitio=no disponible, movimiento=UNKNOWN (NO_FIX), vecinos=0 días, capacidad=NO_NEIGHBOUR_DATA, madurez=NO_SITE_DATA, aplicación=NO ACTIVA",
        "[RADIO] Ping-Pong observado (sin confirmar; sin tono).",
        "[RADIO] Ping-Pong detectado a 42.0 km/h. Ignorando alerta.",
        "[RADIO] Cambios rápidos de celda observados a 0,0 km/h.",
        "🚨 Efecto Ping-Pong confirmado por TemporalConfidence.",
        "[SYS] ⚠️ Poda de histórico fallida (SQLiteDiskIOException): no se ha borrado nada; se reintentará en el próximo mantenimiento.",
        "[SYS] Poda de histórico: 12 registros de más de 120 días eliminados.",
        "[H15] Lectura del historial RF fallida: H15 no se evalúa hasta que vuelva a leerse.",
        "[SITE] Aviso silencioso publicado: cambio inusual de celda en este lugar con el teléfono quieto. No confirma un ataque.",
        "[SITE] Aviso silencioso no mostrado: las notificaciones de la app o su canal están desactivadas. El episodio queda guardado.",
        "[SITE] Aviso silencioso no publicado por un fallo al notificar. El episodio queda guardado.",
        "[SITE] Aviso silencioso omitido: desactivado en Ajustes. El episodio queda guardado.",
        "[H15] Lectura del historial RF restablecida.",
        "[SYS] Análisis temporalmente no disponible por un fallo interno (no es falta de señal ni una anomalía de red): se mantiene el último resultado válido, no actualizado. [SQLiteException]",
        "[SYS] Análisis restablecido: resultado actualizado.",
        "[SYS] Resultado publicado, pero falló el registro o el aviso de este ciclo (historial, incidentes, caja negra o alerta): puede faltar esa parte. [SQLiteException]",
        "N/A: no se pudo leer el historial RF en este ciclo.",
        "Red 2G/3G en uso: cambio desde 4G/5G · última señal anterior observada: -72 dBm · aviso NOTIFY. Puede deberse a cobertura o a llamadas sin VoLTE; no es un ataque confirmado.",
        "Red 2G/3G en uso · señal previa desconocida · aviso OFF. Puede deberse a cobertura o a llamadas sin VoLTE; no es un ataque confirmado.",
        "N/A: sin handover reciente; esperando el siguiente para comprobar la movilidad.",
        "N/A: hay cambios rápidos de celda, pero sin velocidad GPS no se puede saber si estás parado.",
        "[RADIO] Cambios rápidos de celda observados sin velocidad GPS (H10 en N/A).",
        "⚠️ Tope forense superado (25000 muestras) con solo casos abiertos. No se recortan: una captura en curso no se mutila.",
        "No se pudo registrar el fix GPS preciso: timeout",
        "Fix GPS preciso no disponible en 30 s (timeout)",
        "N/A: sin lectura celular válida.",
        "N/A: Wi-Fi activo; se evita atribuir el contexto de red al enlace celular.",
        "Estabilidad de potencia",
        "N/A: no hay TAC válidos de vecinas para contrastar.",
        "N/A: no hay TAC válidos de vecinas de la misma tecnología para contrastar.",
        "N/A: no hay TAC válidos de vecinas de la misma tecnología y el mismo operador para contrastar.",
        "Proximidad por Timing Advance",
        "Espectro de vecinos",
        "N/A: no hay celdas vecinas disponibles para contrastar el espectro.",
        "N/A: no hay celdas vecinas de la misma tecnología para contrastar el espectro.",
        "N/A: hacen falta celdas vecinas de la misma tecnología con potencia para comparar.",
        "Cifrado hardware",
        "N/A: todavía no existe una secuencia temporal utilizable.",
        "N/A: aún no hay observaciones previas geolocalizadas de esta celda.",
        "Baseline y huella RF",
        "Estabilidad de identidad RF",
        "Coherencia de transición celular",
        "N/A: todavía no se ha observado un handover evaluable.",
        "N/A: no hubo cambio de celda.",
        "N/A: el intervalo entre observaciones no permite atribuir el desplazamiento al handover.",
        "[RADIO] H1 en N/A: el módem repite la misma marca de tiempo en sus lecturas, así que no se puede confirmar una celda aislada.",
        "N/A: hubo una interrupción del servicio celular; esta celda es la nueva referencia, no un handover observado.",
        "[H16] N/A: no hay fix GPS en la observación de la celda anterior.",
        "[H16] N/A: el fix GPS de la celda anterior tiene una marca de tiempo inválida o futura.",
        "[H16] N/A: el fix GPS de la celda anterior tiene más de 10 s; una posición reutilizada no demuestra que el móvil estuviera quieto.",
        "[H16] N/A: no hay fix GPS en la observación de la celda nueva.",
        "[H16] N/A: el fix GPS de la celda nueva tiene una marca de tiempo inválida o futura.",
        "[H16] N/A: el fix GPS de la celda nueva tiene más de 10 s; una posición reutilizada no demuestra que el móvil estuviera quieto.",
        "[H16] N/A: las dos observaciones usan el mismo fix GPS; no miden ningún desplazamiento.",
        "[H16] N/A: el fix GPS de la celda nueva es anterior al de la celda anterior.",
        "N/A: baseline geográfico en aprendizaje (3/5 origen, 1/5 destino).",
        "Handover incoherente: el móvil recorrió 120 m, pero las zonas aprendidas quedan a 4000 m y no se solapan. La celda destino se anunciaba como vecina.",
        "Desplazamiento compatible con las zonas históricas (120 m recorridos; centros a 800 m).",
        "La celda destino ya era vecina visible antes del handover.",
        "Inconsistencia RF (PCI/ARFCN) detectada a gran distancia",
        "Multitud de MNCs",
        "Frecuencia (ARFCN) 5G sospechosa",
        "Frecuencia (EARFCN) 4G sospechosa",
        "Cifrado de red no activo según el sistema",
        "Efecto Ping-Pong (Cambios rápidos en parado)",
        "Huella RF incoherente con el historial (RSRQ/SINR muy desviados)",
        "Downgrade de banda forzado (1800MHz→800MHz, B3→B20)",
        "Identidad RF inestable: misma Cell ID alternando PCI en la misma portadora (posible clon)",
        "[2/3 ciclos confirmando]",
        "[sub-umbral] Multitud de MNCs",
        "[sub-umbral] Cambio en identidad celular consolidada (%)",
        "[sub-umbral] Huella RF incoherente con el historial (RSRQ/SINR muy desviados)",
        "[SERVICIO] Estado de servicio: EN SERVICIO · red=21407 (Movistar) · SIM=21407 · datos=LTE no registrado · roaming=no"
    )

    /**
     * 3.0 (corte de campaña) — Los textos que el motor guarda o muestra salen de sus constantes, no de
     * una lista a mano: un motivo nuevo sin traducción rompe este test.
     */
    private val engineTexts: List<String> =
        com.alexisgordr.icdetector.models.MccAbstention.entries.map { it.text } + listOf(
            com.alexisgordr.icdetector.models.HeuristicReport.CSG_ABSTENTION_TEXT,
            com.alexisgordr.icdetector.core.ThreatAnalyzer.H8_LTE_REASON,
            com.alexisgordr.icdetector.core.ThreatAnalyzer.H8_NR_REASON,
            com.alexisgordr.icdetector.core.MccConsistencyRule.failReason(208, 214),
            com.alexisgordr.icdetector.core.DiagnosticEngine.H3_PASSED_EXPLANATION,
            com.alexisgordr.icdetector.core.DiagnosticEngine.H3_FAILED_EXPLANATION,
            "N/A: " + com.alexisgordr.icdetector.core.DiagnosticEngine.H3_UNKNOWN_ABSTENTION,
            com.alexisgordr.icdetector.core.DiagnosticEngine.H8_FAILED_EXPLANATION,
            com.alexisgordr.icdetector.core.DiagnosticEngine.H9_NA_EXPLANATION,
            com.alexisgordr.icdetector.core.DiagnosticEngine.CSG_NA_EXPLANATION,
            com.alexisgordr.icdetector.core.DiagnosticEngine.H11_FIX_TOO_OLD_EXPLANATION,
            com.alexisgordr.icdetector.models.HeuristicReport.H11_FIX_ABSTENTION_TEXT,
            com.alexisgordr.icdetector.models.StoredReasons.H15_REASON,
            com.alexisgordr.icdetector.models.StoredReasons.H13_RF_REASON,
            com.alexisgordr.icdetector.models.StoredReasons.h13PowerReason(20),
            com.alexisgordr.icdetector.models.StoredReasons.confirmingPrefix(2, 3),
            com.alexisgordr.icdetector.models.SUBTHRESHOLD_PREFIX,
            com.alexisgordr.icdetector.models.SITE_UNVERIFIED_PREFIX,
            com.alexisgordr.icdetector.models.LOCAL_TRUST_RECONFIGURATION_REASON
        )

    @Test fun `every text the engine stores or shows from a constant is translated`() {
        val leftovers = engineTexts.map { it to localizeTerminalLine(it) }
            .filter { (source, translated) -> translated == source || spanish.containsMatchIn(translated) }
            .map { (source, translated) -> "$source\n  → $translated" }
        assertTrue(leftovers.joinToString("\n"), leftovers.isEmpty())
    }

    @Test fun `no spanish words remain in english terminal lines`() {
        val leftovers = lines.map { it to localizeTerminalLine(it) }
            .filter { (_, translated) -> spanish.containsMatchIn(translated) }
            .map { (source, translated) -> "$source\n  → $translated" }
        assertTrue(leftovers.joinToString("\n"), leftovers.isEmpty())
    }

    @Test fun `the 3_2_0 stop and no-cells lines read as written in english`() {
        assertEquals("Monitoring stopped by the user. Nothing is collected until it is resumed.",
            localizeTerminalLine(com.alexisgordr.icdetector.core.MonitoringControl.STOPPED_LINE))
        assertEquals("Recording resumed: 10 min without cells (location off).",
            localizeTerminalLine(com.alexisgordr.icdetector.core.NoCellsLog.resumed(600_000L, com.alexisgordr.icdetector.core.NoCellsCause.Cause.LOCATION_OFF)))
        assertEquals("Recording resumed: 3 h 05 min without cells (no precise location permission).",
            localizeTerminalLine(com.alexisgordr.icdetector.core.NoCellsLog.resumed(11_100_000L, com.alexisgordr.icdetector.core.NoCellsCause.Cause.NO_PRECISE_LOCATION)))
        assertEquals("System location is on: waiting for cells.", localizeTerminalLine(com.alexisgordr.icdetector.core.NoCellsLog.LOCATION_BACK))
    }

    @Test fun `the 3_2_1 fixes read as written in english`() {
        assertTrue(localizeTerminalLine("(reinicio del móvil, OTA o batería agotada)").endsWith("(phone restart, OTA or empty battery)"))
        assertEquals("Incomplete export: the database declares 10 rows and the export wrote 8. A partial export is not accepted.",
            exportErrorText("Export incompleto: la base de datos declara 10 filas y se escribieron 8. No se da por bueno un export parcial.", english = true))
        assertEquals("The destination did not allow the file to be opened", exportErrorText("El destino no permitió abrir el archivo", english = true))
        assertEquals("in Spanish the message is shown as it is", "El destino no permitió abrir el archivo", exportErrorText("El destino no permitió abrir el archivo", english = false))
        assertEquals("a message from Android is not touched", "Permission denied", exportErrorText("Permission denied", english = true))
        assertEquals(null, exportErrorText(null, english = true))
        // The sentences in the code are the ones in the table.
        val main = java.io.File("src/main/java/com/alexisgordr/icdetector")
        fun has(path: String, text: String) = assertTrue("$path: $text", main.resolve(path).readText().contains(text))
        has("utils/ExportUtils.kt", "El destino no permitió abrir el archivo")
        has("utils/ExportUtils.kt", "Export incompleto: la base de datos declara \$expected filas y se escribieron \$written. ")
        has("forensics/ForensicExporter.kt", "No se pudo abrir el destino del caso forense")
        has("forensics/TopologyExporter.kt", "No se pudo abrir el destino de la topología")
        has("forensics/GeometryExporter.kt", "No se pudo abrir el destino de Geometry")
    }

    @Test fun `long phrases win over the short words they contain`() {
        assertEquals("Hardware ciphering", localizeTerminalLine("Cifrado hardware"))
        assertEquals("[2/3 cycles confirming]", localizeTerminalLine("[2/3 ciclos confirmando]"))
    }

    @Test fun `subthreshold prefix is translated for display only`() {
        // v2.10.8 — El prefijo guardado (SUBTHRESHOLD_PREFIX) no cambia; solo se traduce al mostrarlo.
        assertEquals("[sub-threshold] Many MNCs", localizeTerminalLine("[sub-umbral] Multitud de MNCs"))
        assertEquals("[sub-umbral]", com.alexisgordr.icdetector.models.SUBTHRESHOLD_PREFIX)
    }

    @Test fun `technical values survive translation`() {
        val translated = localizeTerminalLine(
            "Downgrade de banda forzado (1800MHz→800MHz, B3→B20)"
        )
        assertTrue(translated, translated.contains("(1800MHz→800MHz, B3→B20)"))
        val site = localizeTerminalLine("[SITE] Protección=SHADOW, sitio=detectado, vecinos=3 días, capacidad=FULL_IDENTITY")
        assertTrue(site, site.contains("SHADOW") && site.contains("neighbours=3 days, capability=FULL_IDENTITY"))
    }
}
