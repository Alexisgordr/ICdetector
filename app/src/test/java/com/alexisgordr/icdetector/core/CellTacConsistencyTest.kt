package com.alexisgordr.icdetector.core

import com.alexisgordr.icdetector.core.CellTacConsistency.TacSighting
import com.alexisgordr.icdetector.core.CellTacConsistency.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 3.2.1 — The same cell under another tracking area. Invented identities. */
class CellTacConsistencyTest {

    private val home = TacSighting("40000", observations = 2_600, days = 60)
    private fun judge(tac: String, vararg seen: TacSighting, cellId: String = "8000001") =
        CellTacConsistency.evaluate(cellId, tac, seen.toList())

    @Test fun `a known cell under its own TAC is consistent`() {
        val r = judge("40000", home)
        assertEquals(Verdict.CONSISTENT, r.verdict)
        assertEquals("40000", r.establishedTac)
        assertFalse(r.anomalous)
    }

    @Test fun `everything copied but the TAC is reported on the first reading`() {
        // Devilray "UE-recovery": the real cell, another tracking area, never seen before.
        val r = judge("40001", home)
        assertEquals(Verdict.NEW_TAC_ON_KNOWN_CELL, r.verdict)
        assertEquals("40000", r.establishedTac)
        assertTrue(r.anomalous)
    }

    @Test fun `the copy is still reported while its TAC has little history`() {
        assertTrue(judge("40001", home, TacSighting("40001", 9, 5)).anomalous)
        assertTrue(judge("40001", home, TacSighting("40001", 500, 1)).anomalous)
    }

    @Test fun `a cell never seen has no reference`() {
        val r = judge("40001")
        assertEquals(Verdict.NO_REFERENCE, r.verdict)
        assertNull(r.establishedTac)
        assertFalse(r.anomalous)
    }

    @Test fun `a TAC seen in passing is nobody's reference`() {
        assertEquals(Verdict.NO_REFERENCE, judge("40001", TacSighting("40000", 9, 4)).verdict)
        assertEquals(Verdict.NO_REFERENCE, judge("40001", TacSighting("40000", 300, 1)).verdict)
        assertEquals(Verdict.CONSISTENT, judge("40000", TacSighting("40000", 10, 2)).verdict)
        assertTrue(judge("40001", TacSighting("40000", 10, 2)).anomalous)
    }

    @Test fun `a cell the operator moved stops being reported once the new TAC is established`() {
        val r = judge("40001", home, TacSighting("40001", 10, 2))
        assertEquals(Verdict.BOTH_ESTABLISHED, r.verdict)
        assertEquals("40000", r.establishedTac)
        assertFalse(r.anomalous)
        // And going back to the old one is not reported either.
        assertEquals(Verdict.BOTH_ESTABLISHED, judge("40000", home, TacSighting("40001", 10, 2)).verdict)
    }

    @Test fun `an unknown TAC or Cell ID is never judged`() {
        for (unknown in listOf("N/A", "", "  ", " N/A ")) {
            assertEquals(Verdict.NOT_APPLICABLE, judge(unknown, home).verdict)
            assertEquals(Verdict.NOT_APPLICABLE, judge("40001", home, cellId = unknown).verdict)
        }
    }

    @Test fun `an unknown TAC in the history is not a reference and not a second TAC`() {
        assertEquals(Verdict.NO_REFERENCE, judge("40000", TacSighting("N/A", 900, 30)).verdict)
        assertEquals(Verdict.CONSISTENT, judge("40000", home, TacSighting("N/A", 900, 30)).verdict)
    }

    @Test fun `entries for the same TAC add up and spaces do not make another TAC`() {
        val r = judge(" 40000 ", TacSighting("40000", 6, 2), TacSighting("40000 ", 4, 1))
        assertEquals(Verdict.CONSISTENT, r.verdict)
        // Days do not add up: 1 + 1 could be the same day twice.
        assertEquals(Verdict.NO_REFERENCE, judge("40001", TacSighting("40000", 6, 1), TacSighting("40000", 6, 1)).verdict)
    }

    @Test fun `the reference is the established TAC with most observations`() {
        val r = judge("40002", TacSighting("40001", 50, 3), home)
        assertEquals("40000", r.establishedTac)
        assertEquals("and the result says how much history backs it", 2_600 to 60, r.establishedObservations to r.establishedDays)
        assertEquals(0 to 0, judge("40001").let { it.establishedObservations to it.establishedDays })
        assertTrue(r.anomalous)
    }

    @Test fun `the result says how far the new TAC is from being accepted and since when the usual one is known`() {
        val known = TacSighting("40000", 2_600, 60, firstSeen = "2026-10-24 09:00:00", lastSeen = "2026-12-31 12:44:00")
        val r = judge("40001", known, TacSighting("40001", 4, 1, "2026-12-31 13:00:00", "2026-12-31 13:10:00"))
        assertTrue(r.anomalous)
        assertEquals(4, r.currentObservations)
        assertEquals("2026-10-24 09:00:00" to "2026-12-31 12:44:00", r.establishedFirstSeen to r.establishedLastSeen)
        assertEquals("never seen before", 0, judge("40001", known).currentObservations)
        assertEquals(2_600, judge("40000", known).currentObservations)
        // Entries for the same TAC: the earliest first and the latest last.
        val split = judge("40001", TacSighting("40000", 6, 2, "2026-11-02 00:00:00", "2026-11-03 00:00:00"), TacSighting("40000", 6, 2, "2026-11-01 00:00:00", "2026-11-02 00:00:00"))
        assertEquals("2026-11-01 00:00:00" to "2026-11-03 00:00:00", split.establishedFirstSeen to split.establishedLastSeen)
    }

    @Test fun `negative counts from a broken row are not history`() {
        assertEquals(Verdict.NO_REFERENCE, judge("40001", TacSighting("40000", -5, 9)).verdict)
    }
}
