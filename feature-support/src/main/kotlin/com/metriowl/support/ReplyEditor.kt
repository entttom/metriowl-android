package com.metriowl.support

import android.content.ActivityNotFoundException
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.TakePicturePreview
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.metriowl.core.*
import com.metriowl.designsystem.*
import kotlinx.coroutines.*
import org.json.JSONObject

/** Keep draft state, attachments and single-flight writes outside lazy items.
 * A long chat may dispose the editor just by scrolling past it. */
@Composable internal fun rememberReplyEditor(
    id: String, appId: String, online: Boolean, aiEnabled: Boolean,
    reveal: suspend () -> Unit, unavailable: (String) -> Unit
): @Composable () -> Unit {
    val api = Api.current
    val a = Session.current
    val run = action()
    val context = LocalContext.current
    val bar = Bar.current
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    var focusNext by remember(id) { mutableStateOf(false) }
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

    Shortcut(Key.E, editable) {
        scope.launch { reveal(); focusNext = true }
    }
    Shortcut(Key.Enter, canSend) { send() }
    return {
        Panel {
            FilterChip(internal, { internal = !internal; error = "" },
                { Text(tr("Internal note", "Interne Notiz")) }, enabled = !busy)
            if (internal) Text(tr("Only your team will see this note.", "Nur dein Team sieht diese Notiz."))
            // Never reuse the IME's composition buffer between private notes and public replies.
            key(internal) {
                OutlinedTextField(
                    editor.value, editor::change, Modifier.fillMaxWidth().focusRequester(focus),
                    enabled = editable, isError = !validText(editor.value), minLines = 3,
                    label = { Text(if (internal) tr("Team only", "Nur fürs Team") else tr("Reply to user", "Antwort an Nutzer")) }
                )
            }
            if (focusNext) LaunchedEffect(Unit) { focus.requestFocus(); focusNext = false }
            if (!validText(editor.value)) Sub(tr("Maximum 8,000 characters.", "Maximal 8.000 Zeichen."))
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)

            if (aids) {
                if (editable && templates.rows.isNotEmpty()) {
                    Choice(tr("Template", "Vorlage"), "", templates.rows.associate { it.str("id") to it.str("name") }) { template ->
                        val text = templates.rows.firstOrNull { it.str("id") == template }?.str("body").orEmpty()
                        if (text.isNotBlank()) { original.change(reply.value); reply.change(text) }
                    }
                }
                val helpful = online && editable && aiEnabled && original.ready
                Actions {
                    OutlinedButton({ assistance(false) }, enabled = helpful) { Text(tr("AI draft", "KI-Entwurf")) }
                    OutlinedButton({ assistance(true) },
                        enabled = helpful && reply.value.isNotBlank() && validText(reply.value)) {
                        Text(tr("Translate reply", "Antwort übersetzen"))
                    }
                }
                if (original.value.isNotBlank()) {
                    Heading("Original")
                    Text(original.value)
                    TextButton({ reply.change(original.value); original.change("") }, enabled = editable) {
                        Text(tr("Restore original", "Original wiederherstellen"))
                    }
                }
            }

            if (limits != null && !internal) {
                Actions {
                    OutlinedButton({
                        try { picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) }
                        catch (_: ActivityNotFoundException) { error = tr("No photo picker available.", "Keine Fotoauswahl verfügbar.") }
                    }, enabled = attach) { Text(tr("Photo", "Foto")) }
                    OutlinedButton({
                        try { camera.launch(null) }
                        catch (_: ActivityNotFoundException) { error = tr("No camera available.", "Keine Kamera verfügbar.") }
                    }, enabled = attach) { Text(tr("Camera", "Kamera")) }
                }
                if (images.isNotEmpty()) {
                    Sub(tr("Photos stay here until you leave this chat.", "Fotos bleiben nur im geöffneten Chat erhalten."))
                    images.forEachIndexed { index, photo ->
                        Row {
                            Image(photo.preview.asImageBitmap(), tr("Photo", "Foto") + " ${index + 1}", Modifier.size(72.dp))
                            TextButton({ images.remove(photo) }, enabled = !busy) {
                                Text(tr("Remove", "Entfernen") + " ${index + 1}")
                            }
                        }
                    }
                }
            }
            if (!internal) FilterChip(resolve, { resolve = !resolve },
                { Text(tr("Mark resolved after sending", "Nach dem Senden als gelöst markieren")) }, enabled = !busy)
            Button({ send() }, enabled = canSend) {
                Text(when {
                    internal -> tr("Save note", "Notiz speichern")
                    resolve -> tr("Send & resolve", "Senden und lösen")
                    else -> tr("Send", "Senden")
                })
            }
        }
    }
}
