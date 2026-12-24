package com.metriowl.designsystem

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.metriowl.core.tr

/** Symbols missing from material-icons-core (paths from Material Symbols, Apache 2.0). */
object OwlIcons {
    private fun icon(name: String, path: String) = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        .addPath(addPathNodes(path), fill = SolidColor(Color.Black)).build()

    val Chart by lazy { icon("Chart", "M5 9.2h3V19H5zM10.6 5h2.8v14h-2.8zM16.2 13H19v6h-2.8z") }
    val Chat by lazy { icon("Chat", "M20 2H4c-1.1 0-2 .9-2 2v18l4-4h14c1.1 0 2-.9 2-2V4c0-1.1-.9-2-2-2z") }
    val Web by lazy {
        icon("Web", "M19 19H5V5h7V3H5c-1.11 0-2 .9-2 2v14c0 1.1.89 2 2 2h14c1.1 0 2-.9 2-2v-7h-2v7zM14 3v2h3.59" +
            "l-9.83 9.83 1.41 1.41L19 6.41V10h2V3h-7z")
    }
    val Filter by lazy { icon("Filter", "M10 18h4v-2h-4v2zM3 6v2h18V6H3zm3 7h12v-2H6v2z") }
}

/** The entry shown in the detail column of a large screen, so its row can be marked in the list. */
val Selection = compositionLocalOf { "" }

private val amber @Composable get() =
    if (MaterialTheme.colorScheme.surface.luminance() < .5f) Color(0xfffdb022) else Color(0xffb54708)

/** Five stars; the number is always spoken and never carried by colour alone. */
@Composable fun Stars(rating: Int) {
    if (rating !in 1..5) return
    val empty = MaterialTheme.colorScheme.outlineVariant
    // Large shapes may be brighter than text and still stand out.
    val filled = if (MaterialTheme.colorScheme.surface.luminance() < .5f) amber else Color(0xffd97706)
    Text(buildAnnotatedString {
        withStyle(SpanStyle(color = filled)) { append("★".repeat(rating)) }
        withStyle(SpanStyle(color = empty)) { append("★".repeat(5 - rating)) }
    }, Modifier.clearAndSetSemantics { contentDescription = tr("$rating out of 5 stars", "$rating von 5 Sternen") },
        style = MaterialTheme.typography.bodyMedium)
}

enum class Tone { Neutral, Accent, Warning, Good }

/** A short state such as "New" or "Urgent". The word carries the meaning, the colour only supports it. */
@Composable fun Pill(text: String, tone: Tone = Tone.Neutral) {
    if (text.isBlank()) return
    val scheme = MaterialTheme.colorScheme
    val ink = when (tone) {
        Tone.Neutral -> scheme.onSurfaceVariant
        Tone.Accent -> scheme.primary
        Tone.Warning -> amber
        Tone.Good -> scheme.tertiary
    }
    Surface(color = ink.copy(alpha = .12f), contentColor = ink, shape = RoundedCornerShape(8.dp)) {
        Text(text, Modifier.padding(horizontal = 8.dp, vertical = 3.dp), style = MaterialTheme.typography.labelMedium)
    }
}

/** Places its children in lines and breaks where they no longer fit. A FlowRow whose content changed while the page was
 * loading now and then crashed with "LayoutNode should be attached to an owner", hence this small layout.
 * With [spread], the last child of a line sits at its end. */
@Composable fun Wrap(modifier: Modifier = Modifier, gap: Dp = 6.dp, spread: Boolean = false, content: @Composable () -> Unit) {
    Layout(content, modifier) { measurables, constraints ->
        val space = gap.roundToPx()
        val limit = constraints.maxWidth
        val lines = mutableListOf<MutableList<Placeable>>()
        var used = 0
        for (item in measurables) {
            val child = item.measure(constraints.copy(minWidth = 0, minHeight = 0))
            if (lines.isEmpty() || used + space + child.width > limit) {
                lines.add(mutableListOf(child))
                used = child.width
            } else {
                lines.last().add(child)
                used += space + child.width
            }
        }
        fun width(line: List<Placeable>) = line.sumOf { it.width } + space * (line.size - 1)
        val natural = lines.maxOfOrNull(::width) ?: 0
        val total = (if (spread && constraints.hasBoundedWidth) limit else natural).coerceIn(constraints.minWidth, limit)
        val height = lines.sumOf { line -> line.maxOf { it.height } } + space * (lines.size - 1).coerceAtLeast(0)
        layout(total, height.coerceIn(constraints.minHeight, constraints.maxHeight)) {
            var y = 0
            for (line in lines) {
                val tall = line.maxOf { it.height }
                var x = 0
                line.forEachIndexed { index, child ->
                    val last = spread && index > 0 && index == line.lastIndex
                    child.placeRelative(if (last) total - child.width else x, y + (tall - child.height) / 2)
                    x += child.width + space
                }
                y += tall + space
            }
        }
    }
}

@Composable fun Pills(content: @Composable () -> Unit) = Wrap(content = content)

/** Title on the left, time on the right. With large text the time moves below instead of squeezing the title. */
@Composable fun TitleRow(title: String, time: String, weight: FontWeight = FontWeight.SemiBold, style: TextStyle = LocalTextStyle.current) {
    if (LocalDensity.current.fontScale >= 1.3f) Wrap(Modifier.fillMaxWidth(), gap = 2.dp, spread = true) {
        Text(title, Modifier.padding(end = 8.dp), fontWeight = weight, style = style)
        Sub(time)
    } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), fontWeight = weight, style = style)
        Sub(time)
    }
}

/** Title of a panel that opens a list. Aligned with the panel's text, unlike a TextButton. */
@Composable fun PanelLink(title: String, count: Int? = null, click: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = click).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        if (count != null) Pill(count.toString(), Tone.Accent)
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** One line of a settings group or link list. */
@Composable fun LinkRow(title: String, external: Boolean = false, color: Color = Color.Unspecified, click: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = click).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), color = color)
        Icon(if (external) OwlIcons.Web else Icons.AutoMirrored.Filled.KeyboardArrowRight,
            if (external) tr("Opens in the browser", "Öffnet im Browser") else null,
            Modifier.size(if (external) 18.dp else 24.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** A setting with its current value; tapping opens the options. */
@Composable fun ChoiceRow(title: String, selected: String, options: Map<String, String>, change: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(Modifier.fillMaxWidth().clickable(role = Role.DropdownList) { open = true }.heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f))
            Text(options[selected].orEmpty(), color = MaterialTheme.colorScheme.onSurfaceVariant)
            Icon(Icons.Default.ArrowDropDown, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Box(Modifier.align(Alignment.BottomEnd)) { Options(open, selected, options, { open = false }, change) }
    }
}

@Composable internal fun Options(
    open: Boolean, selected: String, options: Map<String, String>, close: () -> Unit, change: (String) -> Unit
) {
    DropdownMenu(open, close) {
        options.forEach { (key, text) ->
            DropdownMenuItem({ Text(text) }, { close(); change(key) },
                modifier = Modifier.semantics { this.selected = key == selected },
                trailingIcon = if (key == selected) ({ Icon(Icons.Default.Check, null) }) else null)
        }
    }
}

/** Measure on the left, value on the right. Wraps below each other when the text is large. */
@Composable fun Fact(title: String, value: String, change: String = "") {
    Wrap(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(vertical = 4.dp), gap = 4.dp, spread = true) {
        Text(title, Modifier.padding(end = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (change.isNotBlank()) Text(change, style = tabular(MaterialTheme.typography.bodySmall),
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (value.isNotBlank()) Text(value, style = tabular(MaterialTheme.typography.bodyLarge), fontWeight = FontWeight.SemiBold)
        }
    }
}

internal fun tabular(style: TextStyle) = style.copy(fontFeatureSettings = "tnum")

/** Secondary action inside a panel, flush with the panel's text. */
@Composable fun InlineButton(text: String, enabled: Boolean = true, icon: ImageVector? = null, click: () -> Unit) {
    TextButton(click, enabled = enabled, contentPadding = PaddingValues(end = 12.dp)) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(text)
    }
}

@Composable fun Preview(text: String, lines: Int) {
    if (text.isNotBlank()) Text(text, maxLines = lines, overflow = TextOverflow.Ellipsis)
}
