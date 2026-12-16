package com.metriowl.reviews

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.*
import com.metriowl.core.*
import com.metriowl.designsystem.*
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import java.util.Locale

private val neighbors = WorkNeighbors("review")

@Composable fun Queue(app: String, extra: String = "") {
    val a = Session.current
    val api = Api.current
    val go = Navigate.current
    val bar = Bar.current
    val run = action()
    val views = workOptions(Op.reviews_views_list)
    val apps = appChoices()
    var filter by remember(a, app, extra) { mutableStateOf<String?>(null) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    val params = queueFields(filter.orEmpty())
    val summary = fetch(if (expanded) Call(Op.reviews_queue_summary) else null)
    // Saved views may contain customer search terms: use the encrypted store.
    val saved = rememberEditorText("work-queue")
    LaunchedEffect(saved.ready, saved.failed, app, extra) {
        if (filter == null && (saved.ready || saved.failed)) {
            filter = if (app.isBlank() && extra.isBlank()) saved.value else entryQuery(app, extra)
        }
    }

    fun select(query: String) {
        filter = query
        saved.change(query)
    }
    fun perform(row: JSONObject, quick: Quick) {
        run {
            val id = row.str("id")
            val result = api.write(a, Call(quick.op, id), quick.payload(row), refresh = false)
            try {
                if (quick == Quick.Claim && !result.optBoolean("changed")) return@run
                if (bar.showSnackbar(quick.title, tr("Undo", "Rückgängig"), duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed) {
                    val body = if (quick == Quick.Claim) json("editVersion" to result.getInt("editVersion")) else null
                    api.write(a, Call(quick.undo, id), body, refresh = false)
                }
            } finally {
                api.revision.update { it + 1 }
            }
        }
    }

    WorkList(
        "Reviews", if (filter != null) Call(Op.reviews_queue_list, args = params) else null, neighbors,
        controls = {
            if (filter == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            else {
                val choices = mapOf("" to tr("Open", "Offen")) +
                    views.associate { it.str("query") to it.str("name") }
                Actions {
                    Choice(tr("View", "Ansicht"), filter?.takeIf { it in choices } ?: "custom",
                        if (filter in choices) choices else choices + ("custom" to tr("Custom", "Eigene Filter"))) {
                        if (it != "custom") select(it)
                    }
                    TextButton({ expanded = !expanded }) { Text("Filter") }
                    if (a.admin && a.can("reviews:publish")) {
                        TextButton({ go("approvals") }) { Text(tr("Approvals", "Freigaben")) }
                    }
                }
                if (params.isNotEmpty()) Actions {
                    Sub(listOfNotNull(
                        apps[params["appId"]], scopes[params["scope"] ?: "open"],
                        params["rating"]?.let { "$it ★" }, statuses[params["status"]],
                        priorities[params["priority"]], params["language"]
                    ).joinToString(" · "))
                    TextButton({ select("") }) { Text(tr("Reset", "Zurücksetzen")) }
                }
                if (expanded) Filters(params, apps, summary.data, ::select)
            }
        },
        empty = {
            if (params.isEmpty()) Empty(tr("All caught up! No open reviews.", "Alles erledigt! Keine offenen Reviews."))
            else Empty()
        }
    ) { row, writable ->
        ReviewRow(row, a.quickActions(row, writable)) { perform(row, it) }
    }
}

@Composable private fun Filters(
    params: Map<String, String>, apps: Map<String, String>, summary: JSONObject, select: (String) -> Unit
) {
    val all = mapOf("" to tr("All", "Alle"))
    val langs = summary.strings("languages").ifEmpty { setOf("de", "en") }
    val options = listOf(
        Triple("appId", "App", apps),
        Triple("scope", tr("Scope", "Bereich"), scopes),
        Triple("rating", tr("Rating", "Sterne"), all + (1..5).associate { it.toString() to "$it ★" }),
        Triple("priority", tr("Priority", "Priorität"), all + priorities),
        Triple("status", "Status", all + statuses.filterKeys { it != "notified" && it != "ignored" }),
        Triple("language", tr("Language", "Sprache"), all + langs.associateWith { Locale.forLanguageTag(it).displayName.ifBlank { it } })
    )
    options.chunked(2).forEach { group ->
        Actions {
            for ((key, name, values) in group) Choice(name, params[key] ?: if (key == "scope") "open" else "", values) {
                val next = params.toMutableMap()
                next[key] = it
                if (key == "status" && it in closed) next["scope"] = "all"
                select(form(next.filterValues(String::isNotBlank)))
            }
        }
    }
}

@Composable private fun Details(row: JSONObject, full: Boolean) {
    val rating = row.optInt("rating")
    Heading("$rating ★  ${row.str("appName")}  ${row.str("appVersion")}")
    val date = row.str("reviewDate")
    Sub(listOf(
        row.str("territory"), row.str("platform"), row.str("device"),
        if (full) eventTime(date) else age(date), statuses[row.str("status")].orEmpty(),
        priorities[row.str("priority")].orEmpty(), row.str("assigneeName").ifBlank {
            if (row.str("assignedUserId").isBlank()) tr("Unassigned", "Nicht zugewiesen") else tr("Assigned", "Zugewiesen")
        }
    ).filter(String::isNotBlank).joinToString(" · "))
    if (row.str("title").isNotBlank()) Heading(row.str("title"))
    Text(if (full) row.str("body") else row.str("body").let { if (it.length <= 240) it else it.take(240).dropLastWhile(Char::isHighSurrogate) + "…" })
}

@Composable private fun ReviewRow(row: JSONObject, options: List<Quick>, perform: (Quick) -> Unit) {
    val go = Navigate.current
    var expanded by remember { mutableStateOf(false) }
    fun use(item: Quick) { expanded = false; perform(item) }
    Panel {
        Column(Modifier.fillMaxWidth().clickable { go("review/${row.str("id")}") }.semantics(mergeDescendants = true) {
            customActions = options.map { item -> CustomAccessibilityAction(item.title) { use(item); true } }
        }.pointerInput(row, options) {
            if (options.isNotEmpty()) detectHorizontalDragGestures { _, _ -> expanded = true }
        }) { Details(row, false) }
        if (options.isNotEmpty()) Actions {
            TextButton({ expanded = !expanded }) { Text(tr("Actions", "Aktionen")) }
            if (expanded) options.forEach { item -> OutlinedButton({ use(item) }) { Text(item.title) } }
        }
    }
}

@Composable fun Review(id: String, approval: String, sidePanePresent: Boolean = false) {
    val a = Session.current
    val api = Api.current
    val run = action()
    val go = Navigate.current
    val browser = LocalUriHandler.current
    val details = fetch(Call(Op.reviews_review_get, id))
    val row = details.data
    val rights = row.obj("youCan")
    val context = fetch(if (details.value != null) Call(Op.reviews_review_context_get, id) else null)
    val writable = details.writable && Online.current
    val work = a.mayHandle(row) && rights.optBoolean("work")
    val edit = work && a.can("reviews:write")
    var noteFocused by remember(id) { mutableStateOf(false) }
    neighbors.Shortcuts(id)

    Page("Review") {
        if (details.error?.status in setOf(403, 404)) {
            Empty(tr("This review is unavailable or you no longer have access.",
                "Dieses Review ist nicht mehr verfügbar oder du hast keinen Zugriff mehr."))
            Button({ go("reviews") }) { Text(tr("Back to reviews", "Zurück zu Reviews")) }
            return@Page
        }
        Status(details)
        if (row.str("id") != id) return@Page
        Panel { Details(row, true) }
        if (row.str("publishedResponse").isNotBlank()) Panel {
            Heading(tr("Store response", "Store-Antwort"))
            Text(row.str("publishedResponse"))
        }
        Sub(row.list("labels").joinToString(" · ") { it.str("name") })
        context.data.list("translations").filter { it.str("draftId").isBlank() }.forEach {
            Sub("${it.str("targetLanguage")}: ${it.str("body")}")
        }
        if (edit && !row.str("language").startsWith(language)) {
            OutlinedButton({ run {
                api.write(a, Call(Op.reviews_review_translate, id), json("targetLanguage" to language))
            } }, enabled = writable) { Text(tr("Translate", "Übersetzen")) }
        }
        if (a.can("reviews:write") && rights.optBoolean("claim")) {
            OutlinedButton({ run {
                api.write(a, Call(Op.reviews_review_claim, id), json("editVersion" to row.getInt("editVersion")))
            } }, enabled = writable && !row.isNull("editVersion")) { Text(Quick.Claim.title) }
        }
        if (edit && writable) EditControls(row)
        if (work && a.has("review-notes") && a.can("notes:write")) {
            val note = rememberEditorText("review-note:$id")
            OutlinedTextField(note.value, note::change, Modifier.fillMaxWidth().onFocusChanged { noteFocused = it.isFocused }, enabled = note.ready,
                label = { Text(tr("Internal note", "Interne Notiz")) })
            TextButton({ run {
                val text = note.value
                api.write(a, Call(Op.reviews_review_note_add, id), json("body" to text))
                if (note.value == text) note.change("")
            } }, enabled = writable && note.value.isNotBlank() && note.value.codePointCount(0, note.value.length) <= 4000) {
                Text(tr("Add note", "Notiz speichern"))
            }
        }
        if (approval.isNotEmpty() && a.admin && a.can("reviews:publish") ||
            work && rights.optBoolean("respond") && a.can("responses:write")) {
            Composer(row, writable, approval, context.data.list("translations"), noteFocused)
        }
        if (a.admin) TextButton({ browser.openUri("${a.site}/reviews/$id") }) {
            Text(tr("Manage assignments on the web", "Zuweisungen im Web verwalten"))
        }
        if (!sidePanePresent) Related(id, row)
    }
}

@Composable private fun EditControls(row: JSONObject) {
    val api = Api.current
    val a = Session.current
    val run = action()
    val id = row.str("id")
    val labels = workOptions(Op.reviews_labels_list)
    val active = row.list("labels").map { it.str("id") }
    val status = row.str("status")
    Actions {
        Choice(tr("Priority", "Priorität"), row.str("priority"), priorities) { value ->
            run { api.write(a, Call(Op.reviews_review_priority_set, id), json("priority" to value)) }
        }
        if (status !in closed && status != "awaiting_approval") {
            Choice("Status", statuses[status].orEmpty(), mapOf("no_reply" to Quick.Done.title, "ignored" to tr("Ignore", "Ignorieren"))) { value ->
                run { api.write(a, Call(Op.reviews_review_status_set, id), json("status" to value)) }
            }
        } else if (status in setOf("ignored", "no_reply") && a.has("review-notes")) {
            TextButton({ run { api.write(a, Call(Op.reviews_review_reopen, id)) } }) { Text(tr("Reopen", "Wieder öffnen")) }
        }
        if (isSnoozed(row)) TextButton({ run { api.write(a, Call(Op.reviews_review_unsnooze, id)) } }) {
            Text(tr("End snooze", "Zurückstellung beenden"))
        }
        if (labels.isNotEmpty()) Choice("Label", "", labels.associate {
            it.str("id") to (if (it.str("id") in active) "− " else "+ ") + it.str("name")
        }) { label ->
            run { api.write(a, Call(Op.reviews_review_label_set, id),
                json("labelId" to label, "mode" to if (label in active) "remove" else "add")) }
        }
    }
}

@Composable fun ReviewContext(id: String) {
    val details = fetch(Call(Op.reviews_review_get, id))
    Page(tr("Context", "Kontext")) {
        if (details.data.str("id") == id) Related(id, details.data)
    }
}

@Composable private fun Related(id: String, row: JSONObject) {
    val similar = fetch(Call(Op.reviews_review_similar_list, id))
    val journey = fetch(Call(Op.reviews_review_journey_get, id))
    val notes = row.list("notes")
    if (notes.isNotEmpty()) Heading(tr("Internal notes", "Interne Notizen"))
    notes.forEach {
        Panel { Sub("${it.str("userName")} · ${eventTime(it.str("createdAt"))}"); Text(it.str("body")) }
    }
    val history = row.list("history")
    if (history.isNotEmpty()) Heading(tr("History", "Verlauf"))
    history.forEach {
        Sub(listOf(eventTime(it.str("createdAt")), historyTitle(it.str("event")), it.str("userName"))
            .filter(String::isNotBlank).joinToString(" · "))
    }
    val past = journey.data.list("reviews").filterNot { it.str("id") == id }
    if (past.isNotEmpty()) Heading(tr("Earlier reviews", "Frühere Reviews"))
    past.forEach { Panel { Text(it.str("body")); Sub(it.str("publishedResponseBody")) } }
    val examples = (similar.data.list("publishedExamples") + similar.data.list("similarReviews")).distinctBy { it.str("id") }
    if (examples.isNotEmpty()) Heading(tr("Similar reviews", "Ähnliche Reviews"))
    examples.forEach { Panel { Text(it.str("body")); Sub(it.str("publishedResponseBody")) } }
}

private fun historyTitle(event: String) = when (event.substringAfterLast('.')) {
    "assigned" -> tr("Assigned", "Zugewiesen")
    "unassigned" -> tr("Released", "Zuweisung aufgehoben")
    "note_added", "offline_note_synced" -> tr("Internal note", "Interne Notiz")
    "approval_requested" -> receipt("awaiting_approval").orEmpty()
    "quality_gate_checked" -> tr("Response checked", "Antwort geprüft")
    "quality_gate_overridden" -> tr("Check overridden", "Prüfung übersteuert")
    "label_added", "label_removed" -> tr("Labels changed", "Labels geändert")
    "priority_set" -> tr("Priority changed", "Priorität geändert")
    "snoozed" -> tr("Snoozed", "Zurückgestellt")
    "snooze_expired" -> tr("Snooze ended", "Zurückstellung beendet")
    "updated_by_reviewer" -> tr("Updated by reviewer", "Bewertung geändert")
    "publish_failed", "api_publish_failed" -> statuses.getValue("publish_failed")
    "published", "publish_reconciled" -> tr("Store response updated", "Store-Antwort aktualisiert")
    else -> if ("draft" in event) tr("Draft changed", "Entwurf geändert") else tr("Review updated", "Review aktualisiert")
}

@Composable fun Approvals(app: String = "") {
    val go = Navigate.current
    val a = Session.current
    if (!a.admin || !a.can("reviews:publish")) return
    WorkList(
        tr("Approvals", "Freigaben"), Call(Op.reviews_approvals_list),
        include = { app.isBlank() || it.obj("review").str("appId") == app },
        controls = {},
        empty = { Empty(tr("No approvals pending.", "Keine Freigaben offen.")) }
    ) { row, _ ->
        Panel({ go("review/${row.str("reviewId")}/${row.str("id")}") }) {
            Details(row.obj("review"), false)
            HorizontalDivider()
            Text(row.str("body"))
            Sub("${row.str("requestedByName")} · ${gateTitle(row.obj("qualityGate").str("status"))}")
        }
    }
}
