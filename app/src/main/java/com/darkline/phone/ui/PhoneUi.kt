// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import com.darkline.phone.R
import java.text.DateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

internal enum class PhoneGlyph {
    Call, History, Person, Keypad, AnswerMachine, Settings, Search, Back, More,
    Add, In, Out, Missed, Block, Delete, Close, Copy, Paste, Video, Chevron, Shield, Link, Tune,
    Microphone, Speaker, Headset, Bluetooth, Hold, Play, Swap, Merge, Silent,
}

@Composable
internal fun Glyph(
    type: PhoneGlyph,
    modifier: Modifier = Modifier.size(24.dp),
    tint: Color = LocalContentColor.current,
) {
    Canvas(modifier) {
        val sx = size.width / 24
        val sy = size.height / 24
        val stroke = minOf(sx, sy) * 1.65f
        fun o(x: Number, y: Number) = Offset(x.toFloat() * sx, y.toFloat() * sy)
        fun line(x1: Number, y1: Number, x2: Number, y2: Number) =
            drawLine(tint, o(x1, y1), o(x2, y2), stroke, StrokeCap.Round)
        fun circle(x: Number, y: Number, radius: Number, fill: Boolean = false) =
            drawCircle(tint, radius.toFloat() * sx, o(x, y), style = if (fill) androidx.compose.ui.graphics.drawscope.Fill else Stroke(stroke))
        fun path(vararg points: Pair<Number, Number>, close: Boolean = false) {
            val p = Path()
            points.firstOrNull()?.let { p.moveTo(it.first.toFloat() * sx, it.second.toFloat() * sy) }
            for ((x, y) in points.drop(1)) p.lineTo(x.toFloat() * sx, y.toFloat() * sy)
            if (close) p.close()
            drawPath(p, tint, style = Stroke(stroke, cap = StrokeCap.Round))
        }
        when (type) {
            PhoneGlyph.Call -> {
                // Quiet rounded handset, drawn as an original filled vector.
                val receiver = Path().apply {
                    moveTo(5.8f * sx, 3.4f * sy)
                    cubicTo(4.5f * sx, 3.2f * sy, 3.4f * sx, 4.4f * sy, 3.4f * sx, 6.0f * sy)
                    cubicTo(3.5f * sx, 11.1f * sy, 7.0f * sx, 16.4f * sy, 11.5f * sx, 19.2f * sy)
                    cubicTo(14.2f * sx, 20.9f * sy, 17.6f * sx, 21.5f * sy, 19.4f * sx, 20.6f * sy)
                    cubicTo(20.2f * sx, 20.2f * sy, 20.6f * sx, 19.6f * sy, 20.6f * sx, 18.6f * sy)
                    lineTo(20.6f * sx, 17.0f * sy)
                    cubicTo(20.6f * sx, 16.3f * sy, 20.2f * sx, 15.8f * sy, 19.6f * sx, 15.6f * sy)
                    lineTo(16.6f * sx, 14.4f * sy)
                    cubicTo(16.0f * sx, 14.1f * sy, 15.4f * sx, 14.3f * sy, 14.9f * sx, 14.8f * sy)
                    lineTo(13.6f * sx, 16.3f * sy)
                    cubicTo(10.9f * sx, 15.0f * sy, 9.0f * sx, 13.1f * sy, 7.7f * sx, 10.4f * sy)
                    lineTo(9.2f * sx, 9.0f * sy)
                    cubicTo(9.7f * sx, 8.5f * sy, 9.9f * sx, 7.9f * sy, 9.6f * sx, 7.3f * sy)
                    lineTo(8.4f * sx, 4.4f * sy)
                    cubicTo(8.1f * sx, 3.7f * sy, 7.6f * sx, 3.4f * sy, 6.9f * sx, 3.4f * sy)
                    close()
                }
                drawPath(receiver, tint)
            }
            PhoneGlyph.History -> {
                circle(12, 12, 8.5)
                line(12, 7, 12, 12)
                line(12, 12, 16, 12)
            }
            PhoneGlyph.Person -> {
                circle(12, 7.5, 3.3)
                path(4 to 20, 5 to 17, 7 to 15.1, 10 to 14, 14 to 14, 17 to 15.1, 19 to 17, 20 to 20)
            }
            PhoneGlyph.Microphone -> {
                drawRoundRect(tint, o(9, 3), Size(6 * sx, 11 * sy), CornerRadius(3 * sx), style=Stroke(stroke))
                path(5 to 11, 6 to 15, 9 to 17, 12 to 18, 15 to 17, 18 to 15, 19 to 11)
                line(12,18,12,21); line(9,21,15,21)
            }
            PhoneGlyph.Speaker -> {
                path(3 to 9, 7 to 9, 12 to 5, 12 to 19, 7 to 15, 3 to 15, close=true)
                path(15 to 9, 17 to 12, 15 to 15); path(18 to 6, 21 to 12, 18 to 18)
            }
            PhoneGlyph.Headset -> {
                path(4 to 15, 4 to 10, 5 to 7, 8 to 4, 12 to 3, 16 to 4, 19 to 7, 20 to 10, 20 to 15)
                drawRoundRect(tint, o(3, 12), Size(5 * sx, 8 * sy), CornerRadius(1.5f * sx), style = Stroke(stroke))
                drawRoundRect(tint, o(16, 12), Size(5 * sx, 8 * sy), CornerRadius(1.5f * sx), style = Stroke(stroke))
            }
            PhoneGlyph.Bluetooth -> {
                path(6 to 6, 18 to 17, 12 to 22, 12 to 2, 18 to 7, 6 to 18)
            }
            PhoneGlyph.Hold -> { line(8,5,8,19); line(16,5,16,19) }
            PhoneGlyph.Play -> path(7 to 5, 18 to 12, 7 to 19, close=true)
            PhoneGlyph.Swap -> { path(3 to 8,20 to 8,16 to 4); path(21 to 16,4 to 16,8 to 20) }
            PhoneGlyph.Merge -> {path(4 to 20,12 to 12,12 to 4); path(20 to 20,12 to 12); path(8 to 8,12 to 4,16 to 8)}
            PhoneGlyph.Silent -> {path(4 to 16,6 to 14,7 to 8,10 to 5,14 to 5,17 to 8,18 to 14,20 to 16); line(4,16,20,16); line(10,20,14,20); line(3,3,21,21)}
            PhoneGlyph.Keypad -> for (x in listOf(6, 12, 18)) for (y in listOf(6, 12, 18)) circle(x, y, 1.45, true)
            PhoneGlyph.AnswerMachine -> {
                circle(6.5, 11, 3.4)
                circle(17.5, 11, 3.4)
                line(6.5, 14.4, 17.5, 14.4)
            }
            PhoneGlyph.Settings -> {
                circle(12, 12, 3.1)
                val gear = Path()
                repeat(32) { i ->
                    val angle = i * Math.PI / 16.0
                    val radius = if (i % 4 in 1..2) 9.7 else 7.9
                    val point = o(12 + radius * kotlin.math.cos(angle), 12 + radius * kotlin.math.sin(angle))
                    if (i == 0) gear.moveTo(point.x, point.y) else gear.lineTo(point.x, point.y)
                }
                gear.close()
                drawPath(gear, tint, style = Stroke(stroke, join = androidx.compose.ui.graphics.StrokeJoin.Round))
            }
            PhoneGlyph.Search -> {
                circle(10.3, 10.3, 5.7)
                line(14.8, 14.8, 20.6, 20.6)
            }
            PhoneGlyph.Back -> {
                path(10 to 5, 3 to 12, 10 to 19)
                line(3, 12, 21, 12)
            }
            PhoneGlyph.More -> for (y in listOf(5, 12, 19)) circle(12, y, 1.4, true)
            PhoneGlyph.Add -> { line(5, 12, 19, 12); line(12, 5, 12, 19) }
            PhoneGlyph.In -> { line(18, 6, 6, 18); path(6 to 9, 6 to 18, 15 to 18) }
            PhoneGlyph.Out -> { line(6, 18, 18, 6); path(9 to 6, 18 to 6, 18 to 15) }
            PhoneGlyph.Missed -> { path(3 to 7, 11 to 15, 20 to 6); path(13 to 6, 20 to 6, 20 to 13) }
            PhoneGlyph.Block -> { circle(12, 12, 8); line(6.5, 6.5, 17.5, 17.5) }
            PhoneGlyph.Delete -> {
                path(20 to 5, 8 to 5, 2.7 to 12, 8 to 19, 20 to 19, close = true)
                line(10, 9, 16, 15); line(16, 9, 10, 15)
            }
            PhoneGlyph.Close -> { line(6, 6, 18, 18); line(18, 6, 6, 18) }
            PhoneGlyph.Copy -> {
                path(7 to 5, 7 to 3, 21 to 3, 21 to 17, 19 to 17)
                drawRoundRect(tint, o(3, 7), Size(13 * sx, 14 * sy), CornerRadius(2 * sx), style = Stroke(stroke))
            }
            PhoneGlyph.Paste -> {
                path(8 to 5, 4 to 5, 4 to 21, 20 to 21, 20 to 5, 16 to 5)
                drawRoundRect(tint, o(8, 3), Size(8 * sx, 5 * sy), CornerRadius(1.5f * sx), style = Stroke(stroke))
                line(8, 12, 16, 12); line(8, 16, 16, 16)
            }
            PhoneGlyph.Video -> {
                drawRoundRect(tint, o(3, 7), Size(12 * sx, 10 * sy), CornerRadius(2 * sx), style = Stroke(stroke))
                path(15 to 10, 21 to 7, 21 to 17, 15 to 14)
            }
            PhoneGlyph.Chevron -> path(9 to 6, 15 to 12, 9 to 18)
            PhoneGlyph.Shield -> path(12 to 3, 20 to 6, 19 to 14, 17 to 18, 12 to 21, 7 to 18, 5 to 14, 4 to 6, close = true)
            PhoneGlyph.Link -> {
                path(10 to 7, 13 to 4, 17 to 4, 20 to 7, 20 to 11, 17 to 14)
                path(7 to 10, 4 to 13, 4 to 17, 7 to 20, 11 to 20, 14 to 17)
                line(9, 15, 15, 9)
            }
            PhoneGlyph.Tune -> {
                line(4, 7, 20, 7); line(4, 17, 20, 17)
                circle(9, 7, 2.2, true); circle(15, 17, 2.2, true)
            }
        }
    }
}

@Composable
internal fun GlyphButton(type: PhoneGlyph, description: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    IconButton(onClick = onClick, modifier = modifier.semantics { contentDescription = description }, enabled = enabled) { Glyph(type) }
}

@Composable
internal fun CallIcon(kind: CallKind, video: Boolean, modifier: Modifier = Modifier) {
    val (glyph, tone) = when (kind) {
        CallKind.Incoming -> PhoneGlyph.In to MaterialTheme.colorScheme.primary
        CallKind.Outgoing -> PhoneGlyph.Out to MaterialTheme.colorScheme.primary
        CallKind.Missed -> PhoneGlyph.Missed to MaterialTheme.colorScheme.error
        CallKind.Rejected, CallKind.Blocked -> PhoneGlyph.Block to MaterialTheme.colorScheme.error
        CallKind.Voicemail -> PhoneGlyph.AnswerMachine to MaterialTheme.colorScheme.tertiary
        CallKind.Other -> PhoneGlyph.Call to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Box(modifier.size(39.dp).background(tone.copy(alpha = 0.08f), CircleShape), contentAlignment = Alignment.Center) {
        Glyph(if (video) PhoneGlyph.Video else glyph, Modifier.size(20.dp), tone)
    }
}

internal val CallKind.title
    get() = when (this) {
        CallKind.Incoming -> R.string.ui_call_in
        CallKind.Outgoing -> R.string.ui_call_out
        CallKind.Missed -> R.string.ui_call_missed
        CallKind.Rejected -> R.string.ui_call_rejected
        CallKind.Blocked -> R.string.ui_call_blocked
        CallKind.Voicemail -> R.string.ui_call_voicemail
        CallKind.Other -> R.string.ui_call_other
    }

internal fun timeLabel(date: Long): String = java.text.SimpleDateFormat("HH:mm",Locale.getDefault()).format(Date(date))

internal fun exactTimeLabel(date: Long): String = DateFormat.getTimeInstance(DateFormat.MEDIUM).format(Date(date))

@Composable
internal fun eventDate(date: Long): String {
    val (zone,today)=LocalCallCalendar.current
    val day=java.time.Instant.ofEpochMilli(date).atZone(zone).toLocalDate()
    return when(day){today->stringResource(R.string.ui_today);today.minusDays(1)->stringResource(R.string.ui_yesterday)
        else->DateFormat.getDateInstance(DateFormat.MEDIUM).apply{timeZone=java.util.TimeZone.getTimeZone(zone)}.format(Date(date))}
}

internal fun durationLabel(seconds: Long): String {
    val h = TimeUnit.SECONDS.toHours(seconds)
    val m = TimeUnit.SECONDS.toMinutes(seconds) % 60
    val s = seconds % 60
    return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.ROOT, "%d:%02d", m, s)
}

@Composable
internal fun StateContent(glyph: PhoneGlyph, title: Int, body: Int? = null, button: Int? = null, onClick: (() -> Unit)? = null) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 46.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        Box(
            Modifier.size(60.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Glyph(glyph, Modifier.size(27.dp), MaterialTheme.colorScheme.primary)
        }
        Text(stringResource(title), textAlign = TextAlign.Center,
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Medium, letterSpacing = (-0.25).sp))
        body?.let {
            Text(stringResource(it), Modifier.widthIn(max = 385.dp), textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (button != null && onClick != null) FilledTonalButton(onClick) { Text(stringResource(button)) }
    }
}

@Composable
internal fun PermissionCard(title: Int, details: Int, action: Int, onClick: () -> Unit, settings: (() -> Unit)? = null) {
    Surface(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Glyph(PhoneGlyph.Shield, Modifier.size(20.dp))
                Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
            }
            Text(stringResource(details), style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = onClick, modifier = Modifier.weight(1f)) {
                    Text(stringResource(action), textAlign = TextAlign.Center)
                }
                if (settings != null) TextButton(onClick = settings, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.ui_system_settings), textAlign = TextAlign.Center)
                }
            }
        }
    }
}

@Composable
internal fun SectionLabel(text: String, modifier: Modifier = Modifier, trailing: @Composable (RowScope.() -> Unit)? = null) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Text(text, modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelLarge.copy(letterSpacing = 0.sp, fontWeight = FontWeight.Medium), color = MaterialTheme.colorScheme.onSurfaceVariant)
        trailing?.invoke(this)
    }
}
