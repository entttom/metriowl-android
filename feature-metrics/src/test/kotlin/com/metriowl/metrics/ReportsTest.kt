package com.metriowl.metrics

import com.metriowl.core.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.TimeZone

class ReportsTest {
    private val reader = Account("https://team.example", json(), json(), setOf("sales:read"))
    private val overview = JSONObject("""
      {
        "bucketDays": 1,
        "buckets": [{"to":"2026-03-01T23:59:59Z"},{"to":"2026-03-02T23:59:59Z"}],
        "metrics":{
          "cur":{"total":3,"responseRate":0.5,"averageRating":4.0},
          "prev":{"total":2,"averageRating":3.0},
          "perApp":{"one":{"count":1,"avg":2.5,"previousAvg":3.5}},
          "buckets":[{"count":3,"ratingSum":12},{"count":0,"ratingSum":0}],
          "metrics":{"versionStats":[{"version":"4.0","count":20,"averageRating":4.25}]}
        }
      }
    """)
    private val sales = JSONObject("""
      {
        "financial":true,
        "availability":{"dataThrough":"2026-07-14","missingDays":["2026-07-13"],"status":"stale"},
        "series":[
          {"date":"2026-07-12","unitsSold":0,"revenue":{"EUR":1.20,"USD":34.1}},
          {"date":"2026-07-13","unitsSold":0,"revenue":{"EUR":0.0}},
          {"date":"2026-07-14","unitsSold":4,"revenue":{"EUR":2.30}},
          {"date":"2026-07-15","unitsSold":0,"revenue":{"EUR":0.0}}
        ]
      }
    """)

    @Test fun allPeriodsUseTheCorrectNamesForEachEndpoint() {
        for (n in listOf(7, 30, 90)) {
            val p = Period("one", n)
            assertTrue(p.overview(true).path.contains("app_id=one"))
            assertTrue(p.overview(true).path.contains("period=$n"))
            assertFalse(p.overview(false).path.contains("app_id="))
            assertTrue(Call(Op.sales_overview_get, args = p.sales).path.contains("apps=one"))
            assertTrue(Call(Op.sales_subscriptions_get, args = p.sales).path.contains("period=$n"))
            assertTrue(Call(Op.usage_app_overview_get, "one", p.usage).path.contains("range=${n}d"))
            assertTrue(p.distribution("one").path.endsWith("period=$n"))
            assertTrue(p.anomalies(true).path.contains("app_id=one"))
            assertTrue(p.anomalies(false).path.contains("appId=one"))
        }
        assertFalse(Period("", 30).overview(true).path.contains("app_id="))
        assertEquals("reviews//1", Period("", 30).reviewRoute(1))
        assertEquals("reviews/one/1", Period("one", 30).reviewRoute(1))
    }

    @Test fun lastDayIsOnlyOfferedByServersThatKnowIt() {
        assertEquals(listOf(7, 30, 90), periods(reader))
        val current = reader.copy(meta = json("capabilities" to JSONArray(listOf("last-day"))))
        assertEquals(listOf(1, 7, 30, 90), periods(current))
    }

    @Test fun lastDayAsksForOneDayAndChartsTheDaysUpToIt() {
        val p = Period("one", 1)
        assertTrue(Call(Op.sales_overview_get, args = p.sales).path.contains("period=1&") ||
            Call(Op.sales_overview_get, args = p.sales).path.endsWith("period=1"))
        assertTrue(Call(Op.usage_app_overview_get, "one", p.usage).path.contains("range=last_day"))
        assertEquals(14, p.trendDays)

        overview.obj("metrics").list("buckets")[1].put("count", 1).put("ratingSum", 5)
        assertEquals(2, ratingsReport(overview, p, true).points.size)

        sales.put("day", "2026-07-14").put("trend", sales.getJSONArray("series"))
        sales.put("series", JSONArray(listOf(sales.getJSONArray("trend").getJSONObject(2))))
        assertEquals(listOf(0.0, 4.0), salesPoints(sales, "unitsSold", null).map { it.second })
        assertEquals(day("2026-07-14"), reportDay(sales, p))
        assertEquals("", reportDay(sales, Period("one", 7)))
    }

    @Test fun deliveredDayWithoutSalesIsZeroButUnknownStaysUnknown() {
        val nothing = json("unitsSold" to 0, "revenue" to json())
        assertEquals(0.0, dayMetric(nothing, "revenue", "EUR", Period("", 1)), 0.0)
        assertTrue(dayMetric(nothing, "revenue", "EUR", Period("", 30)).isNaN())
        assertTrue(dayMetric(nothing, "revenue", null, Period("", 1)).isNaN())
        assertTrue(dayMetric(json(), "revenue", "EUR", Period("", 1)).isNaN())
    }

    @Test fun appScopedOverviewUsesTheServerFilterAndDoesNotDivideByZero() {
        val result = ratingsReport(overview, Period("one", 7), true)
        assertEquals(4.0, result.average, 0.001)
        assertEquals(1.0, result.change, 0.001)
        assertEquals(0.5, result.countChange, 0.001)
        assertEquals(0.5, result.response, 0.001)
        assertEquals(listOf(day("2026-03-01") to 4.0), result.points)
        assertEquals("4.0", result.versions.single().str("version"))
    }

    @Test fun appOnLegacyServerNeverShowsGlobalSeriesOrVersionsAsItsOwn() {
        val result = ratingsReport(overview, Period("one", 30), false)
        assertEquals(2.5, result.average, 0.001)
        assertEquals(-1.0, result.change, 0.001)
        assertEquals(1.0, result.count, 0.001)
        assertTrue(result.response.isNaN())
        assertTrue(result.points.isEmpty())
        assertTrue(result.versions.isEmpty())
    }

    @Test fun noReviewsIsNotAZeroStarRating() {
        overview.obj("metrics").obj("cur").put("total", 0).put("averageRating", 0)
        val result = ratingsReport(overview, Period("", 7), true)
        assertTrue(result.average.isNaN())
        assertTrue(result.response.isNaN())
        assertTrue(result.change.isNaN())
    }

    @Test fun starCountsAddByRatingRatherThanByPosition() {
        val a = JSONObject("""{"ratings":[{"rating":5,"count":3},{"rating":1,"count":1}]}""")
        val b = JSONObject("""{"ratings":[{"rating":1,"count":2},{"rating":5,"count":4}]}""")
        assertEquals(mapOf(5 to 7L, 1 to 3L), starCounts(listOf(a, b)))
    }

    @Test fun appFanoutIsBoundedButCanPageThroughAllVisibleApps() {
        val apps = listOf("") + (1..15).map { it.toString() } + "1"
        assertEquals(8, Period("", 30).appIds(apps, BATCH_SIZE).size)
        assertEquals(15, Period("", 30).appIds(apps, 2 * BATCH_SIZE).size)
        assertEquals(listOf("12"), Period("12", 30).appIds(apps, BATCH_SIZE))
    }

    @Test fun noSourceIsDifferentFromAnEmptySalesPeriod() {
        assertFalse(hasSource(json("storesConnected" to JSONArray())))
        assertFalse(hasSource(json("availability" to json("status" to "no_source"))))
        assertTrue(hasSource(json("availability" to json("sourceCount" to 1, "status" to "empty"))))
    }

    @Test fun earlierCurrencyAndRevenueCannotBeUsedAfterRevocation() {
        val allowed = reader.copy(rights = reader.rights + "sales:financial")
        assertEquals("EUR", salesCurrency(allowed, sales, "EUR"))
        assertNull(salesCurrency(reader, sales, "EUR"))
        assertNull(salesCurrency(allowed, sales, ""))
        assertTrue(salesPoints(sales, "revenue", salesCurrency(reader, sales, "EUR")).isEmpty())
        assertTrue(salesPoints(sales, "revenue", "GBP").isEmpty())
        assertEquals(listOf(1.20, 2.30), salesPoints(sales, "revenue", "EUR").map { it.second })
        sales.put("financial", false)
        assertNull(salesCurrency(allowed, sales, "EUR"))
    }

    @Test fun staleReportsHideMissingDaysAndDoNotInventZeros() {
        assertEquals(listOf(day("2026-07-12") to 0.0, day("2026-07-14") to 4.0), salesPoints(sales, "unitsSold", null))
    }

    @Test fun perAppBreakdownUsesNestedAppAndProductTitleFallsBackToSku() {
        assertEquals("Example", saleTitle(json("app" to json("name" to "Example")), Op.sales_apps_list))
        assertEquals("PRO", saleTitle(json("sku" to "PRO"), Op.sales_products_list))
        assertEquals("AT", saleTitle(json("country" to "AT"), Op.sales_countries_list))
    }

    @Test fun subscriptionTotalsAndEventSeriesWorkWithoutFinancialAccess() {
        val payload = JSONObject("""{"events":{"totals":{"Subscribe":10},"series":[{"counts":{"Cancel":3}},{"counts":{"Cancel":2}}]}}""")
        assertEquals(10.0, subscriptionCount(payload, "Subscribe"), 0.0)
        assertEquals(5.0, subscriptionCount(payload, "Cancel"), 0.0)
        assertTrue(subscriptionCount(json(), "Subscribe").isNaN())
    }

    @Test fun usageSelectsTheRightWindowAndNeverSubstitutesMissingCounts() {
        val a = json("activeInstallations" to json("d7" to 1, "d30" to 3, "d90" to 5),
            "current" to json("sessions" to 25), "previous" to json("sessions" to 20))
        assertEquals(listOf(1.0, 3.0, 5.0), listOf(7, 30, 90).map { active(a, it) })
        assertTrue(listOf(a, json()).sumMetric("activeInstallations", 7).isNaN())
        assertEquals(0.25, ratio(listOf(a).sumMetric("sessions", 30), listOf(a).sumMetric("sessions", 30, true)), 0.001)
    }

    @Test fun financialNoticesAndAcknowledgedSalesAreNotDisplayedAsOpen() {
        val row = json("state" to "open", "appId" to "one", "metric" to "revenue",
            "kind" to "sales_drop", "observedValue" to 1299, "summary" to "1299 EUR")
        assertFalse(showAnomaly(row, true, false, "one"))
        assertFalse(showAnomaly(row, true, true, "two"))
        assertTrue(showAnomaly(row, true, true, "one"))
        assertFalse(salesDescription(row).contains("1299"))
        row.put("state", "acknowledged")
        assertFalse(showAnomaly(row, true, true, "one"))
    }

    @Test fun viewerCanNeverAcknowledgeAndOlderServerHidesTheButton() {
        val rights = setOf("sales:read", "sales:write", "intelligence:write")
        fun person(role: String) = reader.copy(rights = rights, device = json("user" to json("role" to role)))
        val capability = json("capabilities" to JSONArray(listOf("anomaly-acknowledge")))
        assertFalse(canAcknowledge(person("viewer").copy(meta = capability), false))
        assertFalse(canAcknowledge(person("viewer"), true))
        assertFalse(canAcknowledge(person("editor"), false))
        assertTrue(canAcknowledge(person("editor").copy(meta = capability), false))
        assertTrue(canAcknowledge(person("admin"), true))
    }

    @Test fun openNoticeTrendMatchesTheSelectedPeriodAndCachedDate() {
        val at = java.time.Instant.parse("2026-03-15T13:00:00Z").toEpochMilli()
        val rows = listOf("01", "02", "08", "09", "15").map { json("detectedAt" to "2026-03-${it}T12:00:00Z") }
        val week = noticeTrend(rows, true, 7, at)!!
        assertEquals(2, week.count)
        assertEquals(2, week.previous)
        assertEquals(7, week.points.size)
        assertEquals(5, noticeTrend(rows, true, 30, at)!!.count)
        assertNull(noticeTrend(rows, false, 7, at))
    }

    @Test fun isoReportDaysNeverShiftEvenInUtcPlusFourteen() {
        val zone = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Kiritimati"))
            val expected = LocalDate.of(2026, 3, 1).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
            assertEquals(expected, day("2026-03-01T23:59:59.999Z"))
        } finally {
            TimeZone.setDefault(zone)
        }
    }
}
