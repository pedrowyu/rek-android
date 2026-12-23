package com.poise.android.rek

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.*
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.poise.android.R

/** REK 3.0 studio palette and shared UI components. */
object Rek {
    val Black = Color(0xFF000000)
    val Card = Color(0xFF101012)
    val CardHigh = Color(0xFF19191D)
    val Line = Color(0xFF2D2D33)
    val Text = Color(0xFFF7F5F5)
    val Sub = Color(0xFFAAAAAF)
    val Primary = Color(0xFFFF4B55)
    val Accent = Color(0xFFFF747B)
    val PrimaryDark = Color(0xFFB81F32)
    val PrimaryPressed = Color(0xFFD32D40)
    // Compatibility names preserve established mixer, cleaner and gallery APIs.
    val Indigo = PrimaryDark
    val Blue = PrimaryPressed
    val Sky = Primary
    val Cyan = Accent
    val Red = Primary
    val Amber = Color(0xFFFFB020)
    val Green = Color(0xFF2BD98A)
    val Brand = Brush.horizontalGradient(listOf(PrimaryDark, PrimaryPressed))
    val Display = FontFamily(Font(R.font.rajdhani_bold, FontWeight.Bold), Font(R.font.rajdhani_semibold, FontWeight.SemiBold))
}

fun clock(seconds: Long) = if (seconds >= 3600) "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)
    else "%02d:%02d".format(seconds / 60, seconds % 60)

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) =
    Text(text.uppercase(), modifier = modifier, color = Rek.Sub, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.6.sp)

@Composable
fun Badge(text: String, color: Color) {
    Text(text, color = color, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false,
        modifier = Modifier.clip(RoundedCornerShape(50)).background(color.copy(alpha = 0.14f)).padding(horizontal = 9.dp, vertical = 3.dp))
}

/** Collapsible "drawer" card: title, one-line summary of current values, optional status badge. */
@Composable
fun Drawer(key: String, title: String, summary: String, badge: Pair<String, Color>? = null,
           initiallyOpen: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    var open by remember(key) { mutableStateOf(initiallyOpen) } // beta9: no saved drawer state
    val turn by animateFloatAsState(if (open) 180f else 0f, label = "chevron")
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Rek.Card)
        .border(1.dp, if (open) Rek.Blue.copy(alpha = 0.55f) else Rek.Line, RoundedCornerShape(20.dp))) {
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = title) { open = !open }.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(title, fontFamily = Rek.Display, fontWeight = FontWeight.Bold, fontSize = 20.sp, color = Rek.Text, maxLines = 1, modifier = Modifier.weight(1f, fill = false))
                    badge?.let { Badge(it.first, it.second) }
                }
                Text(summary, color = Rek.Sub, fontSize = 13.sp, maxLines = 1)
            }
            Icon(Icons.Default.KeyboardArrowDown, contentDescription = null, tint = Rek.Sky, modifier = Modifier.rotate(turn))
        }
        AnimatedVisibility(open, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
        }
    }
}

/** Pill toggle; selected pills use the brand gradient. */
@Composable
fun Pill(label: String, selected: Boolean, enabled: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Box(modifier.alpha(if (enabled) 1f else 0.45f).clip(shape)
        .then(if (selected) Modifier.background(Rek.Brand) else Modifier.background(Rek.CardHigh).border(1.dp, Rek.Line, shape))
        .clickable(enabled = enabled, role = Role.Button) { onClick() }.padding(horizontal = 14.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center) {
        Text(label, color = if (selected) Color.White else Rek.Text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
fun <T> Segmented(options: List<Pair<T, String>>, selected: T, enabled: Boolean, onSelect: (T) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (value, label) -> Pill(label, value == selected, enabled, Modifier.weight(1f)) { onSelect(value) } }
    }
}

/** Caixa de seleção com nomes completos (2.0: fonte do microfone). */
@Composable
fun <T> SelectBox(options: List<Pair<T, String>>, selected: T, enabled: Boolean, onSelect: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val label = options.firstOrNull { it.first == selected }?.second ?: ""
    Box(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().alpha(if (enabled) 1f else 0.45f).clip(RoundedCornerShape(14.dp))
            .background(Rek.CardHigh).border(1.dp, Rek.Line, RoundedCornerShape(14.dp))
            .clickable(enabled = enabled, role = Role.Button) { open = true }.padding(horizontal = 14.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = Rek.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Icon(Icons.Default.KeyboardArrowDown, contentDescription = null, tint = Rek.Sky)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { (value, name) ->
                DropdownMenuItem(text = { Text(name, color = if (value == selected) Rek.Cyan else Rek.Text,
                    fontWeight = if (value == selected) FontWeight.Bold else FontWeight.Normal) },
                    onClick = { open = false; onSelect(value) })
            }
        }
    }
}

@Composable
fun Toggle(title: String, detail: String? = null, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Switch) { onChange(!checked) }, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Rek.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            detail?.let { Text(it, color = Rek.Sub, fontSize = 12.sp) }
        }
        Switch(checked, onChange, enabled = enabled, colors = SwitchDefaults.colors(checkedThumbColor = Color.White,
            checkedTrackColor = Rek.Blue, uncheckedThumbColor = Rek.Sub, uncheckedTrackColor = Rek.CardHigh, uncheckedBorderColor = Rek.Line))
    }
}

@Composable
fun Level(title: String, value: String, current: Float, range: ClosedFloatingPointRange<Float> = 0f..1f, enabled: Boolean = true,
          steps: Int = 0, hint: String? = null, onChange: (Float) -> Unit) {
    Column {
        Row(Modifier.fillMaxWidth()) {
            Text(title, color = Rek.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text(value, color = Rek.Cyan, fontSize = 15.sp, fontFamily = Rek.Display, fontWeight = FontWeight.Bold)
        }
        Slider(current, onChange, enabled = enabled, valueRange = range, steps = steps, colors = SliderDefaults.colors(
            thumbColor = Color.White, activeTrackColor = Rek.Sky, inactiveTrackColor = Rek.Line,
            activeTickColor = Color.Transparent, inactiveTickColor = Color.Transparent))
        hint?.let { Text(it, color = Rek.Sub, fontSize = 12.sp) }
    }
}

/** Horizontal level meter (-60..0 dBFS). */
@Composable
fun Meter(label: String, db: Float?, color: Color, note: String? = null) {
    val target = (((db ?: -120f) + 60f) / 60f).coerceIn(0f, 1f)
    val level by animateFloatAsState(target, animationSpec = tween(180), label = "meter")
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(Modifier.fillMaxWidth()) {
            Text(label, color = Rek.Text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text(note ?: if (db == null || db <= -119f) "—" else "%.0f dB".format(db), color = Rek.Sub, fontSize = 12.sp)
        }
        Box(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(50)).background(Rek.Line)) {
            Box(Modifier.fillMaxWidth(level).fillMaxHeight().clip(RoundedCornerShape(50)).background(Brush.horizontalGradient(listOf(Rek.Blue, color))))
        }
    }
}

/** Big record button: red dot when idle, red stop square while recording, spinner while saving.
 *  While recording a soft red halo breathes behind it (Beta 17 faded the whole button instead). */
@Composable
fun RecordButton(active: Boolean, finalizing: Boolean, paused: Boolean, onClick: () -> Unit) {
    val pulse = rememberInfiniteTransition(label = "pulse")
    val halo by pulse.animateFloat(0.85f, 1.1f, infiniteRepeatable(tween(1100), RepeatMode.Reverse), label = "halo")
    Box(Modifier.size(136.dp), contentAlignment = Alignment.Center) {
        if (active && !paused && !finalizing) Box(Modifier.size(136.dp).graphicsLayer { scaleX = halo; scaleY = halo }
            .clip(CircleShape).background(Rek.Red.copy(alpha = 0.16f)))
        Box(Modifier.size(112.dp).clip(CircleShape)
            .background(if (active) Rek.Primary else Rek.PrimaryPressed)
            .border(2.dp, Rek.Accent.copy(alpha = .48f), CircleShape)
            .clickable(enabled = !finalizing, role = Role.Button, onClickLabel = if (active) "Stop" else "Record") { onClick() },
            contentAlignment = Alignment.Center) {
            Box(Modifier.size(102.dp).clip(CircleShape).background(Rek.Black), contentAlignment = Alignment.Center) {
                when {
                    finalizing -> CircularProgressIndicator(color = Rek.Cyan, strokeWidth = 3.dp, modifier = Modifier.size(40.dp))
                    active -> Box(Modifier.size(34.dp).clip(RoundedCornerShape(8.dp)).background(Rek.Red))
                    else -> Box(Modifier.size(46.dp).clip(CircleShape).background(Rek.Red))
                }
            }
        }
    }
}

/** Small status pill with a coloured dot. */
@Composable
fun StatusPill(text: String, color: Color) {
    Row(Modifier.clip(RoundedCornerShape(50)).background(color.copy(alpha = 0.14f)).padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(color))
        Text(text, color = color, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
    }
}

/** Toggle tile used in the "What to record" grid. */
@Composable
fun Tile(title: String, detail: String, on: Boolean, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    Column(modifier.alpha(if (enabled) 1f else 0.45f).clip(shape)
        .background(if (on) Rek.Blue.copy(alpha = 0.18f) else Rek.Card)
        .border(1.dp, if (on) Rek.Sky.copy(alpha = 0.7f) else Rek.Line, shape)
        .clickable(enabled = enabled, role = Role.Switch) { onClick() }.padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = Rek.Text, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, modifier = Modifier.weight(1f))
            Box(Modifier.size(10.dp).clip(CircleShape).background(if (on) Rek.Cyan else Rek.Line))
        }
        Text(if (on) detail else "—", color = Rek.Sub, fontSize = 12.sp, maxLines = 1)
    }
}

@Composable
fun ActionButton(text: String, modifier: Modifier = Modifier, primary: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Box(modifier.heightIn(min = 46.dp).alpha(if (enabled) 1f else 0.45f).clip(shape)
        .then(if (primary) Modifier.background(Rek.Brand) else Modifier.background(Rek.CardHigh).border(1.dp, Rek.Line, shape))
        .clickable(enabled = enabled, role = Role.Button) { onClick() }.padding(horizontal = 14.dp, vertical = 13.dp),
        contentAlignment = Alignment.Center) {
        Text(text, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

/**
 * OBS-style VU meter (Beta 22): segmented bar, green below -12 dB, yellow to -3 dB, red above.
 * [peakDb] draws a white marker at the held peak; [clipping] lights the red clip lamp.
 * Levels are post-fader (after the channel slider), computed by [MixerMath]. The caller feeds
 * [db] through [MeterSmoother] once per display frame (~60 fps, from 20 Hz backend samples);
 * the boundary segment is tinted partially so that motion reads as continuous, not stepped.
 */
@Composable
fun VuMeter(db: Float?, peakDb: Float?, clipping: Boolean, muted: Boolean = false) {
    val segments = 28
    val lit = MixerMath.fraction(db)
    val peakAt = MixerMath.fraction(peakDb)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.weight(1f).height(14.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            repeat(segments) { i ->
                val at = (i + 1f) / segments
                val segDb = MixerMath.FLOOR_DB + at * -MixerMath.FLOOR_DB
                val zoneColor = when (MixerMath.zone(segDb)) { 2 -> Rek.Red; 1 -> Rek.Amber; else -> Rek.Green }
                val fill = (lit * segments - i).coerceIn(0f, 1f)
                val isPeak = peakDb != null && kotlin.math.abs(at - peakAt) < 1f / segments
                Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(2.dp))
                    .background(when {
                        muted -> Rek.Line
                        fill > 0f -> lerp(Rek.Line, zoneColor, fill)
                        isPeak -> Color.White
                        else -> Rek.Line
                    })
                    .then(if (isPeak && fill > 0f) Modifier.border(1.dp, Color.White, RoundedCornerShape(2.dp)) else Modifier))
            }
        }
        Box(Modifier.size(12.dp).clip(CircleShape)
            .background(if (clipping) Rek.Red else Rek.Line)
            .border(1.dp, if (clipping) Rek.Red else Rek.Sub.copy(alpha = 0.4f), CircleShape))
    }
}
