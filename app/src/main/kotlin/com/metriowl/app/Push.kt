package com.metriowl.app

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.work.*
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.metriowl.core.*
import com.metriowl.designsystem.Api
import com.metriowl.support.activeConversation
import com.metriowl.widgets.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

private const val KEY = "owl-push"
private const val RECORD = "push"
private val registering = Mutex()
private val pushRecords = Any()

internal fun permitted(context: Context) =
    context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED &&
        context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()

@Composable fun PushPermission(account: Account) {
    val context = LocalContext.current
    val api = Api.current
    if (!account.push || FirebaseApp.getApps(context).isEmpty()) return
    var show by remember(account.key) { mutableStateOf(false) }
    var resumed by remember { mutableIntStateOf(0) }
    var asking by remember { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        asking = false
        show = false
        if (granted) schedule(context)
    }
    LifecycleResumeEffect(account.key) {
        resumed++
        onPauseOrDispose {}
    }
    LaunchedEffect(account.key, resumed) {
        val allowed = permitted(context)
        val asked = api.store.option("asked") == "true"
        show = !allowed && !asking && !asked
        if (allowed || asked) schedule(context)
    }
    if (show) PermissionExplanation {
        asking = true
        show = false
        api.scope.launch { api.store.setOption("asked", "true") }
        request.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}

@Composable internal fun PermissionExplanation(next: () -> Unit) {
    AlertDialog(
        onDismissRequest = {}, properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        title = { Text(tr("Notifications", "Mitteilungen")) },
        text = { Text(tr("MetriOwl can notify you of new reviews, approvals and support messages.",
            "MetriOwl kann dich über neue Reviews, Freigaben und Support-Nachrichten informieren.")) },
        confirmButton = { TextButton(next) { Text(tr("Continue", "Weiter")) } }
    )
}

private fun keystore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

fun clearPush(context: Context) {
    synchronized(pushRecords) {
        Client.get(context).store.save(RECORD, null)
        runCatching { keystore().deleteEntry(KEY) }
        if (FirebaseApp.getApps(context).isNotEmpty()) FirebaseMessaging.getInstance().deleteToken()
    }
}

private suspend fun register(context: Context, a: Account) = registering.withLock {
    val api = Client.get(context)
    val saved = api.store.load(RECORD)?.takeIf { it.str("account") == a.key }
    if (api.state.value != a) return@withLock
    if (!a.push || FirebaseApp.getApps(context).isEmpty() || !permitted(context)) {
        if (saved != null && !a.demo) {
            api.write(a, Call(Op.devices_self_push_delete), refresh = false)
            synchronized(pushRecords) { if (api.state.value == a) clearPush(context) }
        }
        return@withLock
    }
    val rawToken = suspendCancellableCoroutine<String?> { cont ->
        FirebaseMessaging.getInstance().token.addOnCompleteListener { cont.resume(if (it.isSuccessful) it.result else null) }
    } ?: throw Failure(0)
    val topics = widgetTopics(context, a)
    val registration = pushRegistrationId(a, rawToken, topics)
    val public = synchronized(pushRecords) {
        if (api.state.value != a) return@withLock
        val store = keystore()
        if (store.containsAlias(KEY) && saved?.str("registration") == registration) return@withLock
        val point = if (store.containsAlias(KEY)) store.getCertificate(KEY).publicKey else
            KeyPairGenerator.getInstance("EC", "AndroidKeyStore").run {
                initialize(KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_AGREE_KEY)
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1")).build())
                generateKeyPair().public
            }
        PushCrypto.point(point as ECPublicKey).b64()
    }
    val auth = saved?.takeIf { it.str("public") == public && it.str("registration").isNotEmpty() }
        ?.str("auth")?.takeIf(String::isNotBlank) ?: bytes(16).b64()
    val push = a.device.obj("push")
    val relay = origin(push.str("relay"))
    registerTarget(relay, context.packageName, push.str("senderKey"), rawToken, public, auth, topics,
        address = { api.relay(relay, it) },
        attach = { body ->
            api.write(a, Call(Op.devices_self_push_set), body, refresh = false, beforeSend = {
                if (!permitted(context) || api.state.value != a) throw Failure(403)
            })
        })
    synchronized(pushRecords) {
        if (api.state.value == a) api.store.save(RECORD, json("registration" to registration,
            "auth" to auth, "public" to public, "account" to a.key))
    }
}

fun schedule(context: Context, revoke: Boolean = false) {
    val manager = WorkManager.getInstance(context)
    val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
    manager.enqueueUniqueWork(if (revoke) "revoke" else "update", ExistingWorkPolicy.REPLACE,
        OneTimeWorkRequestBuilder<Sync>().setConstraints(online).build())
    manager.enqueueUniquePeriodicWork("periodic", ExistingPeriodicWorkPolicy.KEEP,
        PeriodicWorkRequestBuilder<Sync>(30, TimeUnit.MINUTES).setConstraints(online).build())
    if (revoke) Client.get(context).scope.launch { refreshWidgets(context, fetch = false) }
}

class Sync(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val api = Client.get(applicationContext)
        api.start()
        val revoked = api.revoke()
        var retry = false
        api.state.value?.let {
            try {
                api.sync(it)
                api.state.value?.let { fresh -> register(applicationContext, fresh) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                retry = true
            }
        }
        refreshWidgets(applicationContext)
        if (!revoked || retry && runAttemptCount < 3) Result.retry() else Result.success()
    }
}

class Alerts : FirebaseMessagingService() {
    override fun onNewToken(token: String) { schedule(this) }

    override fun onMessageReceived(message: RemoteMessage) {
        val api = Client.get(this)
        runBlocking(Dispatchers.IO) {
            api.start()
            val account = api.state.value ?: return@runBlocking
            if (!account.push) return@runBlocking
            if (message.data["k"] == "signal") {
                if (account.has("refresh-signals")) schedule(this@Alerts)
                return@runBlocking
            }
            if (message.data["k"] != "alert" || !permitted(this@Alerts)) return@runBlocking
            val saved = api.store.load(RECORD) ?: return@runBlocking
            if (saved.str("account") != account.key) return@runBlocking
            val data = runCatching {
                val key = keystore().getKey(KEY, null) as java.security.PrivateKey
                val clear = PushCrypto.decrypt(message.data["e"].orEmpty(), saved.str("public").unbase(), key,
                    saved.str("auth").unbase()) ?: return@runCatching null
                JSONObject(clear).takeIf { it.optInt("v") == 1 }
            }.getOrNull()
            if (data == null) {
                synchronized(pushRecords) {
                    if (api.state.value == account && api.store.load(RECORD)?.str("registration") == saved.str("registration")) {
                        api.store.save(RECORD, saved.put("registration", ""))
                    }
                }
                schedule(this@Alerts)
            }
            api.revision.update { it + 1 }
            if (activeConversation.isNotBlank() && data?.safeId("conversationId") == activeConversation) return@runBlocking
            if (api.state.value != account) return@runBlocking
            // The count on the app icon follows the instance while the app is closed, unless switched off here.
            val number = data?.notificationBadge()?.let { if (api.store.option("badge:" + account.key) != "false") it else 0 }
            post(this@Alerts, account, data, number = number)
            if (data != null && data.str("type") == "approval_required" && data.safeId("reviewId").isNotEmpty() &&
                account.admin && account.can("reviews:publish") && account.can("reviews:read")) {
                enqueueAction(this@Alerts, api, account, "preview", data)
            }
        }
    }
}
