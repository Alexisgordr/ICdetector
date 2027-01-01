package com.alexisgordr.icdetector.storage

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.sql.Connection
import java.sql.DriverManager

/** 3.2.1 — The "recent case for this cell" question on real SQLite, with the tables as the app creates them. */
class ForensicDedupSqlTest {
    private lateinit var db: Connection
    private val cell = "214-07-40000-8000001-LTE"
    private val sql = ForensicDedupSql.recentCase(ObservationTime.sinceClause("c.created_at_ms", "c.created_at"))

    @Before fun open() {
        db = DriverManager.getConnection("jdbc:sqlite::memory:")
        db.createStatement().use {
            it.execute("CREATE TABLE forensic_cases (id INTEGER PRIMARY KEY AUTOINCREMENT, case_code TEXT NOT NULL, " +
                "created_at TEXT NOT NULL, updated_at TEXT NOT NULL, closed_at TEXT, state TEXT NOT NULL, " +
                "cell_identity TEXT NOT NULL, highest_phase INTEGER NOT NULL, confirmed INTEGER NOT NULL DEFAULT 0, " +
                "created_at_ms INTEGER, updated_at_ms INTEGER)")
            it.execute("CREATE TABLE forensic_samples (id INTEGER PRIMARY KEY AUTOINCREMENT, case_id INTEGER NOT NULL, " +
                "wall_time_ms INTEGER NOT NULL, elapsed_time_ms INTEGER NOT NULL, event TEXT NOT NULL, payload_json TEXT NOT NULL)")
        }
    }

    @After fun close() = db.close()

    private fun case(code: String, vararg events: String, identity: String = cell, atMs: Long? = 1_000_000L, atText: String = "2026-12-31 10:00:00") {
        db.prepareStatement("INSERT INTO forensic_cases (case_code,created_at,updated_at,state,cell_identity,highest_phase,created_at_ms) VALUES (?,?,?,?,?,0,?)", 1).use { st ->
            st.setString(1, code); st.setString(2, atText); st.setString(3, atText); st.setString(4, "READY"); st.setString(5, identity); st.setObject(6, atMs)
            st.executeUpdate()
            val id = st.generatedKeys.use { it.next(); it.getLong(1) }
            // An event written as "*NAME" is the sample that opened the case for a signal under test.
            for (e in events) db.prepareStatement("INSERT INTO forensic_samples (case_id,wall_time_ms,elapsed_time_ms,event,payload_json) VALUES (?,0,0,?,?)").use { s ->
                val opener = e.startsWith("*")
                s.setLong(1, id); s.setString(2, e.removePrefix("*"))
                s.setString(3, if (opener) org.json.JSONObject().put("schemaVersion", 1).put("caseOpenedBy", "SIGNAL_UNDER_TEST").put("score", 100).toString()
                    else org.json.JSONObject().put("schemaVersion", 1).put("score", 100).toString())
                s.executeUpdate()
            }
        }
    }

    private fun recent(identity: String = cell, sinceMs: Long = 500_000L): Boolean =
        db.prepareStatement(sql).use { st ->
            st.setString(1, identity); st.setString(2, sinceMs.toString()); st.setString(3, "2026-12-31 09:00:00")
            st.executeQuery().use { it.next() }
        }

    @Test fun `the event name is the recorder's`() {
        assertEquals("IDENTITY_SIGNAL_UNDER_TEST", ForensicDedupSql.SIGNAL_UNDER_TEST_EVENT)
    }

    @Test fun `as before - an alarm case, a trust contradiction and a site observation count`() {
        assertFalse(recent())
        case("ICD-20261231-0001", "OBSERVATION", "ANOMALY_STARTED")
        assertTrue(recent())
    }

    @Test fun `as before - each of the earlier observation kinds counts`() {
        for (event in listOf("TRUST_CONTRADICTION", "TRUST_CONTRADICTION_ON_START", "STABLE_SITE_NEW_SERVING", "TRUST_CONTRADICTION_AND_ANOMALY_STARTED")) {
            db.createStatement().use { it.execute("DELETE FROM forensic_samples"); it.execute("DELETE FROM forensic_cases") }
            case("ICD-OBS-20261231-0001", "OBSERVATION", event)
            assertTrue(event, recent())
        }
    }

    @Test fun `as before - a case without samples, of another cell or too old does not count`() {
        case("ICD-20261231-0001")
        assertFalse("no sample", recent())
        case("ICD-20261231-0002", "ANOMALY_STARTED", identity = "214-07-40000-8000002-LTE")
        assertFalse("another cell", recent())
        case("ICD-20261231-0003", "ANOMALY_STARTED", atMs = 100_000L)
        assertFalse("before the window", recent())
        // A case from before schema 20 has no instant and is compared by its text.
        case("ICD-20261231-0004", "ANOMALY_STARTED", atMs = null, atText = "2026-12-31 09:30:00")
        assertTrue(recent())
    }

    @Test fun `a case opened only by a signal under test does not silence the others`() {
        case("ICD-OBS-20261231-0001", "OBSERVATION", "OBSERVATION", "*IDENTITY_SIGNAL_UNDER_TEST", "OBSERVATION")
        assertFalse(recent())
        // Another case of the same cell, of an earlier kind, does.
        case("ICD-OBS-20261231-0002", "OBSERVATION", "TRUST_CONTRADICTION_ON_START")
        assertTrue(recent())
    }

    @Test fun `the reason is read from the opening sample, not from the event names`() {
        // The detector had something to say in that cycle, so the sample is not named after the signal.
        case("ICD-OBS-20261231-0001", "OBSERVATION", "*RECOVERY_STARTED", "OBSERVATION")
        assertFalse("still only a signal under test", recent())
        db.createStatement().use { it.execute("DELETE FROM forensic_samples"); it.execute("DELETE FROM forensic_cases") }
        case("ICD-OBS-20261231-0002", "*PHASE_CHANGED")
        assertFalse(recent())
        // And the event name alone, without the mark, is not the reason.
        db.createStatement().use { it.execute("DELETE FROM forensic_samples"); it.execute("DELETE FROM forensic_cases") }
        case("ICD-OBS-20261231-0003", "OBSERVATION", "IDENTITY_SIGNAL_UNDER_TEST")
        assertTrue("a signal stored in a case that something else opened", recent())
    }

    @Test fun `what the minute before holds is not this case's evidence`() {
        // A trust contradiction or a site observation of another cell, recorded before the case opened.
        case("ICD-OBS-20261231-0001", "TRUST_CONTRADICTION", "OBSERVATION", "STABLE_SITE_NEW_SERVING", "*IDENTITY_SIGNAL_UNDER_TEST", "OBSERVATION")
        assertFalse(recent())
    }

    @Test fun `a contradiction or a site observation stored after it opened makes it count`() {
        case("ICD-OBS-20261231-0001", "OBSERVATION", "*IDENTITY_SIGNAL_UNDER_TEST", "OBSERVATION", "STABLE_SITE_NEW_SERVING")
        assertTrue(recent())
        db.createStatement().use { it.execute("DELETE FROM forensic_samples"); it.execute("DELETE FROM forensic_cases") }
        case("ICD-OBS-20261231-0002", "*IDENTITY_SIGNAL_UNDER_TEST", "TRUST_CONTRADICTION")
        assertTrue(recent())
    }

    @Test fun `a case of a signal under test that became an alarm counts`() {
        // promoteForensicCase turns ICD-OBS- into ICD-: the detector started an episode.
        case("ICD-20261231-0001", "*IDENTITY_SIGNAL_UNDER_TEST", "ANOMALY_STARTED")
        assertTrue(recent())
    }

    @Test fun `the mark is the one the recorder writes`() {
        val written = org.json.JSONObject().put("schemaVersion", 1)
            .put(ForensicDedupSql.OPENED_BY_KEY, ForensicDedupSql.OPENED_BY_SIGNAL_UNDER_TEST).put("score", 100).toString()
        assertTrue(written, written.contains(ForensicDedupSql.OPENED_BY_SIGNAL_UNDER_TEST_JSON))
        assertEquals("caseOpenedBy", ForensicDedupSql.OPENED_BY_KEY)
        assertEquals("SIGNAL_UNDER_TEST", ForensicDedupSql.OPENED_BY_SIGNAL_UNDER_TEST)
    }

    @Test fun `an observation case with only plain samples counts, as before`() {
        case("ICD-OBS-20261231-0001", "OBSERVATION", "OBSERVATION")
        assertTrue(recent())
    }
}
