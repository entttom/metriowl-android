package com.metriowl.metrics

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalUriHandler
import com.metriowl.core.*
import com.metriowl.designsystem.*
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable fun Numbers(initial: String, section: String) {
    val a = Session.current
    var app by rememberSaveable(initial) { mutableStateOf(initial) }
    var chosen by rememberSaveable { mutableIntStateOf(30) }
    val offered = periods(a)
    val days = if (chosen in offered) chosen else offered.first()
    val catalog = appCatalog()
    val choices = mapOf("" to tr("All apps", "Alle Apps")) +
        catalog.rows.filter { it.str("id").isNotBlank() }.associate { it.str("id") to it.str("name") }
    val lost = catalog.writable && !catalog.busy && app !in choices
    LaunchedEffect(lost, app) { if (lost) app = "" }
    val period = Period(app, days)
    val online = Online.current
    Page(tr("Numbers", "Zahlen")) {
        Actions {
            Choice("App", app, choices) { app = it }
            Choice(tr("Period", "Zeitraum"), days.toString(), offered.associate { it.toString() to periodName(it) }) {
                chosen = it.toInt()
            }
        }
        if (!online) {
            Sub(tr("Offline · only cached reports are available.", "Offline · nur gespeicherte Berichte sind verfügbar."))
        } else if (catalog.error != null || catalog.busy) Status(catalog)
        if (lost) return@Page
        Sub(if (days == 1) tr("The last day the stores have delivered, compared with the day before.",
                "Der letzte Tag, für den die Stores geliefert haben, verglichen mit dem Tag davor.")
            else tr("Changes compare with the previous $days days.", "Vergleich mit den $days Tagen davor."))
        // In-flight requests, selected chart points and pagination are all scoped to this selection.
        key(a, period) {
            val sales = a.can("sales:read")
            val analytics = a.can("analytics:read")
            val usage = a.can("usage:read") && a.has("usage-read")
            if (section == "rating" && analytics) Ratings(period, choices)
            if (sales) Sales(period)
            if (section != "rating" && analytics) Ratings(period, choices)
            if (usage) Usage(period, choices) { app = it }
            if (a.can("incidents:read") || sales) Anomalies(period, choices)
            if (sales || analytics || usage) {
                Heading(tr("On the web", "Im Web"))
                Panel { if (sales) {
                    if (a.admin) {
                        WebLink("settings/sales/goals", tr("Edit goals", "Ziele ändern"))
                        WebLink("settings/sales/alerts", tr("Alert rules", "Warnregeln"))
                        WebLink("stores", tr("Sales sources", "Verkaufsquellen"))
                    }
                    WebLink("sales", tr("Currency and dashboards", "Währung und Dashboards"))
                }
                if (analytics) WebLink("analytics", tr("Analytics", "Analyse"))
                if (usage) WebLink("usage", tr("Usage", "Nutzung")) }
            }
        }
    }
}

@Composable internal fun WebLink(path: String, label: String) {
    val browser = LocalUriHandler.current
    val site = Session.current.site
    val scope = rememberCoroutineScope()
    val bar = Bar.current
    LinkRow(label, external = true) {
        try {
            browser.openUri("$site/$path")
        } catch (_: IllegalArgumentException) {
            scope.launch { bar.showSnackbar(tr("No browser available.", "Kein Browser verfügbar.")) }
        }
    }
}

@Composable internal fun ReportStatus(report: Fetch) {
    if (Online.current || report.error?.offline != true) Status(report)
    else report.value?.let { Sub(stamp(it.at)) }
    if (report.error?.offline == true && report.value == null && !report.busy) {
        Sub(tr("Connect to load this selection for the first time.", "Für diese Auswahl sind noch keine Daten offline verfügbar."))
    }
}

// One endpoint per app. Show the real coverage rather than calling a sample the workspace total.
// Load another batch only when asked to avoid a start-up burst on large accounts.
@Composable internal fun ReportsByApp(
    period: Period, apps: Map<String, String>, call: (String) -> Call,
    content: @Composable (Map<String, JSONObject>) -> Unit
) {
    var limit by rememberSaveable { mutableIntStateOf(BATCH_SIZE) }
    val ids = period.appIds(apps.keys, limit)
    if (ids.isEmpty()) return
    val reports = ids.associateWith { id -> key(id) { fetch(call(id)) } }
    val loaded = reports.filterValues { it.value != null }.mapValues { it.value.data }
    val total = if (period.app.isEmpty()) apps.keys.count { it.isNotBlank() } else 1
    val state = Fetch(
        value = reports.values.mapNotNull { it.value }.minByOrNull { it.at },
        error = reports.values.firstNotNullOfOrNull { it.error },
        busy = reports.values.any { it.busy }
    )
    if (period.app.isEmpty() && loaded.size != total) {
        Sub(tr("Coverage: ${loaded.size} of $total apps", "Umfang: ${loaded.size} von $total Apps"))
    }
    ReportStatus(state)
    if (loaded.isNotEmpty()) content(loaded)
    if (ids.size < total) {
        TextButton({ limit += BATCH_SIZE }) { Text(tr("Include more apps", "Weitere Apps einbeziehen")) }
    }
}

internal data class ReportRows(val rows: List<JSONObject>, val at: Long, val writable: Boolean)

@Composable internal fun Paged(call: Call, render: @Composable (ReportRows) -> Unit) {
    val cursors = remember(call, Refresh.current, Online.current) { mutableStateListOf("") }
    val pages = cursors.map { cursor ->
        key(cursor) { fetch(call.copy(args = call.args + mapOf("cursor" to cursor, "limit" to "25"))) }
    }
    val page = pages.last()
    val failed = pages.firstOrNull { it.error != null && it.error?.offline != true }
    if (failed != null) {
        Status(failed)
        return
    }
    ReportStatus(page)
    val first = pages.first().value
    if (first != null) {
        render(ReportRows(pages.flatMap { it.rows }, first.at, pages.all { it.writable && !it.busy }))
    }
    val next = page.value?.cursor.orEmpty()
    if (next.isNotBlank() && next !in cursors && !page.busy) {
        TextButton({ if (next !in cursors) cursors.add(next) }) { Text(tr("Load more", "Mehr laden")) }
    }
}

@Composable private fun Anomalies(period: Period, apps: Map<String, String>) {
    val a = Session.current
    val go = Navigate.current
    val api = Api.current
    val run = action()
    Heading(tr("Open anomalies", "Offene Auffälligkeiten"))
    Sub(tr("All unresolved notices, regardless of report dates.", "Alle offenen Hinweise, unabhängig vom Berichtszeitraum."))
    for (sales in listOf(false, true)) {
        if (!a.can(if (sales) "sales:read" else "incidents:read")) continue
        key(sales) {
            val op = if (sales) Op.sales_insight_acknowledge else Op.intelligence_anomaly_acknowledge
            val label = if (sales) tr("Sales", "Verkäufe") else tr("Reviews", "Reviews")
            Heading(label)
            Paged(period.anomalies(sales)) { result ->
                val rows = result.rows.filter { showAnomaly(it, sales, a.finance, period.app) }.distinctBy { it.str("id") }
                if (rows.isEmpty()) Sub(tr("No open notices loaded.", "Keine offenen Hinweise geladen."))
                val trend = noticeTrend(rows, sales, period.trendDays, result.at)
                if (trend != null) Panel {
                    Text(tr("Detected in ${period.trendDays} days: ${trend.count} · previous: ${trend.previous}",
                        "Erkannt in ${period.trendDays} Tagen: ${trend.count} · zuvor: ${trend.previous}"))
                    Sub(tr("Loaded open notices by detection date (UTC)", "Geladene offene Hinweise nach Erkennungsdatum (UTC)"))
                    Trend(trend.points)
                }
                for (row in rows) Panel {
                    val id = row.str("appId")
                    Heading(row.str("appName").ifBlank { if (id.isEmpty()) a.name else apps[id] ?: label })
                    Text(if (sales) salesDescription(row) else row.str("summary").ifBlank { tr("Review anomaly", "Auffälligkeit bei Reviews") })
                    Sub(timestamp(row.str(if (sales) "detectedAt" else "createdAt")))
                    if (!sales && a.can("reviews:read")) {
                        TextButton({ go("reviews/$id/all") }) { Text(tr("See reviews", "Reviews anzeigen")) }
                    }
                    if (result.writable && canAcknowledge(a, sales) && row.str("id").isNotBlank()) {
                        TextButton({ run {
                            api.write(a, Call(op, row.str("id")), if (sales) null else json("locale" to language))
                        } }) { Text(tr("Acknowledge", "Zur Kenntnis nehmen")) }
                    }
                }
            }
        }
    }
}
