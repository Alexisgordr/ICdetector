package com.alexisgordr.icdetector.forensics

import android.location.Location
import android.os.Build
import android.os.SystemClock
import com.alexisgordr.icdetector.core.CollectionHealth
import com.alexisgordr.icdetector.core.ForensicCasePolicy
import com.alexisgordr.icdetector.models.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.util.ArrayDeque

interface ForensicStore {
    fun createForensicCase(cell: CellData, origin: ForensicCaseOrigin): Long

    /**
     * Devuelve el rowId insertado, o **-1** si la escritura falló.
     *
     * v2.8.0 — Antes no devolvía nada. `SQLiteDatabase.insert()` no lanza: captura el disco lleno,
     * el bloqueo y la violación de clave ajena, y devuelve -1. Sin valor de retorno, una captura
     * forense podía no guardar ni una muestra sin que nadie se enterara — el mismo fallo silencioso
     * que [CollectionHealth] arregló para el historial.
     */
    fun insertForensicSample(caseId: Long, wall: Long, elapsed: Long, event: String, json: String): Long

    fun updateForensicCaseProgress(caseId: Long, cell: CellData)
    fun setForensicCaseState(caseId: Long, state: ForensicCaseState)
    fun finishForensicCase(caseId: Long, state: ForensicCaseState)
    fun promoteForensicCase(caseId: Long)

    /**
     * ¿Existe ya algún caso forense con al menos una muestra para [identity], creado a partir de
     * [sinceWallMs]?
     *
     * v2.8.0 — Deduplicación persistente de [TrustContradictionSignal.ON_START]. El rastreador en
     * memoria se vacía en cada arranque, así que sin una pregunta a disco un servicio que se
     * reinicia con frecuencia abriría un caso por arranque para la misma celda.
     */
    fun hasRecentForensicCaseFor(identity: String, sinceWallMs: Long): Boolean
}

/** Observador pasivo: copia ciclos del detector, pero nunca participa en su decisión. */
class ForensicRecorder(
    private val db: ForensicStore,
    private val wallClock: () -> Long = System::currentTimeMillis,
    private val elapsedClock: () -> Long = SystemClock::elapsedRealtime,
    /** Se invoca solo cuando el estado visible cambia: true = escritura forense rota, false = recuperada. */
    private val onStorageHealthChange: (Boolean) -> Unit = {}
) {
    companion object {
        const val PRE_WINDOW_MS = 60_000L
        const val POST_WINDOW_MS = 60_000L
        const val MAX_CASE_MS = 30L * 60_000L
        const val MAX_BUFFER_SAMPLES = 180

        /**
         * Ventana de deduplicación de los casos abiertos por [TrustContradictionSignal.ON_START].
         *
         * Una celda cuyo perfil guardado quedó contradicho lo sigue estando en el arranque
         * siguiente, y en el siguiente. Un caso al día por identidad documenta el hecho sin
         * convertir un reinicio en una avalancha de paquetes idénticos de 6-10 KB por muestra.
         */
        const val ON_START_DEDUP_MS = 24L * 60 * 60 * 1000

        /**
         * 3.2.1 — Event of the sample that opens an observation case for a signal under test
         * (same cell under another TAC, known cell at another bandwidth). The terminal line that
         * says which one travels in the sample's logs. Same kind of case as Stable-Site's:
         * `ICD-OBS`, silent, score-neutral, 60 s before and 60 s after.
         */
        const val IDENTITY_SHADOW_EVENT = "IDENTITY_SIGNAL_UNDER_TEST"

        /** Value of `caseOpenedBy` in the sample that opens a case for a signal under test. */
        const val CASE_OPENED_BY_SIGNAL_UNDER_TEST = com.alexisgordr.icdetector.storage.ForensicDedupSql.OPENED_BY_SIGNAL_UNDER_TEST

        /**
         * At most one such case per signal (its own cell and kind) and hour: a visit repeated every
         * minute is one case. Kept in memory: after a restart the same signal may open a case again,
         * which is better than a stored case of another kind silencing it.
         */
        const val IDENTITY_SHADOW_DEDUP_MS = 60L * 60 * 1000
    }

    private data class Buffered(val wall: Long, val elapsed: Long, val event: String, val json: String)
    private val mutex = Mutex()
    /** Misma lógica que la salud del historial: 3 fallos seguidos antes de declararlo roto. */
    private val storageHealth = CollectionHealth()

    /** True cuando la escritura de muestras forenses lleva fallando lo suficiente como para avisar. */
    val isStorageFailing: Boolean get() = storageHealth.isFailing
    private val buffer = ArrayDeque<Buffered>()
    private var caseId: Long? = null
    private var caseStartedElapsed = 0L
    private var postCaptureUntil = 0L
    private var lastPhase = 0
    private var activeOrigin: ForensicCaseOrigin? = null
    // v2.3.3 — Identidad cuyo caso se cerró por tiempo agotado. Ver ForensicCasePolicy.
    private var lockedIdentity: String? = null

    /**
     * v2.10.10 — "Borrar historial" con el servicio activo. Sin esto el grabador conservaba el ID
     * de un caso ya borrado (las muestras siguientes fallaban por la clave ajena y acababa
     * avisando de "captura forense degradada") y el prebúfer podía volcar observaciones de antes
     * del borrado en un caso posterior. Se olvida todo el estado del episodio.
     */
    suspend fun reset() = mutex.withLock {
        buffer.clear()
        caseId = null
        caseStartedElapsed = 0L
        postCaptureUntil = 0L
        lastPhase = 0
        activeOrigin = null
        lockedIdentity = null
        identityRecordedAt.clear()
    }

    /** 3.2.1 — When each signal under test (cell + kind) last went into a case; monotonic ms. */
    private val identityRecordedAt = HashMap<String, Long>()

    /** The cell and kind of each signal; with no evidence (an older caller), the cell of this cycle. */
    private fun identityKeys(evidence: List<com.alexisgordr.icdetector.core.IdentitySignalEvidence>, active: CellData): List<String> =
        if (evidence.isEmpty()) listOf(active.identityKey)
        else evidence.map { e ->
            listOf(e.cell.mcc, e.cell.mnc, e.cell.tac, e.cell.cellId, e.cell.radio, e.kind.name).joinToString("-")
        }

    /** True when some signal of this cycle has not gone into a case within [IDENTITY_SHADOW_DEDUP_MS]. */
    private fun identitySignalDue(keys: List<String>, elapsed: Long): Boolean {
        identityRecordedAt.entries.removeAll { elapsed - it.value >= IDENTITY_SHADOW_DEDUP_MS || it.value > elapsed }
        return keys.any { it !in identityRecordedAt }
    }

    suspend fun observe(
        active: CellData,
        neighbors: List<CellData>,
        location: Location?,
        logs: List<String>,
        trustContradictionTransition: TrustContradictionSignal = TrustContradictionSignal.NONE,
        /**
         * 3.2.1 — What backs a signal under test, stored in this sample as `identitySignals`:
         * the case explains itself even after the history it was judged against has been pruned.
         */
        identityEvidence: List<com.alexisgordr.icdetector.core.IdentitySignalEvidence> = emptyList()
    ) = mutex.withLock {
        val wall = wallClock()
        val elapsed = elapsedClock()
        val phase = active.temporalProgress.phase
        val contradictionEvent = when (trustContradictionTransition) {
            TrustContradictionSignal.TRANSITION -> "TRUST_CONTRADICTION"
            TrustContradictionSignal.ON_START -> "TRUST_CONTRADICTION_ON_START"
            TrustContradictionSignal.SITE_NOVELTY -> "STABLE_SITE_NEW_SERVING"
            TrustContradictionSignal.IDENTITY_SHADOW -> IDENTITY_SHADOW_EVENT
            TrustContradictionSignal.NONE -> null
        }
        // What the detector itself did in this cycle, if anything.
        val engineEvent: String? = when {
            phase > 0 && lastPhase == 0 -> "ANOMALY_STARTED"
            phase > lastPhase -> if (phase >= active.temporalProgress.required) "CONFIRMED" else "PHASE_CHANGED"
            phase == 0 && lastPhase > 0 -> "RECOVERY_STARTED"
            else -> null
        }
        val event = when {
            // 3.2.1 — A signal under test never renames what the detector did: ANOMALY_STARTED,
            // CONFIRMED, PHASE_CHANGED and RECOVERY_STARTED stay in the timeline, and the signal is
            // in `identitySignals` of the same sample. It names the sample only when nothing else does.
            trustContradictionTransition == TrustContradictionSignal.IDENTITY_SHADOW -> engineEvent ?: IDENTITY_SHADOW_EVENT
            // The three earlier signals keep their names, as before 3.2.1.
            contradictionEvent != null && phase > 0 && lastPhase == 0 -> "${contradictionEvent}_AND_ANOMALY_STARTED"
            contradictionEvent != null -> contradictionEvent
            else -> engineEvent ?: "OBSERVATION"
        }
        val normalCaseRequested = ForensicCasePolicy.shouldOpenCase(
            phase, caseId != null, lockedIdentity, active.identityKey
        )
        // TRANSITION es un flanco observado en vivo: solo puede ocurrir una vez por cambio de
        // estado, así que no necesita más guarda. ON_START se repite en cada arranque mientras la
        // celda siga contradicha, y por eso pregunta a disco antes de abrir nada.
        val silentCaseRequested = !normalCaseRequested && caseId == null &&
            when (trustContradictionTransition) {
                TrustContradictionSignal.TRANSITION -> true
                TrustContradictionSignal.ON_START ->
                    !db.hasRecentForensicCaseFor(active.identityKey, wall - ON_START_DEDUP_MS)
                TrustContradictionSignal.SITE_NOVELTY ->
                    !db.hasRecentForensicCaseFor(active.identityKey, wall - ON_START_DEDUP_MS)
                // 3.2.1 — Una señal en pruebas: un caso por celda de la SEÑAL y hora como mucho.
                // No se pregunta por la celda de este ciclo, que puede ser ya otra (la lectura
                // que vio la señal pudo descartarse), ni se pregunta a disco: un caso anterior de
                // esta celda por otro motivo no debe impedir grabar esta señal.
                TrustContradictionSignal.IDENTITY_SHADOW -> identitySignalDue(identityKeys(identityEvidence, active), elapsed)
                TrustContradictionSignal.NONE -> false
            }
        // 3.2.1 — Why this case opens is written in the sample that opens it, apart from its event
        // name: the event keeps saying what the detector did, and the minute before can hold events
        // of other cells. "Is there a recent case of this cell?" reads this mark (ForensicDedupSql).
        val openedBySignalUnderTest = silentCaseRequested &&
            trustContradictionTransition == TrustContradictionSignal.IDENTITY_SHADOW
        val payload = payload(
            active, neighbors, location, logs, identityEvidence, wall, elapsed,
            caseOpenedBy = if (openedBySignalUnderTest) CASE_OPENED_BY_SIGNAL_UNDER_TEST else null
        )
        val sample = Buffered(wall, elapsed, event, payload)
        buffer.addLast(sample)
        // elapsedRealtime es monotónico: un ajuste manual/NTP de la hora no vacía ni congela el
        // prebuffer. El acceso seguro elimina además el aviso nullable de peekFirst() en Kotlin.
        while (
            buffer.size > MAX_BUFFER_SAMPLES ||
            (buffer.peekFirst()?.let { elapsed - it.elapsed > PRE_WINDOW_MS } == true)
        ) {
            buffer.removeFirst()
        }

        // True only when THIS cycle's sample, the one that carries the evidence, reached the disk.
        var sampleStored = false
        if (normalCaseRequested || silentCaseRequested) {
            val origin = if (normalCaseRequested) ForensicCaseOrigin.ALARM else ForensicCaseOrigin.TRUST_CONTRADICTION
            val newCaseId = db.createForensicCase(active, origin)
            caseId = newCaseId
            activeOrigin = origin
            caseStartedElapsed = elapsed
            buffer.forEach {
                val rowId = db.insertForensicSample(newCaseId, it.wall, it.elapsed, it.event, it.json)
                noteWrite(rowId, wall)
                if (it === sample && rowId != -1L) sampleStored = true
            }
            if (origin == ForensicCaseOrigin.TRUST_CONTRADICTION) {
                postCaptureUntil = elapsed + POST_WINDOW_MS
                db.setForensicCaseState(newCaseId, ForensicCaseState.POST_CAPTURE)
            }
        } else {
            caseId?.let {
                val rowId = db.insertForensicSample(it, wall, elapsed, event, payload)
                noteWrite(rowId, wall)
                sampleStored = rowId != -1L
            }
        }
        // 3.2.1 — A signal under test counts as recorded only once its sample is on disk (a failed
        // write must not silence the next visit), and whichever signal named the cycle: evidence
        // stored in a Stable-Site or trust-contradiction sample is recorded evidence too.
        if (sampleStored && (identityEvidence.isNotEmpty() || trustContradictionTransition == TrustContradictionSignal.IDENTITY_SHADOW)) {
            identityKeys(identityEvidence, active).forEach { identityRecordedAt[it] = elapsed }
        }

        var closedByTimeout = false
        val activeCaseId = caseId
        if (activeCaseId != null) {
            db.updateForensicCaseProgress(activeCaseId, active)
            if (phase > 0 && activeOrigin == ForensicCaseOrigin.TRUST_CONTRADICTION) {
                // The normal detector has now started a real episode. Reuse and promote the
                // observation case so its prebuffer is preserved without creating a duplicate.
                db.promoteForensicCase(activeCaseId)
                activeOrigin = ForensicCaseOrigin.ALARM
                postCaptureUntil = 0L
                db.setForensicCaseState(activeCaseId, ForensicCaseState.CAPTURING)
            }
            if (phase > 0 && postCaptureUntil > 0L) {
                // Una recaída dentro de la ventana posterior pertenece al mismo episodio.
                postCaptureUntil = 0L
                db.setForensicCaseState(activeCaseId, ForensicCaseState.CAPTURING)
            }
            if (phase == 0 && lastPhase > 0) {
                postCaptureUntil = elapsed + POST_WINDOW_MS
                db.setForensicCaseState(activeCaseId, ForensicCaseState.POST_CAPTURE)
            }
            val timedOut = elapsed - caseStartedElapsed >= MAX_CASE_MS
            val postComplete = postCaptureUntil > 0L && elapsed >= postCaptureUntil
            if (timedOut || postComplete) {
                db.finishForensicCase(activeCaseId, if (timedOut) ForensicCaseState.INTERRUPTED else ForensicCaseState.READY)
                caseId = null
                activeOrigin = null
                postCaptureUntil = 0L
                caseStartedElapsed = 0L
                closedByTimeout = timedOut
            }
        }
        lockedIdentity = ForensicCasePolicy.nextLock(lockedIdentity, active.identityKey, phase, closedByTimeout)
        lastPhase = phase
    }

    /**
     * Contabiliza el resultado de un `insert`. -1 es un fallo; tres seguidos declaran rota la
     * escritura forense y lo notifican una sola vez, no en cada ciclo.
     */
    private fun noteWrite(rowId: Long, wall: Long) {
        if (storageHealth.noteWrite(rowId, wall)) onStorageHealthChange(storageHealth.isFailing)
    }

    private fun payload(
        active: CellData, neighbors: List<CellData>, loc: Location?, logs: List<String>,
        identityEvidence: List<com.alexisgordr.icdetector.core.IdentitySignalEvidence> = emptyList(),
        storedAtWallMs: Long? = null,
        storedAtElapsedMs: Long? = null,
        caseOpenedBy: String? = null
    ): String {
        fun cellJson(c: CellData) = JSONObject().apply {
            put("registered", c.isRegistered); put("identity", c.identityKey)
            put("mcc", c.mcc); put("mnc", c.mnc); put("tac", c.tac); put("cid", c.cellId)
            put("radio", c.radioTech.name); put("networkType", c.networkType); put("dbm", c.dbm)
            put("pci", c.pci ?: JSONObject.NULL); put("arfcn", c.arfcn ?: JSONObject.NULL)
            put("band", c.band ?: JSONObject.NULL); put("rsrq", c.rsrq ?: JSONObject.NULL)
            put("sinr", c.sinr ?: JSONObject.NULL); put("ta", c.timingAdvance ?: JSONObject.NULL)
            put("taUnit", c.timingAdvanceUnit.name)
            // v2.10.4 — Contexto de radio (solo recolección).
            put("connectionState", c.connectionState.name)
            put("bandwidthKhz", c.bandwidthKhz ?: JSONObject.NULL)
            put("bands", JSONArray().apply { c.bands.forEach { put(it) } })
            put("csgIndicator", c.csg?.indicator ?: JSONObject.NULL)
            if (c.secondaryCarriers.isNotEmpty()) {
                put("secondaryCarriers", JSONArray().apply {
                    c.secondaryCarriers.forEach { carrier -> put(carrier.compact) }
                })
            }
        }
        return JSONObject().apply {
            put("schemaVersion", 1); put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
            // 3.2.1 — Solo en la muestra que abre un caso por una señal en pruebas.
            if (caseOpenedBy != null) put("caseOpenedBy", caseOpenedBy)
            // 3.2.1 — Solo en la muestra que lo vio; ausente en todas las demás.
            if (identityEvidence.isNotEmpty()) {
                put("identitySignals", JSONArray().apply {
                    identityEvidence.forEach { e -> put(JSONObject().apply { e.fields(storedAtWallMs, storedAtElapsedMs).forEach { (k, v) -> put(k, v) } }) }
                })
            }
            put("android", Build.VERSION.RELEASE); put("serving", cellJson(active))
            put("neighbors", JSONArray().apply { neighbors.forEach { put(cellJson(it)) } })
            put("gps", if (loc == null) JSONObject.NULL else JSONObject().apply {
                put("lat", loc.latitude); put("lon", loc.longitude); put("accuracyM", loc.accuracy)
            })
            // 3.1.0 — Sin "latencyState": la sonda de latencia se retiró (H12).
            put("phase", active.temporalProgress.phase)
            put("requiredPhases", active.temporalProgress.required); put("score", active.securityScore)
            put("anomalyConfidence", active.anomalyConfidence); put("verified", active.verified.name)
            put("reason", active.suspiciousReason ?: "")
            // 3.0 (corte de campaña) — Aviso de calidad de dato (H8), aparte del motivo de sospecha.
            put("dataQualityReason", active.dataQualityReason ?: JSONObject.NULL)
            put("localTrust", JSONObject().apply {
                put("state", active.localCellTrust.state.name)
                put("confidencePercent", active.localCellTrust.confidencePercent)
                put("contradictions", JSONArray(active.localCellTrust.contradictions.toList()))
            })
            put("stableSite", JSONObject().apply {
                val s = active.stableSiteDecision
                put("siteKey", s.siteKey ?: JSONObject.NULL); put("featureState", s.featureState.name)
                put("novelty", s.novelty.name); put("wouldTrigger", s.wouldTrigger)
                put("enforced", s.enforced); put("reason", s.reason)
                put("staticDurationSeconds", s.evidence?.motion?.durationSeconds ?: 0)
                put("locationAccuracyM", s.evidence?.motion?.accuracyM ?: JSONObject.NULL)
                put("servingDays", s.evidence?.currentServingDays ?: 0)
                put("neighbourDays", s.evidence?.currentNeighbourDays ?: 0)
            })
            // Con los motivos de abstención del CSV (`H3=NOT_EVALUATED(roaming)`, `H1=...(csg)`).
            put("heuristics", active.heuristicReport.snapshot())
            put("diagnostics", JSONArray().apply { active.heuristicDiagnostics.forEach { d ->
                put(JSONObject().apply { put("id", d.id); put("name", d.name); put("status", d.status.name); put("explanation", d.explanation) })
            } })
            put("capabilities", JSONObject().apply {
                put("timingAdvance", active.timingAdvance != null); put("rsrq", active.rsrq != null)
                put("sinr", active.sinr != null); put("arfcn", active.arfcn != null); put("gps", loc != null)
                put("hardwareCiphering", active.heuristicReport.hardwareCipheringAvailable)
            })
            put("logs", JSONArray(logs.takeLast(40)))
        }.toString()
    }
}
