package com.metriowl.metrics

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.ui.Modifier
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import com.metriowl.core.*
import com.metriowl.designsystem.*
import org.json.JSONObject

@Composable internal fun Sales(period: Period) {
    val a = Session.current
    val overview = fetch(Call(Op.sales_overview_get, args = period.sales))
    Heading(tr("Sales", "Verkäufe"))
    ReportStatus(overview)
    if (overview.value == null) return
    val data = overview.data
    if (!hasSource(data)) {
        Empty(tr("No sales source is connected. Connect a store on the web.", "Keine Verkaufsquelle verbunden. Verbinde einen Store im Web."))
        if (a.admin) Panel { WebLink("stores", tr("Connect a store on the web", "Store im Web verbinden")) }
        return
    }

    val financial = a.finance && data.optBoolean("financial")
    val currency = fetch(if (financial) Call(Op.dashboards_currency_get) else null)
    val code = salesCurrency(a, data, currency.data.str("currency"))
    Panel {
        val available = data.obj("availability")
        val through = day(available.str("dataThrough"))
        DayOf(data, period)
        if (through.isNotBlank()) Text(tr("Data through $through", "Daten bis $through"))
        val note = available.obj("note").str(language)
        val warning = when (available.str("status")) {
            "partial" -> tr("Some reports are missing.", "Einige Berichte fehlen.")
            "stale" -> tr("Reports are delayed.", "Berichte sind verspätet.")
            "empty" -> tr("No sales in this period.", "Keine Verkäufe in diesem Zeitraum.")
            else -> ""
        }
        if (warning.isNotBlank()) Pill(warning, Tone.Warning)
        Sub(note)
        if (!financial) {
            Sub(tr("No financial access. Only quantities and subscriptions are shown.",
                "Ohne Finanzzugriff siehst du nur Stückzahlen und Abos."))
        } else if (currency.error != null || currency.busy) Status(currency)
        val measures = linkedMapOf("unitsSold" to tr("Units sold", "Verkaufte Einheiten"),
            "downloads" to "Downloads", "installs" to tr("Installs", "Installationen"))
        if (code != null) {
            measures["revenue"] = tr("Revenue", "Umsatz")
            measures["proceeds"] = tr("Proceeds", "Erlös")
        }
        val current = data.obj("kpis").obj("current")
        val changes = data.obj("kpis").obj("delta")
        for ((key, title) in measures) {
            val value = dayMetric(current, key, code, period)
            if (!value.isFinite()) continue
            val money = key == "revenue" || key == "proceeds"
            val change = if (money && code != null) changes.obj(key).obj(code) else changes.obj(key)
            Fact(title, quantity(value, if (money) code else null), changed(change.optDouble("pct")))
        }
        if (code != null && listOf("revenue", "proceeds").none { dayMetric(current, it, code, period).isFinite() }) {
            Sub(tr("No reported amounts in $code. Currencies aren't combined.", "Keine gemeldeten Beträge in $code. Währungen werden nicht addiert."))
        }
        // Never convert or combine currencies here. Show raw amounts in the selected web currency.
        val charts = measures.mapValues { (key, _) -> salesPoints(data, key, code) }
            .filterValues { it.isNotEmpty() }
        if (charts.isNotEmpty()) {
            var selected by rememberSaveable { mutableStateOf("") }
            val key = selected.takeIf { it in charts } ?: if ("proceeds" in charts) "proceeds" else charts.keys.first()
            Choice(tr("Daily trend", "Tagesverlauf"), key, measures.filterKeys { it in charts }.mapValues { (field, title) ->
                if (field == "revenue" || field == "proceeds") "$title · $code" else title
            }) { selected = it }
            Trend(charts.getValue(key))
        }
    }

    if (code != null && a.has("sales-goal-read")) Goal(period, code)
    Subscriptions(period)
    var detail by rememberSaveable { mutableStateOf("") }
    Choice(tr("Breakdown", "Aufschlüsselung"), detail, mapOf("" to tr("None", "Keine"), "apps" to "Apps",
        "countries" to tr("Countries", "Länder"), "products" to tr("Products", "Produkte"))) { detail = it }
    val op = when (detail) {
        "apps" -> Op.sales_apps_list
        "countries" -> Op.sales_countries_list
        "products" -> Op.sales_products_list
        else -> null
    }
    if (op != null) Paged(Call(op, args = period.sales)) { result ->
        if (result.rows.isEmpty()) Sub(tr("No entries in this period.", "Keine Einträge in diesem Zeitraum."))
        for (row in result.rows) Panel {
            Heading(saleTitle(row, op))
            val values = row.optJSONObject("kpis") ?: row
            Fact(tr("Units sold", "Verkaufte Einheiten"), figure(values.optDouble("unitsSold")))
            for (field in listOf("downloads", "installs")) {
                val count = values.optDouble(field)
                if (count.isFinite()) Fact(if (field == "downloads") "Downloads" else tr("Installs", "Installationen"), figure(count))
            }
            if (code != null) {
                val revenue = metric(values, "revenue", code)
                val proceeds = metric(values, "proceeds", code)
                Fact(tr("Revenue", "Umsatz"), quantity(revenue, code))
                Fact(tr("Proceeds", "Erlös"), quantity(proceeds, code))
            }
        }
    }
}

/** The date of "Last day" as this answer names it. */
@Composable internal fun DayOf(data: JSONObject, period: Period, field: String = "day") {
    val date = reportDay(data, period, field)
    if (date.isNotEmpty()) Sub(tr("Figures of $date", "Zahlen vom $date"))
}

private fun quantity(value: Double, currency: String?) = when {
    !value.isFinite() -> "–"
    currency == null -> figure(value)
    else -> "${figure(value, 2)} $currency"
}

@Composable private fun Goal(period: Period, currency: String) {
    val result = fetch(Call(Op.sales_goal_progress_get, args = mapOf("app_id" to period.app)))
    if (result.error != null || result.busy) Status(result)
    val goal = result.data
    if (goal.optBoolean("amountsWithheld", true) || goal.str("currency") != currency) return
    val progress = goal.optJSONObject("progress") ?: return
    Panel {
        Heading(tr("Monthly goal", "Monatsziel") + " · " + goal.str("month"))
        val ratio = progress.optDouble("share")
        Fact(tr("Achieved", "Erreicht"), quantity(progress.optDouble("achieved"), currency), if (ratio.isFinite()) share(ratio) else "")
        if (ratio.isFinite()) LinearProgressIndicator({ ratio.coerceIn(0.0, 1.0).toFloat() }, Modifier.fillMaxWidth())
        Fact(tr("Goal", "Ziel"), quantity(progress.optDouble("goal"), currency))
        val forecast = progress.optDouble("forecast")
        if (forecast.isFinite()) Fact(tr("Forecast", "Prognose"), quantity(forecast, currency))
    }
}

@Composable private fun Subscriptions(period: Period) {
    val result = fetch(Call(Op.sales_subscriptions_get, args = period.sales))
    Heading(tr("Subscriptions", "Abos"))
    ReportStatus(result)
    if (result.value == null) return
    val data = result.data
    val states = data.obj("states")
    val points = states.list("series").mapNotNull { row ->
        val date = row.str("date")
        val count = row.optDouble("subscribers")
        if (date.isNotEmpty() && count.isFinite()) day(date) to count else null
    }
    val count = states.optDouble("subscribers", points.lastOrNull()?.second ?: Double.NaN)
    val subscribed = subscriptionCount(data, "Subscribe")
    val cancelled = subscriptionCount(data, "Cancel")
    if (!count.isFinite() && !subscribed.isFinite() && !cancelled.isFinite()) {
        Sub(tr("No subscription reports for this period.", "Keine Abo-Berichte für diesen Zeitraum."))
        return
    }
    Panel {
        Fact(tr("Subscribers", "Abonnenten"), figure(count), day(states.str("asOf")))
        Fact(tr("New", "Neu"), figure(subscribed))
        Fact(tr("Cancelled", "Gekündigt"), figure(cancelled))
        if (period.days > 1) Trend(points)
    }
}
