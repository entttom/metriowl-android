package com.metriowl.metrics

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import com.metriowl.core.*
import com.metriowl.designsystem.*
import org.json.JSONObject
import java.time.LocalDate

@Composable internal fun Ratings(period: Period, apps: Map<String, String>) {
    val a = Session.current
    val go = Navigate.current
    val filter = a.has("insights-app-filter")
    val overview = fetch(period.overview(filter))
    Heading(tr("Ratings", "Bewertungen"))
    ReportStatus(overview)
    if (overview.value != null) Panel {
        val report = ratingsReport(overview.data, period, filter)
        DayOf(overview.data, period)
        if (report.average.isFinite()) {
            Fact(tr("Average", "Durchschnitt"), figure(report.average, 2) + " ★", changed(report.change, asRatio = false))
            Fact(tr("New reviews", "Neue Reviews"), figure(report.count), changed(report.countChange))
            if (report.response.isFinite()) Fact(tr("Response rate", "Antwortquote"), share(report.response))
            if (period.app.isNotEmpty() && !filter) {
                Sub(tr("Update the server for app-specific trends and response rates.",
                    "Für Verläufe und Antwortquoten pro App bitte den Server aktualisieren."))
            }
            Trend(report.points)
        } else {
            Sub(tr("No ratings for this period. Try a longer period.", "Keine Bewertungen. Wähle einen längeren Zeitraum."))
            if (period.days == 1) Trend(report.points)
        }
        if (report.versions.isNotEmpty()) {
            var show by rememberSaveable { mutableStateOf(false) }
            TextButton({ show = !show }) {
                Text(if (show) tr("Hide version comparison", "Versionsvergleich ausblenden")
                    else tr("Compare versions · all time", "Versionen vergleichen · gesamter Zeitraum"))
            }
            if (show) for (row in report.versions) {
                Text(row.str("version") + " · " + figure(row.optDouble("averageRating"), 2) + " ★ · " + figure(row.optDouble("count")))
            }
        }
    }
    if (a.has("rating-distribution")) {
        Heading(tr("Star distribution", "Sternverteilung"))
        ReportsByApp(period, apps, period::distribution) { answers ->
            val counts = starCounts(answers.values.toList())
            val total = counts.values.sum()
            if (total > 0) Panel {
                for (stars in 5 downTo 1) {
                    val count = counts[stars] ?: 0L
                    val portion = count.toDouble() / total
                    val text = "$stars ★ · ${figure(count.toDouble())} · ${share(portion)}"
                    val open = a.can("reviews:read") && count > 0
                    Column(Modifier.fillMaxWidth().then(if (open) Modifier.clickable { go(period.reviewRoute(stars)) } else Modifier)
                        .heightIn(min = 48.dp), verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)) {
                        Text(text)
                        LinearProgressIndicator({ portion.toFloat() }, Modifier.fillMaxWidth().clearAndSetSemantics {},
                            gapSize = 0.dp, drawStopIndicator = {})
                    }
                }
                if (a.can("reviews:read")) {
                    Sub(tr("Tap to see all reviews with that rating.", "Tippen, um alle Reviews mit dieser Bewertung zu sehen."))
                }
            } else Sub(tr("No star ratings reported.", "Keine Sternebewertungen gemeldet."))
        }
    }
}

@Composable internal fun Usage(period: Period, apps: Map<String, String>, select: (String) -> Unit) {
    Heading(tr("Usage", "Nutzung"))
    ReportsByApp(period, apps, { Call(Op.usage_app_overview_get, it, period.usage) }) { answers ->
        val configured = answers.filterValues { it.optBoolean("configured") }
        if (configured.isEmpty()) {
            Sub(if (period.app.isEmpty()) tr("Usage isn't configured for the apps shown.", "Für die gezeigten Apps ist keine Nutzungsanalyse eingerichtet.")
                else tr("Usage isn't configured for this app.", "Für diese App ist keine Nutzungsanalyse eingerichtet."))
            Panel { WebLink("usage/setup", tr("Set up usage on the web", "Nutzung im Web einrichten")) }
        } else {
            val rows = configured.values.toList()
            Panel {
                DayOf(rows.first(), period, "to")
                val active = rows.sumMetric("activeInstallations", period.days)
                val previous = rows.sumMetric("activeInstallations", period.days, previous = true)
                val sessions = rows.sumMetric("sessions", period.days)
                val oldSessions = rows.sumMetric("sessions", period.days, previous = true)
                Fact(tr("Active installations", "Aktive Installationen"), figure(active), changed(ratio(active, previous)))
                Fact(tr("Sessions", "Sitzungen"), figure(sessions), changed(ratio(sessions, oldSessions)))
                if (rows.any { it.optBoolean("partial") }) {
                    Sub(tr("Only part of this period is available.", "Dieser Zeitraum ist nur teilweise verfügbar."))
                }
                // Mobile usage exposes just two full intervals, not a series of daily values.
                val currentEnd = rows.map { it.str("to") }.distinct().singleOrNull()
                val oldEnd = rows.map { it.str("from") }.distinct().singleOrNull()?.let {
                    runCatching { LocalDate.parse(it).minusDays(1).toString() }.getOrNull()
                }
                if (!currentEnd.isNullOrEmpty() && oldEnd != null && sessions.isFinite() && oldSessions.isFinite()) {
                    Sub(tr("Sessions by period ending", "Sitzungen nach Periodenende"))
                    Trend(listOf(day(oldEnd) to oldSessions, day(currentEnd) to sessions))
                }
            }
            if (period.app.isEmpty()) {
                for ((id, overview) in configured) Panel({ select(id) }) {
                    Heading(apps[id] ?: overview.str("appName"))
                    Fact(tr("Active installations", "Aktive Installationen"), figure(active(overview, period.days)))
                    Fact(tr("Sessions", "Sitzungen"), figure(overview.obj("current").optDouble("sessions")))
                }
            } else UsageDetails(period)
        }
    }
}

@Composable private fun UsageDetails(period: Period) {
    val versions = fetch(Call(Op.usage_app_versions_get, period.app, period.usage))
    val errors = fetch(Call(Op.usage_app_errors_list, period.app, period.usage + ("size" to "5")))
    Heading(tr("App versions", "App-Versionen"))
    ReportStatus(versions)
    val versionRows = versions.data.list("versions")
    if (versionRows.isNotEmpty()) Panel {
        for (row in versionRows) {
            val installations = row.optDouble("activeInstallations")
            val units = if (installations.isFinite()) tr("installations", "Installationen") else tr("events", "Ereignisse")
            val value = if (installations.isFinite()) installations else row.optDouble("events")
            val title = row.str("version").ifBlank { tr("Unknown", "Unbekannt") }
            Fact(title, "${figure(value)} $units", share(row.optDouble("share")))
        }
    } else if (versions.value != null) Sub(tr("No versions reported.", "Keine Versionen gemeldet."))

    Heading(tr("Most common errors", "Häufigste Fehler"))
    ReportStatus(errors)
    val errorRows = errors.data.list("errors")
    if (errorRows.isNotEmpty()) Panel {
        for (row in errorRows) {
            val title = row.str("errorType").ifBlank { tr("Unknown error", "Unbekannter Fehler") }
            Fact(title, figure(row.optDouble("count")))
            Sub(row.str("message"))
            Sub(row.strings("versions").joinToString(", "))
        }
    } else if (errors.value != null) Sub(tr("No errors reported.", "Keine Fehler gemeldet."))
}
