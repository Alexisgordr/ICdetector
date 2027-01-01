package com.alexisgordr.icdetector.core

/**
 * 3.2.1 — "Notify signals under test": an optional, silent notification when a signal that is
 * still in shadow sees something (today: [IdentityConsistencyShadow]).
 *
 * OFF by default, and the setting says why: these signals are not validated, do not score and can
 * be wrong. A security app that notifies on an unvalidated signal for everybody would teach its
 * users to distrust the alarms that are validated; someone testing with lab equipment, or the
 * owner on his own phone, wants to know at once. Turning it on changes nothing in how a reading is
 * evaluated or scored: it decides whether the terminal line is also shown as a notification and
 * whether an observation forensic case (`ICD-OBS`, silent, the same kind Stable-Site opens) records
 * the 60 s before and after. Not a dataset cut: no history row and no score changes.
 */
object ExperimentalNotices {
    const val PREF_ENABLED = "experimental_signal_notices"
    const val DEFAULT_ENABLED = false

    /** At most this many lines in one notification; a reading gives one or two. */
    const val MAX_LINES = 3

    /**
     * The notification text for the lines the shadow has just written, or null for none: the
     * setting is off, or there is nothing new. The terminal tag is not part of the text.
     */
    fun body(enabled: Boolean, newLines: List<String>): String? {
        if (!enabled) return null
        val lines = newLines.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(MAX_LINES)
        return lines.takeIf { it.isNotEmpty() }?.joinToString("\n")
    }

    /** An observation forensic case is asked for exactly when a notification is: same setting, same lines. */
    fun opensCase(enabled: Boolean, newLines: List<String>): Boolean = body(enabled, newLines) != null
}
