package com.metriowl.support

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.metriowl.core.*
import com.metriowl.designsystem.*
import kotlinx.coroutines.flow.update
import org.json.JSONObject

private val neighbors = WorkNeighbors("chat")

/** Filters per list, kept above the panes so that folding or resizing the window does not reset them. */
typealias InboxFilters = androidx.compose.runtime.snapshots.SnapshotStateMap<String, InboxFilter>

@Composable fun rememberInboxFilters(): InboxFilters = rememberSaveable(saver = Saver<InboxFilters, ArrayList<ArrayList<String>>>(
    save = { map -> ArrayList(map.map { (key, value) -> ArrayList(listOf(key) + value.fields()) }) },
    restore = { rows -> mutableStateMapOf<String, InboxFilter>().apply {
        rows.forEach { put(it.first(), InboxFilter.from(it.drop(1))) }
    } }
)) { mutableStateMapOf<String, InboxFilter>() }

@Composable fun Inbox(initial: String, extra: String = "", filters: InboxFilters = rememberInboxFilters()) {
    val a = Session.current
    val go = Navigate.current
    val browser = LocalUriHandler.current
    val all = mapOf("" to tr("All", "Alle"))
    val slot = "$initial/$extra"
    val filter = filters[slot] ?: InboxFilter(app = initial, unread = extra == "unread")
    fun change(next: InboxFilter) { filters[slot] = next }
    val read = a.has("support-read-state")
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
                if (read) FilterChip(filter.unread, { change(filter.copy(unread = !filter.unread)) }, {
                    val count = if (counts.value == null) "" else " · ${counts.data.optInt("unread")}"
                    Text(tr("Unread", "Ungelesen") + count)
                })
                if (a.has("support-search")) FilterChip(filter.assigned, { change(filter.copy(assigned = !filter.assigned)) },
                    { Text(tr("Assigned to me", "Mir zugewiesen")) })
            }
            Actions {
                Choice("App", filter.app, apps) { change(filter.copy(app = it)) }
                Choice("Status", filter.status, all + statuses) { change(filter.copy(status = it)) }
                Choice(tr("Category", "Kategorie"), filter.category, all + categories) { change(filter.copy(category = it)) }
                Choice(tr("Platform", "Plattform"), filter.platform, all + platforms) { change(filter.copy(platform = it)) }
            }
        },
        empty = {
            if (a.has("support-apps") && catalog.value != null && catalog.rows.isEmpty()) {
                Empty(tr("Receive messages from people using your apps. Set up in-app support on the web.",
                    "Hier erhältst du Nachrichten aus deinen Apps. In-App-Support im Web einrichten."))
                Panel { LinkRow(tr("Open in browser", "Im Web öffnen"), external = true) { browser.openUri("${a.site}/support") } }
            } else Empty()
        },
        footer = {
            if (a.admin) Panel {
                LinkRow(tr("Manage announcements on the web", "Ankündigungen im Web verwalten"), external = true) {
                    browser.openUri("${a.site}/support/announcements")
                }
            }
        }
    ) { row, _ ->
        val id = row.str("id")
        Panel({ go("chat/$id") }, selected = Selection.current == id) {
            val fresh = read && row.optBoolean("unread")
            TitleRow(row.str("subject").ifBlank { row.str("preview").lineSequence().first().take(80) }.ifBlank { "Support" },
                eventTime(row.str("lastMessageAt")), if (fresh) FontWeight.Bold else FontWeight.Medium)
            if (row.str("subject").isNotBlank()) Preview(row.str("preview"), 2)
            Sub(listOfNotNull(row.str("appName"), categories[row.str("category")],
                platforms[row.obj("installation").str("platform")]).filter(String::isNotBlank).joinToString(" · "))
            Pills {
                if (fresh) Pill(tr("Unread", "Ungelesen"), Tone.Accent)
                Pill(statuses[row.str("status")].orEmpty(), if (row.str("status") == "resolved") Tone.Good else Tone.Neutral)
                Pill(assignee(row, a.user.str("id")))
            }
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
    // The newest message is item 0. Follow it only for people who are already at the end of the chat.
    LaunchedEffect(newest) { if (scroll.firstVisibleItemIndex <= 1) scroll.animateScrollToItem(0) }
    val editor = if (known && write) rememberReplyEditor(
        id, data.str("appId"), online, aiError.isBlank(), unavailable = { aiError = it }
    ) else null
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val reserve = maxHeight * .6f
        Column(Modifier.fillMaxSize().wrapContentWidth().widthIn(max = PageWidth)) {
            Column(Modifier.fillMaxWidth().padding(start = 18.dp, end = 6.dp, top = 6.dp, bottom = 6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val install = data.obj("installation")
                    Column(Modifier.weight(1f)) {
                        Heading(data.str("subject").ifBlank { "Support" })
                        if (known) Sub(listOfNotNull(
                            data.str("appName"), categories[data.str("category")], platforms[install.str("platform")],
                            install.str("locale")
                        ).filter(String::isNotBlank).joinToString(" · "))
                    }
                    if (known) ChatMenu(data, me, write && online) { op, body -> run { api.write(a, Call(op, id), body) } }
                }
                if (known) Pills {
                    Pill(statuses[data.str("status")].orEmpty(), if (data.str("status") == "resolved") Tone.Good else Tone.Accent)
                    Pill(assignee(data, me))
                }
                Status(thread)
                if (paging && latest.error != null && thread.error == null) Status(latest)
                if (aiError.isNotBlank()) {
                    Sub(aiError)
                    InlineButton(tr("Enable AI retry", "KI erneut versuchen")) { aiError = "" }
                }
            }
            HorizontalDivider()
            // Oldest at the top, newest at the end next to the reply field, as in every messenger. Short chats start at the top.
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(), state = scroll, reverseLayout = true,
                contentPadding = PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.Top)
            ) {
                items(messages, key = { "message:" + it.str("id") }) { row ->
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
            if (editor != null) {
                HorizontalDivider()
                // Large text, photos or a restored original must never push the chat off the screen.
                Column(Modifier.fillMaxWidth().heightIn(max = reserve).verticalScroll(rememberScrollState())) { editor() }
            }
        }
    }
}

@Composable private fun ChatMenu(data: JSONObject, me: String, editable: Boolean, change: (Op, JSONObject) -> Unit) {
    val a = Session.current
    val browser = LocalUriHandler.current
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton({ open = true }) { Icon(Icons.Default.MoreVert, tr("Status and assignment", "Status und Zuweisung")) }
        DropdownMenu(open, { open = false }) {
            if (editable) {
                val own = data.str("assigneeId") == me
                if (me.isNotBlank()) DropdownMenuItem(
                    { Text(if (own) tr("Unassign", "Zuweisung aufheben") else tr("Claim", "Übernehmen")) },
                    { open = false; change(Op.support_conversation_assign, json("assignee_id" to if (own) null else me)) })
                HorizontalDivider()
                statuses.forEach { (key, label) ->
                    val current = key == data.str("status")
                    DropdownMenuItem({ Text(label) }, {
                        open = false
                        if (!current) change(Op.support_conversation_status_set, json("status" to key))
                    }, modifier = Modifier.semantics { selected = current },
                        trailingIcon = if (current) ({ Icon(Icons.Default.Check, null) }) else null)
                }
                HorizontalDivider()
            }
            DropdownMenuItem({ Text(if (a.admin) tr("Manage chat on the web", "Chat im Web verwalten")
                else tr("Open chat in browser", "Chat im Browser öffnen")) },
                { open = false; browser.openUri("${a.site}/support/${data.str("id")}") },
                trailingIcon = { Icon(OwlIcons.Web, null, Modifier.size(18.dp)) })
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
    val internal = row.optBoolean("internal")
    val fromUser = row.str("authorKind") == "user"
    val scheme = MaterialTheme.colorScheme
    // Side, colour, outline and the written author all tell the kinds of message apart.
    Box(Modifier.fillMaxWidth(), contentAlignment = if (fromUser) Alignment.CenterStart else Alignment.CenterEnd) {
        Surface(
            Modifier.padding(start = if (fromUser) 0.dp else 32.dp, end = if (fromUser) 32.dp else 0.dp).widthIn(max = 560.dp),
            shape = RoundedCornerShape(18.dp, 18.dp, if (fromUser) 18.dp else 4.dp, if (fromUser) 4.dp else 18.dp),
            color = when {
                internal -> scheme.surface
                fromUser -> scheme.surfaceContainer
                else -> scheme.secondaryContainer
            },
            border = if (internal) BorderStroke(1.dp, scheme.outline) else null
        ) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Wrap {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (internal) Icon(Icons.Default.Lock, null, Modifier.size(14.dp))
                        Text(author(row), style = MaterialTheme.typography.labelMedium)
                    }
                    Sub(eventTime(row.str("createdAt")))
                }
                if (row.str("body").isNotBlank()) Text(row.str("body"))
                var expanded by rememberSaveable { mutableStateOf(false) }
                var translation by remember(row.str("id")) { mutableStateOf("") }
                if (translation.isNotEmpty()) {
                    HorizontalDivider()
                    Text(translation)
                }
                val diagnosable = inlineDiagnostics && fromUser
                val translatable = aids && mayTranslate(row)
                val pictures = row.list("attachments")
                if (pictures.isNotEmpty() || diagnosable || translatable) Wrap(gap = 8.dp) {
                    pictures.forEach { image -> key(image.str("id")) { ImageAttachment(image.str("id")) } }
                    if (translatable) InlineButton(tr("Translate", "Übersetzen"), enabled) { run {
                        try {
                            translation = api.write(a, Call(Op.support_translate, chatId),
                                json("target" to language, "text" to row.str("body")), false).str("text")
                        } catch (e: Failure) { if (e.status == 409) unavailable(e.label()) else throw e }
                    } }
                    if (diagnosable) InlineButton(tr("Diagnostics", "Diagnose")) { expanded = !expanded }
                }
                if (diagnosable && expanded) DiagnosticDetails(row.obj("diagnostics"), appId)
            }
        }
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
    Sub(facts.map { if (it == "platform") platform(diagnostic.str(it)) else diagnostic.str(it) }.distinct().filter(String::isNotBlank).joinToString(" · "))
    if (!diagnostic.has("recentEvents") && !diagnostic.has("appBuild")) {
        Sub(tr("No further diagnostics were shared.", "Keine weiteren Diagnosedaten übermittelt."))
    }
    val events = diagnostic.list("recentEvents")
    val errors = diagnostic.list("recentErrors")
    if (events.isNotEmpty()) Heading(tr("Recent events", "Letzte Ereignisse"))
    events.forEach { Sub("${eventTime(it.str("at"))} · ${it.str("name")}") }
    if (errors.isNotEmpty()) Heading(tr("Recent errors", "Letzte Fehler"))
    errors.forEach { Text("${eventTime(it.str("occurredAt"))} · ${it.str("errorType")}: ${it.str("message")}") }
    if (a.can("usage:read")) LinkRow(tr("Usage analytics on the web", "Nutzungsanalyse im Web"), external = true) {
        browser.openUri("${a.site}/usage?" + form(mapOf("app" to appId)))
    }
}
