package com.alexisgordr.icdetector.core

import com.alexisgordr.icdetector.models.CellData
import com.alexisgordr.icdetector.models.HeuristicStatus
import com.alexisgordr.icdetector.models.LocalCellTrust
import com.alexisgordr.icdetector.models.LocalCellTrustEvidence
import com.alexisgordr.icdetector.models.LocalCellTrustState
import com.alexisgordr.icdetector.models.LOCAL_TRUST_RECONFIGURATION_REASON
import com.alexisgordr.icdetector.models.RadioTech

/**
 * Builds a slow, revocable local confidence profile with a deliberate 98% epistemic ceiling.
 *
 * Once a cell is eligible, any contradiction (PCI/ARFCN not learned, H11 or H16 failed) marks it
 * CHANGED and freezes it out of learning. It becomes an alarm candidate only with an RF change
 * (PCI or ARFCN) PLUS a failed H11 (geography) or H16 (handover). That is two different signals,
 * not two independent ones: they can share data and causes. H11 also reads the cell's PCI/ARFCN
 * history, H11 and H16 read the same GPS fix and stored positions, and a legitimate re-planning or
 * a wrong GPS fix can produce both. The candidate is then only marked suspicious here; it still
 * passes through the episode tracker and [TemporalConfidence] before any alert.
 */
object LocalCellTrustEngine {
    const val MAX_CONFIDENCE = 98
    const val REQUIRED_DAYS = 14
    const val REQUIRED_CLEAN_OBSERVATIONS = 20
    private fun acceptedReconfiguration(pci: Int?, arfcn: Int?, evidence: LocalCellTrustEvidence): Boolean {
        val candidate = evidence.reconfigurationCandidate ?: return false
        if (pci == null || arfcn == null) return false
        return pci == candidate.pci && arfcn == candidate.arfcn &&
            candidate.distinctDays >= REQUIRED_DAYS &&
            candidate.cappedObservations >= REQUIRED_CLEAN_OBSERVATIONS &&
            candidate.locatedObservations >= 8 && candidate.ageHours >= 13L * 24L &&
            evidence.trustedTransitions >= 3 && !candidate.oldPairSeenRecently
    }

    fun apply(cell: CellData, evidence: LocalCellTrustEvidence, stableSite: StableSiteDecision = StableSiteDecision()): CellData {
        // 3.0 — Without a readable Cell ID nobody knows which cell this reading is. The service
        // only refreshes its cached evidence for a readable one, so here it would be the previous
        // cell's: a mature profile could then accuse another cell of a PCI/ARFCN change. Such a
        // reading is judged with no local evidence at all.
        val usable = if (ServingIdentityChange.hasReadableCellId(ServingIdentityChange.of(cell))) {
            evidence
        } else LocalCellTrustEvidence()
        return evaluate(cell, usable, stableSite)
    }

    private fun evaluate(cell: CellData, evidence: LocalCellTrustEvidence, stableSite: StableSiteDecision): CellData {
        val confidence = confidence(cell, evidence)
        val rfIdentityReady = when (cell.radioTech) {
            RadioTech.LTE -> evidence.knownPcisByArfcn.isNotEmpty()
            RadioTech.NR -> evidence.knownPcisByArfcn.isNotEmpty()
            RadioTech.GSM -> evidence.knownPcis.isNotEmpty() || evidence.knownArfcns.isNotEmpty()
            RadioTech.UMTS -> evidence.knownPcis.isNotEmpty() || evidence.knownArfcns.isNotEmpty()
            RadioTech.UNKNOWN -> false
        }
        val eligible = evidence.distinctDays >= REQUIRED_DAYS &&
            evidence.cappedCleanObservations >= REQUIRED_CLEAN_OBSERVATIONS &&
            evidence.locatedObservations >= 8 && evidence.rfObservations >= 10 &&
            evidence.trustedTransitions >= 3 && rfIdentityReady

        // 3.0 — The current PCI/ARFCN are validated per technology exactly like the learned
        // references (RadioChannels) before any lookup or comparison: an absent value, a sentinel
        // (Int.MAX_VALUE) or an out-of-range value is "unknown", never an RF contradiction by
        // itself. CellData keeps the original values, so H8 still sees and fails them.
        val pci = RadioChannels.physicalIdOrNull(cell.radioTech, cell.pci)
        val arfcn = RadioChannels.channelOrNull(cell.radioTech, cell.arfcn)
        val contradictions = linkedSetOf<String>()
        // 3.2.0 (#51) — With the reading not settled (RfSettleGate) its PCI and channel may be those
        // of the previous cell: they are not compared with what was learned. Each such reading used
        // to flip an established cell to CHANGED and open a forensic observation case. GEOMETRY and
        // HANDOVER do not depend on the RF of the reading and are still checked.
        val rfSettled = cell.heuristicReport.rfUnsettledCode == null
        if (eligible) {
            if (!rfSettled) {
                // No RF comparison for this reading.
            } else if (cell.radioTech == RadioTech.LTE || cell.radioTech == RadioTech.NR) {
                val accepted = acceptedReconfiguration(pci, arfcn, evidence)
                val carrierPcis = arfcn?.let(evidence.knownPcisByArfcn::get)
                if (!accepted && arfcn != null && carrierPcis == null) contradictions += "ARFCN"
                if (!accepted && pci != null && carrierPcis != null && pci !in carrierPcis) {
                    contradictions += "PCI"
                }
                // 3.1.0 (#38) — Sin ARFCN válido no se sabe la portadora, pero un PCI válido sí se
                // puede comparar con todos los aprendidos de la celda. Antes no se comparaba nada: una
                // lectura sin canal ocultaba un PCI nuevo.
                if (pci != null && arfcn == null) {
                    val anyCarrier = evidence.knownPcis + evidence.knownPcisByArfcn.values.flatten()
                    if (anyCarrier.isNotEmpty() && pci !in anyCarrier) contradictions += "PCI"
                }
            } else {
                if (pci != null && evidence.knownPcis.isNotEmpty() && pci !in evidence.knownPcis) {
                    contradictions += "PCI"
                }
                if (arfcn != null && evidence.knownArfcns.isNotEmpty() && arfcn !in evidence.knownArfcns) {
                    contradictions += "ARFCN"
                }
            }
            if (cell.heuristicReport.mobileCellId == HeuristicStatus.FAILED) contradictions += "GEOMETRY"
            if (cell.heuristicReport.transitionCoherence == HeuristicStatus.FAILED) contradictions += "HANDOVER"
        }

        val rfChanged = "PCI" in contradictions || "ARFCN" in contradictions
        // A second, different signal (H11 or H16), not an independent one: see the class comment.
        val positionOrHandoverContradiction = "GEOMETRY" in contradictions || "HANDOVER" in contradictions
        val alarmCandidate = eligible && rfChanged && positionOrHandoverContradiction
        // Solo reglas de evidencia: un H8 fallado (calidad de dato) no pone la celda en cuarentena.
        val hasFailures = cell.heuristicReport.failedCount > 0
        val state = when {
            contradictions.isNotEmpty() -> LocalCellTrustState.CHANGED
            hasFailures -> LocalCellTrustState.QUARANTINED
            stableSite.enforced -> LocalCellTrustState.SITE_UNVERIFIED
            eligible -> LocalCellTrustState.ESTABLISHED
            evidence.cleanObservations == 0 -> LocalCellTrustState.NEW
            else -> LocalCellTrustState.LEARNING
        }
        val trust = LocalCellTrust(
            state = state,
            confidencePercent = confidence,
            distinctDays = evidence.distinctDays,
            ageHours = evidence.ageHours,
            cleanObservations = evidence.cappedCleanObservations,
            requiredDays = REQUIRED_DAYS,
            requiredObservations = REQUIRED_CLEAN_OBSERVATIONS,
            contradictions = contradictions,
            alarmCandidate = alarmCandidate
        )
        val reason = "$LOCAL_TRUST_RECONFIGURATION_REASON (${contradictions.joinToString("+")})"
        if (!alarmCandidate) return cell.copy(
            localCellTrust = trust,
            // TemporalConfidence marks this as sub-threshold before persistence. Keeping a reason
            // is what freezes CHANGED observations out of every trusted-learning query.
            // 3.0 — Added to the reasons other rules already wrote, never replacing them (it used
            // to overwrite them). Only a row whose SOLE reason is this marker matches
            // LOCAL_TRUST_RECONFIGURATION_HISTORY_LIKE; see CellDbHelper's reconfiguration candidate.
            suspiciousReason = when {
                contradictions.isNotEmpty() -> com.alexisgordr.icdetector.models.StoredReasons.append(cell.suspiciousReason, reason)
                // 3.0 — Also added, never replacing: it used to overwrite the reasons of other rules
                // (a power jump with an unverified site was stored with the site marker only).
                stableSite.enforced -> com.alexisgordr.icdetector.models.StoredReasons.append(
                    cell.suspiciousReason,
                    "${com.alexisgordr.icdetector.models.SITE_UNVERIFIED_PREFIX} ${stableSite.reason}"
                )
                else -> cell.suspiciousReason
            },
            stableSiteDecision = stableSite
        )

        return cell.copy(
            localCellTrust = trust,
            isSuspicious = true,
            securityScore = minOf(cell.securityScore, 69),
            suspiciousReason = com.alexisgordr.icdetector.models.StoredReasons.append(cell.suspiciousReason, reason),
            stableSiteDecision = stableSite
        )
    }

    fun confidence(cell: CellData, e: LocalCellTrustEvidence): Int {
        fun portion(value: Double, target: Double, weight: Int) =
            (value / target).coerceIn(0.0, 1.0) * weight
        val days = portion(e.distinctDays.toDouble(), REQUIRED_DAYS.toDouble(), 25)
        val samples = portion(e.cappedCleanObservations.toDouble(), 30.0, 20)
        val age = portion(e.ageHours.toDouble(), 14.0 * 24.0, 10)
        val location = portion(e.locatedObservations.toDouble(), 12.0, 15)
        val rf = if (e.rfObservations <= 0) 0.0 else {
            val identities = if (e.knownPcisByArfcn.isNotEmpty() ||
                (e.knownPcis.isNotEmpty() && e.knownArfcns.isNotEmpty())) 1.0 else 0.5
            portion(e.rfObservations.toDouble(), 20.0, 18) * identities
        }
        val topology = portion(e.trustedTransitions.toDouble(), 8.0, 10)
        return (days + samples + age + location + rf + topology)
            .toInt().coerceIn(0, MAX_CONFIDENCE)
    }
}
