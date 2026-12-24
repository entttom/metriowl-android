package com.metriowl.support

import android.content.ActivityNotFoundException
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.TakePicturePreview
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.metriowl.core.*
import com.metriowl.designsystem.*
import kotlinx.coroutines.*
import org.json.JSONObject

/** Keep draft state, attachments and single-flight writes outside lazy items.
 * A long chat may dispose the editor just by scrolling past it. */
@Composable internal fun rememberReplyEditor(
    id: String, appId: String, online: Boolean, aiEnabled: Boolean,
    unavailable: (String) -> Unit
): @Composable () -> Unit {
    val api = Api.current
    val a = Session.current
    val run = action()
    val context = LocalContext.current
    val bar = Bar.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    val reply = rememberEditorText("chat:$id")
    val note = rememberEditorText("chat-note:$id")
    val original = rememberEditorText("chat-original:$id")
    var internal by rememberSaveable(id) { mutableStateOf(false) }
    var resolve by rememberSaveable(id) { mutableStateOf(false) }
    var busy by remember(id) { mutableStateOf(false) }
    var error by remember(id) { mutableStateOf("") }
    val limits = ImageLimits.from(a)
    val images = remember(a, id) { mutableStateListOf<PreparedPhoto>() }
    val editor = if (internal) note else reply
    val editable = editor.ready && !busy
    val aids = a.has("support-reply-aids") && !internal
    val templates = fetch(if (aids && appId.isNotBlank()) Call(Op.support_templates_list, args = mapOf("app_id" to appId)) else null)
    val attach = limits != null && !internal && editable && images.size < limits.maxCount
    val canSend = editable && online && validText(editor.value) &&
        (editor.value.isNotBlank() || (!internal && images.isNotEmpty()))

    fun select(read: () -> Bitmap) {
        if (!attach || busy) return
        busy = true
        error = ""
        scope.launch {
            try {
                images.add(withContext(Dispatchers.IO) { preparePhoto(read(), limits.maxBytes) })
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = tr("This image could not be attached. Choose another image.",
                    "Dieses Bild konnte nicht angehängt werden. Wähle ein anderes Bild.")
            } finally { busy = false }
        }
    }

    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri != null) select { decodeImage(ImageDecoder.createSource(context.contentResolver, uri)) }
    }
    val camera = rememberLauncherForActivityResult(TakePicturePreview()) { bitmap ->
        if (bitmap != null) select { bitmap }
    }

    fun request(block: suspend () -> Unit) {
        if (!online || busy) return
        run {
            busy = true
            error = ""
            try {
                block()
            } catch (e: Failure) {
                haptics.performHapticFeedback(HapticFeedbackType.Reject)
                error = e.label()
            } finally { busy = false }
        }
    }

    fun send() {
        if (!canSend || busy) return
        val sendingNote = internal
        val text = editor.value
        val close = resolve
        request {
            // Upload only on explicit send. Preserve successfully uploaded IDs across
            // uncertain retries so the final write keeps the same idempotency key.
            val uploaded = if (sendingNote) emptyList() else images.map { photo ->
                photo.upload { bytes -> api.upload(a, bytes).str("id") }
            }
            val op = if (sendingNote) Op.support_note_add else Op.support_reply_send
            api.write(a, Call(op, id), replyFields(text, sendingNote, close, uploaded))
            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
            editor.change("")
            if (!sendingNote) {
                images.clear()
                original.change("")
                resolve = false
            }
            scope.launch {
                bar.showSnackbar(if (sendingNote) tr("Internal note saved", "Interne Notiz gespeichert")
                    else tr("Reply sent", "Antwort gesendet"))
            }
        }
    }

    fun assistance(translate: Boolean) {
        if (!aids || !aiEnabled || !editable || !original.ready) return
        val text = reply.value
        request {
            val result = try {
                if (translate) api.write(a, Call(Op.support_translate, id), json("target" to "user", "text" to text), false)
                else api.write(a, Call(Op.support_draft_create, id), JSONObject(), false)
            } catch (e: Failure) {
                if (e.status != 409) throw e
                unavailable(e.label())
                return@request
            }
            val target = result.str("text").ifBlank { throw Failure(502) }
            original.change(text)
            reply.change(target)
        }
    }

    Shortcut(Key.E, editable) { focus.requestFocus() }
    Shortcut(Key.Enter, canSend) { send() }
    val helpful = online && editable && aiEnabled && original.ready
    return {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (internal) Sub(tr("Only your team will see this note.", "Nur dein Team sieht diese Notiz."))
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
            if (!validText(editor.value)) Sub(tr("Maximum 8,000 characters.", "Maximal 8.000 Zeichen."))
            if (aids && original.value.isNotBlank()) Panel {
                Text("Original", style = MaterialTheme.typography.labelMedium)
                Preview(original.value, 3)
                InlineButton(tr("Restore original", "Original wiederherstellen"), editable) {
                    reply.change(original.value); original.change("")
                }
            }
            if (images.isNotEmpty() && !internal) {
                Actions {
                    images.forEachIndexed { index, photo ->
                        Box {
                            Image(photo.preview.asImageBitmap(), tr("Photo", "Foto") + " ${index + 1}",
                                Modifier.size(72.dp).clip(RoundedCornerShape(12.dp)), contentScale = ContentScale.Crop)
                            FilledTonalIconButton({ images.remove(photo) }, Modifier.align(Alignment.TopEnd), enabled = !busy) {
                                Icon(Icons.Default.Close, tr("Remove", "Entfernen") + " ${index + 1}")
                            }
                        }
                    }
                }
                Sub(tr("Photos stay here until you leave this chat.", "Fotos bleiben nur im geöffneten Chat erhalten."))
            }
            // Never reuse the IME's composition buffer between private notes and public replies.
            key(internal) {
                OutlinedTextField(
                    editor.value, editor::change, Modifier.fillMaxWidth().focusRequester(focus),
                    enabled = editable, isError = !validText(editor.value), maxLines = 6, shape = RoundedCornerShape(20.dp),
                    placeholder = { Text(if (internal) tr("Note for your team", "Notiz fürs Team") else tr("Reply to user", "Antwort an Nutzer")) }
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!internal && (aids || limits != null)) Tools(
                    templates = if (aids && editable) templates.rows else emptyList(),
                    draft = if (aids) helpful else null,
                    translate = if (aids) helpful && reply.value.isNotBlank() && validText(reply.value) else null,
                    photo = if (limits != null) attach else null,
                    useTemplate = { text -> original.change(reply.value); reply.change(text) },
                    assist = ::assistance,
                    pick = {
                        try { picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) }
                        catch (_: ActivityNotFoundException) { error = tr("No photo picker available.", "Keine Fotoauswahl verfügbar.") }
                    },
                    capture = {
                        try { camera.launch(null) }
                        catch (_: ActivityNotFoundException) { error = tr("No camera available.", "Keine Kamera verfügbar.") }
                    })
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(internal, { internal = !internal; error = "" },
                        { Text(tr("Internal note", "Interne Notiz")) }, enabled = !busy,
                        leadingIcon = if (internal) ({ Icon(Icons.Default.Lock, null, Modifier.size(18.dp)) }) else null)
                    if (!internal) FilterChip(resolve, { resolve = !resolve },
                        {
                            val full = tr("Mark as resolved", "Als gelöst markieren")
                            Text(tr("Resolve", "Lösen"), Modifier.semantics { contentDescription = full })
                        }, enabled = !busy,
                        leadingIcon = if (resolve) ({ Icon(Icons.Default.Check, null, Modifier.size(18.dp)) }) else null)
                }
                Button({ send() }, enabled = canSend) {
                    Text(if (internal) tr("Save note", "Notiz speichern") else tr("Send", "Senden"))
                }
            }
        }
    }
}

/** Attachments and writing aids behind one button, so the chat keeps its space on a phone.
 * A null state hides the entry, false shows it disabled. */
@Composable private fun Tools(
    templates: List<JSONObject>, draft: Boolean?, translate: Boolean?, photo: Boolean?,
    useTemplate: (String) -> Unit, assist: (Boolean) -> Unit, pick: () -> Unit, capture: () -> Unit
) {
    var open by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    fun use(block: () -> Unit) { open = false; block() }
    Box {
        FilledTonalIconButton({ open = true }) {
            Icon(Icons.Default.Add, tr("Photos and writing aids", "Fotos und Antworthilfen"))
        }
        DropdownMenu(open, { open = false }) {
            if (draft != null) DropdownMenuItem({ Text(tr("AI draft", "KI-Entwurf")) }, { use { assist(false) } }, enabled = draft)
            if (translate != null) DropdownMenuItem({ Text(tr("Translate reply", "Antwort übersetzen")) },
                { use { assist(true) } }, enabled = translate)
            if (templates.isNotEmpty()) DropdownMenuItem({ Text(tr("Template", "Vorlage")) }, { use { choosing = true } })
            if (photo != null) {
                DropdownMenuItem({ Text(tr("Photo", "Foto")) }, { use(pick) }, enabled = photo)
                DropdownMenuItem({ Text(tr("Camera", "Kamera")) }, { use(capture) }, enabled = photo)
            }
        }
        DropdownMenu(choosing, { choosing = false }) {
            templates.forEach { template ->
                DropdownMenuItem({ Text(template.str("name")) }, {
                    choosing = false
                    template.str("body").takeIf(String::isNotBlank)?.let(useTemplate)
                })
            }
        }
    }
}
