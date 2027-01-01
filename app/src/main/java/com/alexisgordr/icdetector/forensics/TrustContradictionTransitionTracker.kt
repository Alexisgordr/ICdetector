package com.alexisgordr.icdetector.forensics

import com.alexisgordr.icdetector.models.CellData
import com.alexisgordr.icdetector.models.LocalCellTrustState
import com.alexisgordr.icdetector.models.identityKey

/**
 * Qué clase de contradicción de confianza acaba de observarse para una identidad completa.
 *
 * v2.8.0 — Antes esto era un simple `Boolean` y solo podía valer `true` cuando el proceso había
 * visto la identidad en ESTABLISHED **en esta ejecución**. Esa condición deja un punto ciego real:
 * el mapa vive en memoria, así que un reinicio del servicio (reinicio del móvil, OTA, muerte del
 * proceso por memoria) lo vacía. Si el servicio arranca con la celda ya en CHANGED y contradicha,
 * no hay transición que observar y el caso forense no se abre nunca — justo en el escenario en el
 * que más interesa: el atacante ya estaba ahí antes de que la app volviera.
 *
 * [ON_START] nombra exactamente ese caso: primera observación de esta identidad en este proceso y
 * ya viene contradicha. Es una señal más débil que [TRANSITION] (no hemos visto el flanco con
 * nuestros propios ojos, nos fiamos del perfil guardado en disco), y por eso el grabador la
 * deduplica por identidad con una ventana de 24 h contra la base de datos — ver [ForensicRecorder].
 */
enum class TrustContradictionSignal {
    /** Nada que registrar. */
    NONE,

    /** Flanco ESTABLISHED -> CHANGED observado en vivo, con contradicciones. */
    TRANSITION,

    /** Primera observación de la identidad en este proceso, ya en CHANGED y con contradicciones. */
    ON_START,

    /** Silent stable-site novelty hold; observational and score-neutral. */
    SITE_NOVELTY,

    /**
     * 3.2.1 — A signal under test saw something (IdentityConsistencyShadow) and the user has turned
     * on "Notify signals under test". Observational and score-neutral, like [SITE_NOVELTY].
     */
    IDENTITY_SHADOW
}

/**
 * Detects an actual ESTABLISHED -> CHANGED transition for one complete cell identity.
 * It is observational only: it never mutates [CellData] or feeds a result back into detection.
 */
class TrustContradictionTransitionTracker(private val maxIdentities: Int = 500) {
    /**
     * 3.0 (#7, B5) — Orden de ACCESO (LRU), no de inserción. Con el orden de inserción, la celda
     * que se ve a diario (la de casa) era de las primeras en entrar y, en un día con muchas celdas,
     * la primera en salir aunque se acabara de ver; si después cambiaba de estado se registraba como
     * [TrustContradictionSignal.ON_START] en vez de [TrustContradictionSignal.TRANSITION]. Ahora sale
     * la identidad que lleva más tiempo sin verse.
     */
    private val previousStates = LinkedHashMap<String, LocalCellTrustState>(16, 0.75f, true)

    fun observe(cell: CellData): TrustContradictionSignal {
        val identity = cell.identityKey
        val previous = previousStates.put(identity, cell.localCellTrust.state)
        while (previousStates.size > maxIdentities) {
            previousStates.remove(previousStates.keys.first())
        }
        val contradicted = cell.localCellTrust.state == LocalCellTrustState.CHANGED &&
            cell.localCellTrust.contradictions.isNotEmpty()
        if (!contradicted) return TrustContradictionSignal.NONE
        return when (previous) {
            LocalCellTrustState.ESTABLISHED -> TrustContradictionSignal.TRANSITION
            // Sin estado previo: o el proceso acaba de arrancar, o es la primera vez que vemos
            // esta identidad, o fue desalojada del mapa por el tope de [maxIdentities].
            null -> TrustContradictionSignal.ON_START
            else -> TrustContradictionSignal.NONE
        }
    }
}

/**
 * 3.2.1 — Which observation signal a published cycle hands to the forensic recorder. One per
 * cycle, in this order: a live trust contradiction (real RF evidence) first, then the Stable-Site
 * hold, then a signal under test. None of them reaches the detector.
 */
object ObservationCaseSignal {
    fun choose(
        liveTrustContradiction: TrustContradictionSignal,
        stableSiteEnforced: Boolean,
        identityShadowPending: Boolean
    ): TrustContradictionSignal = when {
        liveTrustContradiction != TrustContradictionSignal.NONE -> liveTrustContradiction
        stableSiteEnforced -> TrustContradictionSignal.SITE_NOVELTY
        identityShadowPending -> TrustContradictionSignal.IDENTITY_SHADOW
        else -> TrustContradictionSignal.NONE
    }
}
