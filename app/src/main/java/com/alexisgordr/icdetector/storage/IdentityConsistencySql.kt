package com.alexisgordr.icdetector.storage

/**
 * 3.2.1 (shadow) — Read-only queries behind [com.alexisgordr.icdetector.core.CellTacConsistency] and
 * [com.alexisgordr.icdetector.core.CellBandwidthConsistency], without Android: CellDbHelper runs
 * them and a test runs them on real SQLite. No table or column is added: both read `history`.
 *
 * Only settled rows count (`rf_settled` NULL, from before schema 27, or not 0): the mixed reading
 * after a cell change (#51) can carry the previous cell's fields and must not become a reference.
 * A day is the local date of the stored timestamp, as in Stable-Site.
 */
object IdentityConsistencySql {

    private const val SETTLED = "(rf_settled IS NULL OR rf_settled<>0)"

    /**
     * Per TAC: observations and distinct days of this Cell ID, MNC, MCC and radio.
     * Columns: tac, observations, days, first timestamp, last timestamp. Parameters: [tacArgs].
     */
    const val TAC_SIGHTINGS = "SELECT tac, COUNT(*), COUNT(DISTINCT substr(timestamp,1,10)), MIN(timestamp), MAX(timestamp) FROM history " +
        "WHERE cid=? AND mnc=? AND mcc=? AND radio=? AND tac IS NOT NULL AND $SETTLED GROUP BY tac"

    fun tacArgs(cellId: String, mnc: String, mcc: String, radio: String): Array<String> =
        arrayOf(cellId, mnc, mcc, radio)

    /**
     * Per bandwidth: observations and distinct days of this full identity on this channel.
     * Columns: bandwidth_khz, observations, days, first timestamp, last timestamp. Parameters: [bandwidthArgs].
     */
    const val BANDWIDTH_SIGHTINGS = "SELECT bandwidth_khz, COUNT(*), COUNT(DISTINCT substr(timestamp,1,10)), MIN(timestamp), MAX(timestamp) FROM history " +
        "WHERE cid=? AND mnc=? AND tac=? AND mcc=? AND radio=? AND arfcn=? AND bandwidth_khz IS NOT NULL AND $SETTLED " +
        "GROUP BY bandwidth_khz"

    fun bandwidthArgs(cellId: String, mnc: String, tac: String, mcc: String, radio: String, arfcn: Int): Array<String> =
        arrayOf(cellId, mnc, tac, mcc, radio, arfcn.toString())
}
