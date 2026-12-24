package com.metriowl.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.metriowl.core.*
import com.metriowl.designsystem.OwlTheme
import com.metriowl.widgets.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** The settings page of each widget kind (spec app-widgets, "Einstellungen je Widget" and the four widgets). */
abstract class WidgetSettingsScenario {
    @get:Rule val ui = createComposeRule()

    private val all = setOf("reviews:read", "reviews:write", "reviews:publish", "sales:read", "sales:financial",
        "support:read", "apps:read")
    private fun account(rights: Set<String> = all, role: String = "admin") = Account("https://team.example",
        json("capabilities" to JSONArray(listOf("home-summary", "support-read-state"))),
        json("id" to "phone", "user" to json("id" to "person", "role" to role)), rights)

    private var saved: WidgetSettings? = null

    private fun render(card: Card, account: Account = account(), initial: WidgetSettings = WidgetSettings()) {
        ui.setContent {
            OwlTheme("dark") {
                WidgetSettingsForm(card, initial, account, mapOf("one" to "Alpha", "two" to "Beta")) { saved = it }
            }
        }
    }

    private fun tap(text: String) = ui.onNodeWithText(text).performScrollTo().performClick()
    private fun save() = tap(tr("Save", "Sichern"))

    @Test fun salesDownloadsOfThirtyDaysForTwoApps() {
        render(Card.Sales)
        tap("Alpha")
        tap("Beta")
        ui.onNodeWithText(tr("Figure", "Kennzahl") + ":", substring = true).performScrollTo().performClick()
        ui.onNodeWithText("Downloads").performClick()
        ui.onNodeWithText(tr("Period", "Zeitraum") + ":", substring = true).performScrollTo().performClick()
        ui.onNodeWithText(periodLabel("30d")).performClick()
        tap(tr("Compare with the period before", "Vergleich mit dem Zeitraum davor"))
        tap(amountsLabel("show"))
        save()
        val chosen = saved!!
        assertEquals(mapOf("app_ids" to "one,two", "figure_metric" to "downloads", "figure_period" to "30d"),
            chosen.args(Card.Sales))
        assertFalse(chosen.comparison)
        assertTrue(chosen.trend)
        assertEquals("show", chosen.amounts)
    }

    @Test fun unchangedPageKeepsDefaultsAndHidesStampOnlyWhenAsked() {
        render(Card.Rating, initial = WidgetSettings(apps = listOf("gone")))
        tap(tr("Show time of data", "Stand anzeigen"))
        tap(tr("365 days", "365 Tage"))
        save()
        // An app the person can no longer see is not offered and not kept.
        assertEquals(WidgetSettings(stamp = false, ratingDays = 365), saved)
    }

    @Test fun openFiguresInChosenOrderWithoutApprovalsForEditors() {
        render(Card.Open, account(all - "reviews:publish", "editor"))
        ui.onNodeWithText(figureLabel("approvals")).assertDoesNotExist()
        tap(figureLabel("reviews_open"))
        tap(figureLabel("support_unread"))
        ui.onNodeWithText(tr("Save", "Sichern")).performScrollTo().assertIsNotEnabled()
        tap(figureLabel("reviews_overdue"))
        tap(figureLabel("reviews_due_today"))
        ui.onNodeWithContentDescription(tr("Move up: ", "Nach oben: ") + figureLabel("reviews_due_today"))
            .performScrollTo().performClick()
        save()
        // The approvals stored by default stay for when the person may approve again; the widget skips them.
        assertEquals(listOf("reviews_due_today", "reviews_overdue", "approvals"), saved!!.figures)
    }

    @Test fun todayOnlySupportWithoutClaim() {
        render(Card.Today)
        tap(entryLabel("review"))
        tap(entryLabel("approval"))
        tap(scopeLabel("open"))
        tap(tr("Offer “Claim”", "„Übernehmen“ anbieten"))
        save()
        val chosen = saved!!
        assertEquals(listOf("support"), chosen.entries)
        assertFalse(chosen.claim)
        assertEquals(mapOf("app_id" to "", "top_scope" to "open"), chosen.args(Card.Today))
    }

    @Test fun withoutFinancialAccessNoAmountChoice() {
        render(Card.Sales, account(all - "sales:financial"))
        ui.onNodeWithText(tr("Amounts on a locked device", "Beträge bei gesperrtem Gerät")).assertDoesNotExist()
        ui.onNodeWithText(tr("Monthly goal (earnings only)", "Monatsziel (nur bei Einnahmen)")).performScrollTo()
            .assertIsNotEnabled()
    }
}
