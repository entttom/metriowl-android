package com.metriowl.home

import com.metriowl.core.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TodayTest {
    private val summary = JSONObject("""
        {
          "reviews":{"open":8,"mine":3,"topScope":"mine","top":[{"id":"r"}]},
          "approvals":{"pending":1,"top":[{"id":"d","reviewId":"r"}]},
          "support":{"unread":2,"top":[{"id":"c"}]},
          "rating":{"average":4.3,"responseRate":0.84},
          "sales":{"amountsWithheld":false,"goal":{"share":0.42},"earnings":{"value":15.5,"currency":"EUR"}}
        }
    """)
    private fun account(role: String, vararg extra: String) = Account("https://team.example", json(),
        json("user" to json("role" to role)), setOf("reviews:read", "sales:read") + extra)

    @Test fun adminWithAllRightsGetsScopedListsAndOpeningOneItemLeadsToItsDetail() {
        val a = account("admin", "reviews:publish", "support:read")
        val groups = tasks(a, summary, "chosen")
        assertEquals(listOf(3, 1, 2), groups.map { it.count })
        assertEquals(listOf("reviews/chosen/mine", "approvals/chosen", "support/chosen/unread"), groups.map { it.route })
        assertEquals(listOf("review/r", "review/r/d", "chat/c"), groups.map { it.detail(it.items.single()) })
    }

    @Test fun roleAndRightsAreBothRequiredForApprovals() {
        for (person in listOf(account("editor", "reviews:publish"), account("viewer"), account("admin"))) {
            assertEquals("reviews//mine", tasks(person, summary, "").single().route)
        }
    }

    @Test fun openReviewsAreTheFallbackAndEmptyGroupsAreOmitted() {
        val a = account("viewer")
        val block = summary.obj("reviews").put("mine", 0).put("topScope", "open")
        assertEquals(8, tasks(a, summary, "").single().count)
        assertEquals("reviews//open", tasks(a, summary, "").single().route)
        block.put("open", 0)
        assertTrue(tasks(a, summary, "").isEmpty())
    }

    @Test fun withdrawnAccessMasksEvenPreviouslyCachedAmounts() {
        val a = account("admin", "sales:financial")
        val full = todayFigures(a, summary)
        assertEquals(0.42, full.goal!!, 0.0001)
        assertEquals(15.5, full.earnings!!.getDouble("value"), 0.0001)
        val restricted = todayFigures(account("viewer"), summary)
        assertNull(restricted.earnings)
        assertNull(restricted.goal)
        assertEquals(0.84, restricted.rating!!.getDouble("responseRate"), 0.0001)
        summary.obj("sales").put("amountsWithheld", true)
        assertNull(todayFigures(a, summary).earnings)
        assertNull(todayFigures(a, summary).goal)
    }

    @Test fun withoutGoalOrWithMissingShareUseResponseRateButKeepEarnings() {
        val a = account("admin", "sales:financial")
        summary.obj("sales").obj("goal").remove("share")
        val result = todayFigures(a, summary)
        assertNull(result.goal)
        assertNotNull(result.earnings)
    }
}
