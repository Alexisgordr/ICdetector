package com.alexisgordr.icdetector.storage

/**
 * 3.2.0 — Migration to schema 27. Additive: one column in `history`, and two one-off repairs of
 * rows written by earlier versions. No row is deleted. The second repair does clear the
 * coordinates of a few rows, and that cannot be undone (see its limits below).
 *
 *  - `rf_settled` (#51): 1 = the PCI, channel and power of the row were confirmed by a second equal
 *    reading (or the pair was already known for the cell); 0 = the row is the first reading after a
 *    cell or RF change and was NOT confirmed (see core/RfSettleGate); NULL = row written before
 *    schema 27. Rules that learn RF from the history read only rows that are not 0 ([SETTLED_SQL]).
 *    The row itself stays: its time, Cell ID, position and churn are valid.
 *
 * REPAIR 1 ([FLAG_LEGACY_MIXED]) — Rows of earlier versions that show the pattern of the mixed
 * reading are flagged 0: the first row of a visit to a cell (the row before it, in time, belongs to
 * another cell) whose (channel, PCI) pair equals the pair of that previous row and never appears in
 * a row of the same cell that is NOT the first of a visit. A pair the cell also shows in the middle
 * of a stay is its own and is left alone. Without this, H15 and local trust would keep judging
 * against the polluted rows until they aged out (30 and 90 days).
 *
 * REPAIR 2 ([NULL_ISOLATED_POSITIONS], #54) — The stored trace of a bogus GPS fix that 3.2.0 no
 * longer accepts loses its coordinates (and their accuracy); the row itself stays. Among the rows
 * that have a position, in time order, it is one row, or two rows in a row with the same position
 * (the same fix written in two cycles, as in the two field alarms), that are
 *  - far from the located row before and from the located row after,
 *  - while those two are next to each other, and
 *  - written on a cell that has at least three located rows next to the row before: the phone was
 *    on a cell it knows at the place it left and came back to. One cell cannot be served at both
 *    places, so the position is the odd one out; it is the premise of H11 itself.
 * Distances are compared in degrees (no trigonometry in SQLite): "far" is more than 0.05° of latitude
 * or of longitude (5.5 km, or 4 km of longitude at 45° of latitude), "next to each other" within
 * 0.02° (~2 km). A real trip is served by other cells, or leaves more than two rows away. There is
 * no time limit on purpose: in the two field alarms the next row with a position came 13 and 39
 * hours later, with the phone on the same cell all the while.
 *
 * KNOWN LIMITS OF REPAIR 2 (found in review, 3.2.1; pinned by tests, not changed: the migration has
 * already run on every phone that installed 3.2.0, and changing it now would leave two kinds of
 * migrated history).
 *  - It is a judgement, not a proof. "One cell cannot be served at both places" holds in a town and
 *    not for a large rural cell: a real trip of more than 5.5 km that stayed on a cell known at
 *    home and left only one or two located rows loses those coordinates. On the author's history
 *    it cleared 7 positions of 7,748, all of them the bogus fixes it was written for.
 *  - It is NOT idempotent. Clearing a position changes which rows are next to each other, so a
 *    second pass can clear more. It runs once, when the column is added, and must stay that way.
 *
 * Repair 1 is idempotent (it only touches rows with `rf_settled IS NULL`).
 * No Android dependencies, like [SchemaV24]; tested with sqlite-jdbc.
 */
object SchemaV27 {

    const val VERSION = 27

    const val COLUMN_RF_SETTLED = "rf_settled"

    /** Statements in order; see [CellDbHelper.onUpgrade]. */
    val STATEMENTS: List<String> = listOf(
        "ALTER TABLE history ADD COLUMN $COLUMN_RF_SETTLED INTEGER"
    )

    /** Rows a rule may learn RF from: settled, or from before the column existed. */
    const val SETTLED_SQL = "($COLUMN_RF_SETTLED IS NULL OR $COLUMN_RF_SETTLED = 1)"

    private const val IDENTITY = "cid || '|' || mnc || '|' || tac || '|' || mcc || '|' || COALESCE(radio, '')"

    /** Per row: its identity, and the identity, channel and PCI of the row before it in time. */
    private const val ORDERED = """
        SELECT id, cid, pci, arfcn, $IDENTITY AS ident,
               LAG($IDENTITY) OVER w AS prev_ident, LAG(pci) OVER w AS prev_pci, LAG(arfcn) OVER w AS prev_arfcn
        FROM history
        WHERE observed_at_ms IS NOT NULL AND cid IS NOT NULL AND cid <> 'N/A'
        WINDOW w AS (ORDER BY observed_at_ms, id)
    """

    val FLAG_LEGACY_MIXED: String = """
        WITH ordered AS ($ORDERED),
        own_pairs AS (
            SELECT DISTINCT ident, arfcn, pci FROM ordered
            WHERE prev_ident = ident AND pci IS NOT NULL AND arfcn IS NOT NULL
        )
        UPDATE history SET $COLUMN_RF_SETTLED = 0
        WHERE $COLUMN_RF_SETTLED IS NULL AND id IN (
            SELECT o.id FROM ordered o
            WHERE o.prev_ident IS NOT NULL AND o.prev_ident <> o.ident
              AND o.pci IS NOT NULL AND o.arfcn IS NOT NULL
              AND o.pci = o.prev_pci AND o.arfcn = o.prev_arfcn
              AND NOT EXISTS (SELECT 1 FROM own_pairs p WHERE p.ident = o.ident AND p.arfcn = o.arfcn AND p.pci = o.pci)
        )
    """.trimIndent()

    const val FAR_DEG = 0.05
    const val NEAR_DEG = 0.02
    /** Located rows the cell needs next to the place left for the odd position to be dropped. */
    const val CELL_KNOWN_ROWS = 3

    private fun far(lat1: String, lon1: String, lat2: String, lon2: String) =
        "(ABS($lat1 - $lat2) > $FAR_DEG OR ABS($lon1 - $lon2) > $FAR_DEG)"
    private fun near(lat1: String, lon1: String, lat2: String, lon2: String) =
        "(ABS($lat1 - $lat2) <= $NEAR_DEG AND ABS($lon1 - $lon2) <= $NEAR_DEG)"

    val NULL_ISOLATED_POSITIONS: String = """
        WITH located AS (
            SELECT id, cid, mnc, tac, mcc, lat, lon,
                   LAG(lat) OVER w AS p1lat, LAG(lon) OVER w AS p1lon,
                   LAG(lat, 2) OVER w AS p2lat, LAG(lon, 2) OVER w AS p2lon,
                   LEAD(lat) OVER w AS n1lat, LEAD(lon) OVER w AS n1lon,
                   LEAD(lat, 2) OVER w AS n2lat, LEAD(lon, 2) OVER w AS n2lon
            FROM history
            WHERE lat IS NOT NULL AND lon IS NOT NULL AND observed_at_ms IS NOT NULL
            WINDOW w AS (ORDER BY observed_at_ms, id)
        ),
        odd AS (
            SELECT id, cid, mnc, tac, mcc, p1lat AS alat, p1lon AS alon FROM located
            WHERE ${far("lat", "lon", "p1lat", "p1lon")} AND ${far("lat", "lon", "n1lat", "n1lon")}
              AND ${near("p1lat", "p1lon", "n1lat", "n1lon")}
            UNION ALL
            SELECT id, cid, mnc, tac, mcc, p1lat, p1lon FROM located
            WHERE ${far("lat", "lon", "p1lat", "p1lon")} AND ${near("lat", "lon", "n1lat", "n1lon")}
              AND ${far("lat", "lon", "n2lat", "n2lon")}
              AND ${near("p1lat", "p1lon", "n2lat", "n2lon")}
            UNION ALL
            SELECT id, cid, mnc, tac, mcc, p2lat, p2lon FROM located
            WHERE ${near("lat", "lon", "p1lat", "p1lon")} AND ${far("lat", "lon", "p2lat", "p2lon")}
              AND ${far("lat", "lon", "n1lat", "n1lon")}
              AND ${near("p2lat", "p2lon", "n1lat", "n1lon")}
        )
        UPDATE history SET lat = NULL, lon = NULL, gps_accuracy_m = NULL
        WHERE id IN (
            SELECT o.id FROM odd o
            WHERE (SELECT COUNT(*) FROM history h
                   WHERE h.cid = o.cid AND h.mnc = o.mnc AND h.tac = o.tac AND h.mcc = o.mcc
                     AND h.lat IS NOT NULL AND h.lon IS NOT NULL
                     AND ${near("h.lat", "h.lon", "o.alat", "o.alon")}) >= $CELL_KNOWN_ROWS
        )
    """.trimIndent()

    /**
     * One-off repairs, after [STATEMENTS]. Run only when the column was just added, and only once:
     * [NULL_ISOLATED_POSITIONS] is not idempotent.
     */
    val REPAIRS: List<String> = listOf(FLAG_LEGACY_MIXED, NULL_ISOLATED_POSITIONS)
}
