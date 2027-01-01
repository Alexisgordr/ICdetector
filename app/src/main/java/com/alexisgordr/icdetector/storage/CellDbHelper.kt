// 3.1.0 (lint UseKtx) — Las transacciones de la base se dejan con begin/try/finally explícito en vez
// de `SQLiteDatabase.transaction {}`. El orden (setTransactionSuccessful al final del try,
// endTransaction en el finally) se lee en el código y hay pruebas que lo comprueban; con
// `transaction {}`, un `return` anticipado dentro del bloque desharía la transacción sin avisar.
@file:Suppress("UseKtx")

package com.alexisgordr.icdetector.storage

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.location.Location
import com.alexisgordr.icdetector.models.HistoryRecord
import com.alexisgordr.icdetector.models.SignalBaseline
import com.alexisgordr.icdetector.models.CellRfStability
import com.alexisgordr.icdetector.models.CellReputation
import com.alexisgordr.icdetector.models.CellRfFingerprint
import com.alexisgordr.icdetector.models.RadioTech
import com.alexisgordr.icdetector.models.TimingAdvanceUnit
import com.alexisgordr.icdetector.models.VerificationStatus
import com.alexisgordr.icdetector.models.CellData
import com.alexisgordr.icdetector.models.IncidentRecord
import com.alexisgordr.icdetector.models.IncidentState
import com.alexisgordr.icdetector.models.ForensicCase
import com.alexisgordr.icdetector.models.ForensicCaseState
import com.alexisgordr.icdetector.models.ForensicCaseOrigin
import com.alexisgordr.icdetector.models.ForensicPruneResult
import com.alexisgordr.icdetector.core.ForensicRetentionPolicy
import com.alexisgordr.icdetector.core.RadioChannels
import com.alexisgordr.icdetector.forensics.ForensicStore
import com.alexisgordr.icdetector.models.ForensicSample
import com.alexisgordr.icdetector.models.identityKey
import com.alexisgordr.icdetector.models.CellLocationSample
import com.alexisgordr.icdetector.models.TransitionCoherenceResult
import com.alexisgordr.icdetector.models.HeuristicStatus
import com.alexisgordr.icdetector.models.RouteFailureHistory
import com.alexisgordr.icdetector.models.CellTransitionSummary
import com.alexisgordr.icdetector.models.LocalCellTrustEvidence
import com.alexisgordr.icdetector.models.LocalRfReconfiguration
import com.alexisgordr.icdetector.models.LOCAL_TRUST_RECONFIGURATION_HISTORY_LIKE
import com.alexisgordr.icdetector.models.StoredReasons
import com.alexisgordr.icdetector.models.SUBTHRESHOLD_PREFIX
import com.alexisgordr.icdetector.models.MobilityGeometrySnapshot
import com.alexisgordr.icdetector.models.MobilityTripSummary
import com.alexisgordr.icdetector.models.MobilityGeometryProjection
import com.alexisgordr.icdetector.models.CellConnectionState
import com.alexisgordr.icdetector.models.CsgInfo
import com.alexisgordr.icdetector.models.ServiceRegistrationState
import com.alexisgordr.icdetector.models.ServiceStateSnapshot
import com.alexisgordr.icdetector.models.ServiceStateSource
import com.alexisgordr.icdetector.core.*
import kotlin.math.sqrt
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * [databaseName]: 3.0 — por defecto la base de la app. La restauración de copias abre con este mismo
 * helper una copia preparada (ruta absoluta) para migrarla antes de instalarla; nada más lo cambia.
 */
class CellDbHelper(
    context: Context,
    databaseName: String = DATABASE_NAME
) : SQLiteOpenHelper(context, databaseName, null, DATABASE_VERSION), ForensicStore, MobilityFamiliarityStore {
    companion object {
        @Volatile private var instance: CellDbHelper? = null

        /**
         * Una sola conexión para todo el proceso. La pantalla y el servicio abrían cada uno su
         * propio helper: dos pools sobre el mismo archivo, y si ambos escribían a la vez uno podía
         * recibir `database is locked` (p. ej. "Borrar historial" mientras el servicio guarda).
         */
        fun getInstance(context: Context): CellDbHelper =
            instance ?: synchronized(this) {
                instance ?: CellDbHelper(context.applicationContext).also { instance = it }
            }

        const val DATABASE_NAME = "icdetector_history.db"
        const val DATABASE_VERSION = SchemaV27.VERSION
        const val TABLE_HISTORY = "history"
        const val COLUMN_ID = "id"
        const val COLUMN_TIMESTAMP = "timestamp"
        const val COLUMN_NET_TYPE = "net_type"
        const val COLUMN_CID = "cid"
        const val COLUMN_MNC = "mnc"
        const val COLUMN_TAC = "tac"
        const val COLUMN_MCC = "mcc"
        const val COLUMN_DBM = "dbm"
        const val COLUMN_VERIFIED = "verified"
        const val COLUMN_SCORE = "score"
        const val COLUMN_FAILED_H = "failed_heuristics"
        const val COLUMN_LAT = "lat"
        const val COLUMN_LON = "lon"
        const val COLUMN_PCI = "pci"
        const val COLUMN_ARFCN = "arfcn"
        const val COLUMN_RSRQ = "rsrq"
        const val COLUMN_SINR = "sinr"
        // Confianza de anomalía en el momento de la observación (0..95).
        //
        // El nombre FÍSICO de la columna se queda en "threat_prob" a propósito. v2.1 renombra
        // el concepto en todo el código y en el CSV, pero renombrar la columna en disco exigiría
        // reconstruir la tabla: `ALTER TABLE ... RENAME COLUMN` necesita SQLite 3.25+, y minSdk es
        // 29 (Android 10), que trae 3.22. Una migración destructiva para cambiar una etiqueta
        // interna que nadie ve sería un riesgo sin contrapartida. El identificador Kotlin y la
        // cabecera del export —lo que sí se lee— dicen lo correcto.
        const val COLUMN_ANOMALY_CONFIDENCE = "threat_prob"
        // v2.1 — Coordenada de la ANTENA según la verificación externa, separada de lat/lon
        // (que es SIEMPRE la posición GPS del dispositivo). 3.1.0 — Ya no hay verificación
        // externa: las filas nuevas las dejan vacías. Se conservan para no tocar el esquema ni
        // el formato del CSV, y por las filas antiguas.
        const val COLUMN_API_LAT = "api_lat"
        const val COLUMN_API_LON = "api_lon"
        // v2.1 — Timing Advance crudo y la unidad en la que vino. Ver HistoryRecord.
        const val COLUMN_TA = "ta"
        const val COLUMN_TA_UNIT = "ta_unit"
        // v2.1 — Tecnología de radio según la CLASE de CellInfo (LTE/NR/UMTS/GSM). NO confundir con
        // net_type, que guarda la cadena de TelephonyDisplayInfo: esa describe el icono de la barra
        // de estado y en el historial de campo hay 54 celdas que alternan entre "4G" y "5G" sin
        // cambiar de identidad. Para analizar los datos hace falta el dato firme, no la etiqueta.
        const val COLUMN_RADIO = "radio"
        /** 3.0 (#23) — Instante de la observación (epoch ms, UTC). NULL en filas anteriores. */
        const val COLUMN_OBSERVED_AT_MS = SchemaV20.COLUMN_OBSERVED_AT_MS
        /**
         * 3.0 (#25) — "La fila más reciente" es la última OBSERVADA, no la última escrita: con
         * varios escritores el id y el momento de observación pueden no coincidir. Ver
         * [ObservationTime.orderDescending].
         */
        private const val NEWEST_FIRST = "$COLUMN_OBSERVED_AT_MS DESC, $COLUMN_ID DESC"
        /** 3.0 (#29) — Reglas no evaluadas (`H1;H9` o `NONE`). NULL en filas anteriores. */
        const val COLUMN_NOT_EVALUATED = SchemaV20.COLUMN_NOT_EVALUATED
        /** 3.0 (#29) — Precisión del fix GPS de la fila, en metros. NULL sin fix o en filas anteriores. */
        const val COLUMN_GPS_ACCURACY_M = SchemaV20.COLUMN_GPS_ACCURACY_M
        /** 3.0 (#30) — Versión de la app que observó la fila. NULL en filas anteriores. */
        const val COLUMN_APP_VERSION = SchemaV20.COLUMN_APP_VERSION
        /** 3.0 — Modo de ubicación con el que se observó la fila (esquema 21). */
        const val COLUMN_LOCATION_MODE = SchemaV21.COLUMN_LOCATION_MODE
        /** 3.0 (L2) — Ver [SchemaV24]. */
        const val COLUMN_OBSERVATION_ID = "observation_id"
        /** 3.1.0 — Churn de celdas de 15 min (H17, en sombra). Ver [SchemaV26]. */
        const val COLUMN_CHURN_CELLS = SchemaV26.COLUMN_CHURN_CELLS
        const val COLUMN_CHURN_CHANGES = SchemaV26.COLUMN_CHURN_CHANGES
        const val COLUMN_CHURN_MOTION = SchemaV26.COLUMN_CHURN_MOTION
        /** 3.2.0 (#51) — RF de la fila asentada (1), sin asentar (0) o fila anterior (NULL). Ver [SchemaV27]. */
        const val COLUMN_RF_SETTLED = SchemaV27.COLUMN_RF_SETTLED
        /** 3.2.0 (#51) — Filas de las que una regla puede aprender RF: ver [SchemaV27.SETTLED_SQL]. */
        private const val SETTLED_ROWS = SchemaV27.SETTLED_SQL
        // v2.10.4 — Contexto de radio (schema 19). Solo recolección: ninguna consulta de
        // detección lee estas columnas. NULL en filas anteriores = "no se recogía", no "no había".
        const val COLUMN_CONN_STATUS = "conn_status"
        const val COLUMN_BANDWIDTH_KHZ = "bandwidth_khz"
        const val COLUMN_BANDS = "bands"
        const val COLUMN_ADDITIONAL_PLMNS = "additional_plmns"
        const val COLUMN_CSG_INDICATOR = "csg_indicator"
        const val COLUMN_CSG_IDENTITY = "csg_identity"
        const val COLUMN_CSG_NAME = "csg_name"
        const val COLUMN_SECONDARY_CARRIERS = "secondary_carriers"
        const val COLUMN_SERVICE_STATE = "service_state"
        const val COLUMN_NETWORK_OPERATOR = "network_operator"
        const val COLUMN_SIM_OPERATOR = "sim_operator"
        const val COLUMN_NETWORK_ROAMING = "network_roaming"
        /** Columnas añadidas en schema 19, con su tipo SQLite. Una sola lista para crear y migrar. */
        val RADIO_CONTEXT_COLUMNS = listOf(
            COLUMN_CONN_STATUS to "TEXT",
            COLUMN_BANDWIDTH_KHZ to "INTEGER",
            COLUMN_BANDS to "TEXT",
            COLUMN_ADDITIONAL_PLMNS to "TEXT",
            COLUMN_CSG_INDICATOR to "INTEGER",
            COLUMN_CSG_IDENTITY to "INTEGER",
            COLUMN_CSG_NAME to "TEXT",
            COLUMN_SECONDARY_CARRIERS to "TEXT",
            COLUMN_SERVICE_STATE to "TEXT",
            COLUMN_NETWORK_OPERATOR to "TEXT",
            COLUMN_SIM_OPERATOR to "TEXT",
            COLUMN_NETWORK_ROAMING to "INTEGER"
        )
        const val TABLE_SERVICE_STATE_EVENTS = "service_state_events"
        /** Tope de eventos de servicio conservados, además de la poda por antigüedad. */
        const val MAX_SERVICE_STATE_EVENTS = 5000
        /** 3.2.0 — site_cell_events es una clave de deduplicación por minuto: un día de margen. */
        const val SITE_EVENT_RETENTION_MS = 24L * 60 * 60 * 1000
        const val TABLE_INCIDENTS = "incidents"
        const val TABLE_FORENSIC_CASES = "forensic_cases"
        const val TABLE_FORENSIC_SAMPLES = "forensic_samples"
        const val TABLE_CELL_TRANSITIONS = "cell_transitions"
        const val TABLE_SITE_CELLS = "site_cell_evidence"
        const val TABLE_SITE_DAYS = "site_cell_days"
        const val TABLE_SITE_EVENTS = "site_cell_events"
        const val TABLE_SITE_MOTION_DAYS = "site_motion_days"
        const val TABLE_SITE_HOLDS = "site_holds"
        const val TABLE_SITE_SHADOW_TRIGGERS = "site_shadow_triggers"
        const val TABLE_SITE_RF_NEIGHBOURS = "site_rf_neighbours"
        const val TABLE_SITE_RF_NEIGHBOUR_DAYS = "site_rf_neighbour_days"
        const val TABLE_MOBILITY_TRIPS = "mobility_trips"
        const val TABLE_MOBILITY_TRIP_CELLS = "mobility_trip_cells"
        const val TABLE_MOBILITY_TRIP_EDGES = "mobility_trip_edges"

        /**
         * Días de historial que se conservan.
         *
         * v2.3.3 — Eran 60, elegidos contra la ventana de análisis de 30 días de las heurísticas.
         * Nadie los comparó con la duración de la CAMPAÑA: con una recolección de 90 días, la
         * poda que corre en cada arranque del servicio borraba el primer mes de datos —incluido
         * el arranque que ocurre al abrir la app para exportar—. 120 días cubren la campaña
         * completa con margen y siguen acotando el crecimiento de la tabla.
         */
        const val DEFAULT_RETENTION_DAYS = 120

        /**
         * Tope duro de muestras forenses conservadas. Cada muestra ronda los 6-10 KB (lleva el
         * terminal y los diagnósticos), así que sin un límite por número de filas —y no solo por
         * antigüedad— una racha de casos podía llenar el disco, y un disco lleno apaga la
         * recolección en silencio.
         */
        const val MAX_FORENSIC_SAMPLES = 20_000

        /**
         * Una fila solo puede entrenar los baselines si el motor la consideró limpia. Además, la
         * identidad completa debe haber acumulado varias filas limpias en días distintos: hasta
         * entonces sus observaciones se conservan, pero permanecen en cuarentena.
         */
        const val TRUSTED_BASELINE_MIN_SCORE = 85
        /**
         * v2.10.10 — Antigüedad máxima de una fila sin coordenadas para rellenarla con un fix.
         * Cubre la espera del fix preciso (30 s) con margen; una fila más antigua se deja sin GPS.
         */
        const val COORDINATE_BACKFILL_WINDOW_MS = 2L * 60_000L
        /** Tolerancia por redondeo a segundos y relojes ligeramente desfasados. */
        const val COORDINATE_BACKFILL_FUTURE_TOLERANCE_MS = 5_000L
        const val TRUSTED_BASELINE_MIN_SAMPLES = 5
        const val TRUSTED_BASELINE_MIN_DAYS = 2
    }

    /**
     * 3.1.0 (#39) — Write-ahead logging. Con el diario de reversión de antes, cada escritura del
     * servicio bloqueaba las lecturas de la pantalla (y al revés) mientras duraba; con WAL leen y
     * escriben a la vez, y una escritura cortada a medias se descarta entera al reabrir. Se activa
     * antes de abrir la base, para todas sus conexiones. La copia de seguridad ya sabe tratar el
     * WAL: copia también el `-wal` y consolida la copia en un solo fichero en modo DELETE
     * (BackupExporter, AndroidDatabaseOps.consolidate); la restauración mueve `-wal` y `-shm` con
     * la base (RestoreEngine.AUX_SUFFIXES).
     */
    init {
        setWriteAheadLoggingEnabled(true)
    }

    /**
     * Activa las claves ajenas — v2.8.0.
     *
     * `forensic_samples` declara `FOREIGN KEY(case_id) REFERENCES forensic_cases(id) ON DELETE
     * CASCADE` desde el esquema 14, pero SQLite ignora esa cláusula salvo que se active por
     * conexión: `PRAGMA foreign_keys` vale OFF por defecto. O sea que la garantía estaba escrita
     * en la tabla y no se aplicaba, y una muestra podía sobrevivir a su caso.
     *
     * [onConfigure] es el único sitio donde se puede activar: corre antes de `onCreate`/`onUpgrade`
     * y fuera de toda transacción (`setForeignKeyConstraintsEnabled` lanza si hay una abierta).
     *
     * El barrido de huérfanos va después, y en su propio try/catch: en la primera instalación las
     * tablas todavía no existen —`onCreate` corre a continuación— y la sentencia falla sin que eso
     * sea un error. Activar las claves ajenas NO valida las filas ya escritas, solo las futuras;
     * por eso hay que barrer a mano lo que el esquema anterior pudo dejar suelto.
     */
    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
        try {
            // La comprobación previa evita abrir una transacción de escritura en cada arranque
            // solo para borrar cero filas, que es el caso normal.
            val hasOrphans = db.rawQuery(
                "SELECT 1 FROM $TABLE_FORENSIC_SAMPLES WHERE case_id NOT IN " +
                    "(SELECT id FROM $TABLE_FORENSIC_CASES) LIMIT 1",
                null
            ).use { it.moveToFirst() }
            if (hasOrphans) {
                db.execSQL(
                    "DELETE FROM $TABLE_FORENSIC_SAMPLES WHERE case_id NOT IN " +
                        "(SELECT id FROM $TABLE_FORENSIC_CASES)"
                )
            }
        } catch (_: Exception) {
            // Primera instalación (las tablas aún no existen) o base en un estado del que no se
            // puede barrer. En ninguno de los dos casos hay nada que salvar, y fallar aquí
            // impediría abrir la base entera.
        }
    }

    override fun onOpen(db: SQLiteDatabase) {
        super.onOpen(db)
        // v2.10.1 was still local when RAT-specific validation was hardened. If a development
        // install already persisted an impossible sentinel/range, remove only that RF context;
        // serving history, full neighbour identities and every valid fingerprint remain intact.
        val exists = db.rawQuery(
            "SELECT 1 FROM sqlite_master WHERE type='table' AND name=? LIMIT 1",
            arrayOf(TABLE_SITE_RF_NEIGHBOURS)
        ).use { it.moveToFirst() }
        if (!exists) return
        // 3.2.0 (#47) — Primero se pregunta, con una lectura: lo normal es que no haya nada que
        // borrar, y antes se abría una transacción de escritura en cada apertura para nada.
        val needed = db.rawQuery(SiteRfSweep.NEEDED, null).use { it.moveToFirst() && it.getInt(0) != 0 }
        if (!needed) return
        db.beginTransaction()
        try {
            SiteRfSweep.STATEMENTS.forEach(db::execSQL)
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    /** Tabla del historial con las columnas hasta el esquema 19; [applySchemaV20] añade las del 20. */
    private fun createHistoryTable(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS $TABLE_HISTORY (" +
                    "$COLUMN_ID INTEGER PRIMARY KEY AUTOINCREMENT, " +
                    "$COLUMN_TIMESTAMP TEXT, " +
                    "$COLUMN_NET_TYPE TEXT, " +
                    "$COLUMN_CID TEXT, " +
                    "$COLUMN_MNC TEXT, " +
                    "$COLUMN_TAC TEXT, " +
                    "$COLUMN_MCC TEXT, " +
                    "$COLUMN_DBM INTEGER, " +
                    "$COLUMN_VERIFIED TEXT, " +
                    "$COLUMN_SCORE INTEGER DEFAULT 100, " +
                    "$COLUMN_FAILED_H TEXT, " +
                    "$COLUMN_LAT REAL, " +
                    "$COLUMN_LON REAL, " +
                    "$COLUMN_PCI INTEGER, " +
                    "$COLUMN_ARFCN INTEGER, " +
                    "$COLUMN_RSRQ INTEGER, " +
                    "$COLUMN_SINR INTEGER, " +
                    "$COLUMN_ANOMALY_CONFIDENCE REAL DEFAULT 0, " +
                    "$COLUMN_API_LAT REAL, " +
                    "$COLUMN_API_LON REAL, " +
                    "$COLUMN_TA INTEGER, " +
                    "$COLUMN_TA_UNIT TEXT, " +
                    "$COLUMN_RADIO TEXT, " +
                    RADIO_CONTEXT_COLUMNS.joinToString(", ") { (name, type) -> "$name $type" } + ")",
        )
    }

    override fun onCreate(db: SQLiteDatabase) {
        createHistoryTable(db)
        createIndexes(db)
        createIncidentTable(db)
        createForensicTables(db)
        createTransitionTable(db)
        createStableSiteTables(db)
        createMobilityTables(db)
        createServiceStateTable(db)
        applySchemaV20(db)
        applySchemaV21(db)
        applySchemaV22(db)
        applySchemaV23(db)
        applySchemaV24(db)
        applySchemaV25(db)
        applySchemaV26(db)
        applySchemaV27(db)
    }

    /**
     * 3.1.0 (#47) — Base de una versión más nueva: falla con un mensaje claro
     * ([DatabaseDowngradeException]) en vez de la SQLiteException genérica de SQLiteOpenHelper.
     * No se toca nada.
     */
    override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        throw DatabaseDowngradeException(oldVersion, newVersion)
    }

    /**
     * 3.1.0 (#47) — Único punto de apertura ([DatabaseGate]): abre la base (y la migra si hace
     * falta). False si es de una versión más nueva; el estado del gate lo dice y nada se lanza.
     * Lo llaman la actividad y el servicio antes de leer o escribir nada. Cualquier otro fallo de
     * apertura no bloquea aquí: sigue su camino de siempre en la primera escritura (CollectionHealth).
     */
    fun openThroughGate(): Boolean = try {
        DatabaseGate.open { writableDatabase }
    } catch (e: Exception) {
        android.util.Log.w("CellDbHelper", "Apertura fallida (${e.javaClass.simpleName}); se reintenta al escribir.")
        true
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) db.execSQL("ALTER TABLE $TABLE_HISTORY ADD COLUMN $COLUMN_VERIFIED TEXT DEFAULT 'PENDING'")
        if (oldVersion < 3) db.execSQL("ALTER TABLE $TABLE_HISTORY ADD COLUMN $COLUMN_MCC TEXT DEFAULT 'N/A'")
        if (oldVersion < 4) {
            db.execSQL("ALTER TABLE $TABLE_HISTORY ADD COLUMN $COLUMN_SCORE INTEGER DEFAULT 100")
            db.execSQL("ALTER TABLE $TABLE_HISTORY ADD COLUMN $COLUMN_FAILED_H TEXT DEFAULT ''")
        }
        if (oldVersion < 5) {
            db.execSQL("ALTER TABLE $TABLE_HISTORY ADD COLUMN $COLUMN_LAT REAL")
            db.execSQL("ALTER TABLE $TABLE_HISTORY ADD COLUMN $COLUMN_LON REAL")
        }
        if (oldVersion < 6) {
            db.execSQL("ALTER TABLE $TABLE_HISTORY ADD COLUMN $COLUMN_PCI INTEGER")
            db.execSQL("ALTER TABLE $TABLE_HISTORY ADD COLUMN $COLUMN_ARFCN INTEGER")
        }
        if (oldVersion < 7) {
            // Migración aditiva y NO destructiva: solo añade columnas para el fingerprint RF
            // (RSRQ/SINR). Las filas existentes quedan intactas con estas columnas a NULL.
            // Cada ALTER tolera que la columna ya existiera (instalación parcial). 3.1.0 (#47): solo
            // eso; antes se tragaba cualquier excepción (ver SchemaMigration).
            SchemaMigration.tolerateDuplicateColumn { db.execSQL("ALTER TABLE $TABLE_HISTORY ADD COLUMN $COLUMN_RSRQ INTEGER") }
            SchemaMigration.tolerateDuplicateColumn { db.execSQL("ALTER TABLE $TABLE_HISTORY ADD COLUMN $COLUMN_SINR INTEGER") }
        }
        if (oldVersion < 8) {
            // Índices de rendimiento. NO tocan ni una sola fila de datos: solo crean estructuras
            // de búsqueda para acelerar las consultas por identidad de celda y por tiempo, que se
            // ejecutan en cada ciclo de análisis. Importante de cara a la fase de recolección,
            // cuando la tabla crecerá a decenas de miles de filas. Imposible que pierdan datos.
            createIndexes(db)
        }
        if (oldVersion < 9) {
            // Migración a esquema 9, aditiva y NO destructiva: tres columnas nuevas. Las filas
            // existentes quedan intactas (threat_prob = 0, api_lat/api_lon = NULL). Cada ALTER
            // tolera que la columna ya existiera en una instalación parcial (SchemaMigration).
            //
            // NOTA sobre el histórico anterior a v2.1: las filas viejas pueden tener en
            // lat/lon la coordenada de la ANTENA (bug corregido en esta versión) en lugar de la
            // posición GPS. No se tocan aquí — borrarlas o moverlas automáticamente sería
            // adivinar. Se recomienda partir de un historial limpio (Ajustes > borrar historial)
            // para que el baseline geográfico se construya solo con datos correctos.
            SchemaMigration.tolerateDuplicateColumn { db.execSQL("ALTER TABLE $TABLE_HISTORY ADD COLUMN $COLUMN_ANOMALY_CONFIDENCE REAL DEFAULT 0") }
            SchemaMigration.tolerateDuplicateColumn { db.execSQL("ALTER TABLE $TABLE_HISTORY ADD COLUMN $COLUMN_API_LAT REAL") }
            SchemaMigration.tolerateDuplicateColumn { db.execSQL("ALTER TABLE $TABLE_HISTORY ADD COLUMN $COLUMN_API_LON REAL") }
        }
        if (oldVersion < 10) {
            // Migración a esquema 10, aditiva y NO destructiva: se registra el Timing Advance
            // crudo con su unidad. Las filas anteriores quedan con ambas columnas a NULL, que es lo
            // honesto: en aquel momento el dato no se guardaba, y eso no es lo mismo que "no había".
            SchemaMigration.tolerateDuplicateColumn { db.execSQL("ALTER TABLE $TABLE_HISTORY ADD COLUMN $COLUMN_TA INTEGER") }
            SchemaMigration.tolerateDuplicateColumn { db.execSQL("ALTER TABLE $TABLE_HISTORY ADD COLUMN $COLUMN_TA_UNIT TEXT") }
        }
        if (oldVersion < 11) {
            // Migración a esquema 11, aditiva y NO destructiva: una columna para la tecnología de
            // radio. Las filas anteriores quedan con NULL, y las consultas de identidad lo tratan
            // como "no consta" en vez de como un desacuerdo — un historial antiguo sigue siendo
            // válido, sencillamente no sabe de qué tecnología era cada observación.
            SchemaMigration.tolerateDuplicateColumn { db.execSQL("ALTER TABLE $TABLE_HISTORY ADD COLUMN $COLUMN_RADIO TEXT") }
        }
        if (oldVersion < 12) {
            // La identidad histórica completa incluye la tecnología. El índice anterior se
            // conserva para compatibilidad, y este evita mezclar o ralentizar LTE/NR/UMTS/GSM.
            createRadioIdentityIndex(db)
        }
        if (oldVersion < 13) createIncidentTable(db)
        if (oldVersion < 14) createForensicTables(db)
        if (oldVersion < 15) createTransitionTable(db)
        if (oldVersion < 16) createStableSiteTables(db)
        if (oldVersion < 17) {
            SchemaMigration.tolerateDuplicateColumn { db.execSQL("ALTER TABLE $TABLE_CELL_TRANSITIONS ADD COLUMN trip_count INTEGER NOT NULL DEFAULT 0") }
            SchemaMigration.tolerateDuplicateColumn { db.execSQL("ALTER TABLE $TABLE_CELL_TRANSITIONS ADD COLUMN last_trip_id TEXT") }
            SchemaMigration.tolerateDuplicateColumn { db.execSQL("ALTER TABLE $TABLE_CELL_TRANSITIONS ADD COLUMN mobility_first_seen_ms INTEGER") }
            SchemaMigration.tolerateDuplicateColumn { db.execSQL("ALTER TABLE $TABLE_CELL_TRANSITIONS ADD COLUMN mobility_last_seen_ms INTEGER") }
            createMobilityTables(db)
        }
        if (oldVersion < 18) createStableSiteRfNeighbourTables(db)
        if (oldVersion < 19) {
            // Migración a esquema 19, aditiva y NO destructiva: columnas de contexto de radio en
            // el historial y una tabla de eventos de servicio. Las filas existentes quedan con
            // NULL. Cada ALTER tolera que la columna ya existiera (SchemaMigration).
            RADIO_CONTEXT_COLUMNS.forEach { (name, type) ->
                SchemaMigration.tolerateDuplicateColumn { db.execSQL("ALTER TABLE $TABLE_HISTORY ADD COLUMN $name $type") }
            }
            createServiceStateTable(db)
        }
        if (oldVersion < 20) applySchemaV20(db)
        if (oldVersion < 21) applySchemaV21(db)
        if (oldVersion < 22) applySchemaV22(db)
        if (oldVersion < 23) applySchemaV23(db)
        if (oldVersion < 24) applySchemaV24(db)
        if (oldVersion < 25) applySchemaV25(db)
        if (oldVersion < 26) applySchemaV26(db)
        if (oldVersion < 27) applySchemaV27(db)
    }

    /**
     * 3.0 — Esquema 20 (ver [SchemaV20]). Una columna que ya existe (instalación parcial) se
     * acepta; cualquier otro fallo se propaga: seguir con un esquema a medias haría fallar en
     * silencio cada escritura del historial, que es peor que no abrir la base de datos.
     *
     * Antes de añadir columnas se asegura de que existan las tres tablas que toca. Una base de
     * datos a la que le falte alguna (instalación parcial o rota) la recibe vacía, sin datos
     * inventados; antes el ALTER fallaba con "no such table" y la app no llegaba a abrir.
     */
    /**
     * 3.0 — Esquema 22 (ver [SchemaV22]): tablas nuevas del perfil local. Solo CREATE ... IF NOT
     * EXISTS; `history` debe existir antes por la referencia de `profile_evaluations`.
     */
    private fun applySchemaV22(db: SQLiteDatabase) {
        createHistoryTable(db)
        SchemaV22.STATEMENTS.forEach(db::execSQL)
    }

    /**
     * 3.0 — Esquema 23 (ver [SchemaV23]): columnas nuevas de `local_profile`. Se asegura antes de que
     * la tabla exista; una columna que ya existe (instalación parcial) se acepta y cualquier otro
     * fallo se propaga, como en [applySchemaV20].
     */
    private fun applySchemaV23(db: SQLiteDatabase) {
        applySchemaV22(db)
        SchemaV23.STATEMENTS.forEach { sql ->
            try {
                db.execSQL(sql)
            } catch (e: android.database.sqlite.SQLiteException) {
                if (e.message?.contains("duplicate column", ignoreCase = true) != true) throw e
            }
        }
    }

    /**
     * 3.0 (L2) — Esquema 24 (ver [SchemaV24]): identidad de la observación en `history` y en
     * `profile_evaluations`. Las tablas se aseguran antes; una columna que ya existe se acepta y
     * cualquier otro fallo se propaga, como en [applySchemaV23].
     */
    private fun applySchemaV24(db: SQLiteDatabase) {
        applySchemaV23(db)
        SchemaV24.STATEMENTS.forEach { sql ->
            try {
                db.execSQL(sql)
            } catch (e: android.database.sqlite.SQLiteException) {
                if (e.message?.contains("duplicate column", ignoreCase = true) != true) throw e
            }
        }
    }

    /**
     * 3.0 (UI2) — Esquema 25 (ver [SchemaV25]): último resultado evaluado y fallos de cada ruta.
     * La tabla se asegura antes; una columna que ya existe se acepta y cualquier otro fallo se
     * propaga. El relleno de filas anteriores solo se hace si la columna marcadora se acaba de crear
     * (misma transacción que onUpgrade): nunca se aplica dos veces ni a rutas nuevas.
     */
    private fun applySchemaV25(db: SQLiteDatabase) {
        applySchemaV24(db)
        createTransitionTable(db)
        var markerCreated = false
        SchemaV25.COLUMNS.forEach { sql ->
            try {
                db.execSQL(sql)
                if (sql.endsWith("ADD COLUMN ${SchemaV25.MARKER_COLUMN} TEXT")) markerCreated = true
            } catch (e: android.database.sqlite.SQLiteException) {
                if (e.message?.contains("duplicate column", ignoreCase = true) != true) throw e
            }
        }
        if (markerCreated) SchemaV25.BACKFILL.forEach(db::execSQL)
    }

    /**
     * 3.1.0 — Esquema 26 (ver [SchemaV26]): churn de celdas en `history`. Solo añade columnas (NULL en
     * las filas anteriores); una columna que ya existe se acepta y cualquier otro fallo se propaga,
     * como en [applySchemaV24].
     */
    private fun applySchemaV26(db: SQLiteDatabase) {
        applySchemaV25(db)
        SchemaV26.STATEMENTS.forEach { sql ->
            try {
                db.execSQL(sql)
            } catch (e: android.database.sqlite.SQLiteException) {
                if (e.message?.contains("duplicate column", ignoreCase = true) != true) throw e
            }
        }
    }

    /**
     * 3.2.0 — Esquema 27 (ver [SchemaV27]): `rf_settled` en `history` (#51) y dos reparaciones de
     * filas anteriores (lecturas mezcladas, #51; posiciones aisladas, #54). La columna, como en
     * [applySchemaV26]: una que ya existe se acepta y cualquier otro fallo se propaga. Las
     * reparaciones solo corren cuando la columna se acaba de añadir, y un fallo de una de ellas se
     * anota y no impide abrir la base: son una mejora de filas viejas, no parte del esquema.
     */
    private fun applySchemaV27(db: SQLiteDatabase) {
        applySchemaV26(db)
        var columnAdded = false
        SchemaV27.STATEMENTS.forEach { sql ->
            try {
                db.execSQL(sql)
                columnAdded = true
            } catch (e: android.database.sqlite.SQLiteException) {
                if (e.message?.contains("duplicate column", ignoreCase = true) != true) throw e
            }
        }
        if (columnAdded) SchemaV27.REPAIRS.forEach { repair ->
            try {
                db.execSQL(repair)
            } catch (e: android.database.sqlite.SQLiteException) {
                android.util.Log.w("CellDbHelper", "Reparación del esquema 27 omitida: ${e.javaClass.simpleName}")
            }
        }
    }

    /** 3.0 — Esquema 21 (ver [SchemaV21]); mismas reglas que [applySchemaV20]. */
    private fun applySchemaV21(db: SQLiteDatabase) {
        createHistoryTable(db)
        SchemaV21.STATEMENTS.forEach { sql ->
            try {
                db.execSQL(sql)
            } catch (e: Exception) {
                if (e.message?.contains("duplicate column", ignoreCase = true) != true) throw e
            }
        }
    }

    private fun applySchemaV20(db: SQLiteDatabase) {
        createHistoryTable(db)
        createIncidentTable(db)
        createForensicTables(db)
        SchemaV20.STATEMENTS.forEach { sql ->
            try {
                db.execSQL(sql)
            } catch (e: Exception) {
                if (e.message?.contains("duplicate column", ignoreCase = true) != true) throw e
            }
        }
    }

    /** v2.10.4 — Cambios de estado de servicio (ServiceState). Solo recolección. */
    private fun createServiceStateTable(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS $TABLE_SERVICE_STATE_EVENTS (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, ts_ms INTEGER NOT NULL, state TEXT NOT NULL, " +
                "data_registered INTEGER, voice_registered INTEGER, searching INTEGER, " +
                "roaming INTEGER NOT NULL DEFAULT 0, operator_numeric TEXT, operator_alpha TEXT, " +
                "sim_operator TEXT, manual_selection INTEGER NOT NULL DEFAULT 0, channel_number INTEGER, " +
                "cell_bandwidths TEXT, data_network TEXT, voice_network TEXT, source TEXT NOT NULL)"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_service_state_ts ON $TABLE_SERVICE_STATE_EVENTS(ts_ms)")
    }

    /** Guarda un cambio de estado de servicio. Devuelve el rowId, o -1 si falló. */
    fun insertServiceStateEvent(snapshot: ServiceStateSnapshot): Long = try {
        writableDatabase.insert(TABLE_SERVICE_STATE_EVENTS, null, ContentValues().apply {
            put("ts_ms", snapshot.timestampMs)
            put("state", snapshot.state.name)
            snapshot.dataRegistered?.let { put("data_registered", if (it) 1 else 0) }
            snapshot.voiceRegistered?.let { put("voice_registered", if (it) 1 else 0) }
            snapshot.searching?.let { put("searching", if (it) 1 else 0) }
            put("roaming", if (snapshot.roaming) 1 else 0)
            snapshot.operatorNumeric?.let { put("operator_numeric", it) }
            snapshot.operatorAlphaLong?.let { put("operator_alpha", it) }
            snapshot.simOperator?.let { put("sim_operator", it) }
            put("manual_selection", if (snapshot.manualSelection) 1 else 0)
            snapshot.channelNumber?.let { put("channel_number", it) }
            if (snapshot.cellBandwidthsKhz.isNotEmpty()) put("cell_bandwidths", snapshot.cellBandwidthsKhz.joinToString(";"))
            snapshot.dataNetworkType?.let { put("data_network", it) }
            snapshot.voiceNetworkType?.let { put("voice_network", it) }
            put("source", snapshot.source.name)
        })
    } catch (_: Exception) {
        -1L
    }

    /** Eventos de servicio, del más reciente al más antiguo. [limit] nulo = todos. */
    /**
     * v2.10.10 — Lee varias consultas como una sola instantánea. La app usa una única conexión,
     * así que mientras dura la transacción ninguna escritura se cuela entre consultas: un export
     * de varias tablas no mezcla datos de antes y de después de una escritura o una poda.
     */
    fun <T> readConsistently(block: () -> T): T {
        val db = writableDatabase
        db.beginTransactionNonExclusive()
        try {
            val result = block()
            db.setTransactionSuccessful()
            return result
        } finally {
            db.endTransaction()
        }
    }

    /**
     * @param strict v2.10.10 — true en exportaciones: un error de lectura se propaga en vez de
     *   devolver una lista parcial que después se exportaba como si estuviera completa.
     */
    fun getServiceStateEvents(limit: Int? = null, strict: Boolean = false): List<ServiceStateSnapshot> {
        val events = mutableListOf<ServiceStateSnapshot>()
        try {
            val sql = "SELECT * FROM $TABLE_SERVICE_STATE_EVENTS ORDER BY ts_ms DESC, id DESC" +
                (limit?.coerceAtLeast(1)?.let { " LIMIT $it" } ?: "")
            readableDatabase.rawQuery(sql, null).use { c ->
                fun int(name: String): Int? = c.getColumnIndex(name).takeIf { it >= 0 && !c.isNull(it) }?.let(c::getInt)
                fun str(name: String): String? = c.getColumnIndex(name).takeIf { it >= 0 && !c.isNull(it) }?.let(c::getString)
                fun bool(name: String): Boolean? = int(name)?.let { it != 0 }
                while (c.moveToNext()) {
                    events += ServiceStateSnapshot(
                        timestampMs = c.getLong(c.getColumnIndexOrThrow("ts_ms")),
                        state = runCatching { ServiceRegistrationState.valueOf(str("state") ?: "") }
                            .getOrDefault(ServiceRegistrationState.UNKNOWN),
                        dataRegistered = bool("data_registered"),
                        voiceRegistered = bool("voice_registered"),
                        searching = bool("searching"),
                        roaming = bool("roaming") ?: false,
                        operatorNumeric = str("operator_numeric"),
                        operatorAlphaLong = str("operator_alpha"),
                        simOperator = str("sim_operator"),
                        manualSelection = bool("manual_selection") ?: false,
                        channelNumber = int("channel_number"),
                        cellBandwidthsKhz = str("cell_bandwidths")?.split(";")?.mapNotNull { it.toIntOrNull() }.orEmpty(),
                        dataNetworkType = str("data_network"),
                        voiceNetworkType = str("voice_network"),
                        source = runCatching { ServiceStateSource.valueOf(str("source") ?: "") }
                            .getOrDefault(ServiceStateSource.POLL)
                    )
                }
            }
        } catch (error: Exception) {
            // Lectura best-effort para la pantalla: una tabla ausente devuelve lista vacía.
            if (strict) throw error
        }
        return events
    }

    /** Número de eventos de servicio guardados. */
    fun countServiceStateEvents(): Int = try {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM $TABLE_SERVICE_STATE_EVENTS", null).use {
            if (it.moveToFirst()) it.getInt(0) else 0
        }
    } catch (_: Exception) {
        0
    }

    private fun createStableSiteTables(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS $TABLE_SITE_CELLS (site_key TEXT NOT NULL, cell_identity TEXT NOT NULL, role TEXT NOT NULL, first_seen_ms INTEGER NOT NULL, last_seen_ms INTEGER NOT NULL, observations INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(site_key,cell_identity,role))")
        db.execSQL("CREATE TABLE IF NOT EXISTS $TABLE_SITE_DAYS (site_key TEXT NOT NULL, cell_identity TEXT NOT NULL, role TEXT NOT NULL, day TEXT NOT NULL, PRIMARY KEY(site_key,cell_identity,role,day))")
        db.execSQL("CREATE TABLE IF NOT EXISTS $TABLE_SITE_EVENTS (event_key TEXT NOT NULL, site_key TEXT NOT NULL, cell_identity TEXT NOT NULL, role TEXT NOT NULL, seen_ms INTEGER NOT NULL, PRIMARY KEY(event_key,cell_identity,role))")
        db.execSQL("CREATE TABLE IF NOT EXISTS $TABLE_SITE_MOTION_DAYS (site_key TEXT NOT NULL, day TEXT NOT NULL, state TEXT NOT NULL, accuracy_band_m INTEGER, duration_s INTEGER NOT NULL, displacement_band_m INTEGER, PRIMARY KEY(site_key,day,state))")
        db.execSQL("CREATE TABLE IF NOT EXISTS $TABLE_SITE_HOLDS (episode_id TEXT PRIMARY KEY NOT NULL, site_key TEXT NOT NULL, cell_identity TEXT NOT NULL, first_seen_ms INTEGER NOT NULL, last_seen_ms INTEGER NOT NULL, active INTEGER NOT NULL DEFAULT 1, forensic_opened_ms INTEGER)")
        db.execSQL("CREATE TABLE IF NOT EXISTS $TABLE_SITE_SHADOW_TRIGGERS (episode_id TEXT PRIMARY KEY NOT NULL, site_key TEXT, previous_identity TEXT, candidate_identity TEXT NOT NULL, first_seen_ms INTEGER NOT NULL, last_seen_ms INTEGER NOT NULL, evaluated_ms INTEGER, closed_ms INTEGER, shadow_recorded INTEGER NOT NULL DEFAULT 0, reason TEXT, motion_state TEXT, feature_state TEXT, globally_known INTEGER, known_at_site INTEGER, seen_as_neighbour INTEGER, serving_days INTEGER, neighbour_days INTEGER, corroborated INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_site_events_seen ON $TABLE_SITE_EVENTS(seen_ms)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_site_cells_seen ON $TABLE_SITE_CELLS(last_seen_ms)")
        createStableSiteRfNeighbourTables(db)
    }

    private fun createStableSiteRfNeighbourTables(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS $TABLE_SITE_RF_NEIGHBOURS (site_key TEXT NOT NULL, fingerprint TEXT NOT NULL, radio TEXT NOT NULL, arfcn INTEGER NOT NULL, pci INTEGER NOT NULL, mcc TEXT, mnc TEXT, tac TEXT, first_seen_ms INTEGER NOT NULL, last_seen_ms INTEGER NOT NULL, observations INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(site_key,fingerprint))")
        db.execSQL("CREATE TABLE IF NOT EXISTS $TABLE_SITE_RF_NEIGHBOUR_DAYS (site_key TEXT NOT NULL, fingerprint TEXT NOT NULL, day TEXT NOT NULL, PRIMARY KEY(site_key,fingerprint,day))")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_site_rf_neighbours_seen ON $TABLE_SITE_RF_NEIGHBOURS(last_seen_ms)")
    }

    private fun createTransitionTable(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS $TABLE_CELL_TRANSITIONS (" +
                "from_identity TEXT NOT NULL, to_identity TEXT NOT NULL, " +
                "observations INTEGER NOT NULL DEFAULT 0, trusted_observations INTEGER NOT NULL DEFAULT 0, " +
                "last_status TEXT NOT NULL, last_seen_ms INTEGER NOT NULL, " +
                "trip_count INTEGER NOT NULL DEFAULT 0, last_trip_id TEXT, " +
                "mobility_first_seen_ms INTEGER, mobility_last_seen_ms INTEGER, " +
                "PRIMARY KEY(from_identity, to_identity))"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_cell_transitions_seen ON " +
                "$TABLE_CELL_TRANSITIONS(last_seen_ms)"
        )
    }

    private fun createMobilityTables(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS $TABLE_MOBILITY_TRIPS (" +
                "trip_id TEXT PRIMARY KEY NOT NULL, started_at_ms INTEGER NOT NULL, " +
                "last_seen_ms INTEGER NOT NULL, has_moving INTEGER NOT NULL DEFAULT 0, " +
                "last_serving TEXT, same_serving_since_ms INTEGER NOT NULL, static_since_ms INTEGER, " +
                "state TEXT NOT NULL, close_reason TEXT, closed_at_ms INTEGER)"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS $TABLE_MOBILITY_TRIP_CELLS (" +
                "trip_id TEXT NOT NULL, cell_identity TEXT NOT NULL, " +
                "PRIMARY KEY(trip_id,cell_identity), FOREIGN KEY(trip_id) REFERENCES " +
                "$TABLE_MOBILITY_TRIPS(trip_id) ON DELETE CASCADE)"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS $TABLE_MOBILITY_TRIP_EDGES (" +
                "trip_id TEXT NOT NULL, from_identity TEXT NOT NULL, to_identity TEXT NOT NULL, " +
                "PRIMARY KEY(trip_id,from_identity,to_identity), FOREIGN KEY(trip_id) REFERENCES " +
                "$TABLE_MOBILITY_TRIPS(trip_id) ON DELETE CASCADE)"
        )
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS idx_one_open_mobility_trip ON $TABLE_MOBILITY_TRIPS(state) WHERE state='OPEN'")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_mobility_trips_closed ON $TABLE_MOBILITY_TRIPS(state,closed_at_ms)")
    }

    /** Últimas posiciones GPS válidas donde este dispositivo observó la identidad indicada. */
    fun getCellLocationSamples(cell: CellData, limit: Int = 40): List<CellLocationSample> {
        if (cell.cellId == "N/A" || cell.radioTech == RadioTech.UNKNOWN) return emptyList()
        val cutoff = System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1000
        val out = mutableListOf<CellLocationSample>()
        if (!hasMatureTrustedBaseline(cell.cellId, cell.mnc, cell.tac, cell.mcc, cell.radioTech, cutoff)) {
            return emptyList()
        }
        // 3.0 — Se leen hasta PROFILE_SCAN_ROWS filas y se reparten entre días distintos
        // (CellGeometry.spreadAcrossDays), en vez de quedarse con las [limit] más recientes.
        val rows = mutableListOf<Pair<String, CellLocationSample>>()
        readableDatabase.rawQuery(
            "SELECT $COLUMN_LAT,$COLUMN_LON,substr($COLUMN_TIMESTAMP,1,10) FROM $TABLE_HISTORY " +
                "WHERE $COLUMN_CID=? AND $COLUMN_MNC=? AND $COLUMN_TAC=? AND $COLUMN_MCC=? " +
                "AND $COLUMN_RADIO=? AND $COLUMN_LAT IS NOT NULL AND $COLUMN_LON IS NOT NULL " +
                "AND $COLUMN_SCORE>=? AND ${StoredReasons.cleanSql(COLUMN_FAILED_H)} " +
                "AND ${observedSince()} ORDER BY $NEWEST_FIRST LIMIT ?",
            arrayOf(
                cell.cellId, cell.mnc, cell.tac, cell.mcc, cell.radioTech.name,
                TRUSTED_BASELINE_MIN_SCORE.toString(), *since(cutoff),
                com.alexisgordr.icdetector.core.CellGeometry.PROFILE_SCAN_ROWS.toString()
            )
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val lat = cursor.getDouble(0)
                val lon = cursor.getDouble(1)
                if (lat in -90.0..90.0 && lon in -180.0..180.0 && !(lat == 0.0 && lon == 0.0)) {
                    rows += cursor.getString(2).orEmpty() to CellLocationSample(lat, lon)
                }
            }
        }
        out += com.alexisgordr.icdetector.core.CellGeometry.spreadAcrossDays(rows, limit)
        return out
    }

    /**
     * Solo para mostrar (#18): si la celda ya pasó la puerta de confianza de las líneas base
     * (5 muestras limpias en 2 días distintos, últimos 30 días). Misma consulta que usan las
     * líneas base; no cambia qué aprenden ni cuándo.
     */
    fun hasTrustedBaselineGate(cellId: String, mnc: String, tac: String, mcc: String, radio: RadioTech): Boolean {
        val cutoff = System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1000
        return hasMatureTrustedBaseline(cellId, mnc, tac, mcc, radio, cutoff)
    }

    /**
     * Puerta de promoción de la cuarentena. No crea otra tabla ni modifica filas: el historial
     * completo sigue siendo auditable/exportable y solo cambia qué subconjunto aprende el motor.
     */
    private fun hasMatureTrustedBaseline(
        cellId: String,
        mnc: String,
        tac: String,
        mcc: String,
        radio: RadioTech,
        sinceMs: Long
    ): Boolean = readableDatabase.rawQuery(
        "SELECT COUNT(*),COUNT(DISTINCT substr($COLUMN_TIMESTAMP,1,10)) FROM $TABLE_HISTORY " +
            "WHERE $COLUMN_CID=? AND $COLUMN_MNC=? AND $COLUMN_TAC=? AND $COLUMN_MCC=? " +
            "AND $COLUMN_RADIO=? AND ${observedSince()} AND $COLUMN_SCORE>=? " +
            "AND ${StoredReasons.cleanSql(COLUMN_FAILED_H)}",
        arrayOf(
            cellId, mnc, tac, mcc, radio.name, *since(sinceMs),
            TRUSTED_BASELINE_MIN_SCORE.toString()
        )
    ).use { cursor ->
        cursor.moveToFirst() && cursor.getInt(0) >= TRUSTED_BASELINE_MIN_SAMPLES &&
            cursor.getInt(1) >= TRUSTED_BASELINE_MIN_DAYS
    }

    /**
     * Igual que [getCellLocationSamples] pero para TODAS las celdas en una sola pasada, indexado
     * por identidad (`MCC-MNC-TAC-CID-RADIO`).
     *
     * Existe por una razón de coste, no de comodidad: la pestaña de geometría necesita el perfil
     * de varias decenas de celdas a la vez, y hacerlo con [getCellLocationSamples] serían tantas
     * consultas como celdas. Aquí se recorre el historial una vez, en orden descendente, y se
     * reparten [perCell] muestras de cada identidad entre días distintos — mismo criterio, mismo
     * saneamiento de coordenadas y misma ventana de 30 días que la consulta por celda, para que
     * los números que se dibujan sean exactamente los que usa H16.
     *
     * Es de solo lectura y no toca ni el baseline ni la detección.
     */
    fun getAllCellLocationSamples(
        perCell: Int = 40,
        days: Int = 30
    ): Map<String, List<CellLocationSample>> {
        val cutoff = System.currentTimeMillis() - days.toLong() * 24 * 60 * 60 * 1000
        val rows = LinkedHashMap<String, MutableList<Pair<String, CellLocationSample>>>()
        readableDatabase.rawQuery(
            "SELECT $COLUMN_MCC,$COLUMN_MNC,$COLUMN_TAC,$COLUMN_CID,$COLUMN_RADIO," +
                "$COLUMN_LAT,$COLUMN_LON,substr($COLUMN_TIMESTAMP,1,10) FROM $TABLE_HISTORY " +
                "WHERE $COLUMN_LAT IS NOT NULL AND $COLUMN_LON IS NOT NULL " +
                "AND $COLUMN_SCORE>=? " +
                "AND ${StoredReasons.cleanSql(COLUMN_FAILED_H)} " +
                "AND ${observedSince()} ORDER BY $NEWEST_FIRST",
            arrayOf(TRUSTED_BASELINE_MIN_SCORE.toString(), *since(cutoff))
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val cid = cursor.getString(3) ?: continue
                if (cid == "N/A") continue
                val radio = cursor.getString(4) ?: continue
                if (radio == RadioTech.UNKNOWN.name) continue
                val lat = cursor.getDouble(5)
                val lon = cursor.getDouble(6)
                if (lat !in -90.0..90.0 || lon !in -180.0..180.0) continue
                if (lat == 0.0 && lon == 0.0) continue
                val identity = "${cursor.getString(0)}-${cursor.getString(1)}-" +
                    "${cursor.getString(2)}-$cid-$radio"
                val bucket = rows.getOrPut(identity) { mutableListOf() }
                if (bucket.size < com.alexisgordr.icdetector.core.CellGeometry.PROFILE_SCAN_ROWS) {
                    bucket += cursor.getString(7).orEmpty() to CellLocationSample(lat, lon)
                }
            }
        }
        // 3.0 — Mismo reparto entre días que getCellLocationSamples.
        return rows.mapValuesTo(LinkedHashMap()) { (_, list) ->
            com.alexisgordr.icdetector.core.CellGeometry.spreadAcrossDays(list, perCell)
        }
    }

    fun getTrustedTransitionCount(fromIdentity: String, toIdentity: String): Int =
        readableDatabase.rawQuery(
            "SELECT trusted_observations FROM $TABLE_CELL_TRANSITIONS " +
                "WHERE from_identity=? AND to_identity=?",
            arrayOf(fromIdentity, toIdentity)
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else 0 }

    /**
     * Vista agregada para el explorador técnico; no modifica el baseline ni la detección.
     * Acotada a las [limit] rutas usadas más recientemente para que las pantallas no carguen
     * miles de filas. Para exportar se usa [getAllCellTransitions].
     */
    fun getCellTransitions(limit: Int = 250): List<CellTransitionSummary> =
        queryCellTransitions(limit.coerceIn(1, 1_000))

    /**
     * v2.10.6 — Todas las rutas guardadas, sin tope. Las exportaciones de Topología y Geometry
     * usaban la lista acotada de las pantallas (250 / 1.000) y salían recortadas en silencio.
     * Solo lee: no toca la detección ni lo que se guarda.
     */
    fun getAllCellTransitions(): List<CellTransitionSummary> = queryCellTransitions(null)

    private fun queryCellTransitions(limit: Int?): List<CellTransitionSummary> {
        val out = mutableListOf<CellTransitionSummary>()
        readableDatabase.rawQuery(
            "SELECT from_identity,to_identity,observations,trusted_observations,last_status,last_seen_ms," +
                "trip_count,last_trip_id,mobility_first_seen_ms,mobility_last_seen_ms," +
                "last_evaluated_status,last_evaluated_ms,last_explanation,failed_count,failure_history " +
                "FROM $TABLE_CELL_TRANSITIONS ORDER BY last_seen_ms DESC" +
                (if (limit != null) " LIMIT ?" else ""),
            limit?.let { arrayOf(it.toString()) }
        ).use { cursor ->
            while (cursor.moveToNext()) {
                out += CellTransitionSummary(
                    fromIdentity = cursor.getString(0),
                    toIdentity = cursor.getString(1),
                    observations = cursor.getInt(2),
                    trustedObservations = cursor.getInt(3),
                    lastStatus = runCatching { HeuristicStatus.valueOf(cursor.getString(4)) }
                        .getOrDefault(HeuristicStatus.NOT_EVALUATED),
                    lastSeenMs = cursor.getLong(5),
                    tripCount = cursor.getInt(6), lastTripId = if (cursor.isNull(7)) null else cursor.getString(7),
                    mobilityFirstSeenMs = if (cursor.isNull(8)) null else cursor.getLong(8),
                    mobilityLastSeenMs = if (cursor.isNull(9)) null else cursor.getLong(9),
                    // 3.0 (UI2) — Solo PASSED/FAILED cuentan como último evaluado.
                    lastEvaluatedStatus = com.alexisgordr.icdetector.core.RouteReview.evaluatedFrom(if (cursor.isNull(10)) null else cursor.getString(10)),
                    lastEvaluatedMs = if (cursor.isNull(11)) null else cursor.getLong(11),
                    lastExplanation = if (cursor.isNull(12)) null else cursor.getString(12),
                    failedCount = cursor.getInt(13),
                    failureHistory = RouteFailureHistory.fromStored(if (cursor.isNull(14)) null else cursor.getString(14))
                )
            }
        }
        return out
    }

    /**
     * Read-only snapshot for Geometry/export. It never mutates an open trip.
     * [limit] bounds the screen; `null` (export) returns every stored route and trip.
     */
    fun getMobilityGeometrySnapshot(limit: Int? = 1_000): MobilityGeometrySnapshot {
        val transitions = if (limit == null) getAllCellTransitions() else getCellTransitions(limit)
        val trips = mutableListOf<MobilityTripSummary>()
        readableDatabase.rawQuery(
            "SELECT t.trip_id,t.started_at_ms,t.closed_at_ms,t.state,t.close_reason,t.has_moving," +
                "COUNT(DISTINCT c.cell_identity),COUNT(DISTINCT e.from_identity||char(0)||e.to_identity),t.last_serving " +
                "FROM $TABLE_MOBILITY_TRIPS t LEFT JOIN $TABLE_MOBILITY_TRIP_CELLS c ON c.trip_id=t.trip_id " +
                "LEFT JOIN $TABLE_MOBILITY_TRIP_EDGES e ON e.trip_id=t.trip_id GROUP BY t.trip_id " +
                "ORDER BY t.started_at_ms DESC" + (if (limit != null) " LIMIT ?" else ""),
            limit?.let { arrayOf(it.coerceIn(1, 5_000).toString()) }
        ).use { c -> while (c.moveToNext()) trips += MobilityTripSummary(
            c.getString(0), c.getLong(1), if(c.isNull(2))null else c.getLong(2), c.getString(3),
            if(c.isNull(4))null else c.getString(4), c.getInt(5)!=0, c.getInt(6), c.getInt(7),
            if(c.isNull(8))null else c.getString(8)
        ) }
        val open = trips.firstOrNull { it.state == "OPEN" }
        val pending = if (open == null) emptySet() else tripEdges(open.tripId)
        // 3.0 (G2) — La celda actual del viaje, con todas sus aristas (sin el tope de la pantalla) y
        // la misma política que el servicio: muestra lo mismo que la evaluación en directo.
        val currentCell = open?.lastServing?.let { com.alexisgordr.icdetector.core.MobilityFamiliarityPolicy.assess(historicalEdgeCounts(it).values) }
        return MobilityGeometryProjection.build(transitions, trips, pending).copy(currentCell = currentCell)
    }

    /**
     * PASSED incrementa el baseline fiable; FAILED/N/A solo quedan auditados como observación.
     * 3.0 (UI2) — Además guarda el último resultado evaluado (solo PASSED/FAILED), el motivo de un
     * N/A y la cuenta de FAILED (ver [SchemaV25]). Lo que aprende H16 no cambia.
     */
    fun recordCellTransition(result: TransitionCoherenceResult) {
        val from = result.fromIdentity ?: return
        val to = result.toIdentity ?: return
        val trustedIncrement = com.alexisgordr.icdetector.core.TransitionCoherence.trustedIncrement(result)
        val observation = SchemaV25.observationArgs(trustedIncrement, result.status.name, System.currentTimeMillis(), result.explanation)
        val db = writableDatabase
        db.beginTransaction()
        try {
            // Una sola sentencia: contadores y metadatos se actualizan juntos y de forma atómica.
            val changed = db.compileStatement(SchemaV25.RECORD_UPDATE).use { st ->
                bindAll(st, arrayOf<Any?>(*observation, from, to))
                st.executeUpdateDelete()
            }
            if (changed == 0) {
                db.compileStatement(SchemaV25.RECORD_INSERT).use { st ->
                    bindAll(st, arrayOf<Any?>(from, to, *observation))
                    st.executeInsert()
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun bindAll(st: android.database.sqlite.SQLiteStatement, args: Array<Any?>) {
        args.forEachIndexed { i, v ->
            when (v) {
                null -> st.bindNull(i + 1)
                is Int -> st.bindLong(i + 1, v.toLong())
                is Long -> st.bindLong(i + 1, v)
                else -> st.bindString(i + 1, v.toString())
            }
        }
    }

    override fun openTrip(): MobilityTrip? = readableDatabase.rawQuery(
        "SELECT trip_id,started_at_ms,last_seen_ms,has_moving,last_serving," +
            "same_serving_since_ms,static_since_ms FROM $TABLE_MOBILITY_TRIPS " +
            "WHERE state='OPEN' LIMIT 1", null
    ).use { c ->
        if (!c.moveToFirst()) null else MobilityTrip(
            id = c.getString(0), startedAtMs = c.getLong(1), lastSeenMs = c.getLong(2),
            hasMoving = c.getInt(3) != 0, lastServing = c.getString(4),
            sameServingSinceMs = c.getLong(5), staticSinceMs = if (c.isNull(6)) null else c.getLong(6)
        )
    }

    override fun createTrip(trip: MobilityTrip, firstCell: String) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.insertOrThrow(TABLE_MOBILITY_TRIPS, null, ContentValues().apply {
                put("trip_id", trip.id); put("started_at_ms", trip.startedAtMs); put("last_seen_ms", trip.lastSeenMs)
                put("has_moving", if (trip.hasMoving) 1 else 0); put("last_serving", trip.lastServing)
                put("same_serving_since_ms", trip.sameServingSinceMs); putNull("static_since_ms"); put("state", "OPEN")
            })
            db.insertOrThrow(TABLE_MOBILITY_TRIP_CELLS, null, ContentValues().apply {
                put("trip_id", trip.id); put("cell_identity", firstCell)
            })
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    override fun updateTrip(trip: MobilityTrip) {
        writableDatabase.update(TABLE_MOBILITY_TRIPS, ContentValues().apply {
            put("last_seen_ms", trip.lastSeenMs); put("has_moving", if (trip.hasMoving) 1 else 0)
            put("last_serving", trip.lastServing); put("same_serving_since_ms", trip.sameServingSinceMs)
            if (trip.staticSinceMs == null) putNull("static_since_ms") else put("static_since_ms", trip.staticSinceMs)
        }, "trip_id=? AND state='OPEN'", arrayOf(trip.id))
    }

    override fun addTripCell(tripId: String, identity: String) {
        writableDatabase.insertWithOnConflict(TABLE_MOBILITY_TRIP_CELLS, null, ContentValues().apply {
            put("trip_id", tripId); put("cell_identity", identity)
        }, SQLiteDatabase.CONFLICT_IGNORE)
    }

    override fun addTripEdge(tripId: String, edge: MobilityEdge) {
        writableDatabase.insertWithOnConflict(TABLE_MOBILITY_TRIP_EDGES, null, ContentValues().apply {
            put("trip_id", tripId); put("from_identity", edge.from); put("to_identity", edge.to)
        }, SQLiteDatabase.CONFLICT_IGNORE)
    }

    override fun tripCells(tripId: String): Set<String> = buildSet {
        readableDatabase.rawQuery(
            "SELECT cell_identity FROM $TABLE_MOBILITY_TRIP_CELLS WHERE trip_id=?", arrayOf(tripId)
        ).use { c -> while (c.moveToNext()) add(c.getString(0)) }
    }

    override fun tripEdges(tripId: String): Set<MobilityEdge> = buildSet {
        readableDatabase.rawQuery(
            "SELECT from_identity,to_identity FROM $TABLE_MOBILITY_TRIP_EDGES WHERE trip_id=?", arrayOf(tripId)
        ).use { c -> while (c.moveToNext()) add(MobilityEdge(c.getString(0), c.getString(1))) }
    }

    override fun priorTripCounts(edges: Set<MobilityEdge>): Map<MobilityEdge, Int> = buildMap {
        edges.forEach { edge ->
            val count = readableDatabase.rawQuery(
                "SELECT trip_count FROM $TABLE_CELL_TRANSITIONS WHERE from_identity=? AND to_identity=?",
                arrayOf(edge.from, edge.to)
            ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
            put(edge, count)
        }
    }

    override fun historicalEdgeCounts(identity: String): Map<MobilityEdge, Int> = buildMap {
        readableDatabase.rawQuery(
            "SELECT from_identity,to_identity,trip_count FROM $TABLE_CELL_TRANSITIONS " +
                "WHERE (from_identity=? OR to_identity=?) AND trip_count>0",
            arrayOf(identity, identity)
        ).use { c -> while (c.moveToNext()) put(MobilityEdge(c.getString(0), c.getString(1)), c.getInt(2)) }
    }

    override fun commitMobilityTrip(tripId: String, reason: MobilityTripCloseReason, closedAtMs: Long) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val isOpen = db.rawQuery(
                "SELECT 1 FROM $TABLE_MOBILITY_TRIPS WHERE trip_id=? AND state='OPEN'", arrayOf(tripId)
            ).use { it.moveToFirst() }
            if (!isOpen) { db.setTransactionSuccessful(); return }
            tripEdges(tripId).forEach { edge ->
                // 3.0 (UI2) — Ver SchemaV25: crea la ruta si no existe y solo toca campos de movilidad;
                // el último evaluado, el motivo y los fallos no cambian.
                db.execSQL(SchemaV25.TRIP_INSERT_IF_ABSENT, arrayOf<Any>(edge.from, edge.to, closedAtMs))
                db.execSQL(SchemaV25.TRIP_UPDATE, arrayOf<Any>(tripId, closedAtMs, closedAtMs, edge.from, edge.to, tripId))
            }
            closeTripRow(db, tripId, reason, closedAtMs)
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    override fun discardMobilityTrip(tripId: String, reason: MobilityTripCloseReason, closedAtMs: Long) {
        closeTripRow(writableDatabase, tripId, reason, closedAtMs)
    }

    private fun closeTripRow(db: SQLiteDatabase, tripId: String, reason: MobilityTripCloseReason, closedAtMs: Long) {
        db.update(TABLE_MOBILITY_TRIPS, ContentValues().apply {
            put("state", "CLOSED"); put("close_reason", reason.name); put("closed_at_ms", closedAtMs)
        }, "trip_id=? AND state='OPEN'", arrayOf(tripId))
    }

    override fun pruneMobilityTripDetails(beforeMs: Long) {
        writableDatabase.delete(
            TABLE_MOBILITY_TRIPS, "state='CLOSED' AND closed_at_ms IS NOT NULL AND closed_at_ms<?",
            arrayOf(beforeMs.toString())
        )
    }

    /** Stable-Site evidence. Full identities and local RF fingerprints are persisted separately. */
    fun recordStableSiteContext(
        eventKey: String,
        siteKey: String,
        serving: CellData,
        neighbours: List<CellData>,
        motion: MotionEvidence,
        wallMs: Long = System.currentTimeMillis()
    ) {
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date(wallMs))
        val observations = buildList { add(serving.identityKey to "SERVING"); neighbours.forEach { if (it.cellId != "N/A") add(it.identityKey to "NEIGHBOUR") } }.distinct()
        val rfNeighbours = neighbours.mapNotNull(StableSiteNeighbourEvidence::rfFingerprint)
            .distinctBy { it.value }
        val db = writableDatabase
        db.beginTransaction()
        try {
            observations.forEach { (identity, role) ->
                val inserted = db.insertWithOnConflict(TABLE_SITE_EVENTS, null, ContentValues().apply {
                    put("event_key", eventKey); put("site_key", siteKey); put("cell_identity", identity); put("role", role); put("seen_ms", wallMs)
                }, SQLiteDatabase.CONFLICT_IGNORE) != -1L
                if (inserted) {
                    val updated = db.update(TABLE_SITE_CELLS, ContentValues().apply { put("last_seen_ms", wallMs) }, "site_key=? AND cell_identity=? AND role=?", arrayOf(siteKey, identity, role))
                    if (updated == 0) db.insertOrThrow(TABLE_SITE_CELLS, null, ContentValues().apply {
                        put("site_key", siteKey); put("cell_identity", identity); put("role", role); put("first_seen_ms", wallMs); put("last_seen_ms", wallMs); put("observations", 0)
                    })
                    db.execSQL("UPDATE $TABLE_SITE_CELLS SET observations=observations+1,last_seen_ms=MAX(last_seen_ms,?) WHERE site_key=? AND cell_identity=? AND role=?", arrayOf<Any>(wallMs, siteKey, identity, role))
                    db.insertWithOnConflict(TABLE_SITE_DAYS, null, ContentValues().apply { put("site_key", siteKey); put("cell_identity", identity); put("role", role); put("day", day) }, SQLiteDatabase.CONFLICT_IGNORE)
                }
            }
            rfNeighbours.forEach { rf ->
                val eventIdentity = "RF:${rf.value}"
                val inserted = db.insertWithOnConflict(TABLE_SITE_EVENTS, null, ContentValues().apply {
                    put("event_key", eventKey); put("site_key", siteKey); put("cell_identity", eventIdentity); put("role", "RF_NEIGHBOUR"); put("seen_ms", wallMs)
                }, SQLiteDatabase.CONFLICT_IGNORE) != -1L
                if (inserted) {
                    val source = neighbours.first { StableSiteNeighbourEvidence.rfFingerprint(it)?.value == rf.value }
                    val updated = db.update(TABLE_SITE_RF_NEIGHBOURS, ContentValues().apply { put("last_seen_ms", wallMs) }, "site_key=? AND fingerprint=?", arrayOf(siteKey, rf.value))
                    if (updated == 0) db.insertOrThrow(TABLE_SITE_RF_NEIGHBOURS, null, ContentValues().apply {
                        put("site_key", siteKey); put("fingerprint", rf.value); put("radio", rf.radio.name); put("arfcn", rf.arfcn); put("pci", rf.pci)
                        put("mcc", source.mcc.takeUnless { it == "N/A" }); put("mnc", source.mnc.takeUnless { it == "N/A" }); put("tac", source.tac.takeUnless { it == "N/A" })
                        put("first_seen_ms", wallMs); put("last_seen_ms", wallMs); put("observations", 0)
                    })
                    db.execSQL("UPDATE $TABLE_SITE_RF_NEIGHBOURS SET observations=observations+1,last_seen_ms=MAX(last_seen_ms,?) WHERE site_key=? AND fingerprint=?", arrayOf<Any>(wallMs, siteKey, rf.value))
                    db.insertWithOnConflict(TABLE_SITE_RF_NEIGHBOUR_DAYS, null, ContentValues().apply { put("site_key", siteKey); put("fingerprint", rf.value); put("day", day) }, SQLiteDatabase.CONFLICT_IGNORE)
                }
            }
            if (motion.state != MotionState.UNKNOWN) db.insertWithOnConflict(TABLE_SITE_MOTION_DAYS, null, ContentValues().apply {
                put("site_key", siteKey); put("day", day); put("state", motion.state.name)
                motion.accuracyM?.let { put("accuracy_band_m", (it / 10).toInt() * 10) }
                put("duration_s", motion.durationSeconds)
                motion.displacementM?.let { put("displacement_band_m", (it / 10).toInt() * 10) }
            }, SQLiteDatabase.CONFLICT_REPLACE)
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    /** Read-only candidate evaluation. Safe to call for every overlapping grid. */
    fun evaluateStableSiteCandidate(siteKey: String?, current: CellData, previousIdentity: String?, motion: MotionEvidence): StableSiteDecision {
        if (siteKey == null) return StableSiteDecision(reason = "NO_RELIABLE_LOCATION")
        val db = readableDatabase
        fun scalar(sql: String, args: Array<String>): Int = db.rawQuery(sql, args).use { if (it.moveToFirst()) it.getInt(0) else 0 }
        fun roleDays(identity: String, role: String) = scalar("SELECT COUNT(*) FROM $TABLE_SITE_DAYS WHERE site_key=? AND cell_identity=? AND role=?", arrayOf(siteKey, identity, role))
        val servingDays = scalar("SELECT COUNT(DISTINCT day) FROM $TABLE_SITE_DAYS WHERE site_key=? AND role='SERVING'", arrayOf(siteKey))
        val staticDays = scalar("SELECT COUNT(*) FROM $TABLE_SITE_MOTION_DAYS WHERE site_key=? AND state='STATIC_CONFIRMED'", arrayOf(siteKey))
        val neighbourDays = scalar("SELECT COUNT(DISTINCT day) FROM $TABLE_SITE_DAYS WHERE site_key=? AND role='NEIGHBOUR'", arrayOf(siteKey))
        val rfNeighbourDays = scalar("SELECT COUNT(DISTINCT day) FROM $TABLE_SITE_RF_NEIGHBOUR_DAYS WHERE site_key=?", arrayOf(siteKey))
        val servingObs = scalar("SELECT COALESCE(SUM(observations),0) FROM $TABLE_SITE_CELLS WHERE site_key=? AND role='SERVING'", arrayOf(siteKey))
        val maturity = StableSiteMaturityPolicy.evaluate(servingDays, staticDays, neighbourDays, rfNeighbourDays, servingObs)
        val state = maturity.state
        val currentServingDays = roleDays(current.identityKey, "SERVING")
        val currentNeighbourDays = roleDays(current.identityKey, "NEIGHBOUR")
        // 3.0 — Sin filtro de limpieza a propósito: «vista alguna vez en el historial» no es
        // aprendizaje, solo distingue una celda nunca vista de una ya conocida en otro sitio.
        val globallyKnown = scalar("SELECT COUNT(*) FROM $TABLE_HISTORY WHERE $COLUMN_CID=? AND $COLUMN_MNC=? AND $COLUMN_TAC=? AND $COLUMN_MCC=? AND $COLUMN_RADIO=? LIMIT 1", arrayOf(current.cellId,current.mnc,current.tac,current.mcc,current.radioTech.name)) > 0
        // After a process/device restart the in-memory previous identity is absent. Recover the
        // most recently observed established serving identity at this site, excluding the current
        // one. This preserves the startup novelty signal without treating a fresh site as mature.
        val inMemoryEstablished = previousIdentity?.takeIf { it != current.identityKey && roleDays(it, "SERVING") >= 3 }
        val effectivePreviousIdentity = inMemoryEstablished ?: db.rawQuery(
            "SELECT cell_identity FROM $TABLE_SITE_DAYS WHERE site_key=? AND role='SERVING' AND cell_identity<>? " +
                "GROUP BY cell_identity HAVING COUNT(*)>=3 ORDER BY MAX(day) DESC LIMIT 1",
            arrayOf(siteKey, current.identityKey)
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
        val previousDays = effectivePreviousIdentity?.let { roleDays(it, "SERVING") } ?: 0
        // 3.2.0 (#55) — ¿Es otro sector de un eNodeB ya establecido en este sitio? Solo se consulta
        // cuando la celda aún no es conocida aquí (lo único que puede disparar). La candidata
        // necesita además historial limpio propio en días anteriores: ver StableSiteSiblings.
        val siblingKnownAtSite = currentServingDays < 3 && run {
            val establishedAtSite = db.rawQuery(
                "SELECT cell_identity FROM $TABLE_SITE_DAYS WHERE site_key=? AND role='SERVING' GROUP BY cell_identity HAVING COUNT(*)>=3",
                arrayOf(siteKey)
            ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }
            if (establishedAtSite.isEmpty()) return@run false
            val today = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date())
            val cleanEarlierDays = scalar(
                "SELECT COUNT(DISTINCT substr($COLUMN_TIMESTAMP,1,10)) FROM $TABLE_HISTORY WHERE $COLUMN_CID=? AND $COLUMN_MNC=? AND $COLUMN_TAC=? AND $COLUMN_MCC=? AND $COLUMN_RADIO=? " +
                    "AND ${StoredReasons.cleanSql(COLUMN_FAILED_H)} AND substr($COLUMN_TIMESTAMP,1,10) < ?",
                arrayOf(current.cellId, current.mnc, current.tac, current.mcc, current.radioTech.name, today)
            )
            com.alexisgordr.icdetector.core.StableSiteSiblings.siblingKnownAtSite(current.identityKey, establishedAtSite, cleanEarlierDays)
        }
        val evidence = StableSiteEvidence(siteKey, state, servingDays, staticDays, maxOf(neighbourDays, rfNeighbourDays), currentServingDays, currentNeighbourDays, globallyKnown, previousDays, motion, servingObs, effectivePreviousIdentity, neighbourDays, rfNeighbourDays, maturity.capability, maturity.reason,
            siblingKnownAtSite = siblingKnownAtSite)
        // v2.9.0 initially measures wouldTrigger in shadow mode. Activation is deliberately
        // deferred until field telemetry demonstrates an acceptable false-positive rate.
        return StableSiteEvaluator.evaluate(evidence)
    }

    /** Tracks one logical serving episode independently of GPS/motion availability. */
    fun observeStableSiteEpisode(currentIdentity: String, previousIdentity: String?, now: Long = System.currentTimeMillis()): String? =
        observeStableSiteEpisodeStart(currentIdentity, previousIdentity, now).episodeId

    /**
     * 3.0 — Same as [observeStableSiteEpisode], and says whether THIS call opened the episode. At
     * most one episode is open at a time: opening one closes every other.
     */
    fun observeStableSiteEpisodeStart(currentIdentity: String, previousIdentity: String?, now: Long = System.currentTimeMillis()): StableSiteEpisodeObservation {
        val db = writableDatabase
        db.rawQuery("SELECT episode_id FROM $TABLE_SITE_SHADOW_TRIGGERS WHERE candidate_identity=? AND closed_ms IS NULL LIMIT 1", arrayOf(currentIdentity)).use {
            if (it.moveToFirst()) {
                val id=it.getString(0); db.update(TABLE_SITE_SHADOW_TRIGGERS,ContentValues().apply{put("last_seen_ms",now)},"episode_id=?",arrayOf(id))
                return StableSiteEpisodeObservation(id, created = false)
            }
        }
        db.update(TABLE_SITE_SHADOW_TRIGGERS,ContentValues().apply{put("closed_ms",now);put("last_seen_ms",now)},"closed_ms IS NULL",null)
        if (previousIdentity == null || previousIdentity == currentIdentity) return StableSiteEpisodeObservation(null, created = false)
        val id=java.util.UUID.randomUUID().toString()
        db.insertOrThrow(TABLE_SITE_SHADOW_TRIGGERS,null,ContentValues().apply {
            put("episode_id",id);put("previous_identity",previousIdentity);put("candidate_identity",currentIdentity)
            put("first_seen_ms",now);put("last_seen_ms",now);put("shadow_recorded",0);put("corroborated",0)
        })
        return StableSiteEpisodeObservation(id, created = true)
    }

    /** Applies persistence/hold side effects once, after the service selects one candidate. */
    fun applyStableSiteDecision(
        candidate: StableSiteDecision,
        current: CellData,
        candidateSiteKeys: List<String> = listOfNotNull(candidate.siteKey),
        enforcementEnabled: Boolean = STABLE_SITE_ENFORCEMENT_ENABLED
    ): StableSiteDecision {
        val siteKey = candidate.siteKey ?: return candidate
        var decision = candidate
        val currentServingDays = candidate.evidence?.currentServingDays ?: 0
        val currentNeighbourDays = candidate.evidence?.currentNeighbourDays ?: 0
        var episodeId = openStableSiteEpisodeId(current.identityKey)
        if (episodeId == null && decision.wouldTrigger) {
            episodeId = observeStableSiteEpisode(current.identityKey, candidate.evidence?.previousIdentity)
        }
        episodeId?.let {
            updateStableSiteEpisode(it, decision, current.identityKey)
            // 3.0 — Episodio de esta evaluación, para el aviso silencioso (StableSiteNotices).
            decision = decision.copy(episodeId = it)
        }
        val existingHold = findActiveStableSiteHold(current.identityKey, candidateSiteKeys)
        val corroborated = currentServingDays >= 3 || currentNeighbourDays >= 2
        if (corroborated && existingHold != null) releaseStableSiteHold(existingHold)
        // Shadow releases/ignores holds produced by development builds; no learning is frozen.
        if (!enforcementEnabled && existingHold != null) releaseStableSiteHold(existingHold)
        val mature = decision.featureState == StableSiteFeatureState.ACTIVE
        if ((enforcementEnabled && decision.wouldTrigger && mature) || (enforcementEnabled && existingHold != null && !corroborated)) {
            val holdEpisode = episodeId ?: existingHold ?: return decision
            activateStableSiteHold(holdEpisode, siteKey, current.identityKey)
            decision = decision.copy(enforced = true, wouldTrigger = true, reason = "STABLE_SITE_NOVELTY_HOLD")
        }
        return decision
    }

    private fun openStableSiteEpisodeId(identity:String) = readableDatabase.rawQuery("SELECT episode_id FROM $TABLE_SITE_SHADOW_TRIGGERS WHERE candidate_identity=? AND closed_ms IS NULL LIMIT 1",arrayOf(identity)).use{if(it.moveToFirst())it.getString(0) else null}
    private fun updateStableSiteEpisode(id:String, decision:StableSiteDecision, identity:String) {
        val e=decision.evidence
        val now=System.currentTimeMillis()
        writableDatabase.update(TABLE_SITE_SHADOW_TRIGGERS,ContentValues().apply{
            put("site_key",decision.siteKey)
            put("last_seen_ms",now)
            put("evaluated_ms",now)
            if(decision.wouldTrigger) put("shadow_recorded",1)
            put("reason",decision.reason)
            put("motion_state",e?.motion?.state?.name);put("feature_state",decision.featureState.name)
            put("globally_known",if(e?.currentSeenGlobally==true)1 else 0);put("known_at_site",if((e?.currentServingDays?:0)>=3)1 else 0)
            put("seen_as_neighbour",if((e?.currentNeighbourDays?:0)>0)1 else 0);put("serving_days",e?.currentServingDays?:0);put("neighbour_days",e?.currentNeighbourDays?:0)
            put("corroborated",if((e?.currentServingDays?:0)>=3||(e?.currentNeighbourDays?:0)>=2)1 else 0)
        },"episode_id=? AND candidate_identity=?",arrayOf(id,identity))
    }
    private fun findActiveStableSiteHold(identity:String, candidateSites:List<String>):String? {
        val placeholders=candidateSites.joinToString(","){"?"}
        val where=if(candidateSites.isEmpty())"cell_identity=? AND active=1" else "cell_identity=? AND active=1 AND (site_key IN ($placeholders) OR episode_id IN (SELECT episode_id FROM $TABLE_SITE_SHADOW_TRIGGERS WHERE candidate_identity=? AND closed_ms IS NULL))"
        val args=if(candidateSites.isEmpty()) arrayOf(identity) else (listOf(identity)+candidateSites+identity).toTypedArray()
        return readableDatabase.rawQuery("SELECT episode_id FROM $TABLE_SITE_HOLDS WHERE $where LIMIT 1",args).use{if(it.moveToFirst())it.getString(0) else null}
    }
    private fun activateStableSiteHold(episodeId:String, site: String, identity: String) {
        val now=System.currentTimeMillis(); val db=writableDatabase
        if (db.update(TABLE_SITE_HOLDS, ContentValues().apply { put("site_key",site);put("last_seen_ms",now);put("active",1) }, "episode_id=?", arrayOf(episodeId))==0)
            db.insert(TABLE_SITE_HOLDS,null,ContentValues().apply{put("episode_id",episodeId);put("site_key",site);put("cell_identity",identity);put("first_seen_ms",now);put("last_seen_ms",now);put("active",1)})
    }
    private fun releaseStableSiteHold(episodeId:String) { writableDatabase.update(TABLE_SITE_HOLDS,ContentValues().apply{put("active",0)},"episode_id=?",arrayOf(episodeId)) }

    fun resetStableSiteLearning() { val db=writableDatabase; db.beginTransaction(); try { listOf(TABLE_SITE_EVENTS,TABLE_SITE_DAYS,TABLE_SITE_CELLS,TABLE_SITE_RF_NEIGHBOURS,TABLE_SITE_RF_NEIGHBOUR_DAYS,TABLE_SITE_MOTION_DAYS,TABLE_SITE_HOLDS,TABLE_SITE_SHADOW_TRIGGERS).forEach { db.delete(it,null,null) }; db.setTransactionSuccessful() } finally { db.endTransaction() } }

    /** Privacy-reduced field export: hashed sites, aggregate cells, motion bands and episodes. */
    fun getStableSiteExportFiles(): LinkedHashMap<String,String> {
        // 3.0 — Escapado y protección de texto compartidos (ver CsvText): comillas solo cuando hacen falta, como antes.
        fun csv(v:Any?):String = com.alexisgordr.icdetector.utils.CsvText.field(v)
        fun query(name:String, header:String, sql:String):Pair<String,String> = name to buildString {
            appendLine(header)
            readableDatabase.rawQuery(sql,null).use { c -> while(c.moveToNext()) appendLine((0 until c.columnCount).joinToString(","){csv(if(c.isNull(it)) null else c.getString(it))}) }
        }
        val files=linkedMapOf<String,String>()
        val siteStats="SELECT s.site_key AS site_key,SUM(CASE WHEN s.role='SERVING' THEN s.observations ELSE 0 END) AS serving_observations,"+
                "(SELECT COUNT(DISTINCT d.day) FROM $TABLE_SITE_DAYS d WHERE d.site_key=s.site_key AND d.role='SERVING') AS serving_days,"+
                "(SELECT COUNT(DISTINCT m.day) FROM $TABLE_SITE_MOTION_DAYS m WHERE m.site_key=s.site_key AND m.state='STATIC_CONFIRMED') AS static_days,"+
                "(SELECT COUNT(DISTINCT d.day) FROM $TABLE_SITE_DAYS d WHERE d.site_key=s.site_key AND d.role='NEIGHBOUR') AS full_neighbour_days,"+
                "(SELECT COALESCE(SUM(c.observations),0) FROM $TABLE_SITE_CELLS c WHERE c.site_key=s.site_key AND c.role='NEIGHBOUR') AS full_neighbour_observations,"+
                "(SELECT COUNT(DISTINCT r.day) FROM $TABLE_SITE_RF_NEIGHBOUR_DAYS r WHERE r.site_key=s.site_key) AS rf_neighbour_days,"+
                "(SELECT COALESCE(SUM(r.observations),0) FROM $TABLE_SITE_RF_NEIGHBOURS r WHERE r.site_key=s.site_key) AS rf_neighbour_observations,"+
                "MIN(s.first_seen_ms) AS first_seen,MAX(s.last_seen_ms) AS last_seen FROM $TABLE_SITE_CELLS s GROUP BY s.site_key"
        // v2.10.1 — Una sola fuente de verdad: la madurez que sale en el export la decide la misma
        // StableSiteMaturityPolicy que usa la app en tiempo real. Antes había una copia de la regla
        // en SQL; si una cambiaba y la otra no, el export habría descrito decisiones que la app no toma.
        files["sites.csv"] = buildString {
            appendLine("site_key,feature_state,neighbour_capability,maturity_reason,serving_observations,serving_distinct_days,static_distinct_days,full_neighbour_observations,full_neighbour_distinct_days,rf_neighbour_observations,rf_neighbour_distinct_days,first_seen_ms,last_seen_ms")
            readableDatabase.rawQuery("SELECT site_key,serving_observations,serving_days,static_days,full_neighbour_observations,full_neighbour_days,rf_neighbour_observations,rf_neighbour_days,first_seen,last_seen FROM ($siteStats)",null).use { c ->
                while (c.moveToNext()) {
                    val maturity = StableSiteMaturityPolicy.evaluate(
                        servingDays = c.getInt(2), staticDays = c.getInt(3),
                        fullNeighbourDays = c.getInt(5), rfNeighbourDays = c.getInt(7),
                        servingObservations = c.getInt(1)
                    )
                    appendLine(listOf(
                        c.getString(0), maturity.state.name, maturity.capability.name, maturity.reason,
                        c.getLong(1), c.getInt(2), c.getInt(3), c.getLong(4), c.getInt(5), c.getLong(6), c.getInt(7),
                        if (c.isNull(8)) null else c.getLong(8), if (c.isNull(9)) null else c.getLong(9)
                    ).joinToString(",") { csv(it) })
                }
            }
        }
        files += query("site_cells.csv","site_key,cell_identity,serving_observations,serving_distinct_days,neighbour_observations,neighbour_distinct_days,first_serving_ms,last_serving_ms,first_neighbour_ms,last_neighbour_ms",
            "SELECT s.site_key,s.cell_identity,SUM(CASE WHEN s.role='SERVING' THEN s.observations ELSE 0 END),"+
                "(SELECT COUNT(*) FROM $TABLE_SITE_DAYS d WHERE d.site_key=s.site_key AND d.cell_identity=s.cell_identity AND d.role='SERVING'),"+
                "SUM(CASE WHEN s.role='NEIGHBOUR' THEN s.observations ELSE 0 END),(SELECT COUNT(*) FROM $TABLE_SITE_DAYS d WHERE d.site_key=s.site_key AND d.cell_identity=s.cell_identity AND d.role='NEIGHBOUR'),"+
                "MIN(CASE WHEN s.role='SERVING' THEN s.first_seen_ms END),MAX(CASE WHEN s.role='SERVING' THEN s.last_seen_ms END),MIN(CASE WHEN s.role='NEIGHBOUR' THEN s.first_seen_ms END),MAX(CASE WHEN s.role='NEIGHBOUR' THEN s.last_seen_ms END) FROM $TABLE_SITE_CELLS s GROUP BY s.site_key,s.cell_identity")
        files += query("site_rf_neighbours.csv","site_key,rf_fingerprint,evidence_type,radio,arfcn,pci,mcc_metadata,mnc_metadata,tac_metadata,observations,distinct_days,first_seen_ms,last_seen_ms",
            "SELECT r.site_key,r.fingerprint,'RF_CONTEXT',r.radio,r.arfcn,r.pci,r.mcc,r.mnc,r.tac,r.observations,(SELECT COUNT(*) FROM $TABLE_SITE_RF_NEIGHBOUR_DAYS d WHERE d.site_key=r.site_key AND d.fingerprint=r.fingerprint),r.first_seen_ms,r.last_seen_ms FROM $TABLE_SITE_RF_NEIGHBOURS r ORDER BY r.site_key,r.fingerprint")
        files += query("motion.csv","site_key,day,state,accuracy_band_m,duration_s,displacement_band_m","SELECT site_key,day,state,accuracy_band_m,duration_s,displacement_band_m FROM $TABLE_SITE_MOTION_DAYS ORDER BY day,site_key")
        files += query("shadow_episodes.csv","episode_id,site_key,previous_identity,candidate_identity,first_seen_ms,last_seen_ms,duration_ms,evaluated_ms,closed_ms,shadow_recorded,reason,motion_state,feature_state,globally_known,known_at_site,seen_as_neighbour,serving_days,neighbour_days,corroborated",
            "SELECT episode_id,site_key,previous_identity,candidate_identity,first_seen_ms,last_seen_ms,(last_seen_ms-first_seen_ms),evaluated_ms,closed_ms,shadow_recorded,reason,motion_state,feature_state,globally_known,known_at_site,seen_as_neighbour,serving_days,neighbour_days,corroborated FROM $TABLE_SITE_SHADOW_TRIGGERS ORDER BY first_seen_ms")
        return files
    }

    private fun createForensicTables(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS $TABLE_FORENSIC_CASES (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, case_code TEXT NOT NULL, " +
                "created_at TEXT NOT NULL, updated_at TEXT NOT NULL, closed_at TEXT, " +
                "state TEXT NOT NULL, cell_identity TEXT NOT NULL, highest_phase INTEGER NOT NULL, " +
                "confirmed INTEGER NOT NULL DEFAULT 0)"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS $TABLE_FORENSIC_SAMPLES (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, case_id INTEGER NOT NULL, " +
                "wall_time_ms INTEGER NOT NULL, elapsed_time_ms INTEGER NOT NULL, event TEXT NOT NULL, " +
                "payload_json TEXT NOT NULL, FOREIGN KEY(case_id) REFERENCES $TABLE_FORENSIC_CASES(id) ON DELETE CASCADE)"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_forensic_samples_case ON $TABLE_FORENSIC_SAMPLES (case_id, id)")
    }

    override fun createForensicCase(cell: CellData, origin: ForensicCaseOrigin): Long {
        val db = writableDatabase
        val nowMs = System.currentTimeMillis()
        val now = ObservationTime.localText(nowMs)
        val provisional = ContentValues().apply {
            put("case_code", "PENDING")
            put("created_at", now); put("updated_at", now)
            put(SchemaV20.CASE_CREATED_AT_MS, nowMs); put(SchemaV20.UPDATED_AT_MS, nowMs)
            put("state", ForensicCaseState.CAPTURING.name); put("cell_identity", cell.identityKey)
            put("highest_phase", cell.temporalProgress.phase); put("confirmed", 0)
        }
        // 3.0 — Insert provisional y case_code definitivo en UNA transacción: si el update falla o no
        // toca exactamente una fila, se revierte todo y no queda un caso "PENDING" huérfano. El ID
        // solo se devuelve tras confirmar. El error se propaga al manejo existente del grabador
        // (antes un fallo del update dejaba el caso a medias). Si un llamador ya tuviera una
        // transacción abierta, esta se anida en ella (SQLiteDatabase lo admite).
        db.beginTransaction()
        try {
            val id = db.insertOrThrow(TABLE_FORENSIC_CASES, null, provisional)
            val date = now.take(10)
            val updated = db.update(TABLE_FORENSIC_CASES, ContentValues().apply {
                val prefix = if (origin == ForensicCaseOrigin.TRUST_CONTRADICTION) "ICD-OBS" else "ICD"
                put("case_code", "$prefix-$date-${id.toString().padStart(4, '0')}")
            }, "id=?", arrayOf(id.toString()))
            check(updated == 1) { "case_code de un caso forense nuevo: $updated filas actualizadas" }
            db.setTransactionSuccessful()
            return id
        } finally {
            db.endTransaction()
        }
    }

    /**
     * v2.8.0 — Devuelve el rowId, o -1 si la escritura falló. `insert()` captura el disco lleno,
     * el bloqueo y la violación de clave ajena y devuelve -1 sin lanzar: descartar ese valor era
     * perder el único aviso de que la captura forense no está guardando nada.
     */
    override fun insertForensicSample(caseId: Long, wall: Long, elapsed: Long, event: String, json: String): Long {
        return try {
            writableDatabase.insert(TABLE_FORENSIC_SAMPLES, null, ContentValues().apply {
                put("case_id", caseId); put("wall_time_ms", wall); put("elapsed_time_ms", elapsed)
                put("event", event); put("payload_json", json)
            })
        } catch (_: Exception) {
            -1L
        }
    }

    /**
     * v2.8.0 — ¿Hay ya un caso forense de esta identidad creado a partir de [sinceWallMs]?
     *
     * Deduplicación persistente de las capturas abiertas al arrancar con la celda ya contradicha.
     * 3.0 (#23) — Compara sobre el instante de creación. Los casos anteriores a 3.0 no lo tienen y
     * siguen comparándose sobre el texto local `created_at`, como antes.
     *
     * Cuenta cualquier origen a propósito, pero exige al menos una muestra real. Un caso cuya
     * creación tuvo éxito justo antes de quedarse el disco sin espacio no constituye evidencia y
     * no puede bloquear una nueva captura durante 24 horas.
     */
    override fun hasRecentForensicCaseFor(identity: String, sinceWallMs: Long): Boolean {
        return try {
            // 3.2.1 — Un caso abierto solo por una señal en pruebas no cuenta (ForensicDedupSql).
            readableDatabase.rawQuery(
                ForensicDedupSql.recentCase(ObservationTime.sinceClause("c.${SchemaV20.CASE_CREATED_AT_MS}", "c.created_at")),
                arrayOf(identity, *since(sinceWallMs))
            ).use { it.moveToFirst() }
        } catch (_: Exception) {
            // Ante la duda, no bloquear la captura: perder una muestra es peor que duplicar un caso.
            false
        }
    }

    override fun updateForensicCaseProgress(caseId: Long, cell: CellData) {
        val nowMs = System.currentTimeMillis()
        writableDatabase.execSQL(
            "UPDATE $TABLE_FORENSIC_CASES SET updated_at=?, ${SchemaV20.UPDATED_AT_MS}=?, " +
                "highest_phase=MAX(highest_phase, ?), confirmed=MAX(confirmed, ?) WHERE id=?",
            // Tipo explícito: mezcla texto y números, y sin él Kotlin infiere un tipo intersección.
            arrayOf<Any>(ObservationTime.localText(nowMs), nowMs, cell.temporalProgress.phase,
                if (cell.temporalProgress.confirmed) 1 else 0, caseId)
        )
    }

    override fun setForensicCaseState(caseId: Long, state: ForensicCaseState) {
        writableDatabase.update(TABLE_FORENSIC_CASES, ContentValues().apply { put("state", state.name) }, "id=?", arrayOf(caseId.toString()))
    }

    override fun finishForensicCase(caseId: Long, state: ForensicCaseState) {
        val nowMs = System.currentTimeMillis()
        val now = ObservationTime.localText(nowMs)
        writableDatabase.update(TABLE_FORENSIC_CASES, ContentValues().apply {
            put("state", state.name); put("updated_at", now); put("closed_at", now)
            put(SchemaV20.UPDATED_AT_MS, nowMs)
        }, "id=?", arrayOf(caseId.toString()))
    }

    override fun promoteForensicCase(caseId: Long) {
        writableDatabase.execSQL(
            "UPDATE $TABLE_FORENSIC_CASES SET case_code=REPLACE(case_code, 'ICD-OBS-', 'ICD-') WHERE id=?",
            arrayOf(caseId)
        )
    }

    fun interruptOpenForensicCases() {
        val nowMs = System.currentTimeMillis()
        val now = ObservationTime.localText(nowMs)
        writableDatabase.update(TABLE_FORENSIC_CASES, ContentValues().apply {
            put("state", ForensicCaseState.INTERRUPTED.name); put("updated_at", now); put("closed_at", now)
            put(SchemaV20.UPDATED_AT_MS, nowMs)
        }, "state IN (?,?)", arrayOf(ForensicCaseState.CAPTURING.name, ForensicCaseState.POST_CAPTURE.name))
    }

    fun getForensicCases(): List<ForensicCase> {
        val out = mutableListOf<ForensicCase>()
        readableDatabase.rawQuery(
            "SELECT c.*, (SELECT COUNT(*) FROM $TABLE_FORENSIC_SAMPLES s WHERE s.case_id=c.id) sample_count " +
                "FROM $TABLE_FORENSIC_CASES c ORDER BY c.id DESC", null
        ).use { c -> while (c.moveToNext()) {
            fun s(n: String) = c.getString(c.getColumnIndexOrThrow(n))
            val closed = c.getColumnIndexOrThrow("closed_at")
            out += ForensicCase(
                c.getLong(c.getColumnIndexOrThrow("id")), s("case_code"), s("created_at"), s("updated_at"),
                if (c.isNull(closed)) null else c.getString(closed),
                runCatching { ForensicCaseState.valueOf(s("state")) }.getOrDefault(ForensicCaseState.INTERRUPTED),
                if (s("case_code").startsWith("ICD-OBS-")) ForensicCaseOrigin.TRUST_CONTRADICTION else ForensicCaseOrigin.ALARM,
                s("cell_identity"), c.getInt(c.getColumnIndexOrThrow("highest_phase")),
                c.getInt(c.getColumnIndexOrThrow("confirmed")) != 0,
                c.getInt(c.getColumnIndexOrThrow("sample_count"))
            )
        } }
        return out
    }

    /** Deletes one closed forensic package and all of its samples atomically. */
    fun deleteForensicCase(caseId: Long): Boolean {
        val db = writableDatabase
        db.beginTransaction()
        return try {
            db.delete(TABLE_FORENSIC_SAMPLES, "case_id=?", arrayOf(caseId.toString()))
            val deleted = db.delete(TABLE_FORENSIC_CASES, "id=? AND state NOT IN (?,?)", arrayOf(
                caseId.toString(), ForensicCaseState.CAPTURING.name, ForensicCaseState.POST_CAPTURE.name
            )) > 0
            if (deleted) db.setTransactionSuccessful()
            deleted
        } finally {
            db.endTransaction()
        }
    }

    fun getForensicSamples(caseId: Long): List<ForensicSample> {
        val out = mutableListOf<ForensicSample>()
        readableDatabase.rawQuery("SELECT * FROM $TABLE_FORENSIC_SAMPLES WHERE case_id=? ORDER BY id", arrayOf(caseId.toString())).use { c ->
            while (c.moveToNext()) out += ForensicSample(
                c.getLong(c.getColumnIndexOrThrow("id")), caseId,
                c.getLong(c.getColumnIndexOrThrow("wall_time_ms")), c.getLong(c.getColumnIndexOrThrow("elapsed_time_ms")),
                c.getString(c.getColumnIndexOrThrow("event")), c.getString(c.getColumnIndexOrThrow("payload_json"))
            )
        }
        return out
    }

    private fun createIncidentTable(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS $TABLE_INCIDENTS (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, started_at TEXT NOT NULL, " +
                "updated_at TEXT NOT NULL, ended_at TEXT, identity TEXT NOT NULL, " +
                "cid TEXT NOT NULL, radio TEXT NOT NULL, state TEXT NOT NULL, " +
                "highest_phase INTEGER NOT NULL, required_phases INTEGER NOT NULL, " +
                "score INTEGER NOT NULL, anomaly_confidence REAL NOT NULL, " +
                "reason TEXT NOT NULL, heuristic_snapshot TEXT NOT NULL)"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_incident_identity_state ON $TABLE_INCIDENTS (identity, state)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_incident_updated ON $TABLE_INCIDENTS (updated_at)")
    }

    /**
     * Abre o actualiza la caja negra del episodio actual. Una fase 1/3 ya se conserva; 3/3 cambia
     * el estado a CONFIRMED. No crea registros para observaciones sub-umbral.
     */
    fun recordIncidentPhase(cell: CellData) {
        val progress = cell.temporalProgress
        if (!progress.active) return
        val db = writableDatabase
        val nowMs = System.currentTimeMillis()
        val now = ObservationTime.localText(nowMs)
        val openId = findOpenIncidentId(db, cell.identityKey)
        val state = if (progress.confirmed) IncidentState.CONFIRMED else IncidentState.OBSERVING
        val values = ContentValues().apply {
            put("updated_at", now)
            put(SchemaV20.UPDATED_AT_MS, nowMs)
            put("state", state.name)
            put("highest_phase", progress.phase)
            put("required_phases", progress.required)
            put("score", cell.securityScore)
            put("anomaly_confidence", cell.anomalyConfidence)
            put("reason", cell.suspiciousReason.orEmpty())
            put("heuristic_snapshot", cell.heuristicReport.snapshot())
        }
        if (openId == null) {
            values.put("started_at", now)
            values.put(SchemaV20.INCIDENT_STARTED_AT_MS, nowMs)
            values.put("identity", cell.identityKey)
            values.put("cid", cell.cellId)
            values.put("radio", cell.radioTech.name)
            db.insert(TABLE_INCIDENTS, null, values)
        } else {
            db.update(TABLE_INCIDENTS, values, "id=?", arrayOf(openId.toString()))
        }
    }

    /** Cierra episodios que dejaron de observarse o fueron interrumpidos por un handover. */
    fun closeOpenIncidents(activeIdentity: String?, interrupted: Boolean = false) {
        val db = writableDatabase
        val nowMs = System.currentTimeMillis()
        val now = ObservationTime.localText(nowMs)
        val values = ContentValues().apply {
            put("updated_at", now)
            put(SchemaV20.UPDATED_AT_MS, nowMs)
            put("ended_at", now)
            put("state", if (interrupted) IncidentState.INTERRUPTED.name else IncidentState.RECOVERED.name)
        }
        val openStates = "state IN ('${IncidentState.OBSERVING.name}','${IncidentState.CONFIRMED.name}')"
        if (activeIdentity == null) {
            db.update(TABLE_INCIDENTS, values, openStates, null)
        } else {
            db.update(TABLE_INCIDENTS, values, "$openStates AND identity=?", arrayOf(activeIdentity))
        }
    }

    private fun findOpenIncidentId(db: SQLiteDatabase, identity: String): Long? {
        db.rawQuery(
            "SELECT id FROM $TABLE_INCIDENTS WHERE identity=? AND state IN (?,?) ORDER BY id DESC LIMIT 1",
            arrayOf(identity, IncidentState.OBSERVING.name, IncidentState.CONFIRMED.name)
        ).use { cursor -> return if (cursor.moveToFirst()) cursor.getLong(0) else null }
    }

    fun getIncidents(): List<IncidentRecord> {
        val result = mutableListOf<IncidentRecord>()
        readableDatabase.rawQuery("SELECT * FROM $TABLE_INCIDENTS ORDER BY id DESC", null).use { c ->
            while (c.moveToNext()) {
                fun s(name: String) = c.getString(c.getColumnIndexOrThrow(name))
                result += IncidentRecord(
                    id = c.getLong(c.getColumnIndexOrThrow("id")),
                    startedAt = s("started_at"), updatedAt = s("updated_at"),
                    endedAt = c.getColumnIndexOrThrow("ended_at").let { if (c.isNull(it)) null else c.getString(it) },
                    identity = s("identity"), cid = s("cid"),
                    radio = runCatching { RadioTech.valueOf(s("radio")) }.getOrDefault(RadioTech.UNKNOWN),
                    state = runCatching { IncidentState.valueOf(s("state")) }.getOrDefault(IncidentState.INTERRUPTED),
                    highestPhase = c.getInt(c.getColumnIndexOrThrow("highest_phase")),
                    requiredPhases = c.getInt(c.getColumnIndexOrThrow("required_phases")),
                    score = c.getInt(c.getColumnIndexOrThrow("score")),
                    anomalyConfidence = c.getFloat(c.getColumnIndexOrThrow("anomaly_confidence")),
                    reason = s("reason"), heuristicSnapshot = s("heuristic_snapshot")
                )
            }
        }
        return result
    }

    /** Deletes one incident only after it has left the active observing states. */
    fun deleteIncident(incidentId: Long): Boolean = writableDatabase.delete(
        TABLE_INCIDENTS,
        "id=? AND ended_at IS NOT NULL",
        arrayOf(incidentId.toString())
    ) > 0

    /**
     * 3.2.1 (shadow) — Under which TACs this Cell ID, MNC, MCC and radio is in the settled history
     * ([IdentityConsistencySql.TAC_SIGHTINGS]). Read-only; nothing is stored.
     */
    internal fun getTacSightings(
        cellId: String, mnc: String, mcc: String, radio: String
    ): List<com.alexisgordr.icdetector.core.CellTacConsistency.TacSighting> =
        readableDatabase.rawQuery(
            IdentityConsistencySql.TAC_SIGHTINGS, IdentityConsistencySql.tacArgs(cellId, mnc, mcc, radio)
        ).use { c ->
            val out = ArrayList<com.alexisgordr.icdetector.core.CellTacConsistency.TacSighting>()
            while (c.moveToNext()) {
                out += com.alexisgordr.icdetector.core.CellTacConsistency.TacSighting(
                    c.getString(0) ?: "", c.getInt(1), c.getInt(2), c.getString(3), c.getString(4)
                )
            }
            out
        }

    /**
     * 3.2.1 (shadow) — Which bandwidths this full identity has shown on this channel in the settled
     * history ([IdentityConsistencySql.BANDWIDTH_SIGHTINGS]). Read-only; nothing is stored.
     */
    internal fun getBandwidthSightings(
        cellId: String, mnc: String, tac: String, mcc: String, radio: String, arfcn: Int
    ): List<com.alexisgordr.icdetector.core.CellBandwidthConsistency.BandwidthSighting> =
        readableDatabase.rawQuery(
            IdentityConsistencySql.BANDWIDTH_SIGHTINGS,
            IdentityConsistencySql.bandwidthArgs(cellId, mnc, tac, mcc, radio, arfcn)
        ).use { c ->
            val out = ArrayList<com.alexisgordr.icdetector.core.CellBandwidthConsistency.BandwidthSighting>()
            while (c.moveToNext()) {
                out += com.alexisgordr.icdetector.core.CellBandwidthConsistency.BandwidthSighting(
                    c.getInt(0), c.getInt(1), c.getInt(2), c.getString(3), c.getString(4)
                )
            }
            out
        }

    /**
     * Crea los índices de la tabla de histórico. Usa CREATE INDEX IF NOT EXISTS, así que es
     * idempotente y seguro: si un índice ya existe, no hace nada (no lanza error). Cada uno va
     * en su try/catch por máxima robustez. NO es una operación destructiva — un índice es una
     * estructura auxiliar de búsqueda; no modifica, mueve ni borra ninguna fila.
     *
     * - idx_cell_identity: acelera las búsquedas por (cid, mnc, tac, mcc) — H11, baseline,
     *   reputación y fingerprint filtran por esta combinación en cada ciclo.
     * - idx_timestamp: acelera el ordenado/filtrado temporal (historial reciente, podas).
     */
    private fun createIndexes(db: SQLiteDatabase) {
        try {
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS idx_cell_identity ON $TABLE_HISTORY " +
                    "($COLUMN_CID, $COLUMN_MNC, $COLUMN_TAC, $COLUMN_MCC)"
            )
        } catch (_: Exception) {}
        createRadioIdentityIndex(db)
        try {
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_timestamp ON $TABLE_HISTORY ($COLUMN_TIMESTAMP)")
        } catch (_: Exception) {}
    }

    private fun createRadioIdentityIndex(db: SQLiteDatabase) {
        try {
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS idx_cell_identity_radio ON $TABLE_HISTORY " +
                    "($COLUMN_CID, $COLUMN_MNC, $COLUMN_TAC, $COLUMN_MCC, $COLUMN_RADIO)"
            )
        } catch (_: Exception) {}
    }

    fun logConnection(
        /** v2.10.10 — Momento de la observación (antes, el de la escritura). Mismo formato. */
        observedAtMs: Long = System.currentTimeMillis(),
        netType: String,
        cid: String,
        mnc: String,
        tac: String,
        mcc: String,
        dbm: Int,
        score: Int = 100,
        failedHeuristics: String = "",
        lat: Double? = null,
        lon: Double? = null,
        pci: Int? = null,
        arfcn: Int? = null,
        rsrq: Int? = null,
        sinr: Int? = null,
        anomalyConfidence: Float = 0f,
        timingAdvance: Int? = null,
        timingAdvanceUnit: TimingAdvanceUnit = TimingAdvanceUnit.UNKNOWN,
        radio: RadioTech = RadioTech.UNKNOWN,
        // v2.10.4 — Contexto de radio. Todo opcional: una llamada antigua sigue siendo válida.
        connectionState: CellConnectionState = CellConnectionState.UNKNOWN,
        bandwidthKhz: Int? = null,
        bands: String? = null,
        additionalPlmns: String? = null,
        csg: CsgInfo? = null,
        secondaryCarriers: String? = null,
        serviceState: ServiceRegistrationState? = null,
        networkOperator: String? = null,
        simOperator: String? = null,
        networkRoaming: Boolean? = null,
        /** 3.0 (#29) — [com.alexisgordr.icdetector.models.HeuristicReport.notEvaluatedIds]. */
        notEvaluatedHeuristics: String? = null,
        /** 3.0 (#29) — Precisión del fix de [lat]/[lon], en metros. */
        gpsAccuracyM: Float? = null,
        /** 3.0 (#30) — Versión de la app que hizo la observación. */
        appVersion: String? = null,
        /** 3.0 — Modo de ubicación con el que se observó (`CONTINUOUS` / `INTELLIGENT` / `ADAPTIVE`). */
        locationMode: String? = null,
        /** 3.0 (L2) — Identidad de la observación, igual en todas sus filas (esquema 24). */
        observationId: String? = null,
        /** 3.1.0 — Churn de celdas de 15 min (H17, en sombra; esquema 26). Null = no calculado. */
        churn: com.alexisgordr.icdetector.core.ChurnSnapshot? = null,
        /** 3.2.0 (#51) — RF de la lectura asentada (RfSettleGate). Null = no se sabe (llamadas antiguas, tests). */
        rfSettled: Boolean? = null
    ): Long {
        val db = this.writableDatabase
        val values = ContentValues().apply {
            put(COLUMN_TIMESTAMP, ObservationTime.localText(observedAtMs))
            put(COLUMN_OBSERVED_AT_MS, observedAtMs)
            put(COLUMN_NET_TYPE, netType)
            put(COLUMN_CID, cid)
            put(COLUMN_MNC, mnc)
            put(COLUMN_TAC, tac)
            put(COLUMN_MCC, mcc)
            put(COLUMN_DBM, dbm)
            // 3.1.0 — Sin verificación externa: toda fila nueva es PENDING (la columna se conserva).
            put(COLUMN_VERIFIED, VerificationStatus.PENDING.name)
            put(COLUMN_RADIO, radio.name)
            put(COLUMN_SCORE, score)
            put(COLUMN_FAILED_H, failedHeuristics)
            if (lat != null) put(COLUMN_LAT, lat)
            if (lon != null) put(COLUMN_LON, lon)
            if (pci != null) put(COLUMN_PCI, pci)
            if (arfcn != null) put(COLUMN_ARFCN, arfcn)
            if (rsrq != null) put(COLUMN_RSRQ, rsrq)
            if (sinr != null) put(COLUMN_SINR, sinr)
            put(COLUMN_ANOMALY_CONFIDENCE, anomalyConfidence)
            // El TA solo se guarda si el módem lo entregó. Una columna a NULL significa "este
            // teléfono no reportó TA en esta observación", que es justo lo que hay que poder medir.
            if (timingAdvance != null) {
                put(COLUMN_TA, timingAdvance)
                put(COLUMN_TA_UNIT, timingAdvanceUnit.name)
            }
            // api_lat / api_lon no se escriben: desde 3.1.0 no hay verificación externa y las dos
            // columnas quedan vacías en las filas nuevas (se conservan por compatibilidad).
            put(COLUMN_CONN_STATUS, connectionState.name)
            if (bandwidthKhz != null) put(COLUMN_BANDWIDTH_KHZ, bandwidthKhz)
            if (bands != null) put(COLUMN_BANDS, bands)
            if (additionalPlmns != null) put(COLUMN_ADDITIONAL_PLMNS, additionalPlmns)
            if (csg != null) {
                put(COLUMN_CSG_INDICATOR, if (csg.indicator) 1 else 0)
                csg.identity?.let { put(COLUMN_CSG_IDENTITY, it) }
                csg.homeNodebName?.let { put(COLUMN_CSG_NAME, it) }
            }
            if (secondaryCarriers != null) put(COLUMN_SECONDARY_CARRIERS, secondaryCarriers)
            if (serviceState != null) put(COLUMN_SERVICE_STATE, serviceState.name)
            if (networkOperator != null) put(COLUMN_NETWORK_OPERATOR, networkOperator)
            if (simOperator != null) put(COLUMN_SIM_OPERATOR, simOperator)
            if (networkRoaming != null) put(COLUMN_NETWORK_ROAMING, if (networkRoaming) 1 else 0)
            if (notEvaluatedHeuristics != null) put(COLUMN_NOT_EVALUATED, notEvaluatedHeuristics)
            // La precisión solo tiene sentido con una posición: sin lat/lon no se guarda.
            if (gpsAccuracyM != null && lat != null && lon != null) put(COLUMN_GPS_ACCURACY_M, gpsAccuracyM.toDouble())
            if (appVersion != null) put(COLUMN_APP_VERSION, appVersion)
            if (locationMode != null) put(COLUMN_LOCATION_MODE, locationMode)
            if (observationId != null) put(COLUMN_OBSERVATION_ID, observationId)
            if (churn != null) {
                put(COLUMN_CHURN_CELLS, churn.distinctCells15m)
                put(COLUMN_CHURN_CHANGES, churn.changes15m)
                put(COLUMN_CHURN_MOTION, churn.motion.name)
            }
            if (rfSettled != null) put(COLUMN_RF_SETTLED, if (rfSettled) 1 else 0)
        }
        return db.insert(TABLE_HISTORY, null, values)
    }

    /** 3.0 (#23) — "Observada en o después del corte" (o "después", si [strict]). Dos parámetros: [since]. */
    private fun observedSince(strict: Boolean = false): String =
        ObservationTime.sinceClause(COLUMN_OBSERVED_AT_MS, COLUMN_TIMESTAMP, strict)

    /** 3.0 (#23) — "Observada antes del corte". Dos parámetros: [since]. */
    private fun observedBefore(): String = ObservationTime.beforeClause(COLUMN_OBSERVED_AT_MS, COLUMN_TIMESTAMP)

    /** Parámetros de [observedSince] / [observedBefore] para un corte en milisegundos. */
    private fun since(cutoffMs: Long): Array<String> = ObservationTime.cutoffArgs(cutoffMs)

    /**
     * Convierte la fila actual del cursor en un [HistoryRecord].
     *
     * v2.3.3 — Extraído de [getRecords] para que la lectura en streaming de [forEachRecord] y la
     * lista completa de la pantalla de historial usen exactamente el mismo mapeo. Un export y una
     * vista que interpretan las columnas de forma distinta es una fuente de discrepancias que no
     * se detecta hasta el análisis final.
     */
    private fun readRecord(cursor: Cursor): HistoryRecord {
        // Leer coordenadas (pueden ser NULL)
        val lat = if (cursor.isNull(cursor.getColumnIndexOrThrow(COLUMN_LAT))) null
              else cursor.getDouble(cursor.getColumnIndexOrThrow(COLUMN_LAT))
        val lon = if (cursor.isNull(cursor.getColumnIndexOrThrow(COLUMN_LON))) null
              else cursor.getDouble(cursor.getColumnIndexOrThrow(COLUMN_LON))
        val pci = if (cursor.isNull(cursor.getColumnIndexOrThrow(COLUMN_PCI))) null
              else cursor.getInt(cursor.getColumnIndexOrThrow(COLUMN_PCI))
        val arfcn = if (cursor.isNull(cursor.getColumnIndexOrThrow(COLUMN_ARFCN))) null
              else cursor.getInt(cursor.getColumnIndexOrThrow(COLUMN_ARFCN))
        val rsrq = if (cursor.isNull(cursor.getColumnIndexOrThrow(COLUMN_RSRQ))) null
              else cursor.getInt(cursor.getColumnIndexOrThrow(COLUMN_RSRQ))
        val sinr = if (cursor.isNull(cursor.getColumnIndexOrThrow(COLUMN_SINR))) null
              else cursor.getInt(cursor.getColumnIndexOrThrow(COLUMN_SINR))
        // Columnas v2.1. getColumnIndex (sin OrThrow) para que un export nunca falle si
        // la migración no se hubiera aplicado por cualquier motivo: -1 -> valor por defecto.
        val tpIdx = cursor.getColumnIndex(COLUMN_ANOMALY_CONFIDENCE)
        val threatProb = if (tpIdx >= 0 && !cursor.isNull(tpIdx)) cursor.getFloat(tpIdx) else 0f
        val apiLatIdx = cursor.getColumnIndex(COLUMN_API_LAT)
        val apiLat = if (apiLatIdx >= 0 && !cursor.isNull(apiLatIdx)) cursor.getDouble(apiLatIdx) else null
        val apiLonIdx = cursor.getColumnIndex(COLUMN_API_LON)
        val apiLon = if (apiLonIdx >= 0 && !cursor.isNull(apiLonIdx)) cursor.getDouble(apiLonIdx) else null
        val taIdx = cursor.getColumnIndex(COLUMN_TA)
        val ta = if (taIdx >= 0 && !cursor.isNull(taIdx)) cursor.getInt(taIdx) else null
        val taUnitIdx = cursor.getColumnIndex(COLUMN_TA_UNIT)
        val taUnit = if (taUnitIdx >= 0 && !cursor.isNull(taUnitIdx)) {
            runCatching { TimingAdvanceUnit.valueOf(cursor.getString(taUnitIdx)) }
            .getOrDefault(TimingAdvanceUnit.UNKNOWN)
        } else TimingAdvanceUnit.UNKNOWN
        val radioIdx = cursor.getColumnIndex(COLUMN_RADIO)
        val radio = if (radioIdx >= 0 && !cursor.isNull(radioIdx)) {
            runCatching { RadioTech.valueOf(cursor.getString(radioIdx)) }
            .getOrDefault(RadioTech.UNKNOWN)
        } else RadioTech.UNKNOWN

        val observedIdx = cursor.getColumnIndex(COLUMN_OBSERVED_AT_MS)
        val notEvaluatedIdx = cursor.getColumnIndex(COLUMN_NOT_EVALUATED)
        val accuracyIdx = cursor.getColumnIndex(COLUMN_GPS_ACCURACY_M)
        val appVersionIdx = cursor.getColumnIndex(COLUMN_APP_VERSION)
        val locationModeIdx = cursor.getColumnIndex(COLUMN_LOCATION_MODE)
        // 3.0 — Identificadores de la fila y de su lectura, para el export (RowId, ObservationId).
        val rowIdIdx = cursor.getColumnIndex(COLUMN_ID)
        val observationIdIdx = cursor.getColumnIndex(COLUMN_OBSERVATION_ID)
        return HistoryRecord(
            rowId = if (rowIdIdx >= 0 && !cursor.isNull(rowIdIdx)) cursor.getLong(rowIdIdx) else null,
            observationId = if (observationIdIdx >= 0 && !cursor.isNull(observationIdIdx)) cursor.getString(observationIdIdx) else null,
            churnCells15m = optInt(cursor, COLUMN_CHURN_CELLS),
            churnChanges15m = optInt(cursor, COLUMN_CHURN_CHANGES),
            churnMotion = optString(cursor, COLUMN_CHURN_MOTION),
            locationMode = if (locationModeIdx >= 0 && !cursor.isNull(locationModeIdx)) cursor.getString(locationModeIdx) else null,
            appVersion = if (appVersionIdx >= 0 && !cursor.isNull(appVersionIdx)) cursor.getString(appVersionIdx) else null,
            observedAtMs = if (observedIdx >= 0 && !cursor.isNull(observedIdx)) cursor.getLong(observedIdx) else null,
            notEvaluatedHeuristics = if (notEvaluatedIdx >= 0 && !cursor.isNull(notEvaluatedIdx)) cursor.getString(notEvaluatedIdx) else null,
            gpsAccuracyM = if (accuracyIdx >= 0 && !cursor.isNull(accuracyIdx)) cursor.getFloat(accuracyIdx) else null,
            timestamp = cursor.getString(cursor.getColumnIndexOrThrow(COLUMN_TIMESTAMP)),
            netType = cursor.getString(cursor.getColumnIndexOrThrow(COLUMN_NET_TYPE)),
            cid = cursor.getString(cursor.getColumnIndexOrThrow(COLUMN_CID)),
            mnc = cursor.getString(cursor.getColumnIndexOrThrow(COLUMN_MNC)),
            tac = cursor.getString(cursor.getColumnIndexOrThrow(COLUMN_TAC)),
            mcc = cursor.getString(cursor.getColumnIndexOrThrow(COLUMN_MCC)),
            dbm = cursor.getInt(cursor.getColumnIndexOrThrow(COLUMN_DBM)),
            verified = try {
                VerificationStatus.valueOf(cursor.getString(cursor.getColumnIndexOrThrow(COLUMN_VERIFIED)))
            } catch(_: Exception) {
                VerificationStatus.PENDING
            },
            score = cursor.getInt(cursor.getColumnIndexOrThrow(COLUMN_SCORE)),
            failedHeuristics = cursor.getString(cursor.getColumnIndexOrThrow(COLUMN_FAILED_H)) ?: "",
            lat = lat,
            lon = lon,
            pci = pci,
            arfcn = arfcn,
            rsrq = rsrq,
            sinr = sinr,
            anomalyConfidence = threatProb,
            apiLat = apiLat,
            apiLon = apiLon,
            timingAdvance = ta,
            timingAdvanceUnit = taUnit,
            radio = radio,
            connectionState = optString(cursor, COLUMN_CONN_STATUS)
                ?.let { runCatching { CellConnectionState.valueOf(it) }.getOrNull() },
            bandwidthKhz = optInt(cursor, COLUMN_BANDWIDTH_KHZ),
            bands = optString(cursor, COLUMN_BANDS),
            additionalPlmns = optString(cursor, COLUMN_ADDITIONAL_PLMNS),
            csgIndicator = optInt(cursor, COLUMN_CSG_INDICATOR)?.let { it != 0 },
            csgIdentity = optInt(cursor, COLUMN_CSG_IDENTITY),
            csgName = optString(cursor, COLUMN_CSG_NAME),
            secondaryCarriers = optString(cursor, COLUMN_SECONDARY_CARRIERS),
            serviceState = optString(cursor, COLUMN_SERVICE_STATE),
            networkOperator = optString(cursor, COLUMN_NETWORK_OPERATOR),
            simOperator = optString(cursor, COLUMN_SIM_OPERATOR),
            networkRoaming = optInt(cursor, COLUMN_NETWORK_ROAMING)?.let { it != 0 }
        )
    }

    // Lectores tolerantes para columnas opcionales: -1 (columna ausente) o NULL -> null.
    private fun optString(cursor: Cursor, column: String): String? =
        cursor.getColumnIndex(column).takeIf { it >= 0 && !cursor.isNull(it) }?.let(cursor::getString)

    private fun optInt(cursor: Cursor, column: String): Int? =
        cursor.getColumnIndex(column).takeIf { it >= 0 && !cursor.isNull(it) }?.let(cursor::getInt)

    fun getRecords(limit: Int? = null): List<HistoryRecord> {
        val list = mutableListOf<HistoryRecord>()
        try {
        val db = this.readableDatabase
        val boundedLimit = limit?.coerceAtLeast(1)
        val query = "SELECT * FROM $TABLE_HISTORY ORDER BY $NEWEST_FIRST" +
            (boundedLimit?.let { " LIMIT $it" } ?: "")
        val cursor: Cursor = db.rawQuery(query, null)
        try {
        if (cursor.moveToFirst()) {
            do {
                list.add(readRecord(cursor))
            } while (cursor.moveToNext())
        }
        } finally {
            cursor.close()
        }
        } catch (_: Exception) {
            // Si la BD fallara o una fila viniera malformada, devolvemos lo recogido hasta ahora
            // (export parcial) en lugar de crashear. Leer el historial nunca debe tumbar la app.
        }
        return list
    }

    /**
     * 3.0 (UI1) — Estadísticas del panel con consultas agregadas (IntelStatsQuery), sin leer las
     * filas. Null si no hay historial. Las excepciones se propagan: la pantalla muestra el error.
     * [checkpoint] se llama entre consultas para respetar la cancelación.
     */
    fun getIntelStats(checkpoint: () -> Unit = {}): IntelStats? {
        val db = readableDatabase
        return IntelStatsQuery.load({ sql ->
            db.rawQuery(sql, null).use { c ->
                val out = mutableListOf<List<Any?>>()
                while (c.moveToNext()) out += (0 until c.columnCount).map { i ->
                    when (c.getType(i)) {
                        Cursor.FIELD_TYPE_NULL -> null
                        Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
                        Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i)
                        else -> c.getString(i)
                    }
                }
                out
            }
        }, checkpoint)
    }

    fun getRecordCount(): Int = try {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM $TABLE_HISTORY", null).use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }
    } catch (_: Exception) {
        0
    }

    fun clear() {
        val db = this.writableDatabase
        // Todo o nada: si el proceso muere a mitad no queda un historial borrado con sus
        // incidentes o casos forenses todavía vivos.
        db.beginTransaction()
        try {
            db.execSQL("DELETE FROM $TABLE_HISTORY")
            db.execSQL("DELETE FROM $TABLE_INCIDENTS")
            db.execSQL("DELETE FROM $TABLE_FORENSIC_SAMPLES")
            db.execSQL("DELETE FROM $TABLE_FORENSIC_CASES")
            db.execSQL("DELETE FROM $TABLE_CELL_TRANSITIONS")
            try { db.execSQL("DELETE FROM $TABLE_SERVICE_STATE_EVENTS") } catch (_: Exception) {}
            // Los trayectos de Mobility Familiarity también son historial de ubicación: sin esto
            // "Borrar historial" dejaba vivas las rutas aprendidas. El motor no guarda el trayecto
            // abierto en memoria (lo relee con openTrip()), así que vaciarlas es seguro.
            db.execSQL("DELETE FROM $TABLE_MOBILITY_TRIP_EDGES")
            db.execSQL("DELETE FROM $TABLE_MOBILITY_TRIP_CELLS")
            db.execSQL("DELETE FROM $TABLE_MOBILITY_TRIPS")
            // 3.0 — Perfil local: sus referencias también se aprendieron del historial borrado.
            // Las evaluaciones caen con sus filas (ON DELETE CASCADE); se borran explícitamente por
            // si las claves foráneas estuvieran desactivadas. El registro de modos se conserva: no
            // contiene ubicaciones y documenta los cortes metodológicos.
            db.execSQL("DELETE FROM ${SchemaV22.TABLE_EVALUATIONS}")
            LocalProfileStore.reset(db)
            resetStableSiteLearning()
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /**
     * Poda de registros antiguos: borra del historial las filas más viejas que [daysToKeep]
     * días. Las consultas de detección solo miran los últimos 30 días, así que mantener un
     * margen ([DEFAULT_RETENTION_DAYS] por defecto) garantiza que NO se borra nada que las
     * heurísticas puedan usar:
     * esto solo evita que la tabla crezca sin límite registrando 24/7. No toca el esquema ni
     * los datos recientes.
     *
     * Todo va en una transacción y devuelve las filas de historial borradas. 3.0 — Un error en
     * cualquier tabla ya no se devuelve como "0 filas borradas" ni se ignora: la transacción se
     * revierte y la excepción llega a [com.alexisgordr.icdetector.service.DatabaseMaintenance],
     * que lo registra como fallo. Retención y condiciones de borrado sin cambios.
     *
     * 3.0 — Antes de borrar, [RetentionClockGuard] comprueba que la hora de pared sea creíble frente
     * a los datos. Si no lo es, no se poda ninguna tabla por antigüedad (todas usan esa hora) y se
     * devuelve [MaintenanceReport.Prune.Skipped].
     *
     * 3.2.0 — Si hay más de una cuarta parte del historial caducada (pausa larga, o reloj
     * adelantado), ya no se omite para siempre: se borra el trozo más antiguo y se devuelve
     * [MaintenanceReport.Prune.Partial] (ver [RetentionClockGuard]). Y lo que no depende de la
     * antigüedad de los datos se limpia siempre: las claves de deduplicación de Stable-Site y el
     * tope de eventos de servicio.
     */
    fun pruneOldRecords(daysToKeep: Int = DEFAULT_RETENTION_DAYS): MaintenanceReport.Prune {
        val nowMs = System.currentTimeMillis()
        val cutoff = nowMs - (daysToKeep.toLong() * 24 * 60 * 60 * 1000)
        // 3.0 (#23) — Por instante cuando existe; las filas anteriores, por su texto local.
        val cutoffArgs = since(cutoff)
        val updatedBefore = ObservationTime.beforeClause(SchemaV20.UPDATED_AT_MS, "updated_at")
        val db = this.writableDatabase
        // Una sola transacción: si el proceso muere a mitad de la poda no quedan casos
        // forenses sin sus muestras ni tablas de sitios a medio recortar.
        db.beginTransaction()
        return try {
            val newest = db.rawQuery(RetentionGuardSql.NEWEST_OBSERVED, null).use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
            }
            val (total, due) = db.rawQuery(RetentionGuardSql.DUE_AND_TOTAL, cutoffArgs).use { c ->
                if (c.moveToFirst()) c.getInt(0) to c.getInt(1) else 0 to 0
            }
            val guard = RetentionClockGuard.decide(cutoff, newest, rowsDue = due, totalRows = total)
            // 3.2.0 — Fuera de la guardia. site_cell_events solo sirve de clave de deduplicación por
            // minuto (nadie la lee): con un día sobra, y borrarla de más no pierde nada aunque el
            // reloj esté mal. Antes se guardaba 14 días (31.552 filas en el móvil del autor). El tope
            // de eventos de servicio va por número de filas, no por fecha.
            db.delete(TABLE_SITE_EVENTS, "seen_ms < ?", arrayOf((nowMs - SITE_EVENT_RETENTION_MS).toString()))
            db.execSQL(
                "DELETE FROM $TABLE_SERVICE_STATE_EVENTS WHERE id NOT IN " +
                    "(SELECT id FROM $TABLE_SERVICE_STATE_EVENTS ORDER BY ts_ms DESC, id DESC LIMIT $MAX_SERVICE_STATE_EVENTS)"
            )
            if (guard is RetentionClockGuard.Decision.CutoffAfterNewest) {
                db.setTransactionSuccessful()
                return MaintenanceReport.Prune.Skipped(guard)
            }
            if (guard is RetentionClockGuard.Decision.PruneOldest) {
                // Solo el historial, y solo sus filas caducadas más antiguas (por instante de
                // observación). Las demás tablas por antigüedad esperan a la poda normal.
                val chunkDeleted = db.delete(
                    TABLE_HISTORY,
                    "$COLUMN_ID IN (SELECT $COLUMN_ID FROM $TABLE_HISTORY WHERE ${observedBefore()} " +
                        "ORDER BY ${ObservationTime.orderAscending(COLUMN_OBSERVED_AT_MS, COLUMN_TIMESTAMP, COLUMN_ID)} LIMIT ${guard.maxRows})",
                    cutoffArgs
                )
                db.execSQL("DELETE FROM ${SchemaV22.TABLE_EVALUATIONS} WHERE history_id NOT IN (SELECT $COLUMN_ID FROM $TABLE_HISTORY)")
                db.setTransactionSuccessful()
                return MaintenanceReport.Prune.Partial(chunkDeleted, guard.due, guard.total)
            }
            val historyDeleted = db.delete(TABLE_HISTORY, observedBefore(), cutoffArgs)
            db.delete(TABLE_INCIDENTS, updatedBefore, cutoffArgs)
            val oldCases = db.rawQuery("SELECT id FROM $TABLE_FORENSIC_CASES WHERE $updatedBefore", cutoffArgs).use { c ->
                buildList { while (c.moveToNext()) add(c.getLong(0)) }
            }
            oldCases.forEach { id -> db.delete(TABLE_FORENSIC_SAMPLES, "case_id=?", arrayOf(id.toString())) }
            db.delete(TABLE_FORENSIC_CASES, updatedBefore, cutoffArgs)
            db.delete(TABLE_CELL_TRANSITIONS, "last_seen_ms < ?", arrayOf(cutoff.toString()))
            // v2.10.4 — Eventos de servicio: misma antigüedad que el historial y un tope de filas,
            // por si un módem inestable genera cambios continuos. 3.0 — Sin catch propio: un fallo
            // aquí revierte la poda entera y llega al mantenimiento como cualquier otro paso.
            db.delete(TABLE_SERVICE_STATE_EVENTS, "ts_ms < ?", arrayOf(cutoff.toString()))
            // 3.0 — La misma hora que ha validado la guardia, no otra lectura del reloj.
            val siteCutoff = nowMs - 120L * 24 * 60 * 60 * 1000
            val hardSiteCutoff = nowMs - 365L * 24 * 60 * 60 * 1000
            db.delete(TABLE_SITE_CELLS, "last_seen_ms < ? AND observations < 3", arrayOf(siteCutoff.toString()))
            db.delete(TABLE_SITE_CELLS, "last_seen_ms < ?", arrayOf(hardSiteCutoff.toString()))
            db.delete(TABLE_SITE_DAYS, "day < ?", arrayOf(SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date(siteCutoff))))
            db.delete(TABLE_SITE_MOTION_DAYS, "day < ?", arrayOf(SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date(siteCutoff))))
            // v2.10.1 — RF-only neighbour context follows exactly the same retention as full
            // neighbour identities. Without this, RF days older than 120 days kept counting towards
            // site maturity while full-identity days expired, and the tables grew without bound.
            db.delete(TABLE_SITE_RF_NEIGHBOUR_DAYS, "day < ?", arrayOf(SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date(siteCutoff))))
            db.delete(TABLE_SITE_RF_NEIGHBOURS, "last_seen_ms < ? AND observations < 3", arrayOf(siteCutoff.toString()))
            db.delete(TABLE_SITE_RF_NEIGHBOURS, "last_seen_ms < ?", arrayOf(hardSiteCutoff.toString()))
            db.execSQL("DELETE FROM $TABLE_SITE_RF_NEIGHBOUR_DAYS WHERE NOT EXISTS (SELECT 1 FROM $TABLE_SITE_RF_NEIGHBOURS r WHERE r.site_key=$TABLE_SITE_RF_NEIGHBOUR_DAYS.site_key AND r.fingerprint=$TABLE_SITE_RF_NEIGHBOUR_DAYS.fingerprint)")
            db.delete(TABLE_SITE_HOLDS, "last_seen_ms < ? AND active=0", arrayOf(siteCutoff.toString()))
            db.delete(TABLE_SITE_SHADOW_TRIGGERS, "last_seen_ms < ? AND closed_ms IS NOT NULL", arrayOf(siteCutoff.toString()))
            // 3.0 — Perfil local: las evaluaciones siguen a su fila del historial (y se borran
            // aquí también por si las claves foráneas estuvieran desactivadas); las referencias
            // sin evidencia nueva en un año, como los sitios de Stable-Site.
            db.execSQL("DELETE FROM ${SchemaV22.TABLE_EVALUATIONS} WHERE history_id NOT IN (SELECT $COLUMN_ID FROM $TABLE_HISTORY)")
            LocalProfileStore.pruneProfiles(db, hardSiteCutoff)
            db.setTransactionSuccessful()
            MaintenanceReport.Prune.Done(historyDeleted)
        } finally {
            db.endTransaction()
        }
    }

    /**
     * Aplica el tope de muestras forenses borrando CASOS CERRADOS ENTEROS — v2.8.0.
     *
     * La poda por antigüedad no basta: lo que llena el disco es el número de muestras, no su edad.
     * Pero la versión anterior recortaba por `id` sobre la tabla de muestras, sin mirar a qué caso
     * pertenecía cada una, y eso destruía la propiedad que hace útil a un paquete forense: que sea
     * completo. Un caso al que le faltan el prebúfer y los primeros minutos sigue listándose con su
     * código `ICD-…` y su recuento de muestras, se exporta y se analiza como si estuviera íntegro.
     * Un paquete que miente sobre su propia integridad es peor que no tener el paquete.
     *
     * Ahora se borra el caso cerrado más antiguo, y el siguiente, hasta caber bajo [maxSamples].
     * Los casos en CAPTURING o POST_CAPTURE no se tocan nunca: son la captura en curso, y borrarle
     * el suelo a la grabación mientras graba es exactamente lo que no debe pasar. Si con todos los
     * cerrados fuera el total sigue por encima del tope, se informa mediante
     * [ForensicPruneResult.overCapacity] en lugar de romper el caso abierto.
     */
    fun enforceForensicSampleCap(maxSamples: Int = MAX_FORENSIC_SAMPLES): ForensicPruneResult {
        return try {
            val db = this.writableDatabase
            val total = db.rawQuery("SELECT COUNT(*) FROM $TABLE_FORENSIC_SAMPLES", null).use { c ->
                if (c.moveToFirst()) c.getInt(0) else 0
            }
            if (total <= maxSamples) return ForensicPruneResult(remainingSamples = total)

            // Candidatos: SOLO casos cerrados, del más antiguo al más reciente (id AUTOINCREMENT).
            // Este filtro es la garantía de que una captura en curso (CAPTURING / POST_CAPTURE)
            // no se puede mutilar: la política de abajo solo borra lo que esta consulta devuelve.
            val candidates = db.rawQuery(
                "SELECT c.id, (SELECT COUNT(*) FROM $TABLE_FORENSIC_SAMPLES s WHERE s.case_id=c.id) n " +
                    "FROM $TABLE_FORENSIC_CASES c WHERE c.state IN (?,?) ORDER BY c.id ASC",
                arrayOf(ForensicCaseState.READY.name, ForensicCaseState.INTERRUPTED.name)
            ).use { c ->
                buildList {
                    while (c.moveToNext()) {
                        add(ForensicRetentionPolicy.Candidate(c.getLong(0), c.getInt(1)))
                    }
                }
            }

            val doomed = ForensicRetentionPolicy.casesToDelete(total, maxSamples, candidates)
            db.beginTransaction()
            try {
                doomed.forEach { candidate ->
                    // El borrado explícito de las muestras no sobra aunque ON DELETE CASCADE esté
                    // activo: deja el recuento a la vista y no depende del pragma de la conexión.
                    db.delete(TABLE_FORENSIC_SAMPLES, "case_id=?", arrayOf(candidate.caseId.toString()))
                    db.delete(TABLE_FORENSIC_CASES, "id=?", arrayOf(candidate.caseId.toString()))
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            // Releer el total real tras la transacción. Así el diagnóstico no depende de una
            // resta estimada si otra ruta de mantenimiento cambia la BD en el futuro.
            val remaining = db.rawQuery("SELECT COUNT(*) FROM $TABLE_FORENSIC_SAMPLES", null).use { c ->
                if (c.moveToFirst()) c.getInt(0) else 0
            }
            ForensicPruneResult(
                casesDeleted = doomed.size,
                samplesDeleted = doomed.sumOf { it.sampleCount },
                remainingSamples = remaining,
                overCapacity = remaining > maxSamples
            )
        } catch (_: Exception) {
            ForensicPruneResult()
        }
    }

    /**
     * Recorre una instantánea coherente del historial sin materializarla en memoria. Devuelve el
     * número de filas que la instantánea declaró antes de recorrerla.
     *
     * v2.3.3 — [getRecords] carga decenas de miles de objetos de golpe y, si algo falla a mitad,
     * se traga la excepción y devuelve un export parcial que la pantalla celebra como éxito. Para
     * exportar una campaña entera hace falta lo contrario: streaming y fallo ruidoso. Esta función
     * NO captura excepciones a propósito.
     */
    fun forEachRecord(action: (HistoryRecord) -> Unit): Int {
        val db = this.readableDatabase
        db.beginTransactionNonExclusive()
        try {
            val expected = db.rawQuery("SELECT COUNT(*) FROM $TABLE_HISTORY", null).use { c ->
                if (c.moveToFirst()) c.getInt(0) else 0
            }
            db.rawQuery(EXPORT_QUERY, null).use { cursor ->
                if (cursor.moveToFirst()) {
                    do {
                        action(readRecord(cursor).copy(profile = readProfileExport(cursor)))
                    } while (cursor.moveToNext())
                }
            }
            db.setTransactionSuccessful()
            return expected
        } finally {
            db.endTransaction()
        }
    }

    /**
     * 3.0 — Export: cada fila con su evaluación del perfil local (si la tiene). LEFT JOIN: el número
     * y el orden de las filas no cambian, porque hay como mucho una evaluación por fila (UNIQUE).
     */
    private val EXPORT_QUERY = "SELECT h.*, e.mode AS p_mode, e.deviation_level AS p_level, " +
        "e.deviation_score AS p_score, e.metrics_evaluated AS p_evaluated, e.metrics_total AS p_total, " +
        "e.abstain_reason AS p_abstain, e.algorithm_version AS p_algorithm, e.profile_revision AS p_revision, " +
        "e.evidence AS p_evidence, e.learned AS p_learned, e.holdout AS p_holdout " +
        "FROM $TABLE_HISTORY h LEFT JOIN ${SchemaV22.TABLE_EVALUATIONS} e ON e.history_id = h.$COLUMN_ID " +
        "ORDER BY h.$COLUMN_OBSERVED_AT_MS DESC, h.$COLUMN_ID DESC"

    private fun readProfileExport(c: Cursor): com.alexisgordr.icdetector.models.ProfileExport? {
        val level = optString(c, "p_level") ?: return null
        return com.alexisgordr.icdetector.models.ProfileExport(
            mode = optString(c, "p_mode").orEmpty(), level = level,
            score = c.getColumnIndex("p_score").let { if (it < 0 || c.isNull(it)) null else c.getDouble(it) },
            metricsEvaluated = optInt(c, "p_evaluated") ?: 0, metricsTotal = optInt(c, "p_total") ?: 0,
            abstainReason = optString(c, "p_abstain"), algorithmVersion = optInt(c, "p_algorithm") ?: 0,
            revision = optString(c, "p_revision"), evidence = optString(c, "p_evidence"),
            learned = optInt(c, "p_learned") == 1, holdout = optInt(c, "p_holdout") == 1
        )
    }

    fun updateNullCoordinates(
        cellId: String, mnc: String, tac: String, mcc: String,
        radio: RadioTech,
        lat: Double, lon: Double,
        /** Momento del fix GPS (Location.time). */
        fixTimeMs: Long = System.currentTimeMillis(),
        /** 3.0 (#29) — Precisión del fix, en metros; se guarda junto a la posición rellenada. */
        accuracyM: Float? = null
    ): Int {
        val db = this.writableDatabase
        return try {
            val values = ContentValues().apply {
                put(COLUMN_LAT, lat)
                put(COLUMN_LON, lon)
                if (accuracyM != null) put(COLUMN_GPS_ACCURACY_M, accuracyM.toDouble())
            }
            // Rellena SOLO la observación actual, y solo si de verdad le faltan coordenadas:
            // toma la fila MÁS RECIENTE de la celda actual (la última observada, 3.0 #25) y la
            // rellena únicamente si esa fila no tiene lat/lon. Esta función se llama justo cuando
            // llega un fix fresco mientras se esperaban coordenadas, así que la última fila es la
            // de "ahora mismo" -> se le estampa la posición que SÍ acabas de medir.
            //
            // Importante (más seguro que mirar "la última NULL"): si ya existiera una observación
            // MÁS NUEVA de esta celda con coordenadas, no se toca nada — no se rebusca hacia atrás
            // para rellenar una fila antigua que quedó sin GPS. Y deliberadamente NO se rellena en
            // masa el historial: estampar la posición actual sobre observaciones antiguas sería
            // inventar precisión no medida y contaminaría el historial geográfico (H11/H13). Una
            // fila que quedó sin GPS en su momento se queda sin coordenadas (dato "desconocido"),
            // que es lo honesto; las observaciones siguientes ya se guardan con coords por el
            // camino normal mientras haya GPS.
            //
            // v2.10.10 — Además, la fila tiene que ser CERCANA en el tiempo al fix. Antes solo se
            // miraba que fuera la última de la celda: si te quedabas en la misma celda, te movías
            // sin GPS y el fix llegaba minutos después, la posición nueva se estampaba en una fila
            // antigua con su hora antigua, y eso contaminaba la geometría de H11/H13/H16. Fuera
            // de la ventana la fila se queda sin coordenadas, que es lo honesto.
            val earliest = fixTimeMs - COORDINATE_BACKFILL_WINDOW_MS
            val latest = fixTimeMs + COORDINATE_BACKFILL_FUTURE_TOLERANCE_MS
            // 3.2.0 — «La más reciente» se busca entre las filas que no son posteriores al fix. Una
            // sola fila escrita con el reloj adelantado quedaba como la más reciente de su celda
            // hasta que pasara ese adelanto: cada fix la elegía, la ventana la rechazaba y ninguna
            // fila de esa celda volvía a recibir coordenadas (H11, H13 y H16 se quedaban sin datos).
            val notAfterFix = ObservationTime.untilClause(COLUMN_OBSERVED_AT_MS, COLUMN_TIMESTAMP)
            db.update(
                TABLE_HISTORY,
                values,
                "$COLUMN_ID = (SELECT $COLUMN_ID FROM $TABLE_HISTORY " +
                    "WHERE $COLUMN_CID = ? AND $COLUMN_MNC = ? AND $COLUMN_TAC = ? AND $COLUMN_MCC = ? " +
                    "AND $COLUMN_RADIO = ? AND $notAfterFix ORDER BY $NEWEST_FIRST LIMIT 1) " +
                    "AND $COLUMN_LAT IS NULL AND $COLUMN_LON IS NULL " +
                    "AND ${observedSince()} AND $notAfterFix",
                arrayOf(cellId, mnc, tac, mcc, radio.name, *since(latest), *since(earliest), *since(latest))
            )
        } catch (_: Exception) {
            0
        }
    }

    /**
     * Obtiene registros previos de una misma Cell ID (excluyendo la ubicación actual)
     * Limitado a los últimos 30 días para evitar datos obsoletos.
     *
     * v2.1: el LIMIT de SQL sube de 20 a 300 y el recorte a 20 pasa a hacerse DESPUÉS del filtro
     * de distancia (>50 m). Motivo: con el muestreo periódico introducido en v2.1 hay muchas más
     * observaciones desde el MISMO sitio, y todas ellas caen por el filtro de 50 m. Con el LIMIT
     * antiguo, esas 20 filas recientes del mismo sitio se llevaban todo el cupo y H11 se quedaba
     * sin registros útiles — es decir, más datos habrían DEGRADADO la heurística. Ahora se leen
     * hasta 300 filas y se conservan las 20 primeras que de verdad aportan (otro emplazamiento),
     * que es exactamente lo que H11 espera recibir.
     */
    fun getPreviousCellHistory(
        cellId: String,
        mnc: String,
        tac: String,
        mcc: String,
        radio: RadioTech,
        excludeCurrentLocation: Location
    ): List<HistoryRecord> {
        val history = mutableListOf<HistoryRecord>()
        val db = this.readableDatabase
        
        // Excluir registros muy recientes (últimos 5 minutos) para evitar duplicados de la misma sesión
        val fiveMinutesAgo = System.currentTimeMillis() - (5 * 60 * 1000)
        // Decaimiento temporal: Solo considerar registros de los últimos 30 días
        val thirtyDaysAgo = System.currentTimeMillis() - (30L * 24 * 60 * 60 * 1000)
        
        if (!hasMatureTrustedBaseline(cellId, mnc, tac, mcc, radio, thirtyDaysAgo)) {
            return emptyList()
        }
        
        val query = """
            SELECT * 
            FROM $TABLE_HISTORY 
            WHERE $COLUMN_CID = ? 
              AND $COLUMN_MNC = ? 
              AND $COLUMN_TAC = ?
              AND $COLUMN_LAT IS NOT NULL 
              AND $COLUMN_LON IS NOT NULL
              AND $COLUMN_MCC = ?
              AND $COLUMN_RADIO = ?
              AND $COLUMN_SCORE >= ?
              AND ${StoredReasons.cleanSql(COLUMN_FAILED_H)}
              AND ${observedBefore()}
              AND ${observedSince(strict = true)}
            ORDER BY $NEWEST_FIRST
            LIMIT ${com.alexisgordr.icdetector.core.CellGeometry.PROFILE_SCAN_ROWS}
        """.trimIndent()

        val maxUsableRecords = 20
        // 3.0 — Antes, las 20 filas MÁS RECIENTES (de las 300 últimas): con una celda vista mucho en
        // casa, un segundo sitio legítimo aprendido antes quedaba fuera y H11 fallaba allí. Ahora se
        // leen hasta PROFILE_SCAN_ROWS y se eligen 20 repartidas entre días distintos, como las zonas
        // de H16 (CellGeometry.spreadAcrossDays).
        val candidates = mutableListOf<Pair<String, HistoryRecord>>()
        val cursor = db.rawQuery(
            query,
            arrayOf(
                cellId, mnc, tac, mcc, radio.name, TRUSTED_BASELINE_MIN_SCORE.toString(),
                *since(fiveMinutesAgo), *since(thirtyDaysAgo)
            )
        )
        try {

        if (cursor.moveToFirst()) {
            do {
                val lat = cursor.getDouble(cursor.getColumnIndexOrThrow(COLUMN_LAT))
                val lon = cursor.getDouble(cursor.getColumnIndexOrThrow(COLUMN_LON))
                
                // Evitar incluir la ubicación actual si está muy cerca (misma sesión)
                val results = FloatArray(1)
                Location.distanceBetween(
                    excludeCurrentLocation.latitude, excludeCurrentLocation.longitude,
                    lat, lon, results
                )
                
                // Solo añadir si está a más de 50m de la ubicación actual
                if (results[0] > 50) {
                    // 3.2.0 (#51) — De una fila sin asentar vale la posición, no el PCI ni el canal:
                    // H11 no puede sumar «RF distinta» por lo que era la celda anterior.
                    val rfUsable = optInt(cursor, COLUMN_RF_SETTLED) != 0
                    val pci = if (!rfUsable || cursor.isNull(cursor.getColumnIndexOrThrow(COLUMN_PCI))) null
                              else cursor.getInt(cursor.getColumnIndexOrThrow(COLUMN_PCI))
                    val arfcn = if (!rfUsable || cursor.isNull(cursor.getColumnIndexOrThrow(COLUMN_ARFCN))) null
                              else cursor.getInt(cursor.getColumnIndexOrThrow(COLUMN_ARFCN))

                    val record = (
                        HistoryRecord(
                            timestamp = cursor.getString(cursor.getColumnIndexOrThrow(COLUMN_TIMESTAMP)),
                            netType = cursor.getString(cursor.getColumnIndexOrThrow(COLUMN_NET_TYPE)),
                            cid = cursor.getString(cursor.getColumnIndexOrThrow(COLUMN_CID)),
                            mnc = cursor.getString(cursor.getColumnIndexOrThrow(COLUMN_MNC)),
                            tac = cursor.getString(cursor.getColumnIndexOrThrow(COLUMN_TAC)),
                            mcc = cursor.getString(cursor.getColumnIndexOrThrow(COLUMN_MCC)),
                            dbm = cursor.getInt(cursor.getColumnIndexOrThrow(COLUMN_DBM)),
                            verified = try { 
                                VerificationStatus.valueOf(cursor.getString(cursor.getColumnIndexOrThrow(COLUMN_VERIFIED))) 
                            } catch(_: Exception) { 
                                VerificationStatus.PENDING 
                            },
                            score = cursor.getInt(cursor.getColumnIndexOrThrow(COLUMN_SCORE)),
                            failedHeuristics = cursor.getString(cursor.getColumnIndexOrThrow(COLUMN_FAILED_H)) ?: "",
                            lat = lat,
                            lon = lon,
                            pci = pci,
                            arfcn = arfcn,
                            // 3.0 — La consulta filtra exactamente por esta tecnología. Sin ella cada
                            // registro quedaba como UNKNOWN y H11 no podía comparar su PCI/canal.
                            radio = radio
                        )
                    )
                    candidates += record.timestamp.take(10) to record
                }
            } while (cursor.moveToNext())
        }
        } finally {
            cursor.close()
        }

        history += com.alexisgordr.icdetector.core.CellGeometry.spreadAcrossDays(candidates, maxUsableRecords)
        return history
    }

    /**
     * Línea base de potencia (dBm) de una celda a partir de observaciones cercanas
     * a la ubicación actual (mismo sitio), últimos 30 días. null si no hay muestras
     * suficientes (rodaje). No modifica el esquema; solo lee columnas existentes.
     */
    fun getCellSignalBaseline(
        cellId: String,
        mnc: String,
        tac: String,
        mcc: String,
        radio: RadioTech,
        nearLocation: Location,
        radiusMeters: Float = 500f,
        minSamples: Int = 5,
        /**
         * 3.2.0 (#51) — Canal de la lectura que se va a comparar. La potencia de una celda depende de
         * la portadora (B20 llega 15–20 dB más fuerte que B7 en el mismo sitio): con muestras de
         * todas, una lectura en otra portadora parecía «+20 dB sobre su historial». Con el canal
         * conocido solo entran las muestras de ese canal; null, todas (como antes).
         */
        arfcn: Int? = null
    ): SignalBaseline? {
        val db = this.readableDatabase
        val thirtyDaysAgo = System.currentTimeMillis() - (30L * 24 * 60 * 60 * 1000)

        if (!hasMatureTrustedBaseline(cellId, mnc, tac, mcc, radio, thirtyDaysAgo)) return null

        // La portadora también va en la consulta, antes del LIMIT: una celda con 200 filas recientes
        // en su portadora habitual no dejaría ninguna de las otras entre las 200 elegidas.
        val onCarrier = if (arfcn == null) "" else "AND ($COLUMN_ARFCN IS NULL OR $COLUMN_ARFCN = ?)"

        val query = """
            SELECT $COLUMN_DBM, $COLUMN_LAT, $COLUMN_LON, $COLUMN_ARFCN
            FROM $TABLE_HISTORY
            WHERE $COLUMN_CID = ?
              AND $COLUMN_MNC = ?
              AND $COLUMN_TAC = ?
              AND $COLUMN_LAT IS NOT NULL
              AND $COLUMN_LON IS NOT NULL
              AND $COLUMN_MCC = ?
              AND $COLUMN_RADIO = ?
              AND $COLUMN_SCORE >= ?
              AND ${StoredReasons.cleanSql(COLUMN_FAILED_H)}
              AND ${observedSince(strict = true)}
              AND $SETTLED_ROWS
              AND ${GeoBox.sql(COLUMN_LAT, COLUMN_LON)}
              $onCarrier
            ORDER BY $NEWEST_FIRST
            LIMIT 200
        """.trimIndent()

        // 3.2.0 — La zona va en la consulta (GeoBox), no después del LIMIT: con 200 filas recientes
        // en otro sitio (casa), aquí no quedaba ninguna muestra y H13 no se evaluaba.
        val box = GeoBox.around(nearLocation.latitude, nearLocation.longitude, radiusMeters.toDouble())
        val cursor = db.rawQuery(
            query,
            arrayOf(cellId, mnc, tac, mcc, radio.name, TRUSTED_BASELINE_MIN_SCORE.toString(), *since(thirtyDaysAgo), *box.args(),
                *(arfcn?.let { arrayOf(it.toString()) } ?: emptyArray()))
        )
        val samples = mutableListOf<Int>()
        try {
        if (cursor.moveToFirst()) {
            do {
                val dbm = cursor.getInt(0)
                val lat = cursor.getDouble(1)
                val lon = cursor.getDouble(2)
                val results = FloatArray(1)
                Location.distanceBetween(
                    nearLocation.latitude, nearLocation.longitude, lat, lon, results
                )
                // 3.2.0 (#51) — Misma portadora que la lectura (una fila sin canal no se descarta).
                val sameCarrier = arfcn == null || cursor.isNull(3) || cursor.getInt(3) == arfcn
                if (results[0] <= radiusMeters && dbm in -140..-30 && sameCarrier) {
                    samples.add(dbm)
                }
            } while (cursor.moveToNext())
        }
        } finally {
            cursor.close()
        }

        if (samples.size < minSamples) return null

        val mean = samples.average()
        val variance = samples.sumOf { (it - mean) * (it - mean) } / samples.size
        val stdDev = sqrt(variance)

        // Percentiles calculados sobre las muestras YA cargadas en memoria (sin coste de BD).
        // Robustos ante distribuciones no normales / outliers. 0 = sentinela "no fiable".
        val sorted = samples.sorted()
        fun percentile(p: Double): Int {
            val idx = ((p / 100.0) * (sorted.size - 1)).toInt().coerceIn(0, sorted.size - 1)
            return sorted[idx]
        }
        val p95 = percentile(95.0)
        val p99 = percentile(99.0)

        return SignalBaseline(
            sampleCount = samples.size,
            meanDbm = mean,
            stdDevDbm = stdDev,
            minDbm = samples.minOrNull()!!,
            maxDbm = samples.maxOrNull()!!,
            p95Dbm = p95,
            p99Dbm = p99
        )
    }

    /**
     * Reputación de una celda derivada del historial propio (solo lectura, sin esquema nuevo).
     * Lee la columna 'score' ya almacenada: una celda vista muchas veces, en varios días, y
     * siempre con puntuación limpia, gana confianza. Esa confianza se usa SOLO para amortiguar
     * heurísticas débiles sobre celdas probadas (ver CellReputation). Devuelve trustScore = -1
     * (desconocida) si no hay historial suficiente para juzgar — en ese caso no se amortigua nada.
     */
    fun getCellReputation(cellId: String, mnc: String, tac: String, mcc: String, radio: RadioTech): CellReputation {
        val db = this.readableDatabase
        val ninetyDaysAgo = System.currentTimeMillis() - (90L * 24 * 60 * 60 * 1000)

        val query = """
            SELECT $COLUMN_SCORE, $COLUMN_TIMESTAMP, $COLUMN_FAILED_H
            FROM $TABLE_HISTORY
            WHERE $COLUMN_CID = ?
              AND $COLUMN_MNC = ?
              AND $COLUMN_TAC = ?
              AND $COLUMN_MCC = ?
              AND $COLUMN_RADIO = ?
              AND ${observedSince(strict = true)}
            ORDER BY $NEWEST_FIRST
            LIMIT 500
        """.trimIndent()

        var total = 0
        var clean = 0
        val days = HashSet<String>()
        db.rawQuery(query, arrayOf(cellId, mnc, tac, mcc, radio.name, *since(ninetyDaysAgo))).use { cursor ->
            if (cursor.moveToFirst()) {
                do {
                    val score = cursor.getInt(0)
                    val ts = cursor.getString(1) ?: ""
                    total++
                    val reason = cursor.getString(2).orEmpty()
                    // Mismo criterio de fila limpia que el baseline de confianza (score mínimo y sin motivo).
                    if (score >= TRUSTED_BASELINE_MIN_SCORE && StoredReasons.isClean(reason)) clean++
                    if (ts.length >= 10) days.add(ts.substring(0, 10))  // día calendario distinto
                } while (cursor.moveToNext())
            }
        }

        val distinctDays = days.size
        val cleanRatio = if (total > 0) clean.toDouble() / total else 0.0

        // Confianza: solo se gana con VOLUMEN (muchas observaciones) repartido en VARIOS días.
        // Sin historial suficiente -> trustScore = -1 (desconocida) -> no se amortigua nada.
        val trustScore = if (total < 10 || distinctDays < 2) {
            -1
        } else {
            val volumeConf = minOf(1.0, total / 50.0)        // ~50 obs para confianza plena
            val spreadConf = minOf(1.0, distinctDays / 5.0)  // repartidas en ~5 días
            (cleanRatio * 100.0 * volumeConf * spreadConf).toInt().coerceIn(0, 100)
        }

        return CellReputation(
            observations = total,
            distinctDays = distinctDays,
            cleanRatio = cleanRatio,
            trustScore = trustScore
        )
    }

    /**
     * Evidence for the revocable local-cell confidence profile. No new table is needed: only
     * clean rows are read, with a three-samples-per-day cap so rapid sampling cannot manufacture
     * trust. Suspicious/quarantined observations remain auditable but never contribute.
     */
    fun getLocalCellTrustEvidence(cell: CellData): LocalCellTrustEvidence {
        if (cell.cellId == "N/A" || cell.radioTech == RadioTech.UNKNOWN) return LocalCellTrustEvidence()
        val nowMs = System.currentTimeMillis()
        val threshold = since(nowMs - 90L * 24 * 60 * 60 * 1000)
        val args = arrayOf(
            cell.cellId, cell.mnc, cell.tac, cell.mcc, cell.radioTech.name,
            TRUSTED_BASELINE_MIN_SCORE.toString(), *threshold
        )
        val pciCounts = HashMap<Int, Int>()
        val arfcnCounts = HashMap<Int, Int>()
        val pciByArfcn = HashMap<Int, HashMap<Int, Int>>()
        val recentCleanPcisByArfcn = HashMap<Int, MutableSet<Int>>()
        var detailedClean = 0
        var located = 0
        var rf = 0
        val cleanWhere = "$COLUMN_CID=? AND $COLUMN_MNC=? AND $COLUMN_TAC=? AND $COLUMN_MCC=? " +
            "AND $COLUMN_RADIO=? AND $COLUMN_SCORE>=? " +
            "AND ${StoredReasons.cleanSql(COLUMN_FAILED_H)} " +
            "AND ${observedSince()} AND length($COLUMN_TIMESTAMP)>=10"
        val temporalSummary = getDailyEvidenceSummary(cleanWhere, args)
        val recentCutoff = nowMs - 48L * 60 * 60 * 1000
        readableDatabase.rawQuery(
            "SELECT $COLUMN_TIMESTAMP,$COLUMN_LAT,$COLUMN_LON,$COLUMN_PCI,$COLUMN_ARFCN,$COLUMN_OBSERVED_AT_MS,$COLUMN_RF_SETTLED " +
                "FROM $TABLE_HISTORY WHERE $cleanWhere ORDER BY $NEWEST_FIRST LIMIT 500",
            args
        ).use { c ->
            while (c.moveToNext()) {
                val ts = c.getString(0).orEmpty()
                detailedClean++
                if (!c.isNull(1) && !c.isNull(2)) located++
                // 3.0 (#22) — Validador por tecnología: el EARFCN 0 (Banda 1) es una portadora real.
                // 3.2.0 (#51) — Una fila sin asentar cuenta como observación (hora, posición), pero su
                // PCI y su canal pueden ser los de la celda anterior: no se aprenden.
                val rfUsable = c.isNull(6) || c.getInt(6) != 0
                val pci = if (rfUsable && !c.isNull(3)) RadioChannels.physicalIdOrNull(cell.radioTech, c.getInt(3)) else null
                val arfcn = if (rfUsable && !c.isNull(4)) RadioChannels.channelOrNull(cell.radioTech, c.getInt(4)) else null
                if (pci != null) { pciCounts[pci] = (pciCounts[pci] ?: 0) + 1; rf++ }
                if (arfcn != null) arfcnCounts[arfcn] = (arfcnCounts[arfcn] ?: 0) + 1
                if (pci != null && arfcn != null) {
                    val perCarrier = pciByArfcn.getOrPut(arfcn) { HashMap() }
                    perCarrier[pci] = (perCarrier[pci] ?: 0) + 1
                    val observedAt = if (c.isNull(5)) null else c.getLong(5)
                    if (ObservationTime.isAfter(observedAt, ts, recentCutoff - 1)) {
                        recentCleanPcisByArfcn.getOrPut(arfcn) { linkedSetOf() } += pci
                    }
                }
            }
        }
        fun establishedValues(counts: Map<Int, Int>): Set<Int> =
            com.alexisgordr.icdetector.core.DetailedRfEvidence.establishedValues(counts, detailedClean)
        val knownPcisByArfcn = pciByArfcn.mapNotNull { (carrier, counts) ->
            val carrierTotal = counts.values.sum()
            val established = counts.filterValues { count ->
                count >= 2 && carrierTotal > 0 && count.toDouble() / carrierTotal >= 0.15
            }.keys
            if (established.isEmpty()) null else carrier to established
        }.toMap()
        var trustedTransitions = 0
        readableDatabase.rawQuery(
            "SELECT trusted_observations FROM $TABLE_CELL_TRANSITIONS " +
                "WHERE (from_identity=? OR to_identity=?) AND trusted_observations>0",
            arrayOf(cell.identityKey, cell.identityKey)
        ).use { c -> while (c.moveToNext()) trustedTransitions += c.getInt(0) }
        // 3.0 — El par actual se valida igual que el histórico antes de buscar su candidato: un
        // sentinel o un valor fuera de rango no es un par PCI/ARFCN nuevo. CellData no se toca (H8
        // sigue viendo el valor original).
        val currentPci = RadioChannels.physicalIdOrNull(cell.radioTech, cell.pci)
        val currentArfcn = RadioChannels.channelOrNull(cell.radioTech, cell.arfcn)
        val candidate = if (currentPci != null && currentArfcn != null &&
            currentPci !in knownPcisByArfcn[currentArfcn].orEmpty()) {
            var candidateLocated = 0
            val candidateArgs = arrayOf(
                cell.cellId, cell.mnc, cell.tac, cell.mcc, cell.radioTech.name,
                currentPci.toString(), currentArfcn.toString(),
                LOCAL_TRUST_RECONFIGURATION_HISTORY_LIKE, *threshold
            )
            val candidateWhere = "$COLUMN_CID=? AND $COLUMN_MNC=? AND $COLUMN_TAC=? AND $COLUMN_MCC=? " +
                "AND $COLUMN_RADIO=? AND $COLUMN_PCI=? AND $COLUMN_ARFCN=? AND $COLUMN_SCORE>=100 " +
                "AND $COLUMN_FAILED_H LIKE ? AND ${observedSince()} AND length($COLUMN_TIMESTAMP)>=10"
            val candidateTemporal = getDailyEvidenceSummary(candidateWhere, candidateArgs)
            readableDatabase.rawQuery(
                "SELECT $COLUMN_LAT,$COLUMN_LON FROM $TABLE_HISTORY WHERE $candidateWhere " +
                    "ORDER BY $NEWEST_FIRST LIMIT 500",
                candidateArgs
            ).use { c ->
                while (c.moveToNext()) {
                    if (!c.isNull(0) && !c.isNull(1)) candidateLocated++
                }
            }
            LocalRfReconfiguration(
                pci = currentPci,
                arfcn = currentArfcn,
                distinctDays = candidateTemporal.distinctDays,
                cappedObservations = candidateTemporal.cappedObservations,
                locatedObservations = candidateLocated,
                ageHours = candidateTemporal.ageHours,
                oldPairSeenRecently = recentCleanPcisByArfcn[currentArfcn].orEmpty().any { it != currentPci }
            )
        } else null
        return LocalCellTrustEvidence(
            cleanObservations = temporalSummary.observations,
            cappedCleanObservations = temporalSummary.cappedObservations,
            distinctDays = temporalSummary.distinctDays,
            ageHours = temporalSummary.ageHours,
            locatedObservations = located,
            knownPcis = establishedValues(pciCounts),
            knownArfcns = establishedValues(arfcnCounts),
            knownPcisByArfcn = knownPcisByArfcn,
            reconfigurationCandidate = candidate,
            rfObservations = rf,
            trustedTransitions = trustedTransitions
        )
    }

    /**
     * Evidencia agrupada por día local (el "día" sigue siendo el del texto local, a propósito).
     * 3.0 (#23) — Primer y último instante de cada día: el guardado cuando existe. Un día que
     * mezcla filas antiguas y nuevas (el de la actualización) toma el primero del texto antiguo,
     * que es anterior, y el último del instante nuevo.
     */
    private fun getDailyEvidenceSummary(
        whereClause: String,
        args: Array<String>
    ): com.alexisgordr.icdetector.core.DailyEvidenceSummary {
        val buckets = mutableListOf<com.alexisgordr.icdetector.core.DailyEvidenceBucket>()
        readableDatabase.rawQuery(
            "SELECT substr($COLUMN_TIMESTAMP,1,10),COUNT(*),MIN($COLUMN_TIMESTAMP),MAX($COLUMN_TIMESTAMP)," +
                "COUNT($COLUMN_OBSERVED_AT_MS),MIN($COLUMN_OBSERVED_AT_MS),MAX($COLUMN_OBSERVED_AT_MS) " +
                "FROM $TABLE_HISTORY WHERE $whereClause GROUP BY substr($COLUMN_TIMESTAMP,1,10)",
            args
        ).use { c ->
            while (c.moveToNext()) {
                val count = c.getInt(1)
                val withInstant = c.getInt(4)
                val legacyFirst = ObservationTime.parseLegacy(c.getString(2))
                val legacyLast = ObservationTime.parseLegacy(c.getString(3))
                val instantFirst = if (c.isNull(5)) null else c.getLong(5)
                val instantLast = if (c.isNull(6)) null else c.getLong(6)
                buckets += com.alexisgordr.icdetector.core.DailyEvidenceBucket(
                    observations = count,
                    firstTimestampMs = if (withInstant < count) legacyFirst else instantFirst,
                    lastTimestampMs = instantLast ?: legacyLast
                )
            }
        }
        return com.alexisgordr.icdetector.core.DailyEvidenceSummary.from(buckets)
    }

    /**
     * Huella RF (RSRQ/SINR) de una celda, derivada del historial propio (solo lectura). Lee solo
     * las filas donde rsrq/sinr no son NULL (datos a partir de la migración v7). Devuelve null si
     * no hay muestras suficientes — la firma "duerme" hasta acumular datos, evitando falsos
     * positivos tempranos. Conservadora por diseño (RSRQ/SINR son métricas ruidosas).
     */
    fun getCellRfFingerprint(
        cellId: String,
        mnc: String,
        tac: String,
        mcc: String,
        radio: RadioTech,
        minSamples: Int = 30,
        nearLocation: Location? = null,
        radiusMeters: Float = 1000f
    ): CellRfFingerprint? {
        val db = this.readableDatabase
        // 3.0 — Ventana de 90 días, frente a los 30 del baseline de potencia (getCellSignalBaseline):
        // RSRQ/SINR se miden en menos filas y necesitan más historia. El precio, asumido: tras una
        // reconfiguración de la celda, la huella arrastra valores antiguos hasta dos meses más que
        // la potencia.
        val ninetyDaysAgo = System.currentTimeMillis() - (90L * 24 * 60 * 60 * 1000)

        if (!hasMatureTrustedBaseline(cellId, mnc, tac, mcc, radio, ninetyDaysAgo)) return null

        // 3.2.0 — La zona se aplica en la consulta, antes del LIMIT, como en la línea base de
        // potencia. Antes se tomaban las 200 filas más recientes de la celda y DESPUÉS se filtraba
        // por distancia: con 200 filas recientes de casa, en cualquier otro sitio quedaban menos de
        // las necesarias y esta parte de H13 no se evaluaba allí. Las filas sin posición siguen
        // contando, igual que en isSampleInZone.
        val box = nearLocation?.let { GeoBox.around(it.latitude, it.longitude, radiusMeters.toDouble()) }
        val inZone = if (box == null) "" else
            "AND ($COLUMN_LAT IS NULL OR $COLUMN_LON IS NULL OR (${GeoBox.sql(COLUMN_LAT, COLUMN_LON)}))"

        val query = """
            SELECT $COLUMN_RSRQ, $COLUMN_SINR, $COLUMN_LAT, $COLUMN_LON
            FROM $TABLE_HISTORY
            WHERE $COLUMN_CID = ?
              AND $COLUMN_MNC = ?
              AND $COLUMN_TAC = ?
              AND $COLUMN_MCC = ?
              AND $COLUMN_RADIO = ?
              AND $COLUMN_RSRQ IS NOT NULL
              AND $COLUMN_SINR IS NOT NULL
              AND $COLUMN_SCORE >= ?
              AND ${StoredReasons.cleanSql(COLUMN_FAILED_H)}
              AND ${observedSince(strict = true)}
              AND $SETTLED_ROWS
              $inZone
            ORDER BY $NEWEST_FIRST
            LIMIT 200
        """.trimIndent()

        val rsrqs = mutableListOf<Int>()
        val sinrs = mutableListOf<Int>()
        db.rawQuery(
            query,
            arrayOf(cellId, mnc, tac, mcc, radio.name, TRUSTED_BASELINE_MIN_SCORE.toString(), *since(ninetyDaysAgo), *(box?.args() ?: emptyArray()))
        ).use { cursor ->
            if (cursor.moveToFirst()) {
                do {
                    val rsrq = cursor.getInt(0)
                    val sinr = cursor.getInt(1)
                    // Rangos físicos sensatos (descarta valores basura / no disponibles).
                    if (rsrq in -30..-1 && sinr in -20..40 && isSampleInZone(cursor, 2, 3, nearLocation, radiusMeters)) {
                        rsrqs.add(rsrq)
                        sinrs.add(sinr)
                    }
                } while (cursor.moveToNext())
            }
        }

        if (rsrqs.size < minSamples) return null

        fun meanStd(xs: List<Int>): Pair<Double, Double> {
            val m = xs.average()
            val v = xs.sumOf { (it - m) * (it - m) } / xs.size
            return m to sqrt(v)
        }
        val (rMean, rStd) = meanStd(rsrqs)
        val (sMean, sStd) = meanStd(sinrs)

        return CellRfFingerprint(
            sampleCount = rsrqs.size,
            rsrqMean = rMean,
            rsrqStd = rStd,
            sinrMean = sMean,
            sinrStd = sStd
        )
    }

    /**
     * ¿Esta muestra del historial pertenece a la "zona" actual? Se usa para acotar la huella RF
     * a un mismo emplazamiento (idea opcional del roadmap #5), necesario a partir de v2.1 porque
     * el muestreo periódico acumula muchísimas muestras del sitio donde más tiempo pasas y, sin
     * acotar, la media se desplazaría hacia ese sitio y la misma celda vista desde otro punto
     * podría parecer "incoherente" sin motivo.
     *
     * Reglas: sin ubicación de referencia -> se aceptan todas (comportamiento clásico). Una fila
     * SIN coordenadas se acepta (no se puede afirmar que sea de otra zona; excluirlas dejaría
     * fuera casi todas las muestras de interior, que son justo las que dan volumen). Una fila CON
     * coordenadas solo se acepta si está dentro del radio.
     */
    private fun isSampleInZone(
        cursor: Cursor,
        latIdx: Int,
        lonIdx: Int,
        nearLocation: Location?,
        radiusMeters: Float
    ): Boolean {
        if (nearLocation == null) return true
        if (cursor.isNull(latIdx) || cursor.isNull(lonIdx)) return true
        val results = FloatArray(1)
        Location.distanceBetween(
            nearLocation.latitude, nearLocation.longitude,
            cursor.getDouble(latIdx), cursor.getDouble(lonIdx), results
        )
        return results[0] <= radiusMeters
    }

    /**
     * H15 (lifecycle): estabilidad de identidad RF de una Cell ID. Cuenta cuántos valores
     * DISTINTOS de PCI y de ARFCN (no nulos) se han observado para esta identidad de celda
     * (CID+MNC+TAC+MCC) en los últimos 30 días, con el nº de apariciones de cada uno y el
     * total de observaciones. Una antena legítima mantiene PCI/ARFCN fijos; varios valores
     * para una misma Cell ID sugieren un clon reconfigurándose.
     *
     * A diferencia de getPreviousCellHistory, NO filtra por ubicación ni por recencia: aquí
     * interesa all el historial de la celda (incluidas reapariciones recientes y en el sitio
     * actual). Solo lectura; no toca esquema ni escritura.
     */
    // 3.0 (#7, O1) — Revisado: la consulta recorre solo las filas de ESTA celda en 30 días, por
    // el índice idx_cell_identity_radio (comprobado con EXPLAIN QUERY PLAN en
    // tools/check_sql_affinity.py); el único coste extra es ordenar esas filas. No se le pone un
    // LIMIT a propósito: cambiaría qué historia ve H15 y sería un corte de dataset sin necesidad.
    /**
     * Historial de PCI/ARFCN para H15. 3.0 — Devuelve **null si la lectura falla** en cualquier punto
     * (antes devolvía lo acumulado hasta la excepción como si fuera una lectura completa). Null es
     * "error de lectura": H15 se abstiene en ese ciclo. Un historial insuficiente sigue siendo un
     * resultado completo con pocas observaciones.
     */
    fun getCellRfStability(cellId: String, mnc: String, tac: String, mcc: String, radio: RadioTech): CellRfStability? = try {
        readCellRfStability(cellId, mnc, tac, mcc, radio)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private fun readCellRfStability(cellId: String, mnc: String, tac: String, mcc: String, radio: RadioTech): CellRfStability? {
        val db = this.readableDatabase
        val now = System.currentTimeMillis()
        val thirtyDaysAgo = now - (30L * 24 * 60 * 60 * 1000)
        val recentWindow = now - (48L * 60 * 60 * 1000)   // últimas 48 h

        // H15 necesita conservar su propio baseline después de disparar. Además de filas limpias,
        // admite las que llevan el motivo de H15, solo o junto a otros (ver h15EligibleSql): H15
        // solo lee PCI, ARFCN y tiempo, que otros motivos de la fila no alteran.
        val h15Pattern = StoredReasons.H15_ANY_LIKE
        val eligibleSql = StoredReasons.h15EligibleSql(COLUMN_SCORE, COLUMN_FAILED_H)
        val mature = db.rawQuery(
            "SELECT COUNT(*),COUNT(DISTINCT substr($COLUMN_TIMESTAMP,1,10)) FROM $TABLE_HISTORY " +
                "WHERE $COLUMN_CID=? AND $COLUMN_MNC=? AND $COLUMN_TAC=? AND $COLUMN_MCC=? " +
                "AND $COLUMN_RADIO=? AND ${observedSince()} AND $eligibleSql AND $SETTLED_ROWS",
            arrayOf(cellId, mnc, tac, mcc, radio.name, *since(thirtyDaysAgo),
                TRUSTED_BASELINE_MIN_SCORE.toString(), h15Pattern)
        ).use { it.moveToFirst() && it.getInt(0) >= TRUSTED_BASELINE_MIN_SAMPLES &&
            it.getInt(1) >= TRUSTED_BASELINE_MIN_DAYS }
        if (!mature) {
            return CellRfStability(0, emptyList(), emptyList())
        }

        val query = """
            SELECT $COLUMN_PCI, $COLUMN_ARFCN, $COLUMN_TIMESTAMP, $COLUMN_OBSERVED_AT_MS
            FROM $TABLE_HISTORY
            WHERE $COLUMN_CID = ?
              AND $COLUMN_MNC = ?
              AND $COLUMN_TAC = ?
              AND $COLUMN_MCC = ?
              AND $COLUMN_RADIO = ?
              AND $eligibleSql
              AND ${observedSince(strict = true)}
              AND $SETTLED_ROWS
            ORDER BY ${ObservationTime.orderAscending(COLUMN_OBSERVED_AT_MS, COLUMN_TIMESTAMP, COLUMN_ID)}
        """.trimIndent()

        val cursor = db.rawQuery(
            query,
            arrayOf(cellId, mnc, tac, mcc, radio.name,
                TRUSTED_BASELINE_MIN_SCORE.toString(), h15Pattern, *since(thirtyDaysAgo))
        )
        val stability = cursor.use {
            RfStabilityAccumulator.readComplete(radio, recentWindow) { acc ->
                if (cursor.moveToFirst()) {
                    val pciIdx = cursor.getColumnIndexOrThrow(COLUMN_PCI)
                    val arfcnIdx = cursor.getColumnIndexOrThrow(COLUMN_ARFCN)
                    val tsIdx = cursor.getColumnIndexOrThrow(COLUMN_TIMESTAMP)
                    val observedIdx = cursor.getColumnIndexOrThrow(COLUMN_OBSERVED_AT_MS)
                    do {
                        acc.add(
                            rawPci = if (cursor.isNull(pciIdx)) null else cursor.getInt(pciIdx),
                            rawArfcn = if (cursor.isNull(arfcnIdx)) null else cursor.getInt(arfcnIdx),
                            timestamp = cursor.getString(tsIdx),
                            observedAtMs = if (cursor.isNull(observedIdx)) null else cursor.getLong(observedIdx)
                        )
                    } while (cursor.moveToNext())
                }
            }
        } ?: return null
        val shared = readPciSharedWithSiblings(cellId, mnc, mcc, radio, stability, recentWindow)
        return if (shared.isEmpty()) stability else stability.copy(pciSharedWithSiblings = shared)
    }

    /**
     * 3.1.8 — PCI recientes de esta celda que el módem atribuye también, en la misma portadora, a otro
     * sector del mismo eNodeB en las últimas 48 h (ver [SiblingPciSharing]). Solo LTE. Lee las filas
     * recientes del operador con esos PCI (cualquier puntuación: es la atribución del módem, no un
     * baseline) y filtra el eNodeB fuera de SQL. Un fallo aquí se propaga: H15 se abstiene.
     */
    private fun readPciSharedWithSiblings(
        cellId: String, mnc: String, mcc: String, radio: RadioTech,
        stability: CellRfStability, recentWindow: Long
    ): Map<Int, Set<Int>> {
        if (radio != RadioTech.LTE || com.alexisgordr.icdetector.core.LteSite.enodeB(cellId) == null) return emptyMap()
        val recent = SiblingPciSharing.recentPairs(stability)
        val pcis = recent.values.flatten().distinct()
        if (pcis.isEmpty()) return emptyMap()
        val placeholders = pcis.joinToString(",") { "?" }
        val rows = ArrayList<SiblingPciSharing.Row>()
        this.readableDatabase.rawQuery(
            "SELECT DISTINCT $COLUMN_CID, $COLUMN_PCI, $COLUMN_ARFCN FROM $TABLE_HISTORY " +
                "WHERE $COLUMN_MNC=? AND $COLUMN_MCC=? AND $COLUMN_RADIO=? AND $COLUMN_CID<>? " +
                "AND $COLUMN_PCI IN ($placeholders) AND ${observedSince(strict = true)} AND $SETTLED_ROWS",
            arrayOf(mnc, mcc, radio.name, cellId, *pcis.map { it.toString() }.toTypedArray(), *since(recentWindow))
        ).use { c ->
            while (c.moveToNext()) {
                rows += SiblingPciSharing.Row(
                    cellId = c.getString(0) ?: continue,
                    pci = if (c.isNull(1)) null else c.getInt(1),
                    arfcn = if (c.isNull(2)) null else c.getInt(2)
                )
            }
        }
        return SiblingPciSharing.compute(cellId, radio, recent, rows)
    }
}
