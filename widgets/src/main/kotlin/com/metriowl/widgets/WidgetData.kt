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

enum class Card(val sales: Boolean, val rating: Boolean, val open: Boolean) {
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
                               val trend: List<Double?>, val goal: String?, val name: String? = null)
internal data class WidgetRating(val value: Double?, val label: String, val trend: String, val days: Int = 30,
                                 val count: Int? = null, val responseRate: String? = null,
                                 val history: List<Double?> = emptyList())
internal data class Task(val label: String, val route: String)
internal data class Count(val key: String, val label: String, val value: Int)
internal data class WidgetData(
    val stamp: String, val sale: WidgetSale?, val rating: WidgetRating?,
    val counts: List<Count>, val tasks: List<Task>, val claim: String?
)

private fun JSONObject.number(field: String) = optDouble(field).takeIf(Double::isFinite)
private fun decimal(value: Double) = String.format(Locale.getDefault(), "%.2f", value)
private fun delta(value: Double?) = value?.let { (if (it > 0) "+" else "") + (it * 100).roundToInt() + "%" } ?: "–"
private fun shortDate(value: String) = runCatching { LocalDate.parse(value)
    .format(DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT)) }.getOrDefault("–")

private fun sales(block: JSONObject, reveal: Boolean): WidgetSale {
    val money = reveal && !block.optBoolean("amountsWithheld", true) && block.has("earnings")
    val stats = if (money) block.obj("earnings") else block.obj("units").obj("unitsSold")
    val source = if (money) stats.list("trend") else block.list("trend")
    val value = stats.number("value")
    val label = when {
        money -> (value?.let(::decimal) ?: "–") + " " + stats.str("currency")
        else -> (value?.toLong()?.toString() ?: "–") + tr(" units", " Stück")
    }
    val goal = if (money) goal(block) else null
    return WidgetSale(label, shortDate(block.str("lastDay")), delta(stats.number("change")),
        source.takeLast(14).map { it.number(if (money) "value" else "unitsSold") }, goal)
}

private fun goal(sales: JSONObject?) = sales?.obj("goal")?.number("share")?.let {
    tr("Goal ", "Ziel ") + (it * 100).roundToInt() + "%"
}

/**
 * The chosen sales figure (block `figure`). The label follows the metric the server computed, which is a count when
 * the person has no financial access. A money value stays hidden unless [reveal]; then no comparison or trend either.
 */
private fun figure(block: JSONObject, sales: JSONObject?, reveal: Boolean): WidgetSale {
    val metric = block.str("metric")
    val money = block.optBoolean("money") || metric in moneyMetrics
    val visible = !money || reveal
    val value = block.number("value")
    val label = when {
        !visible -> "•••"
        money -> (value?.let(::decimal) ?: "–") + " " + block.str("currency")
        else -> value?.toLong()?.toString() ?: "–"
    }
    val period = block.str("period")
    val date = if (period == "last_day" || period.isBlank()) shortDate(block.str("to")) else periodLabel(period)
    return WidgetSale(label, date, if (visible) delta(block.number("change")) else "",
        if (visible) block.list("trend").map { it.number("value") } else emptyList(),
        if (visible && money && metric == "earnings") goal(sales) else null, metricLabel(metric))
}

private fun rating(block: JSONObject): WidgetRating {
    val average = block.number("average")
    val change = block.number("change")
    return WidgetRating(average, average?.let(::decimal) ?: "–",
        change?.let { (if (it > 0) "+" else "") + decimal(it) } ?: "–",
        block.optInt("days", 30).takeIf { it in ratingPeriods } ?: 30,
        if (block.has("count") && !block.isNull("count")) block.optInt("count") else null,
        block.number("responseRate")?.let { (it * 100).roundToInt().toString() + "%" },
        block.list("trend").takeLast(14).map { it.number("average") })
}

internal fun snapshotTime(at: Long, now: Long = System.currentTimeMillis()): String {
    val atZone = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault())
    val today = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate()
    return if (today == atZone.toLocalDate()) atZone.format(DateTimeFormatter.ofPattern("HH:mm"))
    else atZone.format(DateTimeFormatter.ofPattern("dd.MM. HH:mm"))
}

/** A cached answer fits a widget only if it was made for exactly the widget's apps. */
internal fun fits(data: JSONObject, settings: WidgetSettings): Boolean =
    if (settings.apps.size > 1) data.str("appId").isEmpty() && data.strings("appIds") == settings.apps.toSet()
    else data.str("appId") == settings.routeScope && data.strings("appIds").isEmpty()

internal fun summary(card: Card, account: Account, scope: String, snapshot: Snapshot,
                     homeScreen: Boolean, unlocked: Boolean, allowLocked: Boolean,
                     blocked: String = ""): WidgetData? =
    summary(card, account, WidgetSettings(apps = listOfNotNull(scope.ifEmpty { null })), snapshot,
        homeScreen, unlocked, allowLocked, blocked)

internal fun summary(card: Card, account: Account, settings: WidgetSettings, snapshot: Snapshot,
                     homeScreen: Boolean, unlocked: Boolean, allowLocked: Boolean,
                     blocked: String = "", limit: Int = 3): WidgetData? {
    val data = snapshot.data
    // A cached all-app response must not be used to fill a scoped widget (or vice versa).
    if (!fits(data, settings)) return null
    val trustedHome = homeScreen && unlocked
    val reveal = account.finance && (trustedHome || allowLocked)
    val sale = if (card.sales && account.can("sales:read")) {
        if (card == Card.Sales && settings.usesFigure) data.optJSONObject("figure")?.let {
            figure(it, data.optJSONObject("sales"), reveal)
        } else data.optJSONObject("sales")?.let { sales(it, reveal) }
    } else null
    val rating = if (card.rating && account.can("reviews:read")) data.optJSONObject("rating")?.let(::rating) else null
    val reviews = if (card.open && account.can("reviews:read")) data.optJSONObject("reviews") else null
    val approvals = if (card.open && account.admin && account.can("reviews:publish")) data.optJSONObject("approvals") else null
    val support = if (card.open && account.support && account.has("support-read-state")) data.optJSONObject("support") else null
    val counts = settings.figures.mapNotNull { key ->
        val value = when (key) {
            "reviews_open" -> reviews?.optInt("open")
            "reviews_mine" -> reviews?.optInt("mine")
            "reviews_overdue" -> reviews?.optInt("overdue")
            "reviews_due_today" -> reviews?.optInt("dueToday")
            "approvals" -> approvals?.optInt("pending")
            "support_unread" -> support?.optInt("unread")
            "support_open" -> support?.optInt("open")
            else -> null
        }
        value?.let { Count(key, figureShort(key), it) }
    }
    val kinds = if (card == Card.Today) settings.entries else entryKinds
    val top = reviews?.list("top").orEmpty()
    val claimable = card == Card.Open || (settings.claim && "review" in kinds)
    val claim = top.firstOrNull()?.safeId("id")?.takeIf {
        claimable && it.isNotBlank() && it != blocked && account.can("reviews:write") && reviews?.str("topScope") == "open"
    }
    val tasks = if (card != Card.Today && card != Card.Open) emptyList() else {
        // Preserve the server's ordering within each queue, taking a first item
        // from each nonempty queue before adding any second item.
        val queues = listOf(
            top.takeIf { "review" in kinds }.orEmpty(),
            approvals?.list("top").orEmpty().takeIf { "approval" in kinds }.orEmpty(),
            support?.list("top").orEmpty().takeIf { "support" in kinds }.orEmpty()
        )
        (0 until 6).flatMap { n -> queues.mapNotNull { it.getOrNull(n) } }.mapNotNull { row ->
            val id = row.safeId("id").ifBlank { return@mapNotNull null }
            val app = row.str("appId")
            if (settings.apps.isNotEmpty() && app !in settings.apps) return@mapNotNull null
            val (type, route) = when (row.str("kind")) {
                "review" -> "★ " + row.str("rating") to "review/$id"
                "approval" -> tr("Approval", "Freigabe") to "review/${row.safeId("reviewId")}/$id"
                "support" -> "Support" to "chat/$id"
                else -> return@mapNotNull null
            }
            // Never hand the launcher user-provided review, draft or chat text.
            val name = if (trustedHome) row.str("appName").take(32) else ""
            Task(listOf(type, name).filter(String::isNotBlank).joinToString(" · "), route)
        }.take(limit)
    }
    val at = runCatching { Instant.parse(data.str("generatedAt")).toEpochMilli() }.getOrDefault(snapshot.at)
    return WidgetData(snapshotTime(at), sale, rating, counts, tasks, claim)
}
