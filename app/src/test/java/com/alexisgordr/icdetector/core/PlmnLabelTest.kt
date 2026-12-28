package com.alexisgordr.icdetector.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 3.2.0 (#60) — The MCC / MNC text never loses the MNC. */
class PlmnLabelTest {

    @Test fun `spaced and compact forms`() {
        assertEquals("226 / 10", PlmnLabel.spaced("226", "10"))
        assertEquals("226/10", PlmnLabel.compact("226", "10"))
        assertEquals("310 / 260", PlmnLabel.spaced("310", "260"))
        assertEquals("001/01", PlmnLabel.compact("001", "01"))
    }

    @Test fun `missing values are shown as unknown, never as empty`() {
        assertEquals("N/A / N/A", PlmnLabel.spaced(null, null))
        assertEquals("N/A/N/A", PlmnLabel.compact(null, " "))
        assertEquals("214 / N/A", PlmnLabel.spaced(" 214 ", ""))
    }

    @Test fun `the spaced form is used only when it fits`() {
        assertEquals("226 / 10", PlmnLabel.text("226", "10", maxChars = 8))
        assertEquals("226/10", PlmnLabel.text("226", "10", maxChars = 7))
        assertEquals("226/10", PlmnLabel.text("226", "10", maxChars = 0))
        assertEquals("310/260", PlmnLabel.text("310", "260", maxChars = 8))
    }

    @Test fun `the reported phones - 360 dp wide, default text size`() {
        // Column of about 57 dp for the value, 12 sp monospace: 7 characters fit, "226 / 10" has 8.
        val chars = PlmnLabel.maxChars(widthDp = 57f, fontSp = 12f, fontScale = 1f)
        assertEquals(7, chars)
        val shown = PlmnLabel.text("226", "10", chars)
        assertEquals("226/10", shown)
        assertTrue("the MNC is in the text", shown.endsWith("10"))
        // A wider phone keeps the spaces.
        assertEquals("226 / 10", PlmnLabel.text("226", "10", PlmnLabel.maxChars(66f, 12f, 1f)))
    }

    @Test fun `larger text leaves fewer characters`() {
        assertTrue(PlmnLabel.maxChars(57f, 12f, 1.15f) < PlmnLabel.maxChars(57f, 12f, 1f))
        assertEquals(0, PlmnLabel.maxChars(0f, 12f, 1f))
        assertEquals(0, PlmnLabel.maxChars(57f, 0f, 1f))
        assertEquals(0, PlmnLabel.maxChars(-3f, 12f, 1f))
    }

    @Test fun `the font shrinks only when the text does not fit, and not below the minimum`() {
        assertEquals("fits: base size", 12f, PlmnLabel.fitFontSp(chars = 6, widthDp = 57f, fontScale = 1f, baseSp = 12f), 0.001f)
        val shrunk = PlmnLabel.fitFontSp(chars = 9, widthDp = 57f, fontScale = 1f, baseSp = 12f)   // "310 / 260"
        assertTrue(shrunk < 12f && shrunk >= PlmnLabel.MIN_FONT_SP)
        assertTrue("at that size the text fits", 9 * shrunk * PlmnLabel.MONO_ADVANCE_EM <= 57f + 0.01f)
        assertEquals(PlmnLabel.MIN_FONT_SP, PlmnLabel.fitFontSp(chars = 40, widthDp = 57f, fontScale = 1f, baseSp = 12f), 0.001f)
        assertEquals("nothing to measure: base size", 12f, PlmnLabel.fitFontSp(0, 57f, 1f, 12f), 0.001f)
        assertEquals(12f, PlmnLabel.fitFontSp(6, 0f, 1f, 12f), 0.001f)
        assertEquals("a base already below the minimum is kept", 7f, PlmnLabel.fitFontSp(40, 57f, 1f, 7f), 0.001f)
    }

    @Test fun `a long 5G cell identity fits by shrinking`() {
        // 11-digit NR cell id at 12 sp needs about 82 dp; with larger text (1.15) the 83 dp column is short.
        val sp = PlmnLabel.fitFontSp(chars = 11, widthDp = 83f, fontScale = 1.15f, baseSp = 12f)
        assertTrue(sp < 12f)
        assertTrue(11 * sp * 1.15f * PlmnLabel.MONO_ADVANCE_EM <= 83.01f)
        assertEquals("default text size: it fits as it is", 12f, PlmnLabel.fitFontSp(11, 83f, 1f, 12f), 0.001f)
    }
}
