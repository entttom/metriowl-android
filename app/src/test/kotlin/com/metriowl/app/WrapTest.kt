package com.metriowl.app

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.metriowl.designsystem.Choice
import com.metriowl.designsystem.Wrap
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WrapTest {
    @get:Rule val ui = createComposeRule()

    @Test fun breaksIntoLinesAndFollowsChangedContent() {
        var count by mutableIntStateOf(3)
        ui.setContent {
            Wrap(Modifier.width(100.dp).testTag("wrap"), gap = 10.dp) {
                repeat(count) { Box(Modifier.size(40.dp, 20.dp).testTag("$it")) }
            }
        }
        ui.onNodeWithTag("1").assertLeftPositionInRootIsEqualTo(50.dp).assertTopPositionInRootIsEqualTo(0.dp)
        ui.onNodeWithTag("2").assertLeftPositionInRootIsEqualTo(0.dp).assertTopPositionInRootIsEqualTo(30.dp)
        ui.runOnIdle { count = 1 }
        ui.onNodeWithTag("wrap").assertHeightIsEqualTo(20.dp)
        ui.runOnIdle { count = 0 }
        ui.onNodeWithTag("wrap").assertHeightIsEqualTo(0.dp)
    }

    @Test fun choiceKeepsItsTextOnOneLineInAScrollingRow() {
        ui.setContent {
            Row(Modifier.width(120.dp).horizontalScroll(rememberScrollState())) {
                Choice("Status", "open", mapOf("open" to "Waiting for user")) {}
            }
        }
        ui.onNodeWithText("Status: Waiting for user").assertHeightIsAtLeast(40.dp)
        assertTrue(ui.onNodeWithText("Status: Waiting for user").fetchSemanticsNode().size.let { it.width > it.height })
    }

    @Test fun spreadPutsTheValueAtTheEndOrBelow() {
        var value by mutableStateOf(30.dp)
        ui.setContent {
            Wrap(Modifier.width(100.dp), gap = 10.dp, spread = true) {
                Box(Modifier.size(40.dp, 20.dp))
                Box(Modifier.size(value, 20.dp).testTag("value"))
            }
        }
        ui.onNodeWithTag("value").assertLeftPositionInRootIsEqualTo(70.dp).assertTopPositionInRootIsEqualTo(0.dp)
        ui.runOnIdle { value = 80.dp }
        ui.onNodeWithTag("value").assertLeftPositionInRootIsEqualTo(0.dp).assertTopPositionInRootIsEqualTo(30.dp)
    }
}
