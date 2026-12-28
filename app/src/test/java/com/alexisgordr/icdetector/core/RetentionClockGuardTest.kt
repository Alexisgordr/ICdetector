package com.alexisgordr.icdetector.core

import com.alexisgordr.icdetector.core.RetentionClockGuard.Decision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 3.0 — La poda por antigüedad no se ejecuta con un reloj que va por delante de los datos. */
class RetentionClockGuardTest {
    private val day = 86_400_000L
    private val newest = 1_790_000_000_000L

    @Test fun `a normal daily prune goes ahead`() {
        assertEquals(Decision.Prune, RetentionClockGuard.decide(newest - 120 * day, newest, rowsDue = 300, totalRows = 36_000))
    }

    @Test fun `a cutoff after the newest observation is skipped`() {
        val cutoff = newest + day
        assertEquals(Decision.CutoffAfterNewest(cutoff, newest), RetentionClockGuard.decide(cutoff, newest, rowsDue = 36_000, totalRows = 36_000))
    }

    @Test fun `more than a quarter due is pruned in chunks of five percent, oldest first`() {
        assertEquals(Decision.PruneOldest(maxRows = 1_800, due = 9_001, total = 36_000), RetentionClockGuard.decide(newest - 90 * day, newest, rowsDue = 9_001, totalRows = 36_000))
        assertEquals("justo el 25 % pasa", Decision.Prune, RetentionClockGuard.decide(newest - 90 * day, newest, rowsDue = 9_000, totalRows = 36_000))
    }

    @Test fun `a small database prunes normally`() {
        // Menos de MIN_ROWS_FOR_SHARE filas a borrar: la proporción no se mira.
        assertEquals(Decision.Prune, RetentionClockGuard.decide(newest - 120 * day, newest, rowsDue = 2, totalRows = 3))
        assertEquals(Decision.PruneOldest(15, 200, 300), RetentionClockGuard.decide(newest - 120 * day, newest, rowsDue = 200, totalRows = 300))
        assertEquals(Decision.PruneOldest(45, 250, 900), RetentionClockGuard.decide(newest - 120 * day, newest, 250, 900))
        assertEquals(0.05, RetentionClockGuard.CHUNK_SHARE, 0.0)
    }

    @Test fun `rows without an instant leave only the share check`() {
        assertEquals(Decision.Prune, RetentionClockGuard.decide(newest, newestObservedMs = null, rowsDue = 0, totalRows = 0))
        assertEquals(Decision.PruneOldest(30, 500, 600), RetentionClockGuard.decide(newest, newestObservedMs = null, rowsDue = 500, totalRows = 600))
    }

    /**
     * The latch of 3.1.8, simulated at a constant row rate: [history] days of rows, a pause of
     * [pause] days, then one maintenance run a day. Returns the days until a normal prune, or null
     * if it never happens in four years.
     */
    private fun daysToRecover(history: Int, pause: Int, rowsPerDay: Int = 100, chunks: Boolean = true): Int? {
        val rows = ArrayDeque<Long>()                       // observation day of each row, oldest first
        for (d in 0 until history) repeat(rowsPerDay) { rows.addLast(d.toLong()) }
        var today = (history + pause).toLong()
        for (run in 1..1_460) {
            repeat(rowsPerDay) { rows.addLast(today) }
            val cutoffDay = today - 120
            val due = rows.count { it < cutoffDay }
            when (val decision = RetentionClockGuard.decide(cutoffDay * day, rows.last() * day, due, rows.size)) {
                Decision.Prune -> { while (rows.isNotEmpty() && rows.first() < cutoffDay) rows.removeFirst(); return run }
                is Decision.PruneOldest -> if (chunks) repeat(decision.maxRows) { rows.removeFirst() }
                is Decision.CutoffAfterNewest -> Unit
            }
            today++
        }
        return null
    }

    @Test fun `after a long pause the prune catches up in days - it used to stop for ever`() {
        // What 3.1.8 did (skip while more than a quarter is due): the share only grows.
        assertEquals(null, daysToRecover(history = 120, pause = 31, chunks = false))
        assertEquals(null, daysToRecover(history = 90, pause = 60, chunks = false))
        // 3.2.0: the oldest 5 % a day.
        assertTrue(daysToRecover(history = 120, pause = 31)!! <= 3)
        assertTrue(daysToRecover(history = 90, pause = 60)!! <= 4)
        // The worst case, a pause as long as the retention: about a month of daily chunks.
        assertTrue(daysToRecover(history = 120, pause = 100)!! <= 35)
        assertTrue(daysToRecover(history = 120, pause = 365)!! <= 35)
        assertEquals("a short pause prunes at once, as before", 1, daysToRecover(history = 120, pause = 10))
    }

    @Test fun `maintenance says why nothing was pruned`() {
        val ahead = MaintenanceReport.pruneLine(MaintenanceReport.Prune.Skipped(Decision.CutoffAfterNewest(2, 1)), 120)!!
        assertTrue(ahead.startsWith("⚠️ Poda de histórico omitida: el reloj del teléfono va por delante"))
        val parts = MaintenanceReport.pruneLine(MaintenanceReport.Prune.Partial(50, 900, 1_000), 120)!!
        assertEquals("⚠️ Poda de histórico por partes: había 900 registros caducados (de 1000; más del 25 %). Borrados los 50 más antiguos; " +
            "el resto, en los próximos mantenimientos. Si la fecha del teléfono no es correcta, corrígela.", parts)
        assertEquals("⚠️ History pruned in parts: there were 900 expired records (of 1000; more than 25 %). Deleted the oldest 50; " +
            "the rest in the next maintenance runs. If the phone's date is wrong, correct it.", com.alexisgordr.icdetector.ui.localizeTerminalLine(parts))
    }

    @Test fun `the prune asks the guard before deleting anything`() {
        val src = listOf("src/main/java/com/alexisgordr/icdetector/storage/CellDbHelper.kt",
            "app/src/main/java/com/alexisgordr/icdetector/storage/CellDbHelper.kt").map { java.io.File(it) }.first { it.exists() }.readText()
        val prune = src.substringAfter("fun pruneOldRecords(").substringBefore("\n    /**")
        val guard = prune.indexOf("RetentionClockGuard.decide(")
        assertTrue(guard > 0)
        assertTrue("ningún borrado antes de la guardia", prune.indexOf("db.delete(") > guard && prune.indexOf("DELETE FROM") > guard)
        assertTrue(prune.contains("return MaintenanceReport.Prune.Skipped(guard)"))
        // 3.2.0 — Con el reloj claramente adelantado solo se limpia lo que no depende de la fecha de los datos.
        val beforeSkip = prune.substring(guard).substringBefore("return MaintenanceReport.Prune.Skipped(guard)")
        assertEquals(listOf("TABLE_SITE_EVENTS"), Regex("db\\.delete\\((\\w+)").findAll(beforeSkip).map { it.groupValues[1] }.toList())
        assertTrue(beforeSkip.contains("LIMIT \$MAX_SERVICE_STATE_EVENTS"))
        // Y con demasiado caducado, solo el trozo más antiguo del historial.
        val chunk = prune.substringAfter("if (guard is RetentionClockGuard.Decision.PruneOldest) {").substringBefore("return MaintenanceReport.Prune.Partial(")
        assertTrue(chunk.contains("ORDER BY \${ObservationTime.orderAscending(COLUMN_OBSERVED_AT_MS, COLUMN_TIMESTAMP, COLUMN_ID)} LIMIT \${guard.maxRows})"))
        assertEquals(1, Regex("db\\.delete\\(").findAll(chunk).count())
        assertTrue("una sola hora de pared para todas las tablas", Regex("System\\.currentTimeMillis\\(\\)").findAll(prune).count() == 1)
    }
}
