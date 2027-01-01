package com.alexisgordr.icdetector.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 3.2.0, phase 2 — Wiring of the user-facing fixes (#62, #63, #64, #60, #48 and the review findings).
 *
 * These read the source: the service, the activity, the receivers and the Compose screens are
 * Android classes that do not run on the JVM. The behaviour itself is tested where it lives
 * (MonitoringControlTest, NoCellsCauseTest, PlmnLabelTest, SpanTextTest, MapLinkTest,
 * ExportCleanupTest); here only that the Android side really uses it.
 */
class UserFacingFixesWiringTest {
    private val main = listOf(File("src/main"), File("app/src/main")).first { it.exists() }
    private fun src(path: String) = main.resolve("java/com/alexisgordr/icdetector/$path").readText()
    private val service by lazy { src("service/MiniICService.kt") }
    private val activity by lazy { src("MainActivity.kt") }
    private val screen by lazy { src("ui/MainScreen.kt") }

    // ------------------------------------------------------------------ #62 stop

    @Test fun `the notification Stop goes through stopByUser, which stops the service whatever is bound`() {
        val command = service.substringAfter("override fun onStartCommand").substringBefore("override fun onBind")
        assertTrue(command.contains("if (intent?.action == ACTION_STOP) {\n            stopByUser()\n            return START_NOT_STICKY"))
        val stop = service.substringAfter("fun stopByUser() {").substringBefore("\n    }\n")
        listOf(
            "BootStart.PREF_MONITORING_ENABLED, false",
            "MonitoringControl.stop(MonitoringControlStore(this))",
            "stopForeground(STOP_FOREGROUND_REMOVE)",
            "shutdownCollection(drainWrites = true)",
            "stopSelf()"
        ).forEach { assertTrue(it, stop.contains(it)) }
        assertTrue("leaves the foreground before releasing", stop.indexOf("stopForeground(") < stop.indexOf("shutdownCollection("))
    }

    @Test fun `shutdown releases every source once and is safe when onCreate did not finish`() {
        val shutdown = service.substringAfter("private fun shutdownCollection(drainWrites: Boolean) {").substringBefore("\n    }\n")
        assertTrue(shutdown.trimStart().startsWith("if (shutDown) return"))
        listOf(
            "isServiceRunning = false",
            "if (::locationController.isInitialized) locationController.destroy()",
            "if (::telephonyController.isInitialized) telephonyController.destroy()",
            "if (::collectionPower.isInitialized) releaseCollectionWakeLock()",
            "_cellFlow.value = emptyList()",
            "writeGate.closeAndDrain(USER_STOP_DRAIN_MS)",
            "scope.cancel()"
        ).forEach { assertTrue(it, shutdown.contains(it)) }
        val destroy = service.substringAfter("override fun onDestroy() {").substringBefore("\n    }\n")
        assertTrue(destroy.contains("shutdownCollection(drainWrites = false)"))
        assertFalse("one release path, not two", destroy.contains("telephonyController.destroy()"))
    }

    @Test fun `an inactive service does nothing when the activity calls it`() {
        assertTrue(service.substringAfter("fun forceRefresh() {").substringBefore("\n    }\n").contains("if (inactive) return"))
        assertTrue(service.contains("if (becameVisible && !inactive && ::telephonyController.isInitialized) requestFreshCellInfo()"))
        assertTrue("no notification after a stop", service.substringAfter("private fun updateNotificationText(").substringBefore("\n    }\n").contains("if (inactive) return"))
        // Blocked in onCreate (restore pending, first run, newer database) and refused foreground start.
        assertEquals(2, Regex("collectionBlocked = true\\s+inactive = true").findAll(service).count())
        val refused = service.substringAfter("if (!foregroundStarted) {").substringBefore("return")
        assertTrue(refused.contains("inactive = true") && refused.contains("shutdownCollection(drainWrites = false)"))
    }

    @Test fun `a start that works clears an earlier Stop`() {
        val afterStart = service.substringAfter("if (!foregroundStarted) {").substringAfter("return\n        }")
        assertTrue(afterStart.substringBefore("registerTelephonyCallback()").contains("MonitoringControl.resume(MonitoringControlStore(this))"))
    }

    @Test fun `the activity asks MonitoringControl before every start and unbinds on a user stop`() {
        val start = activity.substringAfter("fun startAndBindService(explicit: Boolean = false) {").substringBefore("val intent = Intent(this, MiniICService::class.java)")
        listOf(
            "MonitoringControl.startBlock(",
            "alreadyRunning = isBound || isBinding",
            "restoreInProgress = restoreInProgress",
            "databaseNewer = com.alexisgordr.icdetector.storage.DatabaseGate.blocked",
            "firstRunPending = com.alexisgordr.icdetector.backup.FirstRun.isPending(this)",
            "collectionAllowed = com.alexisgordr.icdetector.backup.FirstRun.allowsCollection(this)",
            "stoppedByUser = com.alexisgordr.icdetector.core.MonitoringControl.stoppedByUser.value",
            "explicit = explicit",
            "if (block != com.alexisgordr.icdetector.core.MonitoringControl.StartBlock.NONE) return"
        ).forEach { assertTrue(it, start.contains(it)) }
        assertTrue(activity.contains("MonitoringControl.restore(\n            com.alexisgordr.icdetector.service.MonitoringControlStore.stoppedByUser(this)"))
        assertTrue(activity.contains("MonitoringControl.stoppedByUser.collect { stopped ->\n                if (stopped) releaseServiceAfterUserStop()"))
        val release = activity.substringAfter("private fun releaseServiceAfterUserStop() {").substringBefore("\n    }\n")
        assertTrue(release.contains("unbindService(connection)") && release.contains("stopService(Intent(this, MiniICService::class.java))"))
        // Resume and the reboot/update notice are explicit; opening the app is not.
        assertTrue(activity.substringAfter("fun resumeMonitoring() {").substringBefore("\n    }\n").contains("startAndBindService(explicit = true)"))
        assertEquals("the two automatic starts of the screen stay automatic", 2, Regex("\\?\\.startAndBindService\\(\\)").findAll(screen).count())
    }

    @Test fun `the main screen has Stop with confirmation, Resume and the stopped state`() {
        listOf(
            "MonitoringControl.stoppedByUser.collectAsStateWithLifecycle()",
            "IconButton(onClick = { confirmStop = true })",
            "confirmStop = false; mainActivity?.stopMonitoring()",
            "IconButton(onClick = { mainActivity?.resumeMonitoring() })",
            "stoppedByUser -> stringResource(R.string.monitoring_user_stopped_status)",
            "MonitoringUserStoppedNotice(stoppedByUser && monitoringStopped == null)"
        ).forEach { assertTrue(it, screen.contains(it)) }
    }

    // ------------------------------------------------------------------ restore guard and #63

    @Test fun `a restore in progress survives the recreation of the activity`() {
        assertTrue(activity.contains("restoreInProgress = savedInstanceState?.getBoolean(STATE_RESTORE_IN_PROGRESS, false) == true"))
        assertTrue(activity.substringAfter("override fun onSaveInstanceState(outState: Bundle) {").substringBefore("\n    }\n")
            .contains("outState.putBoolean(STATE_RESTORE_IN_PROGRESS, restoreInProgress)"))
        // A validated copy with no dialog left to confirm it is discarded, never installed.
        val orphan = activity.substringAfter("if (!restoreInProgress) {\n            runCatching {").substringBefore("\n        }\n")
        assertTrue(orphan.contains("phase()?.name == \"VALIDATED\"") && orphan.contains("BackupController.discardStaged(this)"))
    }

    @Test fun `the open panel, tab and forensic selection are saveable`() {
        listOf("var showHistory by rememberSaveable", "var showSettings by rememberSaveable", "var historyTab by rememberSaveable")
            .forEach { assertTrue(it, screen.contains(it)) }
        val history = src("ui/HistoryScreen.kt")
        listOf("showIncidents", "showForensics", "showTopology", "showGeometry", "showRadio", "showProfile", "showStableSite")
            .forEach { assertTrue(it, history.contains("var $it by rememberSaveable")) }
        assertTrue(history.contains("var selectedForExportId by rememberSaveable { mutableStateOf<Long?>(null) }"))
        assertFalse("the case object did not survive a recreation", history.contains("var selectedForExport by remember"))
        // Names pinned by BackNavigationTest stay as they were.
        assertTrue(screen.contains("BackHandler(enabled = showSettings || showHistory)"))
    }

    @Test fun `every export truncates its destination and removes an empty file on failure`() {
        val writers = listOf("utils/ExportUtils.kt", "forensics/ForensicExporter.kt", "forensics/GeometryExporter.kt",
            "forensics/StableSiteExporter.kt", "forensics/TopologyExporter.kt", "backup/BackupController.kt")
        var opens = 0
        writers.forEach { path ->
            val text = src(path)
            val all = Regex("ExportUtils\\.openTruncating\\(").findAll(text).count()
            assertTrue("$path opens its destination", all > 0)
            opens += all
            // Nobody opens a destination on their own: only the helper, which tries "wt" first.
            val direct = Regex("openOutputStream\\(([^)]*)\\)").findAll(text).map { it.groupValues[1] }.toList()
            assertEquals(path, if (path == "utils/ExportUtils.kt") listOf("uri, mode") else emptyList(), direct)
        }
        assertEquals("two CSVs, four ZIPs and the backup", 7, opens)
        // Truncating first; plain write only for a provider that refuses it (as before 3.2.0).
        assertEquals(listOf("wt", "w"), ExportCleanup.OPEN_MODES)
        val tried = mutableListOf<String>()
        assertEquals("stream", ExportCleanup.openWithFallback { mode -> tried += mode; "stream" })
        assertEquals(listOf("wt"), tried)
        tried.clear()
        assertEquals("plain", ExportCleanup.openWithFallback { mode -> tried += mode; if (mode == "wt") throw java.io.FileNotFoundException("Unsupported mode: wt") else "plain" })
        assertEquals(listOf("wt", "w"), tried)
        val failure = runCatching { ExportCleanup.openWithFallback<String> { mode -> throw SecurityException("denied $mode") } }.exceptionOrNull()
        assertTrue("the last failure reaches the caller, which reports it", failure is SecurityException && failure.message == "denied w")
        assertEquals("a provider may also answer null", null, ExportCleanup.openWithFallback<String?> { null })
        // 3.2.1 (#68, point 8) — Null for "wt" is a refusal of that mode: "w" is tried.
        tried.clear()
        assertEquals("plain", ExportCleanup.openWithFallback<String?> { mode -> tried += mode; if (mode == "wt") null else "plain" })
        assertEquals(listOf("wt", "w"), tried)
        tried.clear()
        assertEquals(null, ExportCleanup.openWithFallback<String?> { mode -> tried += mode; null })
        assertEquals("both modes are tried before giving up", listOf("wt", "w"), tried)
        val afterNull = runCatching { ExportCleanup.openWithFallback<String?> { mode -> if (mode == "wt") null else throw SecurityException("denied w") } }.exceptionOrNull()
        assertTrue("a failure after a null still reaches the caller", afterNull is SecurityException)
        assertEquals("stream", ExportCleanup.openWithFallback<String?> { mode -> if (mode == "wt") throw java.io.FileNotFoundException("wt") else "stream" })
        val utils = src("utils/ExportUtils.kt")
        assertEquals("both CSV exports clean up", 2, Regex("\\}\\.onFailure \\{ removeIfEmpty\\(context, uri\\) \\}").findAll(utils).count())
        assertTrue(utils.contains("ExportCleanup.shouldRemove(size)") && utils.contains("DocumentsContract.deleteDocument(context.contentResolver, uri)"))
        val history = src("ui/HistoryScreen.kt")
        listOf("TopologyExporter.export(", "StableSiteExporter.export(", "ForensicExporter.export(").forEach { call ->
            assertTrue(call, Regex("ExportUtils\\.cleaningUp\\(context, ?uri\\) ?\\{ ?" + Regex.escape(call)).containsMatchIn(history))
        }
        assertTrue(src("ui/GeometryScreen.kt").contains("ExportUtils.cleaningUp(context, uri) { GeometryExporter.export("))
    }

    // ------------------------------------------------------------------ #64 no cells

    @Test fun `an empty cell list says why, on the notification, the screen and the terminal`() {
        val empty = service.substringAfter("if (list.isEmpty()) {").substringBefore("return")
        listOf("onSignalLost()", "_cellFlow.value = emptyList()", "publishNoCells(resolveNoCellsCause())").forEach { assertTrue(it, empty.contains(it)) }
        assertTrue(service.contains("noCellsEnded()"))
        val resolve = service.substringAfter("private fun resolveNoCellsCause()").substringBefore("\n    }\n")
        assertTrue(resolve.contains("locationEnabled = telephonyController.systemLocationEnabledOrNull()") &&
            resolve.contains("hasFineLocation = telephonyController.hasFineLocationPermission()"))
        val notifications = src("service/ServiceNotificationController.kt")
        assertTrue(notifications.contains("Settings.ACTION_LOCATION_SOURCE_SETTINGS") && notifications.contains("val fix = fixAction(noCellsCause)"))
        listOf(
            "service?.noCellsCause",
            "noCellsCause == com.alexisgordr.icdetector.core.NoCellsCause.Cause.LOCATION_OFF ->\n                            stringResource(R.string.status_location_off)",
            "if (!stoppedByUser && active == null) NoCellsNotice(noCellsCause)"
        ).forEach { assertTrue(it, screen.contains(it)) }
    }

    @Test fun `airplane mode is logged once per episode`() {
        val branch = service.substringAfter("if (isAirplaneModeOn) {").substringBefore("} else {")
        assertTrue(branch.contains("if (!wasAirplaneModeOn) appendLog(\"[SYS]\", \"⚠️ Modo Avión activo. Suspendiendo escaneo.\")"))
        assertTrue(branch.indexOf("if (!wasAirplaneModeOn) appendLog") < branch.indexOf("wasAirplaneModeOn = true"))
    }

    // ------------------------------------------------------------------ #60, #48, map, update, history

    @Test fun `the identity values never wrap and the PLMN uses PlmnLabel`() {
        assertFalse("the text that lost the MNC", screen.contains("\"\${it.mcc} / \${it.mnc}\""))
        assertTrue(screen.contains("PlmnLabel.text(active?.mcc, active?.mnc, maxChars)"))
        val fitted = screen.substringAfter("internal fun FittedMonoText(").substringBefore("\n}\n")
        listOf("BoxWithConstraints(", "PlmnLabel.fitFontSp(shown.length, widthDp, fontScale, baseSp).sp", "maxLines = 1", "softWrap = false")
            .forEach { assertTrue(it, fitted.contains(it)) }
        assertEquals("cell id, TAC, PLMN and ARFCN", 4, Regex("\\n\\s+FittedMonoText\\(").findAll(screen).count())
    }

    @Test fun `the local trust line shows a span, not hours observed`() {
        assertTrue(screen.contains("com.alexisgordr.icdetector.core.SpanText.hours(trust.ageHours))"))
        listOf("values" to "first–last seen: %5\$s", "values-es" to "entre primera y última: %5\$s").forEach { (dir, text) ->
            val line = main.resolve("res/$dir/strings.xml").readLines().single { it.contains("name=\"local_trust_progress\"") }
            assertTrue("$dir: $line", line.contains(text))
            assertFalse(line.contains("observed (h)") || line.contains("observadas (h)"))
        }
    }

    @Test fun `the map button asks before any position leaves the app`() {
        val map = src("ui/MapViewer.kt")
        val button = map.substringAfter("IconButton(").substringBefore("if (asking) {")
        assertTrue(button.contains("onClick = { asking = true }"))
        assertFalse("no intent from the tap itself", button.contains("startActivity"))
        assertFalse("links are built by MapLink", map.contains("https://"))
        assertTrue(map.indexOf("MapLink.geoUri(lat, lon)") in 0 until map.indexOf("MapLink.webUri(lat, lon)"))
    }

    @Test fun `after an update of the app the user is told to resume, and nothing starts from the background`() {
        val manifest = main.resolve("AndroidManifest.xml").readText()
        assertTrue(manifest.contains("<action android:name=\"android.intent.action.MY_PACKAGE_REPLACED\" />"))
        assertTrue("one activity instance: tapping a notification must not stack a second screen",
            manifest.contains("android:name=\"com.alexisgordr.icdetector.MainActivity\"\n            android:launchMode=\"singleTop\""))
        val receiver = src("service/BootReceiver.kt")
        assertTrue(receiver.contains("BootStart.onPackageReplaced(") &&
            receiver.contains("if (replaced == BootStart.Action.NOTIFY) ServiceNotificationController.notifyResumeAfterUpdate(context)"))
        assertFalse(receiver.contains("startForegroundService") || receiver.contains("startService"))
    }

    @Test fun `package replaced notifies only if monitoring was on and the first run is answered`() {
        fun replaced(action: String? = BootStart.ACTION_PACKAGE_REPLACED, wasOn: Boolean = true, firstRun: Boolean = false) =
            BootStart.onPackageReplaced(action, wasOn, firstRun)
        assertEquals(BootStart.Action.NOTIFY, replaced())
        assertEquals("stopped by the user, or never started", BootStart.Action.NOTHING, replaced(wasOn = false))
        assertEquals(BootStart.Action.NOTHING, replaced(firstRun = true))
        assertEquals(BootStart.Action.NOTHING, replaced(action = BootStart.ACTION_BOOT_COMPLETED))
        assertEquals(BootStart.Action.NOTHING, replaced(action = null))
        assertEquals("android.intent.action.MY_PACKAGE_REPLACED", BootStart.ACTION_PACKAGE_REPLACED)
        // The reboot rule did not change: it still needs its setting.
        assertEquals(BootStart.Action.NOTHING, BootStart.onBoot(BootStart.ACTION_PACKAGE_REPLACED, true, true, false))
    }

    @Test fun `deleting the history also forgets the last accepted position`() {
        val clear = service.substringAfter("suspend fun clearHistory() {").substringBefore("appendLog(")
        assertTrue(clear.contains("if (outcome == com.alexisgordr.icdetector.core.HistoryClear.Outcome.Cleared) locationController.forgetLastAccepted()"))
        val forget = src("service/LocationCollectionController.kt").substringAfter("fun forgetLastAccepted()").substringBefore("\n    }\n")
        assertTrue(forget.contains("lastAcceptedLocation = null") && forget.contains("prefs.edit { remove(KEY_LAST_LOCATION) }"))
    }

    @Test fun `every new text exists in both languages`() {
        val keys = listOf(
            "stop_monitoring_accessibility", "resume_monitoring_accessibility", "stop_monitoring_title", "stop_monitoring_body",
            "monitoring_user_stopped_status", "monitoring_user_stopped_title", "monitoring_user_stopped_body",
            "resume_after_update_title", "resume_after_update_body",
            "no_cells_airplane", "no_cells_no_signal", "no_cells_location_off", "no_cells_no_precise_location",
            "no_cells_location_off_body", "no_cells_no_precise_location_body", "open_location_settings", "open_app_permissions",
            "status_location_off", "status_no_precise_location", "status_airplane",
            "map_open_title", "map_open_body", "map_open_app", "map_open_web", "map_open_no_app", "export_empty_removed"
        )
        listOf("values", "values-es").forEach { dir ->
            val text = main.resolve("res/$dir/strings.xml").readText()
            keys.forEach { assertTrue("$dir: $it", text.contains("name=\"$it\"")) }
            assertFalse("$dir: the generic text is gone", text.contains("name=\"no_signal_airplane\""))
        }
        // Every key is used by the code (lint would flag an unused resource).
        val code = main.resolve("java").walkTopDown().filter { it.extension == "kt" }.joinToString("\n") { it.readText() }
        keys.forEach { assertTrue("unused: $it", code.contains("R.string.$it")) }
    }
}
