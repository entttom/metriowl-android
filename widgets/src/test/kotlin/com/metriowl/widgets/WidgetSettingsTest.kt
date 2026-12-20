package com.metriowl.widgets

import com.metriowl.core.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

/** Spec app-widgets: "Einstellungen je Widget" and the settings of the four widgets. */
class WidgetSettingsTest {
    private val caps = setOf("home-summary", "refresh-signals", "support-read-state")
    private val rights = setOf("reviews:read", "reviews:write", "reviews:publish", "sales:read", "sales:financial", "support:read")
    private fun user(permissions: Set<String> = rights, role: String = "admin") =
        Account("https://team.example", json("capabilities" to JSONArray(caps)),
            json("id" to "phone", "user" to json("id" to "person", "role" to role)), permissions)

    private fun snapshot(vararg entries: Pair<String, Any?>) = Snapshot(json("data" to json(*entries)))

    @Test fun unchangedWidgetSendsTodaysExactRequest() {
        for (card in Card.entries) {
            assertEquals("/api/v1/home/summary", WidgetSettings().call(card).path)
            assertEquals("/api/v1/home/summary?app_id=one", WidgetSettings(apps = listOf("one")).call(card).path)
            assertFalse(WidgetSettings().call(card).usesNewParams())
        }
        // The app choice stored by earlier versions is a one-app selection with default settings.
        assertEquals(WidgetSettings(apps = listOf("one")), WidgetSettings.decode("one", ""))
        assertEquals(WidgetSettings(), WidgetSettings.decode("", ""))
    }

    @Test fun severalAppsUseAppIdsAndHaveNoLegacyRequest() {
        val several = WidgetSettings(apps = listOf("one", "two"))
        val call = several.call(Card.Open)
        assertEquals(mapOf("app_ids" to "one,two"), call.args)
        assertEquals("/api/v1/home/summary?app_ids=one%2Ctwo", call.path)
        assertTrue(call.usesNewParams())
        assertNull(several.legacyCall())
        assertEquals("one,two", several.appOption)
        assertEquals("", several.routeScope)
        assertEquals(several, WidgetSettings.decode(several.appOption, several.encode()))
        assertEquals(listOf("a", "b"), WidgetSettings.decode("a,,b,a,bad id,<x>", "").apps)
    }

    @Test fun onlyNonDefaultSettingsOfTheKindAreSent() {
        val downloads = WidgetSettings(metric = "downloads", period = "30d")
        assertEquals(mapOf("app_id" to "", "figure_metric" to "downloads", "figure_period" to "30d"), downloads.args(Card.Sales))
        assertEquals(mapOf("app_id" to "", "figure_metric" to "earnings", "figure_period" to "month"),
            WidgetSettings(period = "month").args(Card.Sales))
        assertEquals(mapOf("app_id" to "", "figure_metric" to "mrr"), WidgetSettings(metric = "mrr").args(Card.Sales))
        // Settings of another kind have no effect and are never sent.
        assertEquals(mapOf("app_id" to ""), downloads.args(Card.Today))
        assertEquals(mapOf("app_id" to "", "rating_days" to "365"), WidgetSettings(ratingDays = 365).args(Card.Rating))
        assertEquals(mapOf("app_id" to ""), WidgetSettings(ratingDays = 365).args(Card.Open))
        assertEquals(mapOf("app_id" to "", "top_scope" to "mine", "top_limit" to "6"),
            WidgetSettings(scope = "mine").args(Card.Today, tall = true))
        assertEquals(mapOf("app_id" to ""), WidgetSettings(scope = "mine").args(Card.Open, tall = true))
        assertTrue(downloads.call(Card.Sales).usesNewParams())
        assertEquals(mapOf("top_scope" to "open"), Call(Op.home_summary_get, args = mapOf("top_scope" to "open", "top_limit" to "6")).withoutLimit().args)
    }

    @Test fun legacyKeepsDisplayChoicesButDropsServerSettings() {
        val chosen = WidgetSettings(apps = listOf("one"), stamp = false, metric = "mrr", period = "7d", ratingDays = 7,
            scope = "open", comparison = false, figures = listOf("reviews_overdue"))
        assertEquals("/api/v1/home/summary?app_id=one", chosen.legacyCall()!!.path)
        val legacy = chosen.legacy()
        assertEquals(WidgetSettings(apps = listOf("one"), stamp = false, comparison = false,
            figures = listOf("reviews_overdue")), legacy)
        assertFalse(legacy.call(Card.Sales).usesNewParams())
    }

    @Test fun storedSettingsRoundTripAndDamagedValuesFallBack() {
        val all = WidgetSettings(listOf("one"), false, "cancellations", "365d", false, false, false, "hide", 90,
            false, false, false, listOf("support_open", "reviews_mine"), listOf("support"), "open", false)
        assertEquals(all, WidgetSettings.decode("one", all.encode()))
        assertEquals(WidgetSettings(), WidgetSettings.decode("", "{not json"))
        val damaged = WidgetSettings.decode("", """{"metric":"profit","period":"2d","ratingDays":12,"amounts":"x",
            "scope":"else","stamp":"no","figures":["approvals","approvals","nope"],"entries":[]}""")
        assertEquals(WidgetSettings(figures = listOf("approvals"), entries = emptyList()), damaged)
    }

    @Test fun widgetAmountChoiceOverridesTheApp() {
        assertTrue(WidgetSettings().revealLocked(true))
        assertFalse(WidgetSettings().revealLocked(false))
        assertTrue(WidgetSettings(amounts = "show").revealLocked(false))
        assertFalse(WidgetSettings(amounts = "hide").revealLocked(true))
    }

    private fun figure(metric: String, money: Boolean, period: String = "30d") = snapshot(
        "appId" to null,
        "sales" to json("amountsWithheld" to false, "goal" to json("share" to .4), "lastDay" to "2026-11-03",
            "earnings" to json("value" to 1.0, "currency" to "EUR", "change" to 0.0, "trend" to JSONArray()),
            "units" to json("unitsSold" to json("value" to 1))),
        "figure" to json("metric" to metric, "requestedMetric" to metric, "money" to money,
            "currency" to if (money) "EUR" else null, "period" to period, "from" to "2026-10-05", "to" to "2026-11-03",
            "value" to if (money) 99.5 else 960, "previous" to 800, "change" to .2,
            "trend" to JSONArray((1..30).map { json("date" to "d$it", "value" to it) }))
    )

    @Test fun downloadsOfThirtyDaysShowValueChangeAndTrend() {
        val settings = WidgetSettings(metric = "downloads", period = "30d")
        val sale = summary(Card.Sales, user(), settings, figure("downloads", false), true, true, false)!!.sale!!
        assertEquals("960", sale.label)
        assertEquals("Downloads", sale.name)
        assertEquals(periodLabel("30d"), sale.date)
        assertEquals("+20%", sale.change)
        assertEquals((1..30).map(Int::toDouble), sale.trend)
        assertNull(sale.goal)
    }

    @Test fun moneyFigureFollowsAccessLockAndGoal() {
        val earnings = WidgetSettings(period = "month")
        val visible = summary(Card.Sales, user(), earnings, figure("earnings", true, "month"), true, true, false)!!.sale!!
        assertTrue(visible.label.contains("EUR"))
        assertTrue(visible.goal!!.contains("40%"))
        // Locked device without a widget or app permission: no amount, no comparison, no trend.
        val locked = summary(Card.Sales, user(), earnings, figure("earnings", true, "month"), true, false, false)!!.sale!!
        assertEquals("•••", locked.label)
        assertEquals("", locked.change)
        assertTrue(locked.trend.isEmpty())
        assertNull(locked.goal)
        val shown = summary(Card.Sales, user(), earnings.copy(amounts = "show"), figure("earnings", true, "month"), true, false,
            earnings.copy(amounts = "show").revealLocked(false))!!.sale!!
        assertEquals(visible, shown)
        // Without financial access even an amount the server sent stays hidden.
        val noFinance = summary(Card.Sales, user(rights - "sales:financial"), earnings, figure("earnings", true), true, true, true)!!.sale!!
        assertEquals("•••", noFinance.label)
        // The server answers MRR without financial access with units sold; the label follows what it computed.
        val units = summary(Card.Sales, user(rights - "sales:financial"), WidgetSettings(metric = "mrr"),
            figure("units_sold", false, "last_day"), true, true, false)!!.sale!!
        assertEquals("960", units.label)
        assertEquals(metricLabel("units_sold"), units.name)
        assertFalse(units.label.contains("EUR"))
    }

    @Test fun answerMustBeForTheWidgetsApps() {
        val several = WidgetSettings(apps = listOf("one", "two"))
        val forBoth = snapshot("appId" to null, "appIds" to JSONArray(listOf("two", "one")), "rating" to json("average" to 4.0))
        assertNotNull(summary(Card.Rating, user(), several, forBoth, true, true, false))
        assertNull(summary(Card.Rating, user(), WidgetSettings(), forBoth, true, true, false))
        assertNull(summary(Card.Rating, user(), WidgetSettings(apps = listOf("one", "three")), forBoth, true, true, false))
        val single = snapshot("appId" to "one", "rating" to json("average" to 4.0))
        assertNull(summary(Card.Rating, user(), several, single, true, true, false))
        assertNotNull(summary(Card.Rating, user(), WidgetSettings(apps = listOf("one")), single, true, true, false))
    }

    private fun queue(app: String? = null) = snapshot(
        "appId" to app,
        "reviews" to json("open" to 4, "mine" to 0, "overdue" to 2, "dueToday" to 1, "topScope" to "open",
            "top" to JSONArray((1..6).map { json("kind" to "review", "id" to "r$it", "appId" to "one", "rating" to 2) })),
        "approvals" to json("pending" to 5, "top" to JSONArray().put(
            json("kind" to "approval", "id" to "draft", "reviewId" to "r9", "appId" to "one"))),
        "support" to json("open" to 3, "unread" to 0, "top" to JSONArray((1..4).map {
            json("kind" to "support", "id" to "chat$it", "appId" to "two") })),
        "rating" to json("days" to 365, "average" to 4.2, "change" to .1, "count" to 120, "responseRate" to .755,
            "trend" to JSONArray((1..14).map { json("date" to "d$it", "average" to if (it == 3) null else 4.0) }))
    )

    @Test fun openShowsExactlyTheChosenFiguresInOrder() {
        val only = WidgetSettings(figures = listOf("reviews_due_today", "reviews_overdue"))
        val data = summary(Card.Open, user(), only, queue(), true, true, false)!!
        assertEquals(listOf("reviews_due_today" to 1, "reviews_overdue" to 2), data.counts.map { it.key to it.value })
        val defaults = summary(Card.Open, user(), WidgetSettings(), queue(), true, true, false)!!
        assertEquals(listOf("Reviews" to 4, tr("Approvals", "Freigaben") to 5, "Support" to 0),
            defaults.counts.map { it.label to it.value })
        // Approvals only for people who may approve, support only with support access; no error, just skipped.
        val editor = summary(Card.Open, user(rights - "support:read", "editor"),
            WidgetSettings(figures = figureKeys), queue(), true, true, false)!!
        assertEquals(listOf("reviews_open", "reviews_mine", "reviews_overdue", "reviews_due_today"), editor.counts.map { it.key })
        assertEquals(figureKeys - "approvals" - "support_unread" - "support_open", availableFigures(user(rights - "support:read", "editor")))
        // Nothing waiting: all chosen figures are zero, which the widget shows as done.
        val nothing = summary(Card.Open, user(), WidgetSettings(figures = listOf("reviews_mine", "support_unread")), queue(), true, true, false)!!
        assertTrue(nothing.counts.all { it.value == 0 })
    }

    @Test fun todayEntriesScopeAndClaim() {
        val supportOnly = summary(Card.Today, user(), WidgetSettings(entries = listOf("support")), queue(), true, true, false, limit = 6)!!
        assertEquals((1..4).map { "chat/chat$it" }, supportOnly.tasks.map { it.route })
        assertNull(supportOnly.claim)
        val all = summary(Card.Today, user(), WidgetSettings(), queue(), true, true, false, limit = 6)!!
        assertEquals(listOf("review/r1", "review/r9/draft", "chat/chat1", "review/r2", "chat/chat2", "review/r3"),
            all.tasks.map { it.route })
        assertEquals("r1", all.claim)
        assertNull(summary(Card.Today, user(), WidgetSettings(claim = false), queue(), true, true, false)!!.claim)
        // "Offen" offers claim regardless of the "Heute" setting.
        assertEquals("r1", summary(Card.Open, user(), WidgetSettings(claim = false), queue(), true, true, false)!!.claim)
        // Only the entries of the widget's apps.
        val one = queue("one")
        assertTrue(summary(Card.Today, user(), WidgetSettings(apps = listOf("one")), one, true, true, false, limit = 6)!!
            .tasks.none { it.route.startsWith("chat/") })
        assertEquals(3, summary(Card.Today, user(), WidgetSettings(), queue(), true, true, false)!!.tasks.size)
    }

    @Test fun ratingDetailsFollowThePeriod() {
        val rating = summary(Card.Rating, user(), WidgetSettings(ratingDays = 365), queue(), true, true, false)!!.rating!!
        assertEquals(365, rating.days)
        assertEquals(120, rating.count)
        assertEquals("76%", rating.responseRate)
        assertEquals(14, rating.history.size)
        assertNull(rating.history[2])
        val old = summary(Card.Rating, user(), WidgetSettings(), snapshot("appId" to null, "rating" to json("average" to 4.0)),
            true, true, false)!!.rating!!
        assertEquals(30, old.days)
        assertNull(old.count)
        assertNull(old.responseRate)
    }

    @Test fun sizesDecideFiguresAndEntries() {
        assertEquals(Fit.Small, fit(150f, 150f))
        assertEquals(Fit.Medium, fit(300f, 150f))
        assertEquals(Fit.Large, fit(300f, 300f))
        assertEquals(listOf(3, 4, Int.MAX_VALUE), Fit.entries.map(::figureLimit))
        assertEquals(1, entryLimit(Card.Today, Fit.Medium, 150f))
        assertEquals(3, entryLimit(Card.Today, Fit.Large, 300f))
        assertEquals(6, entryLimit(Card.Today, Fit.Large, 600f))
        assertEquals(0, entryLimit(Card.Open, Fit.Medium, 150f))
        assertEquals(3, entryLimit(Card.Open, Fit.Large, 600f))
        assertEquals(0, entryLimit(Card.Sales, Fit.Large, 600f))
    }

    @Test fun settingsPageKnowsEveryWidget() {
        assertEquals(Card.Sales, cardFor(SalesReceiver::class.java.name))
        assertEquals(Card.Rating, cardFor(RatingReceiver::class.java.name))
        assertEquals(Card.Open, cardFor(OpenReceiver::class.java.name))
        assertEquals(Card.Today, cardFor(TodayReceiver::class.java.name))
        assertNull(cardFor("com.example.Other"))
    }
}
