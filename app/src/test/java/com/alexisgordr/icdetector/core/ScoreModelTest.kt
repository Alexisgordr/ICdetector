package com.alexisgordr.icdetector.core

import com.alexisgordr.icdetector.core.BayesianScorer.Group
import com.alexisgordr.icdetector.core.HeuristicCatalog.*
import com.alexisgordr.icdetector.core.ScenarioHarness.Companion.lte
import com.alexisgordr.icdetector.core.ScenarioHarness.Companion.lteNeighbour
import com.alexisgordr.icdetector.models.CellRfStability
import com.alexisgordr.icdetector.models.HeuristicReport
import com.alexisgordr.icdetector.models.HeuristicStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 3.2.0 (#44) — One decision model: the score counts one penalty per evidence group, the same
 * groups the anomaly confidence uses, and no group can cross the threshold alone.
 */
class ScoreModelTest {
    private fun score(vararg p: Pair<HeuristicCatalog, Int>) = ScoreModel.score(mapOf(*p))

    @Test fun `no failed rule is 100, one rule subtracts its penalty`() {
        assertEquals(100, ScoreModel.score(emptyMap()))
        assertEquals(80, score(POWER_JUMP to 20))
        assertEquals(70, score(MCC_CONSISTENCY to 30))
        assertEquals(100, score(POWER_JUMP to 0))
    }

    @Test fun `two rules of one group count once - the larger`() {
        assertEquals("H2 + H7, the festival antenna", 75, score(POWER_JUMP to 20, GHOST_NEIGHBORS to 25))
        assertEquals("H1 + H13", 82, score(ISOLATED_CELL to 15, SIGNAL_BASELINE to 18))
        assertEquals("H2 + H6", 80, score(POWER_JUMP to 20, TA_DISTANCE to 15))
        assertEquals("the whole RF-dominance group", 75,
            score(ISOLATED_CELL to 15, POWER_JUMP to 20, TA_DISTANCE to 15, GHOST_NEIGHBORS to 25, SIGNAL_BASELINE to 25, BAND_DOWNGRADE to 25))
        assertEquals("the whole mobility group", 70, score(PING_PONG to 25, MOBILE_CELL_ID to 30, RF_STABILITY to 30, TRANSITION_COHERENCE to 15))
        assertEquals(80, score(MNC_COUNT to 15, TAC_DEVIATION to 20))
    }

    @Test fun `different groups add, and H3 adds on its own`() {
        assertEquals(50, score(GHOST_NEIGHBORS to 25, PING_PONG to 25))
        assertEquals(45, score(POWER_JUMP to 20, GHOST_NEIGHBORS to 25, MCC_CONSISTENCY to 30))
        assertEquals(55, score(POWER_JUMP to 20, TAC_DEVIATION to 20, TA_DISTANCE to 15, GHOST_NEIGHBORS to 25))
        assertEquals("three groups at their maximum", 100 - 25 - 30 - 20, score(GHOST_NEIGHBORS to 25, RF_STABILITY to 30, TAC_DEVIATION to 20))
        assertEquals("everything at once: 105 points, never below 0", 0,
            score(GHOST_NEIGHBORS to 25, RF_STABILITY to 30, TAC_DEVIATION to 20, MCC_CONSISTENCY to 30))
        assertEquals(105, ScoreModel.totalPenalty(mapOf(GHOST_NEIGHBORS to 25, RF_STABILITY to 30, TAC_DEVIATION to 20, MCC_CONSISTENCY to 30)))
    }

    @Test fun `a rule that is not scored cannot subtract, and a penalty is never negative`() {
        assertEquals(100, score(ARFCN_SANITY to 0, CELL_CHURN to 0))
        listOf(ARFCN_SANITY, HARDWARE_CIPHERING, LATENCY_CORRELATION, CELL_CHURN).forEach { rule ->
            assertThrows(rule.id, IllegalArgumentException::class.java) { score(rule to 10) }
        }
        assertThrows(IllegalArgumentException::class.java) { score(POWER_JUMP to -5) }
    }

    @Test fun `which rule counts in each group`() {
        assertEquals(setOf(GHOST_NEIGHBORS), ScoreModel.counted(mapOf(POWER_JUMP to 20, GHOST_NEIGHBORS to 25)))
        assertEquals("on a tie, the first of the catalog", setOf(GHOST_NEIGHBORS), ScoreModel.counted(mapOf(BAND_DOWNGRADE to 25, GHOST_NEIGHBORS to 25)))
        assertEquals(setOf(GHOST_NEIGHBORS, MCC_CONSISTENCY, PING_PONG),
            ScoreModel.counted(mapOf(POWER_JUMP to 20, GHOST_NEIGHBORS to 25, MCC_CONSISTENCY to 30, PING_PONG to 25, TRANSITION_COHERENCE to 15)))
        assertEquals(emptySet<HeuristicCatalog>(), ScoreModel.counted(mapOf(POWER_JUMP to 0)))
    }

    // ------------------------------------------------------------------ the invariant

    @Test fun `no rule, and so no group, can cross the threshold alone`() {
        assertEquals(30, ScoreModel.MAX_GROUP_PENALTY)
        HeuristicCatalog.entries.forEach { rule ->
            assertTrue("${rule.id} can subtract ${rule.maxPenalty}", rule.maxPenalty <= ScoreModel.MAX_GROUP_PENALTY)
            assertEquals("${rule.id}: scored rules subtract, the others do not", rule.scorerGroup != Group.NOT_SCORED, rule.maxPenalty > 0)
        }
        // Every group at its worst, alone: never below the threshold.
        Group.entries.filter { it != Group.NOT_SCORED }.forEach { group ->
            val worst = HeuristicCatalog.entries.filter { it.scorerGroup == group }.associateWith { it.maxPenalty }
            val alone = if (group == Group.INDEPENDENT) worst.entries.maxOf { ScoreModel.score(mapOf(it.key to it.value)).let { s -> 100 - s } }.let { 100 - it } else ScoreModel.score(worst)
            assertFalse("$group alone gives $alone", ScoreThreshold.isBelow(alone))
        }
        // And two groups do cross: the least that alarms is 25 + 15 (score 60).
        assertTrue(ScoreThreshold.isBelow(score(GHOST_NEIGHBORS to 25, TRANSITION_COHERENCE to 15)))
        assertFalse("H1 + H16, the two smallest", ScoreThreshold.isBelow(score(ISOLATED_CELL to 15, TRANSITION_COHERENCE to 15)))
    }

    private val main = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }
    private fun src(path: String) = main.resolve("com/alexisgordr/icdetector/$path").readText()

    @Test fun `the analyzer subtracts only through the model, never more than the declared maximum`() {
        val analyzer = src("core/ThreatAnalyzer.kt")
        assertFalse("no rule subtracts on its own any more", analyzer.contains("score -= "))
        assertTrue(analyzer.contains("penalties[rule] = maxOf(penalties[rule] ?: 0, points.coerceIn(0, rule.maxPenalty))"))
        assertTrue(analyzer.contains("val finalScore = ScoreModel.score(penalties)"))
        assertTrue(analyzer.contains("val isSuspicious = ScoreThreshold.isBelow(finalScore)"))
        // Literal penalties of the analyzer against the catalog: the largest literal of a rule is its maximum.
        val literal = Regex("penalize\\(HeuristicCatalog\\.(\\w+), (\\d+)\\)").findAll(analyzer)
            .groupBy({ HeuristicCatalog.valueOf(it.groupValues[1]) }, { it.groupValues[2].toInt() })
        literal.forEach { (rule, values) ->
            if (rule != SIGNAL_BASELINE) assertEquals(rule.id, rule.maxPenalty, values.max())
        }
        assertEquals("H13: 12, 18 or 25 by excess, 15 for the RF fingerprint", 25, SIGNAL_BASELINE.maxPenalty)
        assertTrue(analyzer.contains("excessDb >= 30 -> 25"))
        assertEquals(BandDowngradeRule.PENALTY, BAND_DOWNGRADE.maxPenalty)
        // Every scored rule is penalised somewhere in the analyzer, and only scored rules are.
        val penalised = Regex("penalize\\(HeuristicCatalog\\.(\\w+),").findAll(analyzer).map { HeuristicCatalog.valueOf(it.groupValues[1]) }.toSet()
        assertEquals(HeuristicCatalog.entries.filter { it.maxPenalty > 0 }.toSet(), penalised)
    }

    /**
     * H11 could subtract 10 to 40 for the distance plus 25 for an RF mismatch: up to 65, alone below
     * the threshold. The two field alarms of #54 were exactly that, from one bogus GPS fix. (The JVM
     * cannot create a Location, so the rule itself is not run here: the cap is in the one place every
     * penalty goes through.)
     */
    @Test fun `H11 is capped at 30 - alone it leaves the score on the threshold`() {
        assertEquals(30, MOBILE_CELL_ID.maxPenalty)
        assertEquals(ScoreModel.H11_MAX_PENALTY, MOBILE_CELL_ID.maxPenalty)
        assertTrue(src("core/ThreatAnalyzer.kt").contains("penalize(HeuristicCatalog.MOBILE_CELL_ID, hMobilePenalty)"))
        assertTrue("the rule still computes its severity up to 65", src("core/ThreatAnalyzer.kt").contains("severity += 25"))
        assertFalse(ScoreThreshold.isBelow(score(MOBILE_CELL_ID to 65.coerceAtMost(MOBILE_CELL_ID.maxPenalty))))
        assertTrue("with RF dominance it still alarms", ScoreThreshold.isBelow(score(MOBILE_CELL_ID to 30, POWER_JUMP to 20)))
    }

    // ------------------------------------------------------------------ through the analyzer

    private val dead = listOf(lteNeighbour(-112), lteNeighbour(-115, pci = 301))

    @Test fun `through the analyzer - one fact does not alarm, two kinds of evidence do`() {
        val dominant = ThreatAnalyzer.analyzeThreats(lte(dbm = -60), dead, emptyList(), null)
        assertEquals(setOf("H2", "H7"), ScenarioHarness.failedRuleIds(dominant))
        assertEquals(75, dominant.securityScore)
        assertFalse(dominant.isSuspicious)
        assertTrue("both reasons are still in the reading", dominant.suspiciousReason.orEmpty().let { it.contains("Salto potencia") && it.contains("Vecinos fantasma") })
        assertTrue(ScoreModel.hasSharedEvidence(dominant.heuristicReport))

        // The same dominant cell with an alternating PCI (H15, mobility group): 25 + 30.
        val alternating = CellRfStability(totalObservations = 15, distinctPci = listOf(179 to 12, 300 to 3), distinctArfcn = listOf(1301 to 15),
            recentDistinctPci = listOf(179 to 6, 300 to 3), recentDistinctArfcn = listOf(1301 to 9),
            pciByArfcn = mapOf(1301 to listOf(179 to 12, 300 to 3)), recentPciByArfcn = mapOf(1301 to listOf(179 to 6, 300 to 3)),
            recentPciEpisodesByArfcn = mapOf(1301 to listOf(179 to 3, 300 to 2)))
        val clone = ThreatAnalyzer.analyzeThreats(lte(dbm = -60), dead, emptyList(), null, rfStability = alternating)
        assertEquals(setOf("H15", "H2", "H7"), ScenarioHarness.failedRuleIds(clone))
        assertEquals(45, clone.securityScore)
        assertTrue(clone.isSuspicious)
    }

    @Test fun `the anomaly confidence does not change - it already counted one per group`() {
        val dominant = ThreatAnalyzer.analyzeThreats(lte(dbm = -60), dead, emptyList(), null)
        fun confidence(vararg keys: String) = BayesianScorer.calculate(keys.toList(), dominant.verified.name, neighborCount = dead.size, trustScore = -1)
        assertEquals(confidence("powerJump", "ghostCells"), dominant.anomalyConfidence, 0.0001f)
        assertEquals("the stronger of the two, not both", maxOf(confidence("powerJump"), confidence("ghostCells")), dominant.anomalyConfidence, 0.0001f)
        assertTrue("and far below the 5 % an episode needs", dominant.anomalyConfidence < 5f)
    }

    @Test fun `the note on screen appears only when a group has two failed rules`() {
        fun report(vararg failed: HeuristicCatalog) = failed.fold(HeuristicReport()) { r, rule ->
            when (rule) {
                POWER_JUMP -> r.copy(powerJump = HeuristicStatus.FAILED)
                GHOST_NEIGHBORS -> r.copy(ghostNeighbors = HeuristicStatus.FAILED)
                MCC_CONSISTENCY -> r.copy(mccConsistency = HeuristicStatus.FAILED)
                PING_PONG -> r.copy(pingPong = HeuristicStatus.FAILED)
                ARFCN_SANITY -> r.copy(arfcnSanity = HeuristicStatus.FAILED)
                else -> error("not used here")
            }
        }
        assertFalse(ScoreModel.hasSharedEvidence(HeuristicReport()))
        assertFalse(ScoreModel.hasSharedEvidence(report(POWER_JUMP)))
        assertTrue(ScoreModel.hasSharedEvidence(report(POWER_JUMP, GHOST_NEIGHBORS)))
        assertFalse("two groups, one rule each", ScoreModel.hasSharedEvidence(report(POWER_JUMP, PING_PONG, MCC_CONSISTENCY)))
        assertFalse("a data-quality notice is not evidence", ScoreModel.hasSharedEvidence(report(POWER_JUMP, ARFCN_SANITY)))
        val screen = src("ui/MainScreen.kt")
        assertTrue(screen.contains("if (com.alexisgordr.icdetector.core.ScoreModel.hasSharedEvidence(active.heuristicReport)) {"))
        assertTrue(screen.contains("stringResource(R.string.score_group_note)"))
        listOf("values/strings.xml", "values-es/strings.xml").forEach { f ->
            val res = listOf(File("src/main/res/$f"), File("app/src/main/res/$f")).first { it.exists() }.readText()
            assertEquals(f, 1, Regex("<string name=\"score_group_note\">").findAll(res).count())
        }
    }
}
