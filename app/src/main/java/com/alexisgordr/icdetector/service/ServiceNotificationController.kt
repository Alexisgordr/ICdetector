package com.alexisgordr.icdetector.service

import com.alexisgordr.icdetector.R

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.core.app.NotificationCompat
import com.alexisgordr.icdetector.MainActivity
import com.alexisgordr.icdetector.core.AlarmAudibility
import com.alexisgordr.icdetector.models.CellData
import com.alexisgordr.icdetector.ui.localizeTerminalLine
import com.alexisgordr.icdetector.util.AppLanguage
import com.alexisgordr.icdetector.util.LocaleController

/** Owns notification construction and channels for the foreground service. */
internal class ServiceNotificationController(
    private val context: Context,
    private val serviceClass: Class<*>,
    /** 3.0 — Modo de ubicación, para que el título diga si el GPS es continuo o adaptativo. */
    private val locationMode: () -> com.alexisgordr.icdetector.core.LocationMode = {
        com.alexisgordr.icdetector.core.LocationMode.CONTINUOUS
    }
) {
    fun createChannels() {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.channel_monitoring_name),
                NotificationManager.IMPORTANCE_LOW
            )
        )
        manager.createNotificationChannel(
            NotificationChannel(
                ALERT_CHANNEL_ID,
                context.getString(R.string.security_alerts_channel),
                NotificationManager.IMPORTANCE_HIGH
            ).apply { description = context.getString(R.string.channel_alerts_description) }
        )
        // 3.0 — Canal propio para los avisos 2G/3G, separado de las alarmas confirmadas: silenciar
        // uno no silencia el otro. Volver a crear un canal existente solo actualiza nombre y
        // descripción; Android conserva la importancia y el sonido que haya elegido el usuario.
        manager.createNotificationChannel(
            NotificationChannel(
                LEGACY_CHANNEL_ID,
                context.getString(R.string.channel_legacy_network_name),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply { description = context.getString(R.string.channel_legacy_network_description) }
        )
        // 3.0 — Avisos silenciosos de Stable-Site: canal propio, importancia baja, sin sonido ni
        // vibración. No es el canal de alarmas y no usa ningún tono.
        manager.createNotificationChannel(
            NotificationChannel(
                STABLE_SITE_CHANNEL_ID,
                context.getString(R.string.channel_stable_site_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = context.getString(R.string.channel_stable_site_description)
                setSound(null, null)
                enableVibration(false)
            }
        )
    }

    /**
     * 3.2.0 (#64) — Why there are no cells right now (null with a serving cell). With Location off or
     * without the precise-location permission the notification offers the settings screen that fixes it.
     */
    @Volatile var noCellsCause: com.alexisgordr.icdetector.core.NoCellsCause.Cause? = null

    /** Settings screen that fixes [cause], or null when there is nothing to fix there. */
    private fun fixAction(cause: com.alexisgordr.icdetector.core.NoCellsCause.Cause?): Pair<Int, PendingIntent>? {
        if (cause == null) return null
        val (label, intent) = when (cause) {
            com.alexisgordr.icdetector.core.NoCellsCause.Cause.LOCATION_OFF ->
                R.string.open_location_settings to Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS)
            com.alexisgordr.icdetector.core.NoCellsCause.Cause.NO_PRECISE_LOCATION ->
                R.string.open_app_permissions to Intent(
                    android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.fromParts("package", context.packageName, null)
                )
            else -> return null
        }
        val pending = PendingIntent.getActivity(
            context, FIX_ACTION_REQUEST_BASE + cause.ordinal, intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return label to pending
    }

    fun foregroundNotification(text: String): Notification {
        val openApp = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopService = PendingIntent.getService(
            context,
            1,
            Intent(context, serviceClass).apply { action = MiniICService.ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val fix = fixAction(noCellsCause)
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle(
                context.getString(
                    when (locationMode()) {
                        com.alexisgordr.icdetector.core.LocationMode.ADAPTIVE -> R.string.notif_monitoring_title_adaptive
                        com.alexisgordr.icdetector.core.LocationMode.INTELLIGENT -> R.string.notif_monitoring_title_intelligent
                        com.alexisgordr.icdetector.core.LocationMode.CONTINUOUS -> R.string.notif_monitoring_title
                    }
                )
            )
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_stat_icdetector)
            .setContentIntent(openApp)
            .setOngoing(true)
            // 3.0 (#35) — Se repinta cada ~2 s: nunca debe sonar ni vibrar, aunque el usuario
            // haya dado sonido al canal. Si pitaba, la salida lógica era silenciar la app entera,
            // y con ella las alarmas confirmadas.
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, context.getString(R.string.stop), stopService)
            .apply { if (fix != null) addAction(android.R.drawable.ic_menu_manage, context.getString(fix.first), fix.second) }
            .build()
    }

    fun notifyForeground(text: String) {
        context.getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, foregroundNotification(text))
    }

    /**
     * 3.0 — Aviso de un episodio de red 2G/3G (uno por episodio, ver LegacyNetworkEpisodeGate).
     * Describe el uso o el cambio a 2G/3G, no un ataque, y ofrece abrir los ajustes de modo avión.
     * [silent]: «Solo notificación» (predeterminado). Si no es silenciosa, suena lo que diga el canal
     * [LEGACY_CHANNEL_ID] y Android (volumen, No molestar): no hay ningún tono aparte.
     */
    /** 3.2.0 (#61) — Ver core/LegacyNetworkCallLabel. */
    enum class LegacyCallContext { NONE, DURING_CALL, AFTER_CALL }

    fun showLegacyNetworkNotice(
        kind: com.alexisgordr.icdetector.core.LegacyNetworkEpisodeGate.Trigger,
        silent: Boolean,
        /** Ya validada (LegacyNetwork.previousSignalDbm); null = «señal previa desconocida». */
        previousDbm: Int?,
        /** 3.2.0 (#61) — Relación del episodio con una llamada de voz; cambia el título y el texto. */
        call: LegacyCallContext = LegacyCallContext.NONE
    ) {
        val settings = PendingIntent.getActivity(
            context,
            2,
            Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val title = context.getString(
            when {
                call == LegacyCallContext.DURING_CALL -> R.string.notif_legacy_call_title
                call == LegacyCallContext.AFTER_CALL -> R.string.notif_legacy_after_call_title
                kind == com.alexisgordr.icdetector.core.LegacyNetworkEpisodeGate.Trigger.CHANGE_FROM_MODERN -> R.string.notif_legacy_change_title
                else -> R.string.notif_legacy_network_title
            }
        )
        val previous = previousDbm?.let { context.getString(R.string.notif_legacy_previous_signal, it) }
            ?: context.getString(R.string.notif_legacy_previous_unknown)
        val body = when (call) {
            LegacyCallContext.DURING_CALL -> context.getString(R.string.notif_legacy_call_body) + "\n" + previous
            LegacyCallContext.AFTER_CALL -> context.getString(R.string.notif_legacy_after_call_body)
            LegacyCallContext.NONE -> context.getString(R.string.notif_legacy_network_body) + "\n" + previous
        }
        val notification = NotificationCompat.Builder(context, LEGACY_CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setSilent(silent)
            .setContentIntent(settings)
            .addAction(android.R.drawable.ic_menu_manage, context.getString(R.string.notif_open_airplane_settings), settings)
            .setAutoCancel(true)
            .build()
        context.getSystemService(NotificationManager::class.java)
            .notify(LEGACY_NETWORK_NOTIFICATION_ID, notification)
    }

    /**
     * 3.0 — Aviso silencioso de Stable-Site, uno por episodio (ver StableSiteNotices). Describe un
     * cambio inusual de celda en un lugar conocido, nunca un ataque. Al tocarlo se abre el episodio.
     * Cada episodio tiene su propio id de notificación y su propio PendingIntent.
     * Devuelve false si Android no la mostraría (notificaciones de la app o el canal desactivados):
     * así el terminal no dice «publicado» cuando no lo está.
     */
    fun showStableSiteNotice(episodeId: String): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java)
        val channel = manager.getNotificationChannel(STABLE_SITE_CHANNEL_ID)
        if (!manager.areNotificationsEnabled() || channel?.importance == NotificationManager.IMPORTANCE_NONE) return false
        val id = com.alexisgordr.icdetector.core.StableSiteNotices.notificationId(episodeId)
        val openEpisode = PendingIntent.getActivity(
            context,
            id,
            Intent(context, MainActivity::class.java)
                .putExtra(com.alexisgordr.icdetector.core.StableSiteNotices.EXTRA_EPISODE_ID, episodeId)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val body = context.getString(R.string.notif_stable_site_body)
        val notification = NotificationCompat.Builder(context, STABLE_SITE_CHANNEL_ID)
            .setContentTitle(context.getString(R.string.notif_stable_site_title))
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setSmallIcon(R.drawable.ic_stat_icdetector)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openEpisode)
            .setAutoCancel(true)
            .build()
        manager.notify(id, notification)
        return true
    }

    /**
     * v2.10.8 — Una alarma confirmada solo sonaba y se guardaba: si el móvil estaba en el bolsillo
     * o con el sonido apagado, no quedaba ningún aviso visible. Se publica una notificación por
     * episodio (la misma regla que decide cuándo se guarda la alarma). No cambia la detección.
     */
    fun showConfirmedAlarm(cell: CellData) {
        val openApp = PendingIntent.getActivity(
            context,
            3,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        // El motivo se guarda en castellano (dato del dataset); solo se traduce para mostrarlo.
        val storedReason = cell.suspiciousReason.orEmpty()
        val reason = if (LocaleController.selectedLanguage(context) == AppLanguage.ENGLISH) {
            localizeTerminalLine(storedReason)
        } else {
            storedReason
        }
        val body = context.getString(R.string.alarm_notification_body_format, cell.cellId, cell.networkType, reason)
        val notification = NotificationCompat.Builder(context, ALERT_CHANNEL_ID)
            .setContentTitle(context.getString(R.string.alarm_notification_title))
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setContentIntent(openApp)
            .setAutoCancel(true)
            .build()
        context.getSystemService(NotificationManager::class.java)
            .notify(CONFIRMED_ALARM_NOTIFICATION_ID, notification)
    }

    companion object {
        const val CHANNEL_ID = "miniic_channel"
        const val ALERT_CHANNEL_ID = "miniic_security_alerts"
        /** 3.0 — Avisos de red 2G/3G (uno por episodio). */
        const val LEGACY_CHANNEL_ID = "miniic_legacy_network"
        /** 3.0 — Avisos silenciosos de Stable-Site (uno por episodio, sin sonido). */
        const val STABLE_SITE_CHANNEL_ID = "miniic_stable_site_notices"
        const val NOTIFICATION_ID = 202
        const val LEGACY_NETWORK_NOTIFICATION_ID = 204
        const val CONFIRMED_ALARM_NOTIFICATION_ID = 205
        /** 3.1.0 (#42) — «Monitoreo detenido»: notificación normal, no la del servicio en primer plano. */
        const val MONITORING_STOPPED_NOTIFICATION_ID = 206

        /**
         * 3.1.0 (#42) — El servicio en primer plano no pudo arrancar. Notificación normal (no de
         * primer plano, que es justo lo que falló) en el canal de monitoreo, que abre la app.
         */
        /** 3.2.0 (#64) — Request codes of the "fix it in Settings" actions (base + cause ordinal). */
        private const val FIX_ACTION_REQUEST_BASE = 40

        /** 3.2.0 (#64) — Text of the monitoring notification while there are no cells, by cause. */
        fun noCellsText(cause: com.alexisgordr.icdetector.core.NoCellsCause.Cause): Int = when (cause) {
            com.alexisgordr.icdetector.core.NoCellsCause.Cause.AIRPLANE -> R.string.no_cells_airplane
            com.alexisgordr.icdetector.core.NoCellsCause.Cause.LOCATION_OFF -> R.string.no_cells_location_off
            com.alexisgordr.icdetector.core.NoCellsCause.Cause.NO_PRECISE_LOCATION -> R.string.no_cells_no_precise_location
            com.alexisgordr.icdetector.core.NoCellsCause.Cause.NO_SIGNAL -> R.string.no_cells_no_signal
        }

        fun notifyMonitoringStopped(context: Context, preferences: android.content.SharedPreferences) {
            val localized = LocaleController.localizedContext(context)
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, localized.getString(R.string.channel_monitoring_name), NotificationManager.IMPORTANCE_LOW)
            )
            val openApp = PendingIntent.getActivity(
                context, 2, Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val error = preferences.getString(com.alexisgordr.icdetector.core.MonitoringStop.PREF_STOPPED_ERROR, null).orEmpty()
            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setContentTitle(localized.getString(R.string.monitoring_stopped_title))
                .setContentText(localized.getString(R.string.monitoring_stopped_body, error))
                .setStyle(NotificationCompat.BigTextStyle().bigText(localized.getString(R.string.monitoring_stopped_body, error)))
                .setSmallIcon(R.drawable.ic_stat_icdetector)
                .setContentIntent(openApp)
                .setAutoCancel(true)
                .build()
            // Sin permiso de notificaciones no se muestra: el estado sigue en la app y en el terminal.
            try { manager.notify(MONITORING_STOPPED_NOTIFICATION_ID, notification) } catch (_: SecurityException) {}
        }

        /** 3.1.0 (#42) — «El teléfono se ha reiniciado — toca para reanudar el monitoreo». */
        const val RESUME_AFTER_BOOT_NOTIFICATION_ID = 207

        /** 3.2.1 — «Señal en pruebas (no es una alarma)». */
        const val EXPERIMENTAL_SIGNAL_NOTIFICATION_ID = 208

        /**
         * 3.2.1 — Aviso opcional de una señal en sombra (ExperimentalNotices; apagado por defecto).
         * Canal de monitoreo: importancia baja, sin sonido ni vibración. Nunca el canal de alarmas.
         * [body] llega en castellano, como el terminal; con la interfaz en inglés se traduce aquí.
         */
        fun notifyExperimentalSignal(context: Context, body: String) {
            val localized = LocaleController.localizedContext(context)
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, localized.getString(R.string.channel_monitoring_name), NotificationManager.IMPORTANCE_LOW)
            )
            val english = localized.resources.configuration.locales[0].language != "es"
            val text = if (english) body.lines().joinToString("\n") { com.alexisgordr.icdetector.ui.localizeTerminalLine(it) } else body
            val openApp = PendingIntent.getActivity(
                context, 4, Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setContentTitle(localized.getString(R.string.experimental_signal_title))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setSmallIcon(R.drawable.ic_stat_icdetector)
                .setContentIntent(openApp)
                .setAutoCancel(true)
                .build()
            // Sin permiso de notificaciones no se muestra: la línea sigue en el terminal.
            try { manager.notify(EXPERIMENTAL_SIGNAL_NOTIFICATION_ID, notification) } catch (_: SecurityException) {}
        }

        /**
         * 3.1.0 (#42) — Tras reiniciar (BootStart): notificación normal, no persistente, en el canal
         * de monitoreo (importancia baja, sin sonido). Al tocarla se abre la app con
         * [com.alexisgordr.icdetector.core.BootStart.EXTRA_RESUME_AFTER_BOOT] y la actividad reanuda
         * el monitoreo. No se arranca ningún servicio desde aquí.
         */
        fun notifyResumeAfterBoot(context: Context) = notifyResume(context, R.string.resume_after_boot_title, R.string.resume_after_boot_body)

        /**
         * 3.2.0 — «The app was updated — tap to resume monitoring». Same notification id and intent as
         * the reboot notice: whichever comes last is the one shown, and opening the app resumes.
         */
        fun notifyResumeAfterUpdate(context: Context) = notifyResume(context, R.string.resume_after_update_title, R.string.resume_after_update_body)

        private fun notifyResume(context: Context, title: Int, body: Int) {
            val localized = LocaleController.localizedContext(context)
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, localized.getString(R.string.channel_monitoring_name), NotificationManager.IMPORTANCE_LOW)
            )
            // 3.2.1 (#68) — Token de un solo uso: se guarda en las preferencias privadas y viaja en
            // el PendingIntent (inmutable; ninguna otra app puede leer sus extras). Ver BootStart.
            val token = com.alexisgordr.icdetector.core.BootStart.newResumeToken()
            context.getSharedPreferences(MonitoringStopSink.PREFS_FILE, Context.MODE_PRIVATE).edit()
                .putString(com.alexisgordr.icdetector.core.BootStart.PREF_RESUME_TOKEN, token).apply()
            val resume = PendingIntent.getActivity(
                context, 3,
                Intent(context, MainActivity::class.java)
                    .putExtra(com.alexisgordr.icdetector.core.BootStart.EXTRA_RESUME_AFTER_BOOT, true)
                    .putExtra(com.alexisgordr.icdetector.core.BootStart.EXTRA_RESUME_TOKEN, token)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                // De un solo uso: el anterior se cancela (no se actualiza) y este se gasta al enviarse.
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_ONE_SHOT
            )
            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setContentTitle(localized.getString(title))
                .setContentText(localized.getString(body))
                .setSmallIcon(R.drawable.ic_stat_icdetector)
                .setContentIntent(resume)
                .setAutoCancel(true)
                .setOngoing(false)
                .build()
            // Sin permiso de notificaciones no se muestra: el monitoreo se reanuda al abrir la app.
            try { manager.notify(RESUME_AFTER_BOOT_NOTIFICATION_ID, notification) } catch (_: SecurityException) {}
        }

        fun cancelResumeAfterBoot(context: Context) {
            // El token muere con el aviso: usado, cancelado o tras un Detener.
            context.getSharedPreferences(MonitoringStopSink.PREFS_FILE, Context.MODE_PRIVATE).edit()
                .remove(com.alexisgordr.icdetector.core.BootStart.PREF_RESUME_TOKEN).apply()
            context.getSystemService(NotificationManager::class.java)?.cancel(RESUME_AFTER_BOOT_NOTIFICATION_ID)
        }

        fun cancelMonitoringStopped(context: Context) {
            context.getSystemService(NotificationManager::class.java)?.cancel(MONITORING_STOPPED_NOTIFICATION_ID)
        }

        /** 3.0 (#35) — ¿Sonaría ahora la notificación de una alarma confirmada? */
        fun alarmAudibility(context: Context): AlarmAudibility.AlarmSound {
            val manager = context.getSystemService(NotificationManager::class.java)
            val channel = manager.getNotificationChannel(ALERT_CHANNEL_ID)
            val sound = channel?.sound
            return AlarmAudibility.evaluate(
                notificationsEnabled = manager.areNotificationsEnabled(),
                alertChannelImportance = channel?.importance,
                // Sonido "Ninguno": null o Uri.EMPTY, según la versión de Android.
                alertChannelHasSound = sound != null && sound != android.net.Uri.EMPTY
            )
        }

        /**
         * 3.0 (#35) — Ajustes del canal de alertas; si las notificaciones de la app están
         * desactivadas, los ajustes de notificaciones de la app (el canal no se puede tocar).
         */
        fun alarmSettingsIntent(context: Context): Intent {
            val manager = context.getSystemService(NotificationManager::class.java)
            val intent = if (manager.areNotificationsEnabled()) {
                Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_CHANNEL_ID, ALERT_CHANNEL_ID)
            } else {
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            }
            return intent
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}
