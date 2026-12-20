package com.metriowl.widgets

import android.app.KeyguardManager
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.*
import androidx.glance.action.*
import androidx.glance.appwidget.*
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.layout.*
import androidx.glance.text.*
import com.metriowl.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

var widgetsChanged: ((Context) -> Unit)? = null

private val widgets get() = listOf(SalesWidget(), RatingWidget(), OpenWidget(), TodayWidget())
private val revision = MutableStateFlow(0)
private val reviewKey = ActionParameters.Key<String>("review")
private val ownerKey = ActionParameters.Key<String>("owner")
private val scopeKey = ActionParameters.Key<String>("scope")
private val cardKey = ActionParameters.Key<String>("card")
internal fun pref(a: Account, widget: Int) = "widget:${a.key}:$widget"

/**
 * Large "Heute" shows up to six entries once it is this tall. Android has no extra-large size; the threshold lies
 * above the size the widget is placed in, so an unchanged widget keeps three entries and its former request.
 */
private const val TALL = 480
internal fun tallWidget(context: Context, id: Int) = AppWidgetManager.getInstance(context).getAppWidgetOptions(id)
    .getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0) >= TALL

private fun cardOf(widget: GlanceAppWidget) = (widget as OwlWidget).card

/** One placed widget: its settings and the request that fills it. */
private class Plan(val card: Card, val id: Int, val option: String, val settings: WidgetSettings, tall: Boolean) {
    val call = settings.call(card, tall && card == Card.Today)
}

private suspend fun plan(context: Context, api: Client, a: Account, card: Card, id: Int): Plan {
    val option = pref(a, id)
    return Plan(card, id, option, widgetSettings(api.store, option), tallWidget(context, id))
}

suspend fun widgetTopics(context: Context, a: Account): Set<String> {
    val manager = GlanceAppWidgetManager(context)
    return widgets.filter { manager.getGlanceIds(it.javaClass).isNotEmpty() }.flatMap { it.card.topics(a) }.toSet()
}

suspend fun refreshWidgets(context: Context, fetch: Boolean = true) {
    val api = Client.get(context)
    val manager = GlanceAppWidgetManager(context)
    val a = api.state.value
    val placed = widgets.flatMap { widget -> manager.getGlanceIds(widget.javaClass).map { widget to it } }
    if (placed.isEmpty()) return
    if (fetch && a != null && a.has("home-summary")) {
        val plans = placed.map { (widget, glance) -> plan(context, api, a, cardOf(widget), manager.getAppWidgetId(glance)) }
        // Widgets with the same settings share one request and one cache entry; different settings never do.
        for ((call, group) in plans.groupBy { it.call }) {
            if (api.state.value != a) break
            try {
                api.read(a, call, api.cached(a, call))
                for (p in group) api.store.setOption(legacyKey(p.option), "")
            } catch (_: CancellationException) {
                // An in-flight request may be superseded by a newer revision.
                // Keep the application observer alive unless it was cancelled.
                currentCoroutineContext().ensureActive()
            } catch (e: Failure) {
                // Transport failures keep the last timestamp. Client evicts on
                // 403/404 and clears the entire session on revocation.
                if (e.status in setOf(400, 422) && call.usesNewParams()) fallback(api, a, call, group)
            }
        }
    }
    revision.update { it + 1 }
    for ((widget, id) in placed) {
        try { widget.update(context, id) }
        catch (e: CancellationException) { throw e }
        catch (_: IllegalArgumentException) { /* Removed while updating. */ }
    }
}

/** An older instance rejects the settings' parameters: remember that and load what it understands, once. */
private suspend fun fallback(api: Client, a: Account, call: Call, group: List<Plan>) {
    if (api.state.value != a) return
    for (p in group) api.store.setOption(legacyKey(p.option), call.path)
    val legacy = group.first().settings.legacyCall() ?: return
    try {
        api.read(a, legacy, api.cached(a, legacy))
    } catch (_: CancellationException) {
        currentCoroutineContext().ensureActive()
    } catch (_: Failure) {
        // Same as any other failed refresh: the last state stays.
    }
}

/** The cached answer for a widget and the settings it can be shown with. */
private suspend fun cachedFor(api: Client, a: Account, p: Plan): Pair<Snapshot?, WidgetSettings> {
    if (api.store.option(legacyKey(p.option)) == p.call.path) {
        val legacy = p.settings.legacyCall() ?: return null to p.settings
        return api.cached(a, legacy) to p.settings.legacy()
    }
    // A resized "Heute" may not have fetched its six entries yet; three are better than nothing.
    return (api.cached(a, p.call) ?: api.cached(a, p.call.withoutLimit())) to p.settings
}

class Claim : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val api = Client.get(context)
        api.start()
        val account = api.state.value ?: return
        val review = parameters[reviewKey] ?: return
        val manager = GlanceAppWidgetManager(context)
        val id = manager.getAppWidgetId(glanceId)
        val card = parameters[cardKey]?.let { name -> Card.entries.firstOrNull { it.name == name } } ?: return
        val p = plan(context, api, account, card, id)
        val key = p.option
        if (account.key != parameters[ownerKey] || !account.can("reviews:write") ||
            p.settings.appOption != parameters[scopeKey]) return
        val latest = cachedFor(api, account, p).first?.data?.obj("reviews") ?: return
        if (latest.str("topScope") != "open" || latest.list("top").firstOrNull()?.str("id") != review) {
            refreshWidgets(context)
            return
        }
        try {
            if (context.getSystemService(KeyguardManager::class.java).isDeviceLocked) {
                api.store.setOption("$key:error", "locked")
                return
            }
            api.claimIfFree(account, review) {
                if (context.getSystemService(KeyguardManager::class.java).isDeviceLocked) throw Failure(403)
            }
            if (api.state.value == account) {
                api.store.setOption("$key:error", "")
                api.store.setOption("$key:blocked", review)
            }
        } catch (e: Failure) {
            if (api.state.value == account) {
                val conflict = e.status in setOf(403, 404, 409)
                if (conflict) api.store.setOption("$key:blocked", review)
                api.store.setOption("$key:error", if (conflict) "changed" else "retry")
            }
        } finally {
            refreshWidgets(context)
        }
    }
}

private data class ViewState(
    val user: Account?, val settings: WidgetSettings = WidgetSettings(), val name: String = "",
    val data: WidgetData? = null, val error: String = "", val outdated: Boolean = false
) {
    val scope get() = settings.routeScope
}

private suspend fun load(context: Context, card: Card, id: Int): ViewState {
    val api = Client.get(context)
    val a = api.state.value ?: return ViewState(null)
    val p = plan(context, api, a, card, id)
    val key = p.option
    val (snapshot, settings) = try { cachedFor(api, a, p) } catch (_: Failure) { null to p.settings }
    if (snapshot == null || !a.has("home-summary")) {
        val outdated = settings.legacyCall() == null && api.store.option(legacyKey(key)) == p.call.path
        return ViewState(a, settings, outdated = outdated)
    }
    val host = AppWidgetManager.getInstance(context).getAppWidgetOptions(id)
        .getInt(AppWidgetManager.OPTION_APPWIDGET_HOST_CATEGORY, 0)
    val home = host == AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN
    val unlocked = !context.getSystemService(KeyguardManager::class.java).isDeviceLocked
    val name = when {
        settings.apps.isEmpty() -> tr("All apps", "Alle Apps")
        settings.apps.size > 1 -> tr("${settings.apps.size} apps", "${settings.apps.size} Apps")
        home && unlocked -> cachedAppName(api, a, settings.routeScope)
        else -> tr("One app", "Eine App")
    }
    val blocked = api.store.option("$key:blocked")
    val queue = snapshot.data.obj("reviews")
    if (blocked.isNotEmpty() && (queue.str("topScope") != "open" ||
            queue.list("top").firstOrNull()?.str("id") != blocked) && api.state.value == a) {
        api.store.setOption("$key:blocked", "")
        api.store.setOption("$key:error", "")
    }
    val allowLocked = settings.revealLocked(api.store.option("amounts:${a.key}") == "true")
    val data = summary(card, a, settings, snapshot, home, unlocked, allowLocked, blocked, limit = 6)
    val error = when (api.store.option("$key:error")) {
        "changed" -> if (data?.claim == null) tr("Review changed", "Review geändert") else ""
        "retry" -> tr("Try again", "Erneut versuchen")
        "locked" -> if (!unlocked) tr("Unlock first", "Zuerst entsperren") else ""
        else -> ""
    }
    return ViewState(a, settings, name, data, error)
}

abstract class OwlWidget internal constructor(internal val card: Card) : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val api = Client.get(context)
        api.start()
        val widget = GlanceAppWidgetManager(context).getAppWidgetId(id)
        val initial = load(context, card, widget)
        provideContent {
            // update() may reuse a running Glance composition. A captured
            // snapshot alone would leave numbers behind after sign-out.
            val tick by revision.collectAsState()
            val active by api.state.collectAsState()
            val model by produceState(initial, tick, active) { value = load(context, card, widget) }
            val safe = if (model.user == active) model else ViewState(active)
            GlanceTheme { Content(context, card, safe) }
        }
    }
}

private fun launch(context: Context, route: String) = actionStartActivity(
    Intent().setClassName(context, "com.metriowl.app.MainActivity").putExtra("destination", route)
        .setIdentifier(route).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
)

/** Size classes of the widgets: small (narrow), medium (wide but low) and large (wide and tall). */
internal enum class Fit { Small, Medium, Large }
internal fun fit(width: Float, height: Float) = when {
    width < 210f -> Fit.Small
    height < 240f -> Fit.Medium
    else -> Fit.Large
}

/** How many figures fit: small the first three, medium up to four, large all chosen. */
internal fun figureLimit(fit: Fit) = when (fit) { Fit.Small -> 3; Fit.Medium -> 4; Fit.Large -> Int.MAX_VALUE }

/** Entries of "Heute": medium one, large three, a tall large one six. Large "Offen" adds up to three. */
internal fun entryLimit(card: Card, fit: Fit, height: Float) = when (card) {
    Card.Today -> when {
        fit != Fit.Large -> 1
        height >= TALL -> 6
        else -> 3
    }
    Card.Open -> if (fit == Fit.Large) 3 else 0
    else -> 0
}

private fun countRoute(key: String, scope: String) = when {
    key.startsWith("reviews_") -> "reviews/$scope"
    key.startsWith("support_") -> "support/$scope"
    else -> "approvals"
}

@Composable private fun Content(context: Context, card: Card, model: ViewState) {
    val size = LocalSize.current
    val fit = fit(size.width.value, size.height.value)
    val wide = fit != Fit.Small || card == Card.Today
    val user = model.user
    val data = model.data
    val settings = model.settings
    val route = card.route(model.scope, user?.can("reviews:read") == true)
    Column(GlanceModifier.fillMaxSize().background(GlanceTheme.colors.surface)
        .cornerRadius(20.dp).clickable(launch(context, route)).padding(8.dp)) {
        when {
            user == null -> Line(tr("Sign in to MetriOwl", "Bei MetriOwl anmelden"), lines = 3)
            !user.has("home-summary") || model.outdated -> Line(tr("Update the server", "Server aktualisieren"), lines = 3)
            data == null -> Line(if (settings.apps.isEmpty()) tr("Open MetriOwl to refresh", "Zum Laden MetriOwl öffnen")
                else tr("Choose an app again", "App neu auswählen"), lines = 3)
            else -> {
                val stamp = if (settings.stamp) data.stamp else ""
                if (wide || stamp.isNotEmpty()) Row(GlanceModifier.fillMaxWidth()) {
                    if (wide) Line(model.name, GlanceModifier.defaultWeight(), small = true)
                    if (stamp.isNotEmpty()) Line(stamp, small = true)
                }
                if (!wide && settings.apps.isNotEmpty()) Line(model.name, small = true)
                if (data.rating == null && data.sale == null && data.counts.isEmpty()) {
                    Line(tr("No access", "Kein Zugriff"), lines = 2)
                }
                if (card == Card.Today) {
                    Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        data.rating?.let { Rating(it, settings, compact = true, fit = Fit.Small) }
                        data.sale?.let { sale ->
                            Column(GlanceModifier.defaultWeight().padding(start = 4.dp)
                                .clickable(launch(context, "numbers/${model.scope}/sales"))) {
                                Sale(sale, WidgetSettings(), Fit.Medium, compact = true)
                            }
                        }
                    }
                } else {
                    data.rating?.let { Rating(it, settings, compact = false, fit = fit) }
                    data.sale?.let { Sale(it, settings, if (wide) fit else Fit.Small, compact = false) }
                }
                val counts = data.counts.take(if (card == Card.Today && fit == Fit.Large) Int.MAX_VALUE
                    else figureLimit(if (card == Card.Today) Fit.Medium else fit))
                if (counts.isNotEmpty()) {
                    if (counts.all { it.value == 0 }) Line(tr("All done", "Alles erledigt"), strong = true)
                    else if (wide) for (row in counts.chunked(4)) Row(GlanceModifier.fillMaxWidth()) {
                        for (count in row) {
                            Column(GlanceModifier.defaultWeight().clickable(launch(context, countRoute(count.key, model.scope)))) {
                                Line(count.value.toString(), strong = true)
                                Line(count.label, small = true)
                            }
                        }
                    } else for (count in counts) Line("${count.value} ${count.label}")
                }
                data.tasks.take(entryLimit(card, fit, size.height.value)).forEach { task ->
                    Line(task.label, GlanceModifier.fillMaxWidth().clickable(launch(context, task.route)).padding(vertical = 2.dp))
                }
                if (model.error.isNotBlank()) Line(model.error, small = true)
                if (wide && data.claim != null) {
                    Button(tr("Claim","Übernehmen"), actionRunCallback<Claim>(
                        actionParametersOf(reviewKey to data.claim, ownerKey to user.key,
                            scopeKey to settings.appOption, cardKey to card.name)
                    ), GlanceModifier.fillMaxWidth().height(40.dp))
                }
            }
        }
    }
}

@Composable private fun Sale(sale: WidgetSale, settings: WidgetSettings, fit: Fit, compact: Boolean) {
    val large = fit == Fit.Large && !compact
    Line(sale.label, strong = true, large = large)
    sale.name?.let { Line(it, small = true) }
    val change = if (settings.comparison) sale.change else ""
    val goal = if (settings.goal) sale.goal else null
    val showTrend = settings.trend && sale.trend.any { it != null }
    if (fit != Fit.Small) {
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (change.isNotEmpty()) Line(change, small = !large)
            if (showTrend) {
                val chart = remember(sale.trend) { sparkline(sale.trend) }
                Image(ImageProvider(chart), tr("Trend", "Verlauf") + ": " +
                    sale.trend.joinToString(", ") { it?.toString() ?: "–" },
                    GlanceModifier.defaultWeight().height(if (large) 64.dp else 22.dp).padding(horizontal = 4.dp))
            }
            if (!compact) goal?.let { Line(it, small = !large) }
        }
        Line(listOfNotNull(sale.date, goal?.takeIf { compact }).joinToString(" · "), small = true)
    } else {
        if (change.isNotEmpty()) Line(change)
        Line(sale.date, small = true)
    }
}

@Composable private fun Rating(rating: WidgetRating, settings: WidgetSettings, compact: Boolean, fit: Fit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        val ring = remember(rating.value) { ring(rating.value) }
        Box(GlanceModifier.size(if (compact) 54.dp else 48.dp), contentAlignment = Alignment.Center) {
            Image(ImageProvider(ring), tr("${rating.days}-day rating", "Bewertung, ${rating.days} Tage"),
                GlanceModifier.fillMaxSize())
            Line(rating.label, small = true)
        }
        Column(GlanceModifier.padding(start = 3.dp)) {
            Line("★ ${rating.days} d", small = true)
            if (compact || settings.ratingChange) Line(rating.trend, small = true)
        }
        if (!compact && fit != Fit.Small) {
            Column(GlanceModifier.defaultWeight().padding(start = 8.dp)) {
                if (settings.ratingCount && rating.count != null) {
                    Line(rating.count.toString() + " " + tr("reviews", "Reviews"), small = true)
                }
                if (settings.responseRate && rating.responseRate != null) {
                    Line(tr("Answered ", "Beantwortet ") + rating.responseRate, small = true)
                }
                if (rating.history.any { it != null }) {
                    val chart = remember(rating.history) { sparkline(rating.history) }
                    Image(ImageProvider(chart), tr("14-day trend", "14-Tage-Trend") + ": " +
                        rating.history.joinToString(", ") { it?.toString() ?: "–" },
                        GlanceModifier.fillMaxWidth().height(22.dp))
                }
            }
        }
    }
}

@Composable private fun Line(value: String, modifier: GlanceModifier = GlanceModifier, small: Boolean = false,
                             strong: Boolean = false, lines: Int = 1, large: Boolean = false) {
    Text(value, modifier, style = TextStyle(color = GlanceTheme.colors.onSurface,
        fontWeight = if (strong) FontWeight.Bold else FontWeight.Normal,
        fontSize = (if (large) 28 else if (strong) 17 else if (small) 11 else 13).sp), maxLines = lines)
}

private fun chartPaint() = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = 0xff687fe0.toInt()
    strokeCap = Paint.Cap.ROUND
    style = Paint.Style.STROKE
    strokeWidth = 5f
}

private fun ring(value: Double?): Bitmap {
    val out = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    val pen = chartPaint().apply { strokeWidth = 8f; alpha = 60 }
    canvas.drawCircle(50f, 50f, 44f, pen)
    pen.alpha = 255
    if (value != null) canvas.drawArc(6f, 6f, 94f, 94f, -90f, value.toFloat().coerceIn(0f, 5f) * 72, false, pen)
    return out
}

private fun sparkline(trend: List<Double?>): Bitmap {
    val out = Bitmap.createBitmap(224, 52, Bitmap.Config.ARGB_8888)
    val plot = Canvas(out)
    val pen = chartPaint()
    val values = trend.filterNotNull()
    val low = values.minOrNull() ?: return out
    val span = values.max() - low
    fun y(v: Double) = if (span == 0.0) 26f else 48f - 44f * ((v - low) / span).toFloat()
    fun x(i: Int) = 4f + 216f * i / (trend.size - 1).coerceAtLeast(1)
    trend.forEachIndexed { i, v ->
        if (v == null) return@forEachIndexed
        plot.drawPoint(x(i), y(v), pen)
        trend.getOrNull(i - 1)?.let { prev -> plot.drawLine(x(i - 1), y(prev), x(i), y(v), pen) }
    }
    return out
}

class SalesWidget : OwlWidget(Card.Sales)
class RatingWidget : OwlWidget(Card.Rating)
class OpenWidget : OwlWidget(Card.Open)
class TodayWidget : OwlWidget(Card.Today)

abstract class Receiver : GlanceAppWidgetReceiver() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        widgetsChanged?.invoke(context)
    }
    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        widgetsChanged?.invoke(context)
    }
}

class SalesReceiver : Receiver() { override val glanceAppWidget = SalesWidget() }
class RatingReceiver : Receiver() { override val glanceAppWidget = RatingWidget() }
class OpenReceiver : Receiver() { override val glanceAppWidget = OpenWidget() }
class TodayReceiver : Receiver() {
    override val glanceAppWidget = TodayWidget()

    // Growing past the tall size needs six entries from the server; load them soon instead of at the next update.
    override fun onAppWidgetOptionsChanged(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int,
                                           newOptions: android.os.Bundle) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions)
        widgetsChanged?.invoke(context)
    }
}
