package com.alexisgordr.icdetector.core

/**
 * 3.0 — Guardia de la poda por antigüedad contra un reloj civil adelantado, sin Android.
 *
 * La retención se calcula con la hora de pared. Si el teléfono arranca con la fecha adelantada y el
 * servicio se inicia, la poda borraba en una sola transacción todo lo anterior a "fecha errónea −
 * 120 días", sin ningún error: la campaña entera. Antes de podar se comprueba:
 *
 *  1. Que el corte no sea posterior a la observación más reciente guardada. Si lo es, el reloj va
 *     por delante de los datos (al menos [com.alexisgordr.icdetector.storage.CellDbHelper]
 *     .DEFAULT_RETENTION_DAYS días) y la poda lo borraría todo.
 *  2. Que no borre más de [MAX_SHARE] de las filas del historial. Una poda diaria normal borra un
 *     día de 120 (≈ 1 %); tras una pausa de P días, ≈ P/120. Con un 25 % pasan las pausas de hasta
 *     30 días, y un reloj adelantado no puede borrar de una vez más de una cuarta parte.
 *     Solo se aplica desde [MIN_ROWS_FOR_SHARE] filas a borrar (≈ un día de recolección: una fila
 *     periódica cada 5–15 min más los handovers), para que una base pequeña o recién empezada
 *     pode con normalidad.
 *
 * 3.2.0 — Cuando salta la comprobación 2 ya no se omite la poda: se borra un TROZO, las filas más
 * antiguas hasta [CHUNK_SHARE] del historial ([Decision.PruneOldest]). Hasta 3.1.8 se omitía «hasta
 * que las filas nuevas bajen la proporción», y eso no ocurría nunca: cada día suma un día de filas
 * nuevas al total y otro día de filas viejas a las caducadas, así que la proporción solo sube. Tras
 * una pausa de más de 30 días con un historial largo no se volvía a podar nada, ni el historial ni
 * las demás tablas, y la base crecía sin límite. Con trozos del 5 % al día la poda se pone al
 * corriente en pocos días, y un reloj adelantado durante un día no puede borrar más que ese 5 %,
 * que además son las filas a las que menos les faltaba para caducar.
 *
 * Con la comprobación 1 (reloj claramente por delante de los datos) sigue sin borrarse nada por
 * antigüedad, y con la 2 solo el trozo del historial: las demás tablas esperan a la poda normal.
 * El tope forense, que va por número de muestras, se aplica igual.
 */
object RetentionClockGuard {
    const val MAX_SHARE = 0.25
    const val MIN_ROWS_FOR_SHARE = 200
    /** 3.2.0 — Parte del historial que se borra por mantenimiento cuando hay demasiado caducado. */
    const val CHUNK_SHARE = 0.05

    sealed interface Decision {
        data object Prune : Decision
        /** El corte es posterior a la observación más reciente: el reloj va por delante. */
        data class CutoffAfterNewest(val cutoffMs: Long, val newestObservedMs: Long) : Decision
        /** La poda borraría [due] de [total] filas, más de [MAX_SHARE]. */
        /** 3.2.0 — Hay más de [MAX_SHARE] caducado: se borran solo las [maxRows] filas más antiguas. */
        data class PruneOldest(val maxRows: Int, val due: Int, val total: Int) : Decision
    }

    /**
     * [newestObservedMs] es MAX(observed_at_ms) del historial (null si ninguna fila lo tiene);
     * [rowsDue], las filas que la poda borraría con [cutoffMs]; [totalRows], todas.
     */
    fun decide(cutoffMs: Long, newestObservedMs: Long?, rowsDue: Int, totalRows: Int): Decision {
        if (newestObservedMs != null && cutoffMs > newestObservedMs) return Decision.CutoffAfterNewest(cutoffMs, newestObservedMs)
        if (rowsDue >= MIN_ROWS_FOR_SHARE && totalRows > 0 && rowsDue > MAX_SHARE * totalRows) {
            val chunk = kotlin.math.ceil(CHUNK_SHARE * totalRows).toInt().coerceIn(1, rowsDue)
            return Decision.PruneOldest(chunk, rowsDue, totalRows)
        }
        return Decision.Prune
    }
}
