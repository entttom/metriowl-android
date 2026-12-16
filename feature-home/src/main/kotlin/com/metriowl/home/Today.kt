package com.metriowl.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.metriowl.core.*
import com.metriowl.designsystem.*
import org.json.JSONObject
import java.text.DateFormat
import java.text.NumberFormat
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Date

internal data class TaskGroup(
    val title: String, val count: Int, val route: String,
    val items: List<JSONObject>, val detail: (JSONObject) -> String
)

internal fun tasks(a: Account, data: JSONObject, app: String): List<TaskGroup> = buildList {
    fun group(key: String, title: String, field: String, path: String, detail: (JSONObject) -> String) {
        val block = data.obj(key)
        val count = block.optInt(field)
        if (count > 0) add(TaskGroup(title, count, path, block.list("top"), detail))
    }
    if (a.can("reviews:read")) {
        val mine = data.obj("reviews").str("topScope") == "mine"
        val scope = if (mine) "mine" else "open"
        val title = if (mine) tr("My reviews", "Meine Rezensionen") else tr("Open reviews", "Offene Rezensionen")
        group("reviews", title, scope, "reviews/$app/$scope") { "review/${it.str("id")}" }
    }
    if (a.admin && a.can("reviews:publish")) {
        group("approvals", tr("Approvals", "Freigaben"), "pending", "approvals/$app") {
            "review/${it.str("reviewId")}/${it.str("id")}"
        }
    }
    if (a.support) {
        group("support", tr("Unread support", "Ungelesene Anfragen"), "unread", "support/$app/unread") { "chat/${it.str("id")}" }
    }
}

internal data class TodayFigures(
    val rating: JSONObject?, val goal: Double?, val earnings: JSONObject?, val lastDay: String
)

internal fun todayFigures(a: Account, data: JSONObject): TodayFigures {
    val rating = data.optJSONObject("rating")?.takeIf { a.can("reviews:read") }
    val sales = data.obj("sales")
    val amounts = a.can("sales:read") && a.finance && !sales.optBoolean("amountsWithheld", true)
    val goal = sales.obj("goal").optDouble("share").takeIf { amounts && it.isFinite() }
    val earned = sales.optJSONObject("earnings")?.takeIf { amounts && it.optDouble("value").isFinite() }
    return TodayFigures(rating, goal, earned, sales.str("lastDay"))
}

internal fun day(value: String) = runCatching {
    LocalDate.parse(value).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
}.getOrDefault(value)

private fun timestamp(value: String) = runCatching {
    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date.from(Instant.parse(value)))
}.getOrDefault("")

private fun figure(number: Double, digits: Int = 2): String =
    if (!number.isFinite()) "–" else NumberFormat.getNumberInstance().apply {
        minimumFractionDigits = digits
        maximumFractionDigits = digits
    }.format(number)

private fun sign(change: Double) = if (change > 0) "+" else ""

private fun percentage(value: Double) = if (value.isFinite()) NumberFormat.getPercentInstance().format(value) else "–"

@Composable fun Today(initial: String = "") {
    val a = Session.current
    val api = Api.current
    val go = Navigate.current
    val option = "home:${a.key}"
    // A search result selects its app immediately. Never issue an interim all-apps request while reading a preference.
    var selected by rememberSaveable(option, initial) { mutableStateOf<String?>(initial.ifBlank { null }) }
    LaunchedEffect(option, selected) {
        val id = selected
        if (id == null) selected = api.store.option(option)
        else api.store.setOption(option, id)
    }
    val apps = appChoices()
    val app = selected.orEmpty()
    val result = fetch(if (selected != null && a.has("home-summary")) Call(Op.home_summary_get, args = mapOf("app_id" to app)) else null)
    LaunchedEffect(app, result.error?.status) {
        if (app.isNotEmpty() && result.error?.status in listOf(403, 404)) selected = ""
    }
    Page(tr("Today", "Heute")) {
        Heading(a.name)
        if (a.demo) Sub(tr("The demo doesn't send notifications.", "Die Demo sendet keine Mitteilungen."))
        if (selected == null) return@Page
        Choice("App", app, apps) { selected = it }
        if (!a.has("home-summary")) {
            Empty(tr("Update your server for the daily overview.", "Für die Tagesübersicht bitte den Server aktualisieren."))
            return@Page
        }
        Status(result)
        if (result.value == null) {
            if (result.error?.offline == true) {
                Empty(tr("Connect to load your first overview.", "Für die erste Übersicht brauchst du eine Verbindung."))
            }
            return@Page
        }
        val groups = tasks(a, result.data, app)
        if (groups.isEmpty()) Empty(tr("You're all caught up.", "Alles erledigt."))
        for (group in groups) {
            Panel {
                TextButton({ go(group.route) }) { Text("${group.title} · ${group.count}  ›") }
                for (item in group.items) {
                    Column(Modifier.fillMaxWidth().clickable { go(group.detail(item)) }.padding(vertical = 8.dp)) {
                        Heading(item.str("appName"))
                        val stars = item.optInt("rating").takeIf { it in 1..5 }?.let { "$it ★ · " }.orEmpty()
                        Sub(stars + timestamp(item.str("at")))
                        Text(item.str("preview"))
                    }
                }
            }
        }
        val figures = todayFigures(a, result.data)
        if (figures.rating != null || figures.earnings != null || figures.goal != null) {
            SummaryRings(figures, app)
        }
    }
}

@Composable private fun SummaryRings(figures: TodayFigures, app: String) {
    val go = Navigate.current
    val animated = FirstLaunch.current
    val rating = figures.rating
    val goal = figures.goal
    Panel {
        Actions {
            if (rating != null) {
                val average = rating.optDouble("average")
                Ring(tr("Rating", "Bewertung"), figure(average), average / 5, animated, slot = 0) {
                    go("numbers/$app/rating")
                }
            }
            if (goal != null) {
                Ring(tr("Goal", "Ziel"), percentage(goal), goal, animated, slot = 1) { go("numbers/$app/sales") }
            } else if (rating != null) {
                val response = rating.optDouble("responseRate")
                Ring(tr("Response rate", "Antwortquote"), percentage(response), response, animated, slot = 1) {
                    go("numbers/$app/rating")
                }
            }
        }
        if (rating != null) {
            val delta = rating.optDouble("change")
            val change = if (delta.isFinite()) " · ${sign(delta)}${figure(delta)} ★" else ""
            Sub(tr("Rating · 30 days", "Bewertung · 30 Tage") + change)
            Trend(rating.list("trend").map { day(it.str("date")) to it.optDouble("average") })
        }
        figures.earnings?.let { money ->
            val change = money.optDouble("change")
            val delta = if (change.isFinite()) " · ${sign(change)}${percentage(change)}" else ""
            TextButton({ go("numbers/$app/sales") }) {
                Text("${figure(money.optDouble("value"))} ${money.str("currency")}$delta  ›")
            }
            Sub(tr("Earnings", "Erlös") + " · " + day(figures.lastDay))
            if (change.isFinite()) Sub(tr("Compared with one week earlier", "Verglichen mit dem gleichen Tag der Vorwoche"))
        }
    }
}
