package com.alexisgordr.icdetector.core

/**
 * 3.2.0 (#51) — Is the RF identity of this reading (PCI, channel, power) settled?
 *
 * WHAT WAS SEEN. On a Galaxy S22 (Exynos, Orange RO) the first serving-cell reading after a change of
 * Cell ID carries the NEW Cell ID with the PREVIOUS cell's PCI, channel and power; the next reading,
 * seconds later, is right (10 of 11 handovers in the reporter's cases). The owner's Pixel 9a does it
 * too, and also WITHOUT a cell change: the same Cell ID shows another carrier's channel for exactly
 * one reading (29 trust-contradiction cases in six weeks, every one a single reading).
 *
 * WHAT IT BROKE. The app audited and stored exactly that reading (a handover row is written on the
 * first reading of the new cell). Each arrival added the previous cell's PCI to the new cell's
 * history, so H15 saw "one identity alternating PCIs"; H13 compared the previous cell's power with
 * this cell's history; and local trust reported a changed identity and opened a forensic case.
 *
 * THE GATE. An RF identity counts once two consecutive readings agree on (Cell ID, PCI, channel).
 * Until then H13, H14, H15, the RF part of H11 and the PCI/ARFCN trust check are N/A, and the row is
 * stored flagged so nothing learns from it. Three additions to the reporter's proposal:
 *  - it also arms when PCI or channel change with the SAME Cell ID (the Pixel case);
 *  - a pair the cell already has in its clean history, and that is not just the previous reading's
 *    pair, settles at once ([knownPairSettles]): a healthy modem loses nothing on known cells, and an
 *    affected one settles on the first correct reading instead of the second;
 *  - it EXPIRES: after [expiryReadings] unsettled readings in a row, or [expiryMs], the rules run on
 *    the raw readings again. A transmitter that changes identity on every reading would otherwise
 *    never settle and never be judged. The gate fails towards detection, not towards silence.
 *
 * Identity churn is not hidden either: H10 and H17 observe the Cell ID before this gate and are not
 * gated. Thread-safe: observed on delivery (main thread), completed during the analysis.
 */
class RfSettleGate(
    private val expiryReadings: Int = EXPIRY_READINGS,
    private val expiryMs: Long = EXPIRY_MS
) {
    /** Why a reading is not settled. [code] is what the row stores, e.g. `H15(handover_sin_asentar)`. */
    enum class SettleCause(val code: String) {
        /** First reading after a change of Cell ID. */
        HANDOVER("handover_sin_asentar"),
        /** Same Cell ID, PCI or channel different from the previous reading. */
        RF_CHANGE("rf_sin_asentar")
    }

    /** PCI and channel already validated for the technology (null = unknown, matches anything). */
    data class Key(val identity: String, val pci: Int?, val arfcn: Int?)

    data class Verdict(
        val settled: Boolean,
        /** Null when settled. */
        val cause: SettleCause?,
        /** The reading before this one (the previous cell after a handover), or null at the start. */
        val previous: Key?,
        val current: Key,
        /** Settled only because the gate gave up waiting: the rules run on raw readings. */
        val expired: Boolean = false,
        internal val sequence: Long = 0L
    ) {
        val unsettledCode: String? get() = cause?.code
    }

    private var last: Key? = null
    private var lastToken: Long? = null
    private var lastVerdict: Verdict? = null
    private var agreeing = 0
    private var unsettledReadings = 0
    private var unsettledSinceMs: Long? = null
    private var sequence = 0L

    /**
     * A serving-cell reading, in delivery order. [observationToken]: the modem's timestamp of the
     * reading; the same token again is the same sample delivered twice and returns the same verdict.
     * [nowMs]: monotonic.
     */
    @Synchronized
    fun observe(key: Key, observationToken: Long?, nowMs: Long): Verdict {
        // The same modem sample delivered again (same timestamp AND same data) is not a second
        // reading: same verdict. Two guards, because some modems repeat a timestamp on readings that
        // are in fact different (the app already knows them: H1 abstains there): a reading with other
        // data is a new reading whatever its timestamp, and a wait never outlives [expiryMs] even if
        // the timestamp never changes. Without them such a modem would leave H13, H14 and H15 in N/A,
        // and its rows unused as radio history, for as long as the timestamp stayed frozen.
        lastVerdict?.let { verdict ->
            if (observationToken != null && observationToken == lastToken && verdict.current == key) {
                val since = unsettledSinceMs
                if (!verdict.settled && since != null && nowMs - since >= expiryMs) {
                    return verdict.copy(settled = true, cause = null, expired = true).also { lastVerdict = it }
                }
                return verdict
            }
        }
        lastToken = observationToken
        val previous = last
        val cause: SettleCause? = when {
            // Nothing to compare with (start, or after a reset): taken as it comes. A mixed reading
            // needs a handover in that very reading; gating every start would cost more than it saves.
            previous == null -> { agreeing = AGREEING_READINGS; null }
            previous.identity != key.identity -> { agreeing = 1; SettleCause.HANDOVER }
            !sameRf(previous, key) -> { agreeing = 1; SettleCause.RF_CHANGE }
            else -> { agreeing++; null }
        }
        // What the modem left out in this reading keeps the value known for the same cell.
        last = if (previous != null && previous.identity == key.identity && cause == null) {
            Key(key.identity, key.pci ?: previous.pci, key.arfcn ?: previous.arfcn)
        } else key

        val verdict = if (agreeing >= AGREEING_READINGS) {
            settledNow()
            Verdict(true, null, previous, key, sequence = ++sequence)
        } else {
            unsettledReadings++
            val since = unsettledSinceMs ?: nowMs.also { unsettledSinceMs = it }
            val expired = unsettledReadings > expiryReadings || nowMs - since >= expiryMs
            val waitingCause = cause ?: lastVerdict?.cause ?: SettleCause.RF_CHANGE
            if (expired) Verdict(true, null, previous, key, expired = true, sequence = ++sequence)
            else Verdict(false, waitingCause, previous, key, sequence = ++sequence)
        }
        lastVerdict = verdict
        return verdict
    }

    /**
     * The analysis found that [verdict]'s pair is a known one ([knownPairSettles]). Returns the
     * settled verdict for that reading. If it is still the latest reading the gate itself settles,
     * so the next equal reading does not wait.
     */
    @Synchronized
    fun settleByKnownPair(verdict: Verdict): Verdict {
        if (verdict.settled) return verdict
        val settled = verdict.copy(settled = true, cause = null)
        if (lastVerdict?.sequence == verdict.sequence) {
            agreeing = AGREEING_READINGS
            settledNow()
            lastVerdict = settled
        }
        return settled
    }

    /**
     * The history was cleared: start again. It is NOT called on a loss of service or a gap in the
     * readings (3.2.1, #68 point 9: the comment said so). After a gap the first reading on another
     * cell is a handover like any other and waits one reading; on the same cell nothing changes.
     */
    @Synchronized
    fun reset() {
        last = null
        lastToken = null
        lastVerdict = null
        agreeing = 0
        settledNow()
    }

    private fun settledNow() {
        unsettledReadings = 0
        unsettledSinceMs = null
    }

    companion object {
        const val AGREEING_READINGS = 2
        /** The three cycles of the temporal confirmation. */
        const val EXPIRY_READINGS = 3
        /** [TemporalConfidence.MAX_OBSERVATION_STALL_MS]: three lost readings with the screen off. */
        const val EXPIRY_MS = 30_000L

        /** Same RF as far as both readings know: an unknown value contradicts nothing. */
        fun sameRf(a: Key, b: Key): Boolean =
            (a.pci == null || b.pci == null || a.pci == b.pci) && (a.arfcn == null || b.arfcn == null || a.arfcn == b.arfcn)

        /**
         * Fast path. True when an unsettled reading shows a (channel, PCI) pair that the cell already
         * has in its clean history ([knownPcisByArfcn], from local trust evidence) AND that pair is
         * not simply the one of the previous reading. The second condition is what keeps the mixed
         * reading out: it carries, by definition, the previous reading's pair.
         */
        fun knownPairSettles(verdict: Verdict, knownPcisByArfcn: Map<Int, Set<Int>>): Boolean {
            if (verdict.settled) return false
            val pci = verdict.current.pci ?: return false
            val arfcn = verdict.current.arfcn ?: return false
            if (knownPcisByArfcn[arfcn]?.contains(pci) != true) return false
            val previous = verdict.previous ?: return true
            return !(previous.pci == pci && previous.arfcn == arfcn)
        }

        /** Terminal line of an unsettled reading (Spanish; TerminalLocalization translates it). No identities. */
        fun line(cause: SettleCause): String = when (cause) {
            SettleCause.HANDOVER -> "Lectura sin asentar tras el cambio de celda: PCI, frecuencia y potencia en espera de una segunda lectura igual."
            SettleCause.RF_CHANGE -> "Lectura sin asentar: el PCI o la frecuencia han cambiado y se espera una segunda lectura igual."
        }

        const val EXPIRED_LINE = "Lecturas sin asentar: el PCI o la frecuencia no se repiten; las reglas vuelven a evaluarse con cada lectura."
    }
}
