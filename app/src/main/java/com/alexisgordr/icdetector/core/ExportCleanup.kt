package com.alexisgordr.icdetector.core

/**
 * 3.2.0 (#63) — What to do with the destination of an export that failed.
 *
 * The system file picker creates the file when the user taps Save, before the app writes anything.
 * If the export then fails, or its result never reaches the screen that asked for it, a 0-byte file
 * stays behind that looks like a finished export. Only an EMPTY file is removed: one with content
 * may be an earlier export the user chose to overwrite, and a partial write is evidence of what
 * went wrong, so both are left alone.
 */
object ExportCleanup {
    /** [sizeBytes]: size reported by the document provider, or null when it does not say. */
    fun shouldRemove(sizeBytes: Long?): Boolean = sizeBytes == 0L

    /**
     * Modes to open an export destination with, in order. "wt" truncates: plain "w" does not
     * guarantee it since Android 10, and writing over a larger existing file left its old tail
     * after the new content. But a storage provider is free not to support "wt" (some cloud
     * providers accept only "w"): then "w" is used, as before 3.2.0, instead of failing the export.
     */
    val OPEN_MODES: List<String> = listOf("wt", "w")

    /**
     * Opens with the first mode of [OPEN_MODES] that the destination accepts; the last failure is
     * rethrown. 3.2.1 (#68, point 8) — A provider may refuse a mode by answering null instead of
     * throwing: that is also "this mode did not work" and the next one is tried. Null is returned
     * only when no mode threw and every one answered null.
     */
    fun <T> openWithFallback(open: (mode: String) -> T): T {
        var failure: Exception? = null
        var answeredNull = false
        var nullAnswer: T? = null
        for (mode in OPEN_MODES) {
            try {
                val opened = open(mode)
                if (opened != null) return opened
                answeredNull = true
                nullAnswer = opened
            } catch (e: Exception) {
                failure = e
            }
        }
        if (failure != null) throw failure
        if (answeredNull) {
            @Suppress("UNCHECKED_CAST")
            return nullAnswer as T
        }
        throw IllegalStateException("no open mode")
    }
}
