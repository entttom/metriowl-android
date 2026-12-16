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
internal fun pref(a: Account, widget: Int) = "widget:${a.key}:$widget"
private fun summaryCall(app: String) = Call(Op.home_summary_get, args = mapOf("app_id" to app))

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
        val scopes = placed.map { api.store.option(pref(a, manager.getAppWidgetId(it.second))) }.distinct()
        for (app in scopes) {
            if (api.state.value != a) break
            val call = summaryCall(app)
            try {
                api.read(a, call, api.cached(a, call))
            } catch (_: CancellationException) {
                // An in-flight request may be superseded by a newer revision.
                // Keep the application observer alive unless it was cancelled.
                currentCoroutineContext().ensureActive()
            } catch (_: Failure) {
                // Transport failures keep the last timestamp. Client evicts on
                // 403/404 and clears the entire session on revocation.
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

class Claim : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val api = Client.get(context)
        api.start()
        val account = api.state.value ?: return
        val review = parameters[reviewKey] ?: return
        val key = pref(account, GlanceAppWidgetManager(context).getAppWidgetId(glanceId))
        val app = api.store.option(key)
        if (account.key != parameters[ownerKey] || !account.can("reviews:write") || app != parameters[scopeKey]) return
        val latest = api.cached(account, summaryCall(app))?.data?.obj("reviews") ?: return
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
    val user: Account?, val scope: String = "", val name: String = "",
    val data: WidgetData? = null, val error: String = ""
)

private suspend fun load(context: Context, card: Card, id: Int): ViewState {
    val api = Client.get(context)
    val a = api.state.value ?: return ViewState(null)
    val key = pref(a, id)
    val app = api.store.option(key)
    val snapshot = try { api.cached(a, summaryCall(app)) } catch (_: Failure) { null }
    if (snapshot == null || !a.has("home-summary")) return ViewState(a, app)
    val host = AppWidgetManager.getInstance(context).getAppWidgetOptions(id)
        .getInt(AppWidgetManager.OPTION_APPWIDGET_HOST_CATEGORY, 0)
    val home = host == AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN
    val unlocked = !context.getSystemService(KeyguardManager::class.java).isDeviceLocked
    val name = if (app.isEmpty()) tr("All apps", "Alle Apps")
        else if (home && unlocked) cachedAppName(api, a, app) else tr("One app", "Eine App")
    val blocked = api.store.option("$key:blocked")
    val queue = snapshot.data.obj("reviews")
    if (blocked.isNotEmpty() && (queue.str("topScope") != "open" ||
            queue.list("top").firstOrNull()?.str("id") != blocked) && api.state.value == a) {
        api.store.setOption("$key:blocked", "")
        api.store.setOption("$key:error", "")
    }
    val data = summary(card, a, app, snapshot, home, unlocked, api.store.option("amounts:${a.key}") == "true", blocked)
    val error = when (api.store.option("$key:error")) {
        "changed" -> if (data?.claim == null) tr("Review changed", "Review geändert") else ""
        "retry" -> tr("Try again", "Erneut versuchen")
        "locked" -> if (!unlocked) tr("Unlock first", "Zuerst entsperren") else ""
        else -> ""
    }
    return ViewState(a, app, name, data, error)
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

@Composable private fun Content(context: Context, card: Card, model: ViewState) {
    val size = LocalSize.current
    val wide = size.width >= 210.dp || card == Card.Today
    val user = model.user
    val data = model.data
    val route = card.route(model.scope, user?.can("reviews:read") == true)
    Column(GlanceModifier.fillMaxSize().background(GlanceTheme.colors.surface)
        .cornerRadius(20.dp).clickable(launch(context, route)).padding(8.dp)) {
        when {
            user == null -> Line(tr("Sign in to MetriOwl", "Bei MetriOwl anmelden"), lines = 3)
            !user.has("home-summary") -> Line(tr("Update the server", "Server aktualisieren"), lines = 3)
            data == null -> Line(if (model.scope.isEmpty()) tr("Open MetriOwl to refresh", "Zum Laden MetriOwl öffnen")
                else tr("Choose an app again", "App neu auswählen"), lines = 3)
            else -> {
                Row(GlanceModifier.fillMaxWidth()) {
                    if (wide) Line(model.name, GlanceModifier.defaultWeight(), small = true)
                    Line(data.stamp, small = true)
                }
                if (!wide && model.scope.isNotBlank()) Line(model.name, small = true)
                if (data.rating == null && data.sale == null && data.counts.isEmpty()) {
                    Line(tr("No access", "Kein Zugriff"), lines = 2)
                }
                if (card == Card.Today) {
                    Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        data.rating?.let { Rating(it, compact = true) }
                        data.sale?.let { sale ->
                            Column(GlanceModifier.defaultWeight().padding(start = 4.dp)
                                .clickable(launch(context, "numbers/${model.scope}/sales"))) { Sale(sale, true, true) }
                        }
                    }
                } else {
                    data.rating?.let { Rating(it, compact = false) }
                    data.sale?.let { Sale(it, wide, false) }
                }
                if (data.counts.isNotEmpty()) {
                    if (data.counts.all { it.second == 0 }) Line(tr("All done", "Alles erledigt"), strong = true)
                    else if (wide) Row(GlanceModifier.fillMaxWidth()) {
                        for ((title, n) in data.counts) {
                            val target = when (title) {
                                "Reviews" -> "reviews/${model.scope}"
                                "Support" -> "support/${model.scope}"
                                else -> "approvals"
                            }
                            Column(GlanceModifier.defaultWeight().clickable(launch(context, target))) {
                                Line(n.toString(), strong = true)
                                Line(title, small = true)
                            }
                        }
                    } else for ((title, n) in data.counts) Line("$n $title")
                }
                data.tasks.forEach { task ->
                    Line(task.label, GlanceModifier.fillMaxWidth().clickable(launch(context, task.route)).padding(vertical = 2.dp))
                }
                if (model.error.isNotBlank()) Line(model.error, small = true)
                if (wide && data.claim != null) {
                    Button(tr("Claim","Übernehmen"), actionRunCallback<Claim>(
                        actionParametersOf(reviewKey to data.claim, ownerKey to user.key, scopeKey to model.scope)
                    ), GlanceModifier.fillMaxWidth().height(40.dp))
                }
            }
        }
    }
}

@Composable private fun Sale(sale: WidgetSale, wide: Boolean, compact: Boolean) {
    Line(sale.label, strong = true)
    if (wide) {
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Line(sale.change, small = true)
            if (sale.trend.any { it != null }) {
                val chart = remember(sale.trend) { sparkline(sale.trend) }
                Image(ImageProvider(chart), tr("14-day trend", "14-Tage-Trend") + ": " +
                    sale.trend.joinToString(", ") { it?.toString() ?: "–" },
                    GlanceModifier.defaultWeight().height(22.dp).padding(horizontal = 4.dp))
            }
            if (!compact) sale.goal?.let { Line(it, small = true) }
        }
        Line(listOfNotNull(sale.date, sale.goal?.takeIf { compact }).joinToString(" · "), small = true)
    } else {
        Line(sale.change)
        Line(sale.date, small = true)
    }
}

@Composable private fun Rating(rating: WidgetRating, compact: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        val ring = remember(rating.value) { ring(rating.value) }
        Box(GlanceModifier.size(if (compact) 54.dp else 48.dp), contentAlignment = Alignment.Center) {
            Image(ImageProvider(ring), tr("30-day rating", "Bewertung, 30 Tage"), GlanceModifier.fillMaxSize())
            Line(rating.label, small = true)
        }
        Column(GlanceModifier.padding(start = 3.dp)) {
            Line("★ 30 d", small = true)
            Line(rating.trend, small = true)
        }
    }
}

@Composable private fun Line(value: String, modifier: GlanceModifier = GlanceModifier, small: Boolean = false,
                             strong: Boolean = false, lines: Int = 1) {
    Text(value, modifier, style = TextStyle(color = GlanceTheme.colors.onSurface,
        fontWeight = if (strong) FontWeight.Bold else FontWeight.Normal,
        fontSize = (if (strong) 17 else if (small) 11 else 13).sp), maxLines = lines)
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
class TodayReceiver : Receiver() { override val glanceAppWidget = TodayWidget() }
