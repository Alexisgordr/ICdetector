package com.alexisgordr.icdetector.forensics

import com.alexisgordr.icdetector.core.ThreatEpisodeTracker
import com.alexisgordr.icdetector.models.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TrustContradictionForensicsTest {
    private fun cell(
        state: LocalCellTrustState,
        contradictions: Set<String> = emptySet(),
        phase: Int = 0,
        cid: String = "100",
        score: Int = 83,
        confidence: Float = 12.5f
    ) = CellData(
        isRegistered = true, networkType = "4G LTE", cellId = cid, mnc = "07",
        tac = "31601", dbm = -90, mcc = "214", radioTech = RadioTech.LTE,
        securityScore = score, anomalyConfidence = confidence,
        temporalProgress = TemporalProgress(phase),
        localCellTrust = LocalCellTrust(state = state, contradictions = contradictions)
    )

    // 3.0 (#7, B5) — La celda que se sigue viendo no se desaloja aunque fuera la primera en entrar.
    @Test fun `a cell seen recently is not evicted just because it entered first`() {
        val tracker = TrustContradictionTransitionTracker(maxIdentities = 3)
        tracker.observe(cell(LocalCellTrustState.ESTABLISHED, cid = "home"))
        listOf("a", "b", "c", "d").forEach { other ->
            tracker.observe(cell(LocalCellTrustState.ESTABLISHED, cid = other))
            tracker.observe(cell(LocalCellTrustState.ESTABLISHED, cid = "home"))   // se vuelve a ver
        }
        assertEquals(
            TrustContradictionSignal.TRANSITION,
            tracker.observe(cell(LocalCellTrustState.CHANGED, setOf("PCI"), cid = "home"))
        )
    }

    @Test fun `the identity unseen for longest is the one evicted`() {
        val tracker = TrustContradictionTransitionTracker(maxIdentities = 2)
        tracker.observe(cell(LocalCellTrustState.ESTABLISHED, cid = "old"))
        tracker.observe(cell(LocalCellTrustState.ESTABLISHED, cid = "x"))
        tracker.observe(cell(LocalCellTrustState.ESTABLISHED, cid = "y"))       // desaloja "old"
        assertEquals(
            TrustContradictionSignal.ON_START,
            tracker.observe(cell(LocalCellTrustState.CHANGED, setOf("PCI"), cid = "old"))
        )
    }

    @Test fun `established to changed with contradiction triggers capture`() {
        val tracker = TrustContradictionTransitionTracker()
        assertEquals(TrustContradictionSignal.NONE, tracker.observe(cell(LocalCellTrustState.ESTABLISHED)))
        assertEquals(
            TrustContradictionSignal.TRANSITION,
            tracker.observe(cell(LocalCellTrustState.CHANGED, setOf("PCI")))
        )
    }

    @Test fun `changed without contradictions does not trigger capture`() {
        val tracker = TrustContradictionTransitionTracker()
        tracker.observe(cell(LocalCellTrustState.ESTABLISHED))
        assertEquals(TrustContradictionSignal.NONE, tracker.observe(cell(LocalCellTrustState.CHANGED)))
    }

    // v2.8.0 — Cambio de comportamiento deliberado. Antes esto devolvía false y era el punto
    // ciego: el servicio que arranca con la celda ya contradicha no veía ningún flanco y no
    // abría caso jamás. Ahora se distingue de una transición observada en vivo y se deduplica
    // contra la base de datos, no en memoria.
    @Test fun `cell never observed established reports an on-start contradiction`() {
        val tracker = TrustContradictionTransitionTracker()
        assertEquals(
            TrustContradictionSignal.ON_START,
            tracker.observe(cell(LocalCellTrustState.CHANGED, setOf("PCI")))
        )
    }

    @Test fun `on-start contradiction requires real contradictions`() {
        val tracker = TrustContradictionTransitionTracker()
        assertEquals(TrustContradictionSignal.NONE, tracker.observe(cell(LocalCellTrustState.CHANGED)))
    }

    @Test fun `on-start contradiction is reported only on the first observation`() {
        val tracker = TrustContradictionTransitionTracker()
        assertEquals(
            TrustContradictionSignal.ON_START,
            tracker.observe(cell(LocalCellTrustState.CHANGED, setOf("PCI")))
        )
        repeat(10) {
            assertEquals(
                TrustContradictionSignal.NONE,
                tracker.observe(cell(LocalCellTrustState.CHANGED, setOf("PCI")))
            )
        }
    }

    @Test fun `learning state before changed is not a contradiction transition`() {
        val tracker = TrustContradictionTransitionTracker()
        tracker.observe(cell(LocalCellTrustState.LEARNING))
        assertEquals(
            TrustContradictionSignal.NONE,
            tracker.observe(cell(LocalCellTrustState.CHANGED, setOf("PCI")))
        )
    }

    @Test fun `persistent changed state triggers only once`() {
        val tracker = TrustContradictionTransitionTracker()
        tracker.observe(cell(LocalCellTrustState.ESTABLISHED))
        assertEquals(
            TrustContradictionSignal.TRANSITION,
            tracker.observe(cell(LocalCellTrustState.CHANGED, setOf("PCI")))
        )
        repeat(10) {
            assertEquals(
                TrustContradictionSignal.NONE,
                tracker.observe(cell(LocalCellTrustState.CHANGED, setOf("PCI")))
            )
        }
    }

    @Test fun `recovery to established permits a later independent transition`() {
        val tracker = TrustContradictionTransitionTracker()
        tracker.observe(cell(LocalCellTrustState.ESTABLISHED))
        assertEquals(
            TrustContradictionSignal.TRANSITION,
            tracker.observe(cell(LocalCellTrustState.CHANGED, setOf("PCI")))
        )
        assertEquals(TrustContradictionSignal.NONE, tracker.observe(cell(LocalCellTrustState.ESTABLISHED)))
        assertEquals(
            TrustContradictionSignal.TRANSITION,
            tracker.observe(cell(LocalCellTrustState.CHANGED, setOf("ARFCN")))
        )
    }

    @Test fun `transition tracking is scoped to complete cell identity`() {
        val tracker = TrustContradictionTransitionTracker()
        tracker.observe(cell(LocalCellTrustState.ESTABLISHED, cid = "100"))
        // Otra identidad: no hay flanco observado, es una primera observación.
        assertEquals(
            TrustContradictionSignal.ON_START,
            tracker.observe(cell(LocalCellTrustState.CHANGED, setOf("PCI"), cid = "200"))
        )
    }

    @Test fun `observational trigger does not modify anomaly score`() {
        val tracker = TrustContradictionTransitionTracker()
        tracker.observe(cell(LocalCellTrustState.ESTABLISHED))
        val changed = cell(LocalCellTrustState.CHANGED, setOf("PCI"), score = 77, confidence = 31.25f)
        tracker.observe(changed)
        assertEquals(77, changed.securityScore)
    }

    @Test fun `observational trigger does not modify Bayesian confidence`() {
        val tracker = TrustContradictionTransitionTracker()
        tracker.observe(cell(LocalCellTrustState.ESTABLISHED))
        val changed = cell(LocalCellTrustState.CHANGED, setOf("PCI"), score = 77, confidence = 31.25f)
        tracker.observe(changed)
        assertEquals(31.25f, changed.anomalyConfidence, 0.0f)
    }

    @Test fun `observational trigger does not create a sound alarm`() {
        assertNeutralTrigger()
    }

    @Test fun `observational trigger does not create alarm vibration`() {
        assertNeutralTrigger()
    }

    @Test fun `observational trigger does not create a threat notification`() {
        assertNeutralTrigger()
    }

    @Test fun `tracking does not alter threat episode behavior`() {
        val established = cell(LocalCellTrustState.ESTABLISHED)
        val changed = cell(LocalCellTrustState.CHANGED, setOf("PCI"))
        val baselineTracker = ThreatEpisodeTracker()
        val observedTracker = ThreatEpisodeTracker()
        val transitionTracker = TrustContradictionTransitionTracker()
        transitionTracker.observe(established)
        transitionTracker.observe(changed)
        val baseline = baselineTracker.apply(changed, 1L, true)
        val observed = observedTracker.apply(changed, 1L, true)
        assertEquals(baseline, observed)
    }

    @Test fun `tracking does not introduce baseline learning`() {
        val tracker = TrustContradictionTransitionTracker()
        val established = cell(LocalCellTrustState.ESTABLISHED)
        val changed = cell(LocalCellTrustState.CHANGED, setOf("PCI"))
        tracker.observe(established)
        tracker.observe(changed)
        assertEquals(LocalCellTrustState.ESTABLISHED, established.localCellTrust.state)
        assertEquals(LocalCellTrustState.CHANGED, changed.localCellTrust.state)
    }

    @Test fun `silent case includes prebuffer trigger and post capture then closes`() = runBlocking {
        val store = FakeStore()
        var wall = 1_000L
        var elapsed = 1_000L
        val recorder = ForensicRecorder(store, { wall }, { elapsed })

        recorder.observe(cell(LocalCellTrustState.ESTABLISHED), emptyList(), null, emptyList())
        wall += 1_000; elapsed += 1_000
        recorder.observe(
            cell(LocalCellTrustState.CHANGED, setOf("PCI")), emptyList(), null, emptyList(),
            TrustContradictionSignal.TRANSITION
        )
        assertEquals(ForensicCaseOrigin.TRUST_CONTRADICTION, store.created.single().second)
        assertEquals(listOf("OBSERVATION", "TRUST_CONTRADICTION"), store.samples.map { it.event })
        assertEquals("CHANGED", JSONObject(store.samples.last().json).getJSONObject("localTrust").getString("state"))
        assertEquals(ForensicCaseState.POST_CAPTURE, store.states.last())

        wall += 30_000; elapsed += 30_000
        recorder.observe(cell(LocalCellTrustState.CHANGED, setOf("PCI")), emptyList(), null, emptyList())
        assertNull(store.finished)
        wall += 30_000; elapsed += 30_000
        recorder.observe(cell(LocalCellTrustState.CHANGED, setOf("PCI")), emptyList(), null, emptyList())
        assertEquals(ForensicCaseState.READY, store.finished)
        assertEquals(4, store.samples.size)
    }

    @Test fun `stable site novelty opens one silent observational case and honors persistent dedup`() = runBlocking {
        val store = FakeStore()
        val recorder = ForensicRecorder(store, { 10_000L }, { 10_000L })
        recorder.observe(cell(LocalCellTrustState.SITE_UNVERIFIED), emptyList(), null, emptyList(), TrustContradictionSignal.SITE_NOVELTY)
        assertEquals(ForensicCaseOrigin.TRUST_CONTRADICTION, store.created.single().second)
        assertEquals("STABLE_SITE_NEW_SERVING", store.samples.single().event)

        val afterRestart = FakeStore().apply { recentCaseIdentities += "214-07-31601-100-LTE" }
        ForensicRecorder(afterRestart, { 11_000L }, { 11_000L }).observe(
            cell(LocalCellTrustState.SITE_UNVERIFIED), emptyList(), null, emptyList(), TrustContradictionSignal.SITE_NOVELTY
        )
        assertTrue(afterRestart.created.isEmpty())
    }

    // ------------------------------------------------------------ 3.2.1: signals under test

    @Test fun `a signal under test opens a silent case with the minute before and closes it a minute after`() = runBlocking {
        val store = FakeStore()
        var wall = 100_000L; var elapsed = 100_000L
        val recorder = ForensicRecorder(store, { wall }, { elapsed })
        // The minute before: nothing is written until a case opens.
        repeat(3) {
            recorder.observe(cell(LocalCellTrustState.ESTABLISHED), emptyList(), null, emptyList())
            wall += 10_000; elapsed += 10_000
        }
        assertTrue(store.samples.isEmpty())
        recorder.observe(
            cell(LocalCellTrustState.ESTABLISHED, cid = "200"), emptyList(), null,
            listOf("[IDENTIDAD sombra] misma celda con otro TAC: ahora 40001, habitual 40000 (en sombra, no puntúa)"),
            TrustContradictionSignal.IDENTITY_SHADOW,
            listOf(
                com.alexisgordr.icdetector.core.IdentitySignalEvidence(
                    com.alexisgordr.icdetector.core.IdentitySignalEvidence.Kind.TAC, "40001", "40000", 2_600, 60, rfSettled = true,
                    cell = com.alexisgordr.icdetector.core.IdentitySignalEvidence.Cell("214", "07", "40001", "200", "LTE", 1301),
                    readingWallMs = wall
                )
            )
        )
        // The reason is in its own field of the sample that saw it, and in no other sample.
        val stored = JSONObject(store.samples.last().json).getJSONArray("identitySignals").getJSONObject(0)
        assertEquals("TAC", stored.getString("kind"))
        assertEquals("40001", stored.getString("seen")); assertEquals("40000", stored.getString("usual"))
        assertEquals(2_600, stored.getInt("usualObservations")); assertEquals(60, stored.getInt("usualDays"))
        assertEquals(10, stored.getInt("minObservations")); assertEquals(2, stored.getInt("minDays"))
        assertTrue(store.samples.dropLast(1).none { JSONObject(it.json).has("identitySignals") })
        assertEquals("an observation case, not an alarm case", ForensicCaseOrigin.TRUST_CONTRADICTION, store.created.single().second)
        assertEquals(listOf("OBSERVATION", "OBSERVATION", "OBSERVATION", ForensicRecorder.IDENTITY_SHADOW_EVENT), store.samples.map { it.event })
        assertEquals("IDENTITY_SIGNAL_UNDER_TEST", ForensicRecorder.IDENTITY_SHADOW_EVENT)
        assertTrue("the terminal line that says which signal travels in the sample", store.samples.last().json.contains("otro TAC"))
        assertEquals(ForensicCaseState.POST_CAPTURE, store.states.last())

        wall += 30_000; elapsed += 30_000
        recorder.observe(cell(LocalCellTrustState.ESTABLISHED), emptyList(), null, emptyList())
        assertNull("still inside the minute after", store.finished)
        wall += 30_000; elapsed += 30_000
        recorder.observe(cell(LocalCellTrustState.ESTABLISHED), emptyList(), null, emptyList())
        assertEquals(ForensicCaseState.READY, store.finished)
        assertEquals("3 before, the event, 2 after", 6, store.samples.size)
        assertEquals("score-neutral: never promoted to an alarm case", 0, store.promotions)
    }

    private fun evidenceOf(cid: String, at: Long) = com.alexisgordr.icdetector.core.IdentitySignalEvidence(
        com.alexisgordr.icdetector.core.IdentitySignalEvidence.Kind.TAC, "40001", "40000", 2_600, 60, rfSettled = false,
        cell = com.alexisgordr.icdetector.core.IdentitySignalEvidence.Cell("214", "07", "40001", cid, "LTE", 1301),
        readingWallMs = at, seenObservations = 0
    )

    /**
     * Capture and release in one reading: the cycle that saw the signal was discarded, and the next
     * published cycle is already back on the home cell. The case opens there, and the reason still
     * names the cell and the time of the reading that produced it.
     */
    @Test fun `the reason keeps its own cell when the case opens on the next cell`() = runBlocking {
        val store = FakeStore()
        var t = 2_000_000L
        val recorder = ForensicRecorder(store, { t }, { t })
        recorder.observe(cell(LocalCellTrustState.ESTABLISHED, cid = "100"), emptyList(), null, emptyList())
        val visitAt = t + 3_000
        t += 6_000
        // Published cycle: serving cell 100 again, carrying the evidence of the visit to cell 200.
        recorder.observe(
            cell(LocalCellTrustState.ESTABLISHED, cid = "100"), emptyList(), null, emptyList(),
            TrustContradictionSignal.IDENTITY_SHADOW, listOf(evidenceOf("200", visitAt))
        )
        assertEquals(1, store.created.size)
        val sample = JSONObject(store.samples.last().json)
        assertEquals("the sample is of the home cell", "100", sample.getJSONObject("serving").getString("cid"))
        val reason = sample.getJSONArray("identitySignals").getJSONObject(0)
        assertEquals("the reason is of the visited cell", "200", reason.getString("cellId"))
        assertEquals("40001", reason.getString("cellTac")); assertEquals("LTE", reason.getString("cellRadio"))
        assertEquals(java.time.Instant.ofEpochMilli(visitAt).toString(), reason.getString("readingTimeUtc"))
        assertEquals("and how long after the reading it was stored", 3_000L, reason.getLong("storedDelayMs"))
        // With a monotonic time on the reading, the delay ignores a wall clock set back meanwhile.
        val other = FakeStore()
        var wall = 9_000_000L; var up = 40_000L
        val timed = ForensicRecorder(other, { wall }, { up })
        val seen = evidenceOf("200", wall).copy(readingElapsedMs = up)
        wall -= 3_600_000L; up += 5_000L
        timed.observe(cell(LocalCellTrustState.ESTABLISHED, cid = "100"), emptyList(), null, emptyList(), TrustContradictionSignal.IDENTITY_SHADOW, listOf(seen))
        assertEquals(5_000L, JSONObject(other.samples.last().json).getJSONArray("identitySignals").getJSONObject(0).getLong("storedDelayMs"))
        assertEquals("the minute before is kept", 2, store.samples.size)
    }

    @Test fun `an alarm that starts in the same cycle makes one alarm case that keeps the reason`() = runBlocking {
        val store = FakeStore()
        var t = 50_000L
        val recorder = ForensicRecorder(store, { t }, { t })
        recorder.observe(cell(LocalCellTrustState.ESTABLISHED), emptyList(), null, emptyList())
        t += 3_000
        recorder.observe(
            cell(LocalCellTrustState.ESTABLISHED, phase = 1), emptyList(), null, emptyList(),
            TrustContradictionSignal.IDENTITY_SHADOW, listOf(evidenceOf("100", t))
        )
        assertEquals("one case, and it is an alarm case", listOf(ForensicCaseOrigin.ALARM), store.created.map { it.second })
        assertEquals("the detector's own event is kept", "ANOMALY_STARTED", store.samples.last().event)
        assertTrue(JSONObject(store.samples.last().json).has("identitySignals"))
        assertEquals("with the sample from before", 2, store.samples.size)
    }

    @Test fun `when the site signal wins the cycle, the reason of the signal under test is still stored`() = runBlocking {
        val store = FakeStore()
        val recorder = ForensicRecorder(store, { 10_000L }, { 10_000L })
        val chosen = ObservationCaseSignal.choose(TrustContradictionSignal.NONE, stableSiteEnforced = true, identityShadowPending = true)
        recorder.observe(
            cell(LocalCellTrustState.SITE_UNVERIFIED), emptyList(), null, emptyList(), chosen, listOf(evidenceOf("100", 9_000L))
        )
        assertEquals("one case, named after the site signal", "STABLE_SITE_NEW_SERVING", store.samples.single().event)
        assertEquals(1, store.created.size)
        assertEquals("100", JSONObject(store.samples.single().json).getJSONArray("identitySignals").getJSONObject(0).getString("cellId"))
    }

    @Test fun `a signal under test opens at most one case per signal and hour`() = runBlocking {
        val store = FakeStore()
        var t = 5_000_000L
        val recorder = ForensicRecorder(store, { t }, { t })
        suspend fun signal(cid: String, activeCid: String = "100") = recorder.observe(
            cell(LocalCellTrustState.ESTABLISHED, cid = activeCid), emptyList(), null, emptyList(),
            TrustContradictionSignal.IDENTITY_SHADOW, listOf(evidenceOf(cid, t))
        )
        suspend fun quiet(ms: Long) { t += ms; recorder.observe(cell(LocalCellTrustState.ESTABLISHED), emptyList(), null, emptyList()) }
        signal("200"); assertEquals(1, store.created.size)
        quiet(61_000); assertEquals(ForensicCaseState.READY, store.finished)
        // The same signal again within the hour: no second case.
        t += 60_000; signal("200"); assertEquals(1, store.created.size)
        // Another cell is another signal.
        t += 1_000; signal("300"); assertEquals(2, store.created.size)
        quiet(61_000)
        // After the hour, the first one may be recorded again.
        t += 3_600_000; signal("200"); assertEquals(3, store.created.size)
        assertEquals(3_600_000L, ForensicRecorder.IDENTITY_SHADOW_DEDUP_MS)
        assertTrue("it never asks the disk: a stored case of another kind must not silence it", store.dedupQueries.isEmpty())
    }

    @Test fun `the hour is counted for the cell of the signal, not for the cell of the cycle that stores it`() = runBlocking {
        // The signal is of cell 200; the cycle that stores it is on cell 100, which already has a
        // recent case on disk. Until this fix that case silenced the signal of 200.
        val store = FakeStore().apply { recentCaseIdentities += "214-07-31601-100-LTE" }
        val recorder = ForensicRecorder(store, { 7_000_000L }, { 7_000_000L })
        recorder.observe(
            cell(LocalCellTrustState.ESTABLISHED, cid = "100"), emptyList(), null, emptyList(),
            TrustContradictionSignal.IDENTITY_SHADOW, listOf(evidenceOf("200", 7_000_000L))
        )
        assertEquals(1, store.created.size)
        assertEquals("200", JSONObject(store.samples.last().json).getJSONArray("identitySignals").getJSONObject(0).getString("cellId"))
    }

    @Test fun `a signal stored in a case already open counts as recorded, and reset forgets it`() = runBlocking {
        val store = FakeStore()
        var t = 1_000L
        val recorder = ForensicRecorder(store, { t }, { t })
        recorder.observe(cell(LocalCellTrustState.ESTABLISHED, phase = 1), emptyList(), null, emptyList())
        t += 2_000
        recorder.observe(cell(LocalCellTrustState.ESTABLISHED, phase = 1), emptyList(), null, emptyList(),
            TrustContradictionSignal.IDENTITY_SHADOW, listOf(evidenceOf("200", t)))
        assertEquals(1, store.created.size)
        // The alarm case ends; the same signal minutes later does not open a case of its own.
        t += 2_000; recorder.observe(cell(LocalCellTrustState.ESTABLISHED, phase = 0), emptyList(), null, emptyList())
        t += 61_000; recorder.observe(cell(LocalCellTrustState.ESTABLISHED), emptyList(), null, emptyList())
        t += 60_000
        recorder.observe(cell(LocalCellTrustState.ESTABLISHED), emptyList(), null, emptyList(),
            TrustContradictionSignal.IDENTITY_SHADOW, listOf(evidenceOf("200", t)))
        assertEquals(1, store.created.size)
        recorder.reset()
        recorder.observe(cell(LocalCellTrustState.ESTABLISHED), emptyList(), null, emptyList(),
            TrustContradictionSignal.IDENTITY_SHADOW, listOf(evidenceOf("200", t)))
        assertEquals("after the history is cleared it is a new signal", 2, store.created.size)
    }

    @Test fun `the sample that opens a case for a signal under test says so, and no other sample does`() = runBlocking {
        val store = FakeStore()
        var t = 1_000L
        val recorder = ForensicRecorder(store, { t }, { t })
        recorder.observe(cell(LocalCellTrustState.ESTABLISHED), emptyList(), null, emptyList())
        t += 2_000
        recorder.observe(cell(LocalCellTrustState.ESTABLISHED), emptyList(), null, emptyList(),
            TrustContradictionSignal.IDENTITY_SHADOW, listOf(evidenceOf("200", t)))
        t += 2_000
        recorder.observe(cell(LocalCellTrustState.ESTABLISHED), emptyList(), null, emptyList())
        val marks = store.samples.map { JSONObject(it.json).optString("caseOpenedBy") }
        assertEquals(listOf("", ForensicRecorder.CASE_OPENED_BY_SIGNAL_UNDER_TEST, ""), marks)
        assertTrue(store.samples[1].json.contains(com.alexisgordr.icdetector.storage.ForensicDedupSql.OPENED_BY_SIGNAL_UNDER_TEST_JSON))
        // A case opened by anything else does not carry it, even with a signal under test stored in it.
        for (signal in listOf(TrustContradictionSignal.TRANSITION, TrustContradictionSignal.SITE_NOVELTY)) {
            val other = FakeStore()
            ForensicRecorder(other, { 1_000L }, { 1_000L }).observe(
                cell(LocalCellTrustState.CHANGED), emptyList(), null, emptyList(), signal, listOf(evidenceOf("200", 1_000L)))
            assertFalse(signal.name, JSONObject(other.samples.single().json).has("caseOpenedBy"))
        }
        val alarm = FakeStore()
        ForensicRecorder(alarm, { 1_000L }, { 1_000L }).observe(
            cell(LocalCellTrustState.ESTABLISHED, phase = 1), emptyList(), null, emptyList(),
            TrustContradictionSignal.IDENTITY_SHADOW, listOf(evidenceOf("200", 1_000L)))
        assertFalse("an alarm case was opened by the detector", JSONObject(alarm.samples.single().json).has("caseOpenedBy"))
    }

    @Test fun `a signal whose sample could not be written is not counted as recorded`() = runBlocking {
        val store = FakeStore().apply { failWrites = true }
        var t = 1_000L
        val recorder = ForensicRecorder(store, { t }, { t })
        recorder.observe(cell(LocalCellTrustState.ESTABLISHED), emptyList(), null, emptyList(),
            TrustContradictionSignal.IDENTITY_SHADOW, listOf(evidenceOf("200", t)))
        assertEquals("the case was created, nothing reached the disk", 1, store.created.size)
        // The case runs its minute and closes; the disk works again; the same signal a few minutes later.
        t += 61_000; recorder.observe(cell(LocalCellTrustState.ESTABLISHED), emptyList(), null, emptyList())
        store.failWrites = false
        t += 120_000
        recorder.observe(cell(LocalCellTrustState.ESTABLISHED), emptyList(), null, emptyList(),
            TrustContradictionSignal.IDENTITY_SHADOW, listOf(evidenceOf("200", t)))
        assertEquals("it is recorded now: the failed write did not silence it", 2, store.created.size)
        assertTrue(JSONObject(store.samples.last().json).has("identitySignals"))
    }

    @Test fun `evidence stored under another signal's name counts as recorded`() = runBlocking {
        val store = FakeStore()
        var t = 1_000L
        val recorder = ForensicRecorder(store, { t }, { t })
        // Stable-Site names the cycle; the signal under test is stored in the same sample.
        recorder.observe(cell(LocalCellTrustState.SITE_UNVERIFIED), emptyList(), null, emptyList(),
            TrustContradictionSignal.SITE_NOVELTY, listOf(evidenceOf("200", t)))
        assertEquals(1, store.created.size)
        t += 61_000; recorder.observe(cell(LocalCellTrustState.ESTABLISHED), emptyList(), null, emptyList())
        // The same signal minutes later does not open a redundant case of its own.
        t += 120_000
        recorder.observe(cell(LocalCellTrustState.ESTABLISHED), emptyList(), null, emptyList(),
            TrustContradictionSignal.IDENTITY_SHADOW, listOf(evidenceOf("200", t)))
        assertEquals(1, store.created.size)
        // Another cell's signal does.
        recorder.observe(cell(LocalCellTrustState.ESTABLISHED), emptyList(), null, emptyList(),
            TrustContradictionSignal.IDENTITY_SHADOW, listOf(evidenceOf("300", t)))
        assertEquals(2, store.created.size)
    }

    @Test fun `a signal under test never renames what the detector did`() = runBlocking {
        suspend fun eventOf(before: Int, now: Int, required: Int = 3): String {
            val store = FakeStore()
            var t = 1_000L
            val recorder = ForensicRecorder(store, { t }, { t })
            if (before > 0) recorder.observe(cell(LocalCellTrustState.ESTABLISHED, phase = before), emptyList(), null, emptyList())
            else recorder.observe(cell(LocalCellTrustState.ESTABLISHED), emptyList(), null, emptyList())
            t += 2_000
            recorder.observe(cell(LocalCellTrustState.ESTABLISHED, phase = now), emptyList(), null, emptyList(),
                TrustContradictionSignal.IDENTITY_SHADOW, listOf(evidenceOf("200", t)))
            assertTrue("the signal is in the sample whatever its name", JSONObject(store.samples.last().json).has("identitySignals"))
            return store.samples.last().event
        }
        assertEquals("ANOMALY_STARTED", eventOf(before = 0, now = 1))
        assertEquals("PHASE_CHANGED", eventOf(before = 1, now = 2))
        assertEquals("RECOVERY_STARTED", eventOf(before = 2, now = 0))
        assertEquals("nothing else to say: the sample is named after the signal", ForensicRecorder.IDENTITY_SHADOW_EVENT, eventOf(before = 0, now = 0))
        assertEquals(ForensicRecorder.IDENTITY_SHADOW_EVENT, eventOf(before = 1, now = 1))
        assertEquals("the recorder and the stored-case question use the same name",
            com.alexisgordr.icdetector.storage.ForensicDedupSql.SIGNAL_UNDER_TEST_EVENT, ForensicRecorder.IDENTITY_SHADOW_EVENT)
    }

    @Test fun `the earlier signals keep their event names`() = runBlocking {
        for ((signal, name) in listOf(TrustContradictionSignal.TRANSITION to "TRUST_CONTRADICTION", TrustContradictionSignal.SITE_NOVELTY to "STABLE_SITE_NEW_SERVING")) {
            val store = FakeStore()
            val recorder = ForensicRecorder(store, { 1_000L }, { 1_000L })
            recorder.observe(cell(LocalCellTrustState.CHANGED, phase = 1), emptyList(), null, emptyList(), signal)
            assertEquals("${name}_AND_ANOMALY_STARTED", store.samples.last().event)
            val plain = FakeStore()
            ForensicRecorder(plain, { 1_000L }, { 1_000L }).observe(cell(LocalCellTrustState.CHANGED), emptyList(), null, emptyList(), signal)
            assertEquals(name, plain.samples.last().event)
        }
    }

    @Test fun `a signal under test during an open alarm case adds a sample and no second case`() = runBlocking {
        val store = FakeStore()
        var t = 1_000L
        val recorder = ForensicRecorder(store, { t }, { t })
        recorder.observe(cell(LocalCellTrustState.ESTABLISHED, phase = 1), emptyList(), null, emptyList())
        assertEquals(ForensicCaseOrigin.ALARM, store.created.single().second)
        t += 3_000
        recorder.observe(cell(LocalCellTrustState.ESTABLISHED, phase = 1), emptyList(), null, emptyList(), TrustContradictionSignal.IDENTITY_SHADOW)
        assertEquals(1, store.created.size)
        assertEquals(ForensicRecorder.IDENTITY_SHADOW_EVENT, store.samples.last().event)
        assertTrue("no question to disk while a case is open", store.dedupQueries.isEmpty())
    }

    @Test fun `one observation signal per cycle - real evidence first, then the site, then a signal under test`() {
        val none = TrustContradictionSignal.NONE
        fun choose(live: TrustContradictionSignal, site: Boolean, identity: Boolean) = ObservationCaseSignal.choose(live, site, identity)
        assertEquals(none, choose(none, site = false, identity = false))
        assertEquals(TrustContradictionSignal.IDENTITY_SHADOW, choose(none, site = false, identity = true))
        assertEquals(TrustContradictionSignal.SITE_NOVELTY, choose(none, site = true, identity = false))
        assertEquals(TrustContradictionSignal.SITE_NOVELTY, choose(none, site = true, identity = true))
        for (live in listOf(TrustContradictionSignal.TRANSITION, TrustContradictionSignal.ON_START)) {
            assertEquals(live, choose(live, site = true, identity = true))
            assertEquals(live, choose(live, site = false, identity = false))
        }
        // As before 3.2.1 when no signal under test is pending.
        for (live in TrustContradictionSignal.entries.filter { it != TrustContradictionSignal.IDENTITY_SHADOW }) for (site in listOf(true, false)) {
            val before = if (site && live == none) TrustContradictionSignal.SITE_NOVELTY else live
            assertEquals(before, choose(live, site, identity = false))
        }
    }

    @Test fun `silent case preserves samples immediately before transition`() = runBlocking {
        val store = FakeStore()
        var time = 1_000L
        val recorder = ForensicRecorder(store, { time }, { time })
        recorder.observe(cell(LocalCellTrustState.ESTABLISHED), emptyList(), null, emptyList())
        time += 1_000
        recorder.observe(cell(LocalCellTrustState.ESTABLISHED), emptyList(), null, emptyList())
        time += 1_000
        recorder.observe(
            cell(LocalCellTrustState.CHANGED, setOf("PCI")), emptyList(), null, emptyList(),
            TrustContradictionSignal.TRANSITION
        )
        assertEquals(listOf("OBSERVATION", "OBSERVATION", "TRUST_CONTRADICTION"), store.samples.map { it.event })
    }

    @Test fun `trigger observation preserves real trust contradictions score and confidence`() = runBlocking {
        val store = FakeStore()
        val recorder = ForensicRecorder(store, { 1_000L }, { 1_000L })
        recorder.observe(
            cell(LocalCellTrustState.CHANGED, setOf("PCI", "HANDOVER"), score = 74, confidence = 28.5f),
            emptyList(), null, emptyList(), TrustContradictionSignal.TRANSITION
        )
        val payload = JSONObject(store.samples.single().json)
        assertEquals(74, payload.getInt("score"))
        assertEquals(28.5, payload.getDouble("anomalyConfidence"), 0.0)
        val contradictions = payload.getJSONObject("localTrust").getJSONArray("contradictions")
        assertEquals(setOf("PCI", "HANDOVER"), (0 until contradictions.length()).map(contradictions::getString).toSet())
    }

    private fun assertNeutralTrigger() {
        val tracker = TrustContradictionTransitionTracker()
        tracker.observe(cell(LocalCellTrustState.ESTABLISHED))
        val changed = cell(LocalCellTrustState.CHANGED, setOf("PCI"))
        assertEquals(TrustContradictionSignal.TRANSITION, tracker.observe(changed))
        assertFalse(changed.isSuspicious)
        assertFalse(changed.temporalProgress.active)
        assertFalse(changed.localCellTrust.alarmCandidate)
        assertEquals(setOf("observe"), TrustContradictionTransitionTracker::class.java.declaredMethods.map { it.name }.toSet())
    }

    @Test fun `normal anomaly cases keep their existing alarm origin`() = runBlocking {
        val store = FakeStore()
        val recorder = ForensicRecorder(store, { 1_000L }, { 1_000L })
        recorder.observe(cell(LocalCellTrustState.LEARNING, phase = 1), emptyList(), null, emptyList())
        assertEquals(ForensicCaseOrigin.ALARM, store.created.single().second)
        assertEquals("ANOMALY_STARTED", store.samples.single().event)
    }

    @Test fun `later normal anomaly promotes silent case instead of duplicating it`() = runBlocking {
        val store = FakeStore()
        var time = 1_000L
        val recorder = ForensicRecorder(store, { time }, { time })
        recorder.observe(cell(LocalCellTrustState.ESTABLISHED), emptyList(), null, emptyList())
        time += 1_000
        recorder.observe(
            cell(LocalCellTrustState.CHANGED, setOf("PCI")), emptyList(), null, emptyList(),
            TrustContradictionSignal.TRANSITION
        )
        time += 1_000
        recorder.observe(cell(LocalCellTrustState.CHANGED, setOf("PCI"), phase = 1), emptyList(), null, emptyList())
        assertEquals(1, store.created.size)
        assertEquals(1, store.promotions)
        assertEquals(ForensicCaseState.CAPTURING, store.states.last())
    }

    // ───────────────────────── v2.8.0 · bloque A · captura al arrancar ─────────────────────────

    @Test fun `on-start contradiction opens an observation case`() = runBlocking {
        val store = FakeStore()
        val recorder = ForensicRecorder(store, { 1_000L }, { 1_000L })
        recorder.observe(
            cell(LocalCellTrustState.CHANGED, setOf("PCI")), emptyList(), null, emptyList(),
            TrustContradictionSignal.ON_START
        )
        assertEquals(ForensicCaseOrigin.TRUST_CONTRADICTION, store.created.single().second)
        assertEquals(listOf("TRUST_CONTRADICTION_ON_START"), store.samples.map { it.event })
        assertEquals(ForensicCaseState.POST_CAPTURE, store.states.last())
    }

    @Test fun `on-start case is suppressed when the identity already has a recent case`() = runBlocking {
        val store = FakeStore().apply { recentCaseIdentities += "214-07-31601-100-LTE" }
        val recorder = ForensicRecorder(store, { 1_000L }, { 1_000L })
        recorder.observe(
            cell(LocalCellTrustState.CHANGED, setOf("PCI")), emptyList(), null, emptyList(),
            TrustContradictionSignal.ON_START
        )
        assertTrue(store.created.isEmpty())
        assertTrue(store.samples.isEmpty())
    }

    @Test fun `recent case with zero samples does not suppress on-start`() = runBlocking {
        val identity = "214-07-31601-100-LTE"
        val store = FakeStore().apply { emptyRecentCaseIdentities += identity }
        val recorder = ForensicRecorder(store, { 1_000L }, { 1_000L })
        recorder.observe(
            cell(LocalCellTrustState.CHANGED, setOf("PCI")), emptyList(), null, emptyList(),
            TrustContradictionSignal.ON_START
        )
        assertEquals(1, store.created.size)
        assertEquals(listOf("TRUST_CONTRADICTION_ON_START"), store.samples.map { it.event })
    }

    @Test fun `dedup window asked of the store is twenty four hours`() = runBlocking {
        val store = FakeStore()
        val now = 5L * 24 * 60 * 60 * 1000
        val recorder = ForensicRecorder(store, { now }, { now })
        recorder.observe(
            cell(LocalCellTrustState.CHANGED, setOf("PCI")), emptyList(), null, emptyList(),
            TrustContradictionSignal.ON_START
        )
        assertEquals(now - 24L * 60 * 60 * 1000, store.dedupQueries.single().second)
        assertEquals("214-07-31601-100-LTE", store.dedupQueries.single().first)
    }

    @Test fun `a live transition never consults the dedup window`() = runBlocking {
        val store = FakeStore().apply { recentCaseIdentities += "214-07-31601-100-LTE" }
        val recorder = ForensicRecorder(store, { 1_000L }, { 1_000L })
        recorder.observe(cell(LocalCellTrustState.ESTABLISHED), emptyList(), null, emptyList())
        recorder.observe(
            cell(LocalCellTrustState.CHANGED, setOf("PCI")), emptyList(), null, emptyList(),
            TrustContradictionSignal.TRANSITION
        )
        assertTrue(store.dedupQueries.isEmpty())
        assertEquals(1, store.created.size)
    }

    @Test fun `on-start contradiction during an anomaly keeps the alarm origin`() = runBlocking {
        val store = FakeStore()
        val recorder = ForensicRecorder(store, { 1_000L }, { 1_000L })
        recorder.observe(
            cell(LocalCellTrustState.CHANGED, setOf("PCI"), phase = 1), emptyList(), null,
            emptyList(), TrustContradictionSignal.ON_START
        )
        assertEquals(ForensicCaseOrigin.ALARM, store.created.single().second)
        assertEquals(listOf("TRUST_CONTRADICTION_ON_START_AND_ANOMALY_STARTED"), store.samples.map { it.event })
        assertTrue(store.dedupQueries.isEmpty())
    }

    @Test fun `suppressed on-start still leaves the sample in the prebuffer for a later case`() = runBlocking {
        val store = FakeStore().apply { recentCaseIdentities += "214-07-31601-100-LTE" }
        var time = 1_000L
        val recorder = ForensicRecorder(store, { time }, { time })
        recorder.observe(
            cell(LocalCellTrustState.CHANGED, setOf("PCI")), emptyList(), null, emptyList(),
            TrustContradictionSignal.ON_START
        )
        assertTrue(store.created.isEmpty())
        time += 1_000
        recorder.observe(cell(LocalCellTrustState.CHANGED, setOf("PCI"), phase = 1), emptyList(), null, emptyList())
        assertEquals(ForensicCaseOrigin.ALARM, store.created.single().second)
        assertEquals(
            listOf("TRUST_CONTRADICTION_ON_START", "ANOMALY_STARTED"),
            store.samples.map { it.event }
        )
    }

    // ───────────────────────── v2.8.0 · bloque B · salud de la escritura ─────────────────────────

    @Test fun `three consecutive failed writes report degraded forensic storage`() = runBlocking {
        val store = FakeStore().apply { failWrites = true }
        val changes = mutableListOf<Boolean>()
        var time = 1_000L
        val recorder = ForensicRecorder(store, { time }, { time }, { changes += it })
        recorder.observe(cell(LocalCellTrustState.LEARNING, phase = 1), emptyList(), null, emptyList())
        assertFalse(recorder.isStorageFailing)
        repeat(2) {
            time += 1_000
            recorder.observe(cell(LocalCellTrustState.LEARNING, phase = 1), emptyList(), null, emptyList())
        }
        assertTrue(recorder.isStorageFailing)
        assertEquals(listOf(true), changes)
    }

    @Test fun `a successful write clears the failure streak`() = runBlocking {
        val store = FakeStore().apply { failWrites = true }
        val changes = mutableListOf<Boolean>()
        var time = 1_000L
        val recorder = ForensicRecorder(store, { time }, { time }, { changes += it })
        repeat(3) {
            recorder.observe(cell(LocalCellTrustState.LEARNING, phase = 1), emptyList(), null, emptyList())
            time += 1_000
        }
        assertTrue(recorder.isStorageFailing)
        store.failWrites = false
        recorder.observe(cell(LocalCellTrustState.LEARNING, phase = 1), emptyList(), null, emptyList())
        assertFalse(recorder.isStorageFailing)
        assertEquals(listOf(true, false), changes)
    }

    @Test fun `an isolated failed write does not report degradation`() = runBlocking {
        val store = FakeStore()
        val changes = mutableListOf<Boolean>()
        var time = 1_000L
        val recorder = ForensicRecorder(store, { time }, { time }, { changes += it })
        recorder.observe(cell(LocalCellTrustState.LEARNING, phase = 1), emptyList(), null, emptyList())
        store.failWrites = true
        time += 1_000
        recorder.observe(cell(LocalCellTrustState.LEARNING, phase = 1), emptyList(), null, emptyList())
        store.failWrites = false
        time += 1_000
        recorder.observe(cell(LocalCellTrustState.LEARNING, phase = 1), emptyList(), null, emptyList())
        assertFalse(recorder.isStorageFailing)
        assertTrue(changes.isEmpty())
    }

    @Test fun `failed writes never alter the detector verdict`() = runBlocking {
        val store = FakeStore().apply { failWrites = true }
        val recorder = ForensicRecorder(store, { 1_000L }, { 1_000L })
        val observed = cell(LocalCellTrustState.CHANGED, setOf("PCI"), phase = 1, score = 66)
        repeat(5) { recorder.observe(observed, emptyList(), null, emptyList()) }
        assertEquals(66, observed.securityScore)
        assertFalse(observed.localCellTrust.alarmCandidate)
    }

    private class FakeStore : ForensicStore {
        data class Sample(val event: String, val json: String)
        val created = mutableListOf<Pair<Long, ForensicCaseOrigin>>()
        val samples = mutableListOf<Sample>()
        val states = mutableListOf<ForensicCaseState>()
        var finished: ForensicCaseState? = null
        var promotions = 0
        /** Identidades que el disco declara ya cubiertas por un caso reciente. */
        val recentCaseIdentities = mutableSetOf<String>()
        /** Casos recientes creados sin ninguna muestra: no cuentan como evidencia. */
        val emptyRecentCaseIdentities = mutableSetOf<String>()
        /** Cada consulta de deduplicación: identidad y marca temporal mínima pedida. */
        val dedupQueries = mutableListOf<Pair<String, Long>>()
        /** Simula disco lleno o base bloqueada: `insert()` devuelve -1 sin lanzar. */
        var failWrites = false

        override fun createForensicCase(cell: CellData, origin: ForensicCaseOrigin): Long = 1L.also {
            created += it to origin
        }
        override fun insertForensicSample(caseId: Long, wall: Long, elapsed: Long, event: String, json: String): Long {
            if (failWrites) return -1L
            samples += Sample(event, json)
            return samples.size.toLong()
        }
        override fun updateForensicCaseProgress(caseId: Long, cell: CellData) = Unit
        override fun setForensicCaseState(caseId: Long, state: ForensicCaseState) { states += state }
        override fun finishForensicCase(caseId: Long, state: ForensicCaseState) { finished = state }
        override fun promoteForensicCase(caseId: Long) { promotions++ }
        override fun hasRecentForensicCaseFor(identity: String, sinceWallMs: Long): Boolean {
            dedupQueries += identity to sinceWallMs
            // Reproduce el contrato SQL: EXISTS(forensic_samples), no solo la fila del caso.
            if (identity in emptyRecentCaseIdentities) return false
            return identity in recentCaseIdentities
        }
    }
}
