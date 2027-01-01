package com.alexisgordr.icdetector.ui

/**
 * Traducción al inglés de las líneas del terminal y de las explicaciones de diagnóstico, que el
 * servicio genera en castellano. Es solo presentación: el texto original se guarda y se exporta tal
 * cual.
 *
 * v2.10.6 — La tabla se aplica de la frase más larga a la más corta. Antes se aplicaba en el orden
 * en que estaba escrita, y una palabra suelta ("anómala") se traducía dentro de una frase larga
 * ("La condición anómala…") antes de que la frase completa pudiera reconocerse, dejando líneas a
 * medio traducir. Separada de Terminal.kt para poder probarla en la JVM.
 */
internal fun localizeTerminalLine(line: String): String {
    var translated = line
    orderedReplacements.forEach { (source, target) -> translated = translated.replace(source, target, ignoreCase = true) }
    return translated
}

/**
 * 3.2.0 — English for a text shown on the main card. If the table translates nothing of a
 * non-blank text, [fallback] (a generic English label) is shown instead of a Spanish sentence.
 * Until 3.1.8 the English interface always showed the generic label there, so the reason of a
 * sub-threshold observation was visible only in Spanish.
 */
/**
 * 3.2.1 (#69) — The text of a failed export, as shown to the user. The exceptions carry Spanish
 * messages whatever the language; with the interface in English they go through the table.
 * A message the table does not know (one from Android itself) is shown as it came.
 */
internal fun exportErrorText(message: String?, english: Boolean): String? =
    if (english && message != null) localizeTerminalLine(message) else message

internal fun englishOrFallback(text: String, fallback: String): String {
    if (text.isBlank()) return text
    val english = localizeTerminalLine(text)
    return if (english == text) fallback else english
}

private val replacements = linkedMapOf(
    // v2.10.8 — Prefijo de las observaciones sub-umbral. El dato guardado sigue en castellano
    // (SUBTHRESHOLD_PREFIX); solo se traduce al mostrarlo.
    "[sub-umbral]" to "[sub-threshold]",
    // 3.0 (#7, B4) — Prefijo de Stable-Site (SITE_UNVERIFIED_PREFIX).
    "[sitio-sin-verificar]" to "[site-unverified]",
    // v2.10.4 — Líneas [RADIO] y [SERVICIO]. Van antes que las genéricas ("Celda ", etc.)
    // y las frases largas antes que las cortas que contienen.
    "[SERVICIO]" to "[SERVICE]",
    "Estado de servicio" to "Service state",
    "EN SERVICIO" to "IN SERVICE",
    "SIN SERVICIO" to "OUT OF SERVICE",
    "SOLO EMERGENCIAS" to "EMERGENCY ONLY",
    "RADIO APAGADA" to "RADIO OFF",
    "red anunciada distinta de la SIM sin roaming" to "network PLMN differs from SIM without roaming",
    "selección manual de red" to "manual network selection",
    " no registrado ·" to " not registered ·",
    " registrado ·" to " registered ·",
    "roaming=sí" to "roaming=yes",
    " · datos=" to " · data=",
    " · red=" to " · network=",
    "sin portadoras secundarias" to "no secondary carriers",
    "portadoras secundarias" to "secondary carriers",
    "estado de conexión" to "connection state",
    "entradas registradas" to "registered entries",
    "Servidora " to "Serving ",
    "Celda de grupo cerrado" to "Closed subscriber group cell",
    "posible femtocelda" to "possible femtocell",
    " nombre=" to " name=",
    "Coordenadas frescas rellenadas" to "Fresh coordinates filled",
    "GPS inestable tras espera" to "GPS unstable after waiting",
    "GPS estabilizado" to "GPS stabilized",
    "Solicitando fix GPS preciso" to "Requesting precise GPS fix",
    "Fix GPS preciso no disponible" to "Precise GPS fix unavailable",
    "Handover celular completado" to "Cellular handover completed",
    // 3.0 (#20)
    "Continuidad interrumpida por pérdida de señal: la confirmación vuelve a empezar." to
        "Continuity interrupted by signal loss: confirmation starts again.",
    "Continuidad interrumpida por un hueco sin lecturas: la confirmación vuelve a empezar." to
        "Continuity interrupted by a gap without readings: confirmation starts again.",
    "Nueva celda" to "New cell",
    "Ping-Pong observado" to "Ping-pong observed",
    "Ubicación continua activa" to "Continuous location active",
    "Batería crítica" to "Critical battery",
    "Alimentación recuperada" to "Power recovered",
    "Modo Avión activo" to "Airplane mode active",
    "Conexión restaurada" to "Connection restored",
    "Escritura en base de datos restablecida" to "Database writes restored",
    "Movimiento detectado" to "Movement detected",
    "ICdetector Engine Iniciado" to "ICdetector engine started",
    "Esperando hooks del módem" to "Waiting for modem callbacks",
    "Error en ciclo de escaneo" to "Scanning-cycle error",
    "se continúa" to "continuing",
    "ubicación continua en pausa" to "continuous location paused",
    "recolección 24/7 reanudadas" to "24/7 collection resumed",
    "Suspendiendo escaneo" to "Pausing scanning",
    "Analizando nueva celda activa" to "Analyzing new serving cell",
    "Fix disponible pero no lo bastante fresco" to "Fix available but not fresh enough",
    "edad desconocida" to "unknown age",
    "Historial NO borrado: hay una restauración en curso." to "History NOT deleted: a restore is in progress.",
    "Historial NO borrado: error " to "History NOT deleted: error ",
    // 3.1.0 (#42) — MonitoringStop.terminalLine.
    "⚠ El monitoreo se detuvo: Android no permitió el servicio en primer plano (" to
        "⚠ Monitoring stopped: Android did not allow the foreground service (",
    "). No se recogió nada hasta este arranque." to "). Nothing was recorded until this start.",
    "Historial borrado: captura forense, episodios y cachés reiniciados." to "History deleted: forensic capture, episodes and caches reset.",
    "se omite el relleno" to "coordinate backfill skipped",
    "espera al fix preciso" to "waiting for a precise fix",
    "sin confirmar; sin tono" to "unconfirmed; no alert tone",
    "Ignorando alerta" to "Ignoring alert",
    "ESCRITURA FALLIDA" to "WRITE FAILED",
    "la base de datos rechaza las filas" to "the database is rejecting rows",
    "disco lleno" to "disk full",
    "La recolección NO está guardando datos" to "Collection is NOT saving data",
    "Coordenada rechazada" to "Coordinate rejected",
    "áreas de seguimiento sin relación entre sí" to "unrelated tracking areas",
    "valor por defecto de la API" to "API default value",
    "no identifica ninguna antena" to "does not identify a cell",
    "de tu posición de referencia" to "from your reference position",
    "índice heurístico" to "heuristic score",
    "CICLO DE AUDITORÍA" to "AUDIT CYCLE",
    "reglas evaluadas" to "rules evaluated",
    "16 REGLAS" to "16 RULES",
    "17 REGLAS" to "17 RULES",
    "sin fallos" to "without failures",
    "Sin anomalías en las reglas que pudieron evaluarse" to "No anomalies in the rules that could be evaluated",
    "Sin alarma, pero con observaciones" to "No alarm, but observations remain",
    "Antena sospechosa detectada" to "Suspicious cell detected",
    "El módem no reporta Timing Advance en esta celda" to "The modem does not report Timing Advance for this cell",
    "no juzga geometría" to "does not assess geometry",
    "de la antena" to "from the cell",
    "sin conversión defendible" to "no defensible conversion",
    "no se usa para geometría" to "not used for geometry",
    "no permite afirmar ni desmentir nada sobre esta antena" to "provides no evidence for or against this cell",
    "Firmas geográficas obtenidas" to "Geographic signatures obtained",
    "Poda de histórico fallida" to "History pruning failed",
    // 3.0 — Poda omitida por la guardia del reloj (RetentionClockGuard).
    "Poda de histórico omitida: el reloj del teléfono va por delante de la última observación guardada; no se ha borrado nada." to
        "History pruning skipped: the phone's clock is ahead of the last stored observation; nothing was deleted.",
    "Poda de histórico omitida: borraría" to "History pruning skipped: it would delete",
    // 3.2.0 — Poda por partes tras una pausa larga.
    // 3.2.0 (#61) — 2G/3G y llamadas de voz.
    "Red 2G/3G en uso durante una llamada (probable llamada sin VoLTE)" to "2G/3G network in use during a call (probably a call without VoLTE)",
    "Red 2G/3G: el cambio coincide con una llamada (probable llamada sin VoLTE). Aviso sustituido por el de llamada." to
        "2G/3G network: the change coincides with a call (probably a call without VoLTE). Notice replaced by the call notice.",
    "Red 2G/3G: sigue en uso un minuto después de terminar la llamada" to "2G/3G network: still in use a minute after the call ended",
    ", sin sonido." to ", no sound.",
    "Poda de histórico por partes: había" to "History pruned in parts: there were",
    "registros caducados (de" to "expired records (of",
    " %). Borrados los " to " %). Deleted the oldest ",
    " más antiguos; el resto, en los próximos mantenimientos. Si la fecha del teléfono no es correcta, corrígela." to
        "; the rest in the next maintenance runs. If the phone's date is wrong, correct it.",
    "registros (de" to "records (of",
    "; más del" to "; more than",
    "¿reloj adelantado? No se ha borrado nada." to "is the clock ahead? Nothing was deleted.",
    "no se ha borrado nada; se reintentará en el próximo mantenimiento." to
        "nothing was deleted; it will be retried at the next maintenance.",
    "Poda de histórico" to "History pruning",
    "registros de más de" to "records older than",
    "días eliminados" to "days deleted",
    "Muestras forenses recortadas" to "Forensic samples trimmed",
    // v2.8.0 — Poda forense por casos completos y salud de la escritura de muestras.
    "Poda forense" to "Forensic pruning",
    "caso(s) cerrado(s) eliminados enteros" to "closed case(s) deleted in full",
    "muestras) para respetar el tope de" to "samples) to respect the cap of",
    "Restantes" to "Remaining",
    "Tope forense superado" to "Forensic cap exceeded",
    "muestras) con solo casos abiertos" to "samples) with only open cases left",
    "No se recortan: una captura en curso no se mutila." to
        "Not trimmed: a capture in progress is never mutilated.",
    "Captura forense degradada — las muestras no se están guardando." to
        "Forensic capture degraded — samples are not being saved.",
    "Captura forense restablecida." to "Forensic capture restored.",
    "Mantenimiento de base de datos fallido" to "Database maintenance failed",
    "No se pudo registrar" to "Could not register",
    "Red 2G/3G en uso: cambio desde 4G/5G" to "2G/3G network in use: change from 4G/5G",
    "Red 2G/3G en uso" to "2G/3G network in use",
    " · aviso " to " · alert ",
    "Lectura del historial RF fallida: H15 no se evalúa hasta que vuelva a leerse." to
        "RF history read failed: H15 is not evaluated until it can be read again.",
    "Lectura del historial RF restablecida." to "RF history read restored.",
    "Análisis temporalmente no disponible por un fallo interno (no es falta de señal ni una anomalía de red): se mantiene el último resultado válido, no actualizado." to
        "Analysis temporarily unavailable due to an internal error (not a missing signal or a network anomaly): the last valid result is kept, not updated.",
    "Análisis restablecido: resultado actualizado." to "Analysis restored: result updated.",
    "Resultado publicado, pero falló el registro o el aviso de este ciclo (historial, incidentes, caja negra o alerta): puede faltar esa parte." to
        "Result published, but this cycle's recording or alert failed (history, incidents, black box or alert): that part may be missing.",
    // 3.0 — StableSiteNotices.LOG_*
    "Aviso silencioso publicado: cambio inusual de celda en este lugar con el teléfono quieto. No confirma un ataque." to
        "Silent notice posted: unusual cell change at this place while the phone was still. It does not confirm an attack.",
    "Aviso silencioso no mostrado: las notificaciones de la app o su canal están desactivadas. El episodio queda guardado." to
        "Silent notice not shown: the app's notifications or their channel are turned off. The episode is kept.",
    "Aviso silencioso no publicado por un fallo al notificar. El episodio queda guardado." to
        "Silent notice not posted because notifying failed. The episode is kept.",
    "Aviso silencioso omitido: desactivado en Ajustes. El episodio queda guardado." to
        "Silent notice skipped: turned off in Settings. The episode is kept.",
    "N/A: no se pudo leer el historial RF en este ciclo." to "N/A: the RF history could not be read in this cycle.",
    "última señal anterior observada" to "last earlier signal observed",
    "señal previa desconocida" to "earlier signal unknown",
    "Puede deberse a cobertura o a llamadas sin VoLTE; no es un ataque confirmado." to
        "It can be caused by coverage or calls without VoLTE; it is not a confirmed attack.",
    "anómala" to "anomalous",
    "Señal sospechosamente fuerte detectada" to "Suspiciously strong signal detected",
    "Efecto Ping-Pong confirmado" to "Ping-pong effect confirmed",
    "detección de cifrado nulo/IMSI: pendiente API Android 16" to "null-cipher/IMSI detection: awaiting Android 16 API",
    "Transición coherente" to "Coherent transition",
    "Transición incoherente" to "Incoherent transition",
    "Estabilidad Potencia" to "Power stability",
    "Potencia vs Histórico" to "Power vs history",
    "Downgrade de Banda" to "Band downgrade",
    "Celda Aislada" to "Isolated cell",
    "Consistencia MCC" to "MCC consistency",
    // 3.0 (corte de campaña) — H3 compara la servidora con la SIM: motivo guardado, abstenciones y diagnóstico.
    "Inconsistencia MCC: servidora" to "MCC inconsistency: serving",
    // 3.2.0 (#59) — MCC de pruebas o no asignado.
    " es un código de pruebas o no asignado (SIM " to " is a test or unallocated code (SIM ",
    "El MCC de la servidora es un código de pruebas o no asignado: ninguna SIM puede estar en roaming en él." to "The serving cell's MCC is a test or unallocated code: no SIM can be roaming on it.",
    ", sin roaming ni vecinas con ese MCC" to ", no roaming and no neighbor with that MCC",
    "Inconsistencia MCC" to "MCC inconsistency",
    "sin ServiceState, no se sabe si hay roaming" to "no ServiceState, roaming unknown",
    "sin MCC de la SIM" to "no SIM MCC",
    "sin MCC de la servidora" to "no serving-cell MCC",
    "MCC distinto del de la SIM con roaming declarado" to "MCC differs from the SIM with roaming declared",
    "PLMN extranjero con vecinas coherentes (frontera)" to "foreign PLMN with consistent neighbors (border)",
    "El MCC de la servidora coincide con el de la SIM." to "The serving cell's MCC matches the SIM's.",
    "El MCC de la servidora no es el de la SIM, sin roaming y sin vecinas con ese MCC." to "The serving cell's MCC is not the SIM's, with no roaming and no neighbor sharing that MCC.",
    "faltan datos de la SIM o de la servidora" to "SIM or serving-cell data missing",
    "Límite MNC" to "MNC limit",
    "Validación Regional TAC" to "Regional TAC validation",
    "Cifrado Nulo" to "Null ciphering",
    // 3.0 (corte de campaña) — H8 es un aviso de calidad de dato.
    "Calidad de dato ARFCN" to "ARFCN data quality",
    "Calidad de dato: EARFCN 4G fuera de la tabla 3GPP" to "Data quality: 4G EARFCN outside the 3GPP table",
    "Calidad de dato: NR-ARFCN 5G fuera de la tabla 3GPP" to "Data quality: 5G NR-ARFCN outside the 3GPP table",
    "Calidad de dato: el módem informa un canal fuera de la tabla 3GPP. No es evidencia de ataque y no resta puntos." to
        "Data quality: the modem reports a channel outside the 3GPP table. It is not evidence of an attack and subtracts no points.",
    "Integridad PCI" to "PCI integrity",
    "Consistencia Geográfica" to "Geographic consistency",
    "Correlación Latencia + RF" to "Latency + RF correlation",
    "Reputación de Celda" to "Cell reputation",
    "Coherencia de Transición" to "Transition coherence",
    "Resultado Global" to "Overall result",
    "Auditoría en curso" to "Audit in progress",
    "Auditoría completada" to "Audit completed",
    "sin datos" to "unavailable",
    "CRÍTICO" to "CRITICAL",
    "El módem devuelve 0 en todas las celdas" to "The modem returns 0 for every cell",
    "distintas comprobadas" to "distinct cells checked",
    "el campo no está poblado y H6 queda N/A" to "the field is unpopulated and H6 remains N/A",
    "a menos de un paso de TA" to "less than one TA step",
    "No es una medida de 0 m" to "This is not a 0 m measurement",
    "es el escalón mínimo" to "it is the minimum step",
    "Consumo de batería elevado por diseño" to "High battery consumption by design",
    "las coordenadas son necesarias" to "coordinates are required",
    "hasta conectar el cargador" to "until the charger is connected",
    "para fijar coordenadas" to "to capture coordinates",
    "reintentando más tarde" to "retrying later",
    "Incidente localizado" to "Incident geolocated",
    "con coordenadas precisas" to "with precise coordinates",
    "Fix preciso obtenido" to "Precise fix obtained",
    "sin registros pendientes de coordenadas" to "no records awaiting coordinates",
    "Diagnóstico de TA recuperado del arranque anterior" to "TA diagnosis restored from the previous run",
    "el módem no rellena el campo" to "the modem does not populate the field",
    "Recolección interrumpida" to "Collection interrupted",
    "sin registrar nada desde la última escritura" to "nothing recorded since the last write",
    "Revisa si el servicio se detuvo" to "Check whether the service stopped",
    "reinicio del móvil" to "phone restart",
    // 3.2.1 (#69) — La «o» suelta quedaba en castellano: "(phone restart, OTA o empty battery)".
    "OTA o batería agotada" to "OTA or empty battery",
    // 3.2.1 (#69) — Errores de export (ExportUtils, ForensicExporter, TopologyExporter, GeometryExporter).
    "El destino no permitió abrir el archivo" to "The destination did not allow the file to be opened",
    "No se pudo abrir el destino del caso forense" to "The destination of the forensic case could not be opened",
    "No se pudo abrir el destino de la topología" to "The destination of the topology could not be opened",
    "No se pudo abrir el destino de Geometry" to "The destination of Geometry could not be opened",
    "Export incompleto: la base de datos declara " to "Incomplete export: the database declares ",
    " filas y se escribieron " to " rows and the export wrote ",
    ". No se da por bueno un export parcial." to ". A partial export is not accepted.",
    "batería agotada" to "empty battery",
    "no se están guardando datos" to "data is not being saved",
    "ya consta en" to "already appears in",
    "registros" to "records",
    "eliminadas" to "deleted",
    "Celda detectada a distancia anómala" to "Cell detected at an anomalous distance",
    "Salto potencia" to "Signal-power jump",
    "Desviación TAC" to "TAC deviation",
    "Suplantación TA" to "TA spoofing",
    "Proximidad anómala" to "Anomalous proximity",
    "Cambios rápidos en parado" to "Rapid changes while stationary",
    "Consistencia geográfica fallida" to "Geographic consistency failed",
    "RF anómalo" to "Anomalous RF",
    "posible MITM" to "possible MITM",
    "Potencia anómala vs historial" to "Anomalous power vs history",
    "Transición celular incoherente" to "Incoherent cellular transition",
    "Episodio multiseñal" to "Multi-signal episode",
    "Cambio en identidad celular consolidada" to "Established local cell identity changed",
    "familias distintas" to "different families",
    // Texto anterior a 3.0: se conserva para traducir registros y casos ya guardados.
    "familias independientes" to "independent families",
    "todavía no se ha observado un handover evaluable" to "no evaluable handover has been observed yet",
    "faltan dos posiciones GPS contemporáneas" to "two contemporaneous GPS positions are unavailable",
    // 3.0 — MiniICService.ISOLATED_TOKEN_STUCK_LOG
    "H1 en N/A: el módem repite la misma marca de tiempo en sus lecturas, así que no se puede confirmar una celda aislada." to
        "H1 N/A: the modem repeats the same timestamp in its readings, so an isolated cell cannot be confirmed.",
    // 3.0 (G4) — HandoverReference.INTERRUPTION_EXPLANATION
    "hubo una interrupción del servicio celular; esta celda es la nueva referencia, no un handover observado." to
        "cellular service was interrupted; this cell is the new reference, not an observed handover.",
    // 3.0 — H16: validación del fix GPS de cada extremo (TransitionCoherence.gpsProblem).
    "no hay fix GPS en la observación de la celda anterior." to
        "there is no GPS fix in the observation of the previous cell.",
    "el fix GPS de la celda anterior tiene una marca de tiempo inválida o futura." to
        "the GPS fix of the previous cell has an invalid or future timestamp.",
    "el fix GPS de la celda anterior tiene más de 10 s; una posición reutilizada no demuestra que el móvil estuviera quieto." to
        "the GPS fix of the previous cell is more than 10 s old; a reused position does not show that the phone was still.",
    "no hay fix GPS en la observación de la celda nueva." to
        "there is no GPS fix in the observation of the new cell.",
    "el fix GPS de la celda nueva tiene una marca de tiempo inválida o futura." to
        "the GPS fix of the new cell has an invalid or future timestamp.",
    "el fix GPS de la celda nueva tiene más de 10 s; una posición reutilizada no demuestra que el móvil estuviera quieto." to
        "the GPS fix of the new cell is more than 10 s old; a reused position does not show that the phone was still.",
    "las dos observaciones usan el mismo fix GPS; no miden ningún desplazamiento." to
        "both observations use the same GPS fix; they measure no movement.",
    "el fix GPS de la celda nueva es anterior al de la celda anterior." to
        "the GPS fix of the new cell is older than that of the previous cell.",
    "la precisión GPS es insuficiente" to "GPS accuracy is insufficient",
    "se exige" to "required",
    "Transición aprendida previamente" to "Previously learned transition",
    "observaciones coherentes" to "coherent observations",
    "baseline geográfico en aprendizaje" to "geographic baseline still learning",
    "Handover incoherente" to "Incoherent handover",
    "el móvil recorrió" to "the phone moved",
    "Desplazamiento compatible con las zonas históricas" to "Movement consistent with historical areas",
    "Datos disponibles; no se observó la condición anómala" to "Data available; the anomalous condition was not observed",
    "La condición anómala de esta regla está presente en el ciclo actual" to "This rule's anomalous condition is present in the current cycle",
    "Wi-Fi activo; se evita atribuir el contexto de red al enlace celular" to "Wi-Fi active; network context is not attributed to the cellular link",
    "sin lectura celular válida" to "no valid cellular reading",
    "hacen falta celdas vecinas con potencia para comparar" to "neighbor cells with signal readings are required for comparison",
    "falta MCC válido en la celda activa o en sus vecinas" to "the serving cell or its neighbors lack a valid MCC",
    "faltan MNC válidos de celdas vecinas" to "valid MNC values from neighbor cells are unavailable",
    "no hay TAC válidos de vecinas para contrastar" to "no valid neighbor TAC values are available for comparison",
    "el módem no entrega un Timing Advance convertible a metros" to "the modem does not provide Timing Advance convertible to meters",
    "no hay celdas vecinas disponibles para contrastar el espectro" to "no neighbor cells are available for spectrum comparison",
    "el módem no entrega ARFCN/EARFCN para esta tecnología" to "the modem does not provide ARFCN/EARFCN for this technology",
    // 3.0 (corte de campaña) — H11 sin fix reciente.
    "el fix GPS tiene más de 60 s (o no se sabe su edad); en movimiento, la posición ya no sería la de esta lectura" to "the GPS fix is older than 60 s (or its age is unknown); when moving, the position would no longer be this reading's",
    "fix GPS de más de 60 s o sin edad conocida" to "GPS fix older than 60 s or of unknown age",
    // 3.0 — Reinicio del watchdog de callbacks.
    "Watchdog: callbacks de telefonía reiniciados;" to "Watchdog: telephony callbacks restarted;",
    // 3.1.8 — H1 con módems que no dan vecinas (NeighbourReportingSanity, HeuristicReport, DiagnosticEngine).
    "este módem no informa nunca de celdas vecinas (sin vecinas en tres o más emplazamientos distintos); una celda sin vecinas no es aquí una señal" to
        "this modem never reports neighbouring cells (no neighbours on three or more distinct sites); a cell without neighbours is not a signal here",
    "todavía no se sabe si el módem informa de celdas vecinas; H1 espera a tenerlo claro" to
        "it is not yet known whether the modem reports neighbouring cells; H1 waits until it is clear",
    "vecinas aún sin verificar: no se sabe si el módem las informa" to "neighbours not verified yet: unknown whether the modem reports them",
    "el módem no informa de celdas vecinas (" to "the modem does not report neighbouring cells (",
    " emplazamientos distintos sin ninguna); H1 no se evalúa." to " distinct sites without any); H1 is not evaluated.",
    "el módem informa de celdas vecinas; H1 se evalúa." to "the modem reports neighbouring cells; H1 is evaluated.",
    "el módem no informa de celdas vecinas" to "the modem does not report neighbouring cells",
    "Vecinas GSM:" to "Neighbours GSM:",
    "Vecinas UMTS:" to "Neighbours UMTS:",
    "Vecinas LTE:" to "Neighbours LTE:",
    "Vecinas NR:" to "Neighbours NR:",
    // 3.1.8 — H15 con agregación en la misma frecuencia y con el emparejamiento erróneo del módem.
    "el otro PCI es una portadora secundaria de esta misma lectura en la misma frecuencia (agregación de portadoras); son la misma conexión, no dos identidades" to
        "the other PCI is a secondary carrier of this same reading on the same frequency (carrier aggregation); they are the same connection, not two identities",
    "el módem atribuye el mismo PCI y la misma frecuencia a otro sector de la misma estación base; es un emparejamiento erróneo, no una alternancia" to
        "the modem attributes the same PCI and frequency to another sector of the same base station; it is a wrong pairing, not an alternation",
    "el otro PCI es una portadora secundaria de esta lectura en la misma frecuencia" to "the other PCI is a secondary carrier of this reading on the same frequency",
    "el módem atribuye ese PCI a otro sector de la misma estación base" to "the modem attributes that PCI to another sector of the same base station",
    // 3.1.7 (#49) — Recuperación de los callbacks de telefonía (TelephonyRecoveryLog).
    "Sin celdas: la ubicación del sistema está apagada; no se reinician los callbacks de telefonía." to "No cells: the system location is off; telephony callbacks are not restarted.",
    "Sin celdas: falta el permiso de ubicación precisa; no se reinician los callbacks de telefonía." to "No cells: the precise location permission is missing; telephony callbacks are not restarted.",
    "Tope de callbacks de telefonía: se desregistran los anteriores antes de registrar." to "Telephony callback cap: the previous ones are unregistered before registering.",
    "reinicios seguidos sin celdas; no se reinicia más hasta que cambie la ubicación, el permiso o la red." to "restarts in a row without cells; no more restarts until location, permission or network changes.",
    "; se sigue sin ese callback." to "; continuing without that callback.",
    "No se pudo pedir celdas" to "Could not request cells",
    "; se reintenta en el siguiente ciclo." to "; retrying on the next cycle.",
    // 3.1.6 (#49) — Lista de celdas nula entregada por el sistema (NullCellDeliveryNotice).
    "El sistema no entrega celdas (lista nula); ¿ubicación apagada?" to "The system delivers no cells (null list); is location turned off?",
    "s sin entregas de celdas." to "s without cell deliveries.",
    // 3.0 (corte de campaña) — Celda CSG: H1/H2/H5/H6/H7 no se evalúan.
    "celda CSG (femtocelda): las reglas de dominancia, proximidad e identidad local no aplican a una celda diseñada para ser aislada" to "CSG cell (femtocell): the dominance, proximity and local-identity rules do not apply to a cell designed to be isolated",
    "celda CSG (femtocelda)" to "CSG cell (femtocell)",
    // 3.1.0 (#46) — H11 con un fix impreciso.
    "el fix GPS no tiene precisión conocida o es peor que 100 m; la posición podría estar lejos de donde se vio la celda" to
        "the GPS fix has no known accuracy or is worse than 100 m; the position could be far from where the cell was seen",
    "fix GPS sin precisión conocida o de más de 100 m" to "GPS fix without known accuracy or worse than 100 m",
    // 3.1.0 (#47) — H6 con TA de GSM (DiagnosticEngine.H6_GSM_TA_EXPLANATION, HeuristicReport.H6_GSM_TA_TEXT).
    "en GSM el Timing Advance va en pasos de 554 m; el índice 0 significa a menos de 554 m, no 0 m, y no permite afirmar que estés a menos de 100 m" to
        "on GSM the Timing Advance comes in 554 m steps; index 0 means closer than 554 m, not 0 m, and cannot show that you are within 100 m",
    "TA de GSM: el paso es de 554 m y no permite afirmar menos de 100 m" to "GSM TA: the step is 554 m and cannot show less than 100 m",
    // 3.1.0 (#43) — H6 con STUB_ZERO y con la unidad sin veredicto.
    "el módem devuelve 0 en celdas distintas sin medir el Timing Advance; ese 0 no es una distancia" to
        "the modem returns 0 on different cells without measuring the Timing Advance; that 0 is not a distance",
    "todavía no se sabe si el módem mide el Timing Advance o devuelve un 0 de relleno; H6 espera a tenerlo claro" to
        "it is not yet known whether the modem measures the Timing Advance or returns a filler 0; H6 waits until it is clear",
    "el módem devuelve 0 sin medir el TA" to "the modem returns 0 without measuring the TA",
    "TA aún sin verificar: no se sabe si el módem lo mide" to "TA not verified yet: unknown whether the modem measures it",
    // 3.1.0 — H17 en sombra (HeuristicReport.H17_SHADOW_TEXT, DiagnosticEngine.H17_SHADOW_EXPLANATION, servicio).
    "en sombra; se registran las celdas distintas y los cambios de 15 min, sin evaluar hasta calibrarla con datos de campaña" to
        "shadow mode; the distinct cells and changes over 15 min are recorded, not evaluated until calibrated with campaign data",
    "en sombra hasta calibrarla con datos de campaña" to "shadow mode until calibrated with campaign data",
    "17. Churn de celdas (sombra)" to "17. Cell churn (shadow)",
    "Churn de celdas (sombra)" to "Cell churn (shadow)",
    "[H17 sombra]" to "[H17 shadow]",
    " celdas distintas, " to " distinct cells, ",
    " cambios; movimiento " to " changes; motion ",
    " (sin evaluar)" to " (not evaluated)",
    // 3.2.1 — Identidad en sombra (IdentityConsistencyShadow): misma celda con otro TAC o con otro ancho de banda.
    "[IDENTIDAD sombra]" to "[IDENTITY shadow]",
    "misma celda con otro TAC: ahora " to "same cell under another TAC: now ",
    "celda conocida con otro ancho de banda: ahora " to "known cell at another bandwidth: now ",
    " MHz, habitual " to " MHz, usual ",
    ", habitual " to ", usual ",
    " [lectura sin asentar]" to " [unsettled reading]",
    " (en sombra, no puntúa)" to " (shadow, not scored)",
    // 3.1.0 — H12 retirada (DiagnosticEngine.H12_RETIRED_EXPLANATION, HeuristicReport.H12_RETIRED_TEXT).
    "regla retirada en 3.1.0 (la correlación de latencia necesitaba conexión a Internet)" to "rule retired in 3.1.0 (the latency correlation needed an Internet connection)",
    "regla retirada en 3.1.0" to "rule retired in 3.1.0",
    // 3.0 (corte de campaña) — H9 reservada.
    "Android no expone el estado de cifrado a aplicaciones sin privilegios; regla reservada" to "Android does not expose ciphering status to unprivileged apps; reserved rule",
    "todavía no existe una secuencia temporal utilizable" to "no usable temporal sequence exists yet",
    "falta una posición GPS reciente" to "a recent GPS position is unavailable",
    "aún no hay observaciones previas geolocalizadas de esta celda" to "this cell has no previous geolocated observations yet",
    "identidad celular insuficiente para comparar" to "insufficient cell identity for comparison",
    // 3.0 (#28)
    "sin vecinas, pendiente de confirmar" to "no neighbours, pending confirmation",
    " entregas)" to " deliveries)",
    // 3.0 (#26)
    "baseline en aprendizaje; se necesitan muestras históricas compatibles" to "baseline still learning; compatible historical samples are required",
    "falta una banda anterior válida (LTE o 5G) de la misma tecnología para comparar" to
        "no previous valid band (LTE or 5G) of the same technology to compare with",
    "la tecnología o banda actual no permite la comparación" to "the current technology or band does not allow comparison",
    "historial RF insuficiente" to "insufficient RF history",
    "observaciones" to "observations",
    "Celda " to "Cell ",
    "Antena " to "Cell ",
    "sobre " to "across ",
    "más tarde" to "later",
    "fresco" to "fresh",
    // v2.10.6 — Frases que llegaban al terminal sin traducir. Van completas: al aplicarse de la más
    // larga a la más corta no las rompen las entradas cortas de arriba.
    // AuditLogController
    "CICLO DE AUDITORÍA" to "AUDIT CYCLE",
    "7. Espectro Fantasma" to "7. Ghost Spectrum",
    "9. Cifrado Hardware" to "9. Hardware Ciphering",
    "11. Consistencia Geográfica (Cell ID móvil)" to "11. Geographic Consistency (moving Cell ID)",
    "13. Potencia vs Histórico (Baseline + huella RSRQ/SINR)" to "13. Power vs History (Baseline + RSRQ/SINR fingerprint)",
    "15. Estabilidad de Identidad RF (PCI)" to "15. RF Identity Stability (PCI)",
    "% sobre " to "% over ",
    "Sin alarma, pero con observaciones:" to "No alarm, but with observations:",
    "Sin anomalías en las reglas que pudieron evaluarse." to "No anomalies in the rules that could be evaluated.",
    "El módem no reporta Timing Advance en esta celda (H6 no juzga geometría)." to "The modem reports no Timing Advance for this cell (H6 does not judge geometry).",
    "El módem devuelve 0 en todas las celdas (" to "The modem returns 0 for every cell (",
    " distintas comprobadas): " to " distinct cells checked): ",
    "no es una medida, es un campo sin rellenar. No se deduce distancia." to "it is not a measurement, it is an empty field. No distance is inferred.",
    "→ a menos de un paso de TA de la antena (<" to "→ less than one TA step from the antenna (<",
    "No es una medida de 0 m: es el escalón mínimo." to "It is not a 0 m measurement: it is the smallest step.",
    " m de la antena." to " m from the antenna.",
    "— sin conversión defendible; no se usa para geometría." to "— no defensible conversion; not used for geometry.",
    "Diagnóstico de TA recuperado del arranque anterior: el módem no rellena el campo " to "TA diagnosis restored from the previous start: the modem does not fill the field ",
    " celdas distintas con 0). No se deduce distancia." to " distinct cells with 0). No distance is inferred.",
    // MiniICService
    "portadoras secundarias=" to "secondary carriers=",
    "sin portadoras secundarias" to "no secondary carriers",
    "Primaria declarada sin señal utilizable: ciclo en abstención." to "Declared primary has no usable signal: cycle abstains.",
    "Ubicación continua activa (24/7). Consumo de batería elevado por diseño: las coordenadas son necesarias para H11, H13 y H16." to "Continuous location active (24/7). High battery use by design: coordinates are needed for H11, H13 and H16.",
    // 3.0 — Modo de ubicación
    "Modo de ubicación adaptativo: GPS continuo solo con la pantalla encendida." to "Adaptive location mode: continuous GPS only while the screen is on.",
    "Modo de ubicación continuo: GPS activo también con la pantalla apagada." to "Continuous location mode: GPS stays active with the screen off.",
    "Modo de ubicación inteligente: intentos GPS breves cada 45 s cuando hay recepción." to "Smart location mode: short GPS attempts every 45 s when reception is available.",
    "Recepción GPS recuperada: reanudando el modo de ubicación." to "GPS reception recovered: resuming the location mode.",
    "Recepción GPS degradada: próximo intento periódico en " to "Poor GPS reception: next periodic attempt in ",
    "El escaneo celular continúa." to "Cellular scanning continues.",
    "No se pudo registrar el GPS continuo: " to "Could not register continuous GPS: ",
    "Batería crítica (<" to "Critical battery (<",
    "%): ubicación continua en pausa hasta conectar el cargador." to "%): continuous location paused until the charger is connected.",
    "Alimentación recuperada: ubicación continua y recolección 24/7 reanudadas." to "Power restored: continuous location and 24/7 collection resumed.",
    "Incidente localizado: " to "Incident located: ",
    " registro(s) con coordenadas precisas" to " record(s) with precise coordinates",
    "Fix preciso obtenido (sin registros pendientes de coordenadas)" to "Precise fix obtained (no records waiting for coordinates)",
    "Protección=" to "Protection=",
    ", sitio=detectado" to ", site=detected",
    ", sitio=no disponible" to ", site=unavailable",
    "movimiento=" to "motion=",
    ", vecinos=" to ", neighbours=",
    " días, capacidad=" to " days, capability=",
    ", madurez=" to ", maturity=",
    ", aplicación=" to ", enforcement=",
    "SOMBRA: aplicaría SITE_UNVERIFIED" to "SHADOW: would apply SITE_UNVERIFIED",
    "=NO ACTIVA" to "=INACTIVE",
    "Coordenadas frescas rellenadas en " to "Fresh coordinates filled in ",
    " registro(s)" to " record(s)",
    "Ping-Pong observado (sin confirmar; sin tono)." to "Ping-Pong observed (unconfirmed; no tone).",
    "Ping-Pong detectado a " to "Ping-Pong detected at ",
    "Cambios rápidos de celda observados a " to "Rapid cell changes observed at ",
    "Cambios rápidos de celda observados sin velocidad GPS (H10 en N/A)." to "Rapid cell changes observed without GPS speed (H10 N/A).",
    "N/A: hay cambios rápidos de celda, pero sin velocidad GPS no se puede saber si estás parado." to "N/A: rapid cell changes, but without GPS speed it is unknown whether you are stationary.",
    "Efecto Ping-Pong confirmado por TemporalConfidence." to "Ping-Pong effect confirmed by TemporalConfidence.",
    "N/A: sin handover reciente; esperando el siguiente para comprobar la movilidad." to "N/A: no recent handover; waiting for the next one to check mobility.",
    "Tope forense superado (" to "Forensic cap exceeded (",
    " muestras) con solo casos abiertos. No se recortan: una captura en curso no se mutila." to " samples) with only open cases. Nothing is trimmed: a capture in progress is never cut short.",
    "No se pudo registrar el fix GPS preciso: " to "Could not request the precise GPS fix: ",
    "Fix GPS preciso no disponible en " to "Precise GPS fix not available in ",
    // DiagnosticEngine / TransitionCoherence
    "N/A: Wi-Fi activo; se evita atribuir el contexto de red al enlace celular." to "N/A: Wi-Fi active; network context is not attributed to the cellular link.",
    "N/A: sin lectura celular válida." to "N/A: no valid cellular reading.",
    "Estabilidad de potencia" to "Power stability",
    "N/A: no hay TAC válidos de vecinas para contrastar." to "N/A: no valid neighbour TACs to compare.",
    "N/A: no hay TAC válidos de vecinas de la misma tecnología para contrastar." to "N/A: no valid TACs from neighbours of the same technology to compare.",
    "N/A: no hay TAC válidos de vecinas de la misma tecnología y el mismo operador para contrastar." to "N/A: no valid TACs from neighbours of the same technology and operator to compare.",
    "Proximidad por Timing Advance" to "Timing Advance proximity",
    "Espectro de vecinos" to "Neighbour spectrum",
    "N/A: no hay celdas vecinas disponibles para contrastar el espectro." to "N/A: no neighbour cells available to compare the spectrum.",
    "N/A: no hay celdas vecinas de la misma tecnología para contrastar el espectro." to "N/A: no neighbour cells of the same technology to compare the spectrum.",
    "N/A: hacen falta celdas vecinas de la misma tecnología con potencia para comparar." to "N/A: neighbour cells of the same technology with signal readings are required for comparison.",
    "Cifrado hardware" to "Hardware ciphering",
    "N/A: todavía no existe una secuencia temporal utilizable." to "N/A: no usable time sequence yet.",
    "N/A: aún no hay observaciones previas geolocalizadas de esta celda." to "N/A: no previous geolocated observations of this cell yet.",
    "Baseline y huella RF" to "Baseline and RF fingerprint",
    "Estabilidad de identidad RF" to "RF identity stability",
    "Coherencia de transición celular" to "Cell transition coherence",
    "N/A: todavía no se ha observado un handover evaluable." to "N/A: no evaluable handover observed yet.",
    "no hubo cambio de celda." to "there was no cell change.",
    "el intervalo entre observaciones no permite atribuir el desplazamiento al handover." to "the interval between observations does not allow attributing the movement to the handover.",
    "La celda destino ya era vecina visible antes del handover." to "The destination cell was already a visible neighbour before the handover.",
    // 3.0 — H16: posición del teléfono respecto a las dos zonas aprendidas (TransitionCoherence).
    "falta la posición del fix de la celda nueva." to "the position of the new cell's fix is missing.",
    "la posición está fuera de las zonas aprendidas de ambas celdas; entre dos celdas grandes ese salto puede ser normal." to
        "the position is outside the learned zones of both cells; between two large cells that jump can be normal.",
    "la posición está en la zona aprendida de la celda nueva, no en la de la anterior." to
        "the position is in the new cell's learned zone, not in the previous one's.",
    "la zona aprendida de la celda nueva no queda lo bastante lejos de la posición." to
        "the new cell's learned zone is not far enough from the position.",
    " origen, " to " origin, ",
    " destino)." to " destination).",
    "pero las zonas aprendidas quedan a " to "but the learned zones are ",
    " m y no se solapan." to " m apart and do not overlap.",
    "La celda destino se anunciaba como vecina." to "The destination cell was advertised as a neighbour.",
    " m recorridos; centros a " to " m travelled; distance between centres ",
    // ThreatAnalyzer (motivos)
    "Inconsistencia RF (PCI/ARFCN) detectada a gran distancia" to "RF inconsistency (PCI/ARFCN) detected at long range",
    "Multitud de MNCs" to "Many MNCs",
    "Vecinos fantasma" to "Ghost neighbours",
    "Frecuencia (ARFCN) 5G sospechosa" to "Suspicious 5G frequency (ARFCN)",
    "Frecuencia (EARFCN) 4G sospechosa" to "Suspicious 4G frequency (EARFCN)",
    "Cifrado de red no activo según el sistema" to "Network ciphering reported inactive by the system",
    "Efecto Ping-Pong (Cambios rápidos en parado)" to "Ping-Pong effect (rapid changes while stationary)",
    "Huella RF incoherente con el historial (RSRQ/SINR muy desviados)" to "RF fingerprint inconsistent with history (RSRQ/SINR far off)",
    "Downgrade de banda forzado" to "Forced band downgrade",
    "Identidad RF inestable: misma Cell ID alternando PCI en la misma portadora (posible clon)" to "Unstable RF identity: same Cell ID alternating PCI on the same carrier (possible clone)",
    // 3.2.0 (#51) — Lecturas sin asentar tras un cambio de celda o de RF.
    "Lectura sin asentar tras el cambio de celda: PCI, frecuencia y potencia en espera de una segunda lectura igual." to "Reading not settled after the cell change: PCI, channel and power waiting for a second equal reading.",
    "Lectura sin asentar: el PCI o la frecuencia han cambiado y se espera una segunda lectura igual." to "Reading not settled: the PCI or the channel changed and a second equal reading is awaited.",
    "Lecturas sin asentar: el PCI o la frecuencia no se repiten; las reglas vuelven a evaluarse con cada lectura." to "Readings not settling: the PCI or the channel do not repeat; the rules are evaluated on every reading again.",
    "primera lectura tras un cambio de celda: PCI, frecuencia y potencia sin confirmar por una segunda lectura" to "first reading after a cell change: PCI, channel and power not confirmed by a second reading",
    "el PCI o la frecuencia han cambiado en esta lectura y aún no se han repetido" to "the PCI or the channel changed in this reading and have not repeated yet",
    "N/A: es la primera lectura tras un cambio de celda. Algunos módems entregan en ella el PCI, la frecuencia y la potencia de la celda anterior; se evalúa cuando una segunda lectura los confirma." to "N/A: this is the first reading after a cell change. Some modems deliver the previous cell's PCI, channel and power in it; it is evaluated when a second reading confirms them.",
    "N/A: el PCI o la frecuencia han cambiado en esta lectura sin cambiar de celda; se evalúa cuando una segunda lectura los confirma." to "N/A: the PCI or the channel changed in this reading with no cell change; it is evaluated when a second reading confirms them.",
    // 3.2.0 (#54) — GPS: saltos en espera y H11 con un solo fix.
    "Fix GPS en espera: salto de " to "GPS fix on hold: jump of ",
    " km sin confirmar por un segundo fix." to " km not confirmed by a second fix.",
    " km sin cambio de celda." to " km with no cell change.",
    "posición apoyada en un solo fix GPS, sin otro que la respalde" to "position resting on a single GPS fix, with no other to back it",
    "N/A: la posición se apoya en un solo fix GPS y todavía no hay otro que la respalde; un fix aislado puede estar a kilómetros. Se evalúa con el siguiente fix." to "N/A: the position rests on a single GPS fix and no other backs it yet; an isolated fix can be kilometres off. It is evaluated with the next fix.",
    // 3.2.0 (#62) — Monitoreo detenido por el usuario.
    "Monitoreo detenido por el usuario. No se recoge nada hasta reanudarlo." to "Monitoring stopped by the user. Nothing is collected until it is resumed.",
    // 3.2.0 (#64) — Por qué no hay celdas.
    "Ubicación del sistema apagada: Android no entrega celdas. No se registra nada hasta encenderla." to "System location is off: Android delivers no cells. Nothing is recorded until it is turned on.",
    "Falta el permiso de ubicación precisa: Android no entrega celdas. No se registra nada hasta concederlo." to "The precise location permission is missing: Android delivers no cells. Nothing is recorded until it is granted.",
    "Ubicación del sistema encendida: esperando celdas." to "System location is on: waiting for cells.",
    "Permiso de ubicación precisa concedido: esperando celdas." to "Precise location permission granted: waiting for cells.",
    "Registro reanudado: " to "Recording resumed: ",
    " sin celdas (ubicación apagada)." to " without cells (location off).",
    " sin celdas (sin permiso de ubicación precisa)." to " without cells (no precise location permission).",
    // ServiceStateTracker / TemporalConfidence
    " ciclos confirmando]" to " cycles confirming]",
    "SUPERADA" to "PASSED",
    "FALLIDA" to "FAILED",
    "NO EVALUADA" to "NOT EVALUATED"
)

private val orderedReplacements: List<Pair<String, String>> =
    replacements.entries.sortedByDescending { it.key.length }.map { it.key to it.value }
