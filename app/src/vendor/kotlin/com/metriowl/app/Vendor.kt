package com.metriowl.app

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import com.metriowl.core.*
import com.metriowl.designsystem.*
import kotlinx.coroutines.*
import org.json.JSONObject

import android.app.Application
import com.metriowl.sdk.InitOptions
import com.metriowl.sdk.MetriOwl
import com.metriowl.sdk.support.*

/** Only compiled for builds with the manufacturer's public SDK key and a fixed HTTPS origin. */
object Vendor {
    const val available = true
    private lateinit var client: Client
    fun start(application: Application) {
        client = Client.get(application)
        MetriOwl.instance.initialize(application, BuildConfig.VENDOR_PUBLIC_KEY,
            InitOptions(host = origin(BuildConfig.VENDOR_ORIGIN), sendsInstallationId = false))
    }
    fun opened() {
        // No workspace, route, app name, profile, text or device session may enter analytics.
        if (client.shareUsage.value) {
            MetriOwl.instance.trackEvent("app_opened")
            MetriOwl.instance.flush()
        }
    }

    @Composable fun Feedback() {
        val support = MetriOwl.instance.support
        var selected by rememberSaveable { mutableStateOf("") }
        val drafts = remember { mutableStateMapOf<String, String>() }
        var consent by remember(selected) { mutableStateOf(false) }
        var threads by remember { mutableStateOf<List<Conversation>>(emptyList()) }
        var messages by remember(selected) { mutableStateOf<List<Message>>(emptyList()) }
        val run = action()
        var revision by remember { mutableIntStateOf(0) }
        var error by remember { mutableStateOf(false) }
        var sending by remember { mutableStateOf(false) }
        var pending by remember { mutableStateOf<List<PendingMessage>>(emptyList()) }
        LaunchedEffect(support) {
            support.setAppStateProvider { json("system" to "Android ${android.os.Build.VERSION.RELEASE}") }
            support.start()
            support.updates.collect { change ->
                if (change == SupportUpdate.Outbox) pending = support.pendingMessages()
            }
        }
        LaunchedEffect(selected, revision) {
            pending = support.pendingMessages()
            try {
                if (selected.isEmpty()) threads = support.conversations()
                else {
                    val thread = support.conversation(selected)
                    messages = thread.messages
                    if (thread.unread > 0) support.markRead(selected)
                }
                error = false
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = true }
        }
        Page(tr("Help & feedback", "Hilfe und Feedback")) {
            Text(tr("Messages go to the manufacturer, not your workspace. Don't include account or workspace data.",
                "Nachrichten gehen an den Hersteller, nicht an deinen Arbeitsbereich. Bitte keine Kontodaten oder Arbeitsinhalte senden."))
            if (error) Text(Failure(0).label())
            InlineButton(tr("Refresh","Aktualisieren")) { revision++ }
            if (selected.isEmpty()) {
                threads.forEach { thread ->
                    Panel({ if (!sending) selected = thread.id }) {
                        Heading(thread.subject?.takeIf { it.isNotBlank() } ?: tr("Conversation", "Unterhaltung"))
                        Sub(thread.preview.orEmpty())
                    }
                }
            } else {
                TextButton({ selected = "" }, enabled = !sending) { Text(tr("All conversations", "Alle Unterhaltungen")) }
                messages.forEach { item ->
                    Panel {
                        Heading(if (item.author == MessageAuthor.User) tr("You", "Du") else "MetriOwl")
                        Text(item.body)
                    }
                }
            }
            pending.filter { it.conversationId.orEmpty() == selected }.forEach { item ->
                Panel {
                    Sub(if (item.failureDetail == null) tr("Queued for sending", "Wird später gesendet")
                        else tr("Not sent", "Nicht gesendet"))
                    Text(item.body)
                    TextButton({ support.discardPending(item.id); pending = support.pendingMessages() }) {
                        Text(tr("Discard", "Verwerfen"))
                    }
                }
            }
            val body = drafts[selected].orEmpty()
            OutlinedTextField(body, { if (it.length <= 8_000) drafts[selected] = it }, Modifier.fillMaxWidth(), minLines = 3,
                enabled = !sending, label = { Text(tr("Message","Nachricht")) })
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(consent, { consent = it }, enabled = !sending)
                Text(tr("Include diagnostics: app version, Android version and session ID",
                    "Diagnose beifügen: App-Version, Android-Version und Sitzungs-ID"))
            }
            Button({ run {
                val thread = selected
                sending = true
                try {
                    if (thread.isEmpty()) {
                        val result = support.createConversation(NewConversationDraft(ConversationCategory.Question,
                            body, "MetriOwl Android", diagnosticsConsent = consent))
                        if (result is ConversationSubmission.Sent) selected = result.conversation.id
                    } else support.send(MessageDraft(body, diagnosticsConsent = consent), thread)
                    drafts.remove(thread)
                    consent = false
                    revision++
                } finally { sending = false }
            } }, Modifier.fillMaxWidth(), enabled = body.isNotBlank() && !sending && Online.current) {
                Text(tr("Send","Senden"))
            }
        }
    }
}
