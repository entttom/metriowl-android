package com.metriowl.reviews

import com.metriowl.core.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class ReviewRulesTest {
    private fun account(role: String = "editor", canWrite: Boolean = true, reopen: Boolean = true) = Account(
        "https://workspace.example",
        json("capabilities" to JSONArray(if (reopen) listOf("review-notes") else emptyList<String>())),
        json("user" to json("id" to "team-1", "role" to role)),
        if (canWrite) setOf("reviews:write") else emptySet()
    )

    @Test fun savedViewMapsWebNamesDecodesSearchAndCannotOverridePaging() {
        val fields = queueFields("scope=mine&app=app-1&version=1.0&assignee=team-1&label=default%3Abug" +
            "&q=Start+%26+Stopp%3F&cursor=fake&limit=1&page=2&extra=unsafe")
        assertEquals(mapOf(
            "scope" to "mine", "appId" to "app-1", "appVersion" to "1.0", "assigneeId" to "team-1",
            "labelId" to "default:bug", "q" to "Start & Stopp?", "locale" to language
        ), fields)
        assertTrue(Call(Op.reviews_queue_list, args = fields).path.contains("labelId=default%3Abug"))
    }

    @Test fun damagedFieldDoesNotLoseOtherFilters() {
        assertEquals(mapOf("appId" to "a", "priority" to "urgent"),
            queueFields("appId=a&q=bad%&priority=urgent&sort="))
    }

    @Test fun entryFromRatingsIncludesClosedReviewsWhileTaskLinkUsesMine() {
        assertEquals(mapOf("rating" to "2", "scope" to "all"), queueFields(entryQuery("", "2")))
        assertEquals(mapOf("appId" to "x", "scope" to "mine"), queueFields(entryQuery("x", "mine")))
        assertEquals("", entryQuery("", "0"))
        assertEquals("", entryQuery("", "6"))
    }

    @Test fun rolePermissionConnectivityAndOwnershipAllMatter() {
        val row = json("status" to "new", "editVersion" to 4)
        assertTrue(account(role = "viewer").quickActions(row, true).isEmpty())
        assertTrue(account(canWrite = false).quickActions(row, true).isEmpty())
        assertTrue(account().quickActions(row, false).isEmpty())
        assertEquals(listOf(Quick.Claim, Quick.Snooze, Quick.Done), account().quickActions(row, true))
        row.put("assignedUserId", "team-2")
        assertTrue(account().quickActions(row, true).isEmpty())
        assertEquals(listOf(Quick.Snooze, Quick.Done), account("admin").quickActions(row, true))
        row.put("assignedUserId", "team-1")
        assertEquals(listOf(Quick.Snooze, Quick.Done), account().quickActions(row, true))
        row.put("status", "awaiting_approval")
        assertTrue(account().quickActions(row, true).isEmpty())
    }

    @Test fun doNotOfferDestructiveActionsWhereThereIsNoUndo() {
        val row = json("status" to "new", "assignedUserId" to "team-1")
        assertEquals(listOf(Quick.Snooze), account(reopen = false).quickActions(row, true))
        row.put("snoozedUntil", "2500-01-01T10:00:00Z")
        assertTrue(account().quickActions(row, true).isEmpty())
        row.put("snoozedUntil", "2020-01-01T10:00:00Z")
        assertTrue(Quick.Snooze in account().quickActions(row, true))
        for (status in closed) assertTrue(account("admin").quickActions(row.put("status", status), true).isEmpty())
    }

    @Test fun undoPairsAreServerOperationsAndClaimUsesOptimisticVersion() {
        val review = json("editVersion" to 17)
        assertEquals(17, Quick.Claim.payload(review).getInt("editVersion"))
        assertEquals(Op.reviews_review_release, Quick.Claim.undo)
        assertEquals(24, Quick.Snooze.payload(review).getInt("hours"))
        assertEquals(Op.reviews_review_unsnooze, Quick.Snooze.undo)
        assertEquals("no_reply", Quick.Done.payload(review).getString("status"))
        assertEquals(Op.reviews_review_reopen, Quick.Done.undo)
    }

    @Test fun draftIdReviewStatusAndExactTextMustMatchBeforePublish() {
        val d = json("id" to "d", "reviewId" to "r", "status" to "draft", "body" to "old text")
        assertTrue(matchesDraft(d, "r", "d", "old text", false))
        assertFalse(matchesDraft(d, "r", "d", "edited", false))
        assertFalse(matchesDraft(d, "other", "d", "old text", false))
        assertFalse(matchesDraft(d, "r", "wrong", "old text", false))
        assertFalse(matchesDraft(d, "r", "d", "", true))
        d.put("status", "awaiting_approval")
        assertTrue(matchesDraft(d, "r", "d", "", true))
        assertFalse(matchesDraft(d, "r", "d", "old text", false))
        assertFalse(matchesDraft(d.put("status", "published"), "r", "d", "", true))
    }

    @Test fun unknownGateFailsClosedAndWarningNeedsExplicitConfirmation() {
        assertTrue(canSubmitGate("pass", false, "", false))
        assertTrue(canSubmitGate("", false, "", false)) // server checks during publish
        assertFalse(canSubmitGate("unknown", true, "valid reason", true))
        assertFalse(canSubmitGate("warning", true, "", false))
        assertTrue(canSubmitGate("warning", false, "", true))
    }

    @Test fun anOverrideNeedsAdminPermissionConfirmationAndTrimmedReason() {
        assertFalse(canSubmitGate("block", false, "I reviewed this.", true))
        assertFalse(canSubmitGate("block", true, "I reviewed this.", false))
        assertFalse(canSubmitGate("block", true, " 1234567 ", true))
        assertFalse(canSubmitGate("block", true, "a".repeat(501), true))
        assertTrue(canSubmitGate("block", true, "12345678", true))
    }

    @Test fun publishNeverReusesOldWarningOrOverrideFields() {
        val normal = submissionFields(8, "pass", "old reason")
        assertEquals(8, normal.getInt("editVersion"))
        assertEquals(1, normal.length())
        val warning = submissionFields(9, "warning", "old reason")
        assertTrue(warning.getBoolean("acknowledgeWarning"))
        assertFalse(warning.has("overrideReason"))
        val block = submissionFields(10, "block", "  valid reason ")
        assertEquals("valid reason", block.getString("overrideReason"))
        assertFalse(block.has("acknowledgeWarning"))
    }

    @Test fun receiptsOnlyClearTextForRecognizedSuccessStates() {
        val states = setOf("published", "pending_publish", "awaiting_approval")
        assertEquals(3, states.mapNotNull(::receipt).distinct().size)
        assertNull(receipt("publish_failed"))
        assertNull(receipt(""))
    }

    @Test fun ageUsesInstantNotServerTimezone() {
        val now = Instant.parse("2026-03-04T11:00:00Z")
        assertEquals(tr("2 h ago", "vor 2 Std."), age("2026-03-04T10:00:00+01:00", now))
        assertEquals("", age("not a date", now))
    }
}
