package com.metriowl.widgets

import com.metriowl.core.*
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class WidgetDataTest {
    private val caps = setOf("home-summary", "refresh-signals", "support-read-state")
    private val rights = setOf("reviews:read", "reviews:write", "reviews:publish", "sales:read", "sales:financial", "support:read")
    private fun user(permissions: Set<String> = rights, role: String = "admin", features: Set<String> = caps) =
        Account("https://team.example", json("capabilities" to JSONArray(features)),
            json("id" to "phone", "user" to json("id" to "person", "role" to role)), permissions)

    private fun fixture(app: String = "one") = Snapshot(json("data" to json("appId" to app,
        "sales" to json("amountsWithheld" to false, "earnings" to json("value" to 1234.5, "currency" to "EUR",
            "change" to .25, "trend" to JSONArray((1..18).map { json("value" to it * 100) })),
            "lastDay" to "2026-01-10", "goal" to json("share" to .55),
            "units" to json("unitsSold" to json("value" to 7, "change" to -.5), "downloads" to json("value" to 960)),
            "trend" to JSONArray((1..14).map { json("unitsSold" to it) })),
        "rating" to json("average" to 4.0, "change" to -.25),
        "reviews" to json("open" to 4, "topScope" to "open", "top" to JSONArray((1..3).map {
            json("kind" to "review", "id" to "r$it", "appId" to app, "preview" to "Private text") })),
        "approvals" to json("pending" to 5, "top" to JSONArray().put(
            json("kind" to "approval", "id" to "draft", "reviewId" to "r99", "appId" to app))),
        "support" to json("unread" to 2, "top" to JSONArray().put(
            json("kind" to "support", "id" to "chat1", "appId" to app)))
    )))

    @Test fun noUnneededSubscriptions() {
        val admin = user()
        assertEquals(setOf("sales"), Card.Sales.topics(admin))
        assertEquals(setOf("rating"), Card.Rating.topics(admin))
        assertEquals(setOf("reviews", "approvals", "support"), Card.Open.topics(admin))
        assertEquals(setOf("sales", "rating", "reviews", "approvals", "support"), Card.Today.topics(admin))
        assertEquals(setOf("reviews","rating"), Card.Today.topics(user(setOf("reviews:read"), "viewer")))
        assertTrue(Card.Today.topics(user(features = caps - "refresh-signals")).isEmpty())
        assertTrue(Card.Sales.topics(user(rights - "sales:financial")).isEmpty())
    }

    @Test fun salesUsesUnitsNotDownloadsWhenHidden() {
        fun model(home: Boolean, unlocked: Boolean, allow: Boolean, a: Account = user(), x: Snapshot = fixture()) =
            summary(Card.Sales, a, "one", x, home, unlocked, allow)!!.sale!!
        val visible = model(true, true, false)
        assertTrue(visible.label.contains("EUR"))
        assertEquals("+25%", visible.change)
        assertTrue(visible.goal!!.contains("55%"))
        assertEquals((5..18).map { it * 100.0 }, visible.trend)
        for (hidden in listOf(
            model(true, false, false), model(false, true, false),
            model(true, true, true, user(rights - "sales:financial")),
            model(true, true, true, x = fixture().also { it.data.obj("sales").put("amountsWithheld", true) })
        )) {
            assertTrue(hidden.label.startsWith("7 "))
            assertEquals("-50%", hidden.change)
            assertNull(hidden.goal)
            assertEquals((1..14).map(Int::toDouble), hidden.trend)
        }
        assertEquals(visible, model(false, false, true))
    }

    @Test fun scopeAndPermissionsControlEveryBlock() {
        val f = fixture()
        assertNull(summary(Card.Today, user(), "two", f, true, true, true))
        assertNull(summary(Card.Today, user(), "", f, true, true, true))
        val viewer = summary(Card.Today, user(setOf("reviews:read"), "viewer"), "one", f, true, true, true)!!
        assertEquals(listOf("Reviews" to 4), viewer.counts.map { it.label to it.value })
        assertNull(viewer.claim)
        assertNull(viewer.sale)
        assertEquals(4.0, viewer.rating?.value)
        assertTrue(viewer.tasks.all { it.route.startsWith("review/r") && !it.label.contains("Private") })
        val admin = summary(Card.Today, user(), "one", f, true, true, false)!!
        assertEquals(listOf(4,5,2), admin.counts.map { it.value })
        assertEquals(listOf("review/r1", "review/r99/draft", "chat/chat1"), admin.tasks.map { it.route })
        assertEquals("r1", admin.claim)
        assertNull(summary(Card.Open, user(), "one", f, true, true, true, "r1")!!.claim)
        f.data.obj("reviews").put("topScope", "mine")
        assertNull(summary(Card.Open, user(), "one", f, true, true, false)!!.claim)
    }

    @Test fun emptyOrRevokedSalesCannotLeakAnOldAmount() {
        val f = fixture()
        val user = user(rights - "sales:read")
        assertNull(summary(Card.Today, user, "one", f, true, true, true)!!.sale)
        f.data.remove("sales")
        assertNull(summary(Card.Sales, user(), "one", f, true, true, true)!!.sale)
    }

    @Test fun widgetAndIssuerRoutes() {
        assertEquals("today/one", Card.Today.route("one", true))
        assertEquals("today", Card.Today.route("", true))
        assertEquals("numbers/one/sales", Card.Sales.route("one", true))
        assertEquals("numbers//rating", Card.Rating.route("", true))
        assertEquals("support/app", Card.Open.route("app", false))
        assertEquals("reviews/app", Card.Open.route("app", true))
        assertNotEquals(pref(user(), 8), pref(user(), 9))
        val at = LocalDateTime.of(2026,1,1,9,30).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        assertEquals("09:30", snapshotTime(at, at))
        assertTrue(snapshotTime(at, at + 86_400_000).contains("01.01."))
    }

    @Test fun configurePaginatesAndStopsRepeatedCursor() = runBlocking {
        val seen = mutableListOf<String>()
        val apps = appOptions { call ->
            seen.add(call.args.getValue("cursor"))
            val i = seen.size
            Snapshot(json("data" to JSONArray().put(json("id" to "id$i", "name" to "App $i")), "nextCursor" to "last"))
        }
        assertEquals(listOf("", "last"), seen)
        assertEquals(mapOf("id1" to "App 1", "id2" to "App 2"), apps)
    }
}
