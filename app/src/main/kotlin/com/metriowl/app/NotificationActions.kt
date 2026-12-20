package com.metriowl.app

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.work.*
import com.metriowl.core.*
import kotlinx.coroutines.*
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

private const val ALERT = 23
private const val EVENT = "owl.event"
private const val BADGE = "owl.badge"
private const val EXPIRY_MS = 120_000L

private fun NotificationManager.current(data: JSONObject): Notification? =
    activeNotifications.firstOrNull { it.id == ALERT && it.tag == data.notificationKey() &&
        it.notification.extras.getString(EVENT) == data.safeId("id") }?.notification

private fun channels(manager: NotificationManager) {
    val channels = listOf(
        NotificationChannel("action", tr("Action", "Handeln"), NotificationManager.IMPORTANCE_HIGH),
        NotificationChannel("info", tr("Information", "Hinweise"), NotificationManager.IMPORTANCE_DEFAULT),
        NotificationChannel("report", tr("Reports", "Berichte"), NotificationManager.IMPORTANCE_LOW)
            .apply { setSound(null, null); enableVibration(false) }
    )
    manager.createNotificationChannels(channels)
}

private fun itemForAction(data: JSONObject): JSONObject = json(
    "id" to data.safeId("id"), "type" to data.str("type"), "tag" to data.str("tag"),
    "appId" to data.safeId("appId"), "reviewId" to data.safeId("reviewId"),
    "conversationId" to data.safeId("conversationId"), "draftId" to data.safeId("draftId"),
    "editVersion" to data.optInt("editVersion", -1)
)

internal fun post(context: Context, account: Account, item: JSONObject?, error: String? = null,
                  approval: JSONObject? = null, number: Int? = null) {
    if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
    val api = Client.get(context)
    if (api.state.value != account) return
    val manager = context.getSystemService(NotificationManager::class.java)
    channels(manager)
    val data = item ?: JSONObject()
    val key = data.notificationKey()
    val channel = if (error == null) data.notificationClass() else "info"
    val chat = data.safeId("conversationId")
    val group = when {
        chat.isNotEmpty() -> "chat:" + chat
        data.safeId("appId").isNotEmpty() -> "app:" + data.safeId("appId")
        else -> channel
    }
    val tap = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java)
        .setIdentifier(account.key + ":" + key).putExtra("destination", data.notificationDestination())
        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    val hide = !account.finance && data.notificationDestination().endsWith("/sales")
    val title = when {
        item == null || error != null -> "MetriOwl"
        hide -> tr("New update", "Neue Nachricht")
        else -> item.str("title").ifBlank { "MetriOwl" }
    }
    val text = when {
        error != null -> error
        item == null -> tr("New notification from MetriOwl", "Neue Mitteilung von MetriOwl")
        hide -> tr("Check your inbox for details.", "Details im Posteingang ansehen.")
        approval != null -> item.str("body") + "\n\n" + approval.str("body")
        else -> item.str("body")
    }
    val alert = Notification.Builder(context, channel).setSmallIcon(R.drawable.owl_mark)
        .setContentTitle(title).setContentText(text).setContentIntent(tap).setAutoCancel(true)
        .setVisibility(Notification.VISIBILITY_PRIVATE).setGroup(group).setOnlyAlertOnce(approval != null)
        .setStyle(Notification.BigTextStyle().bigText(text))
        .addExtras(Bundle().apply { putString(EVENT, data.safeId("id")); putBoolean(BADGE, item != null && error == null) })
    val counted = number != null && error == null && item != null
    if (counted) alert.setNumber(number ?: 0)
    if (error == null && item != null) {
        if (chat.isNotBlank() && account.support) {
            val sender = Person.Builder().setName(title).setKey(chat).build()
            val old = manager.activeNotifications.firstOrNull { it.id == ALERT && it.tag == key }?.notification
            val previous = old?.let { Notification.Builder.recoverBuilder(context, it).style as? Notification.MessagingStyle }
            val style = previous ?: Notification.MessagingStyle(Person.Builder().setName(tr("Me","Ich")).build())
            style.addMessage(text, System.currentTimeMillis(), sender)
            alert.setStyle(style).setOnlyAlertOnce(previous != null)
        }
        // Never trust an editVersion delivered in a push packet. An approval
        // button requires both a draft snapshot and a verified edit version.
        val command = itemForAction(data).put("editVersion", approval?.optInt("editVersion", -1) ?: -1)
        if (approval != null) command.put("draftId", approval.str("draftId"))
        for (op in account.notificationActions(command)) {
            val name = when (op) {
                "reply" -> tr("Reply", "Antworten")
                "read" -> tr("Mark read", "Als gelesen markieren")
                "approve" -> tr("Approve", "Freigeben")
                else -> tr("Claim", "Übernehmen")
            }
            val intent = Intent(context, AlertAction::class.java).setAction(op)
                .setIdentifier(account.key + ":" + key + ":" + command.safeId("id"))
                .putExtra("account", account.key).putExtra("item", command.toString())
            val flags = if (op == "reply") PendingIntent.FLAG_MUTABLE else PendingIntent.FLAG_IMMUTABLE
            val pending = PendingIntent.getBroadcast(context, 0, intent, flags or PendingIntent.FLAG_UPDATE_CURRENT)
            val button = Notification.Action.Builder(null, name, pending).setAuthenticationRequired(true)
            if (op == "reply") button.addRemoteInput(RemoteInput.Builder("text").setLabel(name).build())
            alert.addAction(button.build())
        }
    }
    if (api.state.value != account || approval != null && manager.current(data) == null) return
    manager.notify(key, ALERT, alert.build())
    if (api.state.value != account) manager.cancel(key, ALERT)
    // The new notification carries the whole count from the push, the others none (as in updateBadge).
    else if (counted) manager.activeNotifications.filter {
        it.id == ALERT && it.tag != key && it.notification.extras.getBoolean(BADGE) && it.notification.number != 0
    }.forEach {
        manager.notify(it.tag, it.id, Notification.Builder.recoverBuilder(context, it.notification)
            .setNumber(0).setOnlyAlertOnce(true).build())
    }
}

class AlertAction : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val op = intent.action ?: return
        val data = runCatching { JSONObject(intent.getStringExtra("item").orEmpty()) }.getOrNull() ?: return
        val reply = if (op == "reply") RemoteInput.getResultsFromIntent(intent)?.getCharSequence("text")
            ?.toString()?.takeIf(String::isNotBlank) ?: return else ""
        val pending = goAsync()
        val api = Client.get(context)
        api.scope.launch {
            try {
                api.start()
                val a = api.state.value ?: return@launch
                if (a.key != intent.getStringExtra("account") || op !in a.notificationActions(data)) return@launch
                if (context.getSystemService(KeyguardManager::class.java).isDeviceLocked) {
                    post(context, a, data, tr("Unlock your device first.", "Zuerst das Gerät entsperren."))
                    return@launch
                }
                enqueueAction(context, api, a, op, data, reply)
            } finally { pending.finish() }
        }
    }
}

// Broadcast receivers have a short lifetime. Only pass an opaque reference to
// WorkManager; message text is in the account's encrypted vault until completion.
internal suspend fun enqueueAction(context: Context, api: Client, account: Account, op: String,
                                   item: JSONObject, reply: String = "") {
    val ref = "push-action:" + UUID.randomUUID()
    val request = OneTimeWorkRequestBuilder<AlertWork>()
        .setInputData(workDataOf("ref" to ref))
        .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST).build()
    val job = json("op" to op, "item" to item, "reply" to reply, "at" to System.currentTimeMillis())
    try {
        api.keepDraft(account, ref, job.toString())
        withContext(Dispatchers.IO) { WorkManager.getInstance(context).enqueue(request).result.get(5, TimeUnit.SECONDS) }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        runCatching { api.keepDraft(account, ref, "") }
        if (op != "preview") post(context, account, item, tr("Please try again.", "Bitte erneut versuchen."))
    }
}

class AlertWork(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val context = applicationContext
        val api = Client.get(context)
        api.start()
        val a = api.state.value ?: return@withContext Result.success()
        val ref = inputData.getString("ref") ?: return@withContext Result.failure()
        val job = runCatching { JSONObject(api.draft(a, ref)) }.getOrNull() ?: return@withContext Result.success()
        val item = job.obj("item")
        val op = job.str("op")
        val manager = context.getSystemService(NotificationManager::class.java)
        val chat = item.safeId("conversationId")
        val valid = {
            if (context.getSystemService(KeyguardManager::class.java).isDeviceLocked) throw Failure(403)
            if (System.currentTimeMillis() - job.optLong("at") !in 0L..EXPIRY_MS) throw Failure(408)
        }
        try {
            if (op == "preview") {
                if (a.admin && a.can("reviews:publish") && manager.current(item) != null) {
                    val review = api.read(a, Call(Op.reviews_review_get, item.safeId("reviewId"))).data
                    approvalFor(item, review)?.let { post(context, a, item, approval = it) }
                }
                return@withContext Result.success()
            }
            valid()
            if (op !in a.notificationActions(item)) throw Failure(403)
            when (op) {
                "claim" -> api.claimIfFree(a, item.safeId("reviewId"), valid)
                "approve" -> api.write(a, Call(Op.reviews_approval_approve, item.safeId("draftId")),
                    json("editVersion" to item.optInt("editVersion")), beforeSend = valid)
                "read" -> api.write(a, Call(Op.support_conversation_read, chat), beforeSend = valid)
                "reply" -> {
                    val body = job.str("reply")
                    if (body.isBlank() || body.length > 8000) throw Failure(422)
                    api.write(a, Call(Op.support_reply_send, chat),
                        json("body" to body, "status" to "waiting_for_user"), beforeSend = valid)
                    // A read receipt failing after a successful send must not
                    // invite the user to send the same message a second time.
                    if (a.has("support-read-state")) {
                        try { api.write(a, Call(Op.support_conversation_read, chat)) }
                        catch (_: Failure) {
                            post(context, a, item, tr("Reply sent. Could not mark as read.",
                                "Antwort gesendet. Markieren als gelesen fehlgeschlagen."))
                            return@withContext Result.success()
                        }
                    }
                }
                "assign" -> {
                    val thread = api.read(a, Call(Op.support_conversation_get, chat)).data
                    if (thread.safeId("id") != chat || !thread.has("assigneeId") ||
                        thread.str("assigneeId").isNotBlank()) throw Failure(409)
                    api.write(a, Call(Op.support_conversation_assign, chat), json("assignee_id" to a.user.safeId("id")),
                        beforeSend = valid)
                }
                else -> return@withContext Result.failure()
            }
            if (manager.current(item) != null) manager.cancel(item.notificationKey(), ALERT)
            if (a.can("notifications:write") && item.safeId("id").isNotEmpty()) {
                runCatching { api.write(a, Call(Op.notifications_inbox_read, item.safeId("id"))) }
            }
            schedule(context)
        } catch (e: Failure) {
            if (op != "preview") post(context, a, item, e.label())
        } finally {
            withContext(NonCancellable) { runCatching { api.keepDraft(a, ref, "") } }
        }
        Result.success()
    }
}

// Not all launchers support numbers. Update existing notifications, never
// fabricate alerts for a count or remove unrelated errors and neutral fallbacks.
suspend fun updateBadge(context: Context, api: Client, account: Account, count: Int, unread: Int = count) {
    if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
    val enabled = api.store.option("badge:" + account.key) != "false"
    val inboxEnabled = try {
        api.cached(account, Call(Op.notifications_inbox_summary_get))?.data?.optBoolean("inboxEnabled", true) != false
    } catch (_: Failure) { return }
    if (api.state.value != account) return
    val manager = context.getSystemService(NotificationManager::class.java)
    var remaining = if (enabled) count else 0
    manager.activeNotifications.filter { it.id == ALERT && it.notification.extras.getBoolean(BADGE) }
        .sortedByDescending { it.notification.channelId == "action" }.forEach { status ->
            if (api.state.value != account) return
            if (unread == 0 && inboxEnabled) {
                manager.cancel(status.tag, status.id)
            } else {
                val value = remaining
                remaining = 0
                if (status.notification.number != value) {
                    val changed = Notification.Builder.recoverBuilder(context, status.notification)
                        .setNumber(value).setOnlyAlertOnce(true).build()
                    manager.notify(status.tag, status.id, changed)
                }
            }
        }
}
