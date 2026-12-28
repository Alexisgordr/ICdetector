package com.alexisgordr.icdetector.core

import com.alexisgordr.icdetector.core.RfSettleGate.SettleCause
import com.alexisgordr.icdetector.core.RfSettleGate.Key
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 3.2.0 (#51) — The settle gate: sequences from the two phones that showed the mixed reading. */
class RfSettleGateTest {

    private class Run(val gate: RfSettleGate = RfSettleGate()) {
        var t = 0L
        /** A reading "cid/pci@arfcn" three seconds after the previous one. */
        fun read(cid: String, pci: Int?, arfcn: Int?, known: Map<Int, Set<Int>> = emptyMap()): RfSettleGate.Verdict {
            t += 3_000
            val v = gate.observe(Key(cid, pci, arfcn), t, t)
            return if (RfSettleGate.knownPairSettles(v, known)) gate.settleByKnownPair(v) else v
        }
    }

    // ------------------------------------------------------------------ basics

    @Test fun `the first reading ever has nothing to disagree with`() {
        val r = Run()
        val first = r.read("A", 402, 2950)
        assertTrue(first.settled)
        assertNull(first.cause)
        assertNull(first.unsettledCode)
        assertNull(first.previous)
        assertFalse(first.expired)
        assertTrue(r.read("A", 402, 2950).settled)
    }

    @Test fun `a change of PCI on the same cell waits for a second equal reading`() {
        val r = Run(); r.read("A", 402, 2950)
        val changed = r.read("A", 87, 2950)
        assertFalse(changed.settled)
        assertEquals(SettleCause.RF_CHANGE, changed.cause)
        assertEquals("rf_sin_asentar", changed.unsettledCode)
        assertEquals(Key("A", 402, 2950), changed.previous)
        val second = r.read("A", 87, 2950)
        assertTrue(second.settled)
        assertNull(second.unsettledCode)
    }

    @Test fun `a change of cell is a handover and needs a second equal reading`() {
        val r = Run(); r.read("A", 402, 2950); r.read("A", 402, 2950)
        val handover = r.read("B", 87, 2950)
        assertEquals(SettleCause.HANDOVER, handover.cause)
        assertEquals("handover_sin_asentar", handover.unsettledCode)
        assertEquals(Key("A", 402, 2950), handover.previous)
        assertTrue(r.read("B", 87, 2950).settled)
    }

    @Test fun `the same sample delivered twice does not settle anything`() {
        val gate = RfSettleGate()
        gate.observe(Key("Z", 1, 2950), 500L, 500L)
        val a = gate.observe(Key("A", 402, 2950), 1_000L, 1_000L)
        val again = gate.observe(Key("A", 402, 2950), 1_000L, 1_500L)
        assertFalse(a.settled)
        assertEquals("same verdict for the same token", a, again)
        // A modem with a frozen timestamp: other data under the same token is a new reading...
        val frozen = RfSettleGate()
        frozen.observe(Key("Z", 1, 2950), 7L, 0L)
        assertFalse(frozen.observe(Key("A", 402, 2950), 7L, 3_000L).settled)
        assertFalse("still a change: A now shows another PCI", frozen.observe(Key("A", 87, 2950), 7L, 6_000L).settled)
        assertTrue("and the second equal reading settles it, token or not", frozen.observe(Key("A", 87, 2950), 8L, 9_000L).settled)
        // ...and a wait on the very same sample never outlives the expiry.
        val stuck = RfSettleGate()
        stuck.observe(Key("Z", 1, 2950), 7L, 0L)
        assertFalse(stuck.observe(Key("A", 402, 2950), 9L, 3_000L).settled)
        assertFalse(stuck.observe(Key("A", 402, 2950), 9L, 20_000L).settled)
        val late = stuck.observe(Key("A", 402, 2950), 9L, 3_000L + RfSettleGate.EXPIRY_MS)
        assertTrue(late.settled)
        assertTrue(late.expired)
        assertNull(late.cause)
        assertTrue("and it stays so on the next repeat", stuck.observe(Key("A", 402, 2950), 9L, 60_000L).settled)
        assertTrue("a new sample does", gate.observe(Key("A", 402, 2950), 4_000L, 4_000L).settled)
    }

    @Test fun `without a token every delivery counts`() {
        val gate = RfSettleGate()
        gate.observe(Key("Z", 9, 2), null, 0)
        assertFalse(gate.observe(Key("A", 1, 2), null, 3_000).settled)
        assertTrue(gate.observe(Key("A", 1, 2), null, 6_000).settled)
    }

    @Test fun `an unknown PCI or channel contradicts nothing and keeps the known value`() {
        val r = Run(); r.read("A", 179, 2850); r.read("A", 179, 2850)
        assertTrue("the modem left the channel out", r.read("A", 179, null).settled)
        assertTrue(r.read("A", null, null).settled)
        // The value kept is the known one: a different channel after the gap is still a change.
        assertEquals(SettleCause.RF_CHANGE, r.read("A", 179, 6400).cause)
        assertTrue(RfSettleGate.sameRf(Key("A", null, 5), Key("A", 9, 5)))
        assertTrue(RfSettleGate.sameRf(Key("A", 9, null), Key("A", 9, 5)))
        assertFalse(RfSettleGate.sameRf(Key("A", 8, 5), Key("A", 9, 5)))
        assertFalse(RfSettleGate.sameRf(Key("A", 9, 4), Key("A", 9, 5)))
    }

    // ------------------------------------------------------------------ the reported sequences

    /** Galaxy S22, 15 Nov (case 0155): 12696065/402 -> 12447746/402 -> 12447746/87 -> 11900161/87 -> 11900161/333. */
    @Test fun `S22 15 Nov - the mixed readings are unsettled and the real ones settle`() {
        val r = Run(); r.read("12696065", 402, 2950); r.read("12696065", 402, 2950)
        val mixed1 = r.read("12447746", 402, 2950)          // new cell, previous cell's PCI
        assertEquals(SettleCause.HANDOVER, mixed1.cause)
        val real1 = r.read("12447746", 87, 2950)             // the real PCI, first time seen
        assertEquals("a new cell with no history: one more reading", SettleCause.RF_CHANGE, real1.cause)
        assertTrue(r.read("12447746", 87, 2950).settled)
        val mixed2 = r.read("11900161", 87, 2950)
        assertEquals(SettleCause.HANDOVER, mixed2.cause)
        assertFalse(r.read("11900161", 333, 2950).settled)
        assertTrue(r.read("11900161", 333, 2950).settled)
    }

    /** The same walk once the cells have history: the real pair settles on its first reading. */
    @Test fun `S22 - with known pairs the correct reading right after the mixed one settles at once`() {
        val known12447746 = mapOf(2950 to setOf(87))
        val known11900161 = mapOf(2950 to setOf(333))
        val r = Run(); r.read("12696065", 402, 2950); r.read("12696065", 402, 2950)
        assertFalse("mixed: 402 is not a pair of this cell", r.read("12447746", 402, 2950, known12447746).settled)
        assertTrue("real pair, known, and not the previous reading's", r.read("12447746", 87, 2950, known12447746).settled)
        assertFalse("mixed: 87 is the previous cell's", r.read("11900161", 87, 2950, known11900161).settled)
        assertTrue(r.read("11900161", 333, 2950, known11900161).settled)
    }

    /** Even if the polluted history has taught the wrong pair, the mixed reading is not let through. */
    @Test fun `a pair equal to the previous reading's never takes the fast path`() {
        val polluted = mapOf(2950 to setOf(87, 402))
        val r = Run(); r.read("12696065", 402, 2950); r.read("12696065", 402, 2950)
        assertFalse(r.read("12447746", 402, 2950, polluted).settled)
        assertTrue(r.read("12447746", 87, 2950, polluted).settled)
    }

    /** Galaxy S22, 7 Nov: 242714375/245 -> 242737159/245 -> 242737159/206 -> 242737158/206 -> 242737158/205. */
    @Test fun `S22 7 Nov - every first reading of a new cell is unsettled`() {
        val r = Run(); r.read("242714375", 245, 1600); r.read("242714375", 245, 1600)
        assertEquals(SettleCause.HANDOVER, r.read("242737159", 245, 1600).cause)
        assertFalse(r.read("242737159", 206, 3150).settled)
        assertEquals(SettleCause.HANDOVER, r.read("242737158", 206, 3150).cause)
    }

    /** Pixel 9a: 79496980 on 1301 -> 79362070 on 1301 (one reading) -> 79362070 on 2850, its carrier. All PCI 179. */
    @Test fun `Pixel - new cell on the previous carrier for one reading`() {
        val known79362070 = mapOf(2850 to setOf(179))
        val r = Run(); r.read("79496980", 179, 1301); r.read("79496980", 179, 1301)
        val mixed = r.read("79362070", 179, 1301, known79362070)
        assertEquals(SettleCause.HANDOVER, mixed.cause)
        assertTrue(r.read("79362070", 179, 2850, known79362070).settled)
        assertTrue(r.read("79362070", 179, 2850, known79362070).settled)
    }

    /** Pixel 9a, no cell change: 79362070 on 2850 -> on 6400 for one reading -> on 2850 again. */
    @Test fun `Pixel - same cell, another carrier for one reading`() {
        val known = mapOf(2850 to setOf(179))
        val r = Run(); r.read("79362070", 179, 2850, known); r.read("79362070", 179, 2850, known)
        val blip = r.read("79362070", 179, 6400, known)
        assertEquals(SettleCause.RF_CHANGE, blip.cause)
        assertEquals("rf_sin_asentar", blip.unsettledCode)
        assertTrue("back on its carrier: known pair", r.read("79362070", 179, 2850, known).settled)
    }

    // ------------------------------------------------------------------ nothing is hidden for long

    @Test fun `a real identity change on a known cell is judged from the second reading`() {
        // Mature cell with PCI 87; a transmitter shows the same Cell ID with PCI 300 and keeps it.
        val known = mapOf(2950 to setOf(87))
        val r = Run(); r.read("12447746", 87, 2950, known); r.read("12447746", 87, 2950, known)
        assertFalse("first reading with the new PCI", r.read("12447746", 300, 2950, known).settled)
        assertTrue("second: the rules run and H15 / trust can fail", r.read("12447746", 300, 2950, known).settled)
        assertTrue(r.read("12447746", 300, 2950, known).settled)
    }

    @Test fun `a PCI that changes on every reading stops being waited for after three readings`() {
        val r = Run(); r.read("X", 1, 2950); r.read("X", 1, 2950)
        val verdicts = (2..7).map { r.read("X", it, 2950) }
        assertEquals("three gated readings, then the rules run on raw readings",
            listOf(false, false, false, true, true, true), verdicts.map { it.settled })
        assertEquals(listOf(false, false, false, true, true, true), verdicts.map { it.expired })
        assertNull(verdicts[3].cause)
    }

    @Test fun `it also gives up after 30 seconds, however few readings there were`() {
        val gate = RfSettleGate()
        gate.observe(Key("X", 1, 2950), 1, 0); gate.observe(Key("X", 1, 2950), 2, 3_000)
        assertFalse(gate.observe(Key("X", 2, 2950), 3, 10_000).settled)
        assertFalse("29 s: still waiting", gate.observe(Key("X", 9, 2950), 5, 39_000).settled)
        val late = gate.observe(Key("X", 3, 2950), 4, 40_000)
        assertTrue(late.settled && late.expired)
    }

    @Test fun `settling ends the wait and the count starts again`() {
        val r = Run(); r.read("X", 1, 2950); r.read("X", 1, 2950)
        r.read("X", 2, 2950); r.read("X", 3, 2950)              // two unsettled
        assertTrue(r.read("X", 3, 2950).settled)                // agrees: settled, not expired
        val next = (4..6).map { r.read("X", it, 2950) }
        assertEquals("three more gated readings are allowed again", listOf(false, false, false), next.map { it.settled })
    }

    @Test fun `cells that alternate on every reading are judged raw from the fourth reading`() {
        val r = Run(); r.read("A", 1, 1301); r.read("A", 1, 1301)
        val verdicts = (1..6).map { i -> if (i % 2 == 1) r.read("B", 2, 6400) else r.read("A", 1, 1301) }
        assertEquals(listOf(false, false, false, true, true, true), verdicts.map { it.settled })
        assertTrue(verdicts.drop(3).all { it.expired })
    }

    // ------------------------------------------------------------------ fast path and reset

    @Test fun `knownPairSettles needs a complete, known pair on an unsettled reading`() {
        val gate = RfSettleGate()
        gate.observe(Key("Z", 5, 1301), 0, 0)
        val first = gate.observe(Key("A", 87, 2950), 1, 0)
        assertTrue("new cell with a known pair", RfSettleGate.knownPairSettles(first, mapOf(2950 to setOf(87))))
        assertFalse("unknown PCI on that channel", RfSettleGate.knownPairSettles(first, mapOf(2950 to setOf(5))))
        assertFalse("unknown channel", RfSettleGate.knownPairSettles(first, mapOf(1301 to setOf(87))))
        assertFalse("no history", RfSettleGate.knownPairSettles(first, emptyMap()))
        val other = RfSettleGate(); other.observe(Key("Z", 5, 1301), 0, 0)
        val noChannel = other.observe(Key("A", 87, null), 1, 0)
        assertFalse(noChannel.settled)
        assertFalse(RfSettleGate.knownPairSettles(noChannel, mapOf(2950 to setOf(87))))
        val settled = gate.settleByKnownPair(first)
        assertTrue(settled.settled)
        assertFalse("already settled: nothing to do", RfSettleGate.knownPairSettles(settled, mapOf(2950 to setOf(87))))
        assertEquals(settled, gate.settleByKnownPair(settled))
    }

    @Test fun `a fast path applied late does not disturb a newer reading`() {
        val gate = RfSettleGate()
        gate.observe(Key("Z", 9, 6400), 0, 0)
        val a = gate.observe(Key("A", 87, 2950), 1, 0)
        val b = gate.observe(Key("B", 5, 1301), 2, 3_000)          // delivered before A was analysed
        assertTrue(gate.settleByKnownPair(a).settled)              // A's own verdict is settled...
        assertFalse("...and B still waits for its second reading", gate.observe(Key("B", 5, 1301), 2, 3_100).settled)
        assertEquals(b, gate.observe(Key("B", 5, 1301), 2, 3_200))
        assertTrue(gate.observe(Key("B", 5, 1301), 3, 6_000).settled)
    }

    @Test fun `reset starts again as at the first reading`() {
        val r = Run(); r.read("A", 1, 2); r.read("A", 1, 2)
        r.read("A", 9, 2)                                       // waiting
        r.gate.reset()
        val v = r.read("B", 1, 2)
        assertTrue("nothing to compare with", v.settled)
        assertNull(v.previous)
    }

    @Test fun `lines and constants`() {
        assertEquals(2, RfSettleGate.AGREEING_READINGS)
        assertEquals(3, RfSettleGate.EXPIRY_READINGS)
        assertEquals(30_000L, RfSettleGate.EXPIRY_MS)
        assertTrue(RfSettleGate.line(SettleCause.HANDOVER).startsWith("Lectura sin asentar tras el cambio de celda"))
        assertTrue(RfSettleGate.line(SettleCause.RF_CHANGE).startsWith("Lectura sin asentar: el PCI o la frecuencia"))
        // No identity, no position: only words.
        listOf(RfSettleGate.line(SettleCause.HANDOVER), RfSettleGate.line(SettleCause.RF_CHANGE), RfSettleGate.EXPIRED_LINE)
            .forEach { assertFalse(it, Regex("\\d").containsMatchIn(it)) }
    }
}
