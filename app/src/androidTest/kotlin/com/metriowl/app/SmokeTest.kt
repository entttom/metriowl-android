package com.metriowl.app

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.metriowl.core.*
import com.metriowl.designsystem.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.junit.*
import org.junit.runner.RunWith

/** Fresh debug emulator only. No account, password, server or Google services required. */
@RunWith(AndroidJUnit4::class)
class SmokeTest {
    @get:Rule val ui = createComposeRule()

    @Test fun demoAndAddressAreVisibleWithoutSigningIn() {
        val api = Client.get(InstrumentationRegistry.getInstrumentation().targetContext)
        ui.setContent {
            OwlTheme("dark") {
                CompositionLocalProvider(Api provides api, Bar provides remember { SnackbarHostState() }) {
                    Connect("https://team.example")
                }
            }
        }
        ui.onNodeWithText("https://team.example").assertExists()
        ui.onNodeWithText(tr("Try the demo", "Demo ausprobieren")).assertHasClickAction()
    }

    // Android's regex engine (ICU) rejects an unescaped "}" that the JVM accepts, so only a device run catches it.
    @Test fun requestPathsBuildWithAndroidRegex() {
        Assert.assertEquals("/api/v1/reviews/abc-1", Call(Op.reviews_review_get, "abc-1").path)
    }

    @Test fun navigatesFromCachedHomeToReviewsAndBack() {
        val api = Client.get(InstrumentationRegistry.getInstrumentation().targetContext)
        runBlocking { api.start() }
        Assume.assumeTrue(api.state.value == null)
        val account = Account("https://team.example", json("capabilities" to JSONArray(listOf("home-summary"))),
            json("id" to "test", "workspace" to json("name" to "Sample Workspace")), setOf("reviews:read","support:read"))
        val path = Call(Op.home_summary_get).path
        runBlocking(Dispatchers.IO) {
            api.store.write(account.key, path, Snapshot(json("data" to json("rating" to json("average" to 4.5)))))
        }
        try {
            api.state.value = account
            ui.setContent {
                OwlTheme("light") {
                    CompositionLocalProvider(Api provides api, Session provides account,
                        Online provides false, Bar provides remember { SnackbarHostState() }) {
                        Shell("", {}, {})
                    }
                }
            }
            ui.onNodeWithText("Sample Workspace").assertIsDisplayed()
            ui.onNode(hasText("Reviews") and hasClickAction()).performClick()
            ui.waitUntil(10_000) { ui.onAllNodesWithText("Reviews").fetchSemanticsNodes().size >= 2 }
            ui.onNode(hasText(tr("Today", "Heute")) and hasClickAction()).performClick()
            ui.onNodeWithText("Sample Workspace").assertIsDisplayed()
        } finally {
            runBlocking(Dispatchers.IO) { api.store.remove(account.key, path) }
            api.state.value = null
        }
    }
}
