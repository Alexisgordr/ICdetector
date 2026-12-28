package com.alexisgordr.icdetector.core

import com.alexisgordr.icdetector.core.LegacyNetworkCallLabel.Notice
import com.alexisgordr.icdetector.core.LegacyNetworkEpisodeGate.Trigger
import com.alexisgordr.icdetector.ui.localizeTerminalLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 3.2.0 (#61) — The 2G/3G notice and voice calls without VoLTE. The gate and the label run together
 * here exactly as SecurityAlertController runs them: one reading every 3 seconds.
 */
class LegacyNetworkCallLabelTest {
    private class Phone {
        val gate = LegacyNetworkEpisodeGate()
        val label = LegacyNetworkCallLabel()
        private var previous: String? = null
        var now = 100_000L
        /** One reading. Returns the notice to post, if any. */
        fun read(network: String, call: Boolean?, afterMs: Long = 3_000L): Notice? {
            now += afterMs
            val opened = gate.observe(network, previous, now)
            previous = network
            return label.observe(opened, gate.open, LegacyNetwork.isLegacy(network), call, now)
        }
        fun stay(network: String, call: Boolean?, seconds: Int): List<Notice> = (1..seconds / 3).mapNotNull { read(network, call) }
    }

    @Test fun `an episode that starts while idle is a normal notice, as before`() {
        val p = Phone()
        p.read("4G LTE", false)
        assertEquals(Notice.NORMAL, p.read("3G UMTS", false))
        assertEquals("one notice per episode", emptyList<Notice>(), p.stay("3G UMTS", false, 300))
    }

    @Test fun `an episode that starts during a call is labelled, and says nothing more if the phone returns to 4G`() {
        val p = Phone()
        p.read("4G LTE", true)                                    // dialling: off-hook before the fallback
        assertEquals(Notice.DURING_CALL, p.read("3G UMTS", true))
        assertEquals(emptyList<Notice>(), p.stay("3G UMTS", true, 600))     // a ten-minute call
        assertNull(p.read("3G UMTS", false))                      // hung up
        assertNull(p.read("4G LTE", false))                       // back on 4G three seconds later
        assertEquals(emptyList<Notice>(), p.stay("4G LTE", false, 120))
        assertFalse(p.gate.open)
    }

    @Test fun `still on 2G-3G a minute after the call ends is a full notice, once`() {
        val p = Phone()
        p.read("4G LTE", true)
        assertEquals(Notice.DURING_CALL, p.read("2G GSM", true))
        p.stay("2G GSM", true, 60)
        assertEquals("57 s after hanging up: not yet", emptyList<Notice>(), p.stay("2G GSM", false, 57))
        assertEquals(listOf(Notice.PERSISTS_AFTER_CALL), p.stay("2G GSM", false, 9))
        assertEquals(emptyList<Notice>(), p.stay("2G GSM", false, 600))
        assertEquals(60_000L, LegacyNetworkCallLabel.PERSIST_AFTER_CALL_MS)
    }

    @Test fun `a second call before the minute restarts the wait`() {
        val p = Phone()
        p.read("4G LTE", true)
        p.read("3G UMTS", true)
        p.stay("3G UMTS", false, 45)
        assertEquals(emptyList<Notice>(), p.stay("3G UMTS", true, 30))      // another call
        assertEquals(emptyList<Notice>(), p.stay("3G UMTS", false, 57))
        assertEquals(listOf(Notice.PERSISTS_AFTER_CALL), p.stay("3G UMTS", false, 9))
    }

    @Test fun `an incoming call - the network falls back before the phone rings, the notice is replaced`() {
        val p = Phone()
        p.read("4G LTE", false)
        assertEquals(Notice.NORMAL, p.read("3G UMTS", false))             // paging: fallback first
        assertEquals(Notice.CALL_STARTED_AFTER, p.read("3G UMTS", true))  // ringing 3 s later
        assertEquals(emptyList<Notice>(), p.stay("3G UMTS", true, 60))
        // And from here it is a during-call episode: it escalates if it stays after the call.
        assertEquals(listOf(Notice.PERSISTS_AFTER_CALL), p.stay("3G UMTS", false, 66))
    }

    @Test fun `a call that starts later than ten seconds into an episode changes nothing`() {
        val p = Phone()
        p.read("4G LTE", false)
        assertEquals(Notice.NORMAL, p.read("3G UMTS", false))
        p.stay("3G UMTS", false, 12)
        assertEquals("the phone was already on 3G: the call did not cause it", emptyList<Notice>(), p.stay("3G UMTS", true, 60))
        assertEquals(emptyList<Notice>(), p.stay("3G UMTS", false, 120))
        assertEquals(10_000L, LegacyNetworkCallLabel.RELABEL_WINDOW_MS)
    }

    @Test fun `fail safe - an unknown call state is never a call`() {
        val unknown = Phone()
        unknown.read("4G LTE", null)
        assertEquals("starts as a normal notice", Notice.NORMAL, unknown.read("3G UMTS", null))
        assertEquals(emptyList<Notice>(), unknown.stay("3G UMTS", null, 300))
        // The state is lost in the middle of a call-labelled episode: treated as if the call had ended.
        val lost = Phone()
        lost.read("4G LTE", true)
        assertEquals(Notice.DURING_CALL, lost.read("3G UMTS", true))
        assertEquals(listOf(Notice.PERSISTS_AFTER_CALL), lost.stay("3G UMTS", null, 66))
    }

    @Test fun `a new episode after the first one closed starts from scratch`() {
        val p = Phone()
        p.read("4G LTE", true)
        assertEquals(Notice.DURING_CALL, p.read("3G UMTS", true))
        p.read("3G UMTS", false)
        p.stay("4G LTE", false, 66)                                // 60 s on 4G close the episode
        assertFalse(p.gate.open)
        assertEquals("no call now: a normal notice", Notice.NORMAL, p.read("2G GSM", false))
        assertEquals("and no stale timer from the earlier call", emptyList<Notice>(), p.stay("2G GSM", false, 300))
    }

    @Test fun `a brief return to 4G inside the episode does not escalate by itself`() {
        val p = Phone()
        p.read("4G LTE", true)
        p.read("3G UMTS", true)
        p.read("3G UMTS", false)                                   // hung up
        assertEquals(emptyList<Notice>(), p.stay("4G LTE", false, 30))     // 4G, episode still open
        assertTrue(p.gate.open)
        // Back on 3G with no call, more than a minute after the call: that is plain 2G/3G use.
        p.stay("4G LTE", false, 27)
        assertEquals(Notice.PERSISTS_AFTER_CALL, p.read("3G UMTS", false, afterMs = 6_000))
    }

    @Test fun `call states - idle, ringing, off-hook, anything else unknown`() {
        assertEquals(false, LegacyNetworkCallLabel.callActive(0))
        assertEquals(true, LegacyNetworkCallLabel.callActive(1))
        assertEquals(true, LegacyNetworkCallLabel.callActive(2))
        assertNull(LegacyNetworkCallLabel.callActive(-1))
        assertNull(LegacyNetworkCallLabel.callActive(3))
    }

    @Test fun `terminal lines are translated`() {
        assertEquals("2G/3G network in use during a call (probably a call without VoLTE) · last earlier signal observed: -72 dBm · alert NOTIFY_SOUND, no sound.",
            localizeTerminalLine("${LegacyNetworkCallLabel.LOG_DURING_CALL} · ${LegacyNetwork.previousSignalLog(-72)} · aviso NOTIFY_SOUND, sin sonido."))
        assertEquals("2G/3G network: the change coincides with a call (probably a call without VoLTE). Notice replaced by the call notice.",
            localizeTerminalLine(LegacyNetworkCallLabel.LOG_CALL_STARTED_AFTER))
        val after = localizeTerminalLine("${LegacyNetworkCallLabel.LOG_PERSISTS_AFTER_CALL} · aviso NOTIFY. Puede deberse a cobertura o a llamadas sin VoLTE; no es un ataque confirmado.")
        assertTrue(after, after.startsWith("2G/3G network: still in use a minute after the call ended · alert NOTIFY."))
        assertFalse(after, Regex("[áéíóúñ]|\\b(llamada|aviso|cobertura)\\b").containsMatchIn(after))
    }

    // ------------------------------------------------------------------ wiring

    private val main = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }
    private fun src(path: String) = main.resolve("com/alexisgordr/icdetector/$path").readText()

    @Test fun `the controller asks for the call state only inside an episode, and defaults to unknown`() {
        val controller = src("service/SecurityAlertController.kt")
        assertTrue(controller.contains("private val callActive: () -> Boolean? = { null },"))
        assertTrue(controller.contains("val legacyCallState = if (opened != null || legacyEpisodes.open) callActive() else null"))
        assertTrue(controller.contains("legacyCalls.observe(opened, legacyEpisodes.open, com.alexisgordr.icdetector.core.LegacyNetwork.isLegacy(network), legacyCallState, legacyNow)"))
        assertEquals("one clock reading for the gate and the label", 1, Regex("val legacyNow = nowMs\\(\\)").findAll(controller).count())
        val service = src("service/MiniICService.kt")
        assertTrue(service.contains("callActive = ::callActiveOrNull"))
        val read = service.substringAfter("private fun callActiveOrNull(): Boolean? {").substringBefore("\n    }\n")
        assertTrue(read.contains("LegacyNetworkCallLabel.callActive(telephony.callStateForSubscription)"))
        assertTrue("no permission: unknown, checked before the call",
            read.indexOf("if (checkSelfPermission(android.Manifest.permission.READ_PHONE_STATE) != android.content.pm.PackageManager.PERMISSION_GRANTED) return null") in 0 until read.indexOf("callStateForSubscription"))
        assertTrue("any failure: unknown", read.contains("} catch (_: SecurityException) {\n            null") && read.contains("} catch (_: Exception) {\n            null"))
        assertFalse("only the state, never a number", service.contains("EXTRA_INCOMING_NUMBER") || service.contains("PhoneStateListener"))
        val manifest = listOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml")).first { it.exists() }.readText()
        assertTrue(manifest.contains("android.permission.READ_PHONE_STATE"))
        assertFalse("no new permission for this", manifest.contains("READ_CALL_LOG") || manifest.contains("PROCESS_OUTGOING_CALLS"))
    }

    @Test fun `during a call the notice is always silent and never skipped except by the OFF preference`() {
        val protection = src("service/LegacyNetworkProtection.kt")
        val during = protection.substringAfter("fun onEpisodeDuringCall(").substringBefore("\n    }\n")
        assertTrue(during.contains("if (mode == LegacyNetworkAlertMode.OFF) return"))
        assertTrue(during.contains("notifications.showLegacyNetworkNotice(kind, silent = true,"))
        assertTrue(during.contains("call = ServiceNotificationController.LegacyCallContext.DURING_CALL"))
        val after = protection.substringAfter("fun onPersistsAfterCall(").substringBefore("\n    }\n")
        assertTrue("the full notice follows the user's mode", after.contains("silent = mode != LegacyNetworkAlertMode.NOTIFY_SOUND"))
        assertTrue(after.contains("call = ServiceNotificationController.LegacyCallContext.AFTER_CALL"))
        val notice = src("service/ServiceNotificationController.kt").substringAfter("fun showLegacyNetworkNotice(").substringBefore("\n    }\n")
        listOf("R.string.notif_legacy_call_title", "R.string.notif_legacy_call_body", "R.string.notif_legacy_after_call_title", "R.string.notif_legacy_after_call_body")
            .forEach { assertTrue(it, notice.contains(it)) }
        assertTrue("same notification id: the call notice replaces the first one", notice.contains(".notify(LEGACY_NETWORK_NOTIFICATION_ID, notification)"))
        listOf("values/strings.xml", "values-es/strings.xml").forEach { f ->
            val res = listOf(File("src/main/res/$f"), File("app/src/main/res/$f")).first { it.exists() }.readText()
            listOf("notif_legacy_call_title", "notif_legacy_call_body", "notif_legacy_after_call_title", "notif_legacy_after_call_body")
                .forEach { assertEquals("$f $it", 1, Regex("<string name=\"$it\">").findAll(res).count()) }
        }
    }
}
