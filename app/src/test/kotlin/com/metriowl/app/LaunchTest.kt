package com.metriowl.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.metriowl.core.tr
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Real exported Activity + Compose, no account, Google services, relay or network. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-w390dp-h844dp-port-notnight")
class LaunchTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test
    @Config(sdk = [33], qualifiers = "de-rDE-w840dp-h960dp-land-night")
    fun tabletReceivesQrLinkWithoutStartingAuthentication() {
        val link = android.net.Uri.parse("https://metriowl.com/connect#https%3A%2F%2Fteam.example")
        val instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        ui.runOnIdle {
            instrumentation.callActivityOnNewIntent(ui.activity,
                android.content.Intent(android.content.Intent.ACTION_VIEW, link))
        }
        ui.waitUntil(15_000) { ui.onAllNodesWithText("https://team.example").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("https://team.example").assertIsDisplayed()
        ui.onNodeWithText("Adresse prüfen").assertIsEnabled()
        ui.onNodeWithText("Bestätigen und anmelden").assertDoesNotExist()
    }

    @Test fun realLauncherRejectsHttpAndAllowsCorrection() {
        val title = tr("Connect a workspace", "Arbeitsbereich verbinden")
        ui.waitUntil(15_000) { ui.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(title).assertIsDisplayed()
        ui.onNodeWithText(tr("Try the demo", "Demo ausprobieren")).assertHasClickAction()
        val field = ui.onNode(hasSetTextAction())
        field.performTextInput("http://insecure.example")
        ui.onNodeWithText(tr("Check address", "Adresse prüfen")).performClick()
        val error = tr("Enter an HTTPS address without a path.", "HTTPS-Adresse ohne Pfad eingeben.")
        ui.waitUntil(10_000) { ui.onAllNodesWithText(error).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(error).assertExists()
        ui.onNodeWithText(tr("Retry", "Erneut versuchen")).assertHasClickAction()
        field.performTextReplacement("team.example")
        ui.onNodeWithText(error).assertDoesNotExist()
        ui.onNodeWithText(tr("Check address", "Adresse prüfen")).assertIsEnabled()
    }
}
