package com.ibnkabed.gradal

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// The app's colours, light and dark, and the pieces its screens are made of (ios/Gradal/Views/Theme.swift).

class Palette(val page: Color, val card: Color, val line: Color, val fill: Color, val ink: Color, val muted: Color, val green: Color,
              val greenInk: Color, val greenSoft: Color, val red: Color, val redSoft: Color, val amber: Color, val amberSoft: Color)

private val lightPalette = Palette(Color(0xFFF3F5F4), Color(0xFFFFFFFF), Color(0xFFE2E8E5), Color(0xFFE4EAE7), Color(0xFF14201B), Color(0xFF5F6C66), Color(0xFF14875F),
    Color(0xFF0D6446), Color(0xFFE0F2EA), Color(0xFFC8372D), Color(0xFFFBE6E4), Color(0xFF9A6206), Color(0xFFFBEED5))
private val darkPalette = Palette(Color(0xFF0C1210), Color(0xFF17201D), Color(0xFF26322D), Color(0xFF202B27), Color(0xFFEAF1EE), Color(0xFF9AA8A2), Color(0xFF1F9A6E),
    Color(0xFF7FDCB8), Color(0xFF143528), Color(0xFFFF8A80), Color(0xFF3D1C1A), Color(0xFFF2C063), Color(0xFF3A2B10))

val palette: Palette @Composable get() = if (isSystemInDarkTheme()) darkPalette else lightPalette
val Red: Color @Composable get() = palette.red
val Green: Color @Composable get() = palette.greenInk
val Orange: Color @Composable get() = palette.amber

@Composable
fun GradalTheme(content: @Composable () -> Unit) {
    val p = palette
    val base = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()
    MaterialTheme(base.copy(primary = p.green, onPrimary = Color.White, primaryContainer = p.greenSoft, onPrimaryContainer = p.greenInk,
        secondaryContainer = p.greenSoft, onSecondaryContainer = p.greenInk, background = p.page, onBackground = p.ink, surface = p.page, onSurface = p.ink,
        surfaceVariant = p.fill, onSurfaceVariant = p.muted, surfaceContainerLowest = p.card, surfaceContainerLow = p.card, surfaceContainer = p.card,
        surfaceContainerHigh = p.card, surfaceContainerHighest = p.fill, outline = p.muted, outlineVariant = p.line, error = p.red), content = content)
}

private val round = RoundedCornerShape(16.dp)

/** A flat white card; its rows are parted by CardLine. */
@Composable
fun Card(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) =
    Column(modifier.fillMaxWidth().clip(round).background(palette.card), content = content)

@Composable
fun CardLine() = HorizontalDivider(color = palette.line)

@Composable
fun CardTitle(text: String) = Text(text, Modifier.padding(start = 2.dp, top = 8.dp).semantics { heading() }, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)

/** A title, a smaller line under it, and something at the end of the row. */
@Composable
fun CardRow(title: String, note: String = "", lead: String = "", tint: Color = palette.ink, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, end: @Composable () -> Unit = {}) {
    Row(modifier.fillMaxWidth().let { if (onClick != null) it.clickable(onClick = onClick) else it }.heightIn(min = 52.dp).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (lead.isNotEmpty()) Text(lead, fontSize = 15.sp, color = palette.muted)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, color = tint)
            if (note.isNotEmpty()) Text(note, fontSize = 13.sp, lineHeight = 18.sp, color = palette.muted)
        }
        end()
    }
}

@Composable
fun Forward() = Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(20.dp), tint = palette.muted)

enum class Tone { GOOD, WAIT, BAD }

@Composable
fun Pill(text: String, tone: Tone = Tone.GOOD) {
    val p = palette
    Text(text, Modifier.background(when (tone) { Tone.GOOD -> p.greenSoft; Tone.WAIT -> p.amberSoft; Tone.BAD -> p.redSoft }, RoundedCornerShape(9.dp)).padding(horizontal = 9.dp, vertical = 3.dp),
        fontSize = 13.sp, maxLines = 1, color = when (tone) { Tone.GOOD -> p.greenInk; Tone.WAIT -> p.amber; Tone.BAD -> p.red })
}

@Composable
fun ShareBar(share: Float, color: Color = palette.green, modifier: Modifier = Modifier) =
    Box(modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(palette.fill)) {
        Box(Modifier.fillMaxWidth(share.coerceIn(0f, 1f)).fillMaxHeight().clip(CircleShape).background(color))
    }

/** One choice out of a few, as chips that scroll when they do not fit. */
@Composable
fun <T> Chips(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) =
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (value, title) -> Chip(title, value == selected) { onSelect(value) } }
    }

@Composable
fun Chip(title: String, on: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) =
    Box(modifier.clip(RoundedCornerShape(12.dp)).background(if (on) palette.green else palette.card).selectable(on, onClick = onClick).heightIn(min = 42.dp).padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center) {
        Text(title, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (on) Color.White else palette.ink)
    }

@Composable
fun BigButton(title: String, icon: ImageVector? = null, modifier: Modifier = Modifier.fillMaxWidth(), quiet: Boolean = false, enabled: Boolean = true, busy: Boolean = false, onClick: () -> Unit) =
    Row(modifier.alpha(if (enabled || busy) 1f else 0.45f).clip(RoundedCornerShape(15.dp)).background(if (quiet) palette.fill else palette.green)
        .clickable(enabled = enabled && !busy, onClick = onClick).heightIn(min = if (quiet) 48.dp else 52.dp).padding(horizontal = 10.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        val color = if (quiet) palette.ink else Color.White
        if (busy) CircularProgressIndicator(Modifier.size(24.dp), color = color, strokeWidth = 3.dp)
        else {
            if (icon != null) { Icon(icon, null, Modifier.size(21.dp), tint = color); Spacer(Modifier.width(8.dp)) }
            Text(title, color = color, fontSize = if (quiet) 15.sp else 17.sp, fontWeight = if (quiet) FontWeight.Medium else FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }

/** The main action, always in reach under the page. */
@Composable
fun BottomBar(content: @Composable ColumnScope.() -> Unit) = Column(Modifier.fillMaxWidth().background(palette.page)) {
    CardLine()
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

/** A big choice: a picture, a title and one line about it. */
@Composable
fun WayRow(icon: ImageVector, title: String, note: String, on: Boolean = false, onClick: () -> Unit) =
    Surface(onClick, Modifier.fillMaxWidth(), shape = round, color = palette.card, border = if (on) BorderStroke(2.dp, palette.green) else null) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(48.dp).background(palette.greenSoft, RoundedCornerShape(13.dp)), contentAlignment = Alignment.Center) { Icon(icon, null, tint = palette.greenInk) }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, fontWeight = FontWeight.SemiBold, color = palette.ink)
                Text(note, fontSize = 13.sp, lineHeight = 18.sp, color = palette.muted)
            }
        }
    }

/** A student's mark: green, or red below the pass percent. */
@Composable
fun MarkLabel(earned: Double, possible: Double) = Text(markText(earned, possible), fontWeight = FontWeight.Bold, fontSize = 16.sp,
    color = if (percentOf(earned, possible) < SkillRules.PASS_PERCENT) palette.red else palette.greenInk)

/** The «ways» sheet: a title and a few big choices. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WaysSheet(title: String, close: () -> Unit, content: @Composable ColumnScope.() -> Unit) =
    ModalBottomSheet(close, containerColor = palette.page) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, fontSize = 21.sp, fontWeight = FontWeight.Bold)
            content()
        }
    }

/** A long card inside a lazy list: one row an item, the corners round at its two ends. */
fun <T> LazyListScope.cardRows(list: List<T>, key: (T) -> Any, row: @Composable (T) -> Unit) = itemsIndexed(list, key = { _, x -> key(x) }) { i, x ->
    val top = if (i == 0) 16.dp else 0.dp; val end = if (i == list.size - 1) 16.dp else 0.dp
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(top, top, end, end)).background(palette.card)) { if (i > 0) CardLine(); row(x) }
}

/** The style of a field that may hold a formula alone: written and read from the left, kept at the right edge. */
@Composable
fun formulaStyle(text: String) = LocalTextStyle.current.let { if (Formula.alone(text)) it.copy(textDirection = TextDirection.Ltr, textAlign = TextAlign.Right) else it }

/** A text field on a card. */
@Composable
fun Field(value: String, label: String, modifier: Modifier = Modifier.fillMaxWidth(), number: Boolean = false, singleLine: Boolean = true, onChange: (String) -> Unit) =
    TextField(value, onChange, modifier, label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) }, singleLine = singleLine, shape = RoundedCornerShape(13.dp),
        keyboardOptions = if (number) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default,
        colors = TextFieldDefaults.colors(focusedContainerColor = palette.card, unfocusedContainerColor = palette.card,
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent))

/** Class chips to tick for a test. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ClassChips(app: AppState, selected: List<String>, onChange: (List<String>) -> Unit) {
    val classes = app.store.activeClasses
    if (classes.isEmpty()) { Footer("لا فصول بعد: أضفها من تبويب «الطلاب»."); return }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        classes.forEach { c -> Chip(c.name, c.id in selected) { onChange(if (c.id in selected) selected - c.id else selected + c.id) } }
    }
}
