package com.alexisgordr.icdetector.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GpsFixContinuityTest {
    private fun fix(lat: Double, lon: Double, seconds: Long, accuracy: Float = 20f) =
        GpsFixContinuity.Fix(lat, lon, seconds * 1_000L, accuracy)

    @Test
    fun `isolated 18 km excursion from forensic case is rejected`() {
        val gate = GpsFixContinuity()
        val home = fix(42.826849152334034, -1.6458487138152122, 0)
        val outlier = fix(42.74115408305079, -1.8401442468166351, 350, 69.38776f)
        val backHome = fix(42.82696830108762, -1.6458604484796524, 511)

        assertFalse(gate.accept(home, outlier))
        assertTrue(gate.accept(home, backHome))
    }

    @Test
    fun `cached outlier cannot confirm itself`() {
        val gate = GpsFixContinuity()
        val home = fix(42.826849, -1.645849, 0)
        val outlier = fix(42.741154, -1.840144, 350, 69f)

        assertFalse(gate.accept(home, outlier))
        assertFalse(gate.accept(home, outlier))
        assertFalse(gate.accept(home, outlier))
    }

    @Test
    fun `two distinct coherent fixes allow high speed train`() {
        val gate = GpsFixContinuity()
        val reference = fix(42.826849, -1.645849, 0)
        val trainFirst = fix(42.826849, -1.560800, 100)
        val trainSecond = fix(42.826849, -1.552300, 110)

        assertFalse(gate.accept(reference, trainFirst))
        assertTrue(gate.accept(reference, trainSecond))
    }

    @Test
    fun `ordinary road movement remains immediate`() {
        val gate = GpsFixContinuity()
        val reference = fix(42.826849, -1.645849, 0)
        val road = fix(42.826849, -1.628000, 60)

        assertTrue(gate.accept(reference, road))
    }

    // ------------------------------------------------------------------ 3.2.0 (#54)

    private val home = fix(42.827, -1.646, 0, 30f)
    private val minutes = 60L

    /** A point [km] kilometres north of home. */
    private fun north(km: Double, seconds: Long, accuracy: Float = 40f) = fix(42.827 + km / 111.195, -1.646, seconds, accuracy)

    @Test
    fun `the two field alarms - a far fix after a long time indoors is not accepted`() {
        // 2026-11-11: about 105 km, declared accuracy 38 m. 2026-12-21: 129 km, 68 m, 43 min after
        // the last accepted fix. At 180 km/h both were "possible", and were accepted at once.
        listOf(105.0 to 40 * minutes, 129.0 to 43 * minutes).forEach { (km, after) ->
            val gate = GpsFixContinuity()
            val bogus = north(km, after, 68f)
            assertEquals(GpsFixContinuity.Decision.JUMP_UNCONFIRMED, gate.evaluate(home, bogus))
            assertFalse("the same fix read again in the next cycles", gate.accept(home, bogus))
            assertFalse(gate.accept(home, bogus))
            // The next real fix is at home: accepted, and the outlier is forgotten.
            assertTrue(gate.accept(home, fix(42.8271, -1.6461, after + 15)))
        }
    }

    @Test
    fun `the smaller field jumps are not accepted either`() {
        // 6.4 km after 5 min (2026-11-03), 12 km (2026-11-30), 38 km (2026-12-19).
        listOf(6.4 to 5 * minutes, 12.0 to 20 * minutes, 38.0 to 30 * minutes).forEach { (km, after) ->
            assertFalse("$km km", GpsFixContinuity().accept(home, north(km, after, 66f)))
        }
    }

    @Test
    fun `a small jump is accepted however old the reference is`() {
        assertTrue(GpsFixContinuity().accept(home, north(1.9, 6 * 60 * minutes)))
        assertEquals(GpsFixContinuity.Decision.ACCEPTED, GpsFixContinuity().evaluate(home, north(0.05, 10)))
    }

    @Test
    fun `with a recent reference a plausible speed is still enough`() {
        // 4 km in 100 s is 144 km/h: a motorway with fixes two minutes apart at most.
        assertTrue(GpsFixContinuity().accept(home, north(4.0, 100)))
        // The same 4 km with a reference of five minutes ago needs a second fix.
        assertFalse(GpsFixContinuity().accept(home, north(4.0, 5 * minutes)))
        // Boundary of "recent": 120 s.
        assertTrue(GpsFixContinuity().accept(home, north(3.0, 120)))
        assertFalse(GpsFixContinuity().accept(home, north(3.0, 121)))
    }

    @Test
    fun `real travel after a long gap is accepted with the second fix`() {
        // Car leaves a garage: first fix 8 km from the last one, 20 min later; then 15 s more of road.
        val gate = GpsFixContinuity()
        assertFalse(gate.accept(home, north(8.0, 20 * minutes)))
        assertTrue(gate.accept(home, north(8.4, 20 * minutes + 15)))
    }

    @Test
    fun `a second fix that jumps elsewhere does not confirm the first`() {
        val gate = GpsFixContinuity()
        assertFalse(gate.accept(home, north(50.0, 30 * minutes)))
        // 60 km further in 15 s: not a trajectory. It becomes the new candidate.
        assertFalse(gate.accept(home, north(110.0, 30 * minutes + 15)))
        // And a third one next to the second does confirm that one.
        assertTrue(gate.accept(home, north(110.3, 30 * minutes + 30)))
    }

    @Test
    fun `without a cell change a jump of more than 25 km needs three fixes over 30 s`() {
        val gate = GpsFixContinuity()
        val t = 30 * minutes
        assertEquals(GpsFixContinuity.Decision.JUMP_SAME_CELL, gate.evaluate(home, north(40.0, t), sameCellSinceReference = true))
        assertFalse("two fixes are not enough", gate.accept(home, north(40.1, t + 15), sameCellSinceReference = true))
        assertTrue("three fixes spanning 30 s", gate.accept(home, north(40.2, t + 30), sameCellSinceReference = true))
    }

    @Test
    fun `three fixes in less than 30 s do not pass the same-cell rule`() {
        val gate = GpsFixContinuity()
        val t = 30 * minutes
        assertFalse(gate.accept(home, north(40.0, t), true))
        assertFalse(gate.accept(home, north(40.05, t + 5), true))
        assertFalse("three fixes, 10 s", gate.accept(home, north(40.1, t + 10), true))
        assertTrue("the span is reached", gate.accept(home, north(40.3, t + 31), true))
    }

    @Test
    fun `the same-cell rule does not apply below 25 km or after a cell change`() {
        val t = 30 * minutes
        val near = GpsFixContinuity()
        assertEquals(GpsFixContinuity.Decision.JUMP_UNCONFIRMED, near.evaluate(home, north(20.0, t), sameCellSinceReference = true))
        assertTrue(near.accept(home, north(20.2, t + 15), sameCellSinceReference = true))
        val changed = GpsFixContinuity()
        assertFalse(changed.accept(home, north(40.0, t), sameCellSinceReference = false))
        assertTrue(changed.accept(home, north(40.2, t + 15), sameCellSinceReference = false))
    }

    @Test
    fun `no reference - accepted, and told apart`() {
        val decision = GpsFixContinuity().evaluate(null, north(500.0, 0))
        assertEquals(GpsFixContinuity.Decision.ACCEPTED_NO_REFERENCE, decision)
        assertTrue(decision.accepted)
        assertTrue(GpsFixContinuity.Decision.ACCEPTED.accepted)
        listOf(GpsFixContinuity.Decision.STALE_ELSEWHERE, GpsFixContinuity.Decision.JUMP_UNCONFIRMED, GpsFixContinuity.Decision.JUMP_SAME_CELL)
            .forEach { assertFalse(it.name, it.accepted) }
    }

    @Test
    fun `a fix that is not newer than the reference is accepted only in its area`() {
        val reference = fix(42.827, -1.646, 100)
        assertEquals(GpsFixContinuity.Decision.ACCEPTED, GpsFixContinuity().evaluate(reference, fix(42.827, -1.646, 100)))
        assertEquals(GpsFixContinuity.Decision.ACCEPTED, GpsFixContinuity().evaluate(reference, fix(42.8271, -1.6461, 40)))
        assertEquals(GpsFixContinuity.Decision.STALE_ELSEWHERE, GpsFixContinuity().evaluate(reference, north(30.0, 40)))
    }

    @Test
    fun `monotonic times - a real fix is never older than an earlier one`() {
        // The service now passes the monotonic time of each fix. With the civil clock, a reference
        // stamped one hour in the future made this later fix "older" and rejected it for an hour.
        val reference = fix(42.827, -1.646, 1_000)
        assertTrue(GpsFixContinuity().accept(reference, north(0.3, 1_015)))
    }

    @Test
    fun `reset forgets a waiting jump`() {
        val gate = GpsFixContinuity()
        assertFalse(gate.accept(home, north(50.0, 30 * minutes)))
        gate.reset()
        // Without the reset this second fix would confirm the first.
        assertFalse(gate.accept(home, north(50.2, 30 * minutes + 15)))
    }

    @Test
    fun `rejection lines give the distance and nothing else`() {
        assertEquals("Fix GPS en espera: salto de 129.0 km sin confirmar por un segundo fix.",
            GpsFixContinuity.rejectionLine(GpsFixContinuity.Decision.JUMP_UNCONFIRMED, 129_000.0))
        assertEquals("Fix GPS en espera: salto de 40.3 km sin cambio de celda.",
            GpsFixContinuity.rejectionLine(GpsFixContinuity.Decision.JUMP_SAME_CELL, 40_260.0))
        listOf(GpsFixContinuity.Decision.ACCEPTED, GpsFixContinuity.Decision.ACCEPTED_NO_REFERENCE, GpsFixContinuity.Decision.STALE_ELSEWHERE)
            .forEach { assertNull(GpsFixContinuity.rejectionLine(it, 5_000.0)) }
        assertEquals(129_000.0, GpsFixContinuity.distanceMeters(home, north(129.0, 0)), 300.0)
    }

    @Test
    fun `thresholds are the H11 ones`() {
        assertEquals(2_000.0, GpsFixContinuity.UNCONFIRMED_JUMP_M, 0.0)
        assertEquals(25_000.0, GpsFixContinuity.SAME_CELL_JUMP_M, 0.0)
        assertEquals(120_000L, GpsFixContinuity.RECENT_REFERENCE_MS)
        assertEquals(3, GpsFixContinuity.SAME_CELL_CONFIRMATIONS)
        assertEquals(30_000L, GpsFixContinuity.SAME_CELL_SPAN_MS)
    }
}
