package com.metriowl.core

import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.spec.*
import java.util.concurrent.TimeUnit

class ProtocolTest {
    @Test fun origins() {
        assertEquals("https://team.example", origin(" team.example/ "))
        assertEquals("https://team.example", connectLink("https://metriowl.com/connect#https%3A%2F%2Fteam.example"))
        for (bad in listOf("http://x", "https://u@x", "https://x#a", "https://x?a", "https://x/..", "https://x/admin"))
            assertThrows(Failure::class.java) { origin(bad) }
        assertNull(connectLink("https://other.example/connect#https://team.example"))
        assertNull(connectLink("https://metriowl.com/connect#http://team.example"))
    }

    @Test fun capabilities() {
        val meta = json("service" to "metriowl", "apiLevel" to 7, "capabilities" to JSONArray(listOf("device-sign-in","new")))
        assertSame(meta, validateMeta(meta))
        assertThrows(Failure::class.java) { validateMeta(meta.put("capabilities", JSONArray())) }
        assertThrows(Failure::class.java) { validateMeta(meta.put("service", "unrelated")) }
    }

    @Test fun pkce() {
        val login = Login("https://test.example")
        assertFalse(login.authorize(emptyMap()).contains(login.verifier))
        assertTrue(login.authorize(emptyMap()).contains(login.verifier.digest()))
        val url = "$CALLBACK?state=${login.state}&code=abc"
        assertEquals(login.verifier, login.exchange(url)?.get("code_verifier"))
        assertNull(login.exchange("$url&state=123"))
        assertNull(login.exchange("$CALLBACK?state=wrong&code=abc"))
        assertNull(login.exchange(url.replace("callback", "callback/")))
        assertNull(login.exchange("$url&error=access_denied"))
    }

    @Test fun routes() {
        assertEquals(77, Op.entries.size)
        assertThrows(IllegalArgumentException::class.java) { Call(Op.reviews_review_get, "../").path }
        assertThrows(IllegalArgumentException::class.java) { Call(Op.meta_get, args = mapOf("other" to "x")).path }
        assertTrue(Call(Op.reviews_queue_list, args = mapOf("q" to "ö & ?")).path.contains("%26"))
    }

    @Test fun safeErrorsAndRequestShapes() {
        val detail = """{"error":"conflict","detail":"Review was updated elsewhere."}"""
        assertEquals("Review was updated elsewhere.", safeDetail(409, detail))
        assertNull(safeDetail(409, detail.replace("Review", "https://example.test")))
        assertNull(safeDetail(409, detail.replace("Review", "mo_app_rt_abcdef")))
        assertNull(safeDetail(500, detail))
        assertNull(safeDetail(502, "HTML gateway error"))
        Op.support_conversation_assign.validate(json("assignee_id" to null))
        Op.reviews_draft_create.validate(json("body" to "ok", "editVersion" to 2))
        for (bad in listOf(json(), json("body" to null), json("body" to 123), json("body" to "ok", "bad" to 7))) {
            assertThrows(Failure::class.java) { Op.reviews_draft_create.validate(bad) }
        }
        assertEquals("/api/v1/insights/overview?app_id=sample&locale=$language",
            Call(Op.insights_overview_get, args = mapOf("app_id" to "sample")).path)
    }

    @Test fun transport() {
        MockWebServer().use { server ->
            val site = server.url("/").toString().trimEnd('/')
            val net = Transport()
            val call = Call(Op.reviews_review_claim, "abc")
            val body = json("editVersion" to 1)
            server.enqueue(MockResponse().setBody("""{"data":{"ok":true}}"""))
            assertTrue(net.api(site, call, "fixture", body, "stable").data.obj("data").optBoolean("ok"))
            val sent = server.takeRequest()
            assertEquals("Bearer fixture", sent.getHeader("Authorization"))
            assertEquals("stable", sent.getHeader("Idempotency-Key"))
            assertEquals(language, sent.getHeader("Accept-Language"))
            for (status in listOf(401, 403, 404, 409, 422, 429)) {
                server.enqueue(MockResponse().setResponseCode(status).setHeader("Retry-After", "30"))
                assertEquals(status, assertThrows(Failure::class.java) { net.api(site, call) }.status)
            }
            assertEquals(429, assertThrows(Failure::class.java) { net.api(site, call) }.status)
            assertEquals(7, server.requestCount)
            server.enqueue(MockResponse().setBody("{}").setBodyDelay(1, TimeUnit.SECONDS))
            assertEquals(408, assertThrows(Failure::class.java) { Transport(100).api(site, Call(Op.meta_get)) }.status)
        }
    }

    @Test fun mobileFixturesThroughLoopback() {
        val directory = System.getenv("METRIOWL_FIXTURES").orEmpty()
        val net = Transport()
        MockWebServer().use { server ->
            val url = server.url("/").toString().trimEnd('/')
            for (op in listOf(Op.meta_get, Op.permissions_me_get, Op.devices_self_get, Op.home_summary_get,
                Op.reviews_queue_list, Op.support_conversations_list, Op.apps_app_list)) {
                val body = if (directory.isNotEmpty()) {
                    val record = JSONObject(java.io.File(directory, "${op.name}.json").readText())
                    assertEquals(200, record.getInt("status"))
                    assertEquals(op.path, record.obj("request").str("path"))
                    record.obj("response")
                } else {
                    val data = when (op) {
                        Op.meta_get -> json("service" to "metriowl", "apiLevel" to 2,
                            "capabilities" to JSONArray(listOf("device-sign-in")))
                        Op.reviews_queue_list, Op.support_conversations_list, Op.apps_app_list -> JSONArray()
                        else -> JSONObject()
                    }
                    json("data" to data)
                }
                server.enqueue(MockResponse().setBody(body.toString()))
                val result = net.api(url, Call(op), "fixture").data
                assertTrue(op.name, result.has("data"))
                if (op == Op.meta_get) validateMeta(result.obj("data"))
                assertEquals(op.path, server.takeRequest().path?.substringBefore('?'))
            }
        }
    }

    @Test fun debugDescriptionsDoNotRevealAccountData() {
        val privateValue = "private-fixture"
        val site = "https://$privateValue.example"
        val account = Account(site, JSONObject(), json("name" to privateValue), emptySet())
        val values = listOf(account, Login(site, privateValue, privateValue),
            Call(Op.reviews_queue_list, args = mapOf("q" to privateValue)),
            Snapshot(json("content" to privateValue)))
        for (value in values) assertFalse(value.toString().contains(privateValue))
    }

    @Test fun push() {
        val vectors = JSONObject(javaClass.getResourceAsStream("/push-vectors.json")!!.bufferedReader().use { it.readText() })
        val device = vectors.obj("device")
        val params = AlgorithmParameters.getInstance("EC").run {
            init(ECGenParameterSpec("secp256r1"))
            getParameterSpec(ECParameterSpec::class.java)
        }
        val privateKey = KeyFactory.getInstance("EC").generatePrivate(
            ECPrivateKeySpec(BigInteger(1, device.str("privateKey").unbase()), params))
        fun decrypt(v: JSONObject) = PushCrypto.decrypt(v.str("body"), device.str("publicKey").unbase(),
            privateKey, device.str("authSecret").unbase())
        assertEquals(16, vectors.list("vectors").size)
        for (v in vectors.list("vectors")) assertEquals(v.str("name"), v.str("plaintext"), decrypt(v))
        for (v in vectors.list("unreadable")) assertNull(v.str("name"), decrypt(v))
    }

    @Test fun platformsAreNamedAsTheirMakersDo() {
        assertEquals("iOS", platform("IOS"))
        assertEquals("iOS", platform("ios"))
        assertEquals("Android", platform("ANDROID"))
        assertEquals("other", platform("other"))
    }
}
