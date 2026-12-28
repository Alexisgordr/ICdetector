package com.alexisgordr.icdetector.storage

/**
 * 3.2.0 (#47) — The sweep of impossible RF neighbour context that runs when the database opens.
 *
 * Until 3.1.8 `onOpen` ran its three DELETEs inside a write transaction on every open, although
 * the normal case is that there is nothing to delete. [NEEDED] asks first, with a read: the
 * transaction is opened only if it would remove something. Same statements, same result.
 *
 * No Android dependencies; tested with sqlite-jdbc.
 */
object SiteRfSweep {
    private const val NEIGHBOURS = "site_rf_neighbours"
    private const val DAYS = "site_rf_neighbour_days"

    /** A stored RF context that can exist: channel and physical id inside the range of its technology. */
    const val VALID = "((radio='LTE' AND arfcn BETWEEN 0 AND 262143 AND pci BETWEEN 0 AND 503) OR " +
        "(radio='NR' AND arfcn BETWEEN 0 AND 3279165 AND pci BETWEEN 0 AND 1007) OR " +
        "(radio='UMTS' AND arfcn BETWEEN 0 AND 16383 AND pci BETWEEN 0 AND 511)) AND " +
        "fingerprint=('RFCTX:v1:'||radio||':'||arfcn||':'||pci)"

    private const val SAME_NEIGHBOUR = "r.site_key=$DAYS.site_key AND r.fingerprint=$DAYS.fingerprint"
    private const val ORPHAN_DAY = "NOT EXISTS (SELECT 1 FROM $NEIGHBOURS r WHERE $SAME_NEIGHBOUR)"

    /** One row, one column: 1 if [STATEMENTS] would delete anything, 0 if not. */
    const val NEEDED = "SELECT EXISTS(SELECT 1 FROM $NEIGHBOURS WHERE NOT ($VALID)) OR EXISTS(SELECT 1 FROM $DAYS WHERE $ORPHAN_DAY)"

    val STATEMENTS: List<String> = listOf(
        "DELETE FROM $DAYS WHERE EXISTS (SELECT 1 FROM $NEIGHBOURS r WHERE $SAME_NEIGHBOUR AND NOT ($VALID))",
        "DELETE FROM $NEIGHBOURS WHERE NOT ($VALID)",
        "DELETE FROM $DAYS WHERE $ORPHAN_DAY"
    )
}
