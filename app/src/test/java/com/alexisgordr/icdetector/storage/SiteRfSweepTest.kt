package com.alexisgordr.icdetector.storage

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.sql.Connection
import java.sql.DriverManager

/** 3.2.0 (#47) — The sweep on open asks before it writes, and still removes what it removed. */
class SiteRfSweepTest {
    private lateinit var db: Connection

    @Before fun open() {
        db = DriverManager.getConnection("jdbc:sqlite::memory:")
        exec("CREATE TABLE site_rf_neighbours (site_key TEXT NOT NULL, fingerprint TEXT NOT NULL, radio TEXT NOT NULL, arfcn INTEGER NOT NULL, pci INTEGER NOT NULL, mcc TEXT, mnc TEXT, tac TEXT, first_seen_ms INTEGER NOT NULL, last_seen_ms INTEGER NOT NULL, observations INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(site_key,fingerprint))")
        exec("CREATE TABLE site_rf_neighbour_days (site_key TEXT NOT NULL, fingerprint TEXT NOT NULL, day TEXT NOT NULL, PRIMARY KEY(site_key,fingerprint,day))")
    }
    @After fun close() = db.close()

    private fun exec(sql: String) { db.createStatement().use { it.execute(sql) } }
    private fun int(sql: String) = db.createStatement().use { st -> st.executeQuery(sql).use { it.next(); it.getInt(1) } }
    private fun needed() = int(SiteRfSweep.NEEDED) != 0
    private fun neighbour(radio: String, arfcn: Int, pci: Int, fingerprint: String = "RFCTX:v1:$radio:$arfcn:$pci", site: String = "s") {
        exec("INSERT INTO site_rf_neighbours (site_key, fingerprint, radio, arfcn, pci, first_seen_ms, last_seen_ms) VALUES ('$site', '$fingerprint', '$radio', $arfcn, $pci, 1, 1)")
        exec("INSERT INTO site_rf_neighbour_days (site_key, fingerprint, day) VALUES ('$site', '$fingerprint', '2026-12-01')")
    }

    @Test fun `empty tables and valid context need no sweep`() {
        assertEquals(false, needed())
        neighbour("LTE", 1301, 179); neighbour("NR", 636666, 1007); neighbour("UMTS", 10713, 511)
        assertEquals(false, needed())
        SiteRfSweep.STATEMENTS.forEach(::exec)
        assertEquals("and the sweep would have deleted nothing", 3, int("SELECT COUNT(*) FROM site_rf_neighbours"))
        assertEquals(3, int("SELECT COUNT(*) FROM site_rf_neighbour_days"))
    }

    @Test fun `an impossible context is found and removed with its days, the rest stays`() {
        neighbour("LTE", 1301, 179)
        neighbour("LTE", 1301, 504)                                   // PCI out of range
        neighbour("NR", 2147483647, 1)                                // sentinel channel
        neighbour("GSM", 50, 1)                                       // not an RF-context technology
        neighbour("LTE", 6400, 41, fingerprint = "RFCTX:v0:old")      // fingerprint of another format
        assertTrue(needed())
        SiteRfSweep.STATEMENTS.forEach(::exec)
        assertEquals(1, int("SELECT COUNT(*) FROM site_rf_neighbours"))
        assertEquals(1, int("SELECT COUNT(*) FROM site_rf_neighbour_days"))
        assertEquals(179, int("SELECT pci FROM site_rf_neighbours"))
        assertEquals(false, needed())
    }

    @Test fun `days left without their neighbour are found and removed`() {
        neighbour("LTE", 1301, 179)
        exec("INSERT INTO site_rf_neighbour_days (site_key, fingerprint, day) VALUES ('s', 'RFCTX:v1:LTE:9:9', '2026-12-01')")
        assertTrue(needed())
        SiteRfSweep.STATEMENTS.forEach(::exec)
        assertEquals(1, int("SELECT COUNT(*) FROM site_rf_neighbour_days"))
        assertEquals(false, needed())
    }

    @Test fun `onOpen reads first and opens the write transaction only when needed`() {
        val helper = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }
            .resolve("com/alexisgordr/icdetector/storage/CellDbHelper.kt").readText()
        val onOpen = helper.substringAfter("override fun onOpen(db: SQLiteDatabase) {").substringBefore("\n    }\n")
        val check = onOpen.indexOf("val needed = db.rawQuery(SiteRfSweep.NEEDED, null).use { it.moveToFirst() && it.getInt(0) != 0 }")
        assertTrue(check > 0)
        assertTrue(onOpen.indexOf("if (!needed) return") in check until onOpen.indexOf("db.beginTransaction()"))
        assertTrue(onOpen.contains("SiteRfSweep.STATEMENTS.forEach(db::execSQL)"))
        assertEquals("no DELETE written by hand any more", false, onOpen.contains("DELETE FROM"))
    }
}
