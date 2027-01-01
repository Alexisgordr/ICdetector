package com.alexisgordr.icdetector.core

/**
 * 3.2.1 (#69) — English for the abstention codes, ON DISPLAY ONLY.
 *
 * When a rule is not evaluated the row stores why as a short code: `H12(retirada)`,
 * `H11(fix_viejo)`. Those codes are identifiers: the manual documents them, CellCase recognises
 * them by name and the exports carry them, so what is stored never changes. With the interface in
 * English they were shown as stored, Spanish words in the middle of an English screen.
 *
 * Every code the app can store has an entry here, also the ones that read the same in both
 * languages: a test compares this table with the constants, so a new code cannot be forgotten.
 */
object AbstentionCodeEnglish {

    val CODES: Map<String, String> = mapOf(
        "retirada" to "retired",
        "sombra" to "shadow",
        "fix_viejo" to "stale_fix",
        "fix_impreciso" to "imprecise_fix",
        "fix_sin_confirmar" to "unconfirmed_fix",
        "handover_sin_asentar" to "handover_unsettled",
        "rf_sin_asentar" to "rf_unsettled",
        "sin_vecinas_modem" to "modem_reports_no_neighbours",
        "vecinas_sin_verificar" to "neighbours_unverified",
        "ta_sin_verificar" to "ta_unverified",
        "ta_stub" to "ta_stub",
        "ta_gsm" to "ta_gsm",
        "emparejamiento_modem" to "modem_pairing",
        "agregacion" to "aggregation",
        "csg" to "csg",
        "sin_servicestate" to "no_servicestate",
        "sin_sim" to "no_sim",
        "sin_mcc_servidora" to "no_serving_mcc",
        "roaming" to "roaming",
        "frontera" to "border"
    )

    private val inParentheses = Regex("\\(([^()]*)\\)")

    /** `H12(retirada)` → `H12(retired)`. A code without an entry, or text without a code, is left as it is. */
    fun display(ruleId: String): String =
        inParentheses.replace(ruleId) { m -> "(" + (CODES[m.groupValues[1]] ?: m.groupValues[1]) + ")" }

    /** The ids of a row as the screen shows them: translated only with the interface in English. */
    fun display(ruleIds: List<String>, english: Boolean): List<String> =
        if (english) ruleIds.map(::display) else ruleIds
}
