package com.alexisgordr.icdetector.storage

import com.alexisgordr.icdetector.core.LteSite
import com.alexisgordr.icdetector.core.RadioChannels
import com.alexisgordr.icdetector.models.CellRfStability
import com.alexisgordr.icdetector.models.RadioTech

/**
 * 3.1.8 — Emparejamiento erróneo del módem para H15, sin Android.
 *
 * Caso de campo (Galaxy S22, 226-10): el módem atribuía el PCI 87 del EARFCN 2950 a dos Cell ID del
 * mismo eNodeB 48624 (12447750, sector 6, y 12447746, sector 2). En la celda 12447750 eso parecía
 * una alternancia de PCI (87 y 259 en la misma portadora) y H15 fallaba en 97 de 100 muestras. Un
 * PCI que el módem asigna a la vez a dos sectores de la misma estación base no prueba que la celda
 * cambie de identidad: prueba que el módem empareja mal PCI y Cell ID.
 *
 * [compute] recibe los PCI recientes de la celda por portadora y las filas recientes de OTROS Cell ID
 * del mismo operador con esos PCI, y devuelve los pares (ARFCN, PCI) que comparte con un sector
 * hermano (mismo eNodeB, otro sector). Solo LTE: en las demás tecnologías no se puede deducir el
 * emplazamiento del Cell ID.
 */
object SiblingPciSharing {

    /** Una fila reciente de otro Cell ID: su CID, PCI y ARFCN tal como se guardaron. */
    data class Row(val cellId: String, val pci: Int?, val arfcn: Int?)

    /** PCI recientes de la celda con ARFCN conocido, para la consulta (ARFCN -> PCI). */
    fun recentPairs(stability: CellRfStability): Map<Int, Set<Int>> =
        stability.recentPciByArfcn
            .filterKeys { it != CellRfStability.UNKNOWN_ARFCN }
            .mapValues { (_, counts) -> counts.mapTo(HashSet()) { it.first } }
            .filterValues { it.isNotEmpty() }

    fun compute(cellId: String, radio: RadioTech, recent: Map<Int, Set<Int>>, rows: List<Row>): Map<Int, Set<Int>> {
        if (radio != RadioTech.LTE || recent.isEmpty()) return emptyMap()
        val enb = LteSite.enodeB(cellId) ?: return emptyMap()
        val shared = HashMap<Int, MutableSet<Int>>()
        rows.forEach { row ->
            if (row.cellId == cellId || LteSite.enodeB(row.cellId) != enb) return@forEach
            val arfcn = RadioChannels.channelOrNull(radio, row.arfcn) ?: return@forEach
            val pci = RadioChannels.physicalIdOrNull(radio, row.pci) ?: return@forEach
            if (pci in recent[arfcn].orEmpty()) shared.getOrPut(arfcn) { HashSet() }.add(pci)
        }
        return shared
    }
}
