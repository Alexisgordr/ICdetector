package com.alexisgordr.icdetector.core

import com.alexisgordr.icdetector.backup.BackupSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 3.2.1 — The optional notice for signals under test: off by default, never part of the engine. */
class ExperimentalNoticesTest {
    private val main = listOf(File("src/main"), File("app/src/main")).first { it.exists() }
    private fun src(path: String) = main.resolve("java/com/alexisgordr/icdetector/$path").readText()
    private val tac = IdentityConsistencyShadow.tacLine("40001", "40000", rfSettled = true)
    private val width = IdentityConsistencyShadow.bandwidthLine(5_000, 20_000)

    @Test fun `off by default and nothing is notified while off`() {
        assertFalse(ExperimentalNotices.DEFAULT_ENABLED)
        assertNull(ExperimentalNotices.body(enabled = false, newLines = listOf(tac, width)))
    }

    @Test fun `on - the new lines are the text and no new line is no notification`() {
        assertEquals(tac, ExperimentalNotices.body(true, listOf(tac)))
        assertEquals("$tac\n$width", ExperimentalNotices.body(true, listOf(tac, width)))
        assertNull(ExperimentalNotices.body(true, emptyList()))
        assertNull(ExperimentalNotices.body(true, listOf("", "  ")))
    }

    @Test fun `repeated lines are said once and the text is bounded`() {
        assertEquals(tac, ExperimentalNotices.body(true, listOf(tac, tac, " $tac ")))
        val many = (1..10).map { "línea $it" }
        assertEquals(ExperimentalNotices.MAX_LINES, ExperimentalNotices.body(true, many)!!.lines().size)
    }

    @Test fun `a forensic case is asked for exactly when a notification is`() {
        assertFalse(ExperimentalNotices.opensCase(enabled = false, newLines = listOf(tac)))
        assertTrue(ExperimentalNotices.opensCase(enabled = true, newLines = listOf(tac)))
        assertFalse(ExperimentalNotices.opensCase(enabled = true, newLines = emptyList()))
        assertFalse(ExperimentalNotices.opensCase(enabled = true, newLines = listOf(" ")))
    }

    @Test fun `the text says it does not score`() {
        assertTrue(ExperimentalNotices.body(true, listOf(tac))!!.contains(IdentityConsistencyShadow.NOT_SCORED.trim()))
    }

    @Test fun `the setting is saved in a backup and a backup without it leaves it off`() {
        assertEquals(BackupSettings.Type.BOOLEAN, BackupSettings.KEYS[ExperimentalNotices.PREF_ENABLED])
        assertEquals(false, BackupSettings.DEFAULTS_FOR_MISSING[ExperimentalNotices.PREF_ENABLED])
        assertEquals(false, BackupSettings.fromJson("{}")[ExperimentalNotices.PREF_ENABLED])
        assertEquals(true, BackupSettings.fromJson("{\"experimental_signal_notices\":true}")[ExperimentalNotices.PREF_ENABLED])
    }

    @Test fun `wiring - a switch in Settings, the service asks the setting, and the engine never sees it`() {
        val settings = src("ui/SettingsScreen.kt")
        assertTrue(settings.contains("prefs.getBoolean(ExperimentalNotices.PREF_ENABLED, ExperimentalNotices.DEFAULT_ENABLED)"))
        assertTrue(settings.contains("putBoolean(ExperimentalNotices.PREF_ENABLED, experimentalNotices)"))
        assertTrue(settings.contains("R.string.experimental_notices_title") && settings.contains("R.string.experimental_notices_description"))
        val service = src("service/MiniICService.kt")
        assertTrue(service.contains("com.alexisgordr.icdetector.core.ExperimentalNotices.body("))
        assertTrue(service.contains("ServiceNotificationController.notifyExperimentalSignal("))
        // Silent channel, its own id, and a failure to show it is swallowed.
        val notifications = src("service/ServiceNotificationController.kt")
        val notify = notifications.substringAfter("fun notifyExperimentalSignal(").substringBefore("\n        }\n")
        assertTrue(notify.contains("NotificationCompat.Builder(context, CHANNEL_ID)"))
        assertTrue(notify.contains("EXPERIMENTAL_SIGNAL_NOTIFICATION_ID") && notify.contains("catch (_: SecurityException)"))
        assertFalse(notify.contains("ALERT_CHANNEL_ID"))
        // A settle wait that expired is not a confirmed radio reading for the signals under test.
        assertTrue(service.contains("rfSettled = rfSettle?.let { it.settled && !it.expired } ?: true"))
        // The case request waits for a published cycle and is consumed once.
        assertTrue(service.contains("identityCasePending.offer(shadowOutcome.newEvidence, SystemClock.elapsedRealtime())") && service.contains("identityCasePending.take("))
        assertEquals("cleared when the history is cleared and on a stop", 2, Regex("identityCasePending\\.clear\\(\\)").findAll(service).count())
        assertTrue(service.substringAfter("private fun shutdownCollection(").substringBefore("locationController.destroy()").contains("identityCasePending.clear()"))
        assertTrue("the evidence reaches the recorder", service.contains("identityEvidence = identityCaseEvidence.orEmpty()"))
        assertTrue(service.contains("com.alexisgordr.icdetector.forensics.ObservationCaseSignal.choose("))
        // Nothing that evaluates, scores or stores rows knows the setting exists. (The forensic
        // recorder only receives a signal, like Stable-Site's, and cannot answer the detector.)
        for (path in listOf("core/ThreatAnalyzer.kt", "core/ScoreModel.kt", "core/TemporalConfidence.kt", "core/LocalCellTrustEngine.kt",
            "forensics/ForensicRecorder.kt", "service/SecurityAlertController.kt", "service/ObservationPersistenceController.kt")) {
            assertFalse(path, src(path).contains("ExperimentalNotices") || src(path).contains("IdentityConsistencyShadow"))
        }
        // Both languages have the three texts.
        for (values in listOf("values", "values-es")) {
            val strings = main.resolve("res/$values/strings.xml").readText()
            listOf("experimental_notices_title", "experimental_notices_description", "experimental_signal_title")
                .forEach { assertTrue("$values/$it", strings.contains("name=\"$it\"")) }
        }
    }
}
