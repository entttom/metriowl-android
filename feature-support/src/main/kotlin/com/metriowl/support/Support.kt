package com.metriowl.support

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.metriowl.core.*
import com.metriowl.designsystem.*
import kotlinx.coroutines.flow.update
import org.json.JSONObject

private val neighbors = WorkNeighbors("chat")

@Composable fun Inbox(initial: String, extra: String = "") {
    val a = Session.current
    val go = Navigate.current
    val browser = LocalUriHandler.current
    val all = mapOf("" to tr("All", "Alle"))
    var app by rememberSaveable(initial) { mutableStateOf(initial) }
    var status by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf("") }
    var platform by rememberSaveable { mutableStateOf("") }
    var assigned by rememberSaveable { mutableStateOf(false) }
    var unread by rememberSaveable(extra) { mutableStateOf(extra == "unread") }
    val read = a.has("support-read-state")
    val filter = InboxFilter(app, status, category, platform, assigned, unread)
    val counts = fetch(Call(Op.support_counts_get, args = filter.args(a, counts = true)))
    val catalog = appCatalog(a.has("support-apps"))
    val apps = mapOf("" to tr("All apps", "Alle Apps")) +
        catalog.rows.associate { it.str("id").ifBlank { it.str("appId") } to it.str("name") }
    WorkList(
        "Support", Call(Op.support_conversations_list, args = filter.args(a)), neighbors,
        controls = {
            if (counts.value != null) Sub(statuses.entries.joinToString(" · ") { (key, label) ->
                "$label: ${counts.data.optInt(if (key == "waiting_for_user") "waitingForUser" else key)}"
            })
            Actions {
                Choice("App", app, apps) { app = it }
                Choice("Status", status, all + statuses) { status = it }
            }
            Actions {
                Choice(tr("Category", "Kategorie"), category, all + categories) { category = it }
                Choice(tr("Platform", "Plattform"), platform, all + platforms) { platform = it }
            }
            Actions {
                if (a.has("support-search")) FilterChip(assigned, { assigned = !assigned },
                    { Text(tr("Assigned to me", "Mir zugewiesen")) })
                if (read) FilterChip(unread, { unread = !unread }, {
                    val count = if (counts.value == null) "" else " · ${counts.data.optInt("unread")}"
                    Text(tr("Unread", "Ungelesen") + count)
                })
            }
            if (a.admin) TextButton({ browser.openUri("${a.site}/support/announcements") }) {
                Text(tr("Manage announcements on the web", "Ankündigungen im Web verwalten"))
            }
        },
        empty = {
            if (a.has("support-apps") && catalog.value != null && catalog.rows.isEmpty()) {
                Empty(tr("Receive messages from people using your apps. Set up in-app support on the web.",
                    "Hier erhältst du Nachrichten aus deinen Apps. In-App-Support im Web einrichten."))
                TextButton({ browser.openUri("${a.site}/support") }) { Text(tr("Open in browser", "Im Web öffnen")) }
            } else Empty()
        }
    ) { row, _ ->
        Panel({ go("chat/${row.str("id")}") }) {
            val fresh = read && row.optBoolean("unread")
            if (fresh) Sub(tr("Unread", "Ungelesen"))
            Text(row.str("subject"), fontWeight = if (fresh) FontWeight.Bold else FontWeight.Medium)
            Text(row.str("preview"))
            Sub(listOfNotNull(
                row.str("appName"), categories[row.str("category")], platforms[row.obj("installation").str("platform")],
                statuses[row.str("status")], assignee(row, a.user.str("id")), eventTime(row.str("lastMessageAt"))
            ).filter(String::isNotBlank).joinToString(" · "))
        }
    }
}

@Volatile var activeConversation = ""
    private set

@Composable fun Chat(id: String, sidePanePresent: Boolean = false) {
    val api = Api.current
    val a = Session.current
    val browser = LocalUriHandler.current
    val go = Navigate.current
    val run = action()
    val paging = a.has("support-message-paging")
    var resumed by remember(id) { mutableStateOf(false) }
    var history by remember(a, id) { mutableStateOf(MessageHistory()) }
    var aiError by remember(a, id) { mutableStateOf("") }
    val poll = if (resumed) 5000L else 0L
    val thread = fetch(Call(Op.support_conversation_get, id), if (!paging) poll else 0)
    val data = thread.data
    val known = data.str("id") == id
    val latest = fetch(if (known && paging) Call(Op.support_conversation_messages_list, id) else null, poll)
    val part = if (history.cursor.isEmpty() || !paging) latest
        else fetch(Call(Op.support_conversation_messages_list, id, mapOf("cursor" to history.cursor)))
    val online = Online.current && thread.writable && (!paging || latest.writable)
    val unavailable = listOf(thread, latest, part).any { it.error?.status in setOf(403, 404) }
    val recent = if (paging && latest.value != null) latest.rows else data.list("messages").asReversed()
    val messages = remember(thread, history, latest, part) {
        if (!known || unavailable) emptyList()
        else history.merge(recent, if (history.cursor.isEmpty()) emptyList() else part.rows)
    }
    val tracker = remember(a, id) { ReadTracker() }
    val newest = recent.firstOrNull()?.str("id").orEmpty()
    val refresh = Refresh.current
    val write = a.canReply()
    val aids = a.has("support-reply-aids") && write
    val me = a.user.str("id")
    neighbors.Shortcuts(id)

    LifecycleResumeEffect(id) {
        resumed = true
        onPauseOrDispose { resumed = false }
    }
    DisposableEffect(id, resumed, known, unavailable) {
        if (resumed && known && !unavailable) activeConversation = id
        onDispose { if (activeConversation == id) activeConversation = "" }
    }
    LaunchedEffect(newest, online, resumed, refresh) {
        if (resumed && online && !unavailable && a.has("support-read-state")) {
            try {
                if (tracker.acknowledge(newest) {
                    api.write(a, Call(Op.support_conversation_read, id), refresh = false)
                }) api.revision.update { it + 1 }
            } catch (_: Failure) {
                // A failed receipt is retried on refresh/re-entry, never in a tight loop.
            }
        }
    }
    if (unavailable) {
        Page("Support") {
            Empty(tr("This chat is unavailable or you no longer have access.",
                "Dieser Chat ist nicht mehr verfügbar oder du hast keinen Zugriff mehr."))
            Button({ go("support") }) { Text(tr("Back to support", "Zurück zu Support")) }
        }
        return
    }

    val scroll = rememberLazyListState()
    val editor = if (known && write) rememberReplyEditor(
        id, data.str("appId"), online, aiError.isBlank(),
        reveal = { scroll.scrollToItem(if (messages.isEmpty()) 1 else 2) }, unavailable = { aiError = it }
    ) else null
    LazyColumn(
        Modifier.fillMaxSize(), state = scroll, contentPadding = PaddingValues(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item("conversation") {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Heading(data.str("subject").ifBlank { "Support" })
                Status(thread)
                if (!known) return@Column
                val install = data.obj("installation")
                Sub(listOfNotNull(
                    data.str("appName"), categories[data.str("category")], platforms[install.str("platform")],
                    install.str("locale"), statuses[data.str("status")], assignee(data, me)
                ).filter(String::isNotBlank).joinToString(" · "))
                if (write && online) Actions {
                    Choice("Status", data.str("status"), statuses) { value ->
                        run { api.write(a, Call(Op.support_conversation_status_set, id), json("status" to value)) }
                    }
                    val own = data.str("assigneeId") == me
                    if (me.isNotBlank()) OutlinedButton({ run {
                        api.write(a, Call(Op.support_conversation_assign, id), json("assignee_id" to if (own) null else me))
                    } }) { Text(if (own) tr("Unassign", "Zuweisung aufheben") else tr("Claim", "Übernehmen")) }
                }
                TextButton({ browser.openUri("${a.site}/support/$id") }) {
                    Text(if (a.admin) tr("Manage chat on the web", "Chat im Web verwalten")
                        else tr("Open chat in browser", "Chat im Browser öffnen"))
                }
                if (paging && (latest.busy || latest.error != null)) Status(latest)
                if (aiError.isNotBlank()) {
                    Sub(aiError)
                    TextButton({ aiError = "" }) { Text(tr("Enable AI retry", "KI erneut versuchen")) }
                }
            }
        }
        // Put the latest message before the editor, even on compact displays.
        messages.firstOrNull()?.let { row ->
            item("message:" + row.str("id")) {
                Message(row, id, data.str("appId"), !sidePanePresent, aids, online && aiError.isBlank()) { aiError = it }
            }
        }
        if (editor != null) item("reply") { editor() }
        items(messages.drop(1), key = { "message:" + it.str("id") }) { row ->
            Message(row, id, data.str("appId"), !sidePanePresent, aids, online && aiError.isBlank()) { aiError = it }
        }
        if (history.cursor.isNotEmpty() && (part.busy || part.error != null)) item("page-status") {
            Column { Status(part) }
        }
        val next = part.value?.cursor.orEmpty()
        if (paging && history.canLoad(next) && !part.busy) item("older") {
            OutlinedButton({ history = history.load(messages, next) }) {
                Text(tr("Older messages", "Ältere Nachrichten"))
            }
        }
    }
}

@Composable private fun Message(
    row: JSONObject, chatId: String, appId: String, inlineDiagnostics: Boolean,
    aids: Boolean, enabled: Boolean, unavailable: (String) -> Unit
) {
    val a = Session.current
    val api = Api.current
    val run = action()
    Panel {
        Heading(author(row))
        Sub(eventTime(row.str("createdAt")))
        if (row.str("body").isNotBlank()) Text(row.str("body"))
        row.list("attachments").forEach { image -> key(image.str("id")) { ImageAttachment(image.str("id")) } }
        if (inlineDiagnostics && row.str("authorKind") == "user") {
            var expanded by rememberSaveable { mutableStateOf(false) }
            TextButton({ expanded = !expanded }) { Text(tr("Diagnostics", "Diagnose")) }
            if (expanded) DiagnosticDetails(row.obj("diagnostics"), appId)
        }
        var translation by remember(row.str("id")) { mutableStateOf("") }
        if (aids && mayTranslate(row)) TextButton({ run {
            try {
                translation = api.write(a, Call(Op.support_translate, chatId),
                    json("target" to language, "text" to row.str("body")), false).str("text")
            } catch (e: Failure) { if (e.status == 409) unavailable(e.label()) else throw e }
        } }, enabled = enabled) { Text(tr("Translate", "Übersetzen")) }
        if (translation.isNotEmpty()) Text(translation)
    }
}

@Composable fun ChatDiagnostics(id: String) {
    val thread = fetch(Call(Op.support_conversation_get, id))
    Page(tr("Diagnostics", "Diagnose")) {
        Status(thread)
        if (thread.data.str("id") != id) return@Page
        val latest = thread.data.list("messages").lastOrNull { it.str("authorKind") == "user" }
        DiagnosticDetails(latest?.obj("diagnostics") ?: JSONObject(), thread.data.str("appId"))
    }
}

@Composable private fun DiagnosticDetails(diagnostic: JSONObject, appId: String) {
    val a = Session.current
    val browser = LocalUriHandler.current
    val facts = listOf("platform", "appVersion", "appBuild", "osName", "osVersion", "deviceModel")
    Sub(facts.map { diagnostic.str(it) }.filter(String::isNotBlank).joinToString(" · "))
    if (!diagnostic.has("recentEvents") && !diagnostic.has("appBuild")) {
        Sub(tr("No further diagnostics were shared.", "Keine weiteren Diagnosedaten übermittelt."))
    }
    val events = diagnostic.list("recentEvents")
    val errors = diagnostic.list("recentErrors")
    if (events.isNotEmpty()) Heading(tr("Recent events", "Letzte Ereignisse"))
    events.forEach { Sub("${eventTime(it.str("at"))} · ${it.str("name")}") }
    if (errors.isNotEmpty()) Heading(tr("Recent errors", "Letzte Fehler"))
    errors.forEach { Text("${eventTime(it.str("occurredAt"))} · ${it.str("errorType")}: ${it.str("message")}") }
    if (a.can("usage:read")) TextButton({ browser.openUri("${a.site}/usage?" + form(mapOf("app" to appId))) }) {
        Text(tr("Usage analytics on the web", "Nutzungsanalyse im Web"))
    }
}
