package com.alexisgordr.icdetector.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 3.2.1 — What an observation case keeps about the signal that opened it. */
class IdentitySignalEvidenceTest {
    private val cell = IdentitySignalEvidence.Cell("214", "07", "40001", "8000001", "LTE", 1301)
    private val full = IdentitySignalEvidence(
        IdentitySignalEvidence.Kind.TAC, "40001", "40000", 2_600, 60, rfSettled = true, cell = cell,
        readingWallMs = 1_790_000_000_000L, seenObservations = 3,
        usualFirstSeen = "2026-10-24 09:00:00", usualLastSeen = "2026-12-31 12:44:00"
    )

    @Test fun `the stored fields say what was seen, what was usual and how much history backed it`() {
        val f = full.fields()
        assertEquals(
            listOf("kind", "seen", "usual", "usualObservations", "usualDays", "seenObservations", "rfSettled", "minObservations", "minDays",
                "cellMcc", "cellMnc", "cellTac", "cellId", "cellRadio", "readingTimeUtc", "cellChannel", "usualFirstSeen", "usualLastSeen"),
            f.keys.toList()
        )
        assertEquals("TAC", f["kind"]); assertEquals("40001", f["seen"]); assertEquals("40000", f["usual"])
        assertEquals(2_600, f["usualObservations"]); assertEquals(60, f["usualDays"]); assertEquals(3, f["seenObservations"])
        assertEquals(true, f["rfSettled"])
        assertEquals("2026-10-24 09:00:00", f["usualFirstSeen"]); assertEquals("2026-12-31 12:44:00", f["usualLastSeen"])
    }

    @Test fun `it names the cell and the time of the reading that produced it`() {
        val f = full.fields()
        assertEquals(listOf("214", "07", "40001", "8000001", "LTE", 1301),
            listOf(f["cellMcc"], f["cellMnc"], f["cellTac"], f["cellId"], f["cellRadio"], f["cellChannel"]))
        assertEquals("2026-09-21T14:13:20Z", f["readingTimeUtc"])
    }

    @Test fun `stored later, it says by how much`() {
        assertFalse("not stored yet: no delay", "storedDelayMs" in full.fields())
        assertEquals(6_000L, full.fields(storedAtWallMs = 1_790_000_006_000L)["storedDelayMs"])
        assertEquals("stored in the same cycle", 0L, full.fields(storedAtWallMs = 1_790_000_000_000L)["storedDelayMs"])
        assertEquals("a wall clock set back is not a negative delay", 0L, full.fields(storedAtWallMs = 1_000L)["storedDelayMs"])
    }

    @Test fun `the delay is measured on the monotonic clock, whatever the wall clock does`() {
        val e = full.copy(readingElapsedMs = 500_000L)
        // The wall clock was set back one hour between the reading and the sample.
        assertEquals(4_000L, e.fields(storedAtWallMs = 1_790_000_000_000L - 3_600_000L, storedAtElapsedMs = 504_000L)["storedDelayMs"])
        // Or forward.
        assertEquals(4_000L, e.fields(storedAtWallMs = 1_790_000_000_000L + 3_600_000L, storedAtElapsedMs = 504_000L)["storedDelayMs"])
        // Without a monotonic time on one of the two ends, the wall clock is what there is.
        assertEquals(6_000L, e.fields(storedAtWallMs = 1_790_000_006_000L)["storedDelayMs"])
        assertEquals(6_000L, full.fields(storedAtWallMs = 1_790_000_006_000L, storedAtElapsedMs = 504_000L)["storedDelayMs"])
        assertFalse("the monotonic time itself is not stored: it means nothing after a reboot", "readingElapsedMs" in e.fields(1L, 2L))
    }

    @Test fun `what is not known is left out, never written as a placeholder`() {
        val f = full.copy(cell = cell.copy(channel = null), usualFirstSeen = null, usualLastSeen = null).fields()
        assertFalse("cellChannel" in f); assertFalse("usualFirstSeen" in f); assertFalse("usualLastSeen" in f)
        assertEquals(0, full.copy(seenObservations = 0).fields()["seenObservations"])
    }

    @Test fun `the bar in force is stored too, and both checks share it`() {
        val f = full.copy(kind = IdentitySignalEvidence.Kind.BANDWIDTH_KHZ, seen = "5000", usual = "20000").fields()
        assertEquals(CellTacConsistency.MIN_OBSERVATIONS, f["minObservations"])
        assertEquals(CellTacConsistency.MIN_DAYS, f["minDays"])
        assertEquals(CellTacConsistency.MIN_OBSERVATIONS, CellBandwidthConsistency.MIN_OBSERVATIONS)
        assertEquals(CellTacConsistency.MIN_DAYS, CellBandwidthConsistency.MIN_DAYS)
        assertEquals("BANDWIDTH_KHZ", f["kind"])
    }

    @Test fun `only strings, numbers and booleans, so the sample stays plain JSON`() {
        assertTrue(full.fields(storedAtWallMs = 1_790_000_006_000L).values.all { it is String || it is Int || it is Long || it is Boolean })
    }
}
