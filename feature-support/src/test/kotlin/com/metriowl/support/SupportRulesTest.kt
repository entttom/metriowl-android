package com.metriowl.support

import com.metriowl.core.*
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class SupportRulesTest {
    private fun account(role: String, vararg caps: String, write: Boolean = true): Account {
        val images = json("formats" to JSONArray(listOf("image/jpeg", "image/png")),
            "maxBytes" to 90_000, "maxImagesPerReply" to 2)
        return Account("https://team.example", json("capabilities" to JSONArray(caps.toList()), "supportImages" to images),
            json("user" to json("id" to "team-1", "role" to role)),
            if (write) setOf("support:read", "support:write") else setOf("support:read"))
    }

    @Test fun inboxUsesServerFiltersAndCountsOmitStatusAndUnread() {
        val actor = account("viewer", "support-read-state", "support-search", write = false)
        val filters = InboxFilter("owl", "open", "idea", "ios", assigned = true, unread = true)
        val counts = mapOf("app_id" to "owl", "category" to "idea", "platform" to "ios", "assigned" to "me")
        assertEquals(counts, filters.args(actor, counts = true))
        assertEquals(counts + mapOf("status" to "open", "unread" to "true"), filters.args(actor))
        assertTrue(Call(Op.support_counts_get, args = counts).path.contains("assigned=me"))
    }

    @Test fun olderInstancesDoNotReceiveUnsupportedFilters() {
        val filter = InboxFilter(assigned = true, unread = true)
        assertTrue(filter.args(account("editor")).isEmpty())
        assertEquals(mapOf("assigned" to "me"), filter.args(account("editor", "support-search")))
        assertEquals(mapOf("unread" to "true"), filter.args(account("editor", "support-read-state")))
    }

    @Test fun viewerAndReadOnlyEditorDoNotGetComposerOrUploads() {
        assertFalse(account("viewer").canReply())
        assertFalse(account("editor", write = false).canReply())
        assertTrue(account("admin").canReply())
        assertNull(ImageLimits.from(account("viewer", "support-reply-images")))
        assertNull(ImageLimits.from(account("editor")))
    }

    @Test fun assigneeLabelsNeverLeakOpaqueIdentifiers() {
        val row = json("assigneeId" to "team-2")
        assertFalse(assignee(row, "team-1").contains("team-2"))
        assertEquals("Jo", assignee(row.put("assignee", "Jo"), "team-1"))
        assertNotEquals("Jo", assignee(row, "team-2"))
    }

    @Test fun imageLimitsRespectBothMetaAndClientBounds() {
        val actor = account("editor", "support-reply-images")
        assertEquals(ImageLimits(2, 90_000), ImageLimits.from(actor))
        val meta = actor.meta.obj("supportImages")
        meta.put("maxBytes", 9_000_000).put("maxImagesPerReply", 8)
        assertEquals(ImageLimits(5, 8_000_000), ImageLimits.from(actor))
        meta.put("formats", JSONArray(listOf("image/png")))
        assertNull(ImageLimits.from(actor))
    }

    @Test fun downsamplingPreservesAspectAndNeverCreatesAnEmptyBitmap() {
        assertEquals(1800 to 900, imageSize(8000, 4000, 1800))
        assertEquals(1 to 1800, imageSize(1, 12000, 1800))
        assertEquals(64 to 96, imageSize(64, 96, 1800))
        assertThrows(IllegalArgumentException::class.java) { imageSize(-1, 23, 1800) }
    }

    @Test fun notesCanNeverIncludeCustomerPhotosOrChangeStatus() {
        val note = replyFields("For our team", true, true, listOf("private"))
        assertEquals(1, note.length())
        assertEquals("For our team", note.str("body"))
        assertThrows(IllegalArgumentException::class.java) { replyFields("", true, false, listOf("photo")) }
    }

    @Test fun plainAndPhotoOnlyRepliesUseExpectedWireShape() {
        val plain = replyFields("Thanks", false, false, emptyList())
        assertEquals("waiting_for_user", plain.str("status"))
        assertFalse(plain.has("attachmentIds"))
        val photo = replyFields("", false, true, listOf("one", "two"))
        assertEquals("resolved", photo.str("status"))
        assertEquals("one", photo.getJSONArray("attachmentIds").getString(0))
        assertEquals("two", photo.getJSONArray("attachmentIds").getString(1))
        assertThrows(IllegalArgumentException::class.java) { replyFields(" ", false, false, emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { replyFields("", false, false, List(6) { "img" }) }
    }

    @Test fun limitCountsSupplementaryCharactersOnce() {
        val content = "🦉".repeat(8000)
        assertTrue(validText(content))
        assertFalse(validText(content + "x"))
    }

    @Test fun onlyCustomerMessagesAreOfferedToTranslation() {
        val message = json("authorKind" to "user", "body" to "Hello")
        assertTrue(mayTranslate(message))
        val user = author(message)
        message.put("internal", true)
        assertFalse(mayTranslate(message))
        assertNotEquals(user, author(message))
        message.put("internal", false).put("authorKind", "system")
        assertFalse(mayTranslate(message))
        message.put("authorKind", "team")
        assertFalse(mayTranslate(message))
    }

    @Test fun readReceiptCannotTriggerARefreshLoop() = runBlocking {
        val tracker = ReadTracker()
        var writes = 0
        assertFalse(tracker.acknowledge("") { writes++ })
        assertTrue(tracker.acknowledge("one") { writes++ })
        repeat(5) { assertFalse(tracker.acknowledge("one") { writes++ }) }
        assertTrue(tracker.acknowledge("two") { writes++ })
        assertEquals(2, writes)
    }

    @Test fun olderMessagesAndLiveUpdatesStayTogetherWithoutOverlap() {
        val recent = listOf(json("id" to "b"), json("id" to "a"))
        val history = MessageHistory().load(recent, "older")
        val merged = history.merge(listOf(json("id" to "c"), json("id" to "b")),
            listOf(json("id" to "a"), json("id" to "z")))
        assertEquals(listOf("c", "b", "a", "z"), merged.map { it.str("id") })
        assertFalse(history.canLoad("older"))
        assertFalse(history.canLoad(""))
        assertTrue(history.canLoad("next"))
    }

    @Test fun failedReadReceiptCanRetry() = runBlocking {
        val tracker = ReadTracker()
        val failure = runCatching { tracker.acknowledge("one") { throw Failure(0) } }
        assertTrue(failure.isFailure)
        assertTrue(tracker.acknowledge("one") {})
    }

    @Test fun inboxFilterSurvivesBeingSavedWithTheWindow() {
        val filter = InboxFilter("app-1", "open", "bug", "ios", assigned = true, unread = true)
        assertEquals(filter, InboxFilter.from(filter.fields()))
        assertEquals(InboxFilter(), InboxFilter.from(InboxFilter().fields()))
    }
}
