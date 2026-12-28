package com.alexisgordr.icdetector.core

import org.junit.Assert.assertEquals
import org.junit.Test

/** 3.2.0 (#48) — Span between first and last clean observation, as shown on the main screen. */
class SpanTextTest {
    @Test fun `hours below one day, whole days from there`() {
        assertEquals("0 h", SpanText.hours(0))
        assertEquals("23 h", SpanText.hours(23))
        assertEquals("1 d", SpanText.hours(24))
        assertEquals("1 d", SpanText.hours(47))
        assertEquals("2 d", SpanText.hours(48))
        assertEquals("14 d", SpanText.hours(14 * 24 + 5))
    }

    @Test fun `never negative`() {
        assertEquals("0 h", SpanText.hours(-7))
    }
}
