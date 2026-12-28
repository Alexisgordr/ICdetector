package com.alexisgordr.icdetector.service

import android.content.Context
import androidx.core.content.edit
import com.alexisgordr.icdetector.core.MonitoringControl

/**
 * 3.2.0 (#62) — Where the user's Stop is kept (`miniic_prefs`), so that a new process, the app
 * opening again or an update does not start monitoring behind the user's back. Used by the service,
 * the activity and the receivers.
 */
internal class MonitoringControlStore(private val context: Context) : MonitoringControl.Store {
    override fun setStoppedByUser(stopped: Boolean) {
        context.getSharedPreferences(MonitoringStopSink.PREFS_FILE, Context.MODE_PRIVATE)
            .edit { putBoolean(MonitoringControl.PREF_STOPPED_BY_USER, stopped) }
    }

    companion object {
        /** The stored decision; false when it was never stored. */
        fun stoppedByUser(context: Context): Boolean =
            context.getSharedPreferences(MonitoringStopSink.PREFS_FILE, Context.MODE_PRIVATE)
                .getBoolean(MonitoringControl.PREF_STOPPED_BY_USER, false)
    }
}
