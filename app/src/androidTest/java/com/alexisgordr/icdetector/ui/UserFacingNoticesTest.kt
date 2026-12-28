package com.alexisgordr.icdetector.ui

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.alexisgordr.icdetector.R
import com.alexisgordr.icdetector.core.NoCellsCause
import com.alexisgordr.icdetector.core.PlmnLabel
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/**
 * 3.2.0, phase 2 — The notices and the fitted values of the main screen, on a device:
 * stopped by the user (#62), no cells because of Location or the permission (#64), and the
 * MCC / MNC value that lost the MNC on narrow columns (#60).
 */
class UserFacingNoticesTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun userStopShowsItsStateAndResumes() {
        var resumed = 0
        compose.setContent { MonitoringUserStoppedNotice(stopped = true, onResume = { resumed++ }) }
        compose.onNodeWithText(context.getString(R.string.monitoring_user_stopped_title)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.monitoring_user_stopped_body)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.monitoring_stopped_resume)).performClick()
        assertEquals(1, resumed)
    }

    @Test fun userStopShowsNothingWhileMonitoringRuns() {
        compose.setContent { MonitoringUserStoppedNotice(stopped = false) }
        compose.onNodeWithText(context.getString(R.string.monitoring_user_stopped_title)).assertDoesNotExist()
    }

    @Test fun locationOffSaysNothingIsRecordedAndOpensItsSettings() {
        val opened = ArrayList<NoCellsCause.Cause>()
        compose.setContent { NoCellsNotice(NoCellsCause.Cause.LOCATION_OFF, onOpenSettings = { opened += it }) }
        compose.onNodeWithText(context.getString(R.string.no_cells_location_off)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.no_cells_location_off_body)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.open_location_settings)).performClick()
        assertEquals(listOf(NoCellsCause.Cause.LOCATION_OFF), opened)
    }

    @Test fun missingPermissionHasItsOwnTextAndButton() {
        val opened = ArrayList<NoCellsCause.Cause>()
        compose.setContent { NoCellsNotice(NoCellsCause.Cause.NO_PRECISE_LOCATION, onOpenSettings = { opened += it }) }
        compose.onNodeWithText(context.getString(R.string.no_cells_no_precise_location)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.open_app_permissions)).performClick()
        assertEquals(listOf(NoCellsCause.Cause.NO_PRECISE_LOCATION), opened)
    }

    @Test fun airplaneNoSignalAndCellsShowNoCard() {
        // One composition for the three cases: a test rule accepts a single setContent.
        val shown = mutableStateOf<NoCellsCause.Cause?>(NoCellsCause.Cause.AIRPLANE)
        compose.setContent { NoCellsNotice(shown.value) }
        listOf(NoCellsCause.Cause.AIRPLANE, NoCellsCause.Cause.NO_SIGNAL, null).forEach { cause ->
            shown.value = cause
            compose.waitForIdle()
            compose.onNodeWithText(context.getString(R.string.no_cells_location_off)).assertDoesNotExist()
            compose.onNodeWithText(context.getString(R.string.no_cells_no_precise_location)).assertDoesNotExist()
        }
    }

    /** The reported case: a column of about 57 dp. The whole value is on screen, MNC included. */
    @Test fun plmnInANarrowColumnKeepsItsMnc() {
        compose.setContent {
            Box(Modifier.width(57.dp)) {
                FittedMonoText(
                    PlmnLabel.spaced("226", "10"), 12f, Color.White, FontWeight.Bold,
                    fitted = { maxChars -> PlmnLabel.text("226", "10", maxChars) }
                )
            }
        }
        compose.onNodeWithText("226/10").assertIsDisplayed()
        compose.onNodeWithText("226 / 10").assertDoesNotExist()
    }

    @Test fun plmnInAWideColumnKeepsItsSpaces() {
        compose.setContent {
            Box(Modifier.width(120.dp)) {
                FittedMonoText(
                    PlmnLabel.spaced("226", "10"), 12f, Color.White, FontWeight.Bold,
                    fitted = { maxChars -> PlmnLabel.text("226", "10", maxChars) }
                )
            }
        }
        compose.onNodeWithText("226 / 10").assertIsDisplayed()
    }

    @Test fun aLongValueShrinksInsteadOfLosingCharacters() {
        compose.setContent {
            Box(Modifier.width(60.dp)) { FittedMonoText("12345678901", 13f, Color.White, FontWeight.Bold) }
        }
        compose.onNodeWithText("12345678901").assertIsDisplayed()
    }
}
