package com.alexisgordr.icdetector.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 3.2.0 (#55) — Stable-Site: a sibling sector of an eNodeB established at the site does not trigger,
 * and an episode that started without a precise fix can still be armed by a late one.
 */
class StableSiteSiblingsTest {
    // Sectors of eNodeB 310008 (79362070 = 310008 * 256 + 22) and one cell of eNodeB 310535.
    private val home = "214-07-31601-79362070-LTE"
    private val sibling = "214-07-31601-79362069-LTE"
    private val otherSite = "214-07-31601-79496980-LTE"

    // ------------------------------------------------------------------ siblings

    @Test fun `the eNodeB key of an identity`() {
        assertEquals("214-07-31601-310008", StableSiteSiblings.enodeBKey(home))
        assertEquals(StableSiteSiblings.enodeBKey(home), StableSiteSiblings.enodeBKey(sibling))
        assertEquals("214-07-31601-310535", StableSiteSiblings.enodeBKey(otherSite))
        assertNull("not LTE", StableSiteSiblings.enodeBKey("214-07-31601-79362070-NR"))
        assertNull("unreadable Cell ID", StableSiteSiblings.enodeBKey("214-07-31601-N/A-LTE"))
        assertNull("not an ECI", StableSiteSiblings.enodeBKey("214-07-31601-999999999999-LTE"))
        assertNull("unknown operator", StableSiteSiblings.enodeBKey("214-N/A-31601-79362070-LTE"))
        assertNull(StableSiteSiblings.enodeBKey("garbage"))
    }

    @Test fun `the field false positive - a sibling sector seen on four earlier days`() {
        assertTrue(StableSiteSiblings.siblingKnownAtSite(sibling, listOf(home), candidateCleanEarlierDays = 4))
        assertTrue(StableSiteSiblings.siblingKnownAtSite(sibling, listOf(otherSite, home), 3))
    }

    @Test fun `a brand-new Cell ID inside the home eNodeB is not exempt`() {
        // The Cell ID is declared by the transmitter: sharing the eNodeB number proves nothing alone.
        listOf(0, 1, 2).forEach { assertFalse("$it days", StableSiteSiblings.siblingKnownAtSite(sibling, listOf(home), it)) }
        assertEquals(3, StableSiteSiblings.MIN_CANDIDATE_CLEAN_DAYS)
    }

    @Test fun `another eNodeB, tracking area or operator is not a sibling`() {
        assertFalse(StableSiteSiblings.siblingKnownAtSite(otherSite, listOf(home), 30))
        assertFalse(StableSiteSiblings.siblingKnownAtSite("214-07-99999-79362069-LTE", listOf(home), 30))
        assertFalse(StableSiteSiblings.siblingKnownAtSite("214-01-31601-79362069-LTE", listOf(home), 30))
        assertFalse("the candidate is not its own sibling", StableSiteSiblings.siblingKnownAtSite(home, listOf(home), 30))
        assertFalse(StableSiteSiblings.siblingKnownAtSite(sibling, emptyList(), 30))
    }

    private fun evidence(sibling: Boolean, motion: MotionState = MotionState.STATIC_CONFIRMED, currentDays: Int = 0) = StableSiteEvidence(
        "site", StableSiteFeatureState.ACTIVE, 7, 3, 3, currentDays, 0, true, 5, MotionEvidence(motion, 130, 8f, 3f), siblingKnownAtSite = sibling
    )

    @Test fun `the evaluator - new eNodeB while static triggers, a sibling does not and says so`() {
        val trigger = StableSiteEvaluator.evaluate(evidence(sibling = false))
        assertTrue(trigger.wouldTrigger)
        assertEquals("NEW_SERVING_WHILE_STATIC_AT_MATURE_SITE", trigger.reason)
        val exempt = StableSiteEvaluator.evaluate(evidence(sibling = true))
        assertFalse(exempt.wouldTrigger)
        assertFalse(exempt.enforced)
        assertEquals("SIBLING_SECTOR_KNOWN_AT_SITE", exempt.reason)
        assertEquals(StableSiteNovelty.SITE_NOVEL, exempt.novelty)
        // Enforcement, were it ever enabled, follows the trigger.
        assertTrue(StableSiteEvaluator.evaluate(evidence(sibling = false), enforcementEnabled = true).enforced)
        assertFalse(StableSiteEvaluator.evaluate(evidence(sibling = true), enforcementEnabled = true).enforced)
        // The sibling reason is only for what would have triggered.
        assertEquals("INSUFFICIENT_CONTEXT", StableSiteEvaluator.evaluate(evidence(sibling = true, motion = MotionState.UNKNOWN)).reason)
        assertEquals("INSUFFICIENT_CONTEXT", StableSiteEvaluator.evaluate(evidence(sibling = true, currentDays = 5)).reason)
        assertFalse("Stable-Site stays in shadow", STABLE_SITE_ENFORCEMENT_ENABLED)
    }

    @Test fun `a sibling decision never produces a notice`() {
        val decision = StableSiteEvaluator.evaluate(evidence(sibling = true).copy(previousIdentity = home)).copy(episodeId = "ep")
        assertEquals(StableSiteNotices.Action.NONE, StableSiteNotices.decide(decision, enabled = true, pendingEpisodeId = "ep"))
    }

    // ------------------------------------------------------------------ late precise fix

    private val lat = 42.827; private val lon = -1.646
    private val perMetre = 1.0 / 111_320.0
    private fun fix(northM: Double = 0.0, accuracy: Float? = 92f) = ObservedFix(lat + northM * perMetre, lon, accuracy)
    private val noSite = StableSiteDecision(reason = "NO_SERVING_CELL")
    private fun site(state: StableSiteFeatureState = StableSiteFeatureState.ACTIVE) = StableSiteDecision(featureState = state, siteKey = "site")
    private val opened = StableSiteEpisodeObservation("ep", created = true)
    private val open = StableSiteEpisodeObservation("ep", created = false)

    @Test fun `the field case - episode opened with a 92 m fix, precise fix at the same place a minute later`() {
        val late = StableSiteLateStart()
        assertNull("opening never arms by itself", late.onObservation(opened, noSite, fix(), 1_000))
        assertNull("still imprecise", late.onObservation(open, noSite, fix(10.0), 31_000))
        assertEquals("ep", late.onObservation(open, site(), fix(northM = 60.0, accuracy = 20f), 61_000))
        assertNull("armed once", late.onObservation(open, site(), fix(60.0, 20f), 91_000))
    }

    @Test fun `a precise fix somewhere else, or an immature site, does not arm and ends the wait`() {
        val elsewhere = StableSiteLateStart()
        elsewhere.onObservation(opened, noSite, fix(), 0)
        assertNull("400 m away: outside 92 + 20 m", elsewhere.onObservation(open, site(), fix(400.0, 20f), 60_000))
        assertNull("and coming back later does not revive it", elsewhere.onObservation(open, site(), fix(0.0, 20f), 90_000))
        val learning = StableSiteLateStart()
        learning.onObservation(opened, noSite, fix(), 0)
        assertNull(learning.onObservation(open, site(StableSiteFeatureState.LEARNING), fix(0.0, 20f), 60_000))
    }

    @Test fun `five minutes, another episode or the end of the episode forget it`() {
        val slow = StableSiteLateStart()
        slow.onObservation(opened, noSite, fix(), 0)
        assertNull(slow.onObservation(open, site(), fix(0.0, 20f), StableSiteLateStart.WINDOW_MS + 1))
        assertNull(slow.onObservation(open, site(), fix(0.0, 20f), StableSiteLateStart.WINDOW_MS + 2))
        val other = StableSiteLateStart()
        other.onObservation(opened, noSite, fix(), 0)
        assertNull(other.onObservation(StableSiteEpisodeObservation("another", false), site(), fix(0.0, 20f), 30_000))
        assertNull(other.onObservation(open, site(), fix(0.0, 20f), 60_000))
        val closed = StableSiteLateStart()
        closed.onObservation(opened, noSite, fix(), 0)
        assertNull(closed.onObservation(StableSiteEpisodeObservation(null, false), site(), fix(0.0, 20f), 30_000))
        val reset = StableSiteLateStart()
        reset.onObservation(opened, noSite, fix(), 0); reset.reset()
        assertNull(reset.onObservation(open, site(), fix(0.0, 20f), 30_000))
        assertEquals(5 * 60_000L, StableSiteLateStart.WINDOW_MS)
    }

    @Test fun `nothing to wait for - an episode opened with a site key, without a fix or with a useless one`() {
        val precise = StableSiteLateStart()
        precise.onObservation(opened, site(), fix(0.0, 20f), 0)        // the normal path arms it, not this one
        assertNull(precise.onObservation(open, site(), fix(0.0, 20f), 30_000))
        val noFix = StableSiteLateStart()
        noFix.onObservation(opened, noSite, null, 0)
        assertNull(noFix.onObservation(open, site(), fix(0.0, 20f), 30_000))
        val vague = StableSiteLateStart()
        vague.onObservation(opened, noSite, fix(accuracy = 800f), 0)
        assertNull(vague.onObservation(open, site(), fix(0.0, 20f), 30_000))
        val unknownAccuracy = StableSiteLateStart()
        unknownAccuracy.onObservation(opened, noSite, fix(accuracy = null), 0)
        assertNull(unknownAccuracy.onObservation(open, site(), fix(0.0, 20f), 30_000))
    }

    @Test fun `armed is not notified - the notice still needs the trigger and the phone static`() {
        val late = StableSiteLateStart()
        late.onObservation(opened, noSite, fix(), 0)
        val armed = late.onObservation(open, site(), fix(0.0, 20f), 60_000)
        val evidence = evidence(sibling = false).copy(previousIdentity = home)
        val trigger = StableSiteEvaluator.evaluate(evidence).copy(episodeId = "ep")
        assertEquals(StableSiteNotices.Action.NOTIFY, StableSiteNotices.decide(trigger, true, armed))
        val moving = StableSiteEvaluator.evaluate(evidence.copy(motion = MotionEvidence(MotionState.MOVING))).copy(episodeId = "ep")
        assertEquals(StableSiteNotices.Action.NONE, StableSiteNotices.decide(moving, true, armed))
    }

    // ------------------------------------------------------------------ wiring

    private val main = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }
    private fun src(path: String) = main.resolve("com/alexisgordr/icdetector/$path").readText()

    @Test fun `the database asks for siblings only for a cell not yet known at the site`() {
        val evaluate = src("storage/CellDbHelper.kt").substringAfter("fun evaluateStableSiteCandidate(").substringBefore("\n    }\n")
        assertTrue(evaluate.contains("val siblingKnownAtSite = currentServingDays < 3 && run {"))
        assertTrue(evaluate.contains("WHERE site_key=? AND role='SERVING' GROUP BY cell_identity HAVING COUNT(*)>=3"))
        assertTrue("clean rows of the candidate on days before today",
            evaluate.contains("AND \${StoredReasons.cleanSql(COLUMN_FAILED_H)} AND substr(\$COLUMN_TIMESTAMP,1,10) < ?"))
        assertTrue(evaluate.contains("StableSiteSiblings.siblingKnownAtSite(current.identityKey, establishedAtSite, cleanEarlierDays)"))
        assertTrue(evaluate.contains("siblingKnownAtSite = siblingKnownAtSite)"))
    }

    @Test fun `the service gives the late start every reading and lets it arm the pending notice`() {
        val service = src("service/MiniICService.kt")
        assertTrue(service.contains("recordStableSiteEpisodeStart(episodeObservation, stableSiteCandidate, currentLocation?.toObservedFix(), deliveredAtElapsedMs)"))
        val record = service.substringAfter("private fun recordStableSiteEpisodeStart(").substringBefore("\n    }\n")
        assertTrue(record.contains("val lateStart = stableSiteLateStart.onObservation(observation, siteAtStart, fix, nowElapsedMs)"))
        assertTrue(record.contains("val next = lateStart ?: notices.pendingAfterObservation(pending, observation, siteAtStart)"))
        assertTrue(service.contains("displacementMotion.reset()\n        stableSiteLateStart.reset()"))
    }
}
