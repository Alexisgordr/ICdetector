package com.alexisgordr.icdetector.storage

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.sql.Connection
import java.sql.DriverManager

/**
 * 3.2.0 — Migration 26 -> 27 against a real schema 26: the `rf_settled` column (#51) and the two
 * one-off repairs of rows written by earlier versions (mixed readings after a handover, #51; isolated
 * bogus positions, #54).
 */
class SchemaV27MigrationTest {
    private lateinit var db: Connection
    private var clock = 1_000_000L

    @Before fun openSchema26() {
        db = DriverManager.getConnection("jdbc:sqlite::memory:")
        exec("PRAGMA foreign_keys = ON")
        SchemaV20MigrationTest.V19_TABLES.forEach { exec(it) }
        listOf(SchemaV20.STATEMENTS, SchemaV21.STATEMENTS, SchemaV22.STATEMENTS, SchemaV23.STATEMENTS, SchemaV24.STATEMENTS)
            .forEach { it.forEach(::exec) }
        exec(SchemaV25MigrationTest.V24_TRANSITIONS)
        SchemaV25.COLUMNS.forEach(::exec)
        SchemaV26.STATEMENTS.forEach(::exec)
    }

    @After fun close() = db.close()

    /** A history row one minute after the previous one. Returns its id. */
    private fun row(cid: String, pci: Int?, arfcn: Int?, lat: Double? = null, lon: Double? = null, minutes: Long = 1, dbm: Int = -90): String {
        clock += minutes * 60_000L
        exec("INSERT INTO history (timestamp, cid, mnc, tac, mcc, radio, dbm, score, failed_heuristics, observed_at_ms, pci, arfcn, lat, lon, gps_accuracy_m) " +
            "VALUES ('2026-11-15 19:40:00', '$cid', '10', '100', '226', 'LTE', $dbm, 100, 'OK', $clock, ${pci ?: "NULL"}, ${arfcn ?: "NULL"}, ${lat ?: "NULL"}, ${lon ?: "NULL"}, ${if (lat != null) "40.0" else "NULL"})")
        return single("SELECT MAX(id) FROM history")!!
    }
    private fun migrate() { SchemaV27.STATEMENTS.forEach(::exec); SchemaV27.REPAIRS.forEach(::exec) }
    private fun settled(id: String) = single("SELECT rf_settled FROM history WHERE id=$id")

    // ------------------------------------------------------------------ the column

    @Test fun `existing rows keep everything and get NULL`() {
        val id = row("12447746", 87, 2950)
        migrate()
        assertEquals(null, settled(id))
        assertEquals("OK|87|2950|-90", single("SELECT failed_heuristics || '|' || pci || '|' || arfcn || '|' || dbm FROM history WHERE id=$id"))
    }

    @Test fun `new rows store 1 or 0 and the reader condition keeps legacy and settled rows`() {
        val legacy = row("1", 5, 1301)
        migrate()
        exec("INSERT INTO history (timestamp, cid, dbm, score, failed_heuristics, observed_at_ms, rf_settled) VALUES ('t', '2', -80, 100, 'OK', 1, 1)")
        exec("INSERT INTO history (timestamp, cid, dbm, score, failed_heuristics, observed_at_ms, rf_settled) VALUES ('t', '3', -80, 100, 'OK', 2, 0)")
        assertEquals("1,2", single("SELECT group_concat(cid) FROM (SELECT cid FROM history WHERE ${SchemaV27.SETTLED_SQL} ORDER BY cid)"))
        assertEquals("(rf_settled IS NULL OR rf_settled = 1)", SchemaV27.SETTLED_SQL)
        assertEquals(null, settled(legacy))
    }

    // ------------------------------------------------------------------ repair 1: legacy mixed readings

    /** The reporter's 15 Nov walk as 3.1.8 stored it: the handover row carries the previous cell's PCI. */
    @Test fun `S22 15 Nov - the handover rows with the previous cell's PCI are flagged`() {
        val a1 = row("12696065", 402, 2950); val a2 = row("12696065", 402, 2950)
        val mixedB = row("12447746", 402, 2950)          // first row of the visit, PCI of 12696065
        val realB = row("12447746", 87, 2950, minutes = 5)   // periodic row, the real PCI
        val mixedC = row("11900161", 87, 2950)           // PCI of 12447746
        val realC = row("11900161", 333, 2950, minutes = 5)
        migrate()
        assertEquals("0", settled(mixedB)); assertEquals("0", settled(mixedC))
        listOf(a1, a2, realB, realC).forEach { assertEquals("row $it", null, settled(it)) }
        // What H15 would read for 12447746 now: only its real PCI.
        assertEquals("87", single("SELECT group_concat(DISTINCT pci) FROM history WHERE cid='12447746' AND ${SchemaV27.SETTLED_SQL}"))
    }

    @Test fun `a pair the cell also shows in the middle of a stay is its own and is kept`() {
        // Two sectors that really share PCI 245 on the same channel (the 11th handover of the report).
        row("242714375", 245, 1600); row("242714375", 245, 1600)
        val first = row("242737159", 245, 1600)
        row("242737159", 245, 1600, minutes = 5)           // not the first of the visit: its own pair
        migrate()
        assertEquals(null, settled(first))
    }

    @Test fun `a first row with its own PCI is not flagged`() {
        row("A", 1, 1301); val b = row("B", 2, 1301); val c = row("C", 2, 6400)
        migrate()
        assertEquals("different PCI", null, settled(b))
        assertEquals("same PCI, another channel", null, settled(c))
    }

    @Test fun `Pixel - same PCI on every cell, the previous cell's channel`() {
        row("79496980", 179, 1301); row("79496980", 179, 1301, minutes = 5)
        val mixed = row("79362070", 179, 1301)
        row("79362070", 179, 2850, minutes = 5); row("79362070", 179, 2850, minutes = 5)
        migrate()
        assertEquals("0", settled(mixed))
    }

    @Test fun `rows without PCI or channel, and the very first row, are left alone`() {
        val first = row("A", 9, 1301)
        val noRf = row("B", null, null)
        val noChannel = row("C", 9, null)
        migrate()
        listOf(first, noRf, noChannel).forEach { assertEquals(null, settled(it)) }
    }

    @Test fun `chain pollution - each cell inherits the previous one's pair`() {
        // A(1) -> B shown with 1 -> C shown with 1 as well (B's row was itself a mixed one).
        row("A", 1, 1301); row("A", 1, 1301)
        val b = row("B", 1, 1301); val c = row("C", 1, 1301)
        migrate()
        assertEquals("0", settled(b)); assertEquals("0", settled(c))
    }

    @Test fun `the repairs can run twice`() {
        row("A", 1, 1301); row("A", 1, 1301); val b = row("B", 1, 1301); row("B", 2, 1301, minutes = 5)
        migrate()
        SchemaV27.REPAIRS.forEach(::exec)
        assertEquals("0", settled(b))
        assertEquals("1", single("SELECT COUNT(*) FROM history WHERE rf_settled = 0"))
    }

    // ------------------------------------------------------------------ repair 2: isolated positions

    private val homeLat = 42.827; private val homeLon = 3.354
    private fun home(cid: String = "79362070", minutes: Long = 15) = row(cid, 179, 2850, homeLat, homeLon, minutes = minutes)
    private fun unlocated(cid: String = "79362070", minutes: Long = 15) = row(cid, 179, 2850, minutes = minutes)
    private fun located(id: String) = single("SELECT COUNT(*) FROM history WHERE id=$id AND lat IS NOT NULL AND lon IS NOT NULL AND gps_accuracy_m IS NOT NULL") == "1"
    private fun stripped(id: String) = single("SELECT COUNT(*) FROM history WHERE id=$id AND lat IS NULL AND lon IS NULL AND gps_accuracy_m IS NULL") == "1"

    /** The rows of the author's phone, in the shape they were written: one row every 15 minutes, most without position. */
    @Test fun `the field rows lose their coordinates and nothing else`() {
        repeat(4) { home() }
        // 2026-11-30 18:03 — one row 12 km away, home again 75 minutes later.
        val nov30 = row("79362070", 179, 2850, 42.937, 3.357, minutes = 15)
        unlocated(); unlocated(); unlocated(); unlocated(); home()
        // 2026-12-19 17:08 — one row 38 km away between two rows at home three hours apart.
        unlocated()
        val dec19 = row("79362070", 179, 2850, 43.166, 3.325, minutes = 15)
        repeat(9) { unlocated() }; home()
        // 2026-12-21 16:33 and 16:34 — the alarm: the same fix 129 km away written twice; the next
        // row with a position came 39 hours later.
        unlocated()
        val dec21a = row("79362070", 179, 2850, 42.976, -0.075, minutes = 15)
        val dec21b = row("79362070", 179, 2850, 42.976, -0.075, minutes = 1)
        repeat(5) { unlocated(minutes = 468) }; home()
        // 2026-11-11 15:00 and 15:01 — Soria, 105 km: two rows, the second on the other home cell.
        repeat(3) { home("79496980") }
        val nov11a = row("79362070", 179, 2850, 41.957, -2.140, minutes = 15)
        val nov11b = row("79496980", 179, 1301, 41.957, -2.140, minutes = 1)
        home()
        // 2026-11-03 20:25 — 6.4 km.
        val nov03 = row("79362070", 179, 2850, 42.827, 3.432, minutes = 5)
        home(minutes = 21)

        val locatedBefore = single("SELECT COUNT(*) FROM history WHERE lat IS NOT NULL")!!.toInt()
        migrate()
        val bogus = listOf(nov30, dec19, dec21a, dec21b, nov11a, nov11b, nov03)
        bogus.forEach { id -> assertTrue("row $id", stripped(id)) }
        assertEquals("the rows at home keep theirs", (locatedBefore - bogus.size).toString(), single("SELECT COUNT(*) FROM history WHERE lat IS NOT NULL"))
        assertEquals("the rows themselves stay", "79362070|179|-90", single("SELECT cid || '|' || pci || '|' || dbm FROM history WHERE id=$dec21a"))
    }

    @Test fun `a real trip keeps its positions - other cells, or more than two rows away`() {
        repeat(4) { home() }
        // Away on cells never seen at home: one row, then two rows.
        val one = row("B", 2, 1301, homeLat + 0.2, homeLon, minutes = 20)
        home(minutes = 20)
        val two = listOf(row("C", 3, 1301, homeLat + 0.3, homeLon, minutes = 30), row("D", 4, 1301, homeLat + 0.3, homeLon, minutes = 5))
        home(minutes = 30)
        // Three rows away, even on the home cell (a long stay is not one bogus fix).
        val three = (1..3).map { row("79362070", 179, 2850, homeLat + 0.2, homeLon + it * 0.0001, minutes = 8) }
        home()
        migrate()
        (listOf(one) + two + three).forEach { assertTrue("row $it", located(it)) }
    }

    // ------------------------------------------------ known limits, pinned (review of 3.2.1)

    /**
     * A large cell does serve two places more than 5.5 km apart. A real trip that stayed on a cell
     * known at home and left one or two located rows is indistinguishable, for this repair, from
     * the bogus fix it was written for: the coordinates are cleared. Three rows away are kept.
     */
    @Test fun `known limit - a real trip on the same large cell with one or two located rows loses them`() {
        exec(SchemaV27.STATEMENTS.single())
        val cell = "8000001"
        val ids = List(4) { home(cell) } + row(cell, 179, 2850, homeLat + 0.08, homeLon) + List(2) { home(cell) }
        exec(SchemaV27.NULL_ISOLATED_POSITIONS)
        assertTrue("one row 8 km away, same cell: cleared", stripped(ids[4]))
        assertTrue(ids.filterIndexed { i, _ -> i != 4 }.all(::located))

        exec("DELETE FROM history")
        val two = List(4) { home(cell) } + row(cell, 179, 2850, homeLat + 0.08, homeLon) +
            row(cell, 179, 2850, homeLat + 0.081, homeLon) + List(2) { home(cell) }
        exec(SchemaV27.NULL_ISOLATED_POSITIONS)
        assertTrue("two located rows away, next to each other: both cleared", stripped(two[4]) && stripped(two[5]))
        assertTrue(two.filterIndexed { i, _ -> i != 4 && i != 5 }.all(::located))

        exec("DELETE FROM history")
        val three = List(4) { home(cell) } + List(3) { row(cell, 179, 2850, homeLat + 0.08, homeLon) } + List(2) { home(cell) }
        exec(SchemaV27.NULL_ISOLATED_POSITIONS)
        assertTrue("three rows away are a stay, not an odd fix: kept", three.all(::located))
    }

    /** Clearing a position changes the neighbours of the others: a second pass can clear more. */
    @Test fun `known limit - the position repair is not idempotent, so it runs once`() {
        exec(SchemaV27.STATEMENTS.single())
        val a = homeLat; val o = homeLon
        val track = listOf(
            "8000001" to (a to o + 0.08), "8000001" to (a + 0.16 to o), "8000001" to (a + 0.08 to o), "8000001" to (a + 0.16 to o),
            "8000001" to (a to o + 0.08), "8000001" to (a to o), "8000001" to (a + 0.16 to o), "8000002" to (a to o + 0.08),
            "8000001" to (a to o + 0.08), "8000001" to (a to o)
        )
        track.forEach { (cid, p) -> row(cid, 179, 2850, p.first, p.second) }
        fun cleared() = single("SELECT COUNT(*) FROM history WHERE lat IS NULL")!!.toInt()
        exec(SchemaV27.NULL_ISOLATED_POSITIONS); val first = cleared()
        exec(SchemaV27.NULL_ISOLATED_POSITIONS); val second = cleared()
        assertTrue("the second pass cleared more ($first, then $second)", second > first)
        // The wiring is what protects the data: the repairs run only when the column was just added.
        val helper = java.io.File("src/main/java/com/alexisgordr/icdetector/storage/CellDbHelper.kt").readText()
        val apply = helper.substringAfter("private fun applySchemaV27(db: SQLiteDatabase) {").substringBefore("\n    }\n")
        assertTrue(apply.contains("if (columnAdded) SchemaV27.REPAIRS.forEach"))
    }

    @Test fun `the cell must be known at the place left - three located rows there`() {
        home(); home()                                                            // only two rows at home
        val far = row("79362070", 179, 2850, homeLat + 0.5, homeLon, minutes = 10)
        row("X", 9, 1301, homeLat, homeLon, minutes = 10)                         // back, on another cell
        migrate()
        assertTrue(located(far))
        assertEquals(3, SchemaV27.CELL_KNOWN_ROWS)
    }

    @Test fun `one far row is kept when the phone did not come back to where it was`() {
        repeat(4) { home() }
        val oneWay = row("79362070", 179, 2850, homeLat + 0.3, homeLon, minutes = 5)     // and then stays away
        row("C", 3, 1301, homeLat + 0.4, homeLon, minutes = 5)
        row("C", 3, 1301, homeLat + 0.4, homeLon, minutes = 5)
        row("C", 3, 1301, homeLat + 0.4, homeLon, minutes = 5)
        migrate()
        assertTrue(located(oneWay))
    }

    @Test fun `a short hop near home is not touched`() {
        repeat(4) { home() }
        val hop = row("79362070", 179, 2850, homeLat + 0.03, homeLon, minutes = 5)       // 3.3 km
        home(minutes = 5)
        migrate()
        assertTrue(located(hop))
    }

    @Test fun `rows without position are ignored when looking for the neighbours`() {
        repeat(3) { home() }
        unlocated()
        val bogus = row("79362070", 179, 2850, homeLat + 1.0, homeLon, minutes = 3)
        unlocated()
        home(minutes = 3)
        migrate()
        assertTrue(stripped(bogus))
    }

    // ------------------------------------------------------------------ wiring

    @Test fun `the migration adds one column and CellDbHelper runs it on create and upgrade`() {
        assertEquals(listOf("ALTER TABLE history ADD COLUMN rf_settled INTEGER"), SchemaV27.STATEMENTS)
        assertEquals(27, SchemaV27.VERSION)
        assertEquals(listOf(SchemaV27.FLAG_LEGACY_MIXED, SchemaV27.NULL_ISOLATED_POSITIONS), SchemaV27.REPAIRS)
        val helper = listOf(File("src/main/java/com/alexisgordr/icdetector/storage/CellDbHelper.kt"),
            File("app/src/main/java/com/alexisgordr/icdetector/storage/CellDbHelper.kt")).first { it.exists() }.readText()
        assertTrue(helper.contains("const val DATABASE_VERSION = SchemaV27.VERSION"))
        assertTrue(helper.contains("if (oldVersion < 27) applySchemaV27(db)"))
        val apply = helper.substringAfter("private fun applySchemaV27(db: SQLiteDatabase) {").substringBefore("\n    }\n")
        assertTrue(apply.contains("applySchemaV26(db)"))
        assertTrue("the repairs run only when the column was just added", apply.contains("if (columnAdded) SchemaV27.REPAIRS.forEach { repair ->"))
        assertTrue("a failed repair does not keep the database from opening", apply.substringAfter("SchemaV27.REPAIRS.forEach").contains("catch (e: android.database.sqlite.SQLiteException)"))
        assertTrue(helper.substringAfter("override fun onCreate(db: SQLiteDatabase) {").substringBefore("override fun onUpgrade").contains("applySchemaV27(db)"))
        // Written, and read by every rule that learns RF from the history.
        assertTrue(helper.contains("if (rfSettled != null) put(COLUMN_RF_SETTLED, if (rfSettled) 1 else 0)"))
        assertEquals("baseline, fingerprint, RF stability (maturity and rows) and sibling PCIs", 5, Regex("AND \\\$SETTLED_ROWS").findAll(helper).count())
        assertTrue("trust evidence and H11 history drop the RF of an unsettled row, not the row",
            Regex("val rfUsable = ").findAll(helper).count() == 2)
        assertTrue("the H13 baseline is per carrier and limited inside the zone",
            helper.contains("val sameCarrier = arfcn == null || cursor.isNull(3) || cursor.getInt(3) == arfcn") &&
                helper.contains("AND \${GeoBox.sql(COLUMN_LAT, COLUMN_LON)}"))
    }

    private fun exec(sql: String) { db.createStatement().use { it.execute(sql) } }
    private fun single(sql: String): String? = db.createStatement().use { st -> st.executeQuery(sql).use { rs -> if (rs.next()) rs.getString(1) else null } }
}
