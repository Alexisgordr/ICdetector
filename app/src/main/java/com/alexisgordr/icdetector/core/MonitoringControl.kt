package com.alexisgordr.icdetector.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 3.2.0 (#62) — The user's own Stop, and the one place that decides whether monitoring may start.
 *
 * Before, "Stop" in the notification called `stopSelf()` on a service the activity was still bound
 * to: Android keeps a bound service alive, so nothing happened. And nothing remembered the decision:
 * opening the app started monitoring again. Now a user stop is a state ([stoppedByUser]), kept
 * across process death ([PREF_STOPPED_BY_USER]) and honoured by every automatic start; only an
 * explicit action of the user (Resume, or the notice after a reboot) clears it.
 *
 * It is not [MonitoringStop], which is a FAILED start reported by Android. `monitoring_enabled`
 * ([BootStart.PREF_MONITORING_ENABLED]) cannot do this job either: it is false before the first
 * start ever, when the app must start on its own.
 *
 * Pure, no Android: the service and the activity pass their [Store].
 */
object MonitoringControl {

    interface Store {
        fun setStoppedByUser(stopped: Boolean)
    }

    const val PREF_STOPPED_BY_USER = "monitoring_stopped_by_user"

    private val _stoppedByUser = MutableStateFlow(false)

    /** True while monitoring is stopped because the user asked. The main screen observes it. */
    val stoppedByUser: StateFlow<Boolean> = _stoppedByUser.asStateFlow()

    /** On process start: the stored decision. */
    fun restore(stored: Boolean) {
        _stoppedByUser.value = stored
    }

    /** The user pressed Stop (notification or app). The state changes even if storing fails. */
    fun stop(store: Store) {
        _stoppedByUser.value = true
        runCatching { store.setStoppedByUser(true) }
    }

    /** The user asked to monitor again. */
    fun resume(store: Store) {
        _stoppedByUser.value = false
        runCatching { store.setStoppedByUser(false) }
    }

    /** Why a start is not attempted, most blocking reason first. */
    enum class StartBlock {
        NONE,
        /** Already bound or binding: a second bind would leak. */
        ALREADY_RUNNING,
        RESTORE_IN_PROGRESS,
        /** The database belongs to a newer version of the app. */
        DATABASE_NEWER,
        FIRST_RUN_PENDING,
        /**
         * A restore journal is on disk (staged copy waiting, or a restore that could not finish).
         * The service would refuse to collect and stop; starting it only to see that crashed the app.
         */
        RESTORE_PENDING,
        STOPPED_BY_USER
    }

    /**
     * [explicit]: the user asked for it right now (Resume, reboot notice). Only that overrides a
     * previous user stop; nothing overrides the other blocks.
     */
    fun startBlock(
        alreadyRunning: Boolean,
        restoreInProgress: Boolean,
        databaseNewer: Boolean,
        firstRunPending: Boolean,
        collectionAllowed: Boolean,
        stoppedByUser: Boolean,
        explicit: Boolean
    ): StartBlock = when {
        alreadyRunning -> StartBlock.ALREADY_RUNNING
        restoreInProgress -> StartBlock.RESTORE_IN_PROGRESS
        databaseNewer -> StartBlock.DATABASE_NEWER
        firstRunPending -> StartBlock.FIRST_RUN_PENDING
        !collectionAllowed -> StartBlock.RESTORE_PENDING
        stoppedByUser && !explicit -> StartBlock.STOPPED_BY_USER
        else -> StartBlock.NONE
    }

    /** Terminal line of a user stop (Spanish; TerminalLocalization translates it). */
    const val STOPPED_LINE = "Monitoreo detenido por el usuario. No se recoge nada hasta reanudarlo."
}
