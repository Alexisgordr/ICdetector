package com.alexisgordr.icdetector.core

import com.alexisgordr.icdetector.models.CellData
import com.alexisgordr.icdetector.models.CellReputation
import com.alexisgordr.icdetector.models.CellRfFingerprint
import com.alexisgordr.icdetector.models.CellRfStability
import com.alexisgordr.icdetector.models.HeuristicStatus
import com.alexisgordr.icdetector.models.RadioTech
import com.alexisgordr.icdetector.models.ServiceRegistrationState
import com.alexisgordr.icdetector.models.ServiceStateSnapshot
import com.alexisgordr.icdetector.models.SignalBaseline
import com.alexisgordr.icdetector.models.identityKey

/**
 * 3.2.0 (#56) — Scenario harness that walks a sequence of readings through the same decision chain
 * as the service, in the same order:
 *
 *     CellChangeHistory.observe -> ThreatAnalyzer.analyzeThreats -> ThreatEpisodeTracker.apply
 *         -> PingPongRule.confirmationKey -> TemporalConfidence.apply -> BandContext.next
 *
 * What it adds over the private runner of ScenarioTest:
 *  - the episode tracker is in the chain (one of the three alarm paths was never benched);
 *  - the H14 context (previous band, its base station, previous power, power trend) is DERIVED from
 *    the readings with [BandContext.next], as the service does, instead of typed in per scenario;
 *  - cells are LTE by radio technology ([lte]), so H14 can be evaluated at all: with the default
 *    RadioTech.UNKNOWN the rule is N/A whatever the bands are;
 *  - every step keeps the H14 outcome ([BandDowngradeRule.Outcome]) so a test can pin WHY it passed;
 *  - 3.2.0 (#51) the settle gate is in the chain ([RfSettleGate]): the first reading of a run, of a
 *    new cell or of a new PCI/channel is not judged by H13, H14 and H15 unless the pair is known for
 *    the cell, and it does not become band context. The H14 trend is per cell ([PowerTrend]).
 *
 * Limits, stated so nobody reads more into a green bench than it proves:
 *  - no position: H11 and H16 are not walked (the analyzer takes an Android Location);
 *  - no LocalCellTrustEngine and no storage: baselines and RF history are given per step;
 *  - both clocks advance exactly [cycleMs] per step.
 */
internal class ScenarioHarness(private val cycleMs: Long = CYCLE_MS) {

    data class Step(
        val active: CellData,
        val neighbors: List<CellData> = emptyList(),
        val rfStability: CellRfStability? = null,
        val signalBaseline: SignalBaseline? = null,
        val rfFingerprint: CellRfFingerprint? = null,
        /** Speed that decides H10; null = no speed (H10 abstains when there is a burst). */
        val speedMps: Float? = null,
        val service: ServiceStateSnapshot? = homeService(),
        val reputation: CellReputation? = null,
        val neighbourReporting: NeighbourReportingSanity.Verdict = NeighbourReportingSanity.Verdict.REAL,
        val isolatedCellConfirmed: Boolean = true,
        val wifiActive: Boolean = false,
        /**
         * Service was lost before this reading (coverage gap): the service drops the band context and
         * interrupts the streak and the episode. The reading itself is then analysed normally.
         */
        val afterCoverageGap: Boolean = false,
        /**
         * 3.2.0 (#51) — (channel -> PCIs) this cell already has in its clean history, as local trust
         * evidence gives it. A known pair that is not the previous reading's settles at once
         * (RfSettleGate.knownPairSettles). Empty = a cell with no history.
         */
        val knownPcisByArfcn: Map<Int, Set<Int>> = emptyMap()
    )

    data class StepResult(
        val index: Int,
        /** Straight out of the analyzer, before episodes and confirmation. */
        val analyzed: CellData,
        /** What the service would publish: after the episode tracker and the temporal confirmation. */
        val published: CellData,
        val bandDowngrade: BandDowngradeRule.Outcome,
        val promoted: Boolean,
        /** 3.2.0 (#51) — Why the RF of this reading was not settled, or null. */
        val rfUnsettled: RfSettleGate.SettleCause? = null
    ) {
        val failedRules: Set<String> get() = failedRuleIds(analyzed)
    }

    data class Outcome(val steps: List<StepResult>) {
        val cycles: Int get() = steps.size
        /** Published readings that are a CONFIRMED alarm. */
        val alarms: Int get() = steps.count { it.published.isSuspicious }
        val reasons: List<String> get() = steps.filter { it.published.isSuspicious }.map { it.published.suspiciousReason ?: "sin motivo" }
        val minScore: Int get() = steps.minOf { it.analyzed.securityScore }
        val failedRules: Set<String> get() = steps.flatMapTo(sortedSetOf()) { it.failedRules }
        /** Largest number of rules failed in a single reading. */
        val maxFailedAtOnce: Int get() = steps.maxOf { it.failedRules.size }
        val promotions: Int get() = steps.count { it.promoted }
    }

    fun run(steps: List<Step>): Outcome {
        var elapsedMs = 0L
        val confirmation = TemporalConfidence(elapsedRealtimeMs = { elapsedMs })
        val episodes = ThreatEpisodeTracker(nowMs = { elapsedMs })
        val history = CellChangeHistory(PingPongRule.WINDOW_MS)
        var band: BandContext? = null
        var previousDbm: Int? = null
        val trend = PowerTrend()
        val settle = RfSettleGate()
        val results = ArrayList<StepResult>(steps.size)

        steps.forEachIndexed { i, step ->
            elapsedMs = (i + 1) * cycleMs
            val wallMs = START_MS + i * cycleMs
            if (step.afterCoverageGap) {
                band = null
                previousDbm = null
                trend.clear()
                confirmation.interrupt()
                episodes.interrupt()
            }
            history.observe(ServingIdentityChange.of(step.active), wallMs)
            val changes = history.snapshot()
            // 3.2.0 (#51) — As the service: observed on delivery (after H10), completed with the
            // cell's known pairs before the analysis.
            val observed = settle.observe(
                RfSettleGate.Key(
                    step.active.identityKey,
                    RadioChannels.physicalIdOrNull(step.active.radioTech, step.active.pci),
                    RadioChannels.channelOrNull(step.active.radioTech, step.active.arfcn)
                ), elapsedMs, elapsedMs
            )
            val rfSettle = if (RfSettleGate.knownPairSettles(observed, step.knownPcisByArfcn)) settle.settleByKnownPair(observed) else observed

            val bandOutcome = if (rfSettle.cause != null) BandDowngradeRule.Outcome.NOT_EVALUATED else BandDowngradeRule.evaluate(
                active = step.active,
                previousBand = band?.lteBand,
                previousDbm = previousDbm,
                previousBandSite = band?.site,
                previousNrArfcn = band?.nrArfcn,
                recentRegisteredDbm = trend.beforeChange()
            ).outcome
            val analyzed = ThreatAnalyzer.analyzeThreats(
                active = step.active,
                neighbors = step.neighbors,
                cellChangeHistory = changes,
                currentLocation = null,
                isWifiActive = step.wifiActive,
                signalBaseline = step.signalBaseline,
                previousBand = band?.lteBand,
                previousDbm = previousDbm,
                previousBandSite = band?.site,
                previousNrArfcn = band?.nrArfcn,
                recentRegisteredDbm = trend.beforeChange(),
                rfUnsettled = rfSettle.cause,
                rfStability = step.rfStability,
                reputation = step.reputation,
                rfFingerprint = step.rfFingerprint,
                isolatedCellConfirmed = step.isolatedCellConfirmed,
                pingPongSpeedMps = step.speedMps,
                nowMs = wallMs,
                serviceState = step.service,
                neighbourReporting = step.neighbourReporting
            )
            // The service's token is the modem timestamp of the reading, in ms since boot.
            val token = elapsedMs
            val episode = episodes.apply(analyzed, token, isFreshDelivery = true)
            val key = PingPongRule.confirmationKey(
                episode.cell.identityKey, changes, wallMs,
                pingPongFailed = episode.cell.heuristicReport.pingPong == HeuristicStatus.FAILED
            )
            val published = confirmation.apply(
                episode.cell, token, isFreshDelivery = true,
                heldWithoutEvidence = episode.heldWithoutEvidence, confirmationKey = key
            )
            results += StepResult(i, analyzed, published, bandOutcome, episode.promoted, rfSettle.cause)

            // Same order as the service: the context for the NEXT reading is taken after publishing,
            // and only from a settled reading (an unsettled one may carry the previous cell's band).
            if (rfSettle.cause == null) {
                band = BandContext.next(band, step.active)
                previousDbm = step.active.dbm
                trend.record(step.active.identityKey, step.active.dbm)
            }
        }
        return Outcome(results)
    }

    companion object {
        const val START_MS = 1_700_000_000_000L
        /** One reading every 3 s: three cell changes fit in the 10 s window of H10. */
        const val CYCLE_MS = 3_000L

        /** SIM 214-07 registered on [network], as in the field data. */
        fun homeService(network: String = "21407", roaming: Boolean = false) = ServiceStateSnapshot(
            timestampMs = START_MS, state = ServiceRegistrationState.IN_SERVICE,
            roaming = roaming, operatorNumeric = network, simOperator = "21407"
        )

        /** Ids ("H2", "H14"...) of the rules that FAILED in this analysed reading. */
        fun failedRuleIds(cell: CellData): Set<String> =
            cell.heuristicReport.snapshot().split(";").mapNotNull { entry ->
                val id = entry.substringBefore("=")
                id.takeIf { entry.substringAfter("=").startsWith("FAILED") }
            }.toSortedSet()

        /**
         * LTE serving cell. Cell IDs are real ECIs so [LteSite] can read the eNodeB (ECI shr 8):
         * 79362070 and 79362069 are sectors of eNodeB 310008; 79496980 belongs to eNodeB 310535.
         */
        fun lte(
            cid: String = "79362070",
            dbm: Int = -90,
            arfcn: Int? = 1301,          // B3, 1800 MHz (high band)
            pci: Int? = 179,
            netType: String = "4G LTE",
            ta: Int? = null,
            taUnit: com.alexisgordr.icdetector.models.TimingAdvanceUnit = com.alexisgordr.icdetector.models.TimingAdvanceUnit.UNKNOWN
        ) = CellData(
            isRegistered = true, networkType = netType, cellId = cid, mnc = "07", tac = "31601",
            dbm = dbm, mcc = "214", verified = com.alexisgordr.icdetector.models.VerificationStatus.VERIFIED,
            radioTech = RadioTech.LTE, arfcn = arfcn, pci = pci,
            timingAdvance = ta, timingAdvanceUnit = taUnit
        )

        /** LTE neighbour as modems report it: power, PCI and channel, no identity. */
        fun lteNeighbour(dbm: Int, pci: Int = 300, arfcn: Int = 1301) = CellData(
            isRegistered = false, networkType = "4G LTE", cellId = "N/A", mnc = "N/A", tac = "N/A",
            dbm = dbm, mcc = "N/A", radioTech = RadioTech.LTE, arfcn = arfcn, pci = pci
        )
    }
}
