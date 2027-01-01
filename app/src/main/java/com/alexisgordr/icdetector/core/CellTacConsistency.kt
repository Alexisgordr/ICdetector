package com.alexisgordr.icdetector.core

/**
 * 3.2.1 (shadow, not scored) — Is this cell under the tracking area where it has always been?
 *
 * WHY. A tracking area update is what makes a phone hand over its identity, so a transmitter that
 * copies a real cell changes the TAC and nothing else ("UE-recovery" in the Devilray study,
 * arXiv 2605.19232: MCC, MNC, Cell ID, PCI and channel copied, only the TAC different). The app keys
 * a cell by MCC-MNC-TAC-CellID-radio, so that copy arrives as a cell never seen before: no radio
 * history, no power reference, nothing for H13 or local trust to compare. This check looks across
 * the TAC instead: the same MCC, MNC, Cell ID and radio, known under one TAC, now under another.
 *
 * WHAT IS LEGITIMATE. An operator does move cells between tracking areas, rarely. The old TAC then
 * stops and the new one stays, so a TAC counts as this cell's own once it has been seen
 * [MIN_OBSERVATIONS] times on [MIN_DAYS] different days, and from then on it is not reported.
 * The same bar applies to the reference: a TAC seen once (one bad reading) is nobody's reference.
 *
 * LIMITS. It needs history of the real cell, so it says nothing in a place visited for the first
 * time. A transmitter that keeps the real TAC is outside it. One that stays for [MIN_DAYS] days
 * becomes accepted after having been reported during all of them.
 *
 * MEASURED before writing it: 68 days of the owner's history, 184 cells, none under two TACs.
 */
internal object CellTacConsistency {

    const val MIN_OBSERVATIONS = 10
    const val MIN_DAYS = 2

    /** What the clean history holds for one TAC of this MCC, MNC, Cell ID and radio. */
    data class TacSighting(
        val tac: String, val observations: Int, val days: Int,
        /** First and last stored timestamp of this TAC, as text that sorts by time; null if unknown. */
        val firstSeen: String? = null, val lastSeen: String? = null
    )

    enum class Verdict {
        /** TAC or Cell ID unknown in this reading. */
        NOT_APPLICABLE,
        /** No TAC of this cell has enough history to be a reference. */
        NO_REFERENCE,
        /** The reading's TAC is the cell's established one. */
        CONSISTENT,
        /** The reading's TAC is established and so is another: a cell the operator moved. */
        BOTH_ESTABLISHED,
        /** The cell has an established TAC and this reading carries another one. */
        NEW_TAC_ON_KNOWN_CELL
    }

    data class Result(
        val verdict: Verdict,
        /** The cell's established TAC with most observations; null without a reference. */
        val establishedTac: String? = null,
        /** Observations and distinct days of [establishedTac] in the history that was judged. */
        val establishedObservations: Int = 0,
        val establishedDays: Int = 0,
        /** Observations of the READING's TAC in that history, established or not. */
        val currentObservations: Int = 0,
        val establishedFirstSeen: String? = null,
        val establishedLastSeen: String? = null
    ) {
        val anomalous: Boolean get() = verdict == Verdict.NEW_TAC_ON_KNOWN_CELL
    }

    fun isEstablished(sighting: TacSighting): Boolean =
        known(sighting.tac) && sighting.observations >= MIN_OBSERVATIONS && sighting.days >= MIN_DAYS

    /**
     * [sightings]: one entry per TAC under which this MCC, MNC, Cell ID and radio is in the clean
     * history, NOT counting the reading being judged. Entries for the same TAC are added together.
     */
    fun evaluate(cellId: String, tac: String, sightings: List<TacSighting>): Result {
        if (!known(cellId) || !known(tac)) return Result(Verdict.NOT_APPLICABLE)
        val current = tac.trim()
        val merged = sightings
            .filter { known(it.tac) }
            .groupBy { it.tac.trim() }
            .map { (t, group) ->
                // Days of two entries may overlap, so their sum could invent a second day: take the
                // largest, which never overstates.
                TacSighting(
                    t, group.sumOf { it.observations.coerceAtLeast(0) }, group.maxOf { it.days },
                    group.mapNotNull { it.firstSeen }.minOrNull(), group.mapNotNull { it.lastSeen }.maxOrNull()
                )
            }
        val seenBefore = merged.firstOrNull { it.tac == current }?.observations ?: 0
        val established = merged
            .filter(::isEstablished)
            .sortedWith(compareByDescending<TacSighting> { it.observations }.thenBy { it.tac })
        if (established.isEmpty()) return Result(Verdict.NO_REFERENCE)
        val reference = established.firstOrNull { it.tac != current } ?: established.first()
        val verdict = when {
            established.none { it.tac == current } -> Verdict.NEW_TAC_ON_KNOWN_CELL
            established.size > 1 -> Verdict.BOTH_ESTABLISHED
            else -> Verdict.CONSISTENT
        }
        return Result(
            verdict, reference.tac, reference.observations, reference.days,
            currentObservations = seenBefore, establishedFirstSeen = reference.firstSeen, establishedLastSeen = reference.lastSeen
        )
    }

    private fun known(value: String): Boolean = value.isNotBlank() && value.trim() != "N/A"
}
