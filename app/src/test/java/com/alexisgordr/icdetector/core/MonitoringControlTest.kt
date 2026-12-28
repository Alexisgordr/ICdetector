package com.alexisgordr.icdetector.core

import com.alexisgordr.icdetector.core.MonitoringControl.StartBlock
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 3.2.0 (#62) — User stop: state, storage and the start decision. */
class MonitoringControlTest {

    private class FakeStore(val failing: Boolean = false) : MonitoringControl.Store {
        val writes = ArrayList<Boolean>()
        override fun setStoppedByUser(stopped: Boolean) {
            if (failing) throw IllegalStateException("disk full")
            writes += stopped
        }
    }

    @After fun clear() = MonitoringControl.restore(false)

    private fun block(
        alreadyRunning: Boolean = false, restoreInProgress: Boolean = false, databaseNewer: Boolean = false,
        firstRunPending: Boolean = false, collectionAllowed: Boolean = true, stoppedByUser: Boolean = false,
        explicit: Boolean = false
    ) = MonitoringControl.startBlock(alreadyRunning, restoreInProgress, databaseNewer, firstRunPending, collectionAllowed, stoppedByUser, explicit)

    @Test fun `stop and resume publish and store the decision`() {
        val store = FakeStore()
        assertFalse(MonitoringControl.stoppedByUser.value)
        MonitoringControl.stop(store)
        assertTrue(MonitoringControl.stoppedByUser.value)
        MonitoringControl.resume(store)
        assertFalse(MonitoringControl.stoppedByUser.value)
        assertEquals(listOf(true, false), store.writes)
    }

    @Test fun `a failing store does not lose the decision in memory`() {
        MonitoringControl.stop(FakeStore(failing = true))
        assertTrue(MonitoringControl.stoppedByUser.value)
        MonitoringControl.resume(FakeStore(failing = true))
        assertFalse(MonitoringControl.stoppedByUser.value)
    }

    @Test fun `restore sets the stored value`() {
        MonitoringControl.restore(true)
        assertTrue(MonitoringControl.stoppedByUser.value)
        MonitoringControl.restore(false)
        assertFalse(MonitoringControl.stoppedByUser.value)
    }

    @Test fun `nothing blocks a normal start`() {
        assertEquals(StartBlock.NONE, block())
        assertEquals(StartBlock.NONE, block(explicit = true))
    }

    @Test fun `an automatic start respects the user stop, an explicit one clears it`() {
        assertEquals(StartBlock.STOPPED_BY_USER, block(stoppedByUser = true))
        assertEquals(StartBlock.NONE, block(stoppedByUser = true, explicit = true))
    }

    @Test fun `an explicit start overrides nothing else`() {
        assertEquals(StartBlock.ALREADY_RUNNING, block(alreadyRunning = true, explicit = true))
        assertEquals(StartBlock.RESTORE_IN_PROGRESS, block(restoreInProgress = true, explicit = true))
        assertEquals(StartBlock.DATABASE_NEWER, block(databaseNewer = true, explicit = true))
        assertEquals(StartBlock.FIRST_RUN_PENDING, block(firstRunPending = true, explicit = true))
        assertEquals(StartBlock.RESTORE_PENDING, block(collectionAllowed = false, explicit = true))
    }

    @Test fun `a restore journal on disk blocks the start (the crash of the abandoned restore)`() {
        // Activity recreated while the "save current data" picker was open: restoreInProgress was
        // lost, the journal is still there. Starting the service then crashed the app.
        assertEquals(StartBlock.RESTORE_PENDING, block(collectionAllowed = false))
    }

    @Test fun `the most blocking reason is the one reported`() {
        assertEquals(StartBlock.ALREADY_RUNNING, block(alreadyRunning = true, restoreInProgress = true, databaseNewer = true, firstRunPending = true, collectionAllowed = false, stoppedByUser = true))
        assertEquals(StartBlock.RESTORE_IN_PROGRESS, block(restoreInProgress = true, databaseNewer = true, firstRunPending = true, collectionAllowed = false, stoppedByUser = true))
        assertEquals(StartBlock.DATABASE_NEWER, block(databaseNewer = true, firstRunPending = true, collectionAllowed = false, stoppedByUser = true))
        assertEquals(StartBlock.FIRST_RUN_PENDING, block(firstRunPending = true, collectionAllowed = false, stoppedByUser = true))
        assertEquals(StartBlock.RESTORE_PENDING, block(collectionAllowed = false, stoppedByUser = true))
    }

    @Test fun `the stored key and the terminal line do not change by accident`() {
        assertEquals("monitoring_stopped_by_user", MonitoringControl.PREF_STOPPED_BY_USER)
        assertTrue(MonitoringControl.STOPPED_LINE.startsWith("Monitoreo detenido por el usuario"))
    }
}
