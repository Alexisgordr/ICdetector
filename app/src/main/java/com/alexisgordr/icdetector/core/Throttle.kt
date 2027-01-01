package com.alexisgordr.icdetector.core

/**
 * 3.2.1 (#68, point 6) — "Not more often than every N ms", safe against a clock that goes back.
 *
 * The plain `now - last < interval` holds for as long as the clock is behind `last`: with the
 * phone's clock set back one hour, an action throttled to two seconds waited one hour. Here a clock
 * that went back counts as the interval having passed (one action too many, once), and "never
 * done" is null, not 0: on a monotonic clock 0 is a real instant, just after boot.
 */
object Throttle {
    fun due(nowMs: Long, lastMs: Long?, intervalMs: Long): Boolean =
        lastMs == null || nowMs < lastMs || nowMs - lastMs >= intervalMs
}
