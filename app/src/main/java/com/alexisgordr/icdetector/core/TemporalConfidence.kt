package com.alexisgordr.icdetector.core

import com.alexisgordr.icdetector.models.CellData
import com.alexisgordr.icdetector.models.identityKey
import com.alexisgordr.icdetector.models.SUBTHRESHOLD_PREFIX
import com.alexisgordr.icdetector.models.HeuristicStatus
import java.util.concurrent.ConcurrentHashMap

/**
 * Confirmación temporal: una sospecha solo se convierte en alarma si se repite en la misma celda
 * durante [confirmationCycles] ciclos consecutivos. Es la principal defensa del proyecto contra
 * los falsos positivos instantáneos (una lectura rara del módem, un handover a medias).
 *
 * Extraída de MiniICService en v2.1. El motivo no es estética de arquitectura: mientras vivía
 * dentro del servicio, como método privado con su estado en campos del servicio, **era imposible
 * escribir un test de extremo a extremo** — y esta clase es precisamente la que decide si suena
 * una alarma. Ahora ScenarioTest puede recorrer secuencias completas de ciclos y comprobar cuántas
 * alarmas produce un escenario benigno, que es la pregunta que de verdad importa.
 *
 * No es thread-safe por diseño más allá del mapa: se llama siempre desde el mismo hilo (el bucle
 * de análisis, en Dispatchers.Main).
 */
class TemporalConfidence(
    private val confirmationCycles: Int = 3,
    private val minObservationSpacingMs: Long = 2_000L,
    private val maxObservationStallMs: Long = MAX_OBSERVATION_STALL_MS,
    /**
     * 3.0 (#20) — Hueco máximo entre dos observaciones aceptadas para seguir contándolas como
     * consecutivas. Pasado el hueco, la racha vuelve a empezar. Es el mismo valor que usa
     * [CoverageContinuity] para H1 y el contexto de bandas: una sola constante,
     * [CoverageContinuity.MAX_GAP_MS] (120 s; ahí está su porqué).
     *
     * No confundir con [maxObservationStallMs] (30 s), que es otra cosa: la salida de emergencia
     * para aceptar una lectura nueva cuando el módem repite un timestamp congelado. Por qué 120 y
     * no 30: con lecturas cada 10 s (pantalla apagada), 30 s son 3 lecturas perdidas, lo normal
     * con un módem atascado, y ahí hay que dejar pasar una muestra real sin romper nada; 120 s son
     * 12, un hueco de cobertura de verdad, y ahí sí hay que romper la continuidad. La relación la
     * fija CoverageContinuityTest, no solo este comentario.
     */
    private val maxContinuityGapMs: Long = CoverageContinuity.MAX_GAP_MS,
    private val elapsedRealtimeMs: () -> Long = { System.nanoTime() / 1_000_000L }
) {

    private val anomalyStreaks = ConcurrentHashMap<String, Int>()
    private var lastStreakKey = ""
    private var lastObservationToken: Long? = null
    private var lastAcceptedAtMs: Long? = null
    /** 3.2.0 (#54) — Fix that last advanced a position-only streak (see [PositionBoundSuspicion]). */
    private var lastPositionFixToken: Long? = null

    /**
     * 3.2.0 (#54) — The last reading was a position-only suspicion on the SAME fix that already
     * counted: the streak is waiting for a new position. The service asks the GPS for a fresh fix.
     */
    @Volatile var waitingForNewPosition: Boolean = false
        private set

    /**
     * 3.0 (#20) — Pérdida de la servidora utilizable (lista vacía, abstención, modo avión). Dos
     * ciclos sospechosos, un hueco sin señal y otro ciclo de la misma celda ya no completan una
     * confirmación como si fueran seguidos.
     */
    fun interrupt() = reset()

    /**
     * 3.0 — Hay una racha de sospecha en curso (en confirmación o alarma ya confirmada). Lo lee el
     * análisis bajo el mismo cerrojo que la publicación, que es quien la cambia.
     */
    val inConfirmation: Boolean get() = anomalyStreaks.isNotEmpty()

    /** Olvida todas las rachas. Útil al reiniciar el servicio o entre escenarios de test. */
    fun reset() {
        anomalyStreaks.clear()
        lastStreakKey = ""
        lastObservationToken = null
        lastAcceptedAtMs = null
        lastPositionFixToken = null
        waitingForNewPosition = false
    }

    /**
     * Clave por IDENTIDAD COMPLETA. Con el `cellId` pelado, una transición con el mismo CID bajo
     * distinto MNC/TAC/MCC (frontera, roaming, red compartida, multi-SIM) arrastraba la racha de
     * otra celda.
     */
    private fun keyOf(cell: CellData) = cell.identityKey

    fun apply(
        cell: CellData,
        observationToken: Long? = null,
        isFreshDelivery: Boolean = true,
        /**
         * La celda llega sospechosa solo porque [ThreatEpisodeTracker] retiene la promoción, sin
         * evidencia nueva en esta observación. El ciclo cuenta para la continuidad, pero la racha
         * no avanza ni se rompe.
         */
        heldWithoutEvidence: Boolean = false,
        /**
         * Clave de la racha; por defecto, la identidad de la celda. Durante un ping-pong (H10
         * fallida) el servicio pasa [PingPongRule.confirmationKey], el conjunto de identidades, para
         * que alternar entre ellas no reinicie la racha.
         */
        confirmationKey: String? = null,
        /**
         * 3.2.0 (#54) — Identity of the GPS fix this reading was analysed with (its monotonic time),
         * or null without a position. When the suspicion rests only on the position (H11, H16), a
         * reading on the same fix as the one that last advanced the streak does not advance it:
         * three readings of ONE fix are one piece of evidence, not three. Null never holds a streak.
         */
        positionFixToken: Long? = null
    ): CellData {
        val streakKey = confirmationKey ?: keyOf(cell)
        waitingForNewPosition = false

        // Si cambia la celda activa, resetear todos los streaks
        if (streakKey != lastStreakKey) {
            anomalyStreaks.clear()
            lastStreakKey = streakKey
            lastPositionFixToken = null
            lastObservationToken = null
            lastAcceptedAtMs = null
        }

        // requestCellInfoUpdate, callbacks y refrescos manuales pueden entregar exactamente la
        // misma muestra del módem varias veces. Una confirmación exige observaciones nuevas, no
        // invocaciones nuevas. Los tokens del servicio son timestamps monotónicos de CellInfo;
        // también se ignoran respuestas antiguas que terminen fuera de orden.
        val previousToken = lastObservationToken
        val now = elapsedRealtimeMs()
        // Algunos módems entregan timestamps congelados o que retroceden entre LTE y NR. Una
        // callback que sí llegó correctamente puede abrir la puerta tras 30 s para evitar que la
        // confirmación quede bloqueada para siempre. El fallback cacheado de allCellInfo pasa
        // isFreshDelivery=false y nunca puede usar esta salida de emergencia.
        val stalledFreshDelivery = isFreshDelivery && lastAcceptedAtMs?.let {
            now - it >= maxObservationStallMs
        } == true
        // Sin token (módem sin marcas de tiempo) no hay forma de distinguir una muestra nueva de
        // la misma muestra repetida por el fallback cacheado de allCellInfo: solo cuenta una
        // entrega fresca, igual que en ThreatEpisodeTracker. Antes, tres entregas cacheadas de la
        // misma muestra confirmaban una alarma.
        val isNewObservation = if (observationToken == null) {
            isFreshDelivery
        } else {
            previousToken == null ||
                (observationToken > previousToken &&
                    (!cell.isSuspicious || observationToken - previousToken >= minObservationSpacingMs)) ||
                stalledFreshDelivery
        }

        if (!isNewObservation) {
            return decorate(cell, anomalyStreaks[streakKey] ?: 0)
        }
        // Una aceptación de emergencia no debe hacer retroceder la marca de agua: si lo hiciera,
        // un token pequeño posterior parecería nuevo y podría avanzar otro ciclo inmediatamente.
        if (observationToken != null && (previousToken == null || observationToken > previousToken)) {
            lastObservationToken = observationToken
        }
        // 3.0 (#20) — Demasiado tiempo desde la última observación aceptada: no son consecutivas.
        if (lastAcceptedAtMs?.let { now - it > maxContinuityGapMs } == true) {
            anomalyStreaks.clear()
            lastPositionFixToken = null
        }
        lastAcceptedAtMs = now

        val positionBound = cell.isSuspicious && PositionBoundSuspicion.isPositionBound(cell.heuristicReport)
        val samePositionAgain = positionBound && positionFixToken != null &&
            positionFixToken == lastPositionFixToken && (anomalyStreaks[streakKey] ?: 0) > 0

        val currentStreak = when {
            // Retención del episodio sin evidencia nueva: neutra. Antes avanzaba la racha, y dos
            // fallos sub-umbral seguidos de dos ciclos limpios confirmaban una alarma.
            cell.isSuspicious && heldWithoutEvidence -> anomalyStreaks[streakKey] ?: 0
            // 3.2.0 (#54) — Same fix as the reading that already counted: neutral, like a hold.
            // Before, one bogus fix read in three cycles confirmed an alarm on its own.
            samePositionAgain -> {
                waitingForNewPosition = true
                anomalyStreaks[streakKey] ?: 0
            }
            cell.isSuspicious -> {
                val newStreak = (anomalyStreaks[streakKey] ?: 0) + 1
                anomalyStreaks[streakKey] = newStreak
                lastPositionFixToken = if (positionBound) positionFixToken else null
                newStreak
            }
            else -> {
                anomalyStreaks.remove(streakKey)
                lastPositionFixToken = null
                0
            }
        }

        return decorate(cell, currentStreak)
    }

    private fun decorate(cell: CellData, currentStreak: Int): CellData {
        val requiredCycles = requiredCycles(cell)
        val isConfirmed = cell.isSuspicious && currentStreak >= requiredCycles

        return cell.copy(
            isSuspicious = isConfirmed,
            temporalProgress = com.alexisgordr.icdetector.models.TemporalProgress(
                phase = currentStreak.coerceAtMost(requiredCycles),
                required = requiredCycles
            ),
            suspiciousReason = when {
                isConfirmed -> cell.suspiciousReason
                // v2.10.6 — Si una celda llegara sospechosa sin motivo, se escribía el literal
                // "null". Hoy no ocurre (todo fallo añade su motivo), pero el texto ya no depende
                // de ello. Con motivo, la cadena es idéntica a la de antes.
                cell.isSuspicious -> listOfNotNull(
                    com.alexisgordr.icdetector.models.StoredReasons.confirmingPrefix(currentStreak, requiredCycles),
                    cell.suspiciousReason
                ).joinToString(" ")
                // La celda no llega al umbral de sospecha, pero SÍ falló heurísticas. Antes esto
                // era `null` y el motivo se perdía para siempre: la fila acababa en el historial
                // como "85 / OK". Ahora se conserva marcado como sub-umbral. No cambia nada del
                // comportamiento de alarma (isSuspicious sigue siendo false, no suena nada, no se
                // muestra como amenaza): solo deja de destruirse la evidencia.
                cell.suspiciousReason != null -> "$SUBTHRESHOLD_PREFIX ${cell.suspiciousReason}"
                else -> null
            }
        )
    }

    /**
     * Dos fallos fuertes en la misma observación (dos cualesquiera de H11, H13, H15 y H16) reducen
     * la confirmación a dos observaciones reales. Un fallo fuerte aislado conserva los tres ciclos
     * para no convertir una lectura defectuosa del módem o del GPS en alarma instantánea.
     *
     * Dos fallos fuertes NO son necesariamente evidencias independientes: H11 y H16 leen el mismo
     * fijo GPS y las posiciones guardadas de las mismas celdas, así que una posición errónea puede
     * hacer fallar las dos y acortar la confirmación por una sola causa (y H11 y H15 pueden
     * reaccionar al mismo cambio de PCI/ARFCN). Es una limitación documentada (MANUAL, «Shared
     * evidence»), no una garantía de independencia; la regla no se ha cambiado.
     */
    private fun requiredCycles(cell: CellData): Int {
        val report = cell.heuristicReport
        val strongFailures = listOf(
            report.mobileCellId,       // H11: contradicción geográfica
            report.signalBaseline,     // H13: ruptura del baseline local
            report.rfStability,        // H15: identidad RF cambiante
            report.transitionCoherence // H16: handover físicamente incoherente
        ).count { it == HeuristicStatus.FAILED }
        return if (cell.isSuspicious && strongFailures >= 2) 2 else confirmationCycles
    }

    companion object {
        /**
         * Tiempo tras el que una entrega fresca se acepta aunque el módem repita un timestamp
         * congelado: 3 lecturas perdidas con la pantalla apagada (cada 10 s). Debe ser menor que
         * [CoverageContinuity.MAX_GAP_MS]; ver CoverageContinuityTest.
         */
        const val MAX_OBSERVATION_STALL_MS = 30_000L
    }
}
