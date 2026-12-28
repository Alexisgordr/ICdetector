package com.alexisgordr.icdetector.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 3.2.0 (#52) — Motion from the displacement in the 15-minute window. The cases of the issue: a stop
 * inside a trip, a long stay with noisy indoor fixes, one bad fix, too few fixes.
 */
class DisplacementMotionTest {
    private val minute = 60_000L
    private val lat0 = 42.827; private val lon0 = -1.646
    private val perMetre = 1.0 / 111_320.0
    private fun DisplacementMotion.at(tMs: Long, northM: Double = 0.0, accuracy: Float? = 15f) =
        observe(lat0 + northM * perMetre, lon0, tMs, accuracy)

    @Test fun `no fixes, or fewer than three, is UNKNOWN`() {
        val m = DisplacementMotion()
        assertEquals(ChurnMotion.UNKNOWN, m.classify(minute))
        m.at(1 * minute); m.at(9 * minute)
        assertEquals(ChurnMotion.UNKNOWN, m.classify(10 * minute))
        assertNull(m.displacementM(10 * minute))
    }

    @Test fun `a long stay at home with noisy indoor fixes is STILL`() {
        val m = DisplacementMotion()
        // One fix a minute, wandering up to 80 m around the same point.
        listOf(0.0, 60.0, -40.0, 80.0, 10.0, -70.0, 30.0, 0.0, 55.0, -20.0, 75.0, -60.0, 5.0).forEachIndexed { i, north -> m.at((i + 1) * minute, north, accuracy = 90f) }
        assertEquals(ChurnMotion.STILL, m.classify(13 * minute + 5_000))
        assertTrue(m.displacementM(13 * minute + 5_000)!! < DisplacementMotion.MOVING_ABOVE_M)
    }

    @Test fun `a stop inside a trip is MOVING - what one speed sample called STILL`() {
        val m = DisplacementMotion()
        // Ten minutes at 10 m/s, then standing at a bus stop for four minutes (speed 0).
        (1..10).forEach { m.at(it * minute, northM = it * 600.0) }
        (11..14).forEach { m.at(it * minute, northM = 6_000.0) }
        assertEquals(ChurnMotion.MOVING, m.classify(14 * minute + 1_000))
        // Only after most of the window in the same place does it become STILL again.
        (15..28).forEach { m.at(it * minute, northM = 6_000.0) }
        assertEquals(ChurnMotion.STILL, m.classify(28 * minute + 1_000))
    }

    @Test fun `leaving is seen with the second fix away, without waiting for half a window`() {
        val m = DisplacementMotion()
        (1..10).forEach { m.at(it * minute) }
        m.at(10 * minute + 20_000, northM = 400.0)
        assertEquals("one fix away could be a bad fix", ChurnMotion.STILL, m.classify(10 * minute + 21_000))
        m.at(10 * minute + 40_000, northM = 800.0)
        assertEquals(ChurnMotion.MOVING, m.classify(10 * minute + 41_000))
        // And at the very start of monitoring, three fixes that already span 300 m are enough.
        val start = DisplacementMotion()
        start.at(10_000); start.at(40_000, northM = 500.0); start.at(70_000, northM = 1_000.0)
        assertEquals(ChurnMotion.MOVING, start.classify(71_000))
    }

    @Test fun `one bogus fix 6 km away does not flip the state`() {
        val m = DisplacementMotion()
        (1..6).forEach { m.at(it * minute) }
        m.at(7 * minute, northM = 6_400.0)                    // the field jump of 2026-11-03
        (8..12).forEach { m.at(it * minute) }
        assertEquals(ChurnMotion.STILL, m.classify(12 * minute + 1_000))
    }

    @Test fun `STILL needs fixes over half the window and a recent one`() {
        val early = DisplacementMotion()
        listOf(0L, 20_000L, 40_000L, 60_000L).forEach { early.at(10_000 + it) }      // one minute of fixes
        assertEquals("fixes only in the first minute", ChurnMotion.UNKNOWN, early.classify(5 * minute))
        val stale = DisplacementMotion()
        (1..9).forEach { stale.at(it * minute) }
        assertEquals(ChurnMotion.STILL, stale.classify(9 * minute + 1_000))
        assertEquals("nothing for more than five minutes", ChurnMotion.UNKNOWN, stale.classify(14 * minute + 2_000))
        // Fixes older than the window are forgotten.
        assertEquals(ChurnMotion.UNKNOWN, stale.classify(40 * minute))
        assertNull(stale.displacementM(40 * minute))
    }

    @Test fun `imprecise, repeated, late and malformed fixes are not kept`() {
        val m = DisplacementMotion()
        assertFalse("worse than 100 m", m.at(minute, accuracy = 101f))
        assertFalse("no accuracy", m.at(minute, accuracy = null))
        assertFalse(m.at(minute, accuracy = Float.NaN))
        assertFalse(m.observe(Double.NaN, lon0, minute, 10f))
        assertFalse("no monotonic time", m.at(0))
        assertTrue(m.at(minute, accuracy = 100f))
        assertFalse("the same Location through the second listener", m.at(minute))
        assertFalse("an older callback arriving late", m.at(minute - 30_000))
        assertFalse("closer than 5 s", m.at(minute + 4_999))
        assertTrue(m.at(minute + 5_000))
    }

    @Test fun `a burst of fixes cannot outvote the window and the memory is bounded`() {
        val m = DisplacementMotion()
        (0 until 5_000).forEach { m.at(10_000L + it * 1_000L) }          // one fix a second for 83 minutes
        assertEquals(ChurnMotion.STILL, m.classify(10_000L + 5_000 * 1_000L))
        assertEquals(240, DisplacementMotion.MAX_FIXES)
    }

    @Test fun `reset forgets, and a restart of the clock does not keep future fixes`() {
        val m = DisplacementMotion()
        (1..10).forEach { m.at(it * minute) }
        m.reset()
        assertEquals(ChurnMotion.UNKNOWN, m.classify(10 * minute))
        (100..110).forEach { m.at(it * minute) }
        assertEquals("fixes stamped after now belong to another boot", ChurnMotion.UNKNOWN, m.classify(5 * minute))
    }

    @Test fun `robust displacement - median point and second largest distance`() {
        fun p(northM: Double) = (lat0 + northM * perMetre) to lon0
        assertEquals(0f, DisplacementMotion.robustDisplacement(emptyList()), 0f)
        assertEquals(0f, DisplacementMotion.robustDisplacement(listOf(p(0.0))), 0f)
        assertEquals(500f, DisplacementMotion.robustDisplacement(listOf(p(0.0), p(500.0))), 2f)
        assertEquals("one outlier is ignored", 10f, DisplacementMotion.robustDisplacement(listOf(p(0.0), p(10.0), p(0.0), p(9_000.0), p(-10.0))), 2f)
        assertEquals("two fixes away are not", 9_000f, DisplacementMotion.robustDisplacement(listOf(p(0.0), p(10.0), p(0.0), p(9_000.0), p(9_010.0))), 40f)
    }

    @Test fun `Stable-Site - one fix away or one fast sample does not make it MOVING, two do`() {
        fun fix(t: Long, northM: Double = 0.0, speed: Float = 0f) = MotionFix(lat0 + northM * perMetre, lon0, 1_000L + t, 10f, speed)
        val outlier = MotionClassifier()
        listOf(0L, 15_000L, 30_000L, 45_000L).forEach { outlier.observe(fix(it)) }
        assertEquals(MotionState.UNKNOWN, outlier.observe(fix(60_000, northM = 90.0)).state)       // 90 m: beyond the 40 m threshold
        listOf(75_000L, 90_000L, 105_000L).forEach { outlier.observe(fix(it)) }
        val after = outlier.observe(fix(120_000))
        assertEquals("the outlier neither restarted the window nor spoils its spread", MotionState.STATIC_CONFIRMED, after.state)
        assertEquals(MotionReason.STATIC, after.reason)

        val walking = MotionClassifier()
        walking.observe(fix(0)); walking.observe(fix(15_000, northM = 60.0))
        val second = walking.observe(fix(30_000, northM = 120.0))
        assertEquals(MotionState.MOVING, second.state)
        assertEquals(MotionReason.MOVEMENT_DISTANCE, second.reason)

        val spike = MotionClassifier()
        spike.observe(fix(0)); assertEquals(MotionState.UNKNOWN, spike.observe(fix(15_000, speed = 3f)).state)
        assertEquals("the next fix is slow again", MotionState.UNKNOWN, spike.observe(fix(30_000)).state)
        val driving = MotionClassifier()
        driving.observe(fix(0)); driving.observe(fix(15_000, northM = 10.0, speed = 3f))
        val fast = driving.observe(fix(30_000, northM = 20.0, speed = 3f))
        assertEquals(MotionState.MOVING, fast.state)
        assertEquals(MotionReason.MOVEMENT_SPEED, fast.reason)
        assertEquals("the speed carries on across the restarted window", MotionState.MOVING, driving.observe(fix(45_000, northM = 30.0, speed = 3f)).state)
    }

    @Test fun `the service feeds the classifier from the motion fixes and forgets it with the history`() {
        val service = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }
            .resolve("com/alexisgordr/icdetector/service/MiniICService.kt").readText()
        val feed = service.substringAfter("private fun observeMotionFix(location: Location) {").substringBefore("\n    }\n")
        assertTrue(feed.contains("displacementMotion.observe(\n            location.latitude, location.longitude, location.elapsedRealtimeNanos / 1_000_000L,\n            if (location.hasAccuracy()) location.accuracy else null\n        )"))
        assertTrue(feed.contains("stableSiteMotion.observe("))
        assertTrue(service.contains("cellChurn.reset()\n        displacementMotion.reset()"))
        assertFalse("no speed sample decides the motion of H17", service.contains("cellChurn.snapshot(deliveredAtElapsedMs, currentLocation"))
    }
}
