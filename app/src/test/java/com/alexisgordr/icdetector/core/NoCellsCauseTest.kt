package com.alexisgordr.icdetector.core

import com.alexisgordr.icdetector.core.NoCellsCause.Cause
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 3.2.0 (#64) — Why there are no cells, and what is logged about it. */
class NoCellsCauseTest {

    @Test fun `every combination resolves, airplane first`() {
        for (location in listOf(true, false, null)) for (permission in listOf(true, false, null)) {
            assertEquals("airplane wins", Cause.AIRPLANE, NoCellsCause.resolve(true, location, permission))
        }
        assertEquals(Cause.LOCATION_OFF, NoCellsCause.resolve(false, false, true))
        assertEquals("location off wins over the permission", Cause.LOCATION_OFF, NoCellsCause.resolve(false, false, false))
        assertEquals(Cause.LOCATION_OFF, NoCellsCause.resolve(false, false, null))
        assertEquals(Cause.NO_PRECISE_LOCATION, NoCellsCause.resolve(false, true, false))
        assertEquals(Cause.NO_PRECISE_LOCATION, NoCellsCause.resolve(false, null, false))
        assertEquals(Cause.NO_SIGNAL, NoCellsCause.resolve(false, true, true))
    }

    @Test fun `an unreadable state is never blamed`() {
        assertEquals(Cause.NO_SIGNAL, NoCellsCause.resolve(false, null, null))
        assertEquals(Cause.NO_SIGNAL, NoCellsCause.resolve(false, null, true))
        assertEquals(Cause.NO_SIGNAL, NoCellsCause.resolve(false, true, null))
    }

    @Test fun `only location and permission block recording`() {
        assertTrue(Cause.LOCATION_OFF.blocksRecording)
        assertTrue(Cause.NO_PRECISE_LOCATION.blocksRecording)
        assertFalse(Cause.AIRPLANE.blocksRecording)
        assertFalse(Cause.NO_SIGNAL.blocksRecording)
    }

    @Test fun `location off is logged once, not on every empty delivery`() {
        val t = NoCellsCause.Tracker()
        assertEquals(listOf(NoCellsLog.LOCATION_OFF), t.onNoCells(Cause.LOCATION_OFF, 1_000))
        assertEquals(emptyList<String>(), t.onNoCells(Cause.LOCATION_OFF, 4_000))
        assertEquals(emptyList<String>(), t.onNoCells(Cause.LOCATION_OFF, 7_000))
        assertEquals(Cause.LOCATION_OFF, t.current)
    }

    @Test fun `plain loss of signal logs nothing`() {
        val t = NoCellsCause.Tracker()
        assertEquals(emptyList<String>(), t.onNoCells(Cause.NO_SIGNAL, 1_000))
        assertEquals(emptyList<String>(), t.onNoCells(Cause.AIRPLANE, 2_000))
        assertNull(t.onCells(3_000))
        assertNull(t.current)
    }

    @Test fun `location back on is logged, then the first record with the gap`() {
        val t = NoCellsCause.Tracker()
        t.onNoCells(Cause.LOCATION_OFF, 10_000)
        assertEquals(listOf(NoCellsLog.LOCATION_BACK), t.onNoCells(Cause.NO_SIGNAL, 610_000))
        assertEquals("Registro reanudado: 10 min sin celdas (ubicación apagada).", t.onCells(615_000))
        assertNull("only once", t.onCells(618_000))
    }

    @Test fun `cells arriving straight after the block give the gap without the waiting line`() {
        val t = NoCellsCause.Tracker()
        t.onNoCells(Cause.NO_PRECISE_LOCATION, 0)
        assertEquals("Registro reanudado: 45 s sin celdas (sin permiso de ubicación precisa).", t.onCells(45_000))
    }

    @Test fun `permission granted is its own line`() {
        val t = NoCellsCause.Tracker()
        assertEquals(listOf(NoCellsLog.NO_PRECISE_LOCATION), t.onNoCells(Cause.NO_PRECISE_LOCATION, 0))
        assertEquals(listOf(NoCellsLog.PERMISSION_BACK), t.onNoCells(Cause.NO_SIGNAL, 5_000))
    }

    @Test fun `from one block to the other, each is announced and the gap starts at the first`() {
        val t = NoCellsCause.Tracker()
        t.onNoCells(Cause.NO_PRECISE_LOCATION, 0)
        assertEquals(listOf(NoCellsLog.LOCATION_OFF), t.onNoCells(Cause.LOCATION_OFF, 60_000))
        assertEquals("Registro reanudado: 2 min sin celdas (ubicación apagada).", t.onCells(120_000))
    }

    @Test fun `airplane during a block keeps the gap running`() {
        val t = NoCellsCause.Tracker()
        t.onNoCells(Cause.LOCATION_OFF, 0)
        assertEquals(listOf(NoCellsLog.LOCATION_BACK), t.onNoCells(Cause.AIRPLANE, 30_000))
        assertEquals("Registro reanudado: 1 min sin celdas (ubicación apagada).", t.onCells(60_000))
    }

    @Test fun `a second block after recovery is announced again`() {
        val t = NoCellsCause.Tracker()
        t.onNoCells(Cause.LOCATION_OFF, 0)
        t.onCells(5_000)
        assertEquals(listOf(NoCellsLog.LOCATION_OFF), t.onNoCells(Cause.LOCATION_OFF, 9_000))
    }

    @Test fun `reset forgets the block`() {
        val t = NoCellsCause.Tracker()
        t.onNoCells(Cause.LOCATION_OFF, 0)
        t.reset()
        assertNull(t.current)
        assertNull(t.onCells(99_000))
    }

    @Test fun `a clock that goes back never gives a negative gap`() {
        val t = NoCellsCause.Tracker()
        t.onNoCells(Cause.LOCATION_OFF, 50_000)
        assertEquals("Registro reanudado: 0 s sin celdas (ubicación apagada).", t.onCells(10_000))
    }

    @Test fun `gap text`() {
        assertEquals("0 s", NoCellsLog.gapText(-5))
        assertEquals("59 s", NoCellsLog.gapText(59_999))
        assertEquals("1 min", NoCellsLog.gapText(60_000))
        assertEquals("59 min", NoCellsLog.gapText(3_599_000))
        assertEquals("1 h 00 min", NoCellsLog.gapText(3_600_000))
        assertEquals("3 h 05 min", NoCellsLog.gapText(3 * 3_600_000L + 5 * 60_000L))
        assertEquals("2 d 4 h", NoCellsLog.gapText(2 * 86_400_000L + 4 * 3_600_000L + 30 * 60_000L))
    }

    @Test fun `the lines carry no coordinates and no cell identity`() {
        val all = listOf(NoCellsLog.LOCATION_OFF, NoCellsLog.NO_PRECISE_LOCATION, NoCellsLog.LOCATION_BACK, NoCellsLog.PERMISSION_BACK,
            NoCellsLog.resumed(120_000, Cause.LOCATION_OFF), NoCellsLog.resumed(120_000, Cause.NO_PRECISE_LOCATION))
        all.forEach { line -> assertFalse(line, Regex("\\d{5,}|\\d+\\.\\d{3,}").containsMatchIn(line)) }
    }
}
