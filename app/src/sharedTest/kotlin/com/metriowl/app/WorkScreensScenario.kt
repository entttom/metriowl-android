package com.metriowl.app

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.metriowl.core.*
import com.metriowl.designsystem.*
import com.metriowl.reviews.Review
import com.metriowl.support.Chat
import org.json.JSONArray
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Runs against the real feature screens, with an isolated, offline cache. */
abstract class WorkScreensScenario {
    @get:Rule val ui = createComposeRule()

    private fun await(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        ui.waitUntil(timeoutMillis = 10_000) { ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        return ui.onNode(matcher)
    }

    private val cache = ReportFixtures()
    private val client = Client(cache)

    private fun render(role: String, content: @Composable () -> Unit) {
        val user = json("id" to "team-member", "role" to role)
        val permissions = setOf("reviews:read", "support:read") +
            if (role == "editor") setOf("responses:write", "reviews:write", "support:write") else emptySet()
        val account = Account("https://team.example", json(), json("id" to "work-test", "user" to user), permissions)
        client.state.value = account

        fun preload(call: Call, body: Any) {
            cache.write(account.key, call.path, Snapshot(json("data" to body), cached = true))
        }
        preload(Call(Op.reviews_review_get, "review-1"), json(
            "id" to "review-1", "body" to "Review from the store", "rating" to 4, "appName" to "Workshop",
            "editVersion" to 5, "assignedUserId" to "team-member",
            "youCan" to json("work" to true, "respond" to true),
            "notes" to JSONArray(listOf(json("body" to "Private review note")))
        ))
        preload(Call(Op.support_conversation_get, "chat-1"), json(
            "id" to "chat-1", "subject" to "Photo question", "appId" to "owl", "status" to "open",
            "messages" to JSONArray(listOf(
                json("id" to "m1", "authorKind" to "user", "body" to "Could you help?"),
                json("id" to "m2", "authorKind" to "team", "internal" to true, "body" to "Check version first")
            ))
        ))
        ui.setContent {
            OwlTheme("dark") {
                CompositionLocalProvider(Api provides client, Session provides account, Online provides false,
                    Bar provides remember { SnackbarHostState() }, LocalShortcuts provides remember { Shortcuts() }) {
                    content()
                }
            }
        }
    }

    @Test fun cachedReviewRemainsReadableButViewerCannotReply() {
        render("viewer") { Review("review-1", "") }
        await(hasText("Review from the store")).assertExists()
        ui.onNodeWithText("Private review note").assertExists()
        ui.onNode(hasSetTextAction()).assertDoesNotExist()
    }

    @Test fun offlineReviewDraftSurvivesReopeningAndCannotBeSubmitted() {
        val visible = mutableStateOf(true)
        render("editor") { if (visible.value) Review("review-1", "") }
        val text = "Locally saved reply"
        await(hasSetTextAction() and isEnabled()).performScrollTo().performTextInput(text)
        val key = client.state.value!!.key
        ui.waitUntil(timeoutMillis = 8_000) { cache.read(key, "draft:review-1")?.json?.str("body") == text }
        ui.onNodeWithText(tr("Save draft and review", "Entwurf speichern und ansehen")).assertIsNotEnabled()
        ui.runOnIdle { visible.value = false }
        ui.waitForIdle()
        ui.runOnIdle { visible.value = true }
        await(hasText(text) and hasSetTextAction()).assertExists()
    }

    @Test fun cachedChatShowsInternalNotesWithoutAViewerInput() {
        render("viewer") { Chat("chat-1") }
        await(hasText("Photo question")).assertExists()
        ui.onNode(hasScrollToIndexAction()).performScrollToKey("message:m2")
        ui.onNodeWithText(tr("Internal note · team only", "Interne Notiz · nur fürs Team")).assertExists()
        ui.onNodeWithText("Check version first").assertExists()
        ui.onNode(hasSetTextAction()).assertDoesNotExist()
    }

    @Test fun chatOpensAtTheNewestMessageWithTheReplyFieldBelow() {
        render("editor") { Chat("chat-1") }
        await(hasText("Check version first")).assertIsDisplayed()
        val newest = ui.onNodeWithText("Check version first").fetchSemanticsNode().boundsInRoot
        val field = await(hasSetTextAction()).fetchSemanticsNode().boundsInRoot
        assertTrue("$newest above $field", newest.bottom <= field.top)
    }

    @Test fun internalSupportTextNeverBecomesACustomerReply() {
        render("editor") { Chat("chat-1") }
        await(hasText("Photo question")).assertExists()
        await(hasSetTextAction() and isEnabled()).performTextInput("Public reply")
        val note = tr("Internal note", "Interne Notiz")
        ui.onNodeWithText(note).performScrollTo().performClick()
        ui.onNodeWithText("Public reply").assertDoesNotExist()
        await(hasSetTextAction() and isEnabled()).performTextInput("Do not send")
        ui.onNodeWithText(tr("Save note", "Notiz speichern")).assertIsNotEnabled()
        ui.onNodeWithText(note).performScrollTo().performClick()
        ui.onNodeWithText("Do not send").assertDoesNotExist()
        ui.onNodeWithText("Public reply").assertExists()
        ui.onNodeWithText(tr("Send", "Senden")).assertIsNotEnabled()
    }
}
