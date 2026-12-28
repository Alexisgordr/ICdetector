package com.alexisgordr.icdetector.core

import com.alexisgordr.icdetector.ui.localizeTerminalLine

/**
 * 3.2.0 (#58) — English text for the forensic export, NEXT TO the original, never instead of it.
 *
 * The service writes its reasons, explanations and terminal lines in Spanish, and that is what is
 * stored and exported: the original is the evidence (its hash is in SHA256SUMS.txt) and other tools
 * parse it. A reader who does not know Spanish could read the app's screen, which translates on
 * display, but not a case exported from it. The export now adds:
 *  - `terminal_en.log`, line by line the same as `terminal.log`;
 *  - `name_en` and `explanation_en` at the end of `heuristics.csv`;
 *  - `reason_en` and `data_quality_reason_en` at the end of `timeline.csv`.
 * Existing files, columns and their order do not change.
 *
 * It is the same translation the screen uses ([localizeTerminalLine]): a phrase table, a convenience
 * for the reader. Rule codes in parentheses (`H1(sin_vecinas_modem)`, `H15(agregacion)`) are data and
 * stay as they are in every language; the `heuristics` column is not translated at all.
 */
object ExportEnglish {
    fun of(text: String?): String = if (text.isNullOrEmpty()) "" else localizeTerminalLine(text)

    /** For a CSV cell that may be absent (the exporter's `nullable` gives "" or the stored value). */
    fun ofCell(value: Any?): String = of(value?.toString())

    /** `terminal_en.log`: one line per line of `terminal.log`, in the same order. */
    fun terminalLog(lines: List<String>): String = buildString { lines.forEach { appendLine(of(it)) } }
}
