package com.metriowl.core

import kotlinx.coroutines.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap

/** Protocol-level tests: no Android, real accounts, secrets or non-loopback connections. */
class SessionTest {
    @get:Rule val server = MockWebServer()
    private val memory = Memory()
    private val api = Client(memory)
    private val home = Call(Op.home_summary_get)

    private suspend fun start(): Account {
        memory.save("session", json(
            "site" to server.url("/").toString().trimEnd('/'), "refresh" to "fixture",
            "device" to json("id" to "test-device", "workspace" to json("id" to "sample")),
            "rights" to JSONArray(listOf("reviews:read", "sales:financial")), "checked" to System.currentTimeMillis()
        ))
        api.start()
        server.enqueue(MockResponse().setBody("""{"access_token":"one","refresh_token":"two","expires_in":3600}"""))
        return api.state.value!!
    }

    @Test fun concurrentRefreshRotatesOnlyOnce() = runBlocking {
        val a = start()
        repeat(6) { server.enqueue(MockResponse().setBody("""{"data":{}}""")) }
        List(6) { index -> async { api.read(a, home.copy(args = mapOf("app_id" to "app-$index"))) } }.awaitAll()
        assertEquals(7, server.requestCount)
        assertEquals("/api/oauth/token", server.takeRequest().path)
        repeat(6) { assertEquals("Bearer one", server.takeRequest().getHeader("Authorization")) }
        assertEquals("two", memory.load("session")!!.str("refresh"))
        assertFalse(memory.load("session")!!.has("access_token"))
    }

    @Test fun launchAnimationIsOnUntilSwitchedOffAndStaysOff() = runBlocking {
        api.start()
        assertTrue(api.launchAnimation.value)
        api.setLaunchAnimation(false)
        withTimeout(5_000) { while (memory.option("launchAnimation") != "false") delay(10) }
        val restarted = Client(memory)
        restarted.start()
        assertFalse(restarted.launchAnimation.value)
    }

    @Test fun storeCountryCodesBecomeNames() {
        val before = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.GERMANY)
            assertEquals("Deutschland", country("DEU"))
            assertEquals("Österreich", country("AT"))
        } finally { java.util.Locale.setDefault(before) }
        assertEquals("", country(""))
        assertEquals("??", country("??"))
        assertEquals("XQZ", country("XQZ"))
    }

    @Test fun cacheFirstThenEtag() = runBlocking {
        val a = start()
        memory.write(a.key, home.path, Snapshot(json("data" to json("rating" to 4)), tag = "v1"))
        val local = api.cached(a, home)!!
        assertEquals(4, local.data.optInt("rating"))
        assertEquals(0, server.requestCount)
        server.enqueue(MockResponse().setResponseCode(304))
        val fresh = api.read(a, home, local)
        server.takeRequest()
        assertEquals("v1", server.takeRequest().getHeader("If-None-Match"))
        assertFalse(fresh.cached)
        assertEquals(4, fresh.data.optInt("rating"))
        server.enqueue(MockResponse().setBody("""{"data":{"rating":5}}"""))
        api.read(a, home, fresh)
        assertEquals(5, api.cached(a, home)!!.data.optInt("rating"))
    }

    @Test fun withdrawalCannotExposeOlderMoney() = runBlocking {
        val a = start()
        memory.write(a.key, home.path, Snapshot(json("data" to json("earnings" to 3))))
        server.enqueue(MockResponse().setBody("""{"data":{"effective":["reviews:read"]}}"""))
        api.sync(a)
        val current = api.state.value!!
        assertFalse(current.finance)
        assertNull(api.cached(current, home))
        assertEquals(403, (runCatching { api.cached(a, home) }.exceptionOrNull() as Failure).status)
    }

    @Test fun revokedPermissionReplacesAnInFlightFinancialResponse() = runBlocking {
        val a = start()
        server.enqueue(MockResponse().setBody("""{"data":{"earnings":123}}""")
            .setBodyDelay(650, java.util.concurrent.TimeUnit.MILLISECONDS))
        server.enqueue(MockResponse().setBody("""{"data":{"effective":["reviews:read"]}}"""))
        server.enqueue(MockResponse().setBody("""{"data":{"count":5}}"""))
        val obsolete = async { runCatching { api.read(a, home) } }
        withTimeout(3_000) { while (server.requestCount < 2) delay(5) }
        api.sync(a)
        val viewer = api.state.value!!
        assertFalse(viewer.finance)
        assertEquals(5, api.read(viewer, home).data.optInt("count"))
        assertEquals(403, (obsolete.await().exceptionOrNull() as Failure).status)
        val persisted = api.cached(viewer, home)!!.data
        assertEquals(5, persisted.optInt("count"))
        assertFalse(persisted.has("earnings"))
    }

    @Test fun unauthorizedDeletesEverything() = runBlocking {
        val a = start()
        memory.write(a.key, home.path, Snapshot(json("data" to 42)))
        memory.setOption("filters:" + a.key, "mine")
        server.enqueue(MockResponse().setResponseCode(401))
        assertEquals(401, (runCatching { api.read(a, home) }.exceptionOrNull() as Failure).status)
        assertNull(api.state.value)
        assertNull(memory.load("session"))
        assertNull(memory.read(a.key, home.path))
        assertEquals("", memory.option("filters:" + a.key))
        assertTrue(api.signedOut.value)
    }

    @Test fun offlineLogoutIsImmediateAndReplayed() = runBlocking {
        val a = start()
        api.keepDraft(a, "test-review", "sample")
        api.logout()
        assertNull(api.state.value)
        assertTrue(memory.records.isEmpty())
        assertNull(memory.load("session"))
        assertEquals(0, server.requestCount)
        server.enqueue(MockResponse().setResponseCode(204))
        assertTrue(api.revoke())
        assertNull(memory.load("revocations"))
        assertEquals(2, server.requestCount)
        server.takeRequest()
        assertEquals("DELETE", server.takeRequest().method)
    }

    @Test fun retryKeepsIdempotencyKeyButNewWriteDoesNot() = runBlocking {
        val a = start()
        val call = Call(Op.reviews_review_claim, "fixture")
        for (status in listOf(503, 200, 200)) server.enqueue(MockResponse().setResponseCode(status).setBody("{}"))
        runCatching { api.write(a, call) }
        api.write(a, call)
        api.write(a, call)
        server.takeRequest()
        val keys = List(3) { server.takeRequest().getHeader("Idempotency-Key") }
        assertNotNull(keys[0])
        assertEquals(keys[0], keys[1])
        assertNotEquals(keys[1], keys[2])
    }

    @Test fun concurrentConsumersShareOneHomeRequest() = runBlocking {
        val a = start()
        server.enqueue(MockResponse().setBody("""{"data":{"count":3}}""").setBodyDelay(200, java.util.concurrent.TimeUnit.MILLISECONDS))
        val values = List(6) { async { api.read(a, home).data.optInt("count") } }.awaitAll()
        assertEquals(List(6) { 3 }, values)
        assertEquals(2, server.requestCount) // token plus home, not six home calls
    }

    @Test fun newerRevisionKeepsNewCacheWhenSlowReadFinishesLast() = runBlocking {
        val a = start()
        server.enqueue(MockResponse().setBody("""{"data":{"count":1}}""").setBodyDelay(350, java.util.concurrent.TimeUnit.MILLISECONDS))
        server.enqueue(MockResponse().setBody("""{"data":{"count":2}}"""))
        val older = async { api.read(a, home) }
        withTimeout(3_000) { while (server.requestCount < 2) delay(5) }
        api.revision.value++
        assertEquals(2, api.read(a, home).data.optInt("count"))
        older.await()
        assertEquals(2, api.cached(a, home)?.data?.optInt("count"))
    }

    @Test fun throttledActionRechecksAuthorizationAndReusesKey() = runBlocking {
        val a = start()
        server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "1"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
        var checks = 0
        api.write(a, Call(Op.reviews_review_claim, "fixture"), beforeSend = { checks++ })
        assertEquals(2, checks)
        server.takeRequest()
        val key = server.takeRequest().getHeader("Idempotency-Key")
        assertNotNull(key)
        assertEquals(key, server.takeRequest().getHeader("Idempotency-Key"))
    }

    @Test fun codeIsUsedOnceAndSessionIsAccountScoped() = runBlocking {
        val site = server.url("/").toString().trimEnd('/')
        memory.save("authorization", json("site" to site, "created" to System.currentTimeMillis(),
            "meta" to json("demo" to true), "state" to "challenge", "verifier" to "proof"))
        server.enqueue(MockResponse().setBody("""{"access_token":"one","refresh_token":"two","expires_in":3600}"""))
        server.enqueue(MockResponse().setBody("""{"data":{"id":"session","user":{"id":"operator","role":"editor"},"workspace":{"name":"Sample","id":"sample"}}}"""))
        server.enqueue(MockResponse().setBody("""{"data":{"effective":["reviews:read","support:read"]}}"""))
        val callback = "$CALLBACK?state=challenge&code=sample"
        api.complete(callback)
        api.complete(callback)
        val a = api.state.value!!
        assertEquals("Sample", a.name)
        assertTrue(a.demo)
        assertTrue(a.support)
        assertFalse(a.finance)
        assertFalse(a.push)
        assertNull(memory.load("authorization"))
        assertEquals("two", memory.load("session")?.str("refresh"))
        assertEquals(3, server.requestCount)
        val token = server.takeRequest()
        assertTrue(token.body.readUtf8().contains("code_verifier=proof"))
        repeat(2) { assertEquals("Bearer one", server.takeRequest().getHeader("Authorization")) }
    }

    @Test fun declinedLoginClearsOnlyTheMatchingAttempt() = runBlocking {
        memory.save("authorization", json("site" to "https://team.example", "created" to System.currentTimeMillis(),
            "state" to "valid", "verifier" to "proof"))
        api.complete("$CALLBACK?state=other&error=access_denied")
        assertNotNull(memory.load("authorization"))
        api.complete("$CALLBACK?state=valid&error=access_denied")
        assertNull(memory.load("authorization"))
        assertEquals(0, server.requestCount)
    }

    @Test fun rejectedEditStartsFreshWhileDeadlineRetryIsStable() = runBlocking {
        val a = start()
        val call = Call(Op.reviews_review_claim, "fixture")
        for (status in listOf(409, 422, 200)) server.enqueue(MockResponse().setResponseCode(status).setBody("{}"))
        repeat(3) { runCatching { api.write(a, call) } }
        server.takeRequest()
        val keys = List(3) { server.takeRequest().getHeader("Idempotency-Key") }
        assertEquals(3, keys.distinct().size)
    }

    private class Memory : LocalData {
        val records = ConcurrentHashMap<Pair<String, String>, Snapshot>()
        private val files = mutableMapOf<String, JSONObject>()
        private val options = mutableMapOf<String, String>()
        override fun save(name: String, data: JSONObject?) {
            if (data == null) files.remove(name) else files[name] = JSONObject(data.toString())
        }
        override fun load(name: String) = files[name]?.let { JSONObject(it.toString()) }
        override fun write(account: String, key: String, value: Snapshot) { records[account to key] = value }
        override fun read(account: String, key: String) = records[account to key]?.copy(cached = true)
        override fun clear() { records.clear() }
        override fun remove(account: String, key: String) { records.remove(account to key) }
        override suspend fun option(name: String) = options[name].orEmpty()
        override suspend fun setOption(name: String, value: String) { options[name] = value }
        override suspend fun clearOptions(account: String) { options.keys.removeAll { account in it } }
    }
}
