package com.metriowl.search

import com.metriowl.core.*
import com.metriowl.designsystem.Fetch
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class ResultsTest {
    private val reader = Account("https://team.example", json("capabilities" to JSONArray(listOf("support-search"))),
        json(), setOf("apps:read", "support:read", "reviews:read"))

    @Test fun searchesAllReviewsRatherThanOnlyOpenOnes() {
        val calls = searchCalls(reader, "Öl & Wasser")
        assertEquals(listOf(Op.reviews_queue_list, Op.support_conversations_list), calls.map { it.op })
        assertTrue(calls.first().path.contains("scope=all"))
        assertTrue(calls.all { it.path.contains("q=%C3%96l+%26+Wasser") })
        assertFalse(calls.last().path.contains("scope"))
    }

    @Test fun missingSupportCapabilityOrRightsStopsTheRequest() {
        assertEquals(Op.reviews_queue_list, searchCalls(reader.copy(meta = json()), "support").single().op)
        assertEquals(Op.reviews_queue_list, searchCalls(reader.copy(rights = setOf("reviews:read")), "support").single().op)
        assertEquals(Op.support_conversations_list, searchCalls(reader.copy(rights = setOf("support:read")), "support").single().op)
        assertTrue(searchCalls(reader.copy(rights = emptySet()), "support").isEmpty())
    }

    @Test fun clearsAndShortInputDoNotStartIneligibleSearches() {
        assertTrue(searchCalls(reader, "  ").isEmpty())
        assertTrue(searchCalls(reader, "X".repeat(201)).isEmpty())
        assertEquals(Op.reviews_queue_list, searchCalls(reader, "🐦").single().op)
    }

    @Test fun prefixMatchesWinAndEveryKindNavigatesToItsOwnArea() {
        val rows = listOf("Read me", "Alpha", "Memento", "Metro").mapIndexed { i, name ->
            json("id" to i.toString(), "name" to name)
        }
        val matches = matchingApps(rows, "me")
        assertEquals(listOf("Memento", "Metro", "Read me"), matches.map { it.str("name") })
        assertEquals("today/2", destination(matches.first(), Op.apps_app_list))
        assertEquals("review/3", destination(rows[3], Op.reviews_queue_list))
        assertEquals("chat/1", destination(rows[1], Op.support_conversations_list))
    }

    @Test fun emptySearchIsNotTheSameAsAnOfflineOrIncompleteSearch() {
        val done = Fetch(Snapshot(json("data" to JSONArray())))
        assertFalse(noHits(emptyList(), done, listOf(done, Fetch(error = Failure(0)))))
        assertFalse(noHits(emptyList(), done, listOf(done, Fetch(error = Failure(503)))))
        assertFalse(noHits(emptyList(), done, listOf(done, Fetch(busy = true))))
        val hit = Fetch(Snapshot(json("data" to JSONArray(listOf(json("id" to "r1"))))))
        assertFalse(noHits(emptyList(), done, listOf(done, hit)))
        assertTrue(noHits(emptyList(), done, listOf(done, done)))
        assertTrue(noHits(emptyList(), null, listOf(done)))
    }
}
