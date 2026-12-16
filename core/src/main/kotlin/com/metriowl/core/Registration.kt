package com.metriowl.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * Only a platform token, public app id and the sender's public key go to the
 * configured relay. The auth secret and device key go to the instance only.
 */
suspend fun registerTarget(
    relay: String, app: String, senderKey: String, token: String,
    publicKey: String, auth: String, topics: Set<String>,
    address: suspend (JSONObject) -> JSONObject,
    attach: suspend (JSONObject) -> Unit
) {
    val endpoint = origin(relay)
    suspend fun obtain(kind: String): String {
        val registration = json("platform" to "android", "app" to app, "token" to token,
            "senderKey" to senderKey, "kind" to kind)
        val url = address(registration).str("url")
        if (!url.startsWith("$endpoint/v1/push/") || !url.removePrefix("$endpoint/v1/push/")
                .matches(Regex("[a-zA-Z0-9._-]+")) || url.endsWith("/..") || url.endsWith("/.")) throw Failure(502)
        return url
    }
    repeat(2) { attempt ->
        val body = json("endpoint" to obtain("alert"), "p256dh" to publicKey, "auth" to auth)
        if (topics.isNotEmpty()) body.put("signalEndpoint", obtain("signal")).put("signalTopics", JSONArray(topics.sorted()))
        try {
            attach(body)
            return
        } catch (e: Failure) {
            if (e.status != 409 || attempt > 0) throw e
        }
    }
}
