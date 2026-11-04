package com.alexisgordr.icdetector.core

import com.alexisgordr.icdetector.models.CellData
import com.alexisgordr.icdetector.models.RadioTech

/**
 * 3.1.8 — ¿Este módem informa de celdas vecinas, o no las da nunca?
 *
 * EL PROBLEMA. H1 («celda aislada») falla cuando la servidora llega fuerte y SIN vecinas. Hay módems
 * que nunca publican vecinas: en el informe del Galaxy S22 (226-10, Android 16) todas las entregas
 * traían `Neighbours raw=0`. Ahí «sin vecinas» no describe la red sino el firmware, y H1 fallaba en
 * cada celda fuerte. Con H15 (otro falso positivo del mismo módem) abría un episodio multiseñal.
 *
 * LA REGLA, con el mismo patrón que [TimingAdvanceSanity] (3.1.0, #43): una ventana de las últimas
 * [WINDOW] entregas por tecnología de la servidora, cada una con su emplazamiento
 * ([TimingAdvanceSanity.evidenceKey]: el eNodeB en LTE, tecnología + CID en las demás) y si traía al
 * menos una vecina.
 *
 *  - **REAL** si más del [REAL_MIN_SHARE] de la ventana traía vecinas: el módem las informa.
 *  - **NO_NEIGHBOURS** si la ventana recorre [MIN_DISTINCT_SITES] o más emplazamientos distintos y
 *    ninguna entrega traía vecinas: no tener ninguna vecina en tres emplazamientos no es la red.
 *  - Si no se cumple ninguna, se mantiene el veredicto anterior (al principio, ninguno). Las dos
 *    transiciones son posibles (REAL → NO_NEIGHBOURS → REAL) si los datos lo justifican.
 *
 * Solo con REAL se evalúa H1 como hasta ahora; con NO_NEIGHBOURS queda N/A `H1(sin_vecinas_modem)` y,
 * mientras no hay veredicto, N/A `H1(vecinas_sin_verificar)`, igual que H6 con el TA.
 *
 * Coste asumido: en una zona rural de verdad sin vecinas en tres eNodeB distintos durante toda la
 * ventana, H1 también queda N/A. En esa zona H1 ya era una señal débil (una macro sola es normal).
 *
 * Se persiste la EVIDENCIA (resumen de la ventana) y, para el caso indeciso, el último veredicto; al
 * restaurar, si la ventana decide por sí misma, manda ella. No viaja en la copia de seguridad: es una
 * conclusión sobre el módem de este teléfono.
 */
class NeighbourReportingSanity {

    enum class Verdict { UNKNOWN, REAL, NO_NEIGHBOURS }

    private data class Obs(val site: String?, val withNeighbours: Boolean)

    private class Evidence {
        val window = ArrayDeque<Obs>()
        var verdict = Verdict.UNKNOWN
        var sincePersist = 0

        fun decide(): Verdict? {
            if (window.isEmpty()) return null
            val withNeighbours = window.count { it.withNeighbours }
            if (withNeighbours == 0) {
                val sites = window.mapNotNullTo(HashSet()) { it.site }
                return if (sites.size >= MIN_DISTINCT_SITES) Verdict.NO_NEIGHBOURS else null
            }
            return if (withNeighbours.toDouble() / window.size > REAL_MIN_SHARE) Verdict.REAL else null
        }

        fun add(obs: Obs) {
            window.addLast(obs)
            while (window.size > WINDOW) window.removeFirst()
        }
    }

    private val evidence = HashMap<RadioTech, Evidence>()

    private fun of(radio: RadioTech): Evidence = evidence.getOrPut(radio) { Evidence() }

    /** Veredicto vigente de la tecnología. */
    fun verdict(radio: RadioTech): Verdict = evidence[radio]?.verdict ?: Verdict.UNKNOWN

    /** Observaciones en la ventana (diagnóstico y pruebas). */
    fun windowSize(radio: RadioTech): Int = evidence[radio]?.window?.size ?: 0

    /** Emplazamientos distintos de la ventana (diagnóstico). */
    fun distinctSites(radio: RadioTech): Int = evidence[radio]?.window?.mapNotNullTo(HashSet()) { it.site }?.size ?: 0

    /**
     * Registra una entrega de la servidora [radio] en [site] ([TimingAdvanceSanity.evidenceKey]; null
     * si el CID es ilegible: cuenta en los porcentajes pero no como emplazamiento). Devuelve true si
     * conviene volver a guardar la evidencia: al cambiar el veredicto y, si no, cada [PERSIST_EVERY].
     */
    fun observe(radio: RadioTech, site: String?, withNeighbours: Boolean): Boolean {
        if (radio !in EVIDENCE_RADIOS) return false
        val e = of(radio)
        e.add(Obs(site, withNeighbours))
        val before = e.verdict
        e.verdict = e.decide() ?: e.verdict
        e.sincePersist++
        if (e.verdict != before || e.sincePersist >= PERSIST_EVERY) {
            e.sincePersist = 0
            return true
        }
        return false
    }

    /** Observa la servidora [serving] con sus [neighbours] (las de ServingCellSelection.neighbours). */
    fun observe(serving: CellData, neighbours: List<CellData>): Boolean =
        observe(serving.radioTech, TimingAdvanceSanity.evidenceKey(serving), neighbours.isNotEmpty())

    /** Resumen de la ventana: `v1|VEREDICTO|tramos`, cada tramo `recuento,0|1,clave`, separados por `;`. */
    fun summary(radio: RadioTech): String {
        val e = evidence[radio] ?: return "$SUMMARY_VERSION|${Verdict.UNKNOWN}|"
        val runs = ArrayList<Triple<Int, Boolean, String?>>()
        e.window.forEach { o ->
            val last = runs.lastOrNull()
            if (last != null && last.second == o.withNeighbours && last.third == o.site) runs[runs.size - 1] = last.copy(first = last.first + 1)
            else runs += Triple(1, o.withNeighbours, o.site)
        }
        return "$SUMMARY_VERSION|${e.verdict}|" + runs.joinToString(";") { (n, nb, site) -> "$n,${if (nb) 1 else 0},${site.orEmpty()}" }
    }

    /**
     * Restaura la ventana guardada con [summary]. Si la ventana decide por sí sola, manda ella; si no,
     * se conserva el veredicto guardado. Un resumen ilegible se ignora. Devuelve true si se restauró.
     */
    fun restore(radio: RadioTech, summary: String): Boolean {
        if (radio !in EVIDENCE_RADIOS) return false
        val parts = summary.split("|", limit = 3)
        if (parts.size != 3 || parts[0] != SUMMARY_VERSION) return false
        val stored = runCatching { Verdict.valueOf(parts[1]) }.getOrNull() ?: return false
        val obs = ArrayList<Obs>()
        if (parts[2].isNotEmpty()) for (run in parts[2].split(";")) {
            val f = run.split(",", limit = 3)
            val n = f.getOrNull(0)?.toIntOrNull()?.takeIf { it in 1..WINDOW } ?: return false
            val nb = when (f.getOrNull(1)) { "1" -> true; "0" -> false; else -> return false }
            val site = f.getOrNull(2)?.takeIf { it.isNotEmpty() }
            repeat(n) { obs += Obs(site, nb) }
        }
        val e = of(radio)
        e.window.clear()
        obs.takeLast(WINDOW).forEach(e::add)
        e.verdict = e.decide() ?: stored
        e.sincePersist = 0
        return true
    }

    fun reset() {
        evidence.clear()
    }

    companion object {
        /** Entregas de la ventana por tecnología. */
        const val WINDOW = 200

        /** Proporción de entregas con vecinas que hace falta superar para concluir REAL. */
        const val REAL_MIN_SHARE = 0.05

        /** Emplazamientos distintos sin ninguna vecina antes de concluir que el módem no las da. */
        const val MIN_DISTINCT_SITES = 3

        /** Cada cuántas entregas sin cambio de veredicto se vuelve a guardar la ventana. */
        const val PERSIST_EVERY = 30

        const val SUMMARY_VERSION = "v1"

        /**
         * Línea del terminal al cambiar el veredicto (castellano; TerminalLocalization la traduce), o
         * null si no hay nada que decir (UNKNOWN).
         */
        fun logLine(radio: RadioTech, verdict: Verdict, distinctSites: Int): String? = when (verdict) {
            Verdict.NO_NEIGHBOURS ->
                "Vecinas ${radio.name}: el módem no informa de celdas vecinas ($distinctSites emplazamientos distintos sin ninguna); H1 no se evalúa."
            Verdict.REAL -> "Vecinas ${radio.name}: el módem informa de celdas vecinas; H1 se evalúa."
            Verdict.UNKNOWN -> null
        }

        /** Tecnologías con evidencia propia. */
        val EVIDENCE_RADIOS: List<RadioTech> = RadioTech.values().filter { it != RadioTech.UNKNOWN }
    }
}

/** 3.1.8 — Dónde se guarda la evidencia de [NeighbourReportingSanity]: `nb_window_<tecnología>`. */
class NeighbourReportingEvidenceStore(private val prefs: TimingAdvanceEvidenceStore.Prefs) {

    /** Restaura cada tecnología guardada. Nada que migrar: la ventana es nueva en 3.1.8. */
    fun restore(sanity: NeighbourReportingSanity) {
        NeighbourReportingSanity.EVIDENCE_RADIOS.forEach { radio ->
            prefs.getString(WINDOW_PREFIX + radio.name)?.let { sanity.restore(radio, it) }
        }
    }

    fun persist(sanity: NeighbourReportingSanity) = prefs.write(
        NeighbourReportingSanity.EVIDENCE_RADIOS.associate { WINDOW_PREFIX + it.name to sanity.summary(it) },
        emptySet()
    )

    companion object {
        const val WINDOW_PREFIX = "nb_window_"
    }
}
