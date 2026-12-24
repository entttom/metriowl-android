package com.metriowl.core

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.InterruptedIOException
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

fun json(vararg entries: Pair<String, Any?>) = JSONObject().apply {
    entries.forEach { (k, v) -> put(k, v ?: JSONObject.NULL) }
}
fun JSONObject.str(key: String) = if (isNull(key)) "" else optString(key)
fun JSONObject.obj(key: String) = optJSONObject(key) ?: JSONObject()
fun JSONObject.list(key: String = "data") = optJSONArray(key).let { a ->
    (0 until (a?.length() ?: 0)).mapNotNull { a?.optJSONObject(it) }
}
fun JSONObject.strings(key: String): Set<String> = optJSONArray(key).let { a ->
    (0 until (a?.length() ?: 0)).mapNotNull { a?.optString(it) }.toSet()
}
val language get() = if (Locale.getDefault().language == "de") "de" else "en"
fun tr(en: String, de: String) = if (language == "de") de else en
/** Name of a country in the language of the app. The stores send two- or three-letter codes ("DE", "DEU"). */
fun country(code: String): String {
    val iso2 = if (code.length == 3) Locale.getISOCountries().firstOrNull {
        runCatching { Locale.Builder().setRegion(it).build().isO3Country }.getOrNull() == code
    } else code.takeIf { code.matches(Regex("[A-Za-z]{2}")) }
    if (iso2 == null) return code
    return Locale.Builder().setRegion(iso2).build().getDisplayCountry(Locale.forLanguageTag(language)).ifBlank { code }
}
/** The API names platforms in lower case ("ios"); older servers in upper case. */
fun platform(code: String) = when (code.lowercase(Locale.ROOT)) {
    "ios" -> "iOS"
    "ipados" -> "iPadOS"
    "macos" -> "macOS"
    "android" -> "Android"
    else -> code
}
fun bytes(n: Int) = ByteArray(n).also { SecureRandom().nextBytes(it) }
fun ByteArray.b64(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(this)
fun String.unbase(): ByteArray = Base64.getUrlDecoder().decode(this)
fun String.digest() = MessageDigest.getInstance("SHA-256").digest(toByteArray()).b64()
fun form(params: Map<String, String>) = params.entries.joinToString("&") {
    URLEncoder.encode(it.key, "UTF-8") + "=" + URLEncoder.encode(it.value, "UTF-8")
}

class Failure(val status: Int, val retrySeconds: Long = 0, private val detail: String? = null) : IOException() {
    val offline get() = status == 0 || status == 408
    fun label() = detail ?: when (status) {
        -5 -> tr("Install a web browser to sign in.", "Zum Anmelden bitte einen Browser installieren.")
        -4 -> tr("The certificate isn't valid.", "Das Zertifikat ist ungültig.")
        -3 -> tr("This server needs MetriOwl 1.0 or later with mobile sign-in enabled.",
            "Der Server braucht MetriOwl ab 1.0 mit aktivierter mobiler Anmeldung.")
        -2 -> tr("That's not a MetriOwl instance.", "Das ist keine MetriOwl-Instanz.")
        -1 -> tr("Enter an HTTPS address without a path.", "HTTPS-Adresse ohne Pfad eingeben.")
        0 -> tr("Can't reach the server.", "Server nicht erreichbar.")
        401 -> tr("Sign in again.", "Bitte erneut anmelden.")
        403 -> tr("Permission denied.", "Keine Berechtigung.")
        404 -> tr("Item not found.", "Eintrag nicht gefunden.")
        408 -> tr("The connection timed out.", "Zeitüberschreitung.")
        409 -> tr("Changed elsewhere. Refresh first.", "Anderswo geändert. Bitte aktualisieren.")
        413 -> tr("This file is too large. Choose a smaller image.", "Die Datei ist zu groß. Bitte ein kleineres Bild wählen.")
        422 -> tr("Check your input.", "Bitte Eingabe prüfen.")
        429 -> tr("Try again in $retrySeconds s.", "In $retrySeconds s erneut versuchen.")
        502, 503 -> tr("Service unavailable. Try again later.", "Dienst nicht verfügbar. Bitte später erneut versuchen.")
        else -> tr("That didn't work. Please try again.", "Das hat nicht geklappt. Bitte erneut versuchen.")
    }
}

/** Only a short, localized, public API error detail. Never surface HTML, technical dumps, URLs or token-like data. */
internal fun safeDetail(status: Int, raw: String): String? {
    if (status !in setOf(409, 422, 502, 503)) return null
    val error = runCatching { JSONObject(raw) }.getOrNull() ?: return null
    if (!error.str("error").matches(Regex("[a-z_]{2,64}"))) return null
    val text = (error.opt("detail") as? String)?.trim() ?: return null
    if (text.length !in 3..240 || ' ' !in text) return null
    if (Regex("""[<>@\{\}\\]|[\p{Cntrl}]|://|mo_app_|(?i:bearer|password|token|exception|stacktrace)|[\w-]{32,}""").containsMatchIn(text)) return null
    return text
}

fun origin(input: String): String {
    val raw = input.trim()
    val uri = runCatching { URI(if ("://" in raw) raw else "https://$raw") }.getOrNull()
    val url = uri?.toString()?.toHttpUrlOrNull()
    if (uri == null || url == null || !url.isHttps || uri.rawUserInfo != null ||
        uri.rawQuery != null || uri.rawFragment != null || uri.rawPath !in setOf("", "/") ||
        uri.rawAuthority.isNullOrBlank() || '@' in uri.rawAuthority) throw Failure(-1)
    return url.toString().removeSuffix("/")
}

fun connectLink(link: String): String? = runCatching {
    val uri = URI(link)
    require(uri.scheme == "https" && uri.rawAuthority == "metriowl.com" && uri.rawPath == "/connect" && uri.rawQuery == null)
    origin(uri.fragment)
}.getOrNull()

fun validateMeta(data: JSONObject): JSONObject {
    if (data.str("service") != "metriowl") throw Failure(-2)
    if (data.optInt("apiLevel") < 1 || "device-sign-in" !in data.strings("capabilities")) throw Failure(-3)
    return data
}

const val CALLBACK = "com.metriowl.app:/oauth/callback"
const val CLIENT = "metriowl-android"
const val DEMO = "https://demo.metriowl.com"

data class Login(val site: String, val state: String = bytes(32).b64(), val verifier: String = bytes(48).b64()) {
    fun authorize(device: Map<String, String>) = "$site/oauth/authorize?" + form(device + mapOf(
        "response_type" to "code", "client_id" to CLIENT, "redirect_uri" to CALLBACK,
        "code_challenge" to verifier.digest(), "code_challenge_method" to "S256",
        "state" to state, "resource" to "$site/api/v1", "device_platform" to "android", "locale" to language
    ))

    override fun toString() = "Login(redacted)"

    fun denied(callback: String): Boolean {
        if (callback.substringBefore('?') != CALLBACK || '#' in callback) return false
        val fields = callback.substringAfter('?', "").split('&').groupBy { it.substringBefore('=') }
        return fields["state"]?.singleOrNull() == "state=$state" && fields["error"]?.size == 1 && "code" !in fields
    }

    fun exchange(callback: String): Map<String, String>? {
        if (callback.substringBefore('?') != CALLBACK || '#' in callback) return null
        val pairs = callback.substringAfter('?', "").split('&').map {
            it.substringBefore('=') to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8")
        }
        val fields = pairs.toMap()
        if (pairs.size != fields.size || fields["state"] != state || fields["code"].isNullOrEmpty() || "error" in fields) return null
        return mapOf("grant_type" to "authorization_code", "client_id" to CLIENT, "redirect_uri" to CALLBACK,
            "code_verifier" to verifier, "code" to fields.getValue("code"))
    }
}

data class Call(
    val op: Op,
    val id: String = "",
    val args: Map<String, String> = emptyMap(),
    val draft: String = ""
) {
    override fun toString() = "Call(${op.name})"

    val path: String get() {
        val ids = listOf(id, draft).iterator()
        val path = Regex("\\{\\w+\\}").replace(op.path) {
            ids.next().also { value -> require(value.matches(Regex("[A-Za-z0-9_-]+"))) }
        }
        require(args.keys.all { it in op.query.split(" ") })
        val params = if ("locale" in op.query.split(' ') && "locale" !in args) args + ("locale" to language) else args
        val query = form(params.filterValues { it.isNotBlank() }.toSortedMap())
        return if (query.isEmpty()) path else "$path?$query"
    }
}

data class Reply(val data: JSONObject, val etag: String?, val unchanged: Boolean = false)

class Transport(timeoutMillis: Long = 20_000) {
    private val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).callTimeout(timeoutMillis, TimeUnit.MILLISECONDS).build()
    private val reads = http.newBuilder().retryOnConnectionFailure(true).build()
    private val limits = mutableMapOf<String, Long>()

    fun api(site: String, call: Call, token: String = "", body: JSONObject? = null,
            key: String = UUID.randomUUID().toString(), tag: String? = null): Reply {
        if (call.op.method != "GET") call.op.validate(body)
        return request(site + call.path, call.op.method, token, body?.toString(), key, tag)
    }

    fun token(site: String, fields: Map<String, String>) =
        request("$site/api/oauth/token", "POST", payload = form(fields), type = "application/x-www-form-urlencoded").data

    fun relay(site: String, body: JSONObject): JSONObject =
        request(origin(site) + "/v1/addresses", "POST", payload = body.toString()).data

    fun upload(site: String, token: String, jpeg: ByteArray, key: String) =
        request(site + Op.support_attachment_upload.path, "POST", token, key = key, type = "image/jpeg", upload = jpeg).data.obj("data")

    fun attachment(site: String, id: String, token: String): ByteArray {
        var result = byteArrayOf()
        request(site + Call(Op.support_attachment_download, id).path, "GET", token, binary = { result = it })
        return result
    }

    private fun request(url: String, method: String, token: String = "", payload: String? = null,
                        key: String = "", tag: String? = null, type: String = "application/json",
                        upload: ByteArray? = null, binary: ((ByteArray) -> Unit)? = null): Reply {
        val endpoint = url.substringBefore('?')
        val wait = synchronized(limits) { limits[endpoint] ?: 0 } - System.currentTimeMillis()
        if (wait > 0) throw Failure(429, (wait + 999) / 1000)
        val body = if (upload != null) upload.toRequestBody(type.toMediaType())
                   else if (method == "GET" || (method == "DELETE" && payload == null)) null
                   else (payload ?: "{}").toRequestBody(type.toMediaType())
        val req = Request.Builder().url(url).method(method, body).header("Accept-Language", language)
        if (token.isNotEmpty()) req.header("Authorization", "Bearer $token")
        if (method != "GET" && key.isNotEmpty()) req.header("Idempotency-Key", key)
        if (tag != null) req.header("If-None-Match", tag)
        try {
            (if (method == "GET") reads else http).newCall(req.build()).execute().use { r ->
                if (r.code == 304) return Reply(JSONObject(), tag, true)
                if (r.code == 429) {
                    val value = r.header("Retry-After")
                    val seconds = (value?.toLongOrNull() ?: runCatching {
                        ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond() -
                            System.currentTimeMillis() / 1000
                    }.getOrDefault(60)).coerceIn(1, 86_400)
                    synchronized(limits) { limits[endpoint] = System.currentTimeMillis() + seconds * 1000 }
                    throw Failure(429, seconds)
                }
                if (!r.isSuccessful) throw Failure(r.code, detail = safeDetail(r.code, r.peekBody(4096).string()))
                val src = r.body?.source() ?: throw Failure(502)
                if (src.request(12_000_001)) throw Failure(413)
                val data = if (binary != null) {
                    binary(src.readByteArray())
                    JSONObject()
                } else {
                    val text = src.readUtf8()
                    if (text.isBlank()) JSONObject() else runCatching { JSONObject(text) }.getOrElse { throw Failure(502) }
                }
                return Reply(data, r.header("ETag"))
            }
        } catch (e: Failure) { throw e }
        catch (_: SSLException) { throw Failure(-4) }
        catch (_: InterruptedIOException) { throw Failure(408) }
        catch (_: IOException) { throw Failure(0) }
    }
}
