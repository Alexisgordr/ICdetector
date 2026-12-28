package com.alexisgordr.icdetector.core

/**
 * 3.2.0 (#48) — How the local-trust line shows the time between the first and the last clean
 * observation of a cell. The value was labelled "observed (h)", which reads as hours of
 * observation; it is a span. Shown in days from one day on, in hours below.
 */
object SpanText {
    /** "5 h" below 24 hours, "3 d" from there on (whole days, rounded down). Never negative. */
    fun hours(spanHours: Long): String {
        val h = spanHours.coerceAtLeast(0L)
        return if (h < 24L) "$h h" else "${h / 24L} d"
    }
}
