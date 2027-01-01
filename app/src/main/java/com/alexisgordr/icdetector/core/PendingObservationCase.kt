package com.alexisgordr.icdetector.core

/**
 * 3.2.1 — The request of a signal under test for an observation forensic case, between the cycle
 * that saw it and the next cycle that is published (the one that saw it may be discarded).
 *
 * What it guarantees:
 *  - NOTHING IS OVERWRITTEN. Two signals seen before a cycle is published are both kept, in order
 *    (up to [MAX_PENDING]; equal ones once).
 *  - CONSUMED ONCE. [take] hands everything over and leaves nothing: two cycles cannot get the same
 *    request.
 *  - THE SETTING IS ASKED AGAIN when it is consumed: turned off in between, the request is dropped.
 *  - IT EXPIRES, each signal on its own. One older than [MAX_AGE_MS] is dropped: the recorder keeps
 *    the 60 s before the cycle that OPENS the case, so a case opened long after the signal would
 *    not contain its moment. A recent signal is not lost because an older one expired.
 *  - [clear] on a stop or when the history is cleared: nothing from before is recorded afterwards.
 *
 * Thread-safe. Times are monotonic (elapsed) milliseconds.
 */
class PendingObservationCase(private val maxAgeMs: Long = MAX_AGE_MS) {

    private class Entry(val evidence: IdentitySignalEvidence, val offeredAtMs: Long)
    private val pending = ArrayList<Entry>()

    /** A signal has just been seen and the setting allows a case. Empty evidence asks for nothing. */
    @Synchronized
    fun offer(evidence: List<IdentitySignalEvidence>, nowElapsedMs: Long) {
        // Expired requests must not hold a place that a new one needs.
        if (evidence.isNotEmpty()) pending.removeAll { nowElapsedMs - it.offeredAtMs > maxAgeMs }
        for (e in evidence) {
            if (pending.none { it.evidence == e } && pending.size < MAX_PENDING) pending += Entry(e, nowElapsedMs)
        }
    }

    /**
     * A cycle is being published: everything pending that is still inside the recorder's window, or
     * null when there is nothing to open a case for (nothing pending, the setting is now off, or
     * all of it is too old). Each signal expires on its own: an old one does not take a recent one
     * with it. Always leaves nothing pending.
     */
    @Synchronized
    fun take(nowElapsedMs: Long, settingEnabled: Boolean): List<IdentitySignalEvidence>? {
        if (pending.isEmpty()) return null
        // A clock that went back is not "old": elapsed time does not, and if it did, keep the evidence.
        val alive = pending.filter { nowElapsedMs - it.offeredAtMs <= maxAgeMs }.map { it.evidence }
        pending.clear()
        return if (!settingEnabled || alive.isEmpty()) null else alive
    }

    @Synchronized
    fun clear() = pending.clear()

    @get:Synchronized
    val isEmpty: Boolean get() = pending.isEmpty()

    companion object {
        /** The recorder's window before a case: beyond it the moment of the signal is not in the case. */
        const val MAX_AGE_MS = 60_000L
        const val MAX_PENDING = 8
    }
}
