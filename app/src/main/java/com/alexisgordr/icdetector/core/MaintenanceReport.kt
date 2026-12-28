package com.alexisgordr.icdetector.core

/**
 * 3.0 — Qué dice el terminal tras el mantenimiento diario, sin Android. Un fallo de la poda nunca se
 * presenta como mantenimiento correcto ni como "0 filas": se dice que falló (con el tipo de error,
 * sin su mensaje, que puede contener rutas o datos) y que se reintentará en el siguiente ciclo.
 */
object MaintenanceReport {
    sealed interface Prune {
        data class Done(val historyRowsDeleted: Int) : Prune
        data class Failed(val errorType: String) : Prune
        /** 3.0 — No se podó: la guardia del reloj ([RetentionClockGuard]) lo impidió. */
        data class Skipped(val reason: RetentionClockGuard.Decision) : Prune
        /** 3.2.0 — Había demasiado caducado para borrarlo de una vez: se borró solo el trozo más antiguo. */
        data class Partial(val historyRowsDeleted: Int, val due: Int, val total: Int) : Prune
    }

    fun pruneLine(outcome: Prune, retentionDays: Int): String? = when (outcome) {
        is Prune.Done -> if (outcome.historyRowsDeleted > 0)
            "Poda de histórico: ${outcome.historyRowsDeleted} registros de más de $retentionDays días eliminados." else null
        is Prune.Failed ->
            "⚠️ Poda de histórico fallida (${outcome.errorType}): no se ha borrado nada; se reintentará en el próximo mantenimiento."
        is Prune.Skipped -> when (val reason = outcome.reason) {
            is RetentionClockGuard.Decision.CutoffAfterNewest ->
                "⚠️ Poda de histórico omitida: el reloj del teléfono va por delante de la última observación guardada; no se ha borrado nada."
            is RetentionClockGuard.Decision.PruneOldest, RetentionClockGuard.Decision.Prune -> null
        }
        is Prune.Partial ->
            "⚠️ Poda de histórico por partes: había ${outcome.due} registros caducados (de ${outcome.total}; más del " +
                "${(RetentionClockGuard.MAX_SHARE * 100).toInt()} %). Borrados los ${outcome.historyRowsDeleted} más antiguos; " +
                "el resto, en los próximos mantenimientos. Si la fecha del teléfono no es correcta, corrígela."
    }
}
