package com.metriowl.widgets

import android.app.KeyguardManager
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.hardware.biometrics.BiometricManager.Authenticators.*
import android.hardware.biometrics.BiometricPrompt
import android.os.Bundle
import android.os.CancellationSignal
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.metriowl.core.*
import com.metriowl.designsystem.*
import kotlinx.coroutines.launch

internal suspend fun appOptions(read: suspend (Call) -> Snapshot?): Map<String, String> {
    val result = linkedMapOf<String, String>()
    val seen = mutableSetOf<String>()
    var cursor = ""
    do {
        val page = read(Call(Op.apps_app_list, args = mapOf("enabled" to "true", "limit" to "100", "cursor" to cursor))) ?: break
        for (row in page.rows) {
            val id = row.safeId("id").ifBlank { row.safeId("appId") }
            if (id.isNotBlank()) result[id] = row.str("name").ifBlank { id }
        }
        cursor = page.cursor
    } while (cursor.isNotBlank() && seen.add(cursor))
    return result
}

internal suspend fun cachedAppName(api: Client, account: Account, app: String): String {
    val label = try { appOptions { api.cached(account, it) }[app] } catch (_: Failure) { null }
    return label ?: tr("One app", "Eine App")
}

internal fun cardFor(receiver: String) = when (receiver) {
    SalesReceiver::class.java.name -> Card.Sales
    RatingReceiver::class.java.name -> Card.Rating
    OpenReceiver::class.java.name -> Card.Open
    TodayReceiver::class.java.name -> Card.Today
    else -> null
}

/** Settings page of one placed widget; reachable again through the system's widget editing. */
class Configure : ComponentActivity() {
    private val prompt = CancellationSignal()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED)
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val provider = AppWidgetManager.getInstance(this).getAppWidgetInfo(id)?.provider
        val card = provider?.takeIf { it.packageName == packageName }?.let { cardFor(it.className) }
        if (card == null) {
            finish()
            return
        }
        val api = Client.get(this)
        lifecycleScope.launch {
            api.start()
            if (api.lock.value >= 0 && api.state.value != null) {
                window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                BiometricPrompt.Builder(this@Configure).setTitle(tr("Unlock MetriOwl", "MetriOwl entsperren"))
                    .setAllowedAuthenticators(BIOMETRIC_STRONG or DEVICE_CREDENTIAL).build()
                    .authenticate(prompt, mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) { choose(api, id, card) }
                        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) { finish() }
                    })
            } else choose(api, id, card)
        }
    }

    override fun onDestroy() {
        prompt.cancel()
        super.onDestroy()
    }

    private fun choose(api: Client, id: Int, card: Card) {
        val owner = api.state.value?.key
        setContent {
            val a by api.state.collectAsState()
            val active = a?.takeIf { it.key == owner }
            var rows by remember(active) { mutableStateOf<Map<String, String>?>(null) }
            var failed by remember(active) { mutableStateOf(false) }
            var attempt by remember { mutableIntStateOf(0) }
            var initial by remember(active) { mutableStateOf<WidgetSettings?>(null) }
            LaunchedEffect(active) {
                if (active != null) initial = widgetSettings(api.store, pref(active, id))
            }
            LaunchedEffect(active, attempt) {
                if (active == null) return@LaunchedEffect
                if (!active.can("apps:read")) { rows = emptyMap(); return@LaunchedEffect }
                failed = false
                try { rows = appOptions { api.read(active, it) } }
                catch (_: Failure) { failed = true }
            }
            OwlTheme(api.theme.value) {
                Surface(Modifier.fillMaxSize()) {
                    Box(Modifier.safeDrawingPadding()) {
                        val start = initial
                        if (active == null) Page(tr("Widget settings", "Widget-Einstellungen")) {
                            Text(tr("Sign in first.", "Zuerst anmelden."))
                        } else if (start == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                        else WidgetSettingsForm(card, start, active, rows, failed, retry = { attempt++ }) { chosen ->
                            lifecycleScope.launch {
                                if (api.state.value != active || getSystemService(KeyguardManager::class.java).isDeviceLocked) {
                                    finish()
                                    return@launch
                                }
                                saveWidgetSettings(api.store, pref(active, id), chosen)
                                // Reconfiguration is not guaranteed to send an onUpdate.
                                refreshWidgets(applicationContext, fetch = false)
                                widgetsChanged?.invoke(applicationContext)
                                setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
                                finish()
                            }
                        }
                    }
                }
            }
        }
    }
}

fun widgetTitle(card: Card) = when (card) {
    Card.Sales -> tr("Sales widget", "Widget „Umsatz“")
    Card.Rating -> tr("Rating widget", "Widget „Bewertung“")
    Card.Open -> tr("Open widget", "Widget „Offen“")
    Card.Today -> tr("Today widget", "Widget „Heute“")
}

/**
 * The settings of one widget kind. [apps] are the apps the person may see (null while loading); a stored app that is
 * no longer among them is dropped. [save] receives the chosen settings.
 */
@Composable fun WidgetSettingsForm(card: Card, initial: WidgetSettings, account: Account, apps: Map<String, String>?,
                                   appsFailed: Boolean = false, retry: () -> Unit = {}, save: (WidgetSettings) -> Unit) {
    var s by remember(initial) { mutableStateOf(initial) }
    LaunchedEffect(apps) {
        if (apps != null && !appsFailed) s = s.copy(apps = s.apps.filter { it in apps })
    }
    Page(widgetTitle(card)) {
        Heading("Apps")
        if (appsFailed) {
            Text(tr("Could not load apps.", "Apps konnten nicht geladen werden."))
            TextButton(retry) { Text(tr("Retry", "Erneut versuchen")) }
        } else if (apps == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        Check(tr("All apps", "Alle Apps"), s.apps.isEmpty()) { if (it) s = s.copy(apps = emptyList()) }
        apps.orEmpty().forEach { (id, name) ->
            Check(name, id in s.apps) { on -> s = s.copy(apps = if (on) (s.apps + id).distinct().take(50) else s.apps - id) }
        }
        Sub(tr("Choose one app or several. None chosen means all apps.",
            "Eine App oder mehrere wählen. Ohne Auswahl zählen alle Apps."))
        HorizontalDivider()
        Toggle(tr("Show time of data", "Stand anzeigen"), s.stamp) { s = s.copy(stamp = it) }
        when (card) {
            Card.Sales -> SalesSettings(s, account) { s = it }
            Card.Rating -> RatingSettings(s) { s = it }
            Card.Open -> {
                HorizontalDivider()
                Heading(tr("Figures", "Zahlen"))
                Sub(tr("Small shows the first three, medium up to four, large all.",
                    "Klein zeigt die ersten drei, mittel bis zu vier, groß alle."))
                FigureEditor(availableFigures(account), s.figures) { s = s.copy(figures = it) }
            }
            Card.Today -> TodaySettings(s, account) { s = it }
        }
        val empty = card == Card.Open && s.figures.none { it in availableFigures(account) }
        if (empty) Sub(tr("Choose at least one figure.", "Mindestens eine Zahl auswählen."))
        Button({ save(s) }, Modifier.fillMaxWidth(), enabled = !empty) { Text(tr("Save", "Sichern")) }
    }
}

@Composable private fun SalesSettings(s: WidgetSettings, account: Account, change: (WidgetSettings) -> Unit) {
    HorizontalDivider()
    Heading(tr("Figure", "Kennzahl"))
    Choice(tr("Figure", "Kennzahl"), s.metric, salesMetrics.associateWith(::metricLabel)) { change(s.copy(metric = it)) }
    Choice(tr("Period", "Zeitraum"), s.period, salesPeriods.associateWith(::periodLabel)) { change(s.copy(period = it)) }
    if (!account.finance) Sub(tr("Without financial access, amounts are replaced by units sold.",
        "Ohne Finanzzugriff erscheinen statt Beträgen verkaufte Einheiten."))
    HorizontalDivider()
    Heading(tr("Display", "Anzeige"))
    Toggle(tr("Compare with the period before", "Vergleich mit dem Zeitraum davor"), s.comparison) { change(s.copy(comparison = it)) }
    Toggle(tr("Trend (medium and large)", "Verlauf (ab mittlerer Größe)"), s.trend) { change(s.copy(trend = it)) }
    Toggle(tr("Monthly goal (earnings only)", "Monatsziel (nur bei Einnahmen)"), s.goal,
        enabled = s.metric == "earnings" && account.finance) { change(s.copy(goal = it)) }
    if (account.finance) Amounts(s, change)
}

@Composable private fun RatingSettings(s: WidgetSettings, change: (WidgetSettings) -> Unit) {
    HorizontalDivider()
    Heading(tr("Period", "Zeitraum"))
    ratingPeriods.forEach { days ->
        Radio(tr("$days days", "$days Tage"), s.ratingDays == days) { change(s.copy(ratingDays = days)) }
    }
    HorizontalDivider()
    Heading(tr("Display", "Anzeige"))
    Toggle(tr("Change", "Veränderung"), s.ratingChange) { change(s.copy(ratingChange = it)) }
    Toggle(tr("Number of reviews (medium)", "Zahl der Reviews (ab mittlerer Größe)"), s.ratingCount) { change(s.copy(ratingCount = it)) }
    Toggle(tr("Response rate (medium)", "Antwortquote (ab mittlerer Größe)"), s.responseRate) { change(s.copy(responseRate = it)) }
}

@Composable private fun TodaySettings(s: WidgetSettings, account: Account, change: (WidgetSettings) -> Unit) {
    HorizontalDivider()
    Heading(tr("Entries", "Einträge"))
    entryKinds.forEach { kind ->
        Check(entryLabel(kind), kind in s.entries) { on ->
            change(s.copy(entries = entryKinds.filter { if (it == kind) on else it in s.entries }))
        }
    }
    Heading(tr("Which reviews", "Welche Reviews"))
    reviewScopes.forEach { scope -> Radio(scopeLabel(scope), s.scope == scope) { change(s.copy(scope = scope)) } }
    HorizontalDivider()
    Heading(tr("Header figures", "Zahlen in der Kopfzeile"))
    FigureEditor(availableFigures(account), s.figures) { change(s.copy(figures = it)) }
    HorizontalDivider()
    if (account.can("reviews:write")) {
        Toggle(tr("Offer “Claim”", "„Übernehmen“ anbieten"), s.claim) { change(s.copy(claim = it)) }
    }
    if (account.finance) Amounts(s, change)
}

@Composable private fun Amounts(s: WidgetSettings, change: (WidgetSettings) -> Unit) {
    HorizontalDivider()
    Heading(tr("Amounts on a locked device", "Beträge bei gesperrtem Gerät"))
    amountModes.forEach { mode -> Radio(amountsLabel(mode), s.amounts == mode) { change(s.copy(amounts = mode)) } }
}

/** Ordered choice: chosen figures first in their order, each movable; figures the person cannot see are kept. */
@Composable private fun FigureEditor(available: List<String>, chosen: List<String>, change: (List<String>) -> Unit) {
    val visible = chosen.filter { it in available }
    val hidden = chosen.filter { it !in available }
    fun move(from: Int, to: Int) = change(visible.toMutableList().apply { add(to, removeAt(from)) } + hidden)
    (visible + available.filter { it !in chosen }).forEach { key ->
        val index = visible.indexOf(key)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                Check(figureLabel(key), index >= 0) { on -> change(if (on) visible + key + hidden else chosen - key) }
            }
            if (index >= 0) {
                IconButton({ move(index, index - 1) }, enabled = index > 0) {
                    Icon(Icons.Default.KeyboardArrowUp, tr("Move up: ", "Nach oben: ") + figureLabel(key))
                }
                IconButton({ move(index, index + 1) }, enabled = index < visible.lastIndex) {
                    Icon(Icons.Default.KeyboardArrowDown, tr("Move down: ", "Nach unten: ") + figureLabel(key))
                }
            }
        }
    }
}

@Composable private fun Toggle(text: String, on: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .toggleable(value = on, enabled = enabled, role = Role.Switch, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f))
        Switch(on, null, enabled = enabled)
    }
}

@Composable private fun Check(text: String, on: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .toggleable(value = on, role = Role.Checkbox, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically) {
        Checkbox(on, null)
        Text(text, Modifier.padding(start = 8.dp))
    }
}

@Composable private fun Radio(text: String, on: Boolean, select: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(on, role = Role.RadioButton, onClick = select),
        verticalAlignment = Alignment.CenterVertically) {
        RadioButton(on, null)
        Text(text, Modifier.padding(start = 8.dp))
    }
}
