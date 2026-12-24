package com.metriowl.core

import android.app.NotificationManager
import android.content.Context
import android.os.Build
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.util.UUID

data class Account(val site: String, val meta: JSONObject, val device: JSONObject, val rights: Set<String>) {
    override fun toString() = "Account(redacted)"
    val user = device.obj("user")
    val name = device.obj("workspace").str("name")
    // Include the device session so requests that finish after a new login cannot leak into it.
    val key = listOf(site, device.obj("workspace").str("id"), user.str("id"), device.str("id")).joinToString("|").digest()
    val demo = site == DEMO || meta.optBoolean("demo")
    val admin = user.str("role") == "admin"
    fun has(feature: String) = feature in meta.strings("capabilities")
    fun can(permission: String) = permission in rights
    val support = can("support:read")
    val finance = can("sales:financial")
    val push = !demo && has("device-push") && device.obj("push").optBoolean("available")
}

data class Snapshot(val json: JSONObject, val at: Long = System.currentTimeMillis(),
                    val tag: String? = null, val cached: Boolean = false) {
    override fun toString() = "Snapshot(at=$at, cached=$cached)"
    val data get() = json.obj("data")
    val rows get() = json.list()
    val cursor get() = json.str("nextCursor").ifBlank { json.obj("meta").str("nextCursor") }
}

private fun JSONObject.account() = Account(str("site"), obj("meta"), obj("device"), strings("rights"))
private const val SESSION = "session"
private const val PENDING = "authorization"

class Client(val store: LocalData, private val net: Transport = Transport(),
                                  private val clearNotifications: () -> Unit = {}) {
    companion object {
        @Volatile private var instance: Client? = null
        fun get(context: Context): Client = instance ?: synchronized(this) {
            val app = context.applicationContext
            instance ?: Client(Store(app)) {
                app.getSystemService(NotificationManager::class.java).cancelAll()
            }.also { instance = it }
        }
    }

    val state = MutableStateFlow<Account?>(null)
    val revision = MutableStateFlow(0)
    val signedOut = MutableStateFlow(false)
    val theme = MutableStateFlow("")
    val shareUsage = MutableStateFlow(false)
    /** The switch in the settings, on by default; read at the next cold start. */
    val launchAnimation = MutableStateFlow(true)

    fun setLaunchAnimation(enabled: Boolean) {
        launchAnimation.value = enabled
        scope.launch { store.setOption("launchAnimation", launchAnimation.value.toString()) }
    }

    fun setSharing(enabled: Boolean) {
        shareUsage.value = enabled
        scope.launch { store.setOption("analytics", shareUsage.value.toString()) }
    }
    val ready = MutableStateFlow(false)
    val lock = MutableStateFlow(-1)
    val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val gate = Mutex()
    private var access = ""
    private var expires = 0L
    private var initialized = false
    var onLogout: () -> Unit = {}
    var onRightsChanged: suspend () -> Unit = {}

    // Do not block logout or unrelated actions while a foreground request is throttled.
    private suspend fun <T> throttled(block: suspend () -> T): T {
        while (true) {
            currentCoroutineContext().ensureActive()
            try { return block() } catch (failure: Failure) {
                if (failure.status != 429) throw failure
                delay(failure.retrySeconds.coerceAtLeast(1) * 1000)
            }
        }
    }

    suspend fun start() = withContext(Dispatchers.IO) {
        gate.withLock {
            if (initialized) return@withLock
            theme.value = store.option("theme")
            shareUsage.value = store.option("analytics") != "false"
            launchAnimation.value = store.option("launchAnimation") != "false"
            lock.value = store.option("lock").toIntOrNull() ?: -1
            state.value = store.load(SESSION)?.account()
            initialized = true
            ready.value = true
        }
    }

    suspend fun check(address: String) = withContext(Dispatchers.IO) {
        val site = origin(address)
        try {
            throttled { validateMeta(net.api(site, Call(Op.meta_get)).data.obj("data")) }
        } catch (e: Failure) {
            if (e.status == 404) throw Failure(-3)
            if (e.status in listOf(301, 302, 307, 308, 502)) throw Failure(-2)
            throw e
        }
    }

    suspend fun begin(site: String, meta: JSONObject): String = withContext(Dispatchers.IO) {
        val login = Login(origin(site))
        gate.withLock {
            if (state.value != null) throw Failure(409)
            store.save(PENDING, json("site" to login.site, "meta" to validateMeta(meta), "state" to login.state,
                "verifier" to login.verifier, "created" to System.currentTimeMillis()))
        }
        login.authorize(mapOf("device_model" to Build.MODEL, "device_name" to Build.MODEL,
            "os_version" to "Android ${Build.VERSION.RELEASE}", "app_version" to "1.0.0"))
    }

    suspend fun cancelLogin(state: String) = withContext(Dispatchers.IO) {
        gate.withLock {
            if (store.load(PENDING)?.str("state") == state) store.save(PENDING, null)
        }
    }

    suspend fun complete(url: String) = withContext(Dispatchers.IO) {
        gate.withLock {
            if (state.value != null) return@withLock
            val pending = store.load(PENDING) ?: return@withLock
            if (System.currentTimeMillis() - pending.optLong("created") !in 0..900_000L) {
                store.save(PENDING, null)
                return@withLock
            }
            val login = Login(pending.str("site"), pending.str("state"), pending.str("verifier"))
            if (login.denied(url)) {
                store.save(PENDING, null)
                return@withLock
            }
            val grant = runCatching { login.exchange(url) }.getOrNull() ?: return@withLock
            store.save(PENDING, null)
            val token = net.token(login.site, grant)
            val accessToken = token.str("access_token")
            if (accessToken.isEmpty() || token.str("refresh_token").isEmpty()) throw Failure(401)
            val device = net.api(login.site, Call(Op.devices_self_get), accessToken).data.obj("data")
            val rights = net.api(login.site, Call(Op.permissions_me_get), accessToken).data.obj("data").optJSONArray("effective")
            if (device.str("id").isBlank() || device.obj("user").str("id").isBlank() ||
                device.obj("workspace").str("id").isBlank() || rights == null) throw Failure(502)
            val session = json("site" to login.site, "meta" to pending.obj("meta"), "device" to device,
                "rights" to rights, "checked" to System.currentTimeMillis())
            saveToken(session, token)
            signedOut.value = false
            state.value = session.account()
        }
    }

    private fun saveToken(session: JSONObject, token: JSONObject) {
        if (token.str("refresh_token").isBlank() || token.str("access_token").isBlank()) throw Failure(401)
        store.save(SESSION, session.put("refresh", token.str("refresh_token")))
        access = token.str("access_token")
        expires = System.currentTimeMillis() + token.optLong("expires_in", 3600) * 1000
    }

    private fun rotate(session: JSONObject) = net.token(session.str("site"), mapOf(
        "grant_type" to "refresh_token", "client_id" to CLIENT, "refresh_token" to session.str("refresh")
    ))

    // Activities, widgets, the FCM service and WorkManager share the default process.
    private suspend fun token(account: Account): String = gate.withLock {
        requireCurrent(account)
        if (expires < System.currentTimeMillis() + 60_000) {
            val session = store.load(SESSION) ?: throw Failure(401)
            try {
                saveToken(session, rotate(session))
            } catch (error: Failure) {
                if (error.status == 400 || error.status == 401) {
                    wipe(true)
                    throw Failure(401)
                }
                throw error
            }
        }
        access
    }

    private fun requireCurrent(a: Account) {
        val current = state.value ?: throw Failure(403)
        if (current.key != a.key || current.rights != a.rights || current.meta != a.meta) throw Failure(403)
    }

    private suspend fun <T> signed(account: Account, block: (String) -> T): T {
        val used = token(account)
        try {
            return block(used).also { requireCurrent(account) }
        } catch (error: Failure) {
            if (error.status == 401) gate.withLock {
                if (state.value?.key == account.key && access == used) wipe(true)
            }
            throw error
        }
    }

    private suspend fun wipe(expired: Boolean) {
        val old = state.value
        access = ""
        expires = 0
        signedOut.value = expired
        state.value = null
        store.save(SESSION, null)
        store.save(PENDING, null)
        store.clear()
        old?.let { store.clearOptions(it.key) }
        clearNotifications()
        onLogout()
    }

    suspend fun logout() = withContext(Dispatchers.IO) {
        gate.withLock {
            val session = store.load(SESSION) ?: return@withLock
            val queue = store.load("revocations") ?: JSONObject()
            // Keep only the minimal encrypted revocation ticket; no user or workspace data.
            queue.put(session.account().key, json("site" to session.str("site"), "refresh" to session.str("refresh")))
            store.save("revocations", queue)
            wipe(false)
        }
    }

    private val revoking = Mutex()
    suspend fun revoke(): Boolean = withContext(Dispatchers.IO) {
        revoking.withLock {
            val queue = store.load("revocations") ?: return@withLock true
            for (id in queue.keys().asSequence().toList()) {
                val ticket = queue.obj(id)
                try {
                    val token = rotate(ticket)
                    ticket.put("refresh", token.str("refresh_token"))
                    gate.withLock {
                        store.load("revocations")?.let { store.save("revocations", it.put(id, ticket)) }
                    }
                    net.api(ticket.str("site"), Call(Op.devices_self_sign_out), token.str("access_token"))
                } catch (e: Failure) {
                    if (e.status !in listOf(400, 401, 404)) return@withLock false
                }
                gate.withLock {
                    store.load("revocations")?.let {
                        it.remove(id)
                        store.save("revocations", it.takeIf { data -> data.length() > 0 })
                    }
                }
            }
            true
        }
    }

    private val checking = Mutex()

    suspend fun sync(account: Account) = withContext(Dispatchers.IO) {
        checking.withLock { refreshAccount(account) }
    }

    private suspend fun refreshAccount(account: Account) {
        val rights = signed(account) { net.api(account.site, Call(Op.permissions_me_get), it).data.obj("data") }
        val changed = account.rights != rights.strings("effective")
        // A slow or unreachable metadata endpoint must not delay applying a permission withdrawal.
        if (changed) {
            gate.withLock {
                requireCurrent(account)
                val session = store.load(SESSION) ?: throw Failure(401)
                store.clear()
                if (account.finance && "sales:financial" !in rights.strings("effective")) {
                    store.setOption("amounts:" + account.key, "false")
                }
                session.put("rights", rights.optJSONArray("effective") ?: org.json.JSONArray())
                store.save(SESSION, session)
                clearNotifications()
                state.value = session.account()
            }
            onRightsChanged()
            return
        }
        val checked = store.load(SESSION)?.optLong("checked") ?: 0L
        val daily = System.currentTimeMillis() - checked !in 0L until 86_400_000L
        val localeChanged = account.device.has("locale") && account.device.str("locale") != language
        if (!daily && !localeChanged) return
        val meta = if (daily) check(account.site) else account.meta
        val device = signed(account) { net.api(account.site, Call(Op.devices_self_get), it).data.obj("data") }
        if (device.str("id") != account.device.str("id")) throw Failure(403)
        if (device.str("locale") != language || device.str("appVersion") != "1.0.0") {
            val update = json("locale" to language, "appVersion" to "1.0.0")
            write(account, Call(Op.devices_self_update), update, refresh = false)
            device.put("locale", language).put("appVersion", "1.0.0")
        }
        gate.withLock {
            requireCurrent(account)
            val session = store.load(SESSION) ?: throw Failure(401)
            session.put("device", device).put("meta", meta)
            if (daily) session.put("checked", System.currentTimeMillis())
            store.save(SESSION, session)
            state.value = session.account()
        }
    }

    suspend fun cached(a: Account, call: Call) = withContext(Dispatchers.IO) {
        gate.withLock { requireCurrent(a); store.read(a.key, call.path) }
    }

    // Concurrent subscribers to the same API resource share a single request; a new revision
    // (e.g. immediately after a write) is a new request and wins even if its predecessor finishes last.
    private data class Resource(val account: Account, val path: String)
    private class Read(val revision: Int, val task: Deferred<Snapshot>) { var observers = 0 }
    private val inFlight = mutableMapOf<Resource, Read>()

    suspend fun read(a: Account, call: Call, old: Snapshot? = null): Snapshot = withContext(Dispatchers.IO) {
        require(call.op.method == "GET")
        requireCurrent(a)
        // Do not join an older request after permissions or capabilities changed mid-flight.
        val id = Resource(a, call.path)
        val generation = revision.value
        val request = synchronized(inFlight) {
            val previous = inFlight[id]?.takeIf { it.revision == generation && !it.task.isCompleted }
            val current = previous ?: Read(generation, scope.async(start = CoroutineStart.LAZY) {
                readOnce(a, call, old, id)
            }).also { inFlight[id] = it }
            current.observers++
            current
        }
        try {
            request.task.await().also { requireCurrent(a) }
        } finally {
            // A last subscriber leaving during Retry-After should not trigger hours of background retries.
            synchronized(inFlight) {
                if (--request.observers == 0) {
                    if (inFlight[id] === request) inFlight.remove(id)
                    request.task.cancel()
                }
            }
        }
    }

    private suspend fun readOnce(a: Account, call: Call, old: Snapshot?, id: Resource): Snapshot {
        val job = currentCoroutineContext().job
        fun latest() = synchronized(inFlight) { inFlight[id]?.task === job }
        val path = call.path
        val response = try {
            throttled {
                if (!latest()) throw CancellationException()
                signed(a) { net.api(a.site, call, it, tag = old?.tag) }
            }
        } catch (e: Failure) {
            if (e.status in listOf(403, 404)) gate.withLock {
                if (state.value == a && latest()) store.remove(a.key, path)
            }
            throw e
        }
        val result = Snapshot(if (response.unchanged && old != null) old.json else response.data, tag = response.etag)
        gate.withLock {
            requireCurrent(a)
            if (latest() && call.args["q"].isNullOrEmpty()) store.write(a.key, path, result)
        }
        return result
    }

    // Persist the key, not the outgoing message. A retry of the same logical write after
    // a timeout reuses it; a subsequent intentional identical write gets a new key.
    private val writing = Mutex()
    suspend fun write(a: Account, call: Call, body: JSONObject? = null, refresh: Boolean = true,
                      beforeSend: () -> Unit = {}): JSONObject =
        withContext(Dispatchers.IO) {
            throttled { writing.withLock {
                require(call.op.method != "GET")
                val hash = "write:" + ("${call.op}${call.path}$body").digest()
                val key = gate.withLock {
                    requireCurrent(a)
                    store.read(a.key, hash)?.json?.str("id") ?: UUID.randomUUID().toString().also {
                        store.write(a.key, hash, Snapshot(json("id" to it)))
                    }
                }
                val result = try {
                    signed(a) {
                        beforeSend()
                        net.api(a.site, call, it, body, key).data.obj("data")
                    }
                } catch (failure: Failure) {
                    // A rejected edit was not applied. The next intentional attempt may no
                    // longer conflict; on an ambiguous transport failure preserve the key.
                    if (failure.status in setOf(400, 403, 404, 409, 413, 422)) store.remove(a.key, hash)
                    throw failure
                }
                store.remove(a.key, hash)
                if (refresh) revision.update { it + 1 }
                result
            } }
        }

    suspend fun upload(a: Account, jpeg: ByteArray) = withContext(Dispatchers.IO) {
        require(jpeg.size <= 8_000_000)
        val key = UUID.randomUUID().toString()
        throttled { signed(a) { net.upload(a.site, it, jpeg, key) } }
    }

    suspend fun picture(a: Account, id: String) = withContext(Dispatchers.IO) {
        signed(a) { net.attachment(a.site, id, it) }
    }

    suspend fun draft(a: Account, id: String): String = withContext(Dispatchers.IO) {
        gate.withLock { requireCurrent(a); store.read(a.key, "draft:$id")?.json?.str("body").orEmpty() }
    }

    suspend fun keepDraft(a: Account, id: String, value: String) = withContext(Dispatchers.IO) {
        gate.withLock {
            requireCurrent(a)
            if (value.isBlank()) store.remove(a.key, "draft:$id")
            else store.write(a.key, "draft:$id", Snapshot(json("body" to value)))
        }
    }

    suspend fun relay(site: String, item: JSONObject) = withContext(Dispatchers.IO) { net.relay(site, item) }
}
