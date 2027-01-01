package com.alexisgordr.icdetector.core.profile

/**
 * 3.0 — Opción experimental del perfil local (Ajustes), bajo control del usuario. Desactivada por
 * defecto; desactivarla vuelve al modo sombra al instante y siempre está permitido.
 *
 * Contrato (lo comprueban las pruebas):
 *  - El perfil puede AÑADIR información visible, nunca silenciar ni rebajar una alerta, ni saltarse
 *    la confirmación temporal: no tiene ninguna vía hacia el motor, las alertas ni los scores.
 *  - Alertas adicionales: no. Mientras [LocalProfile.ALGORITHM_VALIDATED] sea false no hay criterio
 *    defendible para alertar con él, así que la opción se limita a MOSTRAR la última evaluación.
 *  - Un perfil inmaduro, obsoleto o incompatible se abstiene y se muestra como abstención.
 *  - H1–H16, el score y la confirmación temporal siguen siendo independientes.
 *
 * Cada evaluación guarda el modo con que se hizo, y cada cambio de la opción queda en
 * `profile_mode_events`, para saber después cuándo estuvo activa y en qué modo.
 */
object LocalProfileOption {
    const val PREF_KEY = "local_profile_experimental"
    const val DEFAULT_ENABLED = false

    const val MAY_ADD_ALERTS = false
    const val MAY_SILENCE_OR_DOWNGRADE_ALERTS = false
    const val MAY_SKIP_TEMPORAL_CONFIRMATION = false

    /** Etiqueta del registro de modos cuando el usuario reinicia el perfil. */
    const val RESET_EVENT = "RESET"

    fun mode(enabled: Boolean): ProfileMode = if (enabled) ProfileMode.EXPERIMENTAL_DISPLAY else ProfileMode.SHADOW
}

/**
 * 3.0 — Lo que muestra la opción experimental, calculado con el estado ACTUAL (F08): una referencia
 * guardada como madura puede haber caducado desde entonces o ser de otro teléfono.
 */
object LocalProfileSummary {
    /** La tarjeta de Ajustes se refresca con esta frecuencia mientras está visible. */
    const val REFRESH_MS = 30_000L

    /** Referencias utilizables ahora (maduras y compatibles con este teléfono) y total guardado. */
    data class Counts(val usable: Int, val total: Int)

    fun counts(profiles: List<MetricProfile>, deviceModel: String, nowMs: Long, learner: LocalProfileLearner = LocalProfileLearner()) =
        Counts(
            usable = profiles.count {
                ProfileCompatibility.check(it, deviceModel, it.radio) == null && learner.maturity(it, nowMs) == ProfileMaturity.MATURE
            },
            total = profiles.size
        )

    /** La evaluación se hizo con el perfil que había antes del último reinicio. */
    fun fromPreviousProfile(evaluatedAtMs: Long, lastResetMs: Long?): Boolean =
        lastResetMs != null && evaluatedAtMs <= lastResetMs
}

/**
 * 3.0 (F10) — Salud del perfil local. Sus fallos siguen aislados (nunca impiden guardar la fila ni
 * tocan alertas), pero ya no se pierden: se cuentan, se guarda el último y se registran con una
 * frecuencia acotada. Es diagnóstico de una función experimental, nunca una alerta de la red.
 */
object LocalProfileHealth {
    const val PREF_ERROR_COUNT = "local_profile_error_count"
    const val PREF_LAST_ERROR = "local_profile_last_error"
    const val PREF_LAST_ERROR_MS = "local_profile_last_error_ms"
    /** Como mucho una línea de log cada 10 minutos, aunque el fallo se repita en cada fila. */
    const val LOG_INTERVAL_MS = 10L * 60L * 1000L

    /** Texto corto del fallo: dónde, tipo y mensaje recortado (sin datos de la fila). */
    fun describe(where: String, e: Throwable): String =
        "$where: ${e.javaClass.simpleName}" + (e.message?.take(120)?.let { ": $it" } ?: "")

    /** 3.2.1 (#68, point 6) — Throttle: with the clock set back it logs at once instead of staying silent. */
    fun shouldLog(lastLoggedMs: Long?, nowMs: Long): Boolean =
        com.alexisgordr.icdetector.core.Throttle.due(nowMs, lastLoggedMs, LOG_INTERVAL_MS)
}
