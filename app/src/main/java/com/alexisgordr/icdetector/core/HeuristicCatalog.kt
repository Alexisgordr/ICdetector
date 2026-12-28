package com.alexisgordr.icdetector.core

import com.alexisgordr.icdetector.core.BayesianScorer.Group as G
import com.alexisgordr.icdetector.core.ThreatEpisodeTracker.Family
import com.alexisgordr.icdetector.models.HeuristicReport
import com.alexisgordr.icdetector.models.HeuristicStatus

/**
 * 3.0 (#7, O2) — Lista canónica de las reglas (16 hasta 3.0; H17, en sombra, desde 3.1.0).
 *
 * Hasta 2.10.x cada regla vivía con tres nombres en tres sitios: su id en [HeuristicReport]
 * (`H5`), su clave en [BayesianScorer] (`tacDev`) y su familia en [ThreatEpisodeTracker]
 * (IDENTITY). Nada obligaba a que coincidieran: una regla nueva sin peso caía en silencio a un
 * LR de 1,0, o sin familia no contaba para los episodios. Aquí cada regla declara las tres cosas
 * una sola vez; [ThreatEpisodeTracker] la usa directamente y HeuristicCatalogTest comprueba que
 * el informe, el scorer y el analizador coinciden con ella.
 *
 * 3.2.0 (#44) — El grupo del scorer decide también la PUNTUACIÓN: dentro de un grupo solo resta la
 * penalización más alta ([ScoreModel]), y cada regla declara lo máximo que puede restar
 * ([maxPenalty]). Hasta 3.1.8 la puntuación restaba cada regla por separado.
 *
 * 3.0 (fase 4) — Cada regla declara también su GRUPO del scorer ([scorerGroup]): dentro de un grupo
 * solo cuenta la LR más alta. Familia de episodio y grupo responden a preguntas distintas y en tres
 * reglas no coinciden a propósito ([familyDiffersFromScorer] dice por qué):
 *  - H6: el scorer la agrupa con la dominancia RF (TA ≤ 100 m con señal ≥ -60 dBm es la misma señal
 *    fuerte que H2/H7); el episodio la sigue contando como MOVILIDAD (proximidad al emisor).
 *  - H14: el scorer la agrupa con la dominancia RF (exige celda nueva fuerte, absorbida por H2 si
 *    coinciden); el episodio la cuenta como MOVILIDAD (cambio de banda en un cambio de celda).
 *  - H15: el scorer la agrupa con H11 (identidad RF inconsistente de la misma Cell ID); el episodio
 *    la cuenta como IDENTIDAD.
 * ThreatEpisodeTracker ya advierte que dos familias son dos reglas, no dos hechos independientes:
 * con H11 + H15 el episodio ve dos familias aunque el scorer las trate como un solo fenómeno. Cambiar
 * las familias movería las alarmas; eso es otra decisión.
 */
enum class HeuristicCatalog(
    val id: String,
    /** Clave con la que ThreatAnalyzer la entrega a BayesianScorer cuando falla. */
    val scorerKey: String,
    val episodeFamily: Family,
    /** Grupo de correlación en BayesianScorer (HeuristicCatalogTest lo compara con el real). */
    val scorerGroup: BayesianScorer.Group,
    /** Por qué la familia de episodio no corresponde al grupo del scorer; null si corresponden. */
    val familyDiffersFromScorer: String?,
    private val statusOf: (HeuristicReport) -> HeuristicStatus,
    /**
     * 3.1.8 — Fuerza de la regla para abrir un episodio multiseñal (ver ThreatEpisodeTracker). WEAK:
     * peso bajo y propensa a limitaciones del módem; no puede ser por sí sola la segunda familia.
     */
    val episodeStrength: EpisodeStrength = EpisodeStrength.STRONG,
    /**
     * 3.2.0 (#44) — Lo máximo que la regla puede restar a la puntuación. ThreatAnalyzer no resta
     * más que esto (es el tope de H11), y HeuristicCatalogTest comprueba que ninguna regla, y por
     * tanto ningún grupo, pueda bajar sola la puntuación del umbral (ver [ScoreModel]). 0 = no resta.
     */
    val maxPenalty: Int = 0
) {
    // 3.1.8 — H1 y H4 son WEAK para los episodios: H1 falla con módems que no dan vecinas y H4 con
    // MVNO y fronteras; con LR de 3,5 y 2,0 no bastan para que una segunda familia abra un episodio.
    ISOLATED_CELL("H1", "isolated", Family.RF_DOMINANCE, G.RF_DOMINANCE, null, { it.isolatedCell }, EpisodeStrength.WEAK, maxPenalty = 15),
    POWER_JUMP("H2", "powerJump", Family.RF_DOMINANCE, G.RF_DOMINANCE, null, { it.powerJump }, maxPenalty = 20),
    // 3.0 (corte de campaña) — H3 compara el MCC de la servidora con el de la SIM (no con las vecinas), con
    // roaming y frontera como abstención: ver MccConsistencyRule. Mismo peso y misma familia.
    MCC_CONSISTENCY("H3", "mccMismatch", Family.IDENTITY, G.INDEPENDENT, null, { it.mccConsistency }, maxPenalty = 30),
    MNC_COUNT("H4", "mncCount", Family.IDENTITY, G.WEAK_IDENTITY, null, { it.mncCount }, EpisodeStrength.WEAK, maxPenalty = 15),
    TAC_DEVIATION("H5", "tacDev", Family.IDENTITY, G.WEAK_IDENTITY, null, { it.tacDeviation }, maxPenalty = 20),
    TA_DISTANCE("H6", "taDistance", Family.MOBILITY, G.RF_DOMINANCE,
        "Proximidad: para el scorer es la misma señal dominante que H2/H7; para el episodio, movilidad.", { it.taDistance }, maxPenalty = 15),
    GHOST_NEIGHBORS("H7", "ghostCells", Family.RF_DOMINANCE, G.RF_DOMINANCE, null, { it.ghostNeighbors }, maxPenalty = 25),
    // 3.0 (corte de campaña) — Aviso de calidad de dato: ni peso en el scorer ni familia de episodio.
    ARFCN_SANITY("H8", "arfcn", Family.DATA_QUALITY, G.NOT_SCORED, null, { it.arfcnSanity }),
    // 3.0 (corte de campaña) — Reservada: Android no expone el estado de cifrado a una app sin privilegios,
    // así que H9 es siempre N/A. Conserva id y posición (CSV, numeración), sin peso ni familia.
    HARDWARE_CIPHERING("H9", "ciphering", Family.UNAVAILABLE, G.NOT_SCORED, null, { it.hardwareCiphering }),
    PING_PONG("H10", "pingPong", Family.MOBILITY, G.MOBILITY, null, { it.pingPong }, maxPenalty = 25),
    MOBILE_CELL_ID("H11", "h11", Family.MOBILITY, G.MOBILITY, null, { it.mobileCellId }, maxPenalty = 30),
    // Retirada en 3.1.0 — La correlación latencia + RF necesitaba salir a Internet. Conserva id y
    // posición (CSV, numeración): siempre N/A, sin peso ni familia, como H9.
    LATENCY_CORRELATION("H12", "latency", Family.UNAVAILABLE, G.NOT_SCORED, null, { it.latencyCorrelation }),
    SIGNAL_BASELINE("H13", "signalBaseline", Family.RF_DOMINANCE, G.RF_DOMINANCE, null, { it.signalBaseline }, maxPenalty = 25),
    BAND_DOWNGRADE("H14", "bandDowngrade", Family.MOBILITY, G.RF_DOMINANCE,
        "Celda nueva fuerte en banda baja: para el scorer, dominancia (absorbida por H2); para el episodio, cambio de celda.", { it.bandDowngrade }, maxPenalty = 25),
    RF_STABILITY("H15", "rfStability", Family.IDENTITY, G.MOBILITY,
        "Identidad RF inconsistente de la misma Cell ID: para el scorer, un fenómeno con H11; para el episodio, identidad.", { it.rfStability }, maxPenalty = 30),
    TRANSITION_COHERENCE("H16", "transitionCoherence", Family.MOBILITY, G.MOBILITY, null, { it.transitionCoherence }, maxPenalty = 15),
    // Sombra hasta calibración con datos (3.2) — Churn de celdas (core/CellChurn): se calcula y se guarda en
    // cada fila, pero no se evalúa, no puntúa ni cuenta como evidencia.
    CELL_CHURN("H17", "cellChurn", Family.MOBILITY, G.NOT_SCORED,
        "En sombra: su familia será movilidad cuando se evalúe; hasta entonces no tiene LR.", { it.cellChurn });

    fun status(report: HeuristicReport): HeuristicStatus = statusOf(report)

    /** 3.1.8 — Fuerza para los episodios multiseñal. */
    enum class EpisodeStrength { STRONG, WEAK }

    /** 3.0 (corte de campaña) — ¿Su fallo es evidencia de amenaza? No para los avisos de calidad de dato (H8). */
    val isEvidence: Boolean get() = scorerGroup != G.NOT_SCORED
}
