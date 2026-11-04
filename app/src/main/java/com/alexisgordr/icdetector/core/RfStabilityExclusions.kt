package com.alexisgordr.icdetector.core

import com.alexisgordr.icdetector.models.CellData

/**
 * 3.1.8 — PCI que H15 no cuenta como alternancia (ver ThreatAnalyzer, regla 15).
 *
 * [secondaryPcisByArfcn]: portadoras secundarias de ESTA lectura en la misma tecnología que la
 * servidora, por ARFCN. Con agregación en la misma frecuencia (servidora LTE 2950/259 y secundaria
 * LTE:2950:87) el módem atribuye a la celda los dos PCI: son la misma conexión, no dos identidades.
 * Un clon no puede agregar portadoras con la red del operador. Solo valores válidos para la
 * tecnología (RadioChannels); una secundaria sin ARFCN o sin PCI no excluye nada.
 */
object RfStabilityExclusions {

    fun secondaryPcisByArfcn(active: CellData): Map<Int, Set<Int>> {
        val out = HashMap<Int, MutableSet<Int>>()
        active.secondaryCarriers.forEach { carrier ->
            if (carrier.radio != active.radioTech) return@forEach
            val arfcn = RadioChannels.channelOrNull(carrier.radio, carrier.arfcn) ?: return@forEach
            val pci = RadioChannels.physicalIdOrNull(carrier.radio, carrier.pci) ?: return@forEach
            out.getOrPut(arfcn) { HashSet() }.add(pci)
        }
        return out
    }

    /** Unión por ARFCN de dos mapas de exclusión. */
    fun merge(a: Map<Int, Set<Int>>, b: Map<Int, Set<Int>>): Map<Int, Set<Int>> =
        (a.keys + b.keys).associateWith { a[it].orEmpty() + b[it].orEmpty() }
}
