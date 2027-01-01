package com.alexisgordr.icdetector.storage

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.sql.Connection
import java.sql.DriverManager

/** 3.2.1 — The two shadow queries on real SQLite, parameters as TEXT (as Android binds them). */
class IdentityConsistencySqlTest {
    private lateinit var db: Connection

    @Before fun open() {
        db = DriverManager.getConnection("jdbc:sqlite::memory:")
        db.createStatement().use {
            it.execute(
                "CREATE TABLE history (id INTEGER PRIMARY KEY AUTOINCREMENT, timestamp TEXT, cid TEXT, mnc TEXT, " +
                    "tac TEXT, mcc TEXT, radio TEXT, arfcn INTEGER, bandwidth_khz INTEGER, rf_settled INTEGER)"
            )
        }
    }

    @After fun close() = db.close()

    private fun row(
        day: String, tac: String? = "40000", khz: Int? = 20_000, settled: Int? = 1, cid: String = "8000001",
        arfcn: Int? = 1301, radio: String = "LTE", mnc: String = "07", mcc: String = "214", times: Int = 1
    ) = repeat(times) { i ->
        db.prepareStatement("INSERT INTO history (timestamp,cid,mnc,tac,mcc,radio,arfcn,bandwidth_khz,rf_settled) VALUES (?,?,?,?,?,?,?,?,?)").use { st ->
            st.setString(1, "$day 10:%02d:00".format(i % 60)); st.setString(2, cid); st.setString(3, mnc); st.setString(4, tac)
            st.setString(5, mcc); st.setString(6, radio); st.setObject(7, arfcn); st.setObject(8, khz); st.setObject(9, settled)
            st.executeUpdate()
        }
    }

    private fun query(sql: String, args: Array<String>): Map<String, Pair<Int, Int>> =
        db.prepareStatement(sql).use { st ->
            args.forEachIndexed { i, a -> st.setString(i + 1, a) }
            st.executeQuery().use { rs ->
                buildMap { while (rs.next()) put(rs.getString(1), rs.getInt(2) to rs.getInt(3)) }
            }
        }

    private fun tacs(cid: String = "8000001", radio: String = "LTE") =
        query(IdentityConsistencySql.TAC_SIGHTINGS, IdentityConsistencySql.tacArgs(cid, "07", "214", radio))

    private fun widths(arfcn: Int = 1301, tac: String = "40000") =
        query(IdentityConsistencySql.BANDWIDTH_SIGHTINGS, IdentityConsistencySql.bandwidthArgs("8000001", "07", tac, "214", "LTE", arfcn))

    @Test fun `TAC sightings count rows and distinct days per TAC`() {
        row("2026-11-01", times = 5); row("2026-11-02", times = 7); row("2026-11-03", tac = "40001", times = 2)
        assertEquals(mapOf("40000" to (12 to 2), "40001" to (2 to 1)), tacs())
    }

    @Test fun `TAC sightings look across the TAC but not across cell, operator or radio`() {
        row("2026-11-01"); row("2026-11-01", cid = "8000002"); row("2026-11-01", mnc = "01"); row("2026-11-01", mcc = "208")
        row("2026-11-01", radio = "NR", tac = "40009")
        assertEquals(mapOf("40000" to (1 to 1)), tacs())
        assertEquals(mapOf("40009" to (1 to 1)), tacs(radio = "NR"))
        assertTrue(tacs(cid = "999").isEmpty())
    }

    @Test fun `unsettled rows are not history and rows from before schema 27 are`() {
        row("2026-11-01", tac = "40001", khz = 10_000, settled = 0, times = 30)
        row("2026-11-01", settled = null, times = 3); row("2026-11-02", settled = 1)
        assertEquals(mapOf("40000" to (4 to 2)), tacs())
        assertEquals(mapOf("20000" to (4 to 2)), widths())
        assertTrue(widths(tac = "40001").isEmpty())
    }

    @Test fun `a row without TAC is in no group`() {
        row("2026-11-01", tac = null); row("2026-11-01")
        assertEquals(mapOf("40000" to (1 to 1)), tacs())
    }

    @Test fun `bandwidth sightings are per full identity and channel`() {
        row("2026-11-01", times = 4); row("2026-11-02", times = 6); row("2026-11-02", khz = 10_000)
        row("2026-11-03", arfcn = 2850, khz = 10_000, times = 3)   // another carrier of the same cell
        row("2026-11-03", tac = "40001", khz = 5_000, times = 2)   // the same Cell ID under another TAC
        row("2026-11-03", khz = null, times = 9)                   // modem did not report it
        row("2026-11-03", arfcn = null, times = 2)
        assertEquals(mapOf("20000" to (10 to 2), "10000" to (1 to 1)), widths())
        assertEquals(mapOf("10000" to (3 to 1)), widths(arfcn = 2850))
        assertEquals(mapOf("5000" to (2 to 1)), widths(tac = "40001"))
    }

    @Test fun `both queries also say when each value was first and last seen`() {
        row("2026-11-01", times = 2); row("2026-11-09", times = 3); row("2026-11-05", tac = "40001")
        fun span(sql: String, args: Array<String>): Map<String, Pair<String, String>> = db.prepareStatement(sql).use { st ->
            args.forEachIndexed { i, a -> st.setString(i + 1, a) }
            st.executeQuery().use { rs -> buildMap { while (rs.next()) put(rs.getString(1), rs.getString(4) to rs.getString(5)) } }
        }
        assertEquals(
            mapOf("40000" to ("2026-11-01 10:00:00" to "2026-11-09 10:02:00"), "40001" to ("2026-11-05 10:00:00" to "2026-11-05 10:00:00")),
            span(IdentityConsistencySql.TAC_SIGHTINGS, IdentityConsistencySql.tacArgs("8000001", "07", "214", "LTE"))
        )
        assertEquals(
            mapOf("20000" to ("2026-11-01 10:00:00" to "2026-11-09 10:02:00")),
            span(IdentityConsistencySql.BANDWIDTH_SIGHTINGS, IdentityConsistencySql.bandwidthArgs("8000001", "07", "40000", "214", "LTE", 1301))
        )
    }

    @Test fun `the channel is bound as text and still matches the integer column`() {
        row("2026-11-01")
        assertEquals(1, widths(arfcn = 1301).size)
        assertTrue(widths(arfcn = 130).isEmpty())
    }
}
