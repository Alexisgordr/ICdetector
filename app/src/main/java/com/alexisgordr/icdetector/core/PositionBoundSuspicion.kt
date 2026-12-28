package com.alexisgordr.icdetector.core

import com.alexisgordr.icdetector.models.HeuristicReport
import com.alexisgordr.icdetector.models.HeuristicStatus

/**
 * 3.2.0 (#54) — A suspicion that rests ONLY on where the phone thinks it is.
 *
 * H11 (a known cell far from where it was learned) and H16 (a handover between zones that do not
 * overlap) compare the current GPS position with history. When they are the only rules that failed,
 * the whole suspicion is one position reading. The three-reading confirmation counted modem
 * readings, not positions: the same fix, read again in three cycles ten seconds apart, confirmed an
 * alarm by itself. For such a suspicion [TemporalConfidence] now advances only on a NEW fix.
 *
 * Any other failed evidence rule makes the suspicion more than a position, and the confirmation
 * counts as it always did.
 */
object PositionBoundSuspicion {
    /** Rules whose failure depends on the current position. */
    val POSITION_RULES: Set<HeuristicCatalog> = setOf(HeuristicCatalog.MOBILE_CELL_ID, HeuristicCatalog.TRANSITION_COHERENCE)

    fun isPositionBound(report: HeuristicReport): Boolean {
        val failed = failedEvidenceRules(report)
        return failed.isNotEmpty() && POSITION_RULES.containsAll(failed)
    }

    /** Failed rules that count as evidence (data-quality and unavailable rules do not). */
    fun failedEvidenceRules(report: HeuristicReport): Set<HeuristicCatalog> =
        HeuristicCatalog.values().filterTo(LinkedHashSet()) { it.isEvidence && it.status(report) == HeuristicStatus.FAILED }
}
