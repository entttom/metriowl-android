package com.metriowl.designsystem

import com.metriowl.core.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class FeatureListsTest {
    @Test fun serverOrderIsPreservedAcrossOverlappingPages() {
        val pages = WorkPages(listOf(json("id" to "z"), json("id" to "x")), setOf("cursor-1"), "cursor-1")
        val merged = pages.with(listOf(json("id" to "x"), json("id" to "a"), json("id" to "")))
        assertEquals(listOf("z", "x", "a"), merged.map { it.str("id") })
        assertFalse(pages.next("cursor-1"))
        assertFalse(pages.next(""))
        assertTrue(pages.next("cursor-2"))
    }

    @Test fun keyboardNavigationIsBoundedAndSessionSpecific() {
        fun account(id: String) = Account("https://team.example", json(), json("id" to id), emptySet())
        val first = account("one")
        val neighbors = WorkNeighbors("chat")
        neighbors.rememberIds(first, listOf(json("id" to "a"), json("id" to "b")))
        assertNull(neighbors.neighbor(account("other"), "a", 1))
        assertNull(neighbors.neighbor(first, "absent", 1))
        assertEquals("b", neighbors.neighbor(first, "a", 1))
        assertEquals("a", neighbors.neighbor(first, "b", -1))
        assertNull(neighbors.neighbor(first, "a", -1))
        assertNull(neighbors.neighbor(first, "b", 1))
    }

    @Test fun draftRestoresAndSerializesRapidEditsBeforeClear() = runBlocking {
        val sent = mutableListOf<String>()
        val draft = EditorText(this) { text -> yield(); sent += text }
        draft.change("not ready")
        draft.restore { "existing" }
        assertEquals("existing", draft.value)
        draft.change("first")
        yield()
        draft.change("edited")
        draft.change("")
        coroutineContext.job.children.toList().joinAll()
        assertEquals("", sent.last())
        assertFalse(draft.failed)
    }

    @Test fun storageFailureDoesNotEraseTypedTextOrAnUnreadOldDraft() = runBlocking {
        val draft = EditorText(this) { throw Failure(403) }
        draft.restore { throw Failure(403) }
        assertFalse(draft.ready)
        assertTrue(draft.failed)
        val current = EditorText(this) { throw Failure(403) }
        current.restore { "" }
        current.change("unsaved")
        coroutineContext.job.children.toList().joinAll()
        assertEquals("unsaved", current.value)
        assertTrue(current.failed)
    }
}
