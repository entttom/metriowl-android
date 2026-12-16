package com.metriowl.reviews

import com.metriowl.core.*
import org.json.JSONObject
import java.net.URLDecoder
import java.time.Duration
import java.time.Instant

/** Saved views come from the web URL, whose keys differ from the API's. */
internal fun queueFields(query: String): Map<String, String> {
    val aliases = mapOf("app" to "appId", "version" to "appVersion", "assignee" to "assigneeId", "label" to "labelId")
    val keys = Op.reviews_queue_list.query.split(' ') - setOf("cursor", "limit")
    return buildMap {
        for (pair in query.substringAfter('?').split('&')) {
            val name = pair.substringBefore('=')
            val key = aliases[name] ?: name
            if (key !in keys) continue
            val value = runCatching { URLDecoder.decode(pair.substringAfter('=', ""), "UTF-8") }.getOrNull()
            if (!value.isNullOrBlank()) put(key, value)
        }
        if ("q" in this) put("locale", language)
    }
}

internal fun entryQuery(app: String, extra: String) = form(buildMap {
    if (app.isNotBlank()) put("appId", app)
    if (extra.toIntOrNull() in 1..5) {
        put("scope", "all")
        put("rating", extra)
    }
    if (extra in listOf("mine", "open", "overdue", "unassigned", "all")) put("scope", extra)
})

internal val priorities get() = mapOf(
    "low" to tr("Low", "Niedrig"), "normal" to "Normal",
    "high" to tr("High", "Hoch"), "urgent" to tr("Urgent", "Dringend")
)
internal val scopes get() = mapOf(
    "open" to tr("Open", "Offen"), "mine" to tr("Assigned to me", "Mir zugewiesen"),
    "unassigned" to tr("Unassigned", "Nicht zugewiesen"), "overdue" to tr("Overdue", "Überfällig"),
    "all" to tr("All", "Alle")
)
internal val statuses get() = mapOf(
    "imported" to tr("Imported", "Importiert"), "new" to tr("New", "Neu"),
    "notified" to tr("Notified", "Benachrichtigt"), "draft_ready" to tr("Draft ready", "Entwurf bereit"),
    "awaiting_approval" to tr("Awaiting approval", "Wartet auf Freigabe"),
    "approved" to tr("Approved", "Freigegeben"), "pending_publish" to tr("Pending in store", "Wartet auf Store"),
    "published" to tr("Published", "Veröffentlicht"), "snoozed" to tr("Snoozed", "Zurückgestellt"),
    "ignored" to tr("Ignored", "Ignoriert"), "no_reply" to tr("Done", "Erledigt"),
    "failed" to tr("Failed", "Fehlgeschlagen"), "error" to tr("Error", "Fehler"),
    "publish_failed" to tr("Publishing failed", "Veröffentlichung fehlgeschlagen")
)
internal val closed = setOf("published", "pending_publish", "ignored", "no_reply", "imported")

internal fun age(iso: String, now: Instant = Instant.now()): String {
    val start = runCatching { Instant.parse(iso) }.getOrNull() ?: return ""
    val elapsed = Duration.between(start, now)
    return when {
        elapsed.toDays() > 0 -> tr("${elapsed.toDays()} d ago", "vor ${elapsed.toDays()} T.")
        elapsed.toHours() > 0 -> tr("${elapsed.toHours()} h ago", "vor ${elapsed.toHours()} Std.")
        elapsed.toMinutes() > 0 -> tr("${elapsed.toMinutes()} min ago", "vor ${elapsed.toMinutes()} Min.")
        else -> tr("Just now", "Gerade eben")
    }
}

internal enum class Quick(val op: Op, val undo: Op) {
    Claim(Op.reviews_review_claim, Op.reviews_review_release),
    Snooze(Op.reviews_review_snooze, Op.reviews_review_unsnooze),
    Done(Op.reviews_review_status_set, Op.reviews_review_reopen);

    val title get() = when (this) {
        Claim -> tr("Claim", "Übernehmen")
        Snooze -> tr("Snooze 24h", "24 h zurückstellen")
        Done -> tr("Done", "Erledigt")
    }
    fun payload(row: JSONObject) = when (this) {
        Claim -> json("editVersion" to row.getInt("editVersion"))
        Snooze -> json("hours" to 24)
        Done -> json("status" to "no_reply")
    }
}

internal fun Account.mayHandle(row: JSONObject): Boolean {
    if (admin) return true
    if (user.str("role") != "editor" || row.str("status") == "awaiting_approval") return false
    val owner = row.str("assignedUserId")
    return owner.isBlank() || owner == user.str("id")
}

internal fun Account.quickActions(row: JSONObject, online: Boolean): List<Quick> = buildList {
    if (!online || !can("reviews:write") || !mayHandle(row) || row.str("status") in closed) return@buildList
    if (row.str("assignedUserId").isBlank() && !row.isNull("editVersion")) add(Quick.Claim)
    if (row.str("status") == "awaiting_approval" || isSnoozed(row)) return@buildList
    add(Quick.Snooze)
    // Only offer the shortcut where reopening is also available.
    if (has("review-notes")) add(Quick.Done)
}

internal fun isSnoozed(row: JSONObject) = runCatching {
    Instant.parse(row.str("snoozedUntil")).isAfter(Instant.now())
}.getOrDefault(false)

internal fun gateTitle(verdict: String) = when (verdict) {
    "pass" -> tr("Passed", "Bestanden")
    "block" -> tr("Blocked", "Blockiert")
    "warning" -> tr("Warning", "Warnung")
    else -> tr("Not checked", "Ungeprüft")
}

internal fun canSubmitGate(
    verdict: String, overrideAllowed: Boolean, reason: String, confirmed: Boolean
): Boolean = when (verdict) {
    // The GET endpoint only reads the last check. On a new draft the
    // authoritative check runs during publish, stopping on warnings/blocks.
    "", "pass" -> true
    "warning" -> confirmed
    "block" -> overrideAllowed && confirmed && reason.trim().codePointCount(0, reason.trim().length) in 8..500
    else -> false
}

internal fun matchesDraft(draft: JSONObject, id: String, draftId: String, text: String, approving: Boolean): Boolean {
    if (draftId.isBlank() || draft.str("id") != draftId || draft.str("reviewId") != id || draft.str("body").isBlank()) return false
    return if (approving) draft.str("status") == "awaiting_approval"
    else draft.str("status") == "draft" && draft.str("body") == text
}

internal fun submissionFields(version: Int, verdict: String, reason: String) =
    json("editVersion" to version).apply {
        if (verdict == "warning") put("acknowledgeWarning", true)
        if (verdict == "block") put("overrideReason", reason.trim())
    }

internal fun receipt(state: String) = when (state) {
    "published" -> tr("Published", "Veröffentlicht")
    "awaiting_approval" -> tr("Submitted for approval", "Zur Freigabe eingereicht")
    "pending_publish" -> tr("Submitted, awaiting store review", "Eingereicht, wartet auf Store-Prüfung")
    else -> null
}
