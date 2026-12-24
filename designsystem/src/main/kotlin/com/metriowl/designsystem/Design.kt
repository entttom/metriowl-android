package com.metriowl.designsystem

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.style.TextAlign
import java.text.NumberFormat
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.metriowl.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

val Session = staticCompositionLocalOf<Account> { error("Signed out") }
val Api = staticCompositionLocalOf<Client> { error("Missing client") }
val Navigate = staticCompositionLocalOf<(String) -> Unit> { {} }
val Search = compositionLocalOf { "" }
val Refresh = compositionLocalOf { 0 }
val Online = compositionLocalOf { true }
val Bar = staticCompositionLocalOf<SnackbarHostState> { error("Missing message host") }
val FirstLaunch = staticCompositionLocalOf { false }

@Composable fun OwlTheme(mode: String, content: @Composable () -> Unit) {
    val dark = if (mode == "dark") true else if (mode == "light") false else isSystemInDarkTheme()
    val colors = if (dark) darkColorScheme(
        primary = Color(0xff8ea2ff), onPrimary = Color(0xff101828),
        primaryContainer = Color(0xff1a2142), onPrimaryContainer = Color(0xffeceef2),
        surface = Color(0xff0b0d12), background = Color(0xff0b0d12),
        onSurface = Color(0xffeceef2), onSurfaceVariant = Color(0xffc9ced8),
        surfaceContainer = Color(0xff12151c), secondaryContainer = Color(0xff2e3a73),
        onSecondaryContainer = Color(0xffeceef2), error = Color(0xffff8a80),
        outlineVariant = Color(0xff353c4a), tertiary = Color(0xff6ee7a8),
        outline = Color(0xff7d8696), secondary = Color(0xffc9ced8), surfaceVariant = Color(0xff1b1f29),
        surfaceContainerLow = Color(0xff12151c), surfaceContainerHigh = Color(0xff1b1f29),
        surfaceContainerHighest = Color(0xff232834), onBackground = Color(0xffeceef2)
    ) else lightColorScheme(
        primary = Color(0xff3b57e0), onPrimary = Color.White,
        primaryContainer = Color(0xffeef1fe), onPrimaryContainer = Color(0xff101828),
        background = Color(0xfff6f7f9), surface = Color(0xfff6f7f9),
        onSurface = Color(0xff101828), onSurfaceVariant = Color(0xff344054),
        surfaceContainer = Color.White, secondaryContainer = Color(0xffdee4ff),
        onSecondaryContainer = Color(0xff101828), error = Color(0xffb42318),
        outlineVariant = Color(0xffd0d5dd), tertiary = Color(0xff067647),
        outline = Color(0xff667085), secondary = Color(0xff344054), surfaceVariant = Color(0xffe9ecf1),
        surfaceContainerLow = Color.White, surfaceContainerHigh = Color(0xffe9ecf1),
        surfaceContainerHighest = Color(0xffe4e7ec), onBackground = Color(0xff101828)
    )
    MaterialTheme(colorScheme = colors, typography = type, content = content)
}

// Material's wide default tracking makes German text look loose.
private val type = Typography().run {
    copy(bodyLarge = bodyLarge.copy(letterSpacing = 0.sp), bodyMedium = bodyMedium.copy(letterSpacing = 0.sp),
        bodySmall = bodySmall.copy(letterSpacing = 0.sp), titleMedium = titleMedium.copy(letterSpacing = 0.sp),
        labelMedium = labelMedium.copy(letterSpacing = 0.sp))
}

/** Lines stay readable on tablets; the page is centred in whatever is left. */
val PageWidth = 760.dp

@Composable fun Page(title: String, width: Dp = PageWidth, header: @Composable () -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).wrapContentWidth().widthIn(max = width)
        .fillMaxWidth().padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        header()
        Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold,
            modifier = Modifier.semantics { heading() })
        content()
        Spacer(Modifier.height(24.dp))
    }
}

@Composable fun Panel(
    onClick: (() -> Unit)? = null, modifier: Modifier = Modifier, selected: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    val color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer
    val shape = RoundedCornerShape(20.dp)
    val body: @Composable () -> Unit = {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp), content = content)
    }
    // The clickable Surface keeps the touch feedback inside the rounded corners.
    if (onClick != null) Surface(onClick, modifier.fillMaxWidth(), color = color, shape = shape, content = body)
    else Surface(modifier.fillMaxWidth(), color = color, shape = shape, content = body)
}

@Composable fun Actions(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, content = content)
}

@Composable fun Heading(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
        modifier = Modifier.semantics { heading() })
}

@Composable fun Sub(text: String) {
    if (text.isNotBlank()) Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable fun Choice(label: String, selected: String, options: Map<String, String>, change: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        // Without a selection (templates, labels) the button only names what it opens.
        val value = options[selected] ?: selected
        OutlinedButton({ open = true }, contentPadding = PaddingValues(start = 16.dp, end = 8.dp)) {
            // The arrow keeps its place even when the text needs two lines. No weight here: in a scrolling row it has no width.
            Box(contentAlignment = Alignment.CenterStart) {
                Text(if (value.isBlank()) label else "$label: $value", Modifier.padding(end = 24.dp))
                Icon(Icons.Default.ArrowDropDown, null, Modifier.align(Alignment.CenterEnd))
            }
        }
        Options(open, selected, options, { open = false }, change)
    }
}

@Composable fun Empty(text: String = tr("Nothing here. Try another filter.", "Keine Treffer. Versuche andere Filter.")) {
    Column(Modifier.fillMaxWidth().padding(vertical = 32.dp, horizontal = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Owl(72.dp)
        Text(text, textAlign = TextAlign.Center)
    }
}

@Composable fun Owl(size: Dp) = Canvas(Modifier.size(size)) { drawOwl(this.size.width, 1f, 1f) }

fun percent(value: Double) = if (value.isFinite()) "${(value * 100).roundToInt()} %" else "–"
fun stamp(at: Long) = tr("As of ", "Stand: ") + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(at))

class LaunchRings {
    internal val positions = mutableStateMapOf<Int, Rect>()
}
val RingPositions = staticCompositionLocalOf { LaunchRings() }

@Composable fun Ring(title: String, label: String, ratio: Double, animated: Boolean, slot: Int = -1, click: () -> Unit) {
    var appear by remember { mutableStateOf(!animated) }
    LaunchedEffect(Unit) { appear = true }
    val progress by animateFloatAsState(if (appear) 1f else 0f, tween(840), label = "Ring")
    val positions = RingPositions.current
    val scheme = MaterialTheme.colorScheme
    val large = LocalDensity.current.fontScale > 1.35 || label.length > 7
    val description = if (slot == 0) "$title: $label " + tr("out of 5", "von 5") else "$title: $label"
    Column(Modifier.widthIn(min = 116.dp).clickable(onClick = click).padding(4.dp)
        .semantics(mergeDescendants = true) { contentDescription = description },
        horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(104.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(84.dp).onGloballyPositioned {
                if (slot >= 0 && animated) positions.positions[slot] = it.boundsInRoot()
            }) {
                val thickness = size.width * .12f
                drawCircle(scheme.primaryContainer, style = Stroke(thickness))
                val amount = if (ratio.isFinite()) ratio.coerceIn(0.0, 1.0).toFloat() else 0f
                drawArc(if (amount >= 1) scheme.tertiary else scheme.primary, -90f, amount * 360f * progress,
                    false, style = Stroke(thickness, cap = StrokeCap.Round))
            }
            if (!large) Figure(label)
        }
        if (large) Figure(label)
        Text(title, Modifier.clearAndSetSemantics {})
    }
}

@Composable private fun Figure(text: String) {
    Text(text, Modifier.clearAndSetSemantics {}, textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = "tnum", fontWeight = FontWeight.Bold))
}

@Composable fun Trend(points: List<Pair<String, Double>>) {
    val values = points.filter { it.second.isFinite() }
    if (values.isEmpty()) return
    var index by remember(values) { mutableIntStateOf(values.lastIndex) }
    val low = values.minOf { it.second }
    val span = (values.maxOf { it.second } - low).coerceAtLeast(.001)
    val color = MaterialTheme.colorScheme.primary
    val grid = MaterialTheme.colorScheme.outlineVariant
    val format = NumberFormat.getNumberInstance()
    fun label(i: Int) = "${values[i].first} · ${format.format(values[i].second)}"
    Canvas(Modifier.fillMaxWidth().height(120.dp).pointerInput(values) {
        fun select(x: Float) {
            index = ((x - 8f) / (size.width - 16).coerceAtLeast(1) * values.lastIndex)
                .roundToInt().coerceIn(0, values.lastIndex)
        }
        awaitEachGesture {
            val down = awaitFirstDown()
            select(down.position.x)
            val drag = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
            if (drag != null) horizontalDrag(drag.id) { change ->
                change.consume()
                select(change.position.x)
            }
        }
    }.semantics {
        contentDescription = tr("Chart: ", "Diagramm: ") + label(0) + " – " + label(values.lastIndex)
        stateDescription = label(index)
        customActions = listOf(CustomAccessibilityAction(tr("Previous point", "Voriger Wert")) {
            if (index > 0) { index--; true } else false
        }, CustomAccessibilityAction(tr("Next point", "Nächster Wert")) {
            if (index < values.lastIndex) { index++; true } else false
        })
    }) {
        fun point(i: Int) = Offset(8f + i * (size.width - 16f) / values.lastIndex.coerceAtLeast(1),
            8f + ((1 - (values[i].second - low) / span) * (size.height - 16f)).toFloat())
        for (i in 0..2) {
            val y = 8f + i * (size.height - 16f) / 2
            drawLine(grid, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
        }
        val area = Path().apply {
            moveTo(8f, size.height - 8f)
            for (i in values.indices) point(i).let { lineTo(it.x, it.y) }
            lineTo(point(values.lastIndex).x, size.height - 8f)
            close()
        }
        drawPath(area, color.copy(alpha = .12f))
        for (i in 1..values.lastIndex) drawLine(color, point(i - 1), point(i), 2.dp.toPx(), StrokeCap.Round)
        drawCircle(color, 4.dp.toPx(), point(index))
    }
    Sub(label(index))
    var open by remember { mutableStateOf(false) }
    InlineButton(if (open) tr("Hide values", "Werte ausblenden") else tr("Show all values", "Alle Werte anzeigen")) { open = !open }
    if (open) for (i in values.indices) Text(label(i), Modifier.fillMaxWidth().clickable { index = i }.padding(12.dp))
}

data class Fetch(val value: Snapshot? = null, val error: Failure? = null, val busy: Boolean = false) {
    val rows get() = value?.rows.orEmpty()
    val data get() = value?.data ?: JSONObject()
    val writable get() = value?.cached == false && error == null
}

@Composable fun fetch(call: Call?, poll: Long = 0): Fetch {
    val api = Api.current
    val account = Session.current
    val rev = Refresh.current
    val online = Online.current
    var result by remember(account, call) { mutableStateOf(Fetch(busy = call != null)) }
    LaunchedEffect(account, rev, call, online, poll) {
        if (call == null) return@LaunchedEffect
        val cached = try { api.cached(account, call) } catch (_: Failure) { return@LaunchedEffect }
        if (cached != null) result = Fetch(cached, busy = true)
        while (isActive) {
            try {
                if (!online) throw Failure(0)
                result = Fetch(api.read(account, call, result.value))
            } catch (e: Failure) {
                if (e.status == 429) { delay(e.retrySeconds.coerceAtLeast(1) * 1000); continue }
                result = Fetch(if (e.offline) result.value else null, e)
            }
            if (poll <= 0) break
            delay(poll)
        }
    }
    return if (!online && result.error == null && call != null) result.copy(error = Failure(0)) else result
}

@Composable fun Status(result: Fetch) {
    val api = Api.current
    // Fresh data needs no progress bar or time stamp; showing them on every reload made the page jump.
    if (result.busy && result.value == null) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (result.error != null) {
        result.value?.let { Sub(stamp(it.at)) }
        Text(result.error.label(), color = MaterialTheme.colorScheme.error)
        InlineButton(tr("Retry", "Erneut versuchen"), icon = Icons.Default.Refresh) { api.revision.update { it + 1 } }
    }
}

@Composable fun appChoices(support: Boolean = false): Map<String, String> {
    val apps = appCatalog(support)
    return mapOf("" to tr("All apps", "Alle Apps")) + apps.rows.associate { it.str("id").ifBlank { it.str("appId") } to it.str("name") }
}

@Composable fun action(): (suspend () -> Unit) -> Unit {
    val scope = rememberCoroutineScope()
    val bar = Bar.current
    val online = Online.current
    var working by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    return { block ->
        if (!working) {
            working = true
            scope.launch {
                try {
                    if (!online) throw Failure(0)
                    block()
                } catch (e: Failure) { haptics.performHapticFeedback(HapticFeedbackType.Reject); bar.showSnackbar(e.label()) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { haptics.performHapticFeedback(HapticFeedbackType.Reject); bar.showSnackbar(Failure(500).label()) }
                finally { working = false }
            }
        }
    }
}

/** No startup delay: the actual destination is already loading and being measured behind this overlay. */
@Composable fun OwlIntro() {
    val progress = remember { Animatable(0f) }
    val motion = remember { android.animation.ValueAnimator.areAnimatorsEnabled() }
    val positions = RingPositions.current
    val scheme = MaterialTheme.colorScheme
    LaunchedEffect(Unit) { progress.animateTo(1f, tween(if (motion) 950 else 250, easing = LinearEasing)) }
    Canvas(Modifier.fillMaxSize()) {
        val t = progress.value
        val fade = if (motion) ((t - .36f) / .2f).coerceIn(0f, 1f) else t
        val side = 152.dp.toPx()
        drawRect(scheme.background.copy(alpha = if (motion) (1f - t * t) else 1f - t))
        translate(center.x - side / 2, center.y - side / 2) {
            drawOwl(side, if (motion) (t * 5).coerceAtMost(1f) else 0f, 1f - fade)
        }
        if (!motion || fade <= 0f) return@Canvas
        for (slot in 0..1) {
            val destination = positions.positions[slot]?.takeIf { it.width > 0f && it.height > 0f } ?: continue
            val start = center + Offset((slot * 132f - 66f) * side / 512f, side * 18f / 512f)
            val amount = FastOutSlowInEasing.transform(((t - .36f) / .56f).coerceIn(0f, 1f))
            val radius = (60f * side / 512f) * (1f - amount) + destination.width * .5f * amount
            val opacity = fade * ((1f - t) / .18f).coerceIn(0f, 1f)
            drawCircle(lerp(brand, scheme.primary, amount).copy(alpha = opacity), radius,
                start + (destination.center - start) * amount, style = Stroke(.24f * radius))
        }
    }
}

private val brand = Color(0xff4361ee)
private fun DrawScope.drawOwl(side: Float, opened: Float, alpha: Float) {
    scale(side / 512f, pivot = Offset.Zero) {
        val blue = brand.copy(alpha = alpha)
        val white = Color.White.copy(alpha = alpha)
        drawRoundRect(blue, size = Size(512f, 512f), cornerRadius = CornerRadius(112f))
        drawPath(Path().apply {
            moveTo(108f,92f); quadraticTo(170f,150f,214f,168f); lineTo(256f,212f)
            lineTo(298f,168f); quadraticTo(342f,150f,404f,92f)
            quadraticTo(398f,160f,400f,230f); lineTo(400f,300f)
            quadraticTo(400f,428f,256f,428f); quadraticTo(112f,428f,112f,300f)
            lineTo(112f,230f); quadraticTo(114f,160f,108f,92f); close()
        }, white)
        for (x in listOf(190f,322f)) {
            drawCircle(blue, 60f, Offset(x,274f))
            val ry = 4f + opened * 19f
            drawOval(white, Offset(x - 15f,270f - 4f * opened - ry), Size(46f,2f * ry))
        }
        drawPath(Path().apply { moveTo(234f,334f); lineTo(256f,374f); lineTo(278f,334f); close() }, blue)
    }
}
