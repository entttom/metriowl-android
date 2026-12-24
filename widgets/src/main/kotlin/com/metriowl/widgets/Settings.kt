package com.metriowl.widgets

import com.metriowl.core.*
import org.json.JSONArray
import org.json.JSONObject

/** Figures that "Offen" and the header of "Heute" can show, in the order offered by the settings page. */
val figureKeys = listOf("reviews_open", "reviews_mine", "reviews_overdue", "reviews_due_today",
    "approvals", "support_unread", "support_open")
val defaultFigures = listOf("reviews_open", "approvals", "support_unread")
val salesMetrics = listOf("earnings", "refunds", "mrr", "units_sold", "downloads", "installs",
    "new_subscriptions", "active_subscriptions", "cancellations")
val moneyMetrics = setOf("earnings", "refunds", "mrr")
val salesPeriods = listOf("last_day", "7d", "30d", "90d", "month", "365d")
val ratingPeriods = listOf(7, 30, 90, 365)
val reviewScopes = listOf("auto", "mine", "open")
val entryKinds = listOf("review", "approval", "support")
val amountModes = listOf("app", "show", "hide")

/** Query parameters a MetriOwl instance before widget settings does not know (it rejects them as input errors). */
private val newParams = setOf("app_ids", "rating_days", "top_scope", "top_limit", "figure_metric", "figure_period")
private val appId = Regex("[A-Za-z0-9_-]{1,128}")

/**
 * Settings of one placed widget. Every default reproduces the widget as it was before settings existed, and
 * [args] then sends exactly the request of that time. Settings without effect for a widget kind are ignored.
 */
data class WidgetSettings(
    val apps: List<String> = emptyList(),
    val stamp: Boolean = true,
    // Umsatz
    val metric: String = "earnings",
    val period: String = "last_day",
    val comparison: Boolean = true,
    val trend: Boolean = true,
    val goal: Boolean = true,
    // Umsatz and Heute: amounts while the device is locked ("app" follows the app-wide setting)
    val amounts: String = "app",
    // Bewertung
    val ratingDays: Int = 30,
    val ratingChange: Boolean = true,
    val ratingCount: Boolean = true,
    val responseRate: Boolean = true,
    // Offen and the header of Heute
    val figures: List<String> = defaultFigures,
    // Heute
    val entries: List<String> = entryKinds,
    val scope: String = "auto",
    val claim: Boolean = true,
) {
    /** Umsatz shows the `figure` block instead of today's `sales` block. */
    val usesFigure get() = metric != "earnings" || period != "last_day"

    /** The app part of the widget's route: one app or, for all or several apps, the overview of all. */
    val routeScope get() = apps.singleOrNull().orEmpty()

    /** Stored in the widget's option (`pref`): a single app keeps the value older versions wrote. */
    val appOption get() = apps.joinToString(",")

    fun revealLocked(appWide: Boolean) = when (amounts) {
        "show" -> true
        "hide" -> false
        else -> appWide
    }

    /** Request parameters; only values that differ from the default are sent. */
    fun args(card: Card, tall: Boolean = false): Map<String, String> = buildMap {
        if (apps.size > 1) put("app_ids", apps.joinToString(",")) else put("app_id", apps.firstOrNull().orEmpty())
        when (card) {
            Card.Sales -> if (usesFigure) {
                put("figure_metric", metric)
                if (period != "last_day") put("figure_period", period)
            }
            Card.Rating -> if (ratingDays != 30) put("rating_days", ratingDays.toString())
            Card.Today -> {
                if (scope != "auto") put("top_scope", scope)
                if (tall) put("top_limit", "6")
            }
            Card.Open -> Unit
        }
    }

    fun call(card: Card, tall: Boolean = false) = Call(Op.home_summary_get, args = args(card, tall))

    /** The request an older instance understands, or null when no faithful one exists (several apps). */
    fun legacyCall(): Call? = if (apps.size > 1) null else Call(Op.home_summary_get, args = mapOf("app_id" to routeScope))

    /** What remains when the instance ignored the settings it does not know: default content, own display choices. */
    fun legacy() = copy(metric = "earnings", period = "last_day", ratingDays = 30, scope = "auto")

    fun encode(): String = json(
        "stamp" to stamp, "metric" to metric, "period" to period, "comparison" to comparison, "trend" to trend,
        "goal" to goal, "amounts" to amounts, "ratingDays" to ratingDays, "ratingChange" to ratingChange,
        "ratingCount" to ratingCount, "responseRate" to responseRate, "figures" to JSONArray(figures),
        "entries" to JSONArray(entries), "scope" to scope, "claim" to claim
    ).toString()

    companion object {
        /** Reads stored settings; anything unknown or damaged falls back to the default. */
        fun decode(apps: String, stored: String): WidgetSettings {
            val d = WidgetSettings()
            val o = runCatching { JSONObject(stored) }.getOrNull() ?: JSONObject()
            fun flag(key: String, default: Boolean) = if (o.opt(key) is Boolean) o.getBoolean(key) else default
            fun pick(key: String, allowed: Collection<String>, default: String) =
                o.str(key).takeIf { it in allowed } ?: default
            fun keys(key: String, allowed: List<String>, default: List<String>): List<String> {
                val array = o.optJSONArray(key) ?: return default
                return (0 until array.length()).map { array.optString(it) }.filter { it in allowed }.distinct()
            }
            return WidgetSettings(
                apps = apps.split(',').map(String::trim).filter { appId.matches(it) }.distinct().take(50),
                stamp = flag("stamp", d.stamp),
                metric = pick("metric", salesMetrics, d.metric),
                period = pick("period", salesPeriods, d.period),
                comparison = flag("comparison", d.comparison),
                trend = flag("trend", d.trend),
                goal = flag("goal", d.goal),
                amounts = pick("amounts", amountModes, d.amounts),
                ratingDays = o.optInt("ratingDays", d.ratingDays).takeIf { it in ratingPeriods } ?: d.ratingDays,
                ratingChange = flag("ratingChange", d.ratingChange),
                ratingCount = flag("ratingCount", d.ratingCount),
                responseRate = flag("responseRate", d.responseRate),
                figures = keys("figures", figureKeys, d.figures),
                entries = keys("entries", entryKinds, d.entries),
                scope = pick("scope", reviewScopes, d.scope),
                claim = flag("claim", d.claim),
            )
        }
    }
}

internal fun Call.usesNewParams() = args.any { (key, value) -> key in newParams && value.isNotBlank() }

internal fun Call.withoutLimit() = copy(args = args - "top_limit")

fun metricLabel(metric: String) = when (metric) {
    "earnings" -> tr("Earnings", "Einnahmen")
    "refunds" -> tr("Refunds", "Rückerstattungen")
    "mrr" -> "MRR"
    "units_sold" -> tr("Units sold", "Verkaufte Einheiten")
    "downloads" -> "Downloads"
    "installs" -> tr("Installs", "Installationen")
    "new_subscriptions" -> tr("New subscriptions", "Neue Abos")
    "active_subscriptions" -> tr("Active subscriptions", "Aktive Abos")
    "cancellations" -> tr("Cancellations", "Kündigungen")
    else -> metric
}

fun periodLabel(period: String) = when (period) {
    "last_day" -> tr("Last day", "Letzter Tag")
    "7d" -> tr("7 days", "7 Tage")
    "30d" -> tr("30 days", "30 Tage")
    "90d" -> tr("90 days", "90 Tage")
    "month" -> tr("This month", "Laufender Monat")
    "365d" -> tr("365 days", "365 Tage")
    else -> period
}

/** Name of a figure on the settings page. */
fun figureLabel(key: String) = when (key) {
    "reviews_open" -> tr("Open reviews", "Offene Reviews")
    "reviews_mine" -> tr("Assigned to me", "Mir zugewiesen")
    "reviews_overdue" -> tr("Overdue", "Überfällig")
    "reviews_due_today" -> tr("Due today", "Heute fällig")
    "approvals" -> tr("Pending approvals", "Wartende Freigaben")
    "support_unread" -> tr("Unread support", "Ungelesener Support")
    "support_open" -> tr("Open support", "Offener Support")
    else -> key
}

/** Short name of a figure inside the widget (the defaults keep their former names). */
internal fun figureShort(key: String) = when (key) {
    "reviews_open" -> "Reviews"
    "reviews_mine" -> tr("Mine", "Meine")
    "reviews_overdue" -> tr("Overdue", "Überfällig")
    "reviews_due_today" -> tr("Due today", "Heute fällig")
    "approvals" -> tr("Approvals", "Freigaben")
    "support_unread" -> "Support"
    "support_open" -> tr("Open chats", "Offene Chats")
    else -> key
}

fun entryLabel(kind: String) = when (kind) {
    "review" -> "Reviews"
    "approval" -> tr("Approvals", "Freigaben")
    "support" -> "Support"
    else -> kind
}

fun scopeLabel(scope: String) = when (scope) {
    "auto" -> tr("Automatic (mine if any)", "Automatisch (mir zugewiesene, wenn es welche gibt)")
    "mine" -> tr("Only assigned to me", "Nur mir zugewiesene")
    "open" -> tr("All open", "Alle offenen")
    else -> scope
}

fun amountsLabel(mode: String) = when (mode) {
    "app" -> tr("As in the app", "Wie in der App")
    "show" -> tr("Show", "Zeigen")
    "hide" -> tr("Hide", "Verbergen")
    else -> mode
}

/** Which figures the account may see at all (others are skipped silently). */
fun availableFigures(account: Account): List<String> = figureKeys.filter { key ->
    when {
        key.startsWith("reviews_") -> account.can("reviews:read")
        key == "approvals" -> account.admin && account.can("reviews:publish")
        else -> account.support && account.has("support-read-state")
    }
}

/** Option keys of a widget: the app choice keeps the key of older versions, the rest is one JSON document. */
internal fun configKey(option: String) = "$option:config"
internal fun legacyKey(option: String) = "$option:legacy"

internal suspend fun widgetSettings(store: LocalData, option: String) =
    WidgetSettings.decode(store.option(option), store.option(configKey(option)))

internal suspend fun saveWidgetSettings(store: LocalData, option: String, settings: WidgetSettings) {
    store.setOption(option, settings.appOption)
    store.setOption(configKey(option), settings.encode())
    store.setOption(legacyKey(option), "")
    store.setOption("$option:error", "")
    store.setOption("$option:blocked", "")
}
