package com.alexisgordr.icdetector.utils

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.alexisgordr.icdetector.models.HistoryRecord
import com.alexisgordr.icdetector.models.ServiceStateSnapshot
import com.alexisgordr.icdetector.storage.ObservationTime
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets

object ExportUtils {

    /** Cabecera del CSV. Pura y expuesta para que las pruebas fijen el orden de las columnas. */
    const val CSV_HEADER = "Timestamp,NetType,CID,MNC,TAC,MCC,DBM,Verified,SecurityScore,FailedHeuristics,Lat,Lon,PCI,ARFCN,RSRQ,SINR,AnomalyConfidence,ApiLat,ApiLon,TA,TAUnit,TAMeters,Radio," +
        // v2.10.4 — Contexto de radio. Van al final para que cualquier análisis que lea las
        // columnas por nombre (o las 23 primeras por posición) siga funcionando igual.
        "ServingConnection,BandwidthKHz,Bands,AdditionalPlmns,CsgIndicator,CsgIdentity,CsgName," +
        "SecondaryCarriers,ServiceState,NetworkOperator,SimOperator,NetworkRoaming," +
        // 3.0 (#23) — Instante inequívoco en UTC (ISO-8601). Vacío en filas anteriores a 3.0.
        "ObservedAtUtc," +
        // 3.0 (#29) — Reglas no evaluadas (`H1;H9`, `NONE` si todas) y precisión del GPS en metros.
        // Vacías en filas anteriores a 3.0: desconocido.
        "NotEvaluatedHeuristics,GpsAccuracyM," +
        // 3.0 (#30) — Versión de la app de cada fila (vacía antes de 3.0) y, constantes en todo el
        // fichero, el teléfono y la versión de Android que hicieron el export. Sirven para separar
        // ficheros de varias personas al unirlos. Ningún identificador personal ni del aparato.
        "AppVersion,ExportDevice,ExportAndroid," +
        // 3.0 (esquema 21) — Modo: CONTINUOUS, INTELLIGENT o ADAPTIVE. Al final, para no
        // mover ninguna columna anterior. Vacío en filas anteriores al esquema 21: desconocido.
        "LocationMode," +
        // 3.0 (esquema 22) — Perfil local en sombra, al final para no mover ninguna columna. Vacías
        // si la fila no se evaluó (filas anteriores o sin perfil). El nivel no está calibrado y no
        // es una probabilidad; ProfileMode dice si era sombra o la opción experimental visible.
        "ProfileMode,ProfileLevel,ProfileScore,ProfileCoverage,ProfileAbstainReason,ProfileAlgorithm," +
        "ProfileRevision,ProfileEvidence,ProfileLearned,ProfileHoldout," +
        // 3.0 — Identificadores, al final para no mover ninguna columna: RowId es `history.id`
        // (cruza con profile_evaluations.history_id y con una copia de seguridad) y ObservationId,
        // la lectura de origen: dos filas de la misma lectura (periódica y alarma confirmada) lo
        // comparten. ObservationId vacío en filas anteriores al esquema 24.
        "RowId,ObservationId," +
        // 3.1.0 (esquema 26) — Churn de celdas de 15 min (H17, en sombra): identidades distintas,
        // cambios y movimiento (STILL / MOVING / UNKNOWN). Al final; vacías en filas anteriores.
        "ChurnCells15m,ChurnChanges15m,ChurnMotion"

    /** Cabecera del CSV de eventos de servicio (pestaña Radio). */
    const val SERVICE_STATE_CSV_HEADER = "TimestampUtc,State,DataRegistered,VoiceRegistered,Searching," +
        "Roaming,NetworkOperator,NetworkName,SimOperator,ManualSelection,ChannelNumber," +
        "CellBandwidthsKHz,DataNetwork,VoiceNetwork,Source"

    /**
     * Comprueba que se escribieron exactamente las filas que la base de datos dijo tener.
     *
     * v2.3.3 — Antes, una lectura que fallaba a mitad devolvía las filas recogidas hasta ese
     * momento (las más nuevas, porque la consulta ordena por id descendente) y la pantalla
     * anunciaba "CSV exportado con éxito". Para el export final de una campaña de tres meses eso
     * es lo peor que puede pasar: un fichero truncado que parece completo. Ahora una discrepancia
     * es un fallo explícito.
     */
    fun verifyRowCount(expected: Int, written: Int) {
        if (expected != written) {
            throw IllegalStateException(
                "Export incompleto: la base de datos declara $expected filas y se escribieron $written. " +
                    "No se da por bueno un export parcial."
            )
        }
    }

    /**
     * Exporta el historial en streaming.
     *
     * [streamRecords] recorre una instantánea transaccional del cursor, entrega cada fila y
     * devuelve el recuento declarado por esa misma instantánea. Ninguna lista completa llega a
     * memoria y una escritura concurrente del servicio no puede provocar una falsa discrepancia.
     */
    fun exportToCsv(
        context: Context,
        uri: Uri,
        streamRecords: ((HistoryRecord) -> Unit) -> Int
    ): Result<Int> =
        runCatching {
            val resolver = context.contentResolver
            // 3.2.0 — "wt": truncate. Plain "w" does not guarantee it since Android 10: over a larger
            // existing file the new rows were followed by the old ones, and the count still matched.
            com.alexisgordr.icdetector.utils.ExportUtils.openTruncating(resolver, uri).use { outputStream ->
                requireNotNull(outputStream) { "El destino no permitió abrir el archivo" }
                OutputStreamWriter(outputStream, StandardCharsets.UTF_8).use { writer ->
                    writer.append(CSV_HEADER).append("\n")
                    var written = 0
                    val device = ExportDevice.current()
                    val expected = streamRecords { item ->
                        writer.append(csvRow(item, device)).append("\n")
                        written++
                    }
                    writer.flush()
                    verifyRowCount(expected, written)
                    written
                }
            }
        }.onFailure { removeIfEmpty(context, uri) }

    /**
     * 3.2.0 — Opens an export destination for writing from scratch: truncating if the provider
     * supports it, plain write if it does not (see ExportCleanup.OPEN_MODES).
     */
    fun openTruncating(resolver: android.content.ContentResolver, uri: Uri): java.io.OutputStream? =
        com.alexisgordr.icdetector.core.ExportCleanup.openWithFallback { mode -> resolver.openOutputStream(uri, mode) }

    /**
     * 3.2.0 (#63) — A failed export must not leave an empty file behind (see
     * [com.alexisgordr.icdetector.core.ExportCleanup]). True if one was removed. Never throws: not
     * every document provider reports the size or allows deleting.
     */
    fun removeIfEmpty(context: Context, uri: Uri): Boolean = try {
        val size = context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
        }
        com.alexisgordr.icdetector.core.ExportCleanup.shouldRemove(size) &&
            DocumentsContract.deleteDocument(context.contentResolver, uri)
    } catch (_: Exception) {
        false
    }

    /** 3.2.0 (#63) — Runs an export to [uri]; if it throws, removes the empty file it may have left. */
    fun <T> cleaningUp(context: Context, uri: Uri, export: () -> T): Result<T> =
        runCatching(export).onFailure { removeIfEmpty(context, uri) }

    /**
     * 3.0 (#30) — Teléfono y Android que hacen el export. Solo fabricante, modelo y versión:
     * nada que identifique a la persona ni al aparato concreto (ni IMEI, ni número de serie).
     */
    data class ExportDevice(val device: String, val android: String) {
        companion object {
            val UNKNOWN = ExportDevice("", "")

            fun current(): ExportDevice = ExportDevice(
                device = listOfNotNull(android.os.Build.MANUFACTURER, android.os.Build.MODEL)
                    .joinToString(" ").trim(),
                android = "${android.os.Build.VERSION.RELEASE.orEmpty()} (API ${android.os.Build.VERSION.SDK_INT})"
            )
        }
    }

    /** Una fila del CSV, ya escapada. Pura: se puede probar sin Android. */
    fun csvRow(item: HistoryRecord, export: ExportDevice = ExportDevice.UNKNOWN): String = listOf(
        item.timestamp,
        item.netType,
        item.cid,
        item.mnc,
        item.tac,
        item.mcc,
        item.dbm,
        item.verified.name,
        item.score,
        item.failedHeuristics,
        item.lat ?: "",
        item.lon ?: "",
        item.pci ?: "",
        item.arfcn ?: "",
        item.rsrq ?: "",
        item.sinr ?: "",
        String.format(java.util.Locale.ROOT, "%.1f", item.anomalyConfidence),
        item.apiLat ?: "",
        item.apiLon ?: "",
        item.timingAdvance ?: "",
        if (item.timingAdvance != null) item.timingAdvanceUnit.name else "",
        item.timingAdvance?.let { item.timingAdvanceUnit.toMeters(it) } ?: "",
        item.radio.name,
        item.connectionState?.name ?: "",
        item.bandwidthKhz ?: "",
        item.bands ?: "",
        item.additionalPlmns ?: "",
        item.csgIndicator?.let { if (it) 1 else 0 } ?: "",
        item.csgIdentity ?: "",
        item.csgName ?: "",
        item.secondaryCarriers ?: "",
        item.serviceState ?: "",
        item.networkOperator ?: "",
        item.simOperator ?: "",
        item.networkRoaming?.let { if (it) 1 else 0 } ?: "",
        item.observedAtMs?.let { ObservationTime.utcIso(it) } ?: "",
        item.notEvaluatedHeuristics ?: "",
        item.gpsAccuracyM?.let { String.format(java.util.Locale.ROOT, "%.1f", it) } ?: "",
        item.appVersion ?: "",
        export.device,
        export.android,
        item.locationMode ?: "",
        item.profile?.mode ?: "",
        item.profile?.level ?: "",
        item.profile?.score?.let { String.format(java.util.Locale.ROOT, "%.2f", it) } ?: "",
        item.profile?.let { "${it.metricsEvaluated}/${it.metricsTotal}" } ?: "",
        item.profile?.abstainReason ?: "",
        item.profile?.algorithmVersion ?: "",
        item.profile?.revision ?: "",
        item.profile?.evidence ?: "",
        item.profile?.let { if (it.learned) 1 else 0 } ?: "",
        item.profile?.let { if (it.holdout) 1 else 0 } ?: "",
        item.rowId ?: "",
        item.observationId ?: "",
        item.churnCells15m ?: "",
        item.churnChanges15m ?: "",
        item.churnMotion ?: ""
    ).joinToString(",") { csvEscape(it) }

    /** Una fila del CSV de eventos de servicio. Pura: se puede probar sin Android. */
    fun serviceStateCsvRow(item: ServiceStateSnapshot): String = listOf(
        java.time.Instant.ofEpochMilli(item.timestampMs).toString(),
        item.state.name,
        item.dataRegistered?.let { if (it) 1 else 0 } ?: "",
        item.voiceRegistered?.let { if (it) 1 else 0 } ?: "",
        item.searching?.let { if (it) 1 else 0 } ?: "",
        if (item.roaming) 1 else 0,
        item.operatorNumeric ?: "",
        item.operatorAlphaLong ?: "",
        item.simOperator ?: "",
        if (item.manualSelection) 1 else 0,
        item.channelNumber ?: "",
        item.cellBandwidthsKhz.joinToString(";"),
        item.dataNetworkType ?: "",
        item.voiceNetworkType ?: "",
        item.source.name
    ).joinToString(",") { csvEscape(it) }

    /** Exporta los eventos de servicio (del más antiguo al más reciente) a [uri]. */
    fun exportServiceStateCsv(context: Context, uri: Uri, events: List<ServiceStateSnapshot>): Result<Int> =
        runCatching {
            com.alexisgordr.icdetector.utils.ExportUtils.openTruncating(context.contentResolver, uri).use { outputStream ->
                requireNotNull(outputStream) { "El destino no permitió abrir el archivo" }
                OutputStreamWriter(outputStream, StandardCharsets.UTF_8).use { writer ->
                    writer.append(SERVICE_STATE_CSV_HEADER).append("\n")
                    events.sortedBy { it.timestampMs }.forEach { writer.append(serviceStateCsvRow(it)).append("\n") }
                    writer.flush()
                    events.size
                }
            }
        }.onFailure { removeIfEmpty(context, uri) }

    /**
     * Escapa un campo para CSV según RFC 4180: si contiene coma, comillas dobles o saltos de
     * línea, lo envuelve entre comillas y duplica las comillas internas; si no, lo deja tal cual.
     * Así ningún valor raro (p.ej. una razón con comillas o una coma) puede descuadrar una fila,
     * y los datos llegan íntegros al análisis posterior. 3.0 — Antes protege el texto que una hoja
     * de cálculo podría tomar por fórmula (nombre de red, CSG…); ver [CsvText].
     */
    private fun csvEscape(value: Any?): String = CsvText.field(value)
}
