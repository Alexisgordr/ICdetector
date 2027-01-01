package com.alexisgordr.icdetector.core

/**
 * 3.2.1 — Why a signal under test reported a reading, as it was at that moment.
 *
 * The verdict of those signals is not stored in the history: it is recomputed from it. But the
 * history is pruned by age and keeps learning, so the same reading judged months later could have
 * another reference, or none. An observation forensic case therefore carries this with a sample:
 * what was seen, what was usual, and how much history backed the usual value.
 *
 * WHICH CELL AND WHEN. The case is opened by the next cycle that is published, and the cycle that
 * saw the signal may have been discarded: after a visit of a single reading, the sample that stores
 * this can already be on another cell. So the evidence names the cell and the time of the reading
 * that produced it, and never depends on the sample it travels in.
 */
data class IdentitySignalEvidence(
    val kind: Kind,
    /** The value in the reading: a TAC, or a bandwidth in kHz. */
    val seen: String,
    /** The cell's established value it was compared with. */
    val usual: String,
    /** Observations and distinct days of [usual] in the settled history when it was judged. */
    val usualObservations: Int,
    val usualDays: Int,
    /** False when the reading's radio fields were not settled yet (TAC only; bandwidth waits). */
    val rfSettled: Boolean,
    /** The serving cell of the reading that produced the signal. */
    val cell: Cell,
    /** Wall clock of that reading, ms since the epoch. */
    val readingWallMs: Long,
    /** Observations of [seen] already in the settled history: how far it was from being accepted. */
    val seenObservations: Int = 0,
    /** First and last stored timestamp of [usual] (local time, as the history stores it), if known. */
    val usualFirstSeen: String? = null,
    val usualLastSeen: String? = null,
    /** Monotonic clock of that reading (ms since boot), to measure delays; null if not known. Not stored. */
    val readingElapsedMs: Long? = null
) {
    enum class Kind { TAC, BANDWIDTH_KHZ }

    data class Cell(
        val mcc: String, val mnc: String, val tac: String, val cellId: String, val radio: String,
        /** Channel validated for the technology, or null. */
        val channel: Int?
    )

    /**
     * The fields a forensic sample stores, in a fixed order. Strings, numbers and booleans only;
     * unknown ones are left out.
     *
     * [storedAtWallMs], [storedAtElapsedMs]: clocks of the sample that stores it. The recorder keeps
     * the minute before the cycle that OPENS the case, not before the signal, so `storedDelayMs` says
     * how much of that minute is after the signal: the context kept before it is one minute less
     * this delay. It is measured on the monotonic clock when both ends have it, so a wall clock that
     * is set back or forward in between does not change it; the wall clock is only the fallback.
     */
    fun fields(storedAtWallMs: Long? = null, storedAtElapsedMs: Long? = null): Map<String, Any> = linkedMapOf<String, Any>(
        "kind" to kind.name,
        "seen" to seen,
        "usual" to usual,
        "usualObservations" to usualObservations,
        "usualDays" to usualDays,
        "seenObservations" to seenObservations,
        "rfSettled" to rfSettled,
        "minObservations" to CellTacConsistency.MIN_OBSERVATIONS,
        "minDays" to CellTacConsistency.MIN_DAYS,
        "cellMcc" to cell.mcc,
        "cellMnc" to cell.mnc,
        "cellTac" to cell.tac,
        "cellId" to cell.cellId,
        "cellRadio" to cell.radio,
        "readingTimeUtc" to java.time.Instant.ofEpochMilli(readingWallMs).toString()
    ).apply {
        val delay = when {
            storedAtElapsedMs != null && readingElapsedMs != null -> storedAtElapsedMs - readingElapsedMs
            storedAtWallMs != null -> storedAtWallMs - readingWallMs
            else -> null
        }
        delay?.let { put("storedDelayMs", it.coerceAtLeast(0L)) }
        cell.channel?.let { put("cellChannel", it) }
        usualFirstSeen?.let { put("usualFirstSeen", it) }
        usualLastSeen?.let { put("usualLastSeen", it) }
    }
}
