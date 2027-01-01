package com.alexisgordr.icdetector.core

import com.alexisgordr.icdetector.core.CellBandwidthConsistency.BandwidthSighting
import com.alexisgordr.icdetector.core.CellTacConsistency.TacSighting
import com.alexisgordr.icdetector.models.RadioTech

/**
 * 3.2.1 (shadow) — Runs [CellTacConsistency] and [CellBandwidthConsistency] for the serving cell and
 * says what to write in the terminal. Nothing else: no rule, score, alarm, stored row or forensic
 * case depends on it, and nothing is stored (both verdicts can be recomputed from the history,
 * which is how they are reviewed).
 *
 * The history is read only when the reading changes (identity, channel, bandwidth or settled
 * state), not on every cycle, and a line is returned only when it is new FOR THAT CELL, so a cell
 * that stays anomalous is written once. Two different cells with the same discrepancy give the
 * same words and are still two signals: the comparison is by cell and kind, never by text alone.
 * Thread-safe: called from the analysis.
 */
internal class IdentityConsistencyShadow {

    data class Reading(
        val mcc: String, val mnc: String, val tac: String, val cellId: String, val radio: RadioTech,
        /** Channel already validated for the technology, or null. */
        val channel: Int?,
        val bandwidthKhz: Int?,
        val rfSettled: Boolean
    )

    data class Outcome(
        val tac: CellTacConsistency.Result,
        val bandwidth: CellBandwidthConsistency.Result,
        /** Lines to write now; empty when nothing changed or nothing is anomalous. */
        val newLines: List<String>,
        /** What backs each of [newLines], in the same order, for an observation forensic case. */
        val newEvidence: List<IdentitySignalEvidence> = emptyList()
    )

    private var lastReading: Reading? = null
    private var lastOutcome: Outcome? = null
    /** What the previous reading reported, as cell + kind + text (see [signalKey]). */
    private var lastKeys: Set<String> = emptySet()

    /** [tacHistory] and [bandwidthHistory] are called at most once, and only when the reading changed. */
    @Synchronized
    fun observe(
        reading: Reading,
        tacHistory: () -> List<TacSighting>,
        bandwidthHistory: (channel: Int) -> List<BandwidthSighting>,
        /** Wall clock of this reading; only stamped on the evidence, never part of the comparison. */
        nowWallMs: Long = 0L,
        /** Monotonic clock of this reading, to measure how long until it is stored; null if not given. */
        nowElapsedMs: Long? = null
    ): Outcome {
        lastOutcome?.takeIf { reading == lastReading }?.let { return it.copy(newLines = emptyList(), newEvidence = emptyList()) }
        val tac = CellTacConsistency.evaluate(
            reading.cellId, reading.tac,
            if (known(reading.cellId) && known(reading.tac)) tacHistory() else emptyList()
        )
        val bandwidth = CellBandwidthConsistency.evaluate(
            reading.radio, reading.bandwidthKhz, reading.rfSettled,
            // Without a channel there is no "this cell on this channel": no reference.
            if (reading.rfSettled && reading.radio == RadioTech.LTE && reading.channel != null &&
                reading.bandwidthKhz in CellBandwidthConsistency.LTE_BANDWIDTHS_KHZ && known(reading.cellId)
            ) bandwidthHistory(reading.channel) else emptyList()
        )
        // The cell of THIS reading: the case may be stored later, in a sample of another cell.
        val cell = IdentitySignalEvidence.Cell(
            reading.mcc, reading.mnc, reading.tac.trim(), reading.cellId, reading.radio.name, reading.channel
        )
        val found = buildList {
            if (tac.anomalous) add(
                tacLine(reading.tac.trim(), tac.establishedTac.orEmpty(), reading.rfSettled) to IdentitySignalEvidence(
                    IdentitySignalEvidence.Kind.TAC, reading.tac.trim(), tac.establishedTac.orEmpty(),
                    tac.establishedObservations, tac.establishedDays, reading.rfSettled, cell, nowWallMs,
                    tac.currentObservations, tac.establishedFirstSeen, tac.establishedLastSeen, nowElapsedMs
                )
            )
            if (bandwidth.anomalous) add(
                bandwidthLine(reading.bandwidthKhz ?: 0, bandwidth.usualKhz ?: 0) to IdentitySignalEvidence(
                    IdentitySignalEvidence.Kind.BANDWIDTH_KHZ, (reading.bandwidthKhz ?: 0).toString(), (bandwidth.usualKhz ?: 0).toString(),
                    bandwidth.usualObservations, bandwidth.usualDays, reading.rfSettled, cell, nowWallMs,
                    bandwidth.currentObservations, bandwidth.usualFirstSeen, bandwidth.usualLastSeen, nowElapsedMs
                )
            )
        }
        val keys = found.map { signalKey(it.second, it.first) }
        val fresh = found.filterIndexed { i, _ -> keys[i] !in lastKeys }
        lastReading = reading; lastKeys = keys.toSet()
        return Outcome(tac, bandwidth, fresh.map { it.first }, fresh.map { it.second }).also { lastOutcome = it }
    }

    /** History cleared or monitoring restarted: the next reading is judged and written again. */
    @Synchronized
    fun reset() { lastReading = null; lastOutcome = null; lastKeys = emptySet() }

    companion object {
        const val LOG_TAG = "[IDENTIDAD sombra]"
        const val NOT_SCORED = " (en sombra, no puntúa)"
        const val UNSETTLED_MARK = " [lectura sin asentar]"

        fun tacLine(nowTac: String, usualTac: String, rfSettled: Boolean): String =
            "misma celda con otro TAC: ahora $nowTac, habitual $usualTac" +
                (if (rfSettled) "" else UNSETTLED_MARK) + NOT_SCORED

        fun bandwidthLine(nowKhz: Int, usualKhz: Int): String =
            "celda conocida con otro ancho de banda: ahora ${mhz(nowKhz)} MHz, habitual ${mhz(usualKhz)} MHz" + NOT_SCORED

        /** 20000 → "20", 1400 → "1.4". No locale: the terminal is not localised by number format. */
        fun mhz(khz: Int): String = if (khz % 1000 == 0) (khz / 1000).toString() else "${khz / 1000}.${(khz % 1000) / 100}"

        /** One signal: which cell, which kind, and what it said. */
        internal fun signalKey(e: IdentitySignalEvidence, line: String): String =
            listOf(e.cell.mcc, e.cell.mnc, e.cell.tac, e.cell.cellId, e.cell.radio, e.cell.channel?.toString().orEmpty(), e.kind.name, line)
                .joinToString("\u001f")

        private fun known(value: String) = value.isNotBlank() && value.trim() != "N/A"
    }
}
