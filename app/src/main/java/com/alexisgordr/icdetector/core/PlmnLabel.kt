package com.alexisgordr.icdetector.core

/**
 * 3.2.0 (#60) — Text of the MCC / MNC field on the main screen, and the font size that makes a
 * monospace value fit its column.
 *
 * The field showed "226 / 10" with `maxLines = 1` and wrapping on: on a 360 dp wide phone the
 * column leaves about 57 dp and the text needs 57.6, so it wrapped at the space after the slash and
 * the second line, the MNC, was dropped. Reported on a Galaxy S22 and an MTK phone. The value now
 * never wraps: it drops the spaces when they do not fit and, if it still does not fit, it shrinks.
 */
object PlmnLabel {
    const val UNKNOWN = "N/A"
    /** Advance of one monospace character, in em. 0.6 is the usual value; 0.62 leaves a margin. */
    const val MONO_ADVANCE_EM = 0.62f
    const val MIN_FONT_SP = 8f

    fun spaced(mcc: String?, mnc: String?): String = "${part(mcc)} / ${part(mnc)}"
    fun compact(mcc: String?, mnc: String?): String = "${part(mcc)}/${part(mnc)}"

    /** The spaced form when it fits in [maxChars] characters, otherwise the compact one. */
    fun text(mcc: String?, mnc: String?, maxChars: Int): String =
        spaced(mcc, mnc).takeIf { it.length <= maxChars } ?: compact(mcc, mnc)

    /**
     * How many monospace characters of [fontSp] fit in [widthDp] at [fontScale] (1 sp = fontScale dp).
     * Never negative.
     */
    fun maxChars(widthDp: Float, fontSp: Float, fontScale: Float): Int {
        val charDp = fontSp * fontScale * MONO_ADVANCE_EM
        if (charDp <= 0f || widthDp <= 0f) return 0
        return (widthDp / charDp).toInt()
    }

    /**
     * Font size (sp) at which [chars] monospace characters fit in [widthDp]: [baseSp] when they
     * already fit, smaller otherwise, never below [MIN_FONT_SP] (below that it is unreadable, and a
     * clipped digit is better than an invisible one).
     */
    fun fitFontSp(chars: Int, widthDp: Float, fontScale: Float, baseSp: Float): Float {
        if (chars <= 0 || widthDp <= 0f || fontScale <= 0f) return baseSp
        val fitting = widthDp / (chars * fontScale * MONO_ADVANCE_EM)
        return fitting.coerceIn(minOf(MIN_FONT_SP, baseSp), baseSp)
    }

    private fun part(value: String?): String = value?.trim()?.takeIf { it.isNotEmpty() } ?: UNKNOWN
}
