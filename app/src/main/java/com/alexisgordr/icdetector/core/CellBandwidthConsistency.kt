package com.alexisgordr.icdetector.core

import com.alexisgordr.icdetector.models.RadioTech

/**
 * 3.2.1 (shadow, not scored) — Does this LTE cell use the bandwidth it has always used?
 *
 * WHY. The bandwidth of an LTE cell is fixed by the operator and announced by the cell; the phone
 * decodes the carrier over exactly that width, so a transmitter cannot announce one and send
 * another. The commercial unit measured in the Devilray study (arXiv 2605.19232) transmits at
 * 5 MHz only. A copy of a real 20 MHz cell made with it is the same identity, PCI and channel at
 * another width, and that is something the app already stores for every reading.
 *
 * NOT "5 MHz is bad". Any of the six LTE widths is legitimate somewhere. The check compares a cell
 * on a channel with its own history: a width never seen there, when the cell has an established
 * one. Hiding from it means matching the real width, which needs a more capable transmitter.
 *
 * WHAT IS LEGITIMATE. Operators do refarm spectrum, rarely; the old width then stops, so a width
 * seen [MIN_OBSERVATIONS] times on [MIN_DAYS] different days becomes the cell's own.
 *
 * THE MIXED READING. The first reading after a cell change can carry the previous cell's radio
 * fields (#51), bandwidth included. It is not judged, and it must not feed the history.
 *
 * LIMITS. LTE only (Android does not report the width of an NR cell); needs a modem that reports
 * it and history of the real cell on that channel; says nothing about a new identity.
 *
 * MEASURED before writing it: 68 days of the owner's history, bandwidth present in every row,
 * 214 cell-and-channel pairs. Four readings differ from their pair's usual width and all four are
 * mixed readings, already flagged as unsettled; among settled readings, none.
 */
internal object CellBandwidthConsistency {

    const val MIN_OBSERVATIONS = 10
    const val MIN_DAYS = 2

    /** The channel bandwidths LTE defines (3GPP TS 36.101), in kHz. */
    val LTE_BANDWIDTHS_KHZ: Set<Int> = setOf(1_400, 3_000, 5_000, 10_000, 15_000, 20_000)

    /** What the settled history holds for one bandwidth of this identity on this channel. */
    data class BandwidthSighting(
        val bandwidthKhz: Int, val observations: Int, val days: Int,
        /** First and last stored timestamp of this bandwidth, as text that sorts by time; null if unknown. */
        val firstSeen: String? = null, val lastSeen: String? = null
    )

    enum class Verdict {
        /** Not LTE, bandwidth not reported, or a value LTE does not define. */
        NOT_APPLICABLE,
        /** The radio fields of this reading are not settled yet. */
        UNSETTLED,
        /** No bandwidth of this cell on this channel has enough history to be a reference. */
        NO_REFERENCE,
        /** The reading's bandwidth is an established one for this cell on this channel. */
        CONSISTENT,
        /** The cell has an established bandwidth on this channel and this reading has another. */
        CHANGED
    }

    data class Result(
        val verdict: Verdict,
        /** The established bandwidth with most observations; null without a reference. */
        val usualKhz: Int? = null,
        /** Observations and distinct days of [usualKhz] in the history that was judged. */
        val usualObservations: Int = 0,
        val usualDays: Int = 0,
        /** Observations of the READING's bandwidth in that history, established or not. */
        val currentObservations: Int = 0,
        val usualFirstSeen: String? = null,
        val usualLastSeen: String? = null
    ) {
        val anomalous: Boolean get() = verdict == Verdict.CHANGED
    }

    fun isEstablished(sighting: BandwidthSighting): Boolean =
        sighting.bandwidthKhz in LTE_BANDWIDTHS_KHZ &&
            sighting.observations >= MIN_OBSERVATIONS && sighting.days >= MIN_DAYS

    /**
     * [sightings]: one entry per bandwidth in the SETTLED history of this identity on this channel,
     * NOT counting the reading being judged. Entries for the same bandwidth are added together.
     */
    fun evaluate(
        radio: RadioTech,
        bandwidthKhz: Int?,
        rfSettled: Boolean,
        sightings: List<BandwidthSighting>
    ): Result {
        if (radio != RadioTech.LTE || bandwidthKhz == null || bandwidthKhz !in LTE_BANDWIDTHS_KHZ) {
            return Result(Verdict.NOT_APPLICABLE)
        }
        if (!rfSettled) return Result(Verdict.UNSETTLED)
        val merged = sightings
            .groupBy { it.bandwidthKhz }
            .map { (khz, group) ->
                // As in CellTacConsistency: the largest day count never overstates.
                BandwidthSighting(
                    khz, group.sumOf { it.observations.coerceAtLeast(0) }, group.maxOf { it.days },
                    group.mapNotNull { it.firstSeen }.minOrNull(), group.mapNotNull { it.lastSeen }.maxOrNull()
                )
            }
        val seenBefore = merged.firstOrNull { it.bandwidthKhz == bandwidthKhz }?.observations ?: 0
        val established = merged
            .filter(::isEstablished)
            .sortedWith(compareByDescending<BandwidthSighting> { it.observations }.thenBy { it.bandwidthKhz })
        if (established.isEmpty()) return Result(Verdict.NO_REFERENCE)
        val usual = established.first()
        val verdict = if (established.any { it.bandwidthKhz == bandwidthKhz }) Verdict.CONSISTENT else Verdict.CHANGED
        return Result(
            verdict, usual.bandwidthKhz, usual.observations, usual.days,
            currentObservations = seenBefore, usualFirstSeen = usual.firstSeen, usualLastSeen = usual.lastSeen
        )
    }
}
