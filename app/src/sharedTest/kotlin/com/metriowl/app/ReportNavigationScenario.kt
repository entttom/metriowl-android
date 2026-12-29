package com.metriowl.app

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.metriowl.core.*
import com.metriowl.designsystem.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap

/** Same Compose journey on a debug emulator and on the JVM. No real data, device keys or network. */
abstract class ReportNavigationScenario {
    @get:Rule val ui = createComposeRule()

    private fun await(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        ui.waitUntil(timeoutMillis = 10_000) { ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        return ui.onNode(matcher)
    }

    private fun render(fixtures: Map<Call, Any>, sales: Boolean = false) {
        val account = Account("https://team.example",
            json("capabilities" to JSONArray(listOf("home-summary", "rating-distribution", "insights-app-filter"))),
            json("id" to "reports-test", "workspace" to json("name" to "Test Workspace")),
            setOf("apps:read", "reviews:read", "analytics:read") + if (sales) setOf("sales:read") else emptySet())
        val cache = ReportFixtures()
        fixtures.forEach { (call, body) -> cache.write(account.key, call.path, Snapshot(json("data" to body), cached = true)) }
        val api = Client(cache)
        api.state.value = account
        ui.setContent {
            OwlTheme("dark") {
                CompositionLocalProvider(Api provides api, Session provides account, Online provides false,
                    Bar provides remember { SnackbarHostState() }) {
                    Shell("", {}, {})
                }
            }
        }
    }

    @Test fun dailyChartExposesItsValuesAndNeverReusesThemForAnotherPeriod() {
        val query = mapOf("period" to "30", "granularity" to "day", "compare" to "previous_period")
        render(mapOf(
            Call(Op.sales_overview_get, args = query) to JSONObject("""
                {"financial":true, "availability":{"dataThrough":"2026-02-02","status":"stale"},
                 "kpis":{"current":{"unitsSold":48,"revenue":{"EUR":762}}},
                 "series":[{"date":"2026-02-01","unitsSold":17},{"date":"2026-02-02","unitsSold":31},
                           {"date":"2026-02-03","unitsSold":0}]}
            """)
        ), sales = true)
        await(hasText(tr("Numbers", "Zahlen"))).performClick()
        val chart = await(hasContentDescription(tr("Chart:", "Diagramm:"), substring = true))
        chart.performScrollTo()
        ui.onNodeWithText("EUR", substring = true).assertDoesNotExist()
        ui.onNodeWithText(" · 31", substring = true).assertExists()
        chart.performTouchInput { click(centerLeft + androidx.compose.ui.geometry.Offset(10f, 0f)) }
        await(hasText(" · 17", substring = true)).assertExists()
        ui.onNodeWithText(tr("Show all values", "Alle Werte anzeigen")).performScrollTo().performClick()
        await(hasText(" · 31", substring = true) and hasClickAction()).assertExists()
        ui.onNodeWithText(tr("Period: 30 days", "Zeitraum: 30 Tage"), substring = true).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        ui.onNodeWithText(tr("Last day", "Letzter Tag")).assertDoesNotExist()
        await(hasText(tr("7 days", "7 Tage"))).performClick()
        await(hasText(tr("Period: 7 days", "Zeitraum: 7 Tage"), substring = true)).assertExists()
        await(hasText(tr("Connect to load this selection for the first time.", "Für diese Auswahl sind noch keine Daten offline verfügbar.")))
        ui.onNodeWithContentDescription(tr("Chart:", "Diagramm:"), substring = true).assertDoesNotExist()
    }

    @Test fun appSearchOpensTodayThenNumbersThenTheMatchingOneStarQueue() {
        render(mapOf(
            Call(Op.apps_app_list, args = mapOf("enabled" to "true", "limit" to "100")) to
                JSONArray(listOf(json("id" to "owl", "name" to "Pygmy Owl"))),
            Call(Op.home_summary_get, args = mapOf("app_id" to "owl")) to JSONObject("""
                {"rating":{"average":4.3,"responseRate":0.55},
                 "sales":{"amountsWithheld":false,"earnings":{"value":762,"currency":"EUR"},"goal":{"share":0.9}}}
            """),
            Call(Op.insights_rating_distribution_get, "owl", mapOf("period" to "30")) to
                JSONObject("""{"total":2,"ratings":[{"rating":1,"count":2}]}""")
        ))
        await(hasSetTextAction()).performTextInput("Pyg")
        await(hasText("Pygmy Owl")).performScrollTo().performClick()
        val ring = await(hasContentDescription(tr("Rating:", "Bewertung:"), substring = true))
        ui.onNodeWithText("EUR", substring = true).assertDoesNotExist()
        ui.onNodeWithContentDescription(tr("Response rate:", "Antwortquote:"), substring = true).assertExists()
        // Exercise the same click exposed to TalkBack inside the horizontally scrolling row.
        ring.performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        await(hasText("1 ★ · 2", substring = true)).performScrollTo().performClick()
        await(hasText("Pygmy Owl · ", substring = true) and hasText(" · 1 ★", substring = true)).assertExists()
    }
}

internal class ReportFixtures : LocalData {
    private val cache = ConcurrentHashMap<Pair<String, String>, Snapshot>()
    private val options = ConcurrentHashMap<String, String>()
    override fun save(name: String, data: JSONObject?) = error("No real sessions")
    override fun load(name: String): JSONObject? = null
    override fun write(account: String, key: String, value: Snapshot) { cache[account to key] = value }
    override fun read(account: String, key: String) = cache[account to key]
    override fun remove(account: String, key: String) { cache.remove(account to key) }
    override fun clear() { cache.clear() }
    override suspend fun option(name: String) = options[name].orEmpty()
    override suspend fun setOption(name: String, value: String) { options[name] = value }
    override suspend fun clearOptions(account: String) { options.clear() }
}
