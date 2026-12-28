package com.alexisgordr.icdetector.core

/**
 * Keeps isolated GNSS jumps away from geographic heuristics without rejecting sustained
 * high-speed travel. Fast movement is provisional until a second, distinct fix confirms a
 * continuous trajectory. Re-reading the same cached fix never advances confirmation.
 *
 * 3.2.0 (#54) — THE HOLE THIS CLOSES. The "is this speed possible?" test measured the jump against
 * the last ACCEPTED fix, however old. Indoors the phone can go a long time without a fix good
 * enough to accept, so the allowed jump grew without limit: after 43 minutes, 129 km was "possible"
 * (180 km/h). Two confirmed alarms on the owner's phone (2026-11-11, 105 km; 2026-12-21, 129 km)
 * came from exactly that: one bogus fix, declared accuracy 38 m and 68 m, accepted at once.
 *
 * Now a jump is accepted on its own only when it is small ([unconfirmedJumpMeters], 2 km: the
 * smallest H11 threshold, so a smaller jump cannot fail H11 by itself) or when the reference is
 * recent ([recentReferenceMs], 2 min) and the speed is plausible. Anything else waits for a second,
 * distinct, coherent fix, exactly like fast travel always did. A lone outlier is forgotten as soon
 * as the next real fix lands back in the accepted area.
 *
 * And one physical fact: a serving cell does not cover 25 km. If the phone has not changed cell
 * since the reference fix and the candidate is farther than [sameCellJumpMeters], it needs
 * [sameCellConfirmations] distinct fixes spanning [sameCellSpanMs]. Never a permanent rejection:
 * if the reference itself were the wrong one, a permanent rule would lock the position forever.
 *
 * Times are whatever clock the caller uses for [Fix.timeMillis], as long as it is the same for all
 * fixes. The service passes the MONOTONIC time of each fix (3.2.0): with the civil clock, one fix
 * stamped in the future made every later real fix look older than the reference.
 */
class GpsFixContinuity(
    private val immediateSpeedKmh: Double = 180.0,
    private val maximumConfirmedSpeedKmh: Double = 400.0,
    private val confirmationsRequired: Int = 2,
    private val unconfirmedJumpMeters: Double = UNCONFIRMED_JUMP_M,
    private val recentReferenceMs: Long = RECENT_REFERENCE_MS,
    private val sameCellJumpMeters: Double = SAME_CELL_JUMP_M,
    private val sameCellConfirmations: Int = SAME_CELL_CONFIRMATIONS,
    private val sameCellSpanMs: Long = SAME_CELL_SPAN_MS
) {
    data class Fix(
        val latitude: Double,
        val longitude: Double,
        val timeMillis: Long,
        val accuracyMeters: Float
    )

    enum class Decision {
        /** Consistent with the reference, or confirmed by enough distinct fixes. */
        ACCEPTED,
        /** No reference to compare with (first fix ever, or after the history was cleared). */
        ACCEPTED_NO_REFERENCE,
        /** Not newer than the reference and outside its area: an old cached fix. */
        STALE_ELSEWHERE,
        /** A jump waiting for a second, distinct, coherent fix. */
        JUMP_UNCONFIRMED,
        /** A jump of more than [sameCellJumpMeters] with no cell change: waiting for more fixes. */
        JUMP_SAME_CELL;

        val accepted: Boolean get() = this == ACCEPTED || this == ACCEPTED_NO_REFERENCE
    }

    private data class Pending(val first: Fix, val latest: Fix, val confirmations: Int)

    private var pending: Pending? = null

    fun accept(reference: Fix?, candidate: Fix, sameCellSinceReference: Boolean = false): Boolean =
        evaluate(reference, candidate, sameCellSinceReference).accepted

    /**
     * [sameCellSinceReference]: the serving cell has not changed since [reference] was accepted.
     * False when unknown.
     */
    fun evaluate(reference: Fix?, candidate: Fix, sameCellSinceReference: Boolean = false): Decision {
        if (reference == null) {
            pending = null
            return Decision.ACCEPTED_NO_REFERENCE
        }

        val distanceFromReference = distanceMeters(reference, candidate)
        val referenceEnvelope = maxOf(100.0, (reference.accuracyMeters + candidate.accuracyMeters) * 2.0)
        if (candidate.timeMillis <= reference.timeMillis) {
            return if (distanceFromReference <= referenceEnvelope) Decision.ACCEPTED else Decision.STALE_ELSEWHERE
        }

        val millisFromReference = candidate.timeMillis - reference.timeMillis
        val speedFromReference = distanceFromReference / (millisFromReference / 1_000.0) * 3.6
        val plausibleSpeed = speedFromReference <= immediateSpeedKmh
        // Returning to the accepted area disproves an outstanding excursion immediately.
        val immediate = distanceFromReference <= referenceEnvelope ||
            (plausibleSpeed && (distanceFromReference <= unconfirmedJumpMeters || millisFromReference <= recentReferenceMs))
        if (immediate) {
            pending = null
            return Decision.ACCEPTED
        }

        val strict = sameCellSinceReference && distanceFromReference > sameCellJumpMeters
        val waiting = if (strict) Decision.JUMP_SAME_CELL else Decision.JUMP_UNCONFIRMED

        val current = pending
        if (current == null) {
            pending = Pending(candidate, candidate, 1)
            return waiting
        }

        // getLastKnownLocation may return the exact same fix repeatedly.
        if (candidate.timeMillis <= current.latest.timeMillis) return waiting

        val secondsFromPending = (candidate.timeMillis - current.latest.timeMillis) / 1_000.0
        val segmentDistance = distanceMeters(current.latest, candidate)
        val segmentSpeed = segmentDistance / secondsFromPending * 3.6
        val firstJump = distanceMeters(reference, current.first)
        val stillAwayFromReference = distanceFromReference >= firstJump * 0.5
        val accuracyAllowance = (current.latest.accuracyMeters + candidate.accuracyMeters) * 2.0
        val maximumSegment = maximumConfirmedSpeedKmh / 3.6 * secondsFromPending + accuracyAllowance
        val coherent = stillAwayFromReference && segmentDistance <= maximumSegment &&
            segmentSpeed <= maximumConfirmedSpeedKmh

        if (!coherent) {
            pending = Pending(candidate, candidate, 1)
            return waiting
        }

        val confirmations = current.confirmations + 1
        val enoughFixes = confirmations >= (if (strict) sameCellConfirmations else confirmationsRequired)
        val enoughTime = !strict || candidate.timeMillis - current.first.timeMillis >= sameCellSpanMs
        if (enoughFixes && enoughTime) {
            pending = null
            return Decision.ACCEPTED
        }
        pending = Pending(current.first, candidate, confirmations)
        return waiting
    }

    /** Forgets a jump that was waiting (history cleared, long loss of service). */
    fun reset() {
        pending = null
    }

    /** 3.1.0 (#47) — El haversine de [CellGeometry.distanceMeters], sin copia propia. */
    private fun distanceMeters(a: Fix, b: Fix): Double =
        CellGeometry.distanceMeters(a.latitude, a.longitude, b.latitude, b.longitude)

    companion object {
        /** Smallest H11 threshold (dense urban): below it a jump cannot fail H11 by itself. */
        const val UNCONFIRMED_JUMP_M = 2_000.0
        /** A reference this recent still vouches for a plausible speed (the fix age limit of the stream). */
        const val RECENT_REFERENCE_MS = 120_000L
        /** Largest H11 threshold (no neighbours): no serving cell covers more. */
        const val SAME_CELL_JUMP_M = 25_000.0
        const val SAME_CELL_CONFIRMATIONS = 3
        /** Two stream intervals (15 s each). */
        const val SAME_CELL_SPAN_MS = 30_000L

        /** Terminal lines (Spanish; TerminalLocalization translates them). Distances only, no position. */
        fun rejectionLine(decision: Decision, jumpMeters: Double): String? = when (decision) {
            Decision.JUMP_UNCONFIRMED -> "Fix GPS en espera: salto de ${kilometres(jumpMeters)} km sin confirmar por un segundo fix."
            Decision.JUMP_SAME_CELL -> "Fix GPS en espera: salto de ${kilometres(jumpMeters)} km sin cambio de celda."
            else -> null
        }

        private fun kilometres(meters: Double): String = String.format(java.util.Locale.ROOT, "%.1f", meters / 1_000.0)

        fun distanceMeters(a: Fix, b: Fix): Double =
            CellGeometry.distanceMeters(a.latitude, a.longitude, b.latitude, b.longitude)
    }
}
