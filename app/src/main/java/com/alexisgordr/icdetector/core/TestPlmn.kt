package com.alexisgordr.icdetector.core

/**
 * 3.2.0 (#59) — Mobile country codes that no SIM can roam onto.
 *
 * H3 compares the MCC of the serving cell with the SIM's and steps aside when Android declares
 * roaming or a neighbour shares the foreign MCC (a border). Both exits assume the other MCC is a
 * country. Some codes are not, by the ITU-T E.212 plan:
 *  - 001 is the test network code. Lab equipment, and the default configuration of the open source
 *    base stations an IMSI catcher is usually built from, announce 001-01.
 *  - 999 is for private/internal use: never announced by a public network.
 *  - 000, 002-199 and 800-899 are not allocated to any country (geographic codes run from 200 to
 *    799).
 * A commercial SIM camped on one of them is not abroad, whatever Android reports and whatever the
 * neighbours announce: a two-cell rig announces the same test code on both.
 *
 * The 9xx block is left alone on purpose, except 999: 901 is the shared code of international
 * networks (satellite, maritime, global IoT SIMs) and others in the block are allocated for trials.
 * Roaming there is real.
 *
 * A SIM that is itself 001-01 on a 001-01 network (a lab user) never reaches this check: H3 passes
 * on equal codes first.
 */
object TestPlmn {
    const val TEST_MCC = 1
    const val PRIVATE_MCC = 999

    fun isNeverRoamable(mcc: Int): Boolean = mcc in 0..199 || mcc in 800..899 || mcc == PRIVATE_MCC

    /** MCC as it is announced: three digits ("001", not "1"). */
    fun format(mcc: Int): String = "%03d".format(mcc)
}
