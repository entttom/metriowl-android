package com.metriowl.metrics

import com.metriowl.core.*
import org.json.JSONObject
import java.text.DateFormat
import java.text.NumberFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Date

internal fun day(raw: String): String = runCatching {
    // Report dates name a day (PT for sales, UTC for ratings), not an instant in the phone's zone.
    LocalDate.parse(raw.take(10)).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
}.getOrDefault(raw.take(10))

internal fun timestamp(raw: String): String = runCatching {
    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date.from(Instant.parse(raw)))
}.getOrDefault(day(raw))

internal fun figure(value: Double, digits: Int = 0): String {
    if (!value.isFinite()) return "–"
    return NumberFormat.getNumberInstance().apply {
        minimumFractionDigits = digits
        maximumFractionDigits = digits
    }.format(value)
}

internal fun share(value: Double): String = if (!value.isFinite()) "–" else
    NumberFormat.getPercentInstance().apply { maximumFractionDigits = 1 }.format(value)

internal fun delta(change: Double): String = changed(change).let { if (it.isEmpty()) "" else " · $it" }

internal fun changed(change: Double, asRatio: Boolean = true): String {
    if (!change.isFinite()) return ""
    return (if (change > 0) "+" else "") + (if (asRatio) share(change) else figure(change, 2))
}

internal fun ratio(current: Double, previous: Double) =
    if (previous > 0) (current - previous) / previous else Double.NaN

/** One day is the last one every store has delivered; only servers with `last-day` can answer it. */
internal fun periods(a: Account) = (if (a.has("last-day")) listOf(1) else emptyList()) + listOf(7, 30, 90)

internal fun periodName(days: Int) = if (days == 1) tr("Last day", "Letzter Tag") else tr("$days days", "$days Tage")

internal data class Period(val app: String, val days: Int) {
    val sales = mapOf("period" to days.toString(), "apps" to app, "granularity" to "day", "compare" to "previous_period")
    val usage = mapOf("range" to if (days == 1) "last_day" else "${days}d")
    /** A single day has no trend of its own: the charts then show the 14 days up to it. */
    val trendDays = if (days == 1) 14 else days
    val ratings = mapOf("period" to days.toString())
    fun overview(filter: Boolean) = Call(Op.insights_overview_get,
        args = ratings + ("locale" to language) + if (filter && app.isNotEmpty()) mapOf("app_id" to app) else emptyMap())
    fun distribution(id: String) = Call(Op.insights_rating_distribution_get, id, ratings)
    fun reviewRoute(stars: Int) = "reviews/$app/$stars"
    fun anomalies(sales: Boolean) = Call(
        if (sales) Op.sales_insights_list else Op.intelligence_anomaly_list,
        args = mapOf((if (sales) "app_id" else "appId") to app, "locale" to language, "state" to "open")
    )
}

internal data class RatingsReport(
    val average: Double, val change: Double, val count: Double, val countChange: Double,
    val response: Double, val points: List<Pair<String, Double>>, val versions: List<JSONObject>
)

internal fun ratingsReport(data: JSONObject, period: Period, supportsFilter: Boolean): RatingsReport {
    val metrics = data.obj("metrics")
    if (period.app.isNotBlank() && !supportsFilter) {
        // Older servers only return a handful of per-app values. Never mix in workspace-wide
        // response rates, versions or chart points under the selected app's name.
        val row = metrics.obj("perApp").obj(period.app)
        val average = row.optDouble("avg")
        return RatingsReport(average, average - row.optDouble("previousAvg"), row.optDouble("count"),
            Double.NaN, Double.NaN, emptyList(), emptyList())
    }
    val current = metrics.obj("cur")
    val previous = metrics.obj("prev")
    val count = current.optDouble("total")
    val oldCount = previous.optDouble("total")
    val average = if (count > 0) current.optDouble("averageRating") else Double.NaN
    val change = if (oldCount > 0) average - previous.optDouble("averageRating") else Double.NaN
    val response = if (count > 0) current.optDouble("responseRate") else Double.NaN
    // The endpoint includes extra comparison buckets. Limit labels to the selected period.
    val bucketDays = data.optInt("bucketDays", 1).coerceAtLeast(1)
    val points = data.list("buckets").zip(metrics.list("buckets"))
        .takeLast((period.trendDays + bucketDays - 1) / bucketDays)
        .mapNotNull { (bucket, values) ->
            val total = values.optDouble("count")
            val label = day(bucket.str("to"))
            if (total > 0 && label.isNotEmpty()) label to (values.optDouble("ratingSum") / total) else null
        }
    return RatingsReport(average, change, count, ratio(count, oldCount), response, points, metrics.obj("metrics").list("versionStats"))
}

internal fun starCounts(distributions: List<JSONObject>) =
    distributions.flatMap { it.list("ratings") }.filter { it.optInt("rating") in 1..5 }
        .groupBy { it.optInt("rating") }.mapValues { (_, rows) -> rows.sumOf { it.optLong("count") } }

internal const val BATCH_SIZE = 8

internal fun Period.appIds(apps: Collection<String>, limit: Int): List<String> =
    if (app.isNotBlank()) listOf(app)
    else apps.filter { it.isNotBlank() }.distinct().take(limit)

internal fun hasSource(data: JSONObject): Boolean {
    val availability = data.obj("availability")
    if (availability.str("status") == "no_source") return false
    return data.optJSONArray("storesConnected")?.let { it.length() > 0 } ?: (availability.optInt("sourceCount", 1) > 0)
}

internal fun salesCurrency(account: Account, data: JSONObject, choice: String): String? =
    choice.takeIf { account.can("sales:read") && account.finance && data.optBoolean("financial") && it.matches(Regex("[A-Z]{3}")) }

/** Which day "Last day" is; blank for the longer periods. */
internal fun reportDay(data: JSONObject, period: Period, field: String = "day"): String =
    if (period.days == 1) data.str(field).let { if (it.isBlank()) "" else day(it) } else ""

/** A delivered day without any sale has an empty amount: that is zero, not unknown. */
internal fun dayMetric(data: JSONObject, key: String, currency: String?, period: Period): Double {
    val sold = metric(data, key, currency)
    val none = period.days == 1 && currency != null && data.optJSONObject(key)?.length() == 0
    return if (none) 0.0 else sold
}

internal fun metric(data: JSONObject, key: String, currency: String?): Double = when (key) {
    "proceeds", "revenue" -> if (currency == null) Double.NaN else data.obj(key).optDouble(currency)
    "downloads", "installs", "unitsSold" -> data.optDouble(key)
    else -> Double.NaN
}

internal fun salesPoints(data: JSONObject, key: String, currency: String?): List<Pair<String, Double>> {
    val availability = data.obj("availability")
    val through = availability.str("dataThrough")
    val missing = availability.strings("missingDays")
    return data.list(if (data.has("trend")) "trend" else "series").mapNotNull { row ->
        val date = row.str("date")
        val value = metric(row, key, currency)
        if (!value.isFinite() || date.isBlank() || date in missing || (through.isNotBlank() && date > through)) null
        else day(date) to value
    }
}

internal fun saleTitle(row: JSONObject, op: Op) = when (op) {
    Op.sales_apps_list -> row.obj("app").str("name")
    Op.sales_countries_list -> row.str("country")
    else -> row.str("title").ifBlank { row.str("sku") }.ifBlank { row.obj("app").str("name") }
}.ifBlank { tr("Other", "Sonstige") }

internal fun subscriptionCount(data: JSONObject, event: String): Double {
    val events = data.obj("events")
    val total = events.obj("totals").optDouble(event)
    if (total.isFinite()) return total
    val series = events.list("series")
    return if (series.isEmpty()) Double.NaN else series.sumOf { it.obj("counts").optDouble(event, 0.0) }
}

internal fun active(data: JSONObject, days: Int) =
    data.obj("activeInstallations").optDouble("d$days", data.obj("current").optDouble("activeInstallations"))

// Missing installation data (e.g. data retention) must not silently lower a combined total.
internal fun List<JSONObject>.sumMetric(field: String, days: Int, previous: Boolean = false): Double =
    if (isEmpty()) Double.NaN else sumOf {
        when {
            previous -> it.obj("previous").optDouble(field)
            field == "activeInstallations" -> active(it, days)
            else -> it.obj("current").optDouble(field)
        }
    }

internal fun canAcknowledge(a: Account, sales: Boolean) =
    a.user.str("role") in setOf("admin", "editor") &&
        (if (sales) a.can("sales:write") else a.can("intelligence:write") && a.has("anomaly-acknowledge"))

internal fun showAnomaly(row: JSONObject, sales: Boolean, financial: Boolean, app: String): Boolean {
    if (app.isNotEmpty() && app != row.str("appId")) return false
    // The sales endpoint returns acknowledged notices even with state=open.
    if (row.str("state") !in setOf("", "open")) return false
    return !sales || financial || (!row.optBoolean("financial") &&
        row.str("metric") !in setOf("proceeds", "revenue", "customer_billing", "earnings"))
}

internal data class NoticeTrend(val count: Int, val previous: Int, val points: List<Pair<String, Double>>)

// The server lists outstanding notices (not a historical incident register). Count detections
// among these rows, not resolved notices, and anchor a cached chart to its fetch day.
internal fun noticeTrend(rows: List<JSONObject>, sales: Boolean, days: Int, at: Long): NoticeTrend? {
    val end = Instant.ofEpochMilli(at).atZone(ZoneOffset.UTC).toLocalDate()
    val start = end.minusDays(days - 1L)
    val previous = start.minusDays(days.toLong())
    val dates = rows.mapNotNull { item ->
        val text = item.str(if (sales) "detectedAt" else "createdAt")
        runCatching { Instant.parse(text).atZone(ZoneOffset.UTC).toLocalDate() }.getOrNull()
    }
    if (dates.isEmpty()) return null
    val counts = dates.groupingBy { it }.eachCount()
    val points = (0 until days).map { offset ->
        val date = start.plusDays(offset.toLong())
        day(date.toString()) to (counts[date] ?: 0).toDouble()
    }
    return NoticeTrend(points.sumOf { it.second }.toInt(), dates.count { it >= previous && it < start }, points)
}

// Sales insights contain structured measures, not a localised summary. Only render the kind and relative change.
internal fun salesDescription(row: JSONObject): String {
    val version = row.str("releaseVersion")
    val kind = when (row.str("kind")) {
        "sales_drop" -> tr("Sales fell", "Verkäufe gesunken")
        "sales_surge" -> tr("Sales rose", "Verkäufe gestiegen")
        "downloads_drop" -> if (row.str("metric") == "installs") tr("Installs fell", "Installationen gesunken")
            else tr("Downloads fell", "Downloads gesunken")
        "downloads_surge" -> if (row.str("metric") == "installs") tr("Installs rose", "Installationen gestiegen")
            else tr("Downloads rose", "Downloads gestiegen")
        "conversion_decline" -> tr("Download conversion fell", "Download-Rate gesunken")
        "rating_drop_after_release" -> tr("Lower ratings after $version", "Schlechtere Bewertungen seit $version")
        "revenue_up_negative_reviews_up" -> tr("Both proceeds and negative reviews rose", "Erlös und negative Reviews gestiegen")
        "negative_reviews_sales_down" -> tr("More negative reviews and fewer sales", "Mehr negative Reviews und weniger Verkäufe")
        "release_effect" -> tr("Download change around $version", "Veränderte Downloads um Version $version")
        "sync_failure" -> tr("Sales import interrupted", "Verkaufsimport unterbrochen")
        else -> tr("Sales anomaly", "Auffälligkeit bei Verkäufen")
    }
    return kind + delta(row.optDouble("changePct"))
}
