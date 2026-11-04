package com.alexisgordr.icdetector.core

import android.location.Location
import com.alexisgordr.icdetector.models.CellData
import com.alexisgordr.icdetector.models.HeuristicReport
import com.alexisgordr.icdetector.models.HeuristicStatus
import com.alexisgordr.icdetector.models.TransitionCoherenceResult
import com.alexisgordr.icdetector.models.HistoryRecord
import com.alexisgordr.icdetector.models.SignalBaseline
import com.alexisgordr.icdetector.models.CellRfStability
import com.alexisgordr.icdetector.models.CellReputation
import com.alexisgordr.icdetector.models.CellRfFingerprint
import com.alexisgordr.icdetector.models.VerificationStatus
import com.alexisgordr.icdetector.models.RadioTech
import com.alexisgordr.icdetector.models.ServiceStateSnapshot

object ThreatAnalyzer {
    /** CellInfo.UNAVAILABLE: el módem no entrega la frecuencia. No es una frecuencia. */
    internal const val ARFCN_UNAVAILABLE = Int.MAX_VALUE

    /** Ventana de H10: cambios de celda considerados "rápidos". */
    internal const val PING_PONG_WINDOW_MS = PingPongRule.WINDOW_MS

    /** 3.0 (corte de campaña) — Motivos de H8, aviso de calidad de dato (ver la regla 8 en analyzeThreats). */
    const val H8_LTE_REASON = "Calidad de dato: EARFCN 4G fuera de la tabla 3GPP"
    const val H8_NR_REASON = "Calidad de dato: NR-ARFCN 5G fuera de la tabla 3GPP"


    /**
     * ¿La señal venía degradándose de forma progresiva en los últimos ciclos?
     * Excepción física para la heurística 14: si la potencia caía poco a poco
     * (estás entrando a un garaje/sótano/ascensor), un salto a banda baja es legítimo
     * y no debe penalizarse. Sin datos suficientes devuelve false (no podemos afirmar
     * que se degradaba), de modo que la decisión recae en si la señal previa era fuerte.
     */
    private fun isSignalDegrading(recent: List<Int>): Boolean {
        if (recent.size < 4) return false
        val window = recent.takeLast(4)
        val firstHalf = window.take(2).average()
        val secondHalf = window.takeLast(2).average()
        val sustainedDrop = (firstHalf - secondHalf) >= 6.0
        val steps = window.zipWithNext().count { (a, b) -> b < a }
        val mostlyDecreasing = steps >= window.size - 2 && (window.first() - window.last()) >= 6
        return sustainedDrop || mostlyDecreasing
    }

    /**
     * Calcula el umbral dinámico según el contexto de densidad de celdas (vecinos)
     * Optimizamos para reducir falsos positivos en zonas rurales.
     */
    /** 3.0 — MCC y MNC de la vecina iguales a los de la servidora (como números), o sin informar. */
    internal fun sameOperatorOrUnknown(active: CellData, neighbour: CellData): Boolean {
        fun known(v: String) = MccConsistencyRule.known(v)
        fun same(a: String, b: String) = MccConsistencyRule.sameCode(a, b)
        val mccOk = !known(neighbour.mcc) || !known(active.mcc) || same(neighbour.mcc, active.mcc)
        val mncOk = !known(neighbour.mnc) || (known(active.mnc) && same(neighbour.mnc, active.mnc))
        return mccOk && mncOk
    }

    internal fun getDynamicLocationThreshold(
        neighbors: List<CellData>,
        radioTech: RadioTech
    ): Double {
        val count = neighbors.size
        return when {
            count >= 12 -> 2000.0
            count >= 6  -> 4000.0
            count >= 3  -> 8000.0
            radioTech == RadioTech.NR -> 5000.0
            count == 0  -> 25000.0  // Sin vecinas = zona muy rural o macrocelda
            else        -> 15000.0
        }
    }

    fun analyzeMobileCellId(
        active: CellData,
        currentLocation: Location?,
        history: List<HistoryRecord>,
        neighbors: List<CellData>
    ): Triple<Boolean, Int, String?> {
        if (currentLocation == null || active.cellId == "N/A") {
            return Triple(true, 0, null)
        }

        if (history.isEmpty()) return Triple(true, 0, null)

        val threshold = getDynamicLocationThreshold(neighbors, active.radioTech)

        val validRecords = history.filter { it.lat != null && it.lon != null }
        if (validRecords.isEmpty()) return Triple(true, 0, null)

        val analyses = validRecords.map { record ->
            val results = FloatArray(1)
            Location.distanceBetween(
                currentLocation.latitude, currentLocation.longitude,
                record.lat!!, record.lon!!, results
            )
            mobileCellRecord(active, record, results[0].toDouble(), threshold)
        }

        val anomalousRecords = analyses.filter { it.isAnomalous }
        val anomalyRatio = anomalousRecords.size.toFloat() / validRecords.size

        if (anomalousRecords.size < 2 || anomalyRatio < 0.30f) {
            return Triple(true, 0, null)
        }

        val worst = anomalousRecords.maxByOrNull { it.severity }!!
        return Triple(false, worst.severity.coerceAtMost(100), worst.threatDetail)
    }

    /** Resultado de H11 para un registro del historial. */
    internal data class RecordAnalysis(
        val isAnomalous: Boolean,
        val severity: Int,
        val threatDetail: String?
    )

    /**
     * 3.0 — Parte pura de H11 para un registro: a [distance] metros de la posición actual. Misma
     * lógica geográfica que antes; lo único nuevo es que la discrepancia de PCI/PSC o canal (+25)
     * exige datos válidos y comparables en ambos lados ([RadioChannels.rfDifference]).
     */
    internal fun mobileCellRecord(active: CellData, record: HistoryRecord, distance: Double, threshold: Double): RecordAnalysis {
        if (distance <= threshold) return RecordAnalysis(false, 0, null)
        // 3.0 — Solo cuentan discrepancias entre datos válidos y comparables (misma tecnología,
        // cada lado validado con RadioChannels). Un centinela del historial (2147483647) o un
        // dato desconocido ya no suma severidad.
        val rf = RadioChannels.rfDifference(active.radioTech, active.pci, active.arfcn, record.radio, record.pci, record.arfcn)
        val pciMismatch = rf.physicalId
        val arfcnMismatch = rf.channel

        val distanceFactor = (distance / threshold).coerceAtMost(3.0)
        var severity = when {
            distanceFactor > 2.5 -> 40
            distanceFactor > 1.8 -> 30
            distanceFactor > 1.2 -> 20
            else -> 10
        }

        val detail = if (pciMismatch || arfcnMismatch) {
            severity += 25
            "Inconsistencia RF (PCI/ARFCN) detectada a gran distancia"
        } else {
            "Celda detectada a distancia anómala (> ${threshold.toInt()}m)"
        }
        return RecordAnalysis(true, severity, detail)
    }

    fun analyzeThreats(
        active: CellData,
        neighbors: List<CellData>,
        cellChangeHistory: List<Pair<String, Long>>,
        currentLocation: Location?,
        preloadedHistory: List<HistoryRecord> = emptyList(),
        isWifiActive: Boolean = false,
        signalBaseline: SignalBaseline? = null,
        previousBand: Int? = null,
        previousDbm: Int? = null,
        /** 3.0 (#10) — Estación base ([LteSite.key]) de la celda en la que se midió [previousBand]. */
        previousBandSite: String? = null,
        /** 3.0 (#8) — NR-ARFCN de la servidora NR anterior (5G SA), para H14 en NR. */
        previousNrArfcn: Int? = null,
        recentRegisteredDbm: List<Int> = emptyList(),
        rfStability: CellRfStability? = null,
        reputation: CellReputation? = null,
        rfFingerprint: CellRfFingerprint? = null,
        transitionCoherence: TransitionCoherenceResult = TransitionCoherenceResult(),
        isolatedCellConfirmed: Boolean = true,
        /**
         * 3.0 — Edad del fix de [currentLocation] en el momento de la entrega (reloj monotónico). Su
         * VELOCIDAD solo decide H10 si es reciente (PingPongRule.liveSpeed, [PingPongRule.SPEED_MAX_AGE_MS]);
         * null = edad desconocida, no se usa la velocidad. 3.0 (corte de campaña) — Y su POSICIÓN solo vale para
         * H11 con 60 s o menos (MobileCellIdFixAge); con más, o desconocida, H11 se abstiene.
         */
        locationFixAgeMs: Long? = null,
        /**
         * 3.1.0 (#46) — Precisión (m) del fix de [currentLocation], la misma que se guarda en la fila
         * (`GpsAccuracyM`). H11 solo usa la posición con 100 m o menos; null = desconocida, no la usa.
         */
        locationAccuracyM: Float? = currentLocation?.takeIf { it.hasAccuracy() }?.accuracy,
        /**
         * 3.0 — Velocidad que decide H10: la del fix si es reciente ([PingPongRule.liveSpeed]).
         * Es un parámetro para que los escenarios de la JVM puedan recorrer H10 (Location es de
         * Android); el servicio no lo pasa y usa siempre este valor por defecto.
         */
        pingPongSpeedMps: Float? = PingPongRule.liveSpeed(
            currentLocation?.takeIf { it.hasSpeed() }?.speed, locationFixAgeMs
        ),
        nowMs: Long = System.currentTimeMillis(),
        /**
         * 3.0 (corte de campaña) — ServiceState de esta observación (el del contexto capturado al recibirla):
         * H3 compara el MCC de la servidora con el de la SIM y mira el roaming. Null = N/A.
         */
        serviceState: ServiceStateSnapshot? = null,
        /**
         * 3.1.8 — Veredicto de [NeighbourReportingSanity] para la tecnología de [active]: solo con REAL
         * se evalúa H1. El servicio pasa siempre el suyo; el valor por defecto (REAL) es para los
         * tests y escenarios de la JVM, en los que las vecinas sí llegan.
         */
        neighbourReporting: NeighbourReportingSanity.Verdict = NeighbourReportingSanity.Verdict.REAL
    ): CellData {
        val reasons = mutableListOf<String>()
        var score = 100

        var hIsolated = true
        var hPowerJump = true
        var hMcc = true
        var hMncCount = true
        var hTac = true
        var hTa = true
        var hGhost = true
        var hArfcn = true
        var hPingPong = true
        var hMobileCellId = true
        var hSignalBaseline = true
        var hBandDowngrade = true
        var hRfStability = true
        var hTransitionCoherence = true

        // 3.0 (corte de campaña) — Una celda CSG (femtocelda, indicador de grupo cerrado de abonados) está
        // diseñada para ser aislada, potente, cercana y con su propio TAC: un único hecho benigno
        // hacía fallar H1, H2, H5, H6 y H7 a la vez (una femtocelda a 10 m con −55 dBm es justo
        // "TA ≤ 100 m con señal ≥ −60 dBm"). En una CSG esas cinco no se evalúan (N/A, sin puntos,
        // sin motivo, fuera del bayesiano); el resto de reglas no cambia.
        // 3.0 (corte de campaña) — Solo si esa identidad ya tiene historial local previo (CsgExemption): el
        // indicador lo emite la propia celda, y un emisor hostil apagaba cinco reglas con un bit.
        // Una celda CSG nueva se evalúa como cualquier otra.
        val csgCell = CsgExemption.applies(active.csg?.indicator == true, reputation)

        // 3.1.8 — Un módem que nunca informa de vecinas (o mientras no se sabe) no puede fallar H1:
        // «sin vecinas» describiría el firmware, no la red. N/A con su motivo, como H6 con el TA.
        val h1NoNeighbours = !isWifiActive && !csgCell && neighbourReporting == NeighbourReportingSanity.Verdict.NO_NEIGHBOURS
        val h1NeighboursUnverified = !isWifiActive && !csgCell && neighbourReporting == NeighbourReportingSanity.Verdict.UNKNOWN
        var eIsolated = !isWifiActive && !csgCell && !h1NoNeighbours && !h1NeighboursUnverified
        var ePowerJump = false
        var eMcc = false
        var eMncCount = false
        var eTac = false
        var eTa = false
        var eGhost = false
        var eArfcn = false
        var ePingPong = true
        var eMobileCellId = false
        var eSignalBaseline = false
        var eBandDowngrade = false
        var eRfStability = false
        // 3.1.8 — H15 se abstiene por agregación en la misma frecuencia o por emparejamiento del módem.
        var rfStabilityAggregation = false
        var rfStabilityModemPairing = false
        val eTransitionCoherence = transitionCoherence.status != HeuristicStatus.NOT_EVALUATED

        // 1. Neighbor analysis
        //
        // 3.0 (#28) — Sin vecinas y con señal fuerte, mientras IsolatedCellConfidence no haya
        // confirmado 3 entregas seguidas, la regla todavía no sabe: N/A, no "superada".
        // Sin vecinas y con señal débil sí se evalúa: los datos están y la condición (celda
        // FUERTE y sola) no se da; una celda débil y sola es normal en zona rural.
        //
        // 3.1.8 — Y solo si el módem informa de vecinas (NeighbourReportingSanity.Verdict.REAL).
        if (eIsolated && neighbors.isEmpty() && active.dbm >= -80) {
            if (isolatedCellConfirmed) {
                hIsolated = false
                reasons.add("Celda aislada")
                score -= 15
            } else {
                eIsolated = false
            }
        }

        // 2. Signal Gap analysis
        //
        // 3.0 — H2 y H7 comparan potencias, y la magnitud depende de la tecnología: RSRP en LTE/NR,
        // RSSI en GSM y RSCP en UMTS no son comparables (un RSRP LTE suele ser 20-30 dB más bajo que
        // un RSSI GSM con la misma cobertura). Antes una vecina GSM a -106 dBm frente a una servidora
        // LTE a -70 dBm daba un «salto» de 36 dB que era un artefacto de unidades. Solo cuentan las
        // vecinas de la misma tecnología; sin ellas, N/A. H1 sigue contando vecinas de cualquier
        // tecnología: eso solo hace la regla más conservadora.
        val samePowerScale = neighbors.filter { it.radioTech == active.radioTech }
        val nextStrongest = samePowerScale.maxOfOrNull { it.dbm }
        ePowerJump = !isWifiActive && !csgCell && nextStrongest != null
        if (ePowerJump && nextStrongest != null && active.dbm >= -75 && (active.dbm - nextStrongest > 35)) {
            hPowerJump = false
            reasons.add("Salto potencia (>35dB)")
            score -= 20
        }

        // 3. Consistencia MCC — 3.0 (corte de campaña): servidora frente a SIM, no frente a las vecinas
        // (ver MccConsistencyRule). Las vecinas solo sirven para reconocer una frontera.
        val mccResult = MccConsistencyRule.evaluate(active, neighbors, serviceState)
        eMcc = mccResult.status != HeuristicStatus.NOT_EVALUATED
        if (mccResult.status == HeuristicStatus.FAILED) {
            hMcc = false
            reasons.add(mccResult.failReason ?: MccConsistencyRule.REASON_PREFIX)
            score -= 30
        }

        // 4. Multiple MNCs in area
        val uniqueMncs = (neighbors.asSequence().map { it.mnc } + active.mnc)
            .filter { it != "N/A" }.distinct().toList()
        eMncCount = active.mnc != "N/A" && neighbors.any { it.mnc != "N/A" }
        // Umbral >4 (antes >3): es habitual ver 3-4 MNC de forma legítima
        // (MVNOs, estaciones de tren, roaming, zonas fronterizas). Subir el umbral
        // reduce falsos positivos sin necesidad de tocar la LR (que sigue baja a propósito).
        // 3.0 — Solo penaliza si es evaluable: antes, con la MNC de la servidora en «N/A», el
        // informe decía N/A y aun así restaba 15 puntos, guardaba el motivo y alimentaba el
        // bayesiano. En las demás reglas la condición de fallo ya implicaba la de evaluación.
        if (eMncCount && uniqueMncs.size > 4) {
            hMncCount = false
            reasons.add("Multitud de MNCs")
            score -= 15
        }

        // 5. TAC Deviation Audit
        //
        // 3.0 — Solo vecinas de la MISMA tecnología: el TAC de LTE, el TAC de NR y el LAC de
        // GSM/UMTS son espacios de identificadores distintos y nunca coinciden «por diseño». Antes
        // una sola vecina GSM con su LAC hacía fallar H5 en una servidora LTE. Sin vecinas de la
        // misma tecnología, N/A.
        //
        // 3.0 (fase 4) — Y solo vecinas del MISMO operador (o con MCC/MNC sin informar, hoy casi
        // todas). El TAC es un identificador por operador: una vecina de otra red siempre tiene otro
        // TAC. Antes, en una frontera, H3 y H5 fallaban juntas por la misma vecina extranjera (el
        // bayesiano declara mccMismatch independiente), y en un país multioperador H5 fallaba sola
        // si las únicas vecinas con TAC eran de otro MNC.
        val sameTechTac = neighbors.filter { it.radioTech == active.radioTech && sameOperatorOrUnknown(active, it) }
        if (!csgCell && sameTechTac.isNotEmpty() && active.tac != "N/A") {
            val neighborTacs = sameTechTac.map { it.tac }.filter { it != "N/A" }
            eTac = neighborTacs.isNotEmpty()
            if (neighborTacs.isNotEmpty() && !neighborTacs.contains(active.tac)) {
                hTac = false
                reasons.add("Desviación TAC")
                score -= 20
            }
        }

        // 6. Timing Advance Audit
        //
        // v2.1 — La distancia implícita se calcula a partir de la UNIDAD que viaja con el valor
        // (CellData.timingAdvanceUnit, fijada por CellParser), no del nombre de la red.
        //
        // Antes el multiplicador se elegía con `networkType.contains("5G") && !contains("NSA")`.
        // Esa cadena viene de TelephonyDisplayInfo: describe el icono que enseña el móvil, no la
        // clase de CellInfo de la que se leyó el TA. En el historial de campo hay 54 celdas que
        // aparecen etiquetadas unas veces como 4G y otras como 5G sin cambiar de identidad, así
        // que las dos cosas se desincronizan de forma rutinaria — y un índice LTE tratado como
        // microsegundos (o al revés) desplaza la distancia por un factor cercano a 2. H6 lleva la
        // LR más alta tras el cifrado (7.0): es el último sitio donde conviene deducir una unidad.
        //
        // Si la unidad no es determinable (valor raspado del toString() del fabricante), no hay
        // conversión y H6 NO JUZGA. Abstenerse es correcto: una geometría inventada aquí es peor
        // que no tener geometría.
        // En una celda CSG no hay distancia que juzgar: una femtocelda está cerca por diseño (ver csgCell).
        //
        // 3.1.0 (#47) — Tampoco en GSM: el paso del índice es de 554 m, así que el índice 0 significa
        // «a menos de 554 m», no 0 m, y no permite afirmar los 100 m de la rama de proximidad (antes
        // fallaba con cualquier GSM fuerte a índice 0). H6 queda N/A con su motivo (`H6(ta_gsm)`).
        val taGsmCoarse = !csgCell && active.timingAdvance != null &&
            active.timingAdvanceUnit == com.alexisgordr.icdetector.models.TimingAdvanceUnit.GSM_INDEX
        // 3.1.0 (#43) — Un 0 que el módem no rellena (STUB_ZERO) no da distancia: N/A con su motivo
        // (`ta_stub`). Y mientras la unidad no tiene veredicto (TimingAdvanceSanity.annotate), H6 se
        // abstiene (`ta_sin_verificar`): un 0 de relleno de las primeras celdas no puede fallar H6.
        val taStub = !csgCell && active.timingAdvance != null &&
            active.timingAdvanceUnit == com.alexisgordr.icdetector.models.TimingAdvanceUnit.STUB_ZERO
        val taUnverified = !csgCell && !taGsmCoarse && !taStub && active.timingAdvance != null && active.timingAdvanceUnverified
        val taMeters = active.timingAdvance?.takeUnless { csgCell || taGsmCoarse || taUnverified }?.let { active.timingAdvanceUnit.toMeters(it) }
        eTa = taMeters != null
        //
        // 3.0 — Solo queda la rama de PROXIMIDAD (TA + señal). Había otra rama "geométrica" que
        // comparaba el TA con la distancia entre el móvil y `active.lat/lon` como posición de la
        // antena, pero ningún flujo de producción rellena esas coordenadas en CellData (CellParser
        // no las tiene). Era código muerto y se retira; no se sustituye la antena por la ubicación del
        // móvil.
        //
        // Proximidad: solo el caso "estoy pegado al emisor". El umbral de 100 m equivale al
        // `ta <= 1` anterior en LTE (0 m y 78 m) y se expresa en metros para que signifique lo mismo
        // en cualquier tecnología; NR nunca llega aquí porque su unidad no produce metros. Desde
        // v2.1 no hay excepción por VERIFIED: ThreatAnalyzer no lee `active.verified` en ninguna
        // heurística (misma celda, mismo TA y misma señal dan el mismo resultado).
        if (taMeters != null && taMeters <= 100 && active.dbm >= -60) {
            hTa = false
            reasons.add("Proximidad anómala (TA)")
            score -= 15
        }

        // 7. Ghost Cells Check
        // Umbral subido a -65dBm y vecinas a -110dBm para reducir
        // falsos positivos en zonas rurales con macroceldas
        // 3.0 — Misma escala de potencia que la servidora (ver H2): un -110 de RSRP es una vecina
        // normal; un -110 de RSSI, una vecina muerta.
        eGhost = !isWifiActive && !csgCell && samePowerScale.isNotEmpty()
        if (eGhost && active.dbm >= -65
            && samePowerScale.all { it.dbm <= -110 }) {
            hGhost = false
            reasons.add("Vecinos fantasma")
            score -= 25
        }

        // 8. ARFCN Sanity Check
        // Fix: máximo teórico LTE es 262143, no 70645
        // 70645 es válido para Band 252/255 (CBRS)
        //
        // v2.10.10 — Android entrega CellInfo.UNAVAILABLE (Int.MAX_VALUE) cuando el módem no da la
        // frecuencia. Antes ese valor entraba como "frecuencia sospechosa" y restaba 15 puntos:
        // se confundía no tener el dato con tener un dato imposible. Ahora H8 queda N/A. Un valor
        // medido fuera de rango sigue fallando como antes. Corte de dataset solo para H8.
        //
        // 3.0 (#22) — Los rangos vienen de RadioChannels, el mismo validador que usa el
        // aprendizaje. El NR-ARFCN 0 no lo usa ninguna banda: RadioChannels no lo acepta, así que H8
        // lo marca y el aprendizaje no lo toma por una portadora legítima.
        //
        // 3.0 (corte de campaña) — H8 es un aviso de CALIDAD DE DATO, no evidencia de amenaza: un IMSI catcher
        // necesita un canal válido para que el móvil se registre en él, así que un ARFCN fuera de la
        // tabla 3GPP describe un módem que informa mal, no un ataque. Se sigue evaluando, publicando
        // (informe, terminal, caja negra) y guardando en la fila con su motivo, pero no resta puntos,
        // no entra en el bayesiano ni cuenta para los episodios. Corte de dataset para H8.
        // Su motivo tampoco va a `reasons` (que acaba en pantalla y en las alertas): un motivo sin
        // penalización no es una observación sobre la antena (igual que la verificación externa,
        // más abajo). Va aparte, en `dataQualityReason`, y solo se añade a la fila guardada.
        var dataQualityReason: String? = null
        active.arfcn?.takeUnless { it == ARFCN_UNAVAILABLE }?.let { arfcn ->
            if (active.radioTech == RadioTech.NR) {
                eArfcn = true
                if (!RadioChannels.isValidChannel(RadioTech.NR, arfcn)) {
                    hArfcn = false
                    dataQualityReason = H8_NR_REASON
                }
            } else if (active.radioTech == RadioTech.LTE) {
                eArfcn = true
                if (!RadioChannels.isValidChannel(RadioTech.LTE, arfcn)) {  // EARFCN 0 es válido (Banda 1, 2110 MHz)
                    hArfcn = false
                    dataQualityReason = H8_LTE_REASON
                }
            }
        }

        // 9. Cifrado — 3.0 (corte de campaña): regla reservada. Android no expone a una app sin privilegios
        // el estado de cifrado del módem, así que no hay nada que evaluar: H9 es siempre N/A, sin
        // puntos ni LR. Conserva su id y su posición en el informe (CSV y numeración).

        // 10. Ping-Pong Effect
        // v2.10.9 — La decisión vive en PingPongRule (probada sin Android). Solo cuentan los
        // cambios de los últimos 10 s (antes, una ráfaga antigua seguía fallando durante horas
        // con el móvil quieto) y, sin velocidad GPS, H10 queda N/A en vez de suponer 0 km/h.
        // La regla no cambia. Corte de dataset solo para H10.
        when (PingPongRule.evaluate(cellChangeHistory.map { it.second }, nowMs, pingPongSpeedMps)) {
            PingPongRule.Outcome.PASSED, PingPongRule.Outcome.PASSED_MOVING -> Unit
            PingPongRule.Outcome.NOT_EVALUATED -> ePingPong = false
            PingPongRule.Outcome.FAILED -> {
                hPingPong = false
                reasons.add("Efecto Ping-Pong (Cambios rápidos en parado)")
                score -= 25
            }
        }

        // 11. Consistencia Geográfica y RF (PCI/ARFCN)
        // 3.0 (corte de campaña) — Solo con un fix de 60 s o menos (reloj monotónico; ver MobileCellIdFixAge).
        // Antes valía cualquier fix aceptado por la ubicación (hasta 120 s en modo continuo): en
        // movimiento, una posición vieja hacía parecer lejana una celda que estaba donde debía.
        // Con un fix más viejo o sin edad, H11 se abstiene y lo deja escrito (`H11(fix_viejo)`).
        val h11FixTooOld = currentLocation != null && !MobileCellIdFixAge.usable(locationFixAgeMs)
        // 3.1.0 (#46) — Y solo con una precisión conocida de 100 m o menos (`H11(fix_impreciso)`).
        val h11FixImprecise = currentLocation != null && !h11FixTooOld && !MobileCellIdFixAge.accurate(locationAccuracyM)
        val h11Location = currentLocation.takeUnless { h11FixTooOld || h11FixImprecise }
        eMobileCellId = h11Location != null && active.cellId != "N/A" &&
            preloadedHistory.any { it.lat != null && it.lon != null }
        val (hMobileOk, hMobilePenalty, hMobileReason) = analyzeMobileCellId(
            active, h11Location, preloadedHistory, neighbors
        )
        if (!hMobileOk) {
            hMobileCellId = false
            reasons.add(hMobileReason ?: "Consistencia geográfica fallida")
            score -= hMobilePenalty
        }

        // 12. Correlación latencia + RF — retirada en 3.1.0. Necesitaba que la app saliera a
        // Internet (sondas HEAD a servidores de terceros) y nunca llegó a ser evidencia fiable. Su
        // id y su posición se conservan (CSV, numeración): siempre N/A, sin puntos ni LR.

        // 13. Anomalía de potencia vs línea base propia (baseline geográfico)
        // Aprende del propio historial: esta celda, en este punto, suele verse a X dBm.
        // Un transmisor cercano (catcher) suplantando una celda que aquí es habitualmente
        // más débil aparece con una potencia anómalamente ALTA. Se anchea a la geografía
        // (mismo sitio) y al historial del usuario, no a parámetros de red falseables.
        // Solo la dirección "más fuerte de lo normal" es sospechosa; más débil puede ser
        // simple obstrucción o distancia. Requiere historial (si no, no juzga nada).
        eSignalBaseline = !isWifiActive && (signalBaseline != null ||
            (rfFingerprint != null && active.rsrq != null && active.sinr != null))
        signalBaseline?.let { base ->
            // Acotamos el stddev a un mínimo para no disparar con historiales muy planos,
            // y exigimos una desviación grande Y estadísticamente significativa.
            val effectiveStd = maxOf(base.stdDevDbm, 4.0)
            val excessDb = active.dbm - base.meanDbm  // positivo = más fuerte de lo habitual
            var significant = excessDb >= 18.0 && excessDb >= 3.0 * effectiveStd
            // Refuerzo por percentil (P99): con historial suficiente, exigimos ADEMÁS que la
            // lectura supere el percentil 99 histórico de esta celda. Endurece H13 frente a
            // celdas con cola alta legítima (que ocasionalmente se ven fuertes sin ataque),
            // reduciendo falsos positivos. Con pocas muestras el percentil no es fiable, así
            // que NO se aplica y el comportamiento es idéntico al anterior.
            // 3.1.0 (#40) — Sin P99 calculado (null) no se aplica; un P99 de 0 dBm sí es un valor.
            val p99 = base.p99Dbm
            if (significant && base.sampleCount >= 20 && p99 != null) {
                significant = active.dbm > p99
            }
            if (!isWifiActive && significant && active.dbm >= -95) {
                hSignalBaseline = false
                reasons.add(com.alexisgordr.icdetector.models.StoredReasons.h13PowerReason(excessDb.toInt()))
                score -= when {
                    excessDb >= 30 -> 25
                    excessDb >= 24 -> 18
                    else -> 12
                }
            }
        }

        // Huella RF (RSRQ/SINR) — extensión del baseline de señal (familia H13). Una celda
        // suplantada por otro transmisor puede presentar una calidad de señal incoherente con
        // su firma histórica. MUY conservador: RSRQ y SINR son ruidosos, así que exige muchas
        // muestras (>=30, garantizado por la consulta) y desviación GRANDE en AMBAS métricas a
        // la vez. Solo penaliza si H13-RSRP no disparó ya (no doble-cuenta: comparten flag).
        // Nace dormido (columnas rsrq/sinr vacías tras la migración) hasta acumular semanas.
        if (!isWifiActive && hSignalBaseline) {
            rfFingerprint?.let { fp ->
                val curRsrq = active.rsrq
                val curSinr = active.sinr
                if (curRsrq != null && curSinr != null) {
                    val rsrqOff = kotlin.math.abs(curRsrq - fp.rsrqMean)
                    val sinrOff = kotlin.math.abs(curSinr - fp.sinrMean)
                    val rsrqAnom = rsrqOff > maxOf(6.0, 4.0 * fp.rsrqStd)
                    val sinrAnom = sinrOff > maxOf(8.0, 4.0 * fp.sinrStd)
                    if (rsrqAnom && sinrAnom) {
                        hSignalBaseline = false
                        reasons.add(com.alexisgordr.icdetector.models.StoredReasons.H13_RF_REASON)
                        score -= 15
                    }
                }
            }
        }

        // 14. Band Downgrade intra-tecnología (salto forzado a banda sub-GHz)
        // Defensivo: el orquestador ya bloquea el downgrade inter-tecnología (4G->2G/3G).
        // Esto cubre el hueco INTRA-LTE: un salto vertical injustificado desde una banda
        // alta urbana (1800/2100/2600 MHz) a una banda baja sub-GHz (800/900/700 MHz).
        // Las bandas sub-GHz penetran muros y cubren mucho radio con poca potencia, así
        // que un transmisor cercano que te "tira" a una de ellas mientras venías con
        // señal excelente en alta frecuencia es una anomalía. Solo se evalúa entre
        // celdas LTE/4G (la tabla de bandas es de LTE; el NR usa otra y no se mezcla).
        // Excepción física: si la señal venía cayendo de forma progresiva (estás entrando
        // a un garaje/sótano), el salto a banda baja es legítimo y NO se penaliza.
        // Usa BandPlan para mapear EARFCN->banda (el EARFCN NO es monótono con la frecuencia).
        run {
            val isLte = active.radioTech == RadioTech.LTE
            val curBand = active.band ?: active.arfcn?.let { BandPlan.earfcnToBandLte(it) }
            eBandDowngrade = isLte && curBand != null && previousBand != null && previousDbm != null
            if (isLte && curBand != null && previousBand != null
                && BandPlan.isHighBand(previousBand) && BandPlan.isLowBand(curBand)) {
                // ¿Veníamos con buena señal en la banda alta? (downgrade injustificado)
                val prevStrong = previousDbm != null && previousDbm >= -90
                // ¿Estaba la señal degradándose progresivamente? -> movimiento físico legítimo.
                val degrading = isSignalDegrading(recentRegisteredDbm)

                // v2.1 — DOS CONDICIONES NUEVAS, a partir de datos de campo.
                //
                // En 59 días, 12 de las 34 penalizaciones del historial fueron transiciones de
                // banda alta a sub-GHz con la celda nueva a -101, -108, -111, incluso -116 dBm.
                // Eso no es un downgrade forzado: es salir de la cobertura de una microcelda
                // urbana y caer a la capa sub-GHz, el handover más corriente que existe en LTE.
                //
                // El modelo de ataque que esta heurística persigue es otro: un transmisor táctico
                // CERCANO que te arrastra a una banda de gran alcance. Si te arrastra, es porque
                // te ofrece una señal buena — no una agonizante. De ahí:
                //
                //   newStrong           -> la celda nueva se ve FUERTE en términos absolutos.
                //   notCoverageFallback -> y no es más débil que la que tenías, que es la firma
                //                          inequívoca de "he perdido la celda anterior".
                //
                // Ambas son condiciones NECESARIAS del ataque, así que no se pierde detección
                // real; lo que se elimina es el handover rutinario a la capa de cobertura.
                val newStrong = active.dbm >= -95
                val notCoverageFallback = previousDbm != null && active.dbm >= previousDbm

                // 3.0 (#10) — Mismo eNodeB: la propia estación base pasa el móvil a otra de sus
                // portadoras. En los primeros datos de campo, los 9 avisos de H14 fueron así
                // (79360544 -> 79360545, eNB 310002). No es un downgrade forzado: no se penaliza.
                val sameSite = previousBandSite != null && previousBandSite == LteSite.key(active)

                if (prevStrong && newStrong && notCoverageFallback && !degrading && !sameSite) {
                    hBandDowngrade = false
                    val from = BandPlan.approxFreqMhz(previousBand) ?: 0
                    val to = BandPlan.approxFreqMhz(curBand) ?: 0
                    reasons.add("Downgrade de banda forzado (${from}MHz→${to}MHz, B$previousBand→B$curBand)")
                    score -= 25
                }
            }
        }

        // 14b. 3.0 (#8) — Downgrade de banda en 5G SA (NR → NR). Misma regla y mismas
        // condiciones que en LTE, con la clase alta/baja sacada de la frecuencia del NR-ARFCN
        // (las bandas NR se solapan, así que no se usa un número de banda). Sin excepción de
        // "misma estación": el gNB ID tiene longitud variable y no se puede extraer del NCI.
        // Un cambio entre LTE y NR no se evalúa (N/A).
        if (active.radioTech == RadioTech.NR) {
            val curMhz = NrFrequency.dlMhz(active.arfcn)
            val prevMhz = NrFrequency.dlMhz(previousNrArfcn)
            eBandDowngrade = curMhz != null && prevMhz != null && previousDbm != null
            if (eBandDowngrade && NrFrequency.isHigh(previousNrArfcn) && NrFrequency.isLow(active.arfcn)) {
                val prevStrong = previousDbm!! >= -90
                val newStrong = active.dbm >= -95
                val notCoverageFallback = active.dbm >= previousDbm
                if (prevStrong && newStrong && notCoverageFallback && !isSignalDegrading(recentRegisteredDbm)) {
                    hBandDowngrade = false
                    reasons.add("Downgrade de banda forzado (5G ${prevMhz!!.toInt()}MHz→${curMhz!!.toInt()}MHz)")
                    score -= 25
                }
            }
        }

        // 15. Estabilidad de identidad RF (lifecycle): misma Cell ID con PCI/ARFCN mutados.
        // Una antena legítima mantiene su PCI y su ARFCN FIJOS. Si la misma Cell ID
        // (CID+MNC+TAC+MCC) presenta varios PCI o ARFCN, puede ser un clon reconfigurándose.
        // Se detecta aunque estés parado (no usa distancia, solo el historial de la celda),
        // cubriendo el hueco de H11 (que necesita cambio de posición).
        //
        // CLAVE anti-falsos-positivos (recencia): NO basta con que existan dos valores en el
        // historial de 30 días — una RECONFIGURACIÓN permanente del operador deja el valor
        // viejo en registros antiguos y el nuevo en los recientes (benigno). Solo es sospechoso
        // si DOS valores sólidos (>=2 apariciones en 30d, lo que descarta glitches puntuales)
        // SIGUEN apareciendo en la ventana reciente (48h): eso es la firma de un clon parpadeando
        // entre identidades AHORA, no de un cambio puntual ya asentado.
        rfStability?.let { st ->
            if (st.totalObservations >= 4) {
                eRfStability = true
                // SOLO PCI, y SOLO DENTRO DE LA MISMA PORTADORA (ARFCN).
                //
                // v2.0 ya había descartado el ARFCN como señal de identidad porque parpadea de
                // forma benigna con AGREGACIÓN DE PORTADORAS: el módem atribuye a la celda
                // servidora el ARFCN de una portadora secundaria. v2.1 corrige el hueco que
                // quedaba: el módem hace lo MISMO con el PCI. En 59 días de datos reales, las
                // celdas con varios PCI mostraban correlación PERFECTA entre PCI y ARFCN (PCI 200
                // siempre en ARFCN 6400, PCI 473 siempre en 3600, sin un solo cruce). No eran dos
                // identidades alternándose: era una antena vista por dos portadoras. La regla
                // global disparaba ahí un -30 que era un falso positivo puro.
                //
                // Comparando dentro de cada portadora, ese caso desaparece y la detección real no
                // se pierde: un clon que reconfigura su PCI lo hace en su propia portadora, así
                // que sigue apareciendo como dos PCI sólidos en el MISMO ARFCN.
                val MIN_SHARE = 0.15
                fun solidSet(values: List<Pair<Int, Int>>): Set<Int> {
                    val total = values.sumOf { it.second }
                    if (total == 0) return emptySet()
                    return values.filter { it.second >= 2 && it.second.toDouble() / total >= MIN_SHARE }
                        .map { it.first }.toSet()
                }

                // Sospechoso solo si >=2 PCI sólidos reaparecen en >=2 episodios recientes
                // independientes. Lecturas consecutivas de un único handover no son persistencia.
                // Un reemplazo que permanece estable tampoco es H15: es reconfiguración y lo trata
                // la cuarentena histórica. H15 conserva así su significado estricto de alternancia.
                //
                // 3.1.8 — [excluded] (ARFCN -> PCI) se descarta antes de evaluar la alternancia.
                fun flapping(excluded: Map<Int, Set<Int>>): Boolean = if (st.pciByArfcn.isNotEmpty()) {
                    st.pciByArfcn.any { (carrier, counts) ->
                        val drop = excluded[carrier].orEmpty()
                        val solid = solidSet(counts.filter { it.first !in drop })
                        if (solid.size < 2) return@any false
                        val recurring = st.recentPciEpisodesByArfcn[carrier].orEmpty()
                            .filter { it.second >= 2 && it.first !in drop }.map { it.first }.toSet()
                        solid.intersect(recurring).size >= 2
                    }
                } else {
                    // Compatibilidad: historial sin desglose por portadora (p. ej. tests o filas
                    // muy antiguas sin ARFCN). Se mantiene la regla global de v2.0, sin exclusiones:
                    // sin portadora no se puede saber qué PCI es de qué frecuencia.
                    val solidPci = solidSet(st.distinctPci)
                    val recurring = st.recentPciEpisodes.filter { it.second >= 2 }
                        .map { it.first }.toSet()
                    solidPci.intersect(recurring).size >= 2
                }

                // 3.1.8 — Dos casos de campo (Galaxy S22, 226-10) en los que dos PCI en la misma
                // portadora no son dos identidades:
                //  a) Agregación en la MISMA frecuencia: la servidora 2950/259 llevaba como
                //     portadora secundaria LTE:2950:87 en esa misma lectura. Un clon no puede
                //     agregar portadoras con la red del operador, así que un PCI que es secundaria
                //     de esta lectura en este ARFCN no cuenta (`H15(agregacion)`).
                //  b) Emparejamiento erróneo del módem: el mismo PCI+ARFCN atribuido en 48 h a otro
                //     sector del mismo eNodeB (CellRfStability.pciSharedWithSiblings). No cuenta
                //     para ninguna de las dos celdas (`H15(emparejamiento_modem)`).
                // Solo abstienen cuando son ellas las que deshacen la alternancia: si con las
                // exclusiones sigue habiendo dos PCI alternando, H15 falla como antes.
                if (flapping(emptyMap())) {
                    val aggregated = RfStabilityExclusions.secondaryPcisByArfcn(active)
                    when {
                        !flapping(aggregated) -> {
                            eRfStability = false
                            rfStabilityAggregation = true
                        }
                        !flapping(RfStabilityExclusions.merge(aggregated, st.pciSharedWithSiblings)) -> {
                            eRfStability = false
                            rfStabilityModemPairing = true
                        }
                        else -> {
                            hRfStability = false
                            reasons.add(com.alexisgordr.icdetector.models.StoredReasons.H15_REASON)
                            score -= 30
                        }
                    }
                }
            }
        }

        // 16. Coherencia de transición celular. La geometría y la madurez se calculan fuera del
        // motor para mantener este analizador determinista. Peso bajo: nunca acusa por sí sola;
        // solo refuerza otras señales si un handover contradice GPS, vecinas e historial local.
        if (transitionCoherence.status == HeuristicStatus.FAILED) {
            hTransitionCoherence = false
            reasons.add("Transición celular incoherente")
            score -= 15
        }

        // Probabilidad Bayesiana de amenaza
        val failedList = buildList {
            if (!hIsolated) add("isolated")
            if (!hPowerJump) add("powerJump")
            if (!hMcc) add("mccMismatch")
            if (!hMncCount) add("mncCount")
            if (!hTac) add("tacDev")
            if (!hTa) add("taDistance")
            if (!hGhost) add("ghostCells")
            if (!hPingPong) add("pingPong")
            if (!hMobileCellId) add("h11")
            if (!hSignalBaseline) add("signalBaseline")
            if (!hBandDowngrade) add("bandDowngrade")
            if (!hRfStability) add("rfStability")
            if (!hTransitionCoherence) add("transitionCoherence")
        }

        // El estado de verificación se le sigue pasando al bayesiano, pero sus razones de
        // verosimilitud están todas en 1.0 (neutro) desde v2.1: el parámetro queda como el hueco
        // donde encajarán las razones MEDIDAS cuando la fase de recolección permita estimarlas.
        val anomalyConfidence = BayesianScorer.calculate(
            failedList,
            active.verified.name,
            neighborCount = neighbors.size,
            trustScore = reputation?.trustScore ?: -1
        )

        // El estado de verificación NO puntúa (v2.1): ninguna heurística lee `active.verified`
        // (VerificationNeutralityTest). Una base colaborativa mide la base, no la antena. Desde
        // 3.1.0 no hay verificación externa y el estado es siempre PENDING.

        val finalScore = score.coerceIn(0, 100)
        val isSuspicious = ScoreThreshold.isBelow(finalScore)

        fun status(evaluated: Boolean, passed: Boolean): HeuristicStatus = when {
            !evaluated -> HeuristicStatus.NOT_EVALUATED
            passed -> HeuristicStatus.PASSED
            else -> HeuristicStatus.FAILED
        }

        val report = HeuristicReport(
            isolatedCell = status(eIsolated, hIsolated),
            powerJump = status(ePowerJump, hPowerJump),
            mccConsistency = status(eMcc, hMcc),
            mccAbstention = mccResult.abstention,
            csgCell = csgCell,
            mobileCellIdFixTooOld = h11FixTooOld,
            mobileCellIdFixImprecise = h11FixImprecise,
            taDistanceGsmCoarse = taGsmCoarse,
            taDistanceStub = taStub,
            taDistanceUnverified = taUnverified,
            isolatedCellNoNeighbours = h1NoNeighbours,
            isolatedCellNeighboursUnverified = h1NeighboursUnverified,
            rfStabilityAggregation = rfStabilityAggregation,
            rfStabilityModemPairing = rfStabilityModemPairing,
            mncCount = status(eMncCount, hMncCount),
            tacDeviation = status(eTac, hTac),
            taDistance = status(eTa, hTa),
            ghostNeighbors = status(eGhost, hGhost),
            arfcnSanity = status(eArfcn, hArfcn),
            hardwareCiphering = HeuristicStatus.NOT_EVALUATED,
            pingPong = status(ePingPong, hPingPong),
            mobileCellId = status(eMobileCellId, hMobileCellId),
            latencyCorrelation = HeuristicStatus.NOT_EVALUATED,   // H12, retirada en 3.1.0
            signalBaseline = status(eSignalBaseline, hSignalBaseline),
            bandDowngrade = status(eBandDowngrade, hBandDowngrade),
            rfStability = status(eRfStability, hRfStability),
            transitionCoherence = status(eTransitionCoherence, hTransitionCoherence),
            cellChurn = HeuristicStatus.NOT_EVALUATED   // H17, en sombra (3.1.0)
        )

        return active.copy(
            isSuspicious = isSuspicious,
            suspiciousReason = if (reasons.isNotEmpty()) reasons.joinToString(com.alexisgordr.icdetector.models.StoredReasons.SEPARATOR) else null,
            heuristicReport = report,
            securityScore = finalScore,
            anomalyConfidence = anomalyConfidence,
            transitionCoherence = transitionCoherence,
            dataQualityReason = dataQualityReason
        )
    }
}
