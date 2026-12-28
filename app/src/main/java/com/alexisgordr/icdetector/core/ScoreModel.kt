package com.alexisgordr.icdetector.core

import com.alexisgordr.icdetector.core.BayesianScorer.Group

/**
 * 3.2.0 (#44) — One decision model: how the failed rules become the security score.
 *
 * Until 3.1.8 the score subtracted the penalty of every failed rule, each on its own, while the
 * anomaly confidence (BayesianScorer) already knew that several rules describe ONE fact and counted
 * only the strongest of each group. The two numbers disagreed, and the one that decides the alarm
 * was the naive one: a strong cell whose neighbours look dead failed H2 and H7 for the same reason,
 * lost 45 points and alarmed. A festival antenna does that.
 *
 * Now the score uses the same groups, declared once per rule in [HeuristicCatalog.scorerGroup]:
 *  - RF_DOMINANCE (H1, H2, H6, H7, H13, H14), MOBILITY (H10, H11, H15, H16) and WEAK_IDENTITY
 *    (H4, H5): inside a group only the LARGEST penalty counts.
 *  - INDEPENDENT (H3): adds on its own.
 *  - NOT_SCORED (H8, H9, H12, H17): never subtracts.
 *
 * And no group can cross the threshold alone ([MAX_GROUP_PENALTY]): the largest penalty of any rule
 * is 30, which leaves the score at 70, and "suspicious" starts below 70. An alarm by score needs
 * two different kinds of evidence. H11 could reach 65 on its own (distance plus RF mismatch); it is
 * capped at [H11_MAX_PENALTY]. The two field alarms of #54 were H11 alone, from one bogus GPS fix.
 *
 * What does NOT change: which rules fail and why, the reasons stored in the row, the threshold, the
 * anomaly confidence, and the two other ways a reading becomes suspicious, both of which already
 * required two kinds of evidence: an established cell whose RF identity changed together with H11
 * or H16 (LocalCellTrustEngine), and a multi-signal episode (ThreatEpisodeTracker).
 *
 * Pure, no Android.
 */
object ScoreModel {
    /** The most one group, or H3, can subtract: the score stays at the threshold, not below it. */
    const val MAX_GROUP_PENALTY = 100 - ScoreThreshold.SUSPICIOUS_BELOW

    /** H11: distance (10 to 40) plus RF mismatch (25) used to reach 65. Alone it must not alarm. */
    const val H11_MAX_PENALTY = MAX_GROUP_PENALTY

    /** Points subtracted for [penalties] (rule -> penalty of that rule in this reading). */
    fun totalPenalty(penalties: Map<HeuristicCatalog, Int>): Int {
        var independent = 0
        val byGroup = HashMap<Group, Int>()
        for ((rule, penalty) in penalties) {
            require(penalty >= 0) { "negative penalty for ${rule.id}" }
            if (penalty == 0) continue
            when (rule.scorerGroup) {
                Group.NOT_SCORED -> throw IllegalArgumentException("${rule.id} is not scored and cannot subtract")
                Group.INDEPENDENT -> independent += penalty
                else -> byGroup[rule.scorerGroup] = maxOf(byGroup[rule.scorerGroup] ?: 0, penalty)
            }
        }
        return independent + byGroup.values.sum()
    }

    fun score(penalties: Map<HeuristicCatalog, Int>): Int = (100 - totalPenalty(penalties)).coerceIn(0, 100)

    /**
     * Did two or more rules of one group fail in [report]? Then the score subtracted less than the
     * list of failed rules suggests, and the screen says why (string `score_group_note`).
     */
    fun hasSharedEvidence(report: com.alexisgordr.icdetector.models.HeuristicReport): Boolean =
        HeuristicCatalog.entries
            .filter { it.maxPenalty > 0 && it.scorerGroup != Group.INDEPENDENT && it.status(report) == com.alexisgordr.icdetector.models.HeuristicStatus.FAILED }
            .groupBy { it.scorerGroup }
            .any { it.value.size >= 2 }

    /**
     * The rule whose penalty counts in each group, for the explanation on screen: of the failed
     * rules of a group, the one with the largest penalty (the first in catalog order on a tie).
     */
    fun counted(penalties: Map<HeuristicCatalog, Int>): Set<HeuristicCatalog> {
        val scored = penalties.filter { it.value > 0 && it.key.scorerGroup != Group.NOT_SCORED }
        val independent = scored.keys.filter { it.scorerGroup == Group.INDEPENDENT }
        val perGroup = scored.keys.filter { it.scorerGroup != Group.INDEPENDENT }.groupBy { it.scorerGroup }
            .map { (_, rules) -> rules.sortedBy { it.ordinal }.maxByOrNull { scored.getValue(it) }!! }
        return (independent + perGroup).toSet()
    }
}
