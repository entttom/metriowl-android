package com.metriowl.search

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.metriowl.core.*
import com.metriowl.designsystem.*
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.text.DateFormat
import java.time.Instant
import java.util.Date

internal fun searchCalls(account: Account, query: String): List<Call> = buildList {
    if (query.isBlank() || query.codePointCount(0, query.length) > 200) return@buildList
    val filters = mapOf("q" to query, "limit" to "15")
    if (account.can("reviews:read")) add(Call(Op.reviews_queue_list,
        args = filters + mapOf("scope" to "all", "locale" to language)))
    if (account.support && account.has("support-search") && query.codePointCount(0, query.length) >= 2)
        add(Call(Op.support_conversations_list, args = filters))
}

internal fun matchingApps(rows: List<JSONObject>, query: String) = rows
    .filter { it.str("id").isNotBlank() && it.str("name").contains(query, ignoreCase = true) }
    .sortedWith(compareByDescending<JSONObject> { it.str("name").startsWith(query, ignoreCase = true) }
        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.str("name") })

internal fun noHits(matches: List<JSONObject>, catalog: Fetch?, results: List<Fetch>) =
    matches.isEmpty() && results.all { it.rows.isEmpty() } &&
        (listOfNotNull(catalog) + results).all { !it.busy && it.error == null && it.value != null }

internal fun destination(item: JSONObject, op: Op) = when (op) {
    Op.apps_app_list -> "today"
    Op.reviews_queue_list -> "review"
    Op.support_conversations_list -> "chat"
    else -> error("Not a search category")
} + "/" + item.str("id")

private fun date(value: String): String = runCatching {
    DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date.from(Instant.parse(value)))
}.getOrDefault(value.take(10))

@Composable fun Results() {
    val account = Session.current
    val query = Search.current.trim()
    val go = Navigate.current
    val catalog = appCatalog()
    // Changing or clearing text removes the old state and cancels all network effects immediately.
    key(account, query) {
        Page(tr("Search", "Suche")) {
            if (query.isBlank()) return@Page
            if (query.codePointCount(0, query.length) > 200) {
                Empty(tr("Use at most 200 characters.", "Verwende höchstens 200 Zeichen."))
                return@Page
            }

            val apps = matchingApps(catalog.rows, query)
            if (catalog.error != null || catalog.busy) Status(catalog)
            if (apps.isNotEmpty()) Heading("Apps")
            for (app in apps) {
                Panel { LinkRow(app.str("name")) { go(destination(app, Op.apps_app_list)) } }
            }

            var ready by remember { mutableStateOf(false) }
            LaunchedEffect(query) { delay(300); ready = true }
            if (!ready) return@Page
            val calls = searchCalls(account, query)
            val needsMore = account.support && account.has("support-search") &&
                calls.none { it.op == Op.support_conversations_list }
            if (needsMore)
                Sub(tr("Enter at least two characters to search support.", "Für die Support-Suche mindestens zwei Zeichen eingeben."))

            val results = mutableListOf<Fetch>()
            for (call in calls) key(call.op) {
                val review = call.op == Op.reviews_queue_list
                val pages = remember(Refresh.current, Online.current) { mutableStateListOf("") }
                var heading = false
                for (cursor in pages) key(cursor) {
                    val result = fetch(call.copy(args = call.args + ("cursor" to cursor)))
                    results += result
                    if (result.rows.isNotEmpty() || result.busy || result.error != null) {
                        if (!heading) Heading(if (review) "Reviews" else "Support")
                        heading = true
                    }
                    if (result.error != null || result.busy) Status(result)
                    for (item in result.rows) {
                        Panel({ go(destination(item, call.op)) }) {
                            TitleRow(item.str("appName"), date(item.str(if (review) "reviewDate" else "lastMessageAt")), FontWeight.Bold)
                            if (review) Stars(item.optInt("rating"))
                            val title = item.str(if (review) "title" else "subject")
                            if (title.isNotBlank()) Text(title, fontWeight = FontWeight.SemiBold)
                            Preview(item.str(if (review) "body" else "preview"), 3)
                        }
                    }
                    val next = result.value?.cursor.orEmpty()
                    if (next.isNotBlank() && next !in pages && cursor == pages.last()) {
                        TextButton({ if (next !in pages) pages.add(next) }) {
                            Text(if (review) tr("More reviews", "Weitere Reviews") else tr("More conversations", "Weitere Gespräche"))
                        }
                    }
                }
            }
            if (!needsMore && noHits(apps, catalog.takeIf { account.can("apps:read") }, results)) {
                Empty(tr("Nothing found. Try a shorter search.", "Keine Treffer. Versuche einen kürzeren Suchtext."))
            }
        }
    }
}
