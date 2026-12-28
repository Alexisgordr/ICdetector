package com.alexisgordr.icdetector.core

import com.alexisgordr.icdetector.models.CellData
import com.alexisgordr.icdetector.models.RadioTech

/**
 * 3.2.0 (#56) — H14 (forced band downgrade) as a pure rule that says WHY it decided.
 *
 * The conditions are the ones that lived inline in ThreatAnalyzer (LTE block and the 5G SA copy),
 * moved here unchanged: this is a refactor, not a dataset cut. What is new is [Outcome]: before,
 * a PASSED H14 gave no reason, so a bench scenario that expected a failure could not tell
 * "coverage fallback by design" from "same base station" from "the rule never saw a downgrade".
 *
 * The attack model: a NEARBY transmitter drags the phone from a high urban band to a long-range
 * sub-GHz band while offering a signal at least as good as the one it had. Every exemption below
 * is a condition that attack cannot meet, or a routine handover that looks like it:
 *
 *  - PREVIOUS_WEAK       the phone was already losing the high band (previous < -90 dBm).
 *  - NEW_WEAK            the new cell is weak in absolute terms (< -95 dBm): nobody is dragging.
 *  - COVERAGE_FALLBACK   the new cell is weaker than the previous one: the usual drop to the
 *                        coverage layer when leaving an urban micro cell.
 *  - DEGRADING           the signal had been falling step by step (garage, basement, lift).
 *  - SAME_SITE           LTE only (#10): the same eNodeB moved the phone to another of its own
 *                        carriers. NR has no such exemption: the gNB ID has variable length and
 *                        cannot be read from the NCI.
 */
internal object BandDowngradeRule {

    enum class Outcome {
        /** No usable band context (other technology, missing channel, no previous band or power). */
        NOT_EVALUATED,
        /** Evaluated, and the step is not high band -> low band. */
        NOT_A_DOWNGRADE,
        PREVIOUS_WEAK,
        NEW_WEAK,
        COVERAGE_FALLBACK,
        DEGRADING,
        SAME_SITE,
        FAILED;

        val evaluated: Boolean get() = this != NOT_EVALUATED
        val failed: Boolean get() = this == FAILED
    }

    data class Result(val outcome: Outcome, val failReason: String? = null)

    const val PENALTY = 25
    /** Start of the stored reason. Readers of old and new rows (and tools/check_export.py) match on it. */
    const val REASON_PREFIX = "Downgrade de banda forzado"
    private const val PREVIOUS_STRONG_DBM = -90
    private const val NEW_STRONG_DBM = -95

    /**
     * Rule for the technology of [active]. A change between LTE and NR is not evaluated: the
     * previous context of the other technology is simply absent ([previousBand] is LTE only,
     * [previousNrArfcn] NR only).
     */
    fun evaluate(
        active: CellData,
        previousBand: Int?,
        previousDbm: Int?,
        previousBandSite: String?,
        previousNrArfcn: Int?,
        recentRegisteredDbm: List<Int>
    ): Result = when (active.radioTech) {
        RadioTech.LTE -> evaluateLte(active, previousBand, previousDbm, previousBandSite, recentRegisteredDbm)
        RadioTech.NR -> evaluateNr(active, previousNrArfcn, previousDbm, recentRegisteredDbm)
        else -> Result(Outcome.NOT_EVALUATED)
    }

    fun evaluateLte(
        active: CellData,
        previousBand: Int?,
        previousDbm: Int?,
        previousBandSite: String?,
        recentRegisteredDbm: List<Int>
    ): Result {
        if (active.radioTech != RadioTech.LTE) return Result(Outcome.NOT_EVALUATED)
        val curBand = active.band ?: active.arfcn?.let { BandPlan.earfcnToBandLte(it) }
        if (curBand == null || previousBand == null || previousDbm == null) return Result(Outcome.NOT_EVALUATED)
        if (!(BandPlan.isHighBand(previousBand) && BandPlan.isLowBand(curBand))) return Result(Outcome.NOT_A_DOWNGRADE)
        val sameSite = previousBandSite != null && previousBandSite == LteSite.key(active)
        val exemption = exemption(active.dbm, previousDbm, recentRegisteredDbm, sameSite)
        if (exemption != null) return Result(exemption)
        val from = BandPlan.approxFreqMhz(previousBand) ?: 0
        val to = BandPlan.approxFreqMhz(curBand) ?: 0
        return Result(Outcome.FAILED, "$REASON_PREFIX (${from}MHz→${to}MHz, B$previousBand→B$curBand)")
    }

    fun evaluateNr(
        active: CellData,
        previousNrArfcn: Int?,
        previousDbm: Int?,
        recentRegisteredDbm: List<Int>
    ): Result {
        if (active.radioTech != RadioTech.NR) return Result(Outcome.NOT_EVALUATED)
        val curMhz = NrFrequency.dlMhz(active.arfcn)
        val prevMhz = NrFrequency.dlMhz(previousNrArfcn)
        if (curMhz == null || prevMhz == null || previousDbm == null) return Result(Outcome.NOT_EVALUATED)
        if (!(NrFrequency.isHigh(previousNrArfcn) && NrFrequency.isLow(active.arfcn))) return Result(Outcome.NOT_A_DOWNGRADE)
        val exemption = exemption(active.dbm, previousDbm, recentRegisteredDbm, sameSite = false)
        if (exemption != null) return Result(exemption)
        return Result(Outcome.FAILED, "$REASON_PREFIX (5G ${prevMhz.toInt()}MHz→${curMhz.toInt()}MHz)")
    }

    /**
     * First exemption that applies, or null when none does (the rule fails). The order only decides
     * which reason is reported when several hold; the pass/fail result does not depend on it.
     */
    private fun exemption(newDbm: Int, previousDbm: Int, recentRegisteredDbm: List<Int>, sameSite: Boolean): Outcome? = when {
        previousDbm < PREVIOUS_STRONG_DBM -> Outcome.PREVIOUS_WEAK
        newDbm < NEW_STRONG_DBM -> Outcome.NEW_WEAK
        newDbm < previousDbm -> Outcome.COVERAGE_FALLBACK
        isSignalDegrading(recentRegisteredDbm) -> Outcome.DEGRADING
        sameSite -> Outcome.SAME_SITE
        else -> null
    }

    /**
     * Was the signal falling step by step over the last readings? Physical exemption: entering a
     * garage, basement or lift makes a drop to a low band legitimate. With fewer than four readings
     * it returns false (it cannot be claimed that it was degrading).
     */
    fun isSignalDegrading(recent: List<Int>): Boolean {
        if (recent.size < 4) return false
        val window = recent.takeLast(4)
        val firstHalf = window.take(2).average()
        val secondHalf = window.takeLast(2).average()
        val sustainedDrop = (firstHalf - secondHalf) >= 6.0
        val steps = window.zipWithNext().count { (a, b) -> b < a }
        val mostlyDecreasing = steps >= window.size - 2 && (window.first() - window.last()) >= 6
        return sustainedDrop || mostlyDecreasing
    }
}
