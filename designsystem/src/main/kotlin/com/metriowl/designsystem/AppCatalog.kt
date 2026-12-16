package com.metriowl.designsystem

import androidx.compose.runtime.*
import com.metriowl.core.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

/** The picker and search see the same apps, including those after the first page.
 * Terminate on a repeated cursor rather than spinning if a server sends a malformed page.
 */
@Composable fun appCatalog(support: Boolean = false): Fetch {
    val api = Api.current
    val account = Session.current
    val online = Online.current
    val revision = Refresh.current
    var result by remember(account, support) { mutableStateOf(Fetch(busy = true)) }
    LaunchedEffect(account, revision, online, support) {
        if (support && (!account.has("support-apps") || !account.support) ||
            !support && !account.can("apps:read")) {
            result = Fetch()
            return@LaunchedEffect
        }
        try {
            for (fromCache in listOf(true, false)) {
                if (!fromCache && !online) throw Failure(0)
                val entries = linkedMapOf<String, JSONObject>()
                var next = ""
                var at = Long.MAX_VALUE
                val seen = mutableSetOf<String>()
                do {
                    if (!seen.add(next)) throw Failure(502)
                    val request = if (support) Call(Op.support_apps_list)
                        else Call(Op.apps_app_list, args = mapOf("enabled" to "true", "limit" to "100", "cursor" to next))
                    val cache = api.cached(account, request)
                    val page = if (fromCache) cache ?: break else api.read(account, request, cache)
                    ensureActive()
                    at = minOf(at, page.at)
                    for (row in page.rows) {
                        val id = row.str("id").ifBlank { row.str("appId") }
                        if (id.isNotBlank()) entries[id] = row
                    }
                    next = if (support) "" else page.cursor
                    result = Fetch(Snapshot(json("data" to JSONArray(entries.values)), at, cached = fromCache),
                        busy = next.isNotBlank() || fromCache && online)
                } while (next.isNotBlank())
            }
        } catch (e: Failure) {
            result = Fetch(if (e.offline) result.value else null, e)
        }
    }
    return result
}
