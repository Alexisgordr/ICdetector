package com.alexisgordr.icdetector.core

/**
 * 3.2.0 — Recent powers of the serving cell, for the "signal was falling" exemption of H14.
 *
 * H14 does not fail when the signal had been dropping step by step before the change to a low band
 * (driving into a garage). The service kept the last six powers of "the serving cell", whichever
 * cell that was. With the phone bounced between a -80 cell and a -70 cell the list read
 * -70, -80, -70, -80, and the trend took that for a fall: from the third bounce on H14 was exempt
 * (found with the environment bench, #56). A transmitter that provokes ping-pong hid its own
 * downgrade.
 *
 * The trend that matters is the one of the cell being LEFT. [beforeChange] gives only the trailing
 * run of readings of one same cell: after a handover, the readings of the previous cell; with
 * alternation, a single value, which is not a trend.
 */
class PowerTrend(private val capacity: Int = CAPACITY) {
    private val readings = ArrayDeque<Pair<String, Int>>()

    /** A published reading of the serving cell [identity] (full identity). Invalid powers are skipped. */
    @Synchronized
    fun record(identity: String, dbm: Int) {
        if (dbm == Int.MAX_VALUE || dbm == -999) return
        readings.addLast(identity to dbm)
        while (readings.size > capacity) readings.removeFirst()
    }

    /**
     * Powers of the last recorded cell, oldest first: what the analysis of the NEXT reading needs
     * (that next reading is the one that may be a handover).
     */
    @Synchronized
    fun beforeChange(): List<Int> {
        val lastIdentity = readings.lastOrNull()?.first ?: return emptyList()
        return readings.toList().takeLastWhile { it.first == lastIdentity }.map { it.second }
    }

    @Synchronized
    fun clear() = readings.clear()

    companion object {
        /** As before: the last six registered powers. */
        const val CAPACITY = 6
    }
}
