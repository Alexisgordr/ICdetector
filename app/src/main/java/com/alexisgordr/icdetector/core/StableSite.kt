package com.alexisgordr.icdetector.core

import kotlin.math.*

enum class MotionState { UNKNOWN, STATIC_CONFIRMED, MOVING }
/**
 * Why the classifier reached its state. 3.0 — POSITIONS_DISPERSED: the window already lasts the
 * required two minutes, but the fixes are spread beyond the static envelope; before, this was
 * reported as INSUFFICIENT_DURATION. Only the terminal log shows it; it is not stored.
 */
/**
 * 3.2.0 (#52, #55) — MOVING now says which branch decided it: [MOVEMENT_SPEED] (two fixes in a row at
 * 2.5 m/s or more) or [MOVEMENT_DISTANCE] (two fixes in a row away from the start of the window).
 * [MOVEMENT] remains for "slow speed seen, not static" and for rows written before 3.2.0.
 */
enum class MotionReason { FIRST_FIX, INSUFFICIENT_DURATION, ACCURACY_POOR, NO_RECENT_FIX, STATIC, MOVEMENT, POSITIONS_DISPERSED, MOVEMENT_SPEED, MOVEMENT_DISTANCE }
enum class StableSiteFeatureState { UNAVAILABLE, BOOTSTRAP, LEARNING, SHADOW_READY, ACTIVE }
enum class StableSiteNovelty { KNOWN_AT_SITE, SITE_NOVEL, GLOBALLY_NOVEL }
enum class NeighbourEvidenceCapability { FULL_NEIGHBOUR_IDENTITY, RF_NEIGHBOUR_ONLY, NO_NEIGHBOUR_DATA }

/** Local RF context, deliberately not a globally unique cellular identity. */
data class RfNeighbourFingerprint(
    val value: String,
    val radio: com.alexisgordr.icdetector.models.RadioTech,
    val arfcn: Int,
    val pci: Int
)

data class NeighbourDiagnostic(
    val raw: Int,
    val fullIdentity: Int,
    val rfOnly: Int,
    val withoutUsefulRf: Int
) {
    val capability: NeighbourEvidenceCapability get() = when {
        fullIdentity > 0 -> NeighbourEvidenceCapability.FULL_NEIGHBOUR_IDENTITY
        rfOnly > 0 -> NeighbourEvidenceCapability.RF_NEIGHBOUR_ONLY
        else -> NeighbourEvidenceCapability.NO_NEIGHBOUR_DATA
    }
}

object StableSiteNeighbourEvidence {
    // 3.0 (#22) — Mismos rangos que el resto de la app (RadioChannels). Android sí expone para GSM un
    // identificador físico, el BSIC (CellIdentityGsm.getBsic), pero esta app no lo lee ni lo usa
    // como PCI; sin él, una celda GSM no puede formar una huella RF.
    fun isValidArfcn(radio: com.alexisgordr.icdetector.models.RadioTech, value: Int): Boolean =
        radio != com.alexisgordr.icdetector.models.RadioTech.GSM && RadioChannels.isValidChannel(radio, value)

    fun isValidPhysicalId(radio: com.alexisgordr.icdetector.models.RadioTech, value: Int): Boolean =
        RadioChannels.isValidPhysicalId(radio, value)

    fun rfFingerprint(cell: com.alexisgordr.icdetector.models.CellData): RfNeighbourFingerprint? {
        if (cell.cellId != "N/A") return null
        val radio = cell.radioTech.takeIf { it != com.alexisgordr.icdetector.models.RadioTech.UNKNOWN } ?: return null
        val arfcn = cell.arfcn?.takeIf { isValidArfcn(radio, it) } ?: return null
        val pci = cell.pci?.takeIf { isValidPhysicalId(radio, it) } ?: return null
        return RfNeighbourFingerprint("RFCTX:v1:${radio.name}:$arfcn:$pci", radio, arfcn, pci)
    }

    fun diagnostic(neighbours: List<com.alexisgordr.icdetector.models.CellData>): NeighbourDiagnostic {
        val full = neighbours.count { it.cellId != "N/A" }
        val rf = neighbours.count { it.cellId == "N/A" && rfFingerprint(it) != null }
        return NeighbourDiagnostic(neighbours.size, full, rf, neighbours.size - full - rf)
    }
}

data class StableSiteMaturity(
    val state: StableSiteFeatureState,
    val capability: NeighbourEvidenceCapability,
    val reason: String
)

object StableSiteMaturityPolicy {
    // 3.0 — Umbrales con nombre (mismos valores y misma lógica que antes) para que la consulta de
    // Historial → Topología → Stable-Site muestre el progreso sin copiar las reglas en la interfaz.
    /** Días de servicio y estáticos por debajo de los cuales el sitio sigue en LEARNING. */
    const val LEARNING_SERVING_DAYS = 5
    const val LEARNING_STATIC_DAYS = 2
    /** Requisitos de ACTIVE (sitio maduro; no significa que se aplique ninguna protección). */
    const val ACTIVE_SERVING_DAYS = 7
    const val ACTIVE_STATIC_DAYS = 3
    const val ACTIVE_NEIGHBOUR_DAYS = 3
    const val ACTIVE_SERVING_OBSERVATIONS = 30

    fun evaluate(servingDays: Int, staticDays: Int, fullNeighbourDays: Int, rfNeighbourDays: Int, servingObservations: Int): StableSiteMaturity {
        val capability = when {
            fullNeighbourDays >= ACTIVE_NEIGHBOUR_DAYS -> NeighbourEvidenceCapability.FULL_NEIGHBOUR_IDENTITY
            rfNeighbourDays > 0 -> NeighbourEvidenceCapability.RF_NEIGHBOUR_ONLY
            fullNeighbourDays > 0 -> NeighbourEvidenceCapability.FULL_NEIGHBOUR_IDENTITY
            else -> NeighbourEvidenceCapability.NO_NEIGHBOUR_DATA
        }
        val neighbourReady = fullNeighbourDays >= ACTIVE_NEIGHBOUR_DAYS || rfNeighbourDays >= ACTIVE_NEIGHBOUR_DAYS
        val state = when {
            servingDays == 0 -> StableSiteFeatureState.BOOTSTRAP
            servingDays < LEARNING_SERVING_DAYS || staticDays < LEARNING_STATIC_DAYS -> StableSiteFeatureState.LEARNING
            servingDays < ACTIVE_SERVING_DAYS || staticDays < ACTIVE_STATIC_DAYS || !neighbourReady ||
                servingObservations < ACTIVE_SERVING_OBSERVATIONS -> StableSiteFeatureState.SHADOW_READY
            else -> StableSiteFeatureState.ACTIVE
        }
        val reason = when {
            state == StableSiteFeatureState.ACTIVE -> "MATURE_${capability.name}"
            servingDays < ACTIVE_SERVING_DAYS -> "NEEDS_SERVING_DAYS"
            staticDays < ACTIVE_STATIC_DAYS -> "NEEDS_STATIC_DAYS"
            servingObservations < ACTIVE_SERVING_OBSERVATIONS -> "NEEDS_SERVING_OBSERVATIONS"
            fullNeighbourDays in 1 until ACTIVE_NEIGHBOUR_DAYS -> "NEEDS_FULL_NEIGHBOUR_DAYS"
            rfNeighbourDays in 1 until ACTIVE_NEIGHBOUR_DAYS -> "NEEDS_RF_NEIGHBOUR_DAYS"
            !neighbourReady && capability == NeighbourEvidenceCapability.NO_NEIGHBOUR_DATA -> "NO_USABLE_NEIGHBOUR_DATA"
            else -> "MATURE"
        }
        return StableSiteMaturity(state, capability, reason)
    }
}

// Field rollout switch. v2.9.1 records wouldTrigger but does not freeze trust learning.
const val STABLE_SITE_ENFORCEMENT_ENABLED = false

/**
 * 3.0 — [elapsedRealtimeMs] is MONOTONIC time since boot (Location.elapsedRealtimeNanos / 1e6), the
 * same clock as SystemClock.elapsedRealtime. It keeps counting in deep sleep and is not affected by
 * civil-clock changes. It is only meaningful within one boot and is never persisted; civil time is
 * used only to name the day a row belongs to (recordStableSiteContext).
 */
data class MotionFix(val latitude: Double, val longitude: Double, val elapsedRealtimeMs: Long, val accuracyM: Float, val speedMps: Float?)
data class MotionEvidence(
    val state: MotionState,
    /**
     * Length in seconds of the classifier's CURRENT window of fixes (first to latest kept fix),
     * capped by the window size (about 3 minutes). It is not time spent static: motion.csv stores
     * the value of the last evaluation saved for that day and state (`duration_s`).
     */
    val durationSeconds: Long = 0,
    val accuracyM: Float? = null,
    val displacementM: Float? = null,
    val reason: MotionReason? = null
)

/**
 * Conservative rolling classifier driven only by distinct GNSS fixes.
 *
 * 3.0 — All times (fix order, freshness, durations) are monotonic elapsedRealtime milliseconds;
 * no civil (epoch) time enters here. The state lives only in memory, so a process restart starts
 * again from UNKNOWN and never reuses monotonic times from an earlier boot.
 */
class MotionClassifier(
    private val requiredStaticMs: Long = 120_000L,
    private val expectedFixIntervalMs: Long = 15_000L
) {
    private val fixes = ArrayDeque<MotionFix>()
    private val gracePeriodMs = expectedFixIntervalMs * 4
    private var lastAcceptedFixTime = Long.MIN_VALUE
    private var latest = MotionEvidence(MotionState.UNKNOWN, reason = MotionReason.NO_RECENT_FIX)
    // 3.2.0 (#52, #55) — One sample does not move the phone. Indoors a single fix can report a
    // speed of 2-3 m/s or land 60 m away; MOVING needs the same sign in two fixes in a row.
    private var previousFast = false
    private var previousFar = false

    /**
     * [nowElapsedMs] is SystemClock.elapsedRealtime at delivery. A fix older than the grace period
     * (a cached or late callback) or stamped in the future (a Location from an earlier boot, whose
     * monotonic time does not belong to this one) is not motion evidence and is ignored.
     */
    @Synchronized fun observe(fix: MotionFix, nowElapsedMs: Long = fix.elapsedRealtimeMs): MotionEvidence {
        if (fix.elapsedRealtimeMs > nowElapsedMs + FUTURE_TOLERANCE_MS || nowElapsedMs - fix.elapsedRealtimeMs > gracePeriodMs) return latest
        // A Location can arrive through both the continuous and one-shot listeners. It is
        // evidence only once, and an older callback must not rewind or inflate the window.
        if (fix.elapsedRealtimeMs <= lastAcceptedFixTime) return latest
        if (fix.elapsedRealtimeMs <= 0 || fix.accuracyM > MAX_ACCURACY_M || !fix.accuracyM.isFinite()) {
            if (lastAcceptedFixTime == Long.MIN_VALUE || fix.elapsedRealtimeMs - lastAcceptedFixTime > gracePeriodMs) forgetWindow()
            latest = MotionEvidence(MotionState.UNKNOWN, accuracyM = fix.accuracyM, reason = MotionReason.ACCURACY_POOR)
            return latest
        }
        if (lastAcceptedFixTime != Long.MIN_VALUE && fix.elapsedRealtimeMs - lastAcceptedFixTime > gracePeriodMs) forgetWindow()
        lastAcceptedFixTime = fix.elapsedRealtimeMs
        fixes.addLast(fix)
        while (fixes.isNotEmpty() && fix.elapsedRealtimeMs - fixes.first().elapsedRealtimeMs > requiredStaticMs + 60_000L) fixes.removeFirst()
        val first = fixes.first()
        val distance = distanceMeters(first.latitude, first.longitude, fix.latitude, fix.longitude)
        val duration = ((fix.elapsedRealtimeMs - first.elapsedRealtimeMs) / 1_000L).coerceAtLeast(0)
        val reliableSpeed = fix.speedMps?.takeIf { it.isFinite() && it >= 0f }
        val movementThreshold = max(40f, first.accuracyM + fix.accuracyM)
        val fastNow = reliableSpeed != null && reliableSpeed >= 2.5f
        val farNow = distance > movementThreshold
        val byDistance = farNow && previousFar
        val bySpeed = fastNow && previousFast
        previousFast = fastNow
        previousFar = farNow
        if (byDistance || bySpeed) {
            // The window restarts at this fix: "far from the start" starts again, the speed carries on.
            fixes.clear(); fixes.addLast(fix)
            previousFar = false
            latest = MotionEvidence(MotionState.MOVING, duration, fix.accuracyM, distance,
                if (byDistance) MotionReason.MOVEMENT_DISTANCE else MotionReason.MOVEMENT_SPEED)
            return latest
        }
        val envelope = max(25f, fixes.maxOf { it.accuracyM } * 1.5f)
        // 3.2.0 — With four fixes or more the spread ignores one outlier (the same measure as H17's
        // DisplacementMotion); with fewer, the largest distance from the first fix as before.
        val maxDistance = if (fixes.size >= ROBUST_MIN_FIXES) {
            DisplacementMotion.robustDisplacement(fixes.map { it.latitude to it.longitude })
        } else {
            fixes.maxOf { distanceMeters(first.latitude, first.longitude, it.latitude, it.longitude) }
        }
        val longEnough = duration * 1_000L >= requiredStaticMs
        val compact = maxDistance <= envelope
        val slowMovement = fixes.count { (it.speedMps ?: 0f) > 1.5f } >= 2
        val static = longEnough && compact && !slowMovement
        // 3.0 — The reason names the real cause (same conditions as before, only the label changes).
        val reason = when {
            static -> MotionReason.STATIC
            fixes.size == 1 -> MotionReason.FIRST_FIX
            !compact -> MotionReason.POSITIONS_DISPERSED
            slowMovement -> MotionReason.MOVEMENT
            else -> MotionReason.INSUFFICIENT_DURATION
        }
        latest = MotionEvidence(
            if (static) MotionState.STATIC_CONFIRMED else MotionState.UNKNOWN,
            duration, fix.accuracyM, maxDistance, reason
        )
        return latest
    }

    /** [nowElapsedMs]: SystemClock.elapsedRealtime. Deep sleep counts, so a long sleep expires the window. */
    @Synchronized fun current(nowElapsedMs: Long): MotionEvidence {
        if (lastAcceptedFixTime == Long.MIN_VALUE || nowElapsedMs - lastAcceptedFixTime > gracePeriodMs) {
            forgetWindow()
            latest = MotionEvidence(MotionState.UNKNOWN, reason = MotionReason.NO_RECENT_FIX)
        }
        return latest
    }
    private fun forgetWindow() {
        fixes.clear()
        previousFast = false
        previousFar = false
    }

    companion object {
        private const val MAX_ACCURACY_M = 50f
        private const val ROBUST_MIN_FIXES = 4
        /** Clock granularity between the Location stamp and the delivery read; not a new threshold. */
        private const val FUTURE_TOLERANCE_MS = 1_000L
        /** 3.1.0 (#47) — El haversine de [CellGeometry.distanceMeters]; antes tenía su propia copia. */
        fun distanceMeters(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Float =
            CellGeometry.distanceMeters(aLat, aLon, bLat, bLon).toFloat()
    }
}

/** 500 m Web-Mercator bucket, hashed before persistence to avoid exact-coordinate storage. */
object StableSiteKey {
    const val GRID_METERS = 500.0
    /** Four overlapping grids ensure that ordinary GNSS jitter cannot split every site view. */
    fun candidates(latitude: Double, longitude: Double): List<String> {
        val lat = latitude.coerceIn(-85.0, 85.0)
        val x = 6_378_137.0 * Math.toRadians(longitude)
        val y = 6_378_137.0 * ln(tan(Math.PI / 4 + Math.toRadians(lat) / 2))
        return listOf(0.0 to 0.0, GRID_METERS / 2 to 0.0, 0.0 to GRID_METERS / 2, GRID_METERS / 2 to GRID_METERS / 2)
            .mapIndexed { grid, (ox, oy) -> hash("v2:$grid:${floor((x + ox) / GRID_METERS).toLong()}:${floor((y + oy) / GRID_METERS).toLong()}") }
    }
    private fun hash(raw: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())
        return digest.take(10).joinToString("") { "%02x".format(it) }
    }
}

data class StableSiteEvidence(
    val siteKey: String?, val featureState: StableSiteFeatureState,
    val siteServingDays: Int = 0, val siteStaticDays: Int = 0, val siteNeighbourDays: Int = 0,
    val currentServingDays: Int = 0, val currentNeighbourDays: Int = 0,
    val currentSeenGlobally: Boolean = false, val previousServingDays: Int = 0,
    val motion: MotionEvidence = MotionEvidence(MotionState.UNKNOWN),
    val servingObservations: Int = 0,
    val previousIdentity: String? = null,
    val fullNeighbourDays: Int = siteNeighbourDays,
    val rfNeighbourDays: Int = 0,
    val neighbourCapability: NeighbourEvidenceCapability = if (siteNeighbourDays > 0) NeighbourEvidenceCapability.FULL_NEIGHBOUR_IDENTITY else NeighbourEvidenceCapability.NO_NEIGHBOUR_DATA,
    val maturityReason: String = "UNKNOWN",
    /** 3.2.0 (#55) — The candidate is a sibling sector of a cell established at the site (see StableSiteSiblings). */
    val siblingKnownAtSite: Boolean = false
)

data class StableSiteDecision(
    val featureState: StableSiteFeatureState = StableSiteFeatureState.UNAVAILABLE,
    val novelty: StableSiteNovelty = StableSiteNovelty.KNOWN_AT_SITE,
    val wouldTrigger: Boolean = false, val enforced: Boolean = false,
    val siteKey: String? = null, val reason: String = "NO_SITE_DATA",
    val evidence: StableSiteEvidence? = null,
    /** 3.0 — The open serving-change episode this evaluation was saved to, if any (see StableSiteNotices). */
    val episodeId: String? = null
)

/**
 * 3.0 — Result of observing the serving cell for episodes. [created] is true only in the cycle that
 * opened the episode, i.e. the cycle that saw the serving change happen.
 */
data class StableSiteEpisodeObservation(val episodeId: String?, val created: Boolean)

object StableSiteEvaluator {
    const val REASON_TRIGGER = "NEW_SERVING_WHILE_STATIC_AT_MATURE_SITE"
    const val REASON_SIBLING = "SIBLING_SECTOR_KNOWN_AT_SITE"
    fun evaluate(e: StableSiteEvidence, enforcementEnabled: Boolean = STABLE_SITE_ENFORCEMENT_ENABLED): StableSiteDecision {
        val novelty = when { e.currentServingDays >= 3 -> StableSiteNovelty.KNOWN_AT_SITE; e.currentSeenGlobally -> StableSiteNovelty.SITE_NOVEL; else -> StableSiteNovelty.GLOBALLY_NOVEL }
        val newWhileStatic = e.featureState in setOf(StableSiteFeatureState.SHADOW_READY, StableSiteFeatureState.ACTIVE) &&
            e.motion.state == MotionState.STATIC_CONFIRMED && e.previousServingDays >= 3 &&
            e.currentServingDays < 3 && e.currentNeighbourDays < 2
        // 3.2.0 (#55) — Another sector of an eNodeB established here is not a new cell at this site.
        val would = newWhileStatic && !e.siblingKnownAtSite
        val reason = when {
            would -> REASON_TRIGGER
            newWhileStatic -> REASON_SIBLING
            else -> "INSUFFICIENT_CONTEXT"
        }
        return StableSiteDecision(e.featureState, novelty, would, enforcementEnabled && would && e.featureState == StableSiteFeatureState.ACTIVE,
            e.siteKey, reason, e)
    }
}

/** Selects spatial context by maturity only. The verdict never influences canonical-site choice. */
object StableSiteCandidateSelector {
    fun select(candidates: List<StableSiteDecision>): StableSiteDecision? = candidates.maxWithOrNull(
        compareBy<StableSiteDecision> { it.featureState.ordinal }
            .thenBy { it.evidence?.siteServingDays ?: 0 }
            .thenBy { it.evidence?.siteStaticDays ?: 0 }
            .thenBy { it.evidence?.siteNeighbourDays ?: 0 }
            .thenBy { it.evidence?.servingObservations ?: 0 }
            .thenByDescending { it.siteKey ?: "" }
    )
}
