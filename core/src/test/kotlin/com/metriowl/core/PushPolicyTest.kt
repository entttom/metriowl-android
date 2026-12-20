package com.metriowl.core

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PushPolicyTest {
    private val rights = setOf("reviews:publish", "reviews:read", "reviews:write", "support:read", "support:write")
    private fun user(role: String = "admin", permissions: Set<String> = rights, sender: String = "sender") =
        Account("https://team.example", json("capabilities" to JSONArray(listOf("support-read-state"))),
            json("id" to "phone", "user" to json("id" to "user", "role" to role),
                "push" to json("relay" to "https://relay.example", "senderKey" to sender)), permissions)

    @Test fun threadAndAppIdentityInsteadOfGenericTags() {
        val chat = json("type" to "support_message", "conversationId" to "one", "tag" to "metriowl-support_message", "id" to "a")
        val key = chat.notificationKey()
        assertEquals(key, chat.put("id", "b").notificationKey())
        assertNotEquals(key, chat.put("conversationId", "two").notificationKey())
        val sales = json("type" to "sales_alert", "appId" to "one", "tag" to "metriowl-sales_alert")
        assertNotEquals(sales.notificationKey(), sales.put("appId", "two").notificationKey())
    }

    @Test fun badgeComesFromTheMessage() {
        val fixture = JSONObject(javaClass.getResourceAsStream("/push-vectors.json")!!.bufferedReader().use { it.readText() })
        val items = fixture.list("vectors").map { JSONObject(it.str("plaintext")) }
        assertTrue(items.all { it.notificationBadge() != null })
        assertEquals(2, items.first { it.str("type") == "summary" }.notificationBadge())
        assertNull(json("type" to "assigned").notificationBadge())
        assertNull(JSONObject("{\"badge\":null}").notificationBadge())
        assertEquals(0, json("badge" to -3).notificationBadge())
    }

    @Test fun allServerVectorsHaveValidDestinationsAndRestrictedActions() {
        val fixture = JSONObject(javaClass.getResourceAsStream("/push-vectors.json")!!.bufferedReader().use { it.readText() })
        val viewer = user("viewer", setOf("reviews:read", "support:read"))
        for (vector in fixture.list("vectors")) {
            val item = JSONObject(vector.str("plaintext"))
            val actions = user().notificationActions(item)
            assertTrue(viewer.notificationActions(item).all { it == "read" })
            assertTrue(item.notificationClass() in setOf("action","info","report"))
            val route = item.notificationDestination()
            when (item.str("type")) {
                "assigned","new_review" -> assertEquals(setOf("claim"), actions)
                "draft_ready" -> {
                    assertTrue(actions.isEmpty())
                    assertEquals("review/${item.str("reviewId")}/${item.str("draftId")}", route)
                }
                "support_message" -> {
                    assertEquals(setOf("read","reply","assign"), actions)
                    assertEquals("chat/${item.str("conversationId")}", route)
                }
                "sales_alert","report" -> assertEquals("numbers/${item.str("appId")}/sales", route)
                "summary" -> assertEquals("inbox", route)
                "approval_required" -> assertTrue(actions.isEmpty()) // no bound draft yet
            }
        }
        assertEquals("info", json("class" to "unknown").notificationClass())
    }

    @Test fun inboxSupportRouteFromServerLastLineWithoutOpeningArbitraryLinks() {
        val item = json("type" to "support_message", "body" to "Can you help?\n/support/abc-123")
        assertEquals("chat/abc-123", item.notificationDestination())
        assertEquals("Can you help?", item.inboxText())
        for (bad in listOf("/support/../x", "https://other.example/support/chat", "/support/unsafe%20path")) {
            item.put("body", bad)
            assertEquals("support/", item.notificationDestination())
        }
        item.put("type","new_review").put("body", "Hello\n/support/test")
        assertEquals("Hello\n/support/test", item.inboxText())
        assertEquals("inbox", item.notificationDestination())
    }

    @Test fun onlyUniquePendingVersionExistingWhenAlertSentCanBeApproved() {
        val alert = json("type" to "approval_required", "reviewId" to "r", "sentAt" to "2026-12-15T12:00:00Z")
        val draft = json("id" to "d", "reviewId" to "r", "status" to "awaiting_approval", "body" to "Draft body",
            "approvalRequestedAt" to "2026-12-15T10:00:00Z")
        val review = json("id" to "r", "editVersion" to 17, "youCan" to json("publishDirectly" to true),
            "drafts" to JSONArray().put(draft))
        val bound = approvalFor(alert, review)!!
        assertEquals("d", bound.str("draftId"))
        assertEquals(17, bound.getInt("editVersion"))
        alert.put("draftId","d").put("editVersion",17)
        assertEquals(setOf("approve"), user().notificationActions(alert))
        assertTrue(user("editor").notificationActions(alert).isEmpty())
        assertTrue(user(permissions = rights - "reviews:publish").notificationActions(alert).isEmpty())
        alert.remove("draftId")
        review.getJSONArray("drafts").put(JSONObject(draft.toString()).put("id","d2"))
        assertNull(approvalFor(alert, review))
        review.getJSONArray("drafts").remove(1)
        draft.put("approvalRequestedAt","2026-12-15T12:01:00Z")
        assertNull(approvalFor(alert, review))
        draft.put("approvalRequestedAt","2026-12-15T11:00:00Z").put("status","published")
        assertNull(approvalFor(alert, review))
    }

    @Test fun refreshedTokensKeysAndLastWidgetRemovalChangeRegistration() {
        val original = pushRegistrationId(user(),"one", setOf("sales","reviews"))
        assertEquals(original,pushRegistrationId(user(),"one", setOf("reviews","sales")))
        assertNotEquals(original,pushRegistrationId(user(),"two", setOf("reviews","sales")))
        assertNotEquals(original,pushRegistrationId(user(),"one", emptySet()))
        assertNotEquals(original,pushRegistrationId(user(sender = "new"),"one", setOf("reviews","sales")))
    }

    @Test fun widgetAndAlertClaimsNeverTakeOverFromAColleague() {
        val detail = json("id" to "review", "editVersion" to 22, "youCan" to json("claim" to true))
        assertEquals(22, claimVersion(user(), "review", detail))
        detail.put("assignedUserId", "other")
        assertEquals(409, assertThrows(Failure::class.java) { claimVersion(user(), "review", detail) }.status)
        detail.put("assignedUserId", "user")
        assertNull(claimVersion(user(), "review", detail))
        assertThrows(Failure::class.java) { claimVersion(user(), "different", detail) }
    }
}
