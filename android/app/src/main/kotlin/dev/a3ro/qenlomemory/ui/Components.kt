package dev.a3ro.qenlomemory.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.a3ro.qenlomemory.data.Sources
import dev.a3ro.qenlomemory.engine.Kind
import dev.a3ro.qenlomemory.engine.Memory
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

/** The mark: a ring (the store) with one point on it (a memory coming back). */
@Composable
fun Mark(size: Dp = 20.dp, ring: Color = Q.c.ink, point: Color = Q.c.accent) {
    Canvas(Modifier.size(size)) {
        val r = this.size.minDimension / 2 * 0.72f
        drawCircle(ring, radius = r, style = Stroke(width = this.size.minDimension * 0.11f))
        val a = Math.toRadians(45.0)
        drawCircle(point, radius = this.size.minDimension * 0.14f,
            center = Offset(center.x + r * cos(a).toFloat(), center.y + r * sin(a).toFloat()))
    }
}

@Composable
fun Line() = Box(Modifier.fillMaxWidth().height(1.dp).background(Q.c.line))

@Composable
fun Label(text: String, modifier: Modifier = Modifier, color: Color = Q.c.inkSoft) =
    Text(text, modifier, style = Type.label, color = color)

/** a source's pale identity tint as a small dot, then its name. */
@Composable
fun SourceTag(agent: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(tintFor(agent)))
        Spacer(Modifier.width(6.dp))
        Label(Sources.label(agent))
    }
}

@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Box(
        modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(10.dp))
            .background(if (enabled) Q.c.primary else Q.c.line)
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = Type.strong, color = if (enabled) Q.c.onPrimary else Q.c.inkFaint) }
}

@Composable
fun QuietButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, color: Color = Q.c.ink) {
    Box(
        modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(10.dp)).border(1.dp, Q.c.line, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick).padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = Type.strong, color = color) }
}

@Composable
fun Field(value: String, onChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier, lines: Int = 1) {
    Box(
        modifier.fillMaxWidth().heightIn(min = if (lines > 1) 120.dp else 48.dp)
            .clip(RoundedCornerShape(10.dp)).background(Q.c.surface).border(1.dp, Q.c.line, RoundedCornerShape(10.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        if (value.isEmpty()) Text(placeholder, style = Type.body, color = Q.c.inkFaint)
        BasicTextField(value, onChange, Modifier.fillMaxWidth(), textStyle = Type.body.copy(color = Q.c.ink),
            singleLine = lines == 1, minLines = 1, maxLines = if (lines == 1) 1 else 12, cursorBrush = SolidColor(Q.c.ink))
    }
}

/** one memory in a list: its words, then source, date and kind; a recall score on the right, in the accent. */
@Composable
fun MemoryRow(m: Memory, score: Double?, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Text(m.text, Modifier.weight(1f), style = Type.body, color = Q.c.ink, maxLines = 4, overflow = TextOverflow.Ellipsis)
            if (score != null) {
                Spacer(Modifier.width(12.dp))
                Text("%.2f".format(Locale.ROOT, score), style = Type.figure, color = Q.c.accent, textAlign = TextAlign.End)
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SourceTag(m.agent)
            Label(day(m.created))
            Label(kindWord(m.kind))
            if (m.contestedBy != null) Label("newer note disagrees", color = Q.c.danger)
            else if (m.tentative) Label("not confirmed")
        }
    }
}

/** the words the app uses for qenlo-memory's four kinds. */
fun kindWord(k: Kind) = when (k) {
    Kind.SEMANTIC -> "Fact"
    Kind.EPISODIC -> "Event"
    Kind.PROCEDURAL -> "How-to"
    Kind.LONG_TERM -> "About me"
}

private val DAY = DateTimeFormatter.ofPattern("d MMM", Locale.getDefault())
private val DAY_YEAR = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.getDefault())

fun day(ms: Long, today: LocalDate = LocalDate.now()): String {
    val d = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate()
    return when {
        d == today -> "Today"
        d == today.minusDays(1) -> "Yesterday"
        d.year == today.year -> DAY.format(d)
        else -> DAY_YEAR.format(d)
    }
}

/** the block added to a message when you insert memories into an AI app. */
fun contextBlock(memories: List<Memory>): String = buildString {
    append("Context from my notes:\n")
    memories.forEach { append("- ").append(it.text.replace('\n', ' ')).append('\n') }
}.trimEnd()
