package com.metriowl.designsystem

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.metriowl.core.*
import kotlinx.coroutines.*
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.WeakHashMap

fun eventTime(iso: String): String = runCatching {
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)
        .withZone(ZoneId.systemDefault()).format(Instant.parse(iso))
}.getOrDefault("")

/** The next request begins only when the footer comes on screen. Keep the server's
 * order; new activity between two offset-backed pages can repeat the last row. */
internal data class WorkPages(
    val rows: List<JSONObject> = emptyList(),
    val cursors: Set<String> = emptySet(),
    val cursor: String = ""
) {
    fun with(page: List<JSONObject>) = (rows + page)
        .filter { it.str("id").isNotBlank() }.distinctBy { it.str("id") }

    fun next(value: String) = value.isNotBlank() && value !in cursors
}

/** Menu options, unlike the queue itself, cannot rely on a lazy footer. */
@Composable fun workOptions(op: Op): List<JSONObject> {
    val account = Session.current
    val online = Online.current
    val refresh = Refresh.current
    var past by remember(account, op, online, refresh) { mutableStateOf(WorkPages()) }
    val page = fetch(Call(op, args = mapOf("cursor" to past.cursor, "limit" to "100")))
    val next = page.value?.cursor.orEmpty()
    val rows = remember(past, page) { past.with(page.rows) }
    if (!page.busy && past.next(next) && (page.error == null || page.error?.offline == true)) {
        LaunchedEffect(op, next, refresh, online) { past = WorkPages(rows, past.cursors + next, next) }
    }
    return if (page.error?.status in setOf(403, 404)) emptyList() else rows
}

@Composable
fun WorkList(
    title: String,
    request: Call?,
    navigation: WorkNeighbors? = null,
    include: (JSONObject) -> Boolean = { true },
    controls: @Composable ColumnScope.() -> Unit,
    empty: @Composable () -> Unit = { Empty() },
    footer: (@Composable () -> Unit)? = null,
    row: @Composable (JSONObject, Boolean) -> Unit
) {
    val account = Session.current
    val online = Online.current
    val refresh = Refresh.current
    var past by remember(account, request, online, refresh) { mutableStateOf(WorkPages()) }
    val page = fetch(request?.copy(args = request.args + mapOf("cursor" to past.cursor, "limit" to "25")))
    val denied = page.error?.status in setOf(403, 404)
    val all = remember(past, page) { if (denied) emptyList() else past.with(page.rows) }
    val next = page.value?.cursor.orEmpty()
    val visible = all.filter(include)
    if (navigation != null) {
        SideEffect { navigation.rememberIds(account, visible) }
    }

    key(request) {
        LazyColumn(
            Modifier.fillMaxSize().wrapContentWidth().widthIn(max = PageWidth), contentPadding = PaddingValues(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item("controls") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold,
                        modifier = Modifier.semantics { heading() })
                    controls()
                    if (past.rows.isEmpty() || denied) Status(page)
                }
            }
            if (page.value != null && visible.isEmpty() && !past.next(next) && !page.busy) item { empty() }
            items(visible, key = { "row:" + it.str("id") }) { row(it, online && page.writable) }
            item("next") {
                if (past.rows.isNotEmpty() && !denied && (page.busy || page.error != null)) Status(page)
                if (past.next(next) && !page.busy && (page.error == null || page.error?.offline == true)) {
                    LaunchedEffect(next, request, refresh, online) {
                        past = WorkPages(all, past.cursors + next, next)
                    }
                }
            }
            if (footer != null && page.value != null && !past.next(next)) item("footer") { footer() }
        }
    }
}

/** Only opaque identifiers from the currently browsed queue, never message text.
 * Weak session keys prevent navigation across accounts. Accessed on the UI thread. */
class WorkNeighbors(private val route: String) {
    private val bySession = WeakHashMap<Account, List<String>>()

    internal fun rememberIds(account: Account, rows: List<JSONObject>) {
        bySession[account] = rows.map { it.str("id") }
    }

    internal fun neighbor(account: Account, id: String, delta: Int): String? {
        val ids = bySession[account] ?: return null
        val index = ids.indexOf(id)
        return if (index < 0) null else ids.getOrNull(index + delta)
    }

    @Composable fun Shortcuts(id: String) {
        val account = Session.current
        val go = Navigate.current
        Shortcut(Key.J) { neighbor(account, id, 1)?.let { go("$route/$it") } }
        Shortcut(Key.K) { neighbor(account, id, -1)?.let { go("$route/$it") } }
    }
}

/** Don't put customer content in the Activity's saved-state bundle. Persist in
 * the encrypted per-session store, in edit order, even after switching tabs. */
class EditorText internal constructor(
    private val scope: CoroutineScope,
    private val save: suspend (String) -> Unit
) {
    var value by mutableStateOf("")
        private set
    var ready by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    private var pending: Job? = null

    internal suspend fun restore(read: suspend () -> String) {
        try {
            value = read()
            ready = true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }

    fun change(text: String) {
        if (!ready || value == text) return
        value = text
        val previous = pending
        pending = scope.launch {
            previous?.join()
            if (value != text) return@launch
            try {
                save(text)
                failed = false
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed = true
            }
        }
    }
}

@Composable fun rememberEditorText(id: String): EditorText {
    val account = Session.current
    val client = Api.current
    val editor = remember(account, id) {
        EditorText(CoroutineScope(client.scope.coroutineContext + Dispatchers.Main.immediate)) {
            client.keepDraft(account, id, it)
        }
    }
    LaunchedEffect(editor) { editor.restore { client.draft(account, id) } }
    if (editor.failed) Text(
        tr("Draft storage unavailable. Keep a copy before leaving.", "Entwurfsspeicher nicht verfügbar. Text vor dem Verlassen kopieren."),
        color = MaterialTheme.colorScheme.error
    )
    return editor
}
