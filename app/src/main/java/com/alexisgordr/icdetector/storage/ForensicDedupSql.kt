package com.alexisgordr.icdetector.storage

/**
 * 3.2.1 — "Is there a recent forensic case for this cell?", the question that keeps a contradicted
 * cell or a Stable-Site hold from opening a case on every start (one per identity and day).
 * Without Android: CellDbHelper runs it and a test runs it on real SQLite.
 *
 * Any origin counts, on purpose, with one exception added in 3.2.1: an observation case opened
 * only by a SIGNAL UNDER TEST does not. Those signals are unvalidated and optional; a case of
 * theirs must not be the reason a trust contradiction or a Stable-Site observation of the same
 * cell goes unrecorded for a day.
 *
 * HOW SUCH A CASE IS RECOGNISED. Not by the names of its events: the sample that opens it keeps
 * the detector's own event when there is one (`RECOVERY_STARTED`, say), and the minute recorded
 * before it can hold events of other cells and earlier episodes. The recorder writes the reason in
 * the opening sample itself, `"caseOpenedBy":"SIGNAL_UNDER_TEST"`, and this query reads that.
 * The case stops being "only a signal under test" when
 *  - the detector starts an episode and the case is promoted to an alarm (`ICD-OBS-` → `ICD-`), or
 *  - a trust contradiction or a Stable-Site observation is stored in it AFTER the opening sample
 *    (a higher sample id: what came before is the minute before, not this case's evidence).
 *
 * As before: a case without any sample is not evidence and does not count.
 */
object ForensicDedupSql {
    const val SIGNAL_UNDER_TEST_EVENT = "IDENTITY_SIGNAL_UNDER_TEST"

    /** Key and value of the mark in the opening sample. The recorder writes these very constants. */
    const val OPENED_BY_KEY = "caseOpenedBy"
    const val OPENED_BY_SIGNAL_UNDER_TEST = "SIGNAL_UNDER_TEST"

    /** The mark as org.json writes it: no spaces. */
    const val OPENED_BY_SIGNAL_UNDER_TEST_JSON = "\"$OPENED_BY_KEY\":\"$OPENED_BY_SIGNAL_UNDER_TEST\""

    private const val ONLY_A_SIGNAL_UNDER_TEST =
        "(c.case_code LIKE 'ICD-OBS-%' AND EXISTS (" +
            "SELECT 1 FROM forensic_samples o WHERE o.case_id=c.id " +
            "AND o.payload_json LIKE '%$OPENED_BY_SIGNAL_UNDER_TEST_JSON%' " +
            "AND NOT EXISTS (SELECT 1 FROM forensic_samples s WHERE s.case_id=c.id AND s.id>o.id " +
            "AND (s.event LIKE 'TRUST_CONTRADICTION%' OR s.event LIKE 'STABLE_SITE%'))))"

    /**
     * [sinceClause]: the condition on the case's creation time, with its own `?` parameters
     * (ObservationTime.sinceClause). Parameters: the identity, then those of [sinceClause].
     */
    fun recentCase(sinceClause: String): String =
        "SELECT 1 FROM forensic_cases c " +
            "WHERE c.cell_identity=? AND $sinceClause " +
            "AND EXISTS (SELECT 1 FROM forensic_samples s WHERE s.case_id=c.id) " +
            "AND NOT $ONLY_A_SIGNAL_UNDER_TEST " +
            "LIMIT 1"
}
