package com.metriowl.widgets

import com.metriowl.core.*
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.math.roundToInt

internal enum class Card(val sales: Boolean, val rating: Boolean, val open: Boolean) {
    Sales(true, false, false), Rating(false, true, false), Open(false, false, true), Today(true, true, true);

    fun topics(a: Account): Set<String> = buildSet {
        if (!a.has("refresh-signals") || !a.has("home-summary")) return@buildSet
        if (sales && a.finance && a.can("sales:read")) add("sales")
        if (rating && a.can("reviews:read")) add("rating")
        if (open) {
            if (a.can("reviews:read")) add("reviews")
            if (a.admin && a.can("reviews:publish")) add("approvals")
            if (a.support && a.has("support-read-state")) add("support")
        }
    }

    fun route(app: String, hasReviews: Boolean): String = when (this) {
        Sales -> "numbers/$app/sales"
        Rating -> "numbers/$app/rating"
        Open -> if (hasReviews) "reviews/$app" else "support/$app"
        Today -> if (app.isEmpty()) "today" else "today/$app"
    }
}

internal data class WidgetSale(val label: String, val date: String, val change: String,
                               val trend: List<Double?>, val goal: String?)
internal data class WidgetRating(val value: Double?, val label: String, val trend: String)
internal data class Task(val label: String, val route: String)
internal data class WidgetData(
    val stamp: String, val sale: WidgetSale?, val rating: WidgetRating?,
    val counts: List<Pair<String, Int>>, val tasks: List<Task>, val claim: String?
)

private fun JSONObject.number(field: String) = optDouble(field).takeIf(Double::isFinite)
private fun decimal(value: Double) = String.format(Locale.getDefault(), "%.2f", value)
private fun delta(value: Double?) = value?.let { (if (it > 0) "+" else "") + (it * 100).roundToInt() + "%" } ?: "–"

private fun sales(block: JSONObject, reveal: Boolean): WidgetSale {
    val money = reveal && !block.optBoolean("amountsWithheld", true) && block.has("earnings")
    val stats = if (money) block.obj("earnings") else block.obj("units").obj("unitsSold")
    val source = if (money) stats.list("trend") else block.list("trend")
    val value = stats.number("value")
    val label = when {
        money -> (value?.let(::decimal) ?: "–") + " " + stats.str("currency")
        else -> (value?.toLong()?.toString() ?: "–") + tr(" units", " Stück")
    }
    val goal = if (money) block.obj("goal").number("share")?.let {
        tr("Goal ", "Ziel ") + (it * 100).roundToInt() + "%"
    } else null
    val date = runCatching { LocalDate.parse(block.str("lastDay"))
        .format(DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT)) }.getOrDefault("–")
    return WidgetSale(label, date, delta(stats.number("change")),
        source.takeLast(14).map { it.number(if (money) "value" else "unitsSold") }, goal)
}

private fun rating(block: JSONObject): WidgetRating {
    val average = block.number("average")
    val change = block.number("change")
    return WidgetRating(average, average?.let(::decimal) ?: "–",
        change?.let { (if (it > 0) "+" else "") + decimal(it) } ?: "–")
}

internal fun snapshotTime(at: Long, now: Long = System.currentTimeMillis()): String {
    val atZone = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault())
    val today = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate()
    return if (today == atZone.toLocalDate()) atZone.format(DateTimeFormatter.ofPattern("HH:mm"))
    else atZone.format(DateTimeFormatter.ofPattern("dd.MM. HH:mm"))
}

internal fun summary(card: Card, account: Account, scope: String, snapshot: Snapshot,
                     homeScreen: Boolean, unlocked: Boolean, allowLocked: Boolean,
                     blocked: String = ""): WidgetData? {
    val data = snapshot.data
    // A cached all-app response must not be used to fill a scoped widget (or vice versa).
    if (data.str("appId") != scope) return null
    val trustedHome = homeScreen && unlocked
    val sale = if (card.sales && account.can("sales:read")) data.optJSONObject("sales")?.let {
        sales(it, account.finance && (trustedHome || allowLocked))
    } else null
    val rating = if (card.rating && account.can("reviews:read")) data.optJSONObject("rating")?.let(::rating) else null
    val reviews = if (card.open && account.can("reviews:read")) data.optJSONObject("reviews") else null
    val approvals = if (card.open && account.admin && account.can("reviews:publish")) data.optJSONObject("approvals") else null
    val support = if (card.open && account.support && account.has("support-read-state")) data.optJSONObject("support") else null
    val counts = buildList {
        reviews?.let { add("Reviews" to it.optInt("open")) }
        approvals?.let { add(tr("Approvals", "Freigaben") to it.optInt("pending")) }
        support?.let { add("Support" to it.optInt("unread")) }
    }
    val top = reviews?.list("top").orEmpty()
    val claim = top.firstOrNull()?.safeId("id")?.takeIf {
        it.isNotBlank() && it != blocked && account.can("reviews:write") && reviews?.str("topScope") == "open"
    }
    val tasks = if (card != Card.Today) emptyList() else {
        // Preserve the server's ordering within each queue, taking a first item
        // from each nonempty queue before adding any second item.
        val queues = listOf(top, approvals?.list("top").orEmpty(), support?.list("top").orEmpty())
        (0..2).flatMap { n -> queues.mapNotNull { it.getOrNull(n) } }.mapNotNull { row ->
            val id = row.safeId("id").ifBlank { return@mapNotNull null }
            if (scope.isNotEmpty() && row.str("appId") != scope) return@mapNotNull null
            val (type, route) = when (row.str("kind")) {
                "review" -> "★ " + row.str("rating") to "review/$id"
                "approval" -> tr("Approval", "Freigabe") to "review/${row.safeId("reviewId")}/$id"
                "support" -> "Support" to "chat/$id"
                else -> return@mapNotNull null
            }
            // Never hand the launcher user-provided review, draft or chat text.
            val app = if (trustedHome) row.str("appName").take(32) else ""
            Task(listOf(type, app).filter(String::isNotBlank).joinToString(" · "), route)
        }.take(3)
    }
    val at = runCatching { Instant.parse(data.str("generatedAt")).toEpochMilli() }.getOrDefault(snapshot.at)
    return WidgetData(snapshotTime(at), sale, rating, counts, tasks, claim)
}
