package com.alexisgordr.icdetector.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 3.2.0 — Small findings of the code review fixed in phase 5, in code that needs Android to run.
 * These pin the wiring; the behaviour is covered by the instrumented tests named in each case.
 */
class Phase5SmallFixesTest {
    private val main = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }
    private fun src(path: String) = main.resolve("com/alexisgordr/icdetector/$path").readText()

    /** Behaviour: androidTest CoordinateBackfillWindowTest.aRowStampedInTheFutureDoesNotBlockTheCell. */
    @Test fun `the coordinate back-fill looks for the newest row that is not after the fix`() {
        val fill = src("storage/CellDbHelper.kt").substringAfter("fun updateNullCoordinates(").substringBefore("\n    }\n")
        assertTrue(fill.contains("val notAfterFix = ObservationTime.untilClause(COLUMN_OBSERVED_AT_MS, COLUMN_TIMESTAMP)"))
        assertTrue("inside the sub-select", fill.contains("\"AND \$COLUMN_RADIO = ? AND \$notAfterFix ORDER BY \$NEWEST_FIRST LIMIT 1) \""))
        assertTrue("one argument pair per clause, in the order of the SQL",
            fill.contains("arrayOf(cellId, mnc, tac, mcc, radio.name, *since(latest), *since(earliest), *since(latest))"))
        assertEquals("the window itself does not change", true, src("storage/CellDbHelper.kt").contains("COORDINATE_BACKFILL_WINDOW_MS = 2L * 60_000L"))
    }

    @Test fun `a wall clock set back does not stop the periodic rows`() {
        val periodic = src("service/ObservationPersistenceController.kt").substringAfter("fun recordPeriodicIfDue(").substringBefore("\n    }\n")
        assertTrue(periodic.contains("val sinceLast = now - lastPeriodicWrite\n        if (sinceLast in 0 until interval) return"))
        assertFalse(periodic.contains("if (now - lastPeriodicWrite < interval) return"))
        // The same rule, as arithmetic: due when the interval has passed OR the clock went back.
        fun due(now: Long, last: Long, interval: Long) = (now - last) !in 0 until interval
        assertFalse(due(now = 1_000, last = 900, interval = 300))
        assertTrue(due(now = 1_300, last = 900, interval = 300))
        assertTrue("clock set back an hour", due(now = 900 - 3_600_000, last = 900, interval = 300))
    }

    @Test fun `the cached trust evidence is refreshed when the PCI or the channel of the reading changes`() {
        val service = src("service/MiniICService.kt")
        assertTrue(service.contains("val rfSig = activeRaw.identityKey + \"|\" + activeRaw.pci + \"|\" + activeRaw.arfcn"))
        val refresh = service.substringAfter("rfStability = if (rfSig == cachedRfSignature").substringBefore("val localTrustEvidence = cachedLocalTrustEvidence")
        assertTrue(refresh.contains("cachedLocalTrustEvidence = dbHelper.getLocalCellTrustEvidence(activeRaw)"))
        assertTrue(refresh.contains("cachedRfSignature = rfSig"))
    }

    /** Behaviour of the SQL: RetentionGuardSqlTest. Here, that the helper runs what is not age-based outside the guard. */
    @Test fun `the dedupe keys of Stable-Site are kept one day and pruned whatever the guard says`() {
        val helper = src("storage/CellDbHelper.kt")
        assertTrue(helper.contains("const val SITE_EVENT_RETENTION_MS = 24L * 60 * 60 * 1000"))
        val prune = helper.substringAfter("fun pruneOldRecords(").substringBefore("\n    /**")
        assertEquals(1, Regex("db\\.delete\\(TABLE_SITE_EVENTS").findAll(prune).count())
        assertTrue(prune.indexOf("db.delete(TABLE_SITE_EVENTS, \"seen_ms < ?\", arrayOf((nowMs - SITE_EVENT_RETENTION_MS).toString()))") <
            prune.indexOf("if (guard is RetentionClockGuard.Decision.CutoffAfterNewest) {"))
        assertFalse(prune.contains("14L * 24"))
        assertTrue(prune.contains("return MaintenanceReport.Prune.Partial(chunkDeleted, guard.due, guard.total)"))
    }
}
