package com.metriowl.settings

import androidx.compose.foundation.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import com.metriowl.core.*
import com.metriowl.designsystem.*
import kotlinx.coroutines.*
import org.json.JSONObject
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Intent
import android.provider.Settings as SystemSettings
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler


@Composable private fun Toggle(text: String, on: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(value = on, enabled = enabled, role = Role.Switch, onValueChange = change)
        .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f).padding(end = 12.dp))
        Switch(on, null, enabled = enabled)
    }
}

@Composable fun AccountScreen(logout: () -> Unit, vendorAvailable: Boolean) {
    val a = Session.current
    val api = Api.current
    val go = Navigate.current
    val context = LocalContext.current
    val browser = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    val theme by api.theme.collectAsState()
    val lock by api.lock.collectAsState()
    var signOut by remember { mutableStateOf(false) }
    var amounts by remember { mutableStateOf(false) }
    val analytics by api.shareUsage.collectAsState()
    val launchAnimation by api.launchAnimation.collectAsState()
    LaunchedEffect(a.key) {
        amounts = api.store.option("amounts:" + a.key) == "true"
    }
    Page(tr("Account","Konto")) {
        Panel {
            Heading(a.user.str("displayName"))
            Text(a.name)
            Sub(a.site)
            Sub(when (a.user.str("role")) {
                "admin" -> tr("Administrator", "Administrator")
                "editor" -> tr("Editor", "Bearbeiter")
                "viewer" -> tr("Viewer", "Betrachter")
                else -> tr("Team member", "Teammitglied")
            })
        }
        Panel {
            Heading(tr("Display", "Darstellung"))
            ChoiceRow(tr("Appearance", "Erscheinung"), theme, mapOf("" to tr("Automatic","Automatisch"),
                "light" to tr("Light","Hell"), "dark" to tr("Dark","Dunkel"))) { value ->
                scope.launch { api.store.setOption("theme", value); api.theme.value = value }
            }
            Toggle(tr("Launch animation", "Startanimation"), launchAnimation) { api.setLaunchAnimation(it) }
        }
        Panel {
            Heading(tr("Privacy", "Datenschutz"))
            if (context.getSystemService(KeyguardManager::class.java).isDeviceSecure) {
                ChoiceRow(tr("App lock", "App-Sperre"), lock.toString(), mapOf("-1" to tr("Off","Aus"), "0" to tr("Immediately","Sofort"),
                    "1" to "1 min", "5" to "5 min", "15" to "15 min")) { value ->
                    scope.launch { api.store.setOption("lock", value); api.lock.value = value.toInt() }
                }
            } else Sub(tr("Set a device passcode to enable app lock.", "Für die App-Sperre zuerst einen Gerätecode einrichten."))
            if (a.finance) Toggle(tr("Show amounts in widgets on the lock screen", "Beträge in Widgets am Sperrbildschirm zeigen"), amounts) {
                amounts = it
                scope.launch { api.store.setOption("amounts:" + a.key, it.toString()); api.revision.value++ }
            }
            if (vendorAvailable) Toggle(tr("Share usage statistics", "Nutzungsstatistik teilen"), analytics) {
                api.setSharing(it)
            }
        }
        Panel {
            if (a.can("notifications:read")) LinkRow(tr("Notification settings", "Mitteilungseinstellungen")) { go("notifications") }
            LinkRow(tr("Help & feedback","Hilfe und Feedback")) { go("feedback") }
            if (a.admin) LinkRow(tr("Manage workspace in browser", "Arbeitsbereich im Web verwalten"), external = true) {
                browser.openUri(a.site + "/settings")
            }
            LinkRow(tr("Open in browser","Im Web öffnen"), external = true) { browser.openUri(a.site) }
        }
        OutlinedButton({ signOut = true }, Modifier.fillMaxWidth(),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
            Text(tr("Sign out", "Abmelden"))
        }
        if (signOut) AlertDialog(onDismissRequest = { signOut = false },
            title = { Text(tr("Sign out?", "Abmelden?")) },
            text = { Text(tr("This deletes local workspace data and drafts. Sign out before connecting another account.",
                "Lokale Arbeitsdaten und Entwürfe werden gelöscht. Für ein anderes Konto zuerst abmelden.")) },
            confirmButton = { TextButton({ signOut = false; logout() }) { Text(tr("Sign out", "Abmelden")) } },
            dismissButton = { TextButton({ signOut = false }) { Text(tr("Cancel","Abbrechen")) } })
    }
}

private val clockFormat = Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9]")

internal fun quietPatch(start: String, end: String, zone: String): JSONObject? {
    if (!start.matches(clockFormat) || !end.matches(clockFormat) || zone.isBlank() || zone.length > 100) return null
    return json("quietStart" to start, "quietEnd" to end, "timezone" to zone.trim())
}

internal fun mutePatch(muted: Set<String>, appId: String, mute: Boolean): JSONObject {
    val update = if (mute) muted + appId else muted - appId
    return json("mutedAppIds" to org.json.JSONArray(update.sorted()))
}

internal fun cellPatch(cell: JSONObject, enabled: Boolean): JSONObject {
    val change = json("type" to cell.str("type"), "channel" to cell.str("channel"), "enabled" to enabled)
    return json("matrix" to org.json.JSONArray().put(change))
}

private fun eventLabel(type: String) = when (type) {
    "new_review" -> tr("New review", "Neues Review")
    "assigned" -> tr("Assignment", "Zuweisung")
    "mention" -> tr("Mention", "Erwähnung")
    "draft_ready" -> tr("Draft ready", "Entwurf fertig")
    "publish_error" -> tr("Publishing failed", "Veröffentlichung fehlgeschlagen")
    "approval_required" -> tr("Approval needed", "Freigabe nötig")
    "sla_warning" -> tr("Deadline approaching", "Frist läuft ab")
    "sla_breach" -> tr("Deadline exceeded", "Frist überschritten")
    "trend_alert" -> tr("Trend alert", "Trendwarnung")
    "escalation" -> tr("Escalation", "Eskalation")
    "sales_alert" -> tr("Sales alert", "Umsatzwarnung")
    "report" -> tr("Report", "Bericht")
    "source_error" -> tr("Data source error", "Fehler der Datenquelle")
    "support_message" -> tr("Support message", "Support-Nachricht")
    else -> type.replace('_', ' ')
}

@Composable fun Notifications(pushConfigured: Boolean = true) {
    val a = Session.current
    val api = Api.current
    val run = action()
    val context = LocalContext.current
    val data = fetch(Call(Op.notifications_settings_get))
    val settings = data.data
    val scope = rememberCoroutineScope()
    var badge by remember(a.key) { mutableStateOf(true) }
    var permitted by remember { mutableStateOf(false) }
    androidx.lifecycle.compose.LifecycleResumeEffect(context) {
        permitted = context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
        onPauseOrDispose {}
    }
    LaunchedEffect(a.key) { badge = api.store.option("badge:" + a.key) != "false" }
    val writable = data.writable && a.can("notifications:write")
    fun save(body: JSONObject) { run { api.write(a, Call(Op.notifications_settings_update), body) } }
    Page(tr("Notification settings", "Mitteilungseinstellungen")) {
        Panel {
            Heading(tr("This device", "Dieses Gerät"))
            Toggle(tr("Action count on app icon", "Offene Aktionen am App-Symbol"), badge) {
                badge = it
                scope.launch { api.store.setOption("badge:" + a.key, it.toString()); api.revision.value++ }
            }
            when {
                a.demo -> Sub(tr("The demo sends no notifications.", "Die Demo sendet keine Mitteilungen."))
                !a.push -> Sub(tr("Device push is unavailable on this server.", "Geräte-Push ist auf diesem Server nicht verfügbar."))
                !pushConfigured -> Sub(tr("This build has no Firebase configuration. The inbox still works.",
                    "Dieser Build hat keine Firebase-Konfiguration. Der Posteingang funktioniert trotzdem."))
                else -> {
                    if (!permitted) Text(tr("Notifications are off on this device.", "Mitteilungen sind auf diesem Gerät deaktiviert."))
                    OutlinedButton({ context.startActivity(Intent(SystemSettings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(SystemSettings.EXTRA_APP_PACKAGE, context.packageName)) }) { Text(tr("System settings","Systemeinstellungen")) }
                }
            }
        }
        Status(data)
        if (data.value == null) return@Page
        val channels = linkedMapOf("push" to "Push", "web" to tr("Web inbox", "Web-Posteingang"),
            "email" to tr("Email", "E-Mail"), "telegram" to "Telegram")
        Panel {
            Heading(tr("All devices", "Alle Geräte"))
            for ((id, name) in channels) {
                val field = id + "Enabled"
                val linked = id != "telegram" || settings.optBoolean("telegramLinked")
                Toggle(name, settings.optBoolean(field), writable && (linked || settings.optBoolean(field))) {
                    save(json(field to it))
                }
            }
            if (!settings.optBoolean("telegramLinked")) Sub(tr("Link Telegram on the web to enable it.",
                "Zum Aktivieren zuerst Telegram im Web verknüpfen."))
        }
        Panel {
            Toggle(tr("Quiet hours","Ruhezeiten"), settings.optBoolean("quietHoursEnabled"), writable) {
                save(json("quietHoursEnabled" to it))
            }
            if (settings.optBoolean("quietHoursEnabled")) {
                var start by rememberSaveable(settings.str("quietStart")) { mutableStateOf(settings.str("quietStart")) }
                var end by rememberSaveable(settings.str("quietEnd")) { mutableStateOf(settings.str("quietEnd")) }
                var zone by rememberSaveable(settings.str("timezone")) { mutableStateOf(settings.str("timezone")) }
                OutlinedTextField(start, { start = it }, singleLine = true, enabled = writable,
                    isError = !start.matches(clockFormat), label = { Text(tr("From","Von") + " HH:mm") })
                OutlinedTextField(end, { end = it }, singleLine = true, enabled = writable,
                    isError = !end.matches(clockFormat), label = { Text(tr("To","Bis") + " HH:mm") })
                OutlinedTextField(zone, { zone = it }, singleLine = true, enabled = writable,
                    label = { Text(tr("Time zone", "Zeitzone")) }, placeholder = { Text("Europe/Vienna") })
                val patch = quietPatch(start, end, zone)
                TextButton({ patch?.let(::save) }, enabled = writable && patch != null) { Text(tr("Save","Speichern")) }
                Toggle(tr("Allow critical alerts", "Dringende Hinweise zulassen"), settings.optBoolean("criticalBypassQuietHours"), writable) {
                    save(json("criticalBypassQuietHours" to it))
                }
            }
        }
        Panel {
            Heading(tr("Events by channel", "Ereignisse je Kanal"))
            var selected by rememberSaveable { mutableStateOf("push") }
            ChoiceRow(tr("Channel", "Kanal"), selected, channels) { selected = it }
            for (row in settings.list("matrix").filter { it.str("channel") == selected }) {
                Toggle(eventLabel(row.str("type")), row.optBoolean("enabled"), writable) { save(cellPatch(row, it)) }
            }
        }
        Panel {
            Heading(tr("Muted apps", "Stumme Apps"))
            val apps = appChoices().filterKeys { it.isNotBlank() }
            val muted = settings.strings("mutedAppIds")
            if (apps.isEmpty()) Sub(tr("No apps available.", "Keine Apps verfügbar."))
            for ((id, name) in apps) {
                Toggle(name, id in muted, writable && (id in muted || muted.size < 500)) { save(mutePatch(muted, id, it)) }
            }
        }
    }
}

fun target(item: JSONObject): String = item.notificationDestination()

@Composable fun NotificationInbox() {
    val a = Session.current
    val api = Api.current
    val go = Navigate.current
    val run = action()
    val cursors = remember(a.key) { mutableStateListOf("") }
    var filter by rememberSaveable { mutableStateOf("") }
    var unread by rememberSaveable { mutableStateOf(false) }
    val page = fetch(Call(Op.notifications_inbox_list, args = mapOf("cursor" to cursors.last(), "class" to filter,
        "unread" to if (unread) "true" else "")))
    val writable = page.writable && a.can("notifications:write")
    fun reset() { while (cursors.size > 1) cursors.removeAt(cursors.lastIndex) }
    Page(tr("Notifications", "Mitteilungen")) {
        Actions {
            FilterChip(unread, { unread = !unread; reset() }, { Text(tr("Unread only", "Nur ungelesene")) })
            Choice(tr("Priority", "Priorität"), filter, linkedMapOf("" to tr("All","Alle"),
                "action" to tr("Action","Handeln"), "info" to tr("Information","Hinweise"),
                "report" to tr("Reports","Berichte"))) { filter = it; reset() }
        }
        Actions {
            InlineButton(tr("Mark all as read", "Alle als gelesen markieren"), writable, Icons.Default.Check) {
                run { api.write(a, Call(Op.notifications_inbox_read_all)); reset() }
            }
            InlineButton(tr("Settings","Einstellungen"), icon = Icons.Default.Settings) { go("notifications") }
        }
        Status(page)
        if (page.value != null && page.rows.isEmpty()) Empty(tr("No notifications.", "Keine Mitteilungen."))
        for (item in page.rows) {
            val read = item.optBoolean("read")
            val route = target(item)
            val canMark = !read && writable && item.safeId("id").isNotEmpty()
            val mark = { run { api.write(a, Call(Op.notifications_inbox_read, item.str("id"))); if (unread) reset() } }
            Panel({
                if (canMark && route == "inbox") mark()
                if (route != "inbox") {
                    if (canMark) api.scope.launch { runCatching { api.write(a, Call(Op.notifications_inbox_read, item.str("id"))) } }
                    go(route)
                }
            }) {
                TitleRow(item.str("title"), eventTime(item.str("createdAt")), if (read) FontWeight.Medium else FontWeight.Bold)
                Preview(item.inboxText(), 4)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        Pills {
                            if (!read) Pill(tr("Unread", "Ungelesen"), Tone.Accent)
                            Pill(eventLabel(item.str("type")))
                        }
                    }
                    if (canMark) IconButton(mark) { Icon(Icons.Default.Check, tr("Mark as read", "Als gelesen markieren")) }
                }
            }
        }
        Actions {
            if (cursors.size > 1) OutlinedButton({ cursors.removeAt(cursors.lastIndex) }) { Text(tr("Previous","Zurück")) }
            val next = page.value?.cursor.orEmpty()
            if (next.isNotEmpty() && next !in cursors) OutlinedButton({ cursors.add(next) }) { Text(tr("Next","Weiter")) }
        }
    }
}
