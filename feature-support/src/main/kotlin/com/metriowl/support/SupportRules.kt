package com.metriowl.support

import com.metriowl.core.*
import org.json.JSONArray
import org.json.JSONObject

internal val statuses get() = mapOf(
    "open" to tr("Open", "Offen"),
    "waiting_for_user" to tr("Waiting for user", "Wartet auf Nutzer"),
    "resolved" to tr("Resolved", "Gelöst")
)

internal val categories get() = mapOf(
    "bug" to tr("Bug", "Fehler"), "idea" to tr("Idea", "Idee"),
    "problem" to "Problem", "question" to tr("Question", "Frage")
)

internal val platforms get() = mapOf(
    "ios" to "iOS", "macos" to "macOS", "android" to "Android", "web" to "Web", "other" to tr("Other", "Andere")
)

internal fun Account.canReply() = can("support:write") && (admin || user.str("role") == "editor")

data class InboxFilter(
    val app: String = "",
    val status: String = "",
    val category: String = "",
    val platform: String = "",
    val assigned: Boolean = false,
    val unread: Boolean = false
) {
    internal fun fields() = listOf(app, status, category, platform, assigned.toString(), unread.toString())

    internal fun args(a: Account, counts: Boolean = false): Map<String, String> = buildMap {
        if (app.isNotBlank()) put("app_id", app)
        if (category.isNotBlank()) put("category", category)
        if (platform.isNotBlank()) put("platform", platform)
        if (assigned && a.has("support-search")) put("assigned", "me")
        if (!counts) {
            if (status.isNotBlank()) put("status", status)
            if (unread && a.has("support-read-state")) put("unread", "true")
        }
    }

    internal companion object {
        fun from(fields: List<String>) = InboxFilter(fields[0], fields[1], fields[2], fields[3],
            fields[4].toBoolean(), fields[5].toBoolean())
    }
}

internal fun assignee(row: JSONObject, me: String): String = when (row.str("assigneeId")) {
    "" -> tr("Unassigned", "Nicht zugewiesen")
    me -> tr("Assigned to me", "Mir zugewiesen")
    else -> row.str("assignee").ifBlank { tr("Assigned to a teammate", "Im Team zugewiesen") }
}

internal fun author(row: JSONObject): String = when {
    row.optBoolean("internal") -> tr("Internal note · team only", "Interne Notiz · nur fürs Team")
    row.str("authorKind") == "user" -> tr("User", "Nutzer")
    row.str("authorKind") == "team" -> "Team"
    else -> tr("Automatic message", "Automatische Nachricht")
}

internal data class ImageLimits(val maxCount: Int, val maxBytes: Int) {
    companion object {
        fun from(a: Account): ImageLimits? {
            if (!a.has("support-reply-images") || !a.canReply()) return null
            val meta = a.meta.obj("supportImages")
            if ("image/jpeg" !in meta.strings("formats")) return null
            val count = meta.optInt("maxImagesPerReply").coerceAtMost(5)
            val bytes = meta.optInt("maxBytes").coerceAtMost(8_000_000)
            return if (count > 0 && bytes > 0) ImageLimits(count, bytes) else null
        }
    }
}

internal fun validText(body: String) = body.codePointCount(0, body.length) <= 8000

/** Notes have an entirely separate operation, draft and payload. Older servers
 * must never receive attachment IDs, not even an empty array. */
internal fun replyFields(body: String, internal: Boolean, resolve: Boolean, imageIds: List<String>): JSONObject {
    require(validText(body))
    require(body.isNotBlank() || (!internal && imageIds.isNotEmpty()))
    return json("body" to body).apply {
        if (!internal) {
            put("status", if (resolve) "resolved" else "waiting_for_user")
            if (imageIds.isNotEmpty()) {
                require(imageIds.size <= 5 && imageIds.none(String::isBlank))
                put("attachmentIds", JSONArray(imageIds))
            }
        }
    }
}

internal fun mayTranslate(message: JSONObject) =
    message.str("authorKind") == "user" && !message.optBoolean("internal") &&
        message.str("body").isNotBlank() && validText(message.str("body"))

/** Keep the live head of a conversation when older pages are loaded. The API
 * uses offsets, so a new message can shift one row into both adjacent pages. */
internal data class MessageHistory(
    val rows: List<JSONObject> = emptyList(),
    val visited: Set<String> = emptySet(),
    val cursor: String = ""
) {
    fun merge(recent: List<JSONObject>, older: List<JSONObject>) =
        (recent + rows + older).filter { it.str("id").isNotBlank() }.distinctBy { it.str("id") }

    fun canLoad(next: String) = next.isNotBlank() && next !in visited
    fun load(current: List<JSONObject>, next: String) = MessageHistory(current, visited + next, next)
}

// A read receipt is a write, not a reason to poll or acknowledge again.
internal class ReadTracker {
    private var last: String? = null

    suspend fun acknowledge(messageId: String, mark: suspend () -> Unit): Boolean {
        if (last == messageId || messageId.isBlank()) return false
        mark()
        last = messageId
        return true
    }
}
