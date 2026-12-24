package com.metriowl.reviews

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.metriowl.core.*
import com.metriowl.designsystem.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.update
import org.json.JSONObject

@Composable internal fun Composer(
    review: JSONObject, online: Boolean, approval: String, translations: List<JSONObject>, noteFocused: Boolean
) {
    val a = Session.current
    val api = Api.current
    val run = action()
    val bar = Bar.current
    val haptics = LocalHapticFeedback.current
    val go = Navigate.current
    val id = review.str("id")
    val version = review.optInt("editVersion", -1)
    val approving = approval.isNotEmpty()
    val mayUseTools = a.can("reviews:write")
    val templates = fetch(if (!approving && mayUseTools) Call(Op.reviews_review_templates_list, id) else null)
    val editor = rememberEditorText(id)
    var draftId by rememberSaveable(id, approval) { mutableStateOf(approval) }
    var working by remember(id, approval) { mutableStateOf(false) }
    var failure by remember(id, approval) { mutableStateOf("") }
    val gate = fetch(if (draftId.isNotBlank()) Call(Op.reviews_draft_quality_gate_get, id, draft = draftId) else null)
    val current = gate.data.obj("draft")
    val check = gate.data.obj("qualityGate")
    val verdict = if (gate.data.has("qualityGate") && gate.data.isNull("qualityGate")) ""
        else check.str("status").ifEmpty { "unknown" }
    val gateIdentity = check.toString()
    var reason by remember(draftId, gateIdentity, version) { mutableStateOf("") }
    var confirmed by remember(draftId, gateIdentity, version) { mutableStateOf(false) }
    val writable = online && !working && version >= 0
    val max = review.obj("responseRules").optInt("maxChars", 5970).coerceIn(1, 20000)
    val fits = editor.value.trim().let { it.isNotBlank() && it.codePointCount(0, it.length) <= max }
    val focus = remember { FocusRequester() }

    fun request(block: suspend () -> Unit) {
        if (working || !writable) return
        run {
            failure = ""
            working = true
            try {
                block()
            } catch (e: Failure) {
                haptics.performHapticFeedback(HapticFeedbackType.Reject)
                if (e.status in setOf(409, 422, 502)) api.revision.update { it + 1 }
                failure = e.label()
            } finally {
                working = false
            }
        }
    }

    fun create(op: Op, fields: JSONObject) {
        if (!editor.ready) return
        request {
            // The server renders template variables and runs AI instructions. Neither
            // this operation nor fetching the saved text sends it to the store.
            val result = api.write(a, Call(op, id), fields.put("editVersion", version))
            val newId = result.str("draftId").ifBlank { throw Failure(502) }
            val saved = api.read(a, Call(Op.reviews_draft_quality_gate_get, id, draft = newId)).data.obj("draft")
            val text = saved.str("body")
            if (!matchesDraft(saved, id, newId, text, false)) throw Failure(502)
            editor.change(text)
            draftId = newId
        }
    }

    Heading(if (approving) tr("Approval", "Freigabe") else tr("Reply", "Antwort"))
    if (failure.isNotBlank()) Text(failure, color = MaterialTheme.colorScheme.error)
    if (working) LinearProgressIndicator(Modifier.fillMaxWidth())

    if (!approving) {
        val editable = editor.ready && !working
        Shortcut(Key.E, editable) { focus.requestFocus() }
        OutlinedTextField(
            editor.value, { editor.change(it); draftId = ""; failure = "" },
            Modifier.fillMaxWidth().focusRequester(focus), enabled = editable, minLines = 4,
            isError = editor.value.isNotBlank() && !fits,
            label = { Text(tr("Reply draft", "Antwortentwurf")) },
            supportingText = {
                Text(tr("On this device · up to $max characters", "Auf diesem Gerät · bis zu $max Zeichen"))
            }
        )
        val drafts = review.list("drafts").filter { it.str("status") in setOf("draft", "awaiting_approval") }
        if (editable && drafts.isNotEmpty()) {
            Choice(tr("Use a saved draft", "Gespeicherten Entwurf verwenden"), "",
                drafts.associate { it.str("id") to "v${it.optInt("version")} · ${it.str("body").take(65)}" }) { selected ->
                val saved = drafts.first { it.str("id") == selected }
                editor.change(saved.str("body"))
                // A waiting draft must be approved in its own, read-only view.
                draftId = if (saved.str("status") == "draft") selected else ""
                failure = ""
            }
        }
        Actions {
            if (mayUseTools && writable && editable && templates.rows.isNotEmpty()) {
                Choice(tr("Template", "Vorlage"), "", templates.rows.associate { it.str("id") to it.str("name") }) {
                    create(Op.reviews_draft_template_create, json("templateId" to it))
                }
            }
            if (mayUseTools) OutlinedButton({
                create(Op.reviews_draft_ai_create, JSONObject())
            }, enabled = writable && editable) { Text(tr("AI draft", "KI-Entwurf")) }
            if (editor.value.isNotEmpty()) TextButton({
                editor.change("")
                draftId = ""
                failure = ""
            }, enabled = editable) { Text(tr("Clear local draft", "Lokalen Entwurf leeren")) }
        }
        if (draftId.isBlank()) {
            Button({ create(Op.reviews_draft_create, json("body" to editor.value.trim())) }, Modifier.fillMaxWidth(),
                enabled = writable && editable && fits) {
                Text(tr("Save draft and review", "Entwurf speichern und ansehen"))
            }
            return
        }
    } else {
        Panel { Text(current.str("body")) }
        TextButton({ go("review/$id") }) { Text(tr("Open review to revise", "Review zum Überarbeiten öffnen")) }
    }

    Status(gate)
    if (gate.value == null) return
    if (!matchesDraft(current, id, draftId, editor.value, approving)) {
        if (approving) {
            Sub(tr("No longer awaiting approval.", "Wartet nicht mehr auf Freigabe."))
            TextButton({ go("approvals") }) { Text(tr("Back to approvals", "Zurück zu Freigaben")) }
        } else if (editor.ready) {
            Sub(tr("This draft has changed.", "Dieser Entwurf hat sich geändert."))
            TextButton({ draftId = "" }) { Text(tr("Continue editing", "Weiter bearbeiten")) }
        }
        return
    }
    if (mayUseTools) {
        OutlinedButton({ request {
            api.write(a, Call(Op.reviews_draft_backtranslate, id, draft = draftId), json("targetLanguage" to language))
        } }, enabled = writable) { Text(tr("Back-translate", "Rückübersetzen")) }
        translations.filter { it.str("draftId") == draftId }.forEach {
            Sub("${it.str("targetLanguage")}: ${it.str("body")}")
        }
    }
    val mayOverride = a.admin && a.can("reviews:publish")
    Heading(tr("Quality check", "Antwortprüfung") + " · " + gateTitle(verdict))
    if (verdict.isBlank()) {
        Sub(tr("The server checks on submission. A passing response may go live immediately.",
            "Der Server prüft beim Einreichen. Eine bestandene Antwort kann sofort veröffentlicht werden."))
    }
    check.list("issues").forEach { Text(it.str("message")) }
    if (verdict == "block") {
        if (mayOverride) OutlinedTextField(
            reason, { reason = it; confirmed = false }, Modifier.fillMaxWidth(), enabled = !working,
            label = { Text(tr("Override reason (8–500 characters)", "Grund für Ausnahme (8–500 Zeichen)")) }
        ) else Sub(tr("Revise your reply before publishing.", "Überarbeite deine Antwort vor der Veröffentlichung."))
    }
    if (verdict == "warning" || verdict == "block" && mayOverride) {
        Row(Modifier.fillMaxWidth().toggleable(confirmed, enabled = !working, role = Role.Checkbox) { confirmed = it }
            .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Checkbox(confirmed, null, enabled = !working)
            Text(if (verdict == "block") tr("I confirm overriding this block.", "Ich bestätige die Ausnahme trotz Sperre.")
                else tr("I have checked the warning.", "Ich habe die Warnung geprüft."))
        }
    }
    if (mayUseTools && current.optBoolean("aiGenerated") && !approving) {
        var deleting by remember(draftId) { mutableStateOf(false) }
        TextButton({ deleting = true }, enabled = writable) { Text(tr("Delete AI draft", "KI-Entwurf löschen")) }
        if (deleting) AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text(tr("Delete this AI draft on the server?", "Diesen KI-Entwurf auf dem Server löschen?")) },
            confirmButton = { TextButton({
                deleting = false
                request {
                    api.write(a, Call(Op.reviews_draft_delete, id, mapOf("editVersion" to version.toString()), draftId))
                    editor.change("")
                    draftId = ""
                }
            }) { Text(tr("Delete", "Löschen")) } },
            dismissButton = { TextButton({ deleting = false }) { Text(tr("Cancel", "Abbrechen")) } }
        )
    }

    val valid = writable && gate.writable && (!a.admin || mayOverride) &&
        canSubmitGate(verdict, mayOverride, reason, confirmed)
    fun submit() {
        if (!valid || !matchesDraft(current, id, draftId, editor.value, approving)) return
        request {
            val call = if (approving) Call(Op.reviews_approval_approve, draftId)
                else Call(Op.reviews_draft_publish, id, draft = draftId)
            val result = api.write(a, call, submissionFields(version, verdict, reason))
            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
            val message = receipt(result.str("state")) ?: throw Failure(502)
            if (!approving) editor.change("")
            draftId = ""
            // A successful submission can remove this composer immediately.
            // Keep the receipt on the shared snackbar host after navigation.
            api.scope.launch(Dispatchers.Main.immediate) {
                if (api.state.value == a) bar.showSnackbar(if (a.demo) "Demo · $message" else message)
            }
            if (approving) go("approvals")
        }
    }
    Shortcut(Key.Enter, valid && !noteFocused) { submit() }
    Button({ submit() }, Modifier.fillMaxWidth(), enabled = valid) {
        Text(if (approving) tr("Approve and publish", "Freigeben und veröffentlichen")
        else if (review.obj("youCan").optBoolean("needsApproval")) tr("Request approval", "Freigabe anfragen")
        else tr("Publish", "Veröffentlichen"))
    }
}
