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
}
