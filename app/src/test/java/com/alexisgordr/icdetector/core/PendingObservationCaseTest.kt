package com.alexisgordr.icdetector.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** 3.2.1 — The races between the cycle that sees a signal under test and the cycle that records it. */
class PendingObservationCaseTest {
    private fun evidence(cid: String, kind: IdentitySignalEvidence.Kind = IdentitySignalEvidence.Kind.TAC, at: Long = 0L) =
        IdentitySignalEvidence(kind, "40001", "40000", 2_600, 60, rfSettled = true,
            cell = IdentitySignalEvidence.Cell("214", "07", "40001", cid, "LTE", 1301), readingWallMs = at)

    @Test fun `nothing pending, nothing to open`() {
        val p = PendingObservationCase()
        assertNull(p.take(1_000L, settingEnabled = true))
        p.offer(emptyList(), 1_000L)
        assertTrue(p.isEmpty)
        assertNull(p.take(2_000L, true))
    }

    @Test fun `two discarded cycles with different signals - neither reason is lost or overwritten`() {
        val p = PendingObservationCase()
        p.offer(listOf(evidence("200")), 1_000L)
        p.offer(listOf(evidence("300", IdentitySignalEvidence.Kind.BANDWIDTH_KHZ)), 4_000L)
        assertEquals(listOf("200", "300"), p.take(7_000L, true)!!.map { it.cell.cellId })
    }

    @Test fun `the same signal seen twice is one reason, and the list is bounded`() {
        val p = PendingObservationCase()
        p.offer(listOf(evidence("200")), 1_000L); p.offer(listOf(evidence("200")), 2_000L)
        assertEquals(1, p.take(3_000L, true)!!.size)
        repeat(30) { p.offer(listOf(evidence("c$it")), 10_000L + it) }
        val all = p.take(11_000L, true)!!
        assertEquals(PendingObservationCase.MAX_PENDING, all.size)
        assertEquals("the first ones are the ones kept", "c0", all.first().cell.cellId)
    }

    @Test fun `expired requests do not take the place of a new one`() {
        val p = PendingObservationCase()
        repeat(PendingObservationCase.MAX_PENDING) { p.offer(listOf(evidence("old$it")), 1_000L) }
        // Full, and all of it too old by now: the new signal must still get in.
        p.offer(listOf(evidence("new")), 100_000L)
        assertEquals(listOf("new"), p.take(101_000L, true)!!.map { it.cell.cellId })
        // Full of recent ones: the limit still holds.
        val full = PendingObservationCase()
        repeat(PendingObservationCase.MAX_PENDING) { full.offer(listOf(evidence("a$it")), 1_000L) }
        full.offer(listOf(evidence("late")), 2_000L)
        assertEquals(PendingObservationCase.MAX_PENDING, full.take(3_000L, true)!!.size)
    }

    @Test fun `a request is consumed once`() {
        val p = PendingObservationCase()
        p.offer(listOf(evidence("200")), 1_000L)
        assertEquals(1, p.take(2_000L, true)!!.size)
        assertNull("the next cycle gets nothing", p.take(3_000L, true))
        assertTrue(p.isEmpty)
    }

    @Test fun `two cycles racing for the same request - exactly one gets it`() {
        repeat(200) {
            val p = PendingObservationCase()
            p.offer(listOf(evidence("200")), 1_000L)
            val got = AtomicInteger(0); val start = CountDownLatch(1); val pool = Executors.newFixedThreadPool(2)
            val tasks = (1..2).map { pool.submit { start.await(); if (p.take(2_000L, true) != null) got.incrementAndGet() } }
            start.countDown(); tasks.forEach { it.get() }; pool.shutdown()
            assertEquals(1, got.get())
        }
    }

    @Test fun `the setting turned off in between drops the request, and it does not come back`() {
        val p = PendingObservationCase()
        p.offer(listOf(evidence("200")), 1_000L)
        assertNull(p.take(2_000L, settingEnabled = false))
        assertNull("turned on again: the old request is gone", p.take(3_000L, settingEnabled = true))
    }

    @Test fun `a stop or a cleared history leaves nothing to record afterwards`() {
        val p = PendingObservationCase()
        p.offer(listOf(evidence("200")), 1_000L)
        p.clear()
        assertTrue(p.isEmpty)
        assertNull(p.take(2_000L, true))
    }

    @Test fun `a request older than the minute the recorder keeps is dropped`() {
        assertEquals(60_000L, PendingObservationCase.MAX_AGE_MS)
        val fresh = PendingObservationCase()
        fresh.offer(listOf(evidence("200")), 1_000L)
        assertEquals("exactly at the limit it is still inside the minute before", 1, fresh.take(61_000L, true)!!.size)
        val old = PendingObservationCase()
        old.offer(listOf(evidence("200")), 1_000L)
        assertNull(old.take(61_001L, true))
        assertNull("and it is gone, not kept for later", old.take(61_002L, true))
        // Each signal expires on its own: the old one goes, the recent one is kept.
        val mixed = PendingObservationCase()
        mixed.offer(listOf(evidence("200")), 1_000L); mixed.offer(listOf(evidence("300")), 50_000L)
        assertEquals(listOf("300"), mixed.take(62_000L, true)!!.map { it.cell.cellId })
        assertNull(mixed.take(62_001L, true))
        // Seeing the same signal again does not refresh its age.
        val again = PendingObservationCase()
        again.offer(listOf(evidence("200")), 1_000L); again.offer(listOf(evidence("200")), 59_000L)
        assertNull(again.take(62_000L, true))
        // After a take the clock starts again with the next signal.
        mixed.offer(listOf(evidence("400")), 100_000L)
        assertEquals(listOf("400"), mixed.take(101_000L, true)!!.map { it.cell.cellId })
    }
}
