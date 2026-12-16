package com.metriowl.core

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RegistrationTest {
    private val relay = "https://relay.example"

    @Test fun conflictGetsFreshAddressesWithoutDisclosingSecrets() = runBlocking {
        val requests = mutableListOf<JSONObject>()
        val submissions = mutableListOf<JSONObject>()
        registerTarget(relay, "fixture", "sender", "test-token", "public", "private", setOf("reviews", "rating"),
            address = {
                requests += it
                json("url" to "$relay/v1/push/${requests.size}")
            }, attach = {
                submissions += it
                if (submissions.size == 1) throw Failure(409)
            })
        assertEquals(listOf("alert", "signal", "alert", "signal"), requests.map { it.str("kind") })
        requests.forEach {
            assertEquals(setOf("platform", "kind", "token", "app", "senderKey"), it.keys().asSequence().toSet())
        }
        assertEquals("$relay/v1/push/3", submissions.last().str("endpoint"))
        assertEquals("$relay/v1/push/4", submissions.last().str("signalEndpoint"))
        assertEquals(setOf("rating", "reviews"), submissions.last().strings("signalTopics"))
        assertTrue(submissions.none { it.has("token") })
    }

    @Test fun noWidgetMeansNoSignalAndNoCrossOriginAddress() = runBlocking {
        var count = 0
        registerTarget(relay, "app", "sender", "sample", "public", "auth", emptySet(),
            address = { count++; json("url" to "$relay/v1/push/sample") },
            attach = { assertFalse(it.has("signalEndpoint")); assertFalse(it.has("signalTopics")) })
        assertEquals(1, count)
        val failure = runCatching {
            registerTarget(relay, "app", "sender", "sample", "public", "auth", emptySet(),
                address = { json("url" to "https://relay.example.other.example/v1/push/sample") },
                attach = { fail("Unexpected registration") })
        }.exceptionOrNull()
        assertEquals(502, (failure as Failure).status)
    }
}
