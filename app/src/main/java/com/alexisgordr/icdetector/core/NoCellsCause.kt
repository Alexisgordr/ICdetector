package com.alexisgordr.icdetector.core

/**
 * 3.2.0 (#64) — Why the modem delivered no cells.
 *
 * With the system Location off (or without the precise-location permission) Android returns an empty
 * cell list. The app showed that as "No signal / Airplane mode" and "Searching for signal" while the
 * history silently stopped growing. The service already knew the cause (the callback watchdog uses
 * it); it just never reached the notification or the screen.
 *
 * Nothing here changes what is recorded: without a serving cell there is nothing to record. Only the
 * texts and the log change.
 */
object NoCellsCause {

    enum class Cause {
        /** Airplane mode: the radio is off. It wins over the others: turning Location on would not help. */
        AIRPLANE,
        /** System Location is off: Android hides the cells from every app. */
        LOCATION_OFF,
        /** Location is on but the app lacks ACCESS_FINE_LOCATION: same effect. */
        NO_PRECISE_LOCATION,
        /** None of the above: there really is no usable cell. */
        NO_SIGNAL;

        /** Causes the user can fix in Settings, and during which nothing can be recorded. */
        val blocksRecording: Boolean get() = this == LOCATION_OFF || this == NO_PRECISE_LOCATION
    }

    /**
     * [locationEnabled] and [hasFineLocation]: null when the state cannot be read. Unknown is treated
     * as "fine", so an unreadable setting never hides a real loss of signal behind a settings hint.
     */
    fun resolve(airplaneOn: Boolean, locationEnabled: Boolean?, hasFineLocation: Boolean?): Cause = when {
        airplaneOn -> Cause.AIRPLANE
        locationEnabled == false -> Cause.LOCATION_OFF
        hasFineLocation == false -> Cause.NO_PRECISE_LOCATION
        else -> Cause.NO_SIGNAL
    }

    /**
     * Follows the cause across deliveries and says what to log: each change once, no coordinates and
     * no cell identities. Synchronized: deliveries and the airplane check come from different threads.
     */
    class Tracker {
        var current: Cause? = null
            private set
        private var blockedSinceMs: Long? = null
        private var blockedBy: Cause? = null

        /** An empty delivery with [cause] at monotonic time [nowMs]. Returns the lines to log. */
        @Synchronized
        fun onNoCells(cause: Cause, nowMs: Long): List<String> {
            val previous = current
            current = cause
            if (previous == cause) return emptyList()
            val lines = ArrayList<String>(2)
            // Leaving a blocking cause without cells yet: say that the block is gone.
            if (previous != null && previous.blocksRecording && !cause.blocksRecording) {
                lines += if (previous == Cause.LOCATION_OFF) NoCellsLog.LOCATION_BACK else NoCellsLog.PERMISSION_BACK
            }
            if (cause.blocksRecording) {
                if (blockedSinceMs == null) blockedSinceMs = nowMs
                blockedBy = cause
                lines += if (cause == Cause.LOCATION_OFF) NoCellsLog.LOCATION_OFF else NoCellsLog.NO_PRECISE_LOCATION
            }
            return lines
        }

        /** A delivery with a serving cell. Returns the "recording resumed" line after a blocked gap. */
        @Synchronized
        fun onCells(nowMs: Long): String? {
            val since = blockedSinceMs
            val by = blockedBy
            current = null
            blockedSinceMs = null
            blockedBy = null
            if (since == null || by == null) return null
            return NoCellsLog.resumed((nowMs - since).coerceAtLeast(0L), by)
        }

        @Synchronized
        fun reset() {
            current = null
            blockedSinceMs = null
            blockedBy = null
        }
    }
}

/** Terminal lines of [NoCellsCause] (Spanish; TerminalLocalization translates them). */
object NoCellsLog {
    const val LOCATION_OFF = "Ubicación del sistema apagada: Android no entrega celdas. No se registra nada hasta encenderla."
    const val NO_PRECISE_LOCATION = "Falta el permiso de ubicación precisa: Android no entrega celdas. No se registra nada hasta concederlo."
    const val LOCATION_BACK = "Ubicación del sistema encendida: esperando celdas."
    const val PERMISSION_BACK = "Permiso de ubicación precisa concedido: esperando celdas."

    fun resumed(gapMs: Long, cause: NoCellsCause.Cause): String {
        val why = if (cause == NoCellsCause.Cause.LOCATION_OFF) "ubicación apagada" else "sin permiso de ubicación precisa"
        return "Registro reanudado: ${gapText(gapMs)} sin celdas ($why)."
    }

    /** "45 s", "12 min", "3 h 05 min", "2 d 4 h". */
    fun gapText(gapMs: Long): String {
        val s = gapMs.coerceAtLeast(0L) / 1_000L
        return when {
            s < 60 -> "$s s"
            s < 3_600 -> "${s / 60} min"
            s < 86_400 -> "${s / 3_600} h ${"%02d".format((s % 3_600) / 60)} min"
            else -> "${s / 86_400} d ${(s % 86_400) / 3_600} h"
        }
    }
}
