package com.alexisgordr.icdetector.core

/**
 * 3.2.0 (#55) — An episode that starts indoors can still be notified.
 *
 * The silent notice of Stable-Site is armed only in the cycle that opens the episode, and only if
 * that cycle has a site key, which needs a fix of 50 m or better. At home about 60 % of the readings
 * have no such fix, so most episodes that start indoors could never notify, even when a precise fix
 * arrived a minute later at the same place.
 *
 * This remembers an episode opened WITHOUT a site key together with the imprecise fix it had, and
 * arms the notice later if, with the same episode still open and within [WINDOW_MS]:
 *  - the cycle now has a site key and the site is ACTIVE (mature), and
 *  - the precise fix lies inside the error circle of the starting fix (distance no larger than the
 *    sum of both accuracies): it is the same place, seen better.
 * A precise fix somewhere else, another episode, the end of the episode or the end of the window
 * forget it. Arming is not notifying: [StableSiteNotices.decide] still requires the trigger, the
 * mature site and the phone confirmed static at that moment.
 *
 * Memory only, on purpose: a process restart loses at most one late notice. Monotonic times.
 */
internal class StableSiteLateStart {
    private data class Start(val episodeId: String, val atElapsedMs: Long, val fix: ObservedFix)

    private var start: Start? = null

    /**
     * Once per analysed reading with a serving cell. Returns the episode to arm, or null.
     * [fix] is the position of this reading (any accuracy), [site] its Stable-Site decision.
     */
    @Synchronized
    fun onObservation(observation: StableSiteEpisodeObservation, site: StableSiteDecision, fix: ObservedFix?, nowElapsedMs: Long): String? {
        if (observation.created) {
            val accuracy = fix?.accuracyM
            start = if (site.siteKey == null && observation.episodeId != null && fix != null &&
                accuracy != null && accuracy.isFinite() && accuracy <= MAX_START_ACCURACY_M
            ) Start(observation.episodeId, nowElapsedMs, fix) else null
            return null
        }
        val waiting = start ?: return null
        if (observation.episodeId != waiting.episodeId || nowElapsedMs - waiting.atElapsedMs > WINDOW_MS || nowElapsedMs < waiting.atElapsedMs) {
            start = null
            return null
        }
        if (site.siteKey == null) return null                 // still no precise fix: keep waiting
        start = null                                           // a precise fix decides, either way
        val accuracy = fix?.accuracyM ?: return null
        val startAccuracy = waiting.fix.accuracyM ?: return null
        if (site.featureState != StableSiteFeatureState.ACTIVE) return null
        val distance = CellGeometry.distanceMeters(waiting.fix.latitude, waiting.fix.longitude, fix.latitude, fix.longitude)
        return waiting.episodeId.takeIf { distance <= startAccuracy + accuracy }
    }

    @Synchronized
    fun reset() { start = null }

    companion object {
        const val WINDOW_MS = 5L * 60L * 1000L
        /** A starting fix worse than the 500 m site grid says nothing about which site it was. */
        const val MAX_START_ACCURACY_M = 500f
    }
}
