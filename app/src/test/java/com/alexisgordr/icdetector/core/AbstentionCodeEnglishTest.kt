package com.alexisgordr.icdetector.core

import com.alexisgordr.icdetector.models.HeuristicReport
import com.alexisgordr.icdetector.models.MccAbstention
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 3.2.1 (#69) — Abstention codes in English on display; what is stored does not change. */
class AbstentionCodeEnglishTest {

    /** Every `*_CODE` constant of HeuristicReport, the MCC abstentions and the settle gate causes. */
    private fun everyStoredCode(): Set<String> {
        val fromReport = (HeuristicReport::class.java.declaredFields.toList() +
            HeuristicReport.Companion::class.java.declaredFields.toList())
            .filter { it.name.endsWith("_CODE") && it.type == String::class.java }
            .map { it.isAccessible = true; it.get(if (java.lang.reflect.Modifier.isStatic(it.modifiers)) null else HeuristicReport.Companion) as String }
        return (fromReport + MccAbstention.entries.map { it.code } + RfSettleGate.SettleCause.entries.map { it.code }).toSet()
    }

    @Test fun `every code the app stores has an entry`() {
        val stored = everyStoredCode()
        assertTrue("the constants were found by reflection: $stored", stored.size >= 15 && "retirada" in stored && "sin_sim" in stored)
        assertEquals("codes without an English entry", emptySet<String>(), stored - AbstentionCodeEnglish.CODES.keys)
        assertEquals("entries for codes that no longer exist", emptySet<String>(), AbstentionCodeEnglish.CODES.keys - stored)
    }

    @Test fun `no english code carries a spanish word and all are identifiers`() {
        val spanish = Regex("(^|_)(sin|de|del|la|el|viejo|impreciso|confirmar|asentar|vecinas|verificar|servidora|retirada|sombra|emparejamiento|agregacion|frontera)(_|$)")
        for ((code, english) in AbstentionCodeEnglish.CODES) {
            assertFalse("$code → $english", spanish.containsMatchIn(english))
            assertTrue("$code → $english", Regex("[a-z0-9]+(_[a-z0-9]+)*").matches(english))
        }
        assertEquals("two codes must not collapse into one", AbstentionCodeEnglish.CODES.size, AbstentionCodeEnglish.CODES.values.toSet().size)
    }

    @Test fun `the technical detail of an antenna reads in english`() {
        val ids = listOf("H6(ta_stub)", "H12(retirada)", "H17(sombra)", "H11(fix_sin_confirmar)", "H15(handover_sin_asentar)", "H4(sin_sim)")
        assertEquals(
            listOf("H6(ta_stub)", "H12(retired)", "H17(shadow)", "H11(unconfirmed_fix)", "H15(handover_unsettled)", "H4(no_sim)"),
            AbstentionCodeEnglish.display(ids, english = true)
        )
        assertEquals("in Spanish they are shown as stored", ids, AbstentionCodeEnglish.display(ids, english = false))
    }

    @Test fun `what has no known code is left alone`() {
        assertEquals("H9", AbstentionCodeEnglish.display("H9"))
        assertEquals("H9(codigo_futuro)", AbstentionCodeEnglish.display("H9(codigo_futuro)"))
        assertEquals("", AbstentionCodeEnglish.display(""))
        assertEquals("H1()", AbstentionCodeEnglish.display("H1()"))
    }

    @Test fun `the stored constants themselves were not renamed`() {
        // CellCase and the manual know these by name.
        assertEquals("retirada", HeuristicReport.H12_RETIRED_CODE)
        assertEquals("sombra", HeuristicReport.H17_SHADOW_CODE)
        assertEquals("handover_sin_asentar", RfSettleGate.SettleCause.HANDOVER.code)
        assertEquals("rf_sin_asentar", RfSettleGate.SettleCause.RF_CHANGE.code)
    }
}
