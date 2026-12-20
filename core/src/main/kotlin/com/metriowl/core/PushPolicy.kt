package com.metriowl.core

import org.json.JSONObject
import java.time.Instant

private val identifier = Regex("[A-Za-z0-9_-]{1,128}")
fun JSONObject.safeId(key: String) = str(key).takeIf { identifier.matches(it) }.orEmpty()

// The inbox stores a trusted in-app route on the last line of certain messages;
// encrypted push already splits it out. Never open an arbitrary URL from either.
private val targetTypes = setOf("sales_alert", "source_error", "report", "support_message")
private val targetLine = Regex("/(sales|settings/sales|stores|analytics|support)(/[A-Za-z0-9._~%-]+)*(\\?[A-Za-z0-9._~%=&-]*)?")
private fun JSONObject.linkLine() = str("body").substringAfterLast('\n')
    .takeIf { str("type") in targetTypes && targetLine.matches(it) }.orEmpty()

fun JSONObject.inboxText(): String = if (linkLine().isEmpty()) str("body")
    else str("body").substringBeforeLast('\n', "")

fun JSONObject.notificationDestination(): String {
    val type = str("type")
    val link = str("url").ifEmpty { linkLine() }
    val app = safeId("appId")
    val review = safeId("reviewId")
    val draft = safeId("draftId")
    val chat = safeId("conversationId").ifEmpty {
        if (type == "support_message" && link.startsWith("/support/"))
            link.removePrefix("/support/").takeIf { identifier.matches(it) }.orEmpty()
        else ""
    }
    return when {
        chat.isNotEmpty() -> "chat/$chat"
        review.isNotEmpty() -> "review/$review/$draft"
        draft.isNotEmpty() || type == "approval_required" -> "approvals"
        type == "support_message" -> "support/$app"
        type == "sales_alert" || type == "report" && (link.startsWith("/sales/") || link == "/settings/sales") -> "numbers/$app/sales"
        type in setOf("trend_alert", "report") -> "numbers/$app/rating"
        else -> "inbox"
    }
}

fun JSONObject.notificationKey(): String {
    // Relay tags for information events are per *type*, not per conversation.
    val subject = when {
        safeId("conversationId").isNotEmpty() -> "chat:" + safeId("conversationId")
        safeId("reviewId").isNotEmpty() -> "review:" + safeId("reviewId")
        safeId("appId").isNotEmpty() -> "app:" + safeId("appId") + ":" + str("type")
        else -> str("tag").ifBlank { safeId("id") }.ifBlank { "unknown" }
    }
    return subject.digest()
}

fun JSONObject.notificationClass() = str("class").takeIf { it == "action" || it == "report" } ?: "info"

/** Unread action notifications at sending time, for the app icon; null when the instance sent none (older servers). */
fun JSONObject.notificationBadge(): Int? = if (has("badge") && !isNull("badge")) optInt("badge", 0).coerceAtLeast(0) else null

fun Account.notificationActions(item: JSONObject): Set<String> = buildSet {
    val editor = user.str("role") in setOf("admin", "editor")
    when (item.str("type")) {
        "support_message" -> if (support && item.safeId("conversationId").isNotEmpty()) {
            if (editor && can("support:write")) add("reply")
            if (has("support-read-state")) add("read")
            if (editor && can("support:write") && user.safeId("id").isNotEmpty()) add("assign")
        }
        "approval_required" -> if (admin && can("reviews:publish") &&
            item.safeId("draftId").isNotEmpty() && item.optInt("editVersion", -1) >= 0) add("approve")
        "new_review", "assigned" -> if (editor && can("reviews:read") && can("reviews:write") &&
            item.safeId("reviewId").isNotEmpty()) add("claim")
    }
}

// v1 normally omits draftId on approval_required. Bind the button to a unique
// pending version *before* display, never to whichever draft is latest on tap.
fun approvalFor(alert: JSONObject, review: JSONObject): JSONObject? {
    if (alert.str("type") != "approval_required" || review.safeId("id").isEmpty() ||
        review.safeId("id") != alert.safeId("reviewId") || !review.obj("youCan").optBoolean("publishDirectly") ||
        review.optInt("editVersion", -1) < 0) return null
    val sent = runCatching { Instant.parse(alert.str("sentAt")) }.getOrNull() ?: return null
    val draft = review.list("drafts").singleOrNull {
        it.str("status") == "awaiting_approval" && it.safeId("reviewId") == review.safeId("id") &&
            (alert.str("draftId").isEmpty() || alert.str("draftId") == it.safeId("id"))
    } ?: return null
    val requested = runCatching { Instant.parse(draft.str("approvalRequestedAt")) }.getOrNull() ?: return null
    if (requested > sent || draft.safeId("id").isBlank() || draft.str("body").isBlank()) return null
    return json("draftId" to draft.str("id"), "editVersion" to review.optInt("editVersion"), "body" to draft.str("body"))
}

// Avoid an implicit admin takeover via widgets or notifications. The summary
// does not carry assignment/editVersion, so read and compare before writing.
suspend fun Client.claimIfFree(a: Account, reviewId: String, beforeSend: () -> Unit = {}) {
    if (!a.can("reviews:read") || !a.can("reviews:write") || !identifier.matches(reviewId)) throw Failure(403)
    val review = read(a, Call(Op.reviews_review_get, reviewId)).data
    val version = claimVersion(a, reviewId, review) ?: return
    write(a, Call(Op.reviews_review_claim, reviewId), json("editVersion" to version), beforeSend = beforeSend)
}

internal fun claimVersion(a: Account, reviewId: String, review: JSONObject): Int? {
    val version = review.optInt("editVersion", -1)
    if (review.safeId("id") != reviewId || version < 0) throw Failure(409)
    val owner = review.str("assignedUserId")
    if (owner.isNotBlank() && owner == a.user.str("id")) return null
    if (owner.isNotBlank() || !review.obj("youCan").optBoolean("claim")) throw Failure(409)
    return version
}

fun pushRegistrationId(a: Account, token: String, topics: Set<String>): String {
    val push = a.device.obj("push")
    return listOf(a.key, push.str("relay"), push.str("senderKey"), token, topics.sorted().joinToString(","))
        .joinToString("\u0000").digest()
}
