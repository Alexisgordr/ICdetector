package com.alexisgordr.icdetector.core

/**
 * 3.2.0 (#52) — Is the phone moving? Answered from how far it went in the last minutes, not from
 * the speed of its last GPS fix.
 *
 * Until 3.1.8 H17 read one speed sample: 2.5 m/s or more was MOVING, anything else STILL. A stop
 * during a trip (traffic light, bus stop) was STILL although the phone had crossed several cells in
 * the last 15 minutes, which is exactly the pattern H17 looks for. In the field data 64 % of the
 * "still, 5 or more cells" rows had moved more than 300 m inside the window.
 *
 * Now the fixes of the window are kept (accuracy of [maxAccuracyM] or better, monotonic time) and
 * the state is:
 *  - MOVING  when the displacement is above [movingAboveM];
 *  - STILL   when it is not, the fixes cover at least half the window and the last one is recent;
 *  - UNKNOWN otherwise (few fixes, fixes only at the start, none lately). Indoors, where most fixes
 *    are worse than 100 m, UNKNOWN is the honest answer.
 *
 * DISPLACEMENT is the second-largest distance between a fix and the median point of the window
 * ([robustDisplacement]). The median point does not move with one outlier, and taking the second
 * largest distance ignores that outlier: one bogus fix (#54) cannot flip the state, two fixes away
 * can. A phone that left and stopped keeps its earlier fixes in the window, so it stays MOVING
 * until it has been in one place for most of the window.
 *
 * Pure and synchronised: fed from the location callbacks, read from the analysis.
 */
internal class DisplacementMotion(
    private val windowMs: Long = CellChurn.WINDOW_MS,
    private val maxAccuracyM: Float = MAX_ACCURACY_M,
    private val movingAboveM: Float = MOVING_ABOVE_M
) {
    private data class Fix(val latitude: Double, val longitude: Double, val elapsedMs: Long)

    private val fixes = ArrayDeque<Fix>()

    /** One fix. Returns true if it was kept. [elapsedMs] is the monotonic time of the FIX, not of its delivery. */
    @Synchronized
    fun observe(latitude: Double, longitude: Double, elapsedMs: Long, accuracyM: Float?): Boolean {
        if (elapsedMs <= 0L || !latitude.isFinite() || !longitude.isFinite()) return false
        if (accuracyM == null || !accuracyM.isFinite() || accuracyM < 0f || accuracyM > maxAccuracyM) return false
        // The same Location arrives through two listeners, and an older callback can arrive late:
        // each instant counts once and time never goes back. Fixes closer than MIN_SPACING_MS add
        // nothing to a 15-minute question and would let a burst outvote the rest of the window.
        val last = fixes.lastOrNull()
        if (last != null && elapsedMs - last.elapsedMs < MIN_SPACING_MS) return false
        fixes.addLast(Fix(latitude, longitude, elapsedMs))
        while (fixes.size > MAX_FIXES) fixes.removeFirst()
        return true
    }

    @Synchronized
    fun classify(nowMs: Long): ChurnMotion {
        prune(nowMs)
        if (fixes.size < MIN_FIXES) return ChurnMotion.UNKNOWN
        val displacement = robustDisplacement(fixes.map { it.latitude to it.longitude })
        if (displacement > movingAboveM) return ChurnMotion.MOVING
        val covered = fixes.last().elapsedMs - fixes.first().elapsedMs
        val lastAge = nowMs - fixes.last().elapsedMs
        return if (covered >= windowMs / 2 && lastAge <= windowMs / 3) ChurnMotion.STILL else ChurnMotion.UNKNOWN
    }

    /** Displacement of the current window in metres, or null with fewer than [MIN_FIXES] fixes. For the terminal. */
    @Synchronized
    fun displacementM(nowMs: Long): Float? {
        prune(nowMs)
        return if (fixes.size < MIN_FIXES) null else robustDisplacement(fixes.map { it.latitude to it.longitude })
    }

    @Synchronized
    fun reset() = fixes.clear()

    private fun prune(nowMs: Long) {
        while (fixes.isNotEmpty() && (nowMs - fixes.first().elapsedMs > windowMs || fixes.first().elapsedMs > nowMs + FUTURE_TOLERANCE_MS)) fixes.removeFirst()
    }

    companion object {
        const val MAX_ACCURACY_M = 100f
        /** The cut of the field analysis in #52: three times the accuracy limit. */
        const val MOVING_ABOVE_M = 300f
        const val MIN_FIXES = 3
        const val MIN_SPACING_MS = 5_000L
        const val MAX_FIXES = 240
        private const val FUTURE_TOLERANCE_MS = 1_000L

        /**
         * Second-largest distance (metres) from the median point of [points] (latitude to longitude).
         * With one point, 0; with two, the distance between them (no outlier can be told apart).
         */
        fun robustDisplacement(points: List<Pair<Double, Double>>): Float {
            if (points.size < 2) return 0f
            if (points.size == 2) {
                return CellGeometry.distanceMeters(points[0].first, points[0].second, points[1].first, points[1].second).toFloat()
            }
            val lat = median(points.map { it.first })
            val lon = median(points.map { it.second })
            val distances = points.map { CellGeometry.distanceMeters(lat, lon, it.first, it.second).toFloat() }.sortedDescending()
            return distances[1]
        }

        private fun median(values: List<Double>): Double {
            val sorted = values.sorted()
            val mid = sorted.size / 2
            return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2.0
        }
    }
}
