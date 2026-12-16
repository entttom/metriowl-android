package com.metriowl.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.metriowl.core.tr
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

abstract class NotificationPermissionScenario {
    @get:Rule val ui = createComposeRule()

    @Test fun explanationHasOneNeutralActionAndNoSkip() {
        var requests = 0
        ui.setContent { PermissionExplanation { requests++ } }
        ui.onAllNodes(hasClickAction()).assertCountEquals(1)
        ui.onNodeWithText(tr("Continue", "Weiter")).assertIsDisplayed().performClick()
        ui.runOnIdle { assertEquals(1, requests) }
    }
}
