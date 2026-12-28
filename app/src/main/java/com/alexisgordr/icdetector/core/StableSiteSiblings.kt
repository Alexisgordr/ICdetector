package com.alexisgordr.icdetector.core

/**
 * 3.2.0 (#55) — A sibling sector is not a new cell at a site.
 *
 * Stable-Site triggers when the phone, standing still at a mature site, is served by a cell that
 * has not been seen there. The one trigger of the field data was a false positive: the "new" cell
 * was another sector of an eNodeB already established at that site (same eNodeB number, seen on
 * four earlier days elsewhere in the history). H15 had the same weakness before 3.1.8.
 *
 * So a candidate does not trigger when BOTH hold:
 *  - it shares operator, tracking area and eNodeB with a cell established as serving at the site,
 *  - and it has clean history of its own on [MIN_CANDIDATE_CLEAN_DAYS] earlier days.
 *
 * The second condition is the guard. The eNodeB number is part of the Cell ID, and the Cell ID is
 * declared by the transmitter: a fake cell can choose one inside the home eNodeB. What it cannot
 * choose is having been seen, clean, on three earlier days. A brand-new Cell ID inside a known
 * eNodeB still triggers. Same lesson as the CSG exemption.
 *
 * LTE only: the eNodeB is read from the ECI ([LteSite.enodeB]). Other technologies never match.
 */
internal object StableSiteSiblings {
    const val MIN_CANDIDATE_CLEAN_DAYS = 3

    /** "mcc-mnc-tac-eNodeB" of an LTE identity key ("mcc-mnc-tac-cellId-LTE"), or null. */
    fun enodeBKey(identityKey: String): String? {
        val parts = identityKey.split("-")
        if (parts.size != 5 || parts[4] != "LTE") return null
        val (mcc, mnc, tac, cellId) = parts
        if (listOf(mcc, mnc, tac).any { it.isBlank() || it == "N/A" }) return null
        val enodeB = LteSite.enodeB(cellId) ?: return null
        return "$mcc-$mnc-$tac-$enodeB"
    }

    /**
     * @param establishedAtSite identity keys with three serving days or more at the site.
     * @param candidateCleanEarlierDays distinct days before today with a clean row of the candidate.
     */
    fun siblingKnownAtSite(candidateIdentity: String, establishedAtSite: Collection<String>, candidateCleanEarlierDays: Int): Boolean {
        if (candidateCleanEarlierDays < MIN_CANDIDATE_CLEAN_DAYS) return false
        val key = enodeBKey(candidateIdentity) ?: return false
        return establishedAtSite.any { it != candidateIdentity && enodeBKey(it) == key }
    }
}
