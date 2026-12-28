package com.alexisgordr.icdetector.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 3.2.0 (#63) — Only an empty destination of a failed export is removed. */
class ExportCleanupTest {
    @Test fun `an empty file is removed`() = assertTrue(ExportCleanup.shouldRemove(0L))

    @Test fun `a file with content is kept, whatever its size`() {
        assertFalse(ExportCleanup.shouldRemove(1L))
        assertFalse(ExportCleanup.shouldRemove(5_000_000L))
    }

    @Test fun `an unknown size is not treated as empty`() {
        assertFalse(ExportCleanup.shouldRemove(null))
        assertFalse(ExportCleanup.shouldRemove(-1L))
    }
}
