// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.telecom

import android.os.SystemClock
import android.telecom.Call
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.darkline.phone.ui.durationLabel
import kotlinx.coroutines.delay

/** The call chosen for the main controls is authoritative call state, not list order.
 * In particular a held call must never remain the apparent active caller after a second answer. */
internal object PrismCallPresentation {
    fun primary(calls: List<LiveCall>): LiveCall? =
        calls.firstOrNull { it.state == Call.STATE_RINGING }
            ?: calls.firstOrNull { it.state == Call.STATE_ACTIVE }
            ?: calls.firstOrNull { it.state in setOf(Call.STATE_NEW, Call.STATE_DIALING,
                Call.STATE_CONNECTING, Call.STATE_SELECT_PHONE_ACCOUNT, Call.STATE_PULLING_CALL) }
            ?: calls.firstOrNull { it.state == Call.STATE_HOLDING }
            ?: calls.firstOrNull()

    /** Resume the actual held ID only when Telecom permits it. Do not perform a visual-only
     * switch or force another active connection to be dropped when hold is unsupported. */
    fun mayResumeOther(snapshot: LiveSnapshot, current: LiveCall, target: LiveCall): Boolean {
        if (snapshot.availability != CallAvailability.Ready || current.id == target.id ||
            primary(snapshot.calls)?.id != current.id ||
            snapshot.calls.count { it.state == Call.STATE_ACTIVE } > 1 ||
            snapshot.calls.none { it.id == target.id && it.state == Call.STATE_HOLDING && it.hold } ||
            target.state != Call.STATE_HOLDING || !target.hold) return false
        if (current.state !in setOf(Call.STATE_ACTIVE, Call.STATE_HOLDING) ||
            (current.state == Call.STATE_ACTIVE && !current.hold)) return false
        return snapshot.pendingActions.none { it.startsWith(current.id + ":") || it.startsWith(target.id + ":") }
    }

    fun connectedAnchors(calls: List<LiveCall>): Map<String, Long> = calls
        .filter { it.state in setOf(Call.STATE_ACTIVE, Call.STATE_HOLDING) }
        .mapNotNull { call -> call.connectedElapsed?.takeIf { it >= 0L }?.let { call.id to it } }.toMap()

    fun durations(anchors: Map<String, Long>, elapsedNow: Long): Map<String, Long> = anchors
        .mapNotNull { (id, anchor) -> CallRuntimePolicy.trueDurationSeconds(anchor, elapsedNow)?.let { id to it } }
        .toMap()
}

/** Same elapsedRealtime anchor/tick semantics as the main timer, shared by all visible lines.
 * Holding, switching a sheet, and list order do not alter connection anchors. This clock
 * has no access to Telecom, device settings, or the wall clock. */
@Composable
internal fun rememberPrismCallDurations(calls: List<LiveCall>): Map<String, Long> {
    val anchors = PrismCallPresentation.connectedAnchors(calls)
    var elapsedNow by remember(anchors) { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(anchors) {
        if (anchors.isEmpty()) return@LaunchedEffect
        while (true) {
            val time = SystemClock.elapsedRealtime()
            elapsedNow = time
            val next = anchors.values.minOf { 1_000L - (time - it).coerceAtLeast(0L) % 1_000L }
            delay(next.coerceAtLeast(1L))
        }
    }
    return PrismCallPresentation.durations(anchors, elapsedNow)
}

@Composable
internal fun PrismSecondaryLineCard(call: LiveCall, durationSeconds: Long?, privateIdentity: Boolean,
                                    resume: (() -> Unit)?, tag: String, modifier: Modifier = Modifier,
                                    end: (() -> Unit)? = null) {
    val c = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val name = if (privateIdentity || call.presentation != CallerPresentation.Allowed)
        c.tr("Other call", "Другой вызов") else call.title(c)
    val account = if (privateIdentity || call.presentation != CallerPresentation.Allowed) null
        else call.account?.takeIf(String::isNotBlank)
    val onHold = call.state == Call.STATE_HOLDING
    Surface(modifier.fillMaxWidth().testTag(tag), shape = RoundedCornerShape(16.dp),
        color = colors.surfaceContainerHighest, contentColor = colors.onSurface,
        border = BorderStroke(1.dp, colors.outlineVariant)) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
            val compact = maxWidth < 275.dp || LocalDensity.current.fontScale >= 1.5f
            val info: @Composable () -> Unit = {
                Text(name, Modifier.testTag(tag + "_name"), style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(callState(c, call.state), Modifier.testTag(tag + "_state"), style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (account != null) Text(account, Modifier.testTag(tag + "_sim"), style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                durationSeconds?.let { duration ->
                    Text(durationLabel(duration), Modifier.testTag(tag + "_timer"), style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurfaceVariant, fontFamily = FontFamily.Monospace, maxLines = 1)
                }
            }
            val controls: @Composable () -> Unit = {
                if (resume != null) FilledTonalButton(resume, Modifier.heightIn(min = 48.dp).testTag(tag + "_switch"),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)) {
                    Text(c.tr("Switch", "Переключить"), maxLines = 2)
                } else if (onHold) Text(c.tr("Switch unavailable", "Переключение недоступно"),
                    color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (end != null) OutlinedButton(end, Modifier.heightIn(min = 48.dp).testTag(tag + "_end"),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.error),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)) {
                    Text(c.tr("End this call", "Завершить этот"), maxLines = 2)
                }
            }
            if (compact || end != null) Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                info()
                if (resume != null || onHold || end != null) controls()
            } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) { info() }
                if (resume != null || onHold) Column(Modifier.widthIn(max = 128.dp),
                    horizontalAlignment = Alignment.End) { controls() }
            }
        }
    }
}
