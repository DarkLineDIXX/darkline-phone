// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.telecom

import android.os.SystemClock
import android.telecom.Call
import android.telecom.VideoProfile
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.snap
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.darkline.phone.quickreply.ReplyChoice
import com.darkline.phone.ui.Glyph
import com.darkline.phone.ui.PhoneGlyph
import com.darkline.phone.ui.durationLabel
import com.darkline.phone.ui.LocalPrismRenderPolicy
import com.darkline.phone.ui.prismMaterialFace
import com.darkline.phone.ui.prismPointerVisualFeedback
import com.darkline.phone.ui.rememberPrismSceneMotion
import com.darkline.phone.ui.prismSceneLight
import com.darkline.phone.ui.LocalPrismSceneProgress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * PRISM: edge-to-edge portrait, readable dark scrim and a separate lower console.
 * All state/actions come from the supplied snapshot/bindings; no direct Telecom or
 * SMS operation exists in this renderer. The lab uses the very same surfaces.
 */
@Composable
internal fun CallScreen(snapshot: LiveSnapshot, keypad: Boolean, locked: Boolean,
                        showKeypad: (Boolean) -> Unit, bindings: CallScreenBindings,
                        banner: (@Composable () -> Unit)? = null, proximityProtected: Boolean = false,
                        initialReplyCallId: String? = null, onInitialReplyConsumed: (String) -> Unit = {}) {
    val c = LocalContext.current
    val call = PrismCallPresentation.primary(snapshot.calls) ?: return
    val otherLines = snapshot.calls.filter { it.id != call.id }
    val incoming = call.state == Call.STATE_RINGING
    val live = call.state == Call.STATE_ACTIVE
    val held = call.state == Call.STATE_HOLDING
    val connecting = call.state in setOf(Call.STATE_DIALING, Call.STATE_CONNECTING, Call.STATE_SELECT_PHONE_ACCOUNT)
    val ending = call.state in setOf(Call.STATE_DISCONNECTED, Call.STATE_DISCONNECTING)
    val privateIdentity = locked || call.presentation != CallerPresentation.Allowed
    val title = when {
        locked -> bindings.lockedName(call) ?: c.tr("Phone call", "Вызов")
        call.conference -> c.tr("Conference", "Конференция")
        call.presentation == CallerPresentation.Restricted -> c.tr("Private number", "Номер скрыт")
        call.presentation == CallerPresentation.Unknown -> c.tr("Unknown caller", "Неизвестный абонент")
        else -> call.knownContactName?.takeIf { it.isNotBlank() } ?: call.title(c)
    }
    val subtitle = if (privateIdentity) null else call.number?.takeIf { it.isNotBlank() && it != title }
    val account = if (privateIdentity) null else call.account?.takeUnless(String::isBlank)
    val pending = snapshot.pendingActions.any { it.startsWith(call.id + ":") }
    val allowed = !proximityProtected && !pending && snapshot.availability == CallAvailability.Ready
    val latestBindings by rememberUpdatedState(bindings)
    val latestAllowed by rememberUpdatedState(allowed)
    val latestLocked by rememberUpdatedState(locked)
    val latestCall by rememberUpdatedState(call)
    val latestSnapshot by rememberUpdatedState(snapshot)
    var sheet by remember(call.id, call.state, locked, proximityProtected) { mutableStateOf<String?>(null) }
    var localReplySubmitted by remember(call.id, call.state) { mutableStateOf(false) }
    val canReply = incoming && call.presentation == CallerPresentation.Allowed && call.canRespondViaText &&
        bindings.quickReplies != null && bindings.reply != null
    val latestCanReply by rememberUpdatedState(canReply)
    val latestReplyConsumed by rememberUpdatedState(onInitialReplyConsumed)
    fun now() = latestAllowed && latestCall.id == call.id && latestBindings.canActNow(call.id)
    fun privateNow() = now() && !latestLocked && latestBindings.unlockedNow()
    // A lock transition invalidates the preview. Core independently recomputes the actual permitted choice.
    fun replyNow() = now() && latestLocked == !latestBindings.unlockedNow()
    fun closeSheet() { sheet = null }
    fun act(verb: String) { if (now()) latestBindings.action(call.id, verb) }
    fun resumeOther(id: String) {
        val current = latestCall
        val latest = latestSnapshot
        val target = latest.calls.firstOrNull { it.id == id } ?: return
        if (now() && latestBindings.canActNow(id) && PrismCallPresentation.mayResumeOther(latest, current, target)) {
            // Telecom (or the local lab engine) must confirm the new active state. Never select a
            // held line just for display or end the actual active line to manufacture a swap.
            latestBindings.action(id, "resume")
            showKeypad(false)
            closeSheet()
        }
    }
    fun endOther(id: String) {
        val latest = latestSnapshot
        val target = latest.calls.firstOrNull { it.id == id && it.id != latestCall.id } ?: return
        if (privateNow() && latestBindings.canActNow(id) &&
            latest.pendingActions.none { it.startsWith(id + ":") } &&
            CallRuntimePolicy.permitted(CallCommand.End, target.state)) {
            latestBindings.action(id, "end")
            closeSheet()
        }
    }
    fun merge(target: String? = null) {
        val current = latestCall
        val targetEligible = target != null && target in current.mergeTargets &&
            latestSnapshot.calls.any { it.id == target && it.state !in setOf(Call.STATE_DISCONNECTED, Call.STATE_DISCONNECTING) }
        if (now() && (current.state == Call.STATE_ACTIVE || current.state == Call.STATE_HOLDING) &&
            (if (target == null) current.merge else targetEligible)) {
            latestBindings.action(current.id, if (target == null) "merge" else "merge:" + target)
            closeSheet()
        }
    }
    fun openMerge() {
        if (!now()) return
        val current = latestCall
        when {
            current.mergeTargets.size > 1 -> sheet = "merge"
            current.mergeTargets.size == 1 -> merge(current.mergeTargets.single())
            current.merge -> merge()
        }
    }
    fun chooseKeypad(value: Boolean) {
        if (!value || (live && privateNow())) showKeypad(value)
    }
    LaunchedEffect(snapshot.pendingActions, snapshot.operationError) {
        if (!pending && snapshot.operationError != null) localReplySubmitted = false
    }
    LaunchedEffect(canReply) { if (!canReply && sheet == "reply") closeSheet() }
    // A notification can request only the selector, not a Telecom command. The Activity
    // independently validates the request; wait for the exact current call and lock state.
    LaunchedEffect(initialReplyCallId, call.id, canReply, allowed, locked) {
        val requested = initialReplyCallId
        if (requested != null && requested == call.id && canReply && !localReplySubmitted && replyNow()) {
            sheet = "reply"
            latestReplyConsumed(requested)
        }
    }
    DisposableEffect(call.id, keypad, live) { onDispose { latestBindings.endTone(call.id) } }
    LaunchedEffect(call.id, live, locked, proximityProtected) {
        if (!live || locked || proximityProtected) {
            latestBindings.endTone(call.id)
            showKeypad(false)
        }
    }
    BackHandler(sheet != null || (keypad && live)) {
        if (sheet != null) closeSheet() else chooseKeypad(false)
    }

    // One monotonic reading for every visible connection. Held lines retain their own
    // connection anchors, and selecting a sheet or receiving a reordered snapshot never
    // restarts the underlying times.
    val durations = rememberPrismCallDurations(snapshot.calls)
    val elapsed = durations[call.id]?.let(::durationLabel)

    val active = live || held || connecting
    val selectedAudio = snapshot.ports.firstOrNull { it.key == snapshot.selectedPort }
    val routeLabel = if (locked) null else selectedAudio?.label
    fun audioTap() {
        val latest = latestSnapshot
        if (!now() || latest.routePending != null || latest.ports.isEmpty()) return
        val target = AudioPortPolicy.toggleTarget(latest)
        if (target != null) latestBindings.route(target) else sheet = "route"
    }
    val canMerge = (live || held) && (call.merge || call.mergeTargets.isNotEmpty())
    val hasOtherLines = otherLines.isNotEmpty() || call.swap || call.conference
    val switchable = otherLines.filter { allowed && PrismCallPresentation.mayResumeOther(snapshot, call, it) }
    val secondaryContent: (@Composable () -> Unit)? = if (otherLines.isNotEmpty()) {
        {
            val other = otherLines.first()
            PrismSecondaryLineCard(other, durations[other.id], privateIdentity = locked,
                resume = if (other in switchable) ({ resumeOther(other.id) }) else null,
                tag = "call_secondary_0")
        }
    } else null
    val cells: List<PrismTile> = if (!active) emptyList() else listOfNotNull(
        if (call.mute) PrismTile(PhoneGlyph.Microphone,
            if (snapshot.muted) c.tr("Unmute", "Вкл. микрофон") else c.tr("Mute", "Выкл. микрофон"),
            snapshot.muted, allowed, "call_mute") { act("mute") } else null,
        if (!locked) PrismTile(PhoneGlyph.Keypad, c.tr("Keypad", "Клавиши"), keypad,
            live && allowed, "call_keypad", if (!live) c.tr("Unavailable", "Недоступно") else null) {
            chooseKeypad(!keypad)
        } else null,
        if (snapshot.ports.isNotEmpty()) PrismTile(PhoneGlyph.Speaker, c.tr("Audio", "Звук"),
            selectedAudio?.kind == AudioPortKind.SPEAKER,
            allowed && snapshot.routePending == null, "call_audio", routeLabel) { audioTap() } else null,
        if (call.hold && (live || held)) PrismTile(if (held) PhoneGlyph.Play else PhoneGlyph.Hold,
            if (held) c.tr("Resume", "Возобновить") else c.tr("Hold", "Удержать"),
            held, allowed, "call_hold") { act(if (held) "resume" else "hold") } else null,
        if (snapshot.canAdd && (live || held) && !locked) PrismTile(PhoneGlyph.Add,
            c.tr("Add", "Добавить"), false, allowed, "call_add") { if (privateNow()) latestBindings.addCall() } else null,
        when {
            canMerge -> PrismTile(PhoneGlyph.Add, c.tr("Merge", "Объединить"), false, allowed, "call_merge") { openMerge() }
            hasOtherLines -> PrismTile(PhoneGlyph.More,
                if (call.conference) c.tr("Participants", "Участники") else c.tr("Lines", "Линии"),
                false, allowed, "call_more") { if (now()) sheet = "more" }
            !locked && bindings.minimize != null -> PrismTile(PhoneGlyph.More, c.tr("Minimize", "Свернуть"),
                false, allowed, "call_more") { if (privateNow()) latestBindings.minimize?.invoke() }
            else -> null
        }
    )

    val renderPolicy = LocalPrismRenderPolicy.current
    val glassEnabled = renderPolicy.opticsEnabled
    val motionEnabled = renderPolicy.motionEnabled && !locked && !proximityProtected
    // Current state only: never retain outgoing controls, private caller text or commands.
    val sceneKey = listOf(call.id, call.state, call.conference, snapshot.calls.size, sheet, keypad)
    var glassPanelBounds by remember { mutableStateOf<Rect?>(null) }
    var glassEffectReady by remember { mutableStateOf(false) }
    val hero: @Composable (Modifier, Dp) -> Unit = { modifier, anchorReserve ->
        PrismHero(modifier, title, subtitle, account, if (call.conference) c.tr("Conference", "Конференция") else callState(c, call.state),
            call = call, incoming = incoming, privateIdentity = privateIdentity, banner = banner,
            bindings = bindings, lineAction = if (hasOtherLines && !incoming) ({ if (now()) sheet = "more" }) else null,
            lineEnabled = allowed, secondaryContent = secondaryContent, motionEnabled = motionEnabled,
            anchorReserve = anchorReserve)
    }
    val callErrorMessage = if (snapshot.routeError) c.tr("Couldn't switch audio output", "Не удалось переключить звук")
        else when (snapshot.operationError) {
            CallOperationError.Timeout -> c.tr("No confirmation from the phone network.", "Телефонная сеть не подтвердила действие.")
            CallOperationError.Rejected -> c.tr("This action was declined.", "Действие отклонено.")
            CallOperationError.Unavailable -> c.tr("Action unavailable for this call.", "Действие недоступно для этого вызова.")
            null -> null
        }
    val pendingMessage = if (pending) c.tr("Awaiting phone service…", "Ожидание ответа службы телефона…") else null
    val panel: @Composable (Modifier, Dp) -> Unit = { modifier, maxHeight ->
        PrismConsole(modifier, maxHeight, onBounds = { glassPanelBounds = it },
            sceneKey = sceneKey, motionEnabled = motionEnabled, compactBody = !incoming,
            header = if (incoming) null else when (sheet) {
                "route" -> c.tr("Audio output", "Выход звука")
                "more" -> if (call.conference) c.tr("Participants", "Участники") else c.tr("Lines", "Линии")
                "merge" -> c.tr("Merge with", "Объединить с")
                else -> if (keypad && live) c.tr("Touch tones", "Тональный набор")
                    else if (ending) null else c.tr("Call controls", "Управление")
            },
            elapsed = if (incoming) null else elapsed,
            showClose = sheet != null || (keypad && live),
            close = { if (sheet != null) closeSheet() else chooseKeypad(false) },
            body = {
                if (callErrorMessage != null) Text(callErrorMessage,
                    Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
                if (pendingMessage != null) Text(pendingMessage,
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (proximityProtected) {
                    Text(c.tr("Touch protection is active", "Защита от касаний включена"),
                        Modifier.testTag("call_touch_protected").semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (incoming) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                        PrismQuiet(allowed) { act("quiet") }
                    }
                    if (canReply) {
                        TextButton(onClick = { if (replyNow()) sheet = "reply" },
                            enabled = allowed && !localReplySubmitted, modifier = Modifier.fillMaxWidth()
                                .heightIn(min = 48.dp).testTag("call_quick_reply")) {
                            Text(c.tr("Reply with a message", "Ответить сообщением"))
                        }
                    }
                    if (!locked && call.videoSession && VideoProfile.isVideo(call.videoState)) {
                        TextButton({ if (privateNow()) act("answer-video") }, enabled = allowed,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Glyph(PhoneGlyph.Video, Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(c.tr("Answer video", "Принять видео"))
                        }
                    }
                    if (snapshot.calls.size > 1) Text(c.tr("Another call is in progress",
                        "Есть другой активный вызов"), style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else when (sheet) {
                    "route" -> snapshot.ports.forEachIndexed { index, port ->
                        val label = if (locked) c.tr("Audio device", "Аудиоустройство") + " " + (index + 1) else port.label
                        PrismOption(label, selected = snapshot.selectedPort == port.key,
                            enabled = allowed && snapshot.routePending == null,
                            modifier = Modifier.testTag("call_port_" + index),
                            routeKind = if (locked) AudioPortKind.UNKNOWN else port.kind) {
                            val actual = latestSnapshot
                            if (now() && actual.routePending == null && actual.ports.any { it.key == port.key }) {
                                latestBindings.route(port.key); closeSheet()
                            }
                        }
                    }
                    "more" -> {
                        if (call.conference) {
                            val countText = if (call.participants.isEmpty()) c.tr("Participant details unavailable", "Данные участников недоступны")
                                else c.tr("Participants: ", "Участников: ") + call.participants.size
                            Text(countText, Modifier.testTag("call_participant_count"),
                                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.titleSmall)
                            if (!locked) call.participants.forEachIndexed { index, participant ->
                                val label = participant.name ?: c.tr("Participant ", "Участник ") + (index + 1)
                                Column(Modifier.fillMaxWidth().testTag("call_participant_" + index).padding(vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(label, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    participant.state?.let { Text(callState(c, it), color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        style = MaterialTheme.typography.labelMedium) }
                                }
                            }
                        }
                        if (canMerge)
                            PrismOption(c.tr("Merge calls", "Объединить"), enabled = allowed) { openMerge() }
                        else if (snapshot.calls.size > 1 && !call.conference)
                            Text(c.tr("Merging is unavailable now", "Объединение сейчас недоступно"),
                                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                        if (call.swap && (call.conference || switchable.isEmpty()))
                            PrismOption(c.tr("Swap calls", "Поменять линии местами"), enabled = allowed) {
                                if (now()) { act("swap"); closeSheet() }
                            }
                        otherLines.forEachIndexed { index, other ->
                            PrismSecondaryLineCard(other, durations[other.id], privateIdentity = locked,
                                resume = if (other in switchable) ({ resumeOther(other.id) }) else null,
                                end = if (!locked && allowed &&
                                    snapshot.pendingActions.none { it.startsWith(other.id + ":") } &&
                                    CallRuntimePolicy.permitted(CallCommand.End, other.state)) ({ endOther(other.id) }) else null,
                                tag = "call_line_sheet_" + index)
                        }
                        if (!locked && bindings.minimize != null)
                            PrismOption(c.tr("Minimize call screen", "Свернуть вызов"), enabled = allowed) {
                                if (privateNow()) latestBindings.minimize?.invoke()
                            }
                    }
                    "merge" -> {
                        val targets = snapshot.calls.filter { it.id in call.mergeTargets && it.state !in setOf(Call.STATE_DISCONNECTED, Call.STATE_DISCONNECTING) }
                        if (targets.isEmpty()) Text(c.tr("Merging is unavailable now", "Объединение сейчас недоступно"),
                            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                        targets.forEachIndexed { index, other ->
                        val otherName = if (locked || other.presentation != CallerPresentation.Allowed)
                            c.tr("Call", "Вызов") + " " + (index + 1) else other.title(c)
                        PrismOption(otherName, enabled = allowed, modifier = Modifier.testTag("call_merge_target_" + index)) { merge(other.id) }
                        }
                    }
                    else -> {
                        if (call.state == Call.STATE_SELECT_PHONE_ACCOUNT) bindings.chooseLine(call)
                        if (!locked && live && call.videoSession && VideoProfile.isVideo(call.videoState))
                            bindings.carrierVideo(call)
                        if (keypad && live && !locked) PrismKeypad(allowed) { digit ->
                            if (privateNow()) latestBindings.digit(call.id, digit)
                        } else PrismTools(cells)
                        if (!locked && call.postDialWait && live) {
                            Text(c.tr("Send remaining dial tones?", "Передать оставшиеся тональные сигналы?"),
                                style = MaterialTheme.typography.bodyMedium)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button({ if (privateNow()) act("continue-dtmf") }, enabled = allowed) {
                                    Text(c.tr("Send", "Передать"))
                                }
                                OutlinedButton({ if (privateNow()) act("cancel-dtmf") }, enabled = allowed) {
                                    Text(c.tr("Cancel", "Отмена"))
                                }
                            }
                        }
                    }
                }
            },
            dock = {
                if (incoming) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Top) {
                        PrismDecision(c.tr("Decline", "Отклонить"), positive = false, enabled = allowed,
                            modifier = Modifier.weight(1f).testTag("call_decline")) { act("reject") }
                        PrismDecision(c.tr("Answer", "Ответить"), positive = true, enabled = allowed,
                            modifier = Modifier.weight(1f).testTag("call_answer")) { act("answer") }
                    }
                } else if (!ending) {
                    val endLabel = when {
                        call.conference -> c.tr("End conference", "Завершить конференцию")
                        otherLines.isNotEmpty() && live && snapshot.calls.count { it.state == Call.STATE_ACTIVE } == 1 ->
                            c.tr("End active call", "Завершить активный")
                        otherLines.isNotEmpty() -> c.tr("End this call", "Завершить этот вызов")
                        else -> c.tr("End call", "Завершить")
                    }
                    PrismEndButton(endLabel, allowed, targetHint = title.takeUnless { privateIdentity }) { act("end") }
                }
                else if (call.state == Call.STATE_DISCONNECTING)
                    Text(c.tr("Ending call…", "Завершение вызова…"), style = MaterialTheme.typography.labelLarge)
            })
    }

    CompositionLocalProvider(LocalCallGlass provides glassEnabled, LocalCallOpticsReady provides glassEffectReady) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().testTag("prism_safe_area")) {
            PrismCallBackdrop(Modifier.matchParentSize(), glassPanelBounds, call, incoming, privateIdentity, bindings,
                onEffectReady = { glassEffectReady = it })
            val viewportHeight = maxHeight
            val landscape = maxWidth >= 840.dp || (maxWidth > viewportHeight && maxWidth >= 480.dp)
            // Reserve the secondary console from actual localized label metrics and
            // minimum touch sizes, not a percentage of the screen or current sheet.
            val density = LocalDensity.current
            val measurer = rememberTextMeasurer()
            val labels = MaterialTheme.typography.labelMedium
            val line = with(density) { measurer.measure(AnnotatedString("Ag"), labels).size.height.toDp() }
            val compact = maxWidth < 360.dp || density.fontScale >= 1.5f
            val gridRows = if (compact || landscape && maxWidth < 840.dp) 3 else 2
            val gridHeight = (60.dp + line * 3f) * gridRows.toFloat() + 6.dp * (gridRows - 1).toFloat()
            val bodyHeight = maxOf(48.dp * 4f + 15.dp, gridHeight)
            val incomingDock = 76.dp + line * 2f
            val referenceFullPanel = if (incoming) maxOf(250.dp, 104.dp + incomingDock + line * 2f)
                else maxOf(355.dp, 64.dp + bodyHeight + 90.dp + line)
            val tools = prismToolsMetrics((maxWidth - 56.dp).coerceAtLeast(0.dp), cells.size)
            val fullPanel = if (incoming) referenceFullPanel
                else 56.dp + tools.gridHeight + 72.dp
            val heroReserved = if (incoming) 92.dp + line * 5f else 88.dp + line * 5f
            // The fixed lower allocation is unchanged when a panel changes or the
            // call is held. The body scrolls, not the primary call actions.
            val panelLimit = (maxHeight - heroReserved).coerceAtLeast(if (incoming) incomingDock + 36.dp else 112.dp)
            val panelMax = minOf(fullPanel, panelLimit).coerceAtMost(maxHeight)
            val referencePanelMax = minOf(referenceFullPanel, panelLimit).coerceAtMost(maxHeight)
            // Preserve the previously approved portrait anchor while reducing unused
            // command space; the lower dock is still pinned to the safe viewport.
            val anchorReserve = (referencePanelMax - panelMax).coerceAtLeast(0.dp)
            if (incoming && sheet == "reply" && canReply) {
                // This sheet owns the safe viewport, rather than inheriting the small scrollable
                // region of the incoming console above its answer/decline dock. Underlying
                // call controls are not composed while selecting a reply; Cancel restores them.
                val compactReply = maxHeight < 700.dp || density.fontScale >= 1.5f || landscape
                val pinReplyActions = maxHeight >= 380.dp &&
                    (density.fontScale < 1.5f || maxHeight >= 440.dp)
                PrismQuickReply(
                    modifier = Modifier.align(Alignment.BottomCenter).padding(horizontal = 8.dp)
                        .widthIn(max = 640.dp).fillMaxWidth().fillMaxHeight(if (compactReply) 1f else .94f)
                        .padding(bottom = 8.dp),
                    callId = call.id, recipient = if (privateIdentity) null else subtitle ?: call.number,
                    locked = locked, enabled = allowed && !localReplySubmitted,
                    provider = latestBindings.quickReplies!!, simulated = bindings.simulated,
                    pinActions = pinReplyActions, errorMessage = callErrorMessage, pendingMessage = pendingMessage,
                    onBounds = { glassPanelBounds = it },
                    onDismiss = { closeSheet() },
                    onReply = { choice ->
                        if (!localReplySubmitted && latestCanReply && replyNow()) {
                            localReplySubmitted = true
                            closeSheet()
                            latestBindings.reply?.invoke(call.id, choice.id, choice.text)
                        }
                    })
            } else if (landscape) {
                Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                    hero(Modifier.weight(1f).fillMaxHeight(), 0.dp)
                    Box(Modifier.weight(1f).fillMaxHeight().padding(8.dp), contentAlignment = Alignment.BottomCenter) {
                        panel(Modifier.fillMaxWidth(), viewportHeight - 16.dp)
                    }
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    hero(Modifier.weight(1f).fillMaxWidth(), anchorReserve)
                    panel(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 8.dp), panelMax)
                }
            }
        }
    }
    }
}

/** Photo/video is a separate app-owned backdrop below the call controls. A failed load leaves an ordinary
 * privacy-safe fallback; a media file can never paint on top of answer/end/quick reply. */
@Composable
private fun PrismHero(modifier: Modifier, title: String, subtitle: String?, account: String?,
                      status: String, call: LiveCall, incoming: Boolean,
                      privateIdentity: Boolean, banner: (@Composable () -> Unit)?,
                      bindings: CallScreenBindings, lineAction: (() -> Unit)?,
                      lineEnabled: Boolean,
                      secondaryContent: (@Composable () -> Unit)? = null, motionEnabled: Boolean = false,
                      anchorReserve: Dp = 0.dp) {
    val c = LocalContext.current
    val palette = MaterialTheme.colorScheme
    val locale = LocalConfiguration.current.locales[0] ?: Locale.ROOT
    val amoled = palette.surface == Color.Black
    val mediaPresent = !privateIdentity && bindings.mediaPresent(call)
    val lightHero = !mediaPresent && palette.surface.luminance() > .5f
    val white = if (lightHero) palette.onSurface else Color(0xFFF7F6FD)
    val soft = if (lightHero) palette.onSurfaceVariant else Color(0xFFD6DAE7)
    val deep = if (lightHero || amoled) palette.surface else Color(0xFF151721)
    val motion by rememberPrismSceneMotion(listOf(call.id, call.state, call.conference), motionEnabled && !privateIdentity)
    // The hero is not a second opaque rounded card. Its local legibility
    // scrim flows into the floating console; the actual portrait remains the
    // same full-bleed source under both. No layout or hit-target change.
    BoxWithConstraints(modifier.testTag("prism_hero")) {
        val compact = maxHeight < 290.dp || LocalDensity.current.fontScale >= 1.5f
        // Release the fixed caption scrim only inside its existing bottom
        // padding. The portrait/number contrast above stays intact; the last
        // edge fades to the *same* local source rather than cutting abruptly
        // across the screen at the top of the glass console.
        val fadeWidth = if (compact) 6.dp else 16.dp
        val fadeStart = (1f - (fadeWidth / maxHeight.coerceAtLeast(1.dp)).coerceIn(.015f,.08f))
        val captionPeak = (fadeStart-.032f).coerceAtLeast(.84f)
        val captionScrim = if (mediaPresent) Brush.verticalGradient(
            0f to deep.copy(alpha = .68f), .20f to deep.copy(alpha = .15f),
            .47f to deep.copy(alpha = .025f), .65f to deep.copy(alpha = .29f),
            .81f to deep.copy(alpha = .78f), captionPeak to deep.copy(alpha = .86f),
            fadeStart to deep.copy(alpha = .76f), 1f to Color.Transparent)
        else Brush.verticalGradient(
            0f to deep.copy(alpha = .76f), .22f to deep.copy(alpha = .18f),
            .48f to deep.copy(alpha = .04f), .74f to deep.copy(alpha = .90f), 1f to deep)
        Box(Modifier.fillMaxSize().background(captionScrim))
        // The status remains pinned. In the fallback, measure the complete identity
        // first, then give its contiguous avatar–identity group the optical center
        // of the remaining hero. Media-ready captions retain their lower position.
        val identity: @Composable () -> Unit = {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                PrismIdentity(title, subtitle, white, soft, compact) {
                    if (!privateIdentity && !compact) bindings.callerCard(call)
                }
                if (lineAction != null) TextButton(lineAction, enabled = lineEnabled,
                    modifier = Modifier.align(Alignment.CenterHorizontally).heightIn(min = 48.dp).testTag("call_lines"),
                    colors = ButtonDefaults.textButtonColors(contentColor = white)) {
                    Text(c.tr("Lines", "Линии"), maxLines = 1)
                }
            }
        }
        Column(Modifier.fillMaxSize().padding(horizontal = if (compact) 16.dp else 22.dp,
            vertical = if (compact) 6.dp else 12.dp)) {
            PrismStatus(status, account, white, soft, banner, motion, lightHero)
            if (mediaPresent) {
                Spacer(Modifier.weight(1f))
                identity()
                secondaryContent?.invoke()
            } else {
                SubcomposeLayout(Modifier.weight(1f).fillMaxWidth()) { bounds ->
                    val identityPlaceable = subcompose("identity", identity).single().measure(
                        Constraints(maxWidth = bounds.maxWidth, maxHeight = bounds.maxHeight))
                    val gap = 16.dp.roundToPx()
                    val secondaryGap = 8.dp.roundToPx()
                    val secondaryMax = (bounds.maxHeight - identityPlaceable.height - secondaryGap).coerceAtLeast(0)
                    val secondary = if (secondaryContent != null && secondaryMax >= 48.dp.roundToPx())
                        subcompose("secondary") { Column(Modifier.fillMaxWidth()) { secondaryContent() } }
                            .single().measure(Constraints(maxWidth = bounds.maxWidth, maxHeight = secondaryMax)) else null
                    val secondaryExtent = if (secondary != null) secondary.height + secondaryGap else 0
                    val groupAvailable = (bounds.maxHeight - secondaryExtent).coerceAtLeast(identityPlaceable.height)
                    // Never shrink or overlap identity to accommodate a decoration.
                    val availableDiameter = minOf(
                        (if (incoming) 88.dp else 72.dp).roundToPx(),
                        bounds.maxWidth, (groupAvailable - identityPlaceable.height - gap).coerceAtLeast(0))
                    val avatar = if (availableDiameter >= 48.dp.roundToPx()) subcompose("avatar") {
                        Surface(Modifier.testTag("prism_avatar"), shape = CircleShape,
                            color = if(lightHero) palette.primaryContainer else lerp(deep, palette.primary, .38f + .14f*(1f-motion)),
                            contentColor = if(lightHero) palette.onPrimaryContainer else white,
                            border = BorderStroke(1.dp, if(lightHero) palette.outlineVariant else white.copy(alpha = .25f))) {
                            Box(Modifier.graphicsLayer {
                                scaleX = .96f + .04f*motion; scaleY = .96f + .04f*motion
                                translationY = 2.dp.toPx()*(1f-motion)
                            }, contentAlignment = Alignment.Center) {
                                val initials = if (privateIdentity || title.firstOrNull()?.isLetter() != true) ""
                                    else bindings.initialsOverride(call)?.filter(Char::isLetter)?.take(2)?.takeIf { it.isNotBlank() }
                                        ?.uppercase(locale) ?: title.split(' ').filter(String::isNotBlank).take(2)
                                        .joinToString("") { it.take(1) }.uppercase(locale)
                                if (initials.isNotEmpty()) Text(initials, fontSize = 28.sp,
                                    maxLines = 1, fontWeight = FontWeight.SemiBold)
                                else Glyph(if (privateIdentity) PhoneGlyph.Shield else PhoneGlyph.Person, Modifier.size(30.dp))
                            }
                        }
                    }.single().measure(Constraints.fixed(availableDiameter, availableDiameter)) else null
                    val avatarExtent = if (avatar != null) avatar.height + gap else 0
                    val groupHeight = avatarExtent + identityPlaceable.height
                    // Use the free-space ratio, not an absolute screen coordinate. Incoming
                    // portraits have a larger diameter; active calls reserve more lower visual breathing room.
                    val free = (groupAvailable - groupHeight).coerceAtLeast(0)
                    val anchor = if (incoming) .40f else .36f
                    val top = ((free - anchorReserve.roundToPx()).coerceAtLeast(0) * anchor).toInt()
                    layout(bounds.maxWidth, bounds.maxHeight) {
                        avatar?.let { it.placeRelative((bounds.maxWidth - it.width) / 2, top) }
                        identityPlaceable.placeRelative(0, top + avatarExtent)
                        secondary?.let { it.placeRelative(0, bounds.maxHeight - it.height) }
                    }
                }
            }
        }
    }
}

@Composable private fun PrismStatus(status: String, account: String?, white: Color, soft: Color,
                                    banner: (@Composable () -> Unit)?, motion: Float = 1f, lightHero: Boolean = false) {
    val colors=MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Surface(Modifier.weight(1f, fill = false).testTag("call_status"), shape = CircleShape,
            color = if(lightHero) lerp(colors.surfaceContainerHigh,colors.primaryContainer,.14f*(1f-motion))
                else lerp(Color(0xF0242A38), Color(0xF044516C), .42f*(1f-motion)),
            border = BorderStroke(1.dp, if(lightHero) colors.outlineVariant else white.copy(alpha = .18f + .15f*(1f-motion))),
            contentColor = white) {
            Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(7.dp).graphicsLayer {
                    scaleX = .84f + .16f*motion; scaleY = .84f + .16f*motion
                }.background(if(lightHero) Color(0xFF24754F) else Color(0xFFB7EACF), CircleShape))
                Text(status, Modifier.testTag("prism_status_label"), style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp), fontWeight = FontWeight.SemiBold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (banner != null) CompositionLocalProvider(LocalContentColor provides white) { banner() }
        if (account != null) Text(account, Modifier.widthIn(max = 92.dp).testTag("prism_sim_label"), color = white,
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp), fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable private fun PrismIdentity(title: String, subtitle: String?, white: Color, soft: Color,
                                       compact: Boolean, detail: @Composable () -> Unit) {
    Text(title, Modifier.testTag("prism_name"),
        color = white, fontSize = if (compact) 28.sp else 34.sp, fontWeight = FontWeight.SemiBold,
        letterSpacing = (-.6).sp, lineHeight = if (compact) 32.sp else 38.sp,
        textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
    if (subtitle != null) Text(subtitle, Modifier.testTag("prism_number"), color = soft, fontSize = 16.sp, textAlign = TextAlign.Center,
        maxLines = 1, overflow = TextOverflow.Ellipsis)
    CompositionLocalProvider(LocalContentColor provides soft) { detail() }
}

@Composable private fun PrismConsole(modifier: Modifier, maxHeight: Dp, onBounds: (Rect) -> Unit,
                                     sceneKey: Any, motionEnabled: Boolean, compactBody: Boolean,
                                     header: String?, elapsed: String?,
                                     showClose: Boolean, close: () -> Unit, body: @Composable () -> Unit,
                                     dock: @Composable () -> Unit) {
    val c = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val optical = LocalCallGlass.current && LocalCallOpticsReady.current
    val bright = colors.surface.luminance() > .5f
    val materialReveal by animateFloatAsState(if(optical)1f else 0f,
        animationSpec = if(optical)tween(180) else snap(), label = "Prism glass reveal")
    val transition by rememberPrismSceneMotion(sceneKey, motionEnabled)
    val shape = RoundedCornerShape(32.dp)
    Surface(modifier.height(maxHeight.coerceAtLeast(0.dp)).testTag("prism_console")
        .onGloballyPositioned { onBounds(it.boundsInRoot()) }, shape = shape,
        color = Color.Transparent, contentColor = colors.onSurface,
        border = if (optical) null else BorderStroke(1.dp, colors.outlineVariant)) {
        Column(Modifier.fillMaxSize().clip(shape)
            .prismMaterialFace(colors.surfaceContainerHigh, colors.primary, optical, bright = bright, reveal = materialReveal, depth = true)
             .prismSceneLight(transition, colors.primary, bright),
            horizontalAlignment = Alignment.CenterHorizontally) {
            // The command region has fixed external geometry. Only its contents scroll;
            // header/close, and all primary phone commands have independently measured bounds.
            val panelScroll = key(header, showClose) { rememberScrollState() }
            // New body is mounted immediately with its actual action callbacks; the material reveals around it.
            Column(Modifier.weight(1f).fillMaxWidth()
                .padding(horizontal = 16.dp).padding(top = 12.dp, bottom = 4.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)) {
                if (header != null || elapsed != null || showClose) Row(Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    if (header != null) Text(header, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    else Spacer(Modifier.weight(1f))
                    if (elapsed != null) PrismTimer(elapsed)
                    if (showClose) TextButton(close, modifier = Modifier.heightIn(min = 48.dp).testTag("call_sheet_close")) {
                        Text(c.tr("Close", "Закрыть"), maxLines = 2)
                    }
                }
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = if(compactBody) Alignment.TopCenter else Alignment.Center) {
                    Column(Modifier.fillMaxWidth().verticalScroll(panelScroll)
                        .graphicsLayer { alpha = .92f + .08f*transition },
                        verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        CompositionLocalProvider(LocalPrismSceneProgress provides transition) { body() }
                    }
                }
            }
            HorizontalDivider(Modifier.padding(horizontal = 18.dp), color = colors.outlineVariant.copy(alpha = if (optical) .70f else 1f))
            Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = if(compactBody) 8.dp else 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) { dock() }
        }
    }
}

private data class PrismTile(val icon: PhoneGlyph, val title: String, val on: Boolean,
                             val enabled: Boolean, val tag: String, val subtitle: String? = null, val action: () -> Unit)

private data class PrismToolsMetrics(val columns: Int, val cellWidth: Dp, val cellHeight: Dp, val gridHeight: Dp)
@Composable private fun prismToolsMetrics(width: Dp, count: Int): PrismToolsMetrics {
    val density = LocalDensity.current
    val measure = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelMedium.copy(fontSize=13.sp,lineHeight=16.sp)
    val sub = MaterialTheme.typography.labelSmall.copy(fontSize=12.sp,lineHeight=14.sp)
    val line = with(density){measure.measure(AnnotatedString("Ag"), style).size.height.toDp()}
    val subLine = with(density){measure.measure(AnnotatedString("Ag"), sub).size.height.toDp()}
    val limit = if(width<300.dp||density.fontScale>=1.5f) 2 else 3
    // Four genuine actions form an even 2x2 grid, rather than one stranded action
    // in a phantom six-slot matrix. Last partial rows are centered at the same width.
    val columns = minOf(limit, if(count==4)2 else count.coerceAtLeast(1))
    val widthPerCell = ((width-6.dp*(columns-1))/columns).coerceAtLeast(0.dp)
    val cellHeight = 52.dp+line*2+subLine+6.dp
    val rows = if(count==0)0 else (count+columns-1)/columns
    return PrismToolsMetrics(columns,widthPerCell,cellHeight,
        if(rows==0)0.dp else cellHeight*rows+6.dp*(rows-1))
}
@Composable private fun PrismTools(cells: List<PrismTile>) {
    if (cells.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    val c = LocalContext.current
    val optical = LocalCallGlass.current && LocalCallOpticsReady.current
    val bright = colors.surface.luminance() > .5f
    val sceneProgress = LocalPrismSceneProgress.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val metrics=prismToolsMetrics(maxWidth,cells.size)
        val columns=metrics.columns
        val cellHeight=metrics.cellHeight
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            cells.chunked(columns).forEach { entries ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.Top) {
                    entries.forEach { tile ->
                            // Press optics affect only the material, not the click target,
                            // slot bounds, or dispatch timing. A disabled action cannot fire.
                            val interaction = remember { MutableInteractionSource() }
                            val semanticPress by interaction.collectIsPressedAsState()
                            var pointerX by remember { mutableStateOf<Float?>(null) }
                            var tileWidth by remember { mutableIntStateOf(1) }
                            var pressX by remember { mutableFloatStateOf(.20f) }
                            // A passive physical pointer observer gives instant optical
                            // response even in a scrollable console whose clickable
                            // intentionally delays PressInteraction. Keyboard and
                            // accessibility still use the same Material click source.
                            val pressed = tile.enabled && (pointerX != null || semanticPress)
                            LaunchedEffect(interaction) {
                                interaction.interactions.collect { event ->
                                    if (event is PressInteraction.Press) {
                                        val x = event.pressPosition.x
                                        pressX = if (x.isFinite()) (x / tileWidth).coerceIn(.05f,.95f) else .20f
                                    }
                                }
                            }
                            val pressLight by animateFloatAsState(if (pressed && tile.enabled && optical) 1f else 0f,
                                animationSpec = if (optical && tile.enabled) tween(125) else snap(), label = "Prism reflected light")
                            val lightX by animateFloatAsState(if (pressed && optical) (pointerX ?: pressX) else .20f,
                                animationSpec = if (optical && tile.enabled) tween(160) else snap(), label = "Prism light position")
                            val pressScale by animateFloatAsState(if (pressed && tile.enabled && optical) .93f else 1f,
                                animationSpec = if (optical && tile.enabled) tween(115) else snap(), label = "Prism tile press")
                            val faceColor by animateColorAsState(
                                if (tile.on) colors.primaryContainer else colors.surfaceContainerHighest,
                                animationSpec = if (optical) tween(170) else snap(), label = "Prism tile active")
                            val iconColor by animateColorAsState(
                                if (tile.on) colors.onPrimaryContainer else colors.onSurface,
                                animationSpec = if (optical) tween(170) else snap(), label = "Prism tile icon")
                            val outlineColor by animateColorAsState(
                                if (tile.on) colors.primary.copy(alpha = .90f) else colors.outlineVariant,
                                animationSpec = if (optical) tween(170) else snap(), label = "Prism tile rim")
                            Surface(onClick = tile.action, modifier = Modifier.width(metrics.cellWidth).height(cellHeight)
                                .onSizeChanged { tileWidth = it.width.coerceAtLeast(1) }
                                .prismPointerVisualFeedback(optical && tile.enabled) { pointerX = it }
                                .testTag(tile.tag).semantics {
                                    if (tile.on) {
                                        // Selected Material tiles otherwise expose the state
                                        // without their current command title on some Android
                                        // accessibility bridges (e.g. Hold -> Resume).
                                        // One explicit action name; the visual child below
                                        // remains testable but is redundant to accessibility.
                                        contentDescription = if (tile.enabled && !tile.subtitle.isNullOrBlank())
                                            tile.title + ", " + tile.subtitle else tile.title
                                        role = Role.Button
                                        stateDescription = when(tile.tag) {
                                            "call_hold" -> c.tr("On hold", "На удержании")
                                            "call_mute" -> c.tr("Microphone muted", "Микрофон выключен")
                                            "call_keypad" -> c.tr("Keypad open", "Клавиатура открыта")
                                            else -> c.tr("Enabled", "Включено")
                                        }
                                    }
                                    if (!tile.enabled && tile.subtitle != null) stateDescription = tile.subtitle
                                }, enabled = tile.enabled, color = Color.Transparent, contentColor = colors.onSurface,
                                interactionSource = interaction, shape = RoundedCornerShape(19.dp)) {
                                Column(Modifier.padding(horizontal = 2.dp, vertical = 4.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    val shape = RoundedCornerShape(17.dp)
                                    Surface(Modifier.size(width = 54.dp, height = 44.dp)
                                        .graphicsLayer { scaleX = pressScale; scaleY = pressScale },
                                        shape = shape, color = Color.Transparent, contentColor = iconColor,
                                        border = BorderStroke(if (tile.on) 1.5.dp else 1.dp, outlineColor)) {
                                        Box(Modifier.fillMaxSize().clip(shape).prismMaterialFace(faceColor,
                                            colors.primary, optical, 17f, bright, interaction = pressLight,
                                            lightX = lightX, selected = tile.on, depth = true),
                                            contentAlignment = Alignment.Center) {
                                            Glyph(tile.icon, Modifier.size(26.dp).graphicsLayer {
                                                 scaleX = .94f + .06f*sceneProgress; scaleY = .94f + .06f*sceneProgress
                                                 translationY = 1.5.dp.toPx()*(1f-sceneProgress)
                                             })
                                        }
                                    }
                                    Text(tile.title, Modifier.testTag(tile.tag + "_label")
                                        .then(if(tile.on)Modifier.semantics{hideFromAccessibility()} else Modifier), style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp,lineHeight=16.sp),
                                        fontWeight = if (tile.on) FontWeight.SemiBold else FontWeight.Medium,
                                        textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                        color = if (tile.enabled) colors.onSurface else colors.onSurfaceVariant)
                                    if (!tile.subtitle.isNullOrBlank() && (tile.tag!="call_keypad" || tile.enabled)) Text(tile.subtitle, Modifier.testTag(tile.tag + "_subtitle")
                                        .then(if(tile.on)Modifier.semantics{hideFromAccessibility()} else Modifier), color = colors.onSurface,
                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp,lineHeight=14.sp), textAlign = TextAlign.Center,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                    }
                }
            }
        }
    }
}

@Composable private fun PrismKeypad(enabled: Boolean, digit: (Char) -> Unit) {
    // No digit history: telephone IVR PINs may be sensitive.
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        listOf("123", "456", "789", "*0#").forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { n ->
                    FilledTonalButton({ digit(n) }, Modifier.weight(1f).heightIn(min = 48.dp),
                        enabled = enabled, shape = RoundedCornerShape(19.dp)) {
                        Text(n.toString(), fontSize = 23.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
    }
}

/** Small controls share the console's optical material without a second
 * decoder or opaque plastic chip. Their own geometry and commands stay fixed. */
@Composable private fun PrismQuiet(enabled:Boolean, action:()->Unit) {
    val c=LocalContext.current
    val colors=MaterialTheme.colorScheme
    val optical=LocalCallGlass.current&&LocalCallOpticsReady.current
    val bright=colors.surface.luminance()>.5f
    val interaction=remember{MutableInteractionSource()}
    val semanticPress by interaction.collectIsPressedAsState()
    var pointerX by remember{mutableStateOf<Float?>(null)}
    val pressed=enabled&&(semanticPress||pointerX!=null)
    val light by animateFloatAsState(if(optical&&pressed)1f else 0f,
        animationSpec=if(optical&&enabled)tween(125) else snap(),label="Prism quiet light")
    val x by animateFloatAsState(if(optical&&pointerX!=null)pointerX?:.20f else .20f,
        animationSpec=if(optical&&enabled)tween(140) else snap(),label="Prism quiet direction")
    Surface(onClick=action, modifier=Modifier.testTag("call_quiet")
        .prismPointerVisualFeedback(optical&&enabled){pointerX=it},
        enabled=enabled, shape=CircleShape, interactionSource=interaction,
        color=if(optical)Color.Transparent else colors.surfaceContainerHighest,
        contentColor=if(enabled)colors.onSurface else colors.onSurfaceVariant,
        border=if(optical)null else BorderStroke(1.dp,colors.outlineVariant)) {
        Row(Modifier.heightIn(min=48.dp)
            .then(if(optical)Modifier.clip(CircleShape).prismMaterialFace(
                colors.surfaceContainerHighest,colors.primary,true,cornerDp=100f,bright=bright,
                interaction=light,lightX=x,depth=true) else Modifier)
            .padding(horizontal=16.dp,vertical=8.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)) {
            Glyph(PhoneGlyph.Silent,Modifier.size(19.dp))
            Text(c.tr("Silence ringer","Без звука"),Modifier.testTag("call_quiet_label"),
                style=MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable private fun PrismTimer(elapsed:String) {
    val colors=MaterialTheme.colorScheme
    val optical=LocalCallGlass.current&&LocalCallOpticsReady.current
    val bright=colors.surface.luminance()>.5f
    Surface(shape=CircleShape,color=if(optical)Color.Transparent else colors.surfaceContainerHighest,
        contentColor=colors.onSurface,
        border=if(optical)null else BorderStroke(1.dp,colors.outlineVariant.copy(alpha=.65f))) {
        Text(elapsed,Modifier.then(if(optical)Modifier.clip(CircleShape).prismMaterialFace(
            colors.surfaceContainerHighest,colors.primary,true,cornerDp=100f,bright=bright,depth=true) else Modifier)
            .padding(horizontal=10.dp,vertical=7.dp).testTag("call_timer"),
            color=colors.onSurface,style=MaterialTheme.typography.labelLarge.copy(fontSize=16.sp),
            fontWeight=FontWeight.Medium,fontFamily=FontFamily.Monospace,maxLines=1)
    }
}

@Composable private fun PrismOption(title: String, selected: Boolean = false, enabled: Boolean,
                                    modifier: Modifier = Modifier, routeKind: AudioPortKind? = null,
                                    action: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val optical = LocalCallGlass.current && LocalCallOpticsReady.current
    val bright=colors.surface.luminance()>.5f
    val interaction=remember{MutableInteractionSource()}
    val semanticPress by interaction.collectIsPressedAsState()
    var pointerX by remember{mutableStateOf<Float?>(null)}
    val pressed=enabled&&(semanticPress||pointerX!=null)
    val light by animateFloatAsState(if(optical&&pressed)1f else 0f,
        animationSpec=if(optical&&enabled)tween(125) else snap(),label="Prism option light")
    val x by animateFloatAsState(if(optical&&pointerX!=null)pointerX?:.20f else .20f,
        animationSpec=if(optical&&enabled)tween(140) else snap(),label="Prism option direction")
    val optionColor by animateColorAsState(if (selected) lerp(colors.surfaceContainerHighest, colors.primaryContainer, .36f)
        else colors.surfaceContainerHighest,
        animationSpec = if (optical) tween(160) else snap(), label = "Prism route selection")
    val shape=RoundedCornerShape(16.dp)
    Surface(onClick = action, enabled = enabled, shape = shape, interactionSource=interaction,
        modifier = modifier.fillMaxWidth().heightIn(min = 52.dp)
            .prismPointerVisualFeedback(optical&&enabled){pointerX=it}
            .then(if (routeKind != null) Modifier.semantics { this.selected = selected } else Modifier),
        color = if(optical)Color.Transparent else optionColor,
        contentColor = if(enabled)colors.onSurface else colors.onSurfaceVariant,
        border = if (selected) BorderStroke(1.dp, if (routeKind != null) colors.primary else colors.outline) else null) {
        Row(Modifier.then(if(optical)Modifier.clip(shape).prismMaterialFace(optionColor,colors.primary,true,
            cornerDp=16f,bright=bright,interaction=light,lightX=x,selected=selected,depth=true) else Modifier)
            .padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (routeKind != null) {
                Glyph(when (routeKind) {
                    AudioPortKind.EARPIECE -> PhoneGlyph.Call
                    AudioPortKind.WIRED -> PhoneGlyph.Headset
                    AudioPortKind.BLUETOOTH -> PhoneGlyph.Bluetooth
                    else -> PhoneGlyph.Speaker
                }, Modifier.size(20.dp), tint = if (selected) colors.primary else LocalContentColor.current)
                Spacer(Modifier.width(12.dp))
            }
            Text(title, Modifier.weight(1f).testTag("prism_option_label"), style = MaterialTheme.typography.bodyMedium)
            if (routeKind == null) {
                if (selected) Text("✓", style = MaterialTheme.typography.titleMedium)
                else Glyph(PhoneGlyph.Chevron, Modifier.size(18.dp))
            }
        }
    }
}

/**
 * Full-width, in-Activity reply sheet. It inherits the call window's lock privacy, safe
 * drawing area and proximity protection; no second window, new permission or SMS path.
 * Selection only previews; a separate deliberate action submits the exact resolved text.
 */
@Composable private fun PrismQuickReply(
    modifier: Modifier, callId: String, recipient: String?, locked: Boolean, enabled: Boolean,
    provider: suspend (Boolean) -> List<ReplyChoice>, simulated: Boolean, pinActions: Boolean,
    errorMessage: String?, pendingMessage: String?, onBounds: (Rect) -> Unit, onDismiss: () -> Unit, onReply: (ReplyChoice) -> Unit
) {
    val c = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val optical = LocalCallGlass.current && LocalCallOpticsReady.current
    val bright = colors.surface.luminance() > .5f
    val loader by rememberUpdatedState(provider)
    val templates by produceState<List<ReplyChoice>?>(null, callId, locked) {
        value = withContext(Dispatchers.IO) { runCatching { loader(locked) }.getOrDefault(emptyList()) }
    }
    var selected by remember(callId, locked) { mutableStateOf<ReplyChoice?>(null) }
    val chosen = selected
    // The list and preview have different content and independent scroll origins. In
    // particular selecting the last long template must not open its preview halfway down.
    val bodyScroll = key(chosen?.id) { rememberScrollState() }
    val shape = RoundedCornerShape(32.dp)
    val header: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 10.dp, top = 8.dp, bottom = 8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(c.tr("Reply with a message", "Ответить сообщением"), Modifier.weight(1f),
                    fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleLarge)
                IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)
                    .testTag("call_reply_close")
                    .semantics { contentDescription = c.tr("Cancel", "Отмена") }) {
                    Glyph(PhoneGlyph.Close, Modifier.size(24.dp))
                }
            }
            Text(c.tr("Recipient: ", "Получатель: ") + (recipient ?: c.tr("Current caller", "Текущий абонент")),
                color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        }
    }
    val body: @Composable () -> Unit = {
        if (errorMessage != null) Text(errorMessage,
            Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.labelMedium, color = colors.error)
        if (pendingMessage != null) Text(pendingMessage,
            Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
        Text(if (simulated) c.tr("TEST only. No SMS is sent and no actual call is affected.", "ТЕСТ. SMS не отправляется, реальный вызов не затрагивается.")
            else c.tr("Choose the exact text, then confirm. The call will be declined and Android will request an SMS. Delivery is not guaranteed. Your carrier may charge for SMS segments.",
                "Выберите текст и подтвердите. Вызов будет отклонён, Android запросит отправку SMS. Доставка не гарантируется; оператор может списать плату за части SMS."),
            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        if (locked) Text(c.tr("Only templates permitted on the lock screen are shown.", "На экране блокировки показаны только разрешённые шаблоны."),
            color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
        when {
            templates == null -> LinearProgressIndicator(Modifier.fillMaxWidth().testTag("call_reply_loading"))
            templates!!.isEmpty() -> Text(c.tr("No available templates. Set them in Settings.",
                "Нет доступных шаблонов. Настройте их в настройках."))
            chosen == null -> {
                Text(c.tr("Templates", "Шаблоны") + " · " + templates!!.size,
                    style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
                    color = colors.onSurfaceVariant)
                templates!!.forEachIndexed { i, template ->
                    // Links remain ordinary plaintext SMS, never clickable network requests.
                    PrismOption(template.text, enabled = enabled,
                        modifier = Modifier.testTag("call_reply_template_" + i)) {
                        selected = template
                    }
                }
            }
            else -> {
                Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp),
                    color = colors.surfaceContainerHighest,
                    contentColor = colors.onSurface,
                    border = BorderStroke(1.dp, colors.outlineVariant)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(c.tr("Exact message", "Точный текст сообщения"),
                            color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
                        Text(chosen.text, Modifier.fillMaxWidth().testTag("call_reply_exact_preview"),
                            style = MaterialTheme.typography.bodyLarge)
                        Text(c.tr("Characters: ", "Символов: ") + chosen.text.length,
                            color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                    }
                }
                OutlinedButton({ selected = null }, Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .testTag("call_reply_choose_another")) {
                    Text(c.tr("Choose another template", "Выбрать другой шаблон"), textAlign = TextAlign.Center)
                }
            }
        }
    }
    val actions: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 8.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Button(onClick = { chosen?.takeIf { templates?.contains(it) == true }?.let(onReply) },
                enabled = enabled && chosen != null && templates?.contains(chosen) == true,
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("call_reply_confirm"),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFECC0C5), contentColor = Color(0xFF54212B))) {
                Text(if (simulated) c.tr("TEST: decline and SMS", "ТЕСТ: отклонить и SMS")
                    else c.tr("Decline and request SMS", "Отклонить и отправить SMS"), textAlign = TextAlign.Center)
            }
            TextButton(onDismiss, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("call_reply_cancel")) {
                Text(c.tr("Cancel", "Отмена"))
            }
        }
    }
    Surface(modifier.testTag("call_reply_sheet").onGloballyPositioned { onBounds(it.boundsInRoot()) },
        shape = shape, color = Color.Transparent, contentColor = colors.onSurface,
        border = if (optical) null else BorderStroke(1.dp, colors.outlineVariant)) {
        Column(Modifier.fillMaxSize().clip(shape)
            .prismMaterialFace(colors.surfaceContainerHigh, colors.primary, optical, bright = bright, depth = true)) {
            if (pinActions) {
                header()
                HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = colors.outlineVariant)
                Column(Modifier.weight(1f).fillMaxWidth().testTag("call_reply_scroll")
                    .verticalScroll(bodyScroll).padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) { body() }
                HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = colors.outlineVariant)
                actions()
            } else {
                // In extreme landscape/small-height or very large-text mode, never let fixed
                // header/footer consume the entire viewport: every control remains reachable.
                Column(Modifier.fillMaxSize().testTag("call_reply_scroll").verticalScroll(bodyScroll)) {
                    header()
                    HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = colors.outlineVariant)
                    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)) { body() }
                    HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = colors.outlineVariant)
                    actions()
                }
            }
        }
    }
}

@Composable private fun PrismDecision(label: String, positive: Boolean, enabled: Boolean,
                                     modifier: Modifier, action: () -> Unit) {
    val face = if (positive) Color(0xFFB7EACF) else Color(0xFF713C4A)
    val foreground = if (positive) Color(0xFF194C36) else Color(0xFFFFD2D9)
    val optical = LocalCallGlass.current && LocalCallOpticsReady.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed && enabled && optical) .94f else 1f,
        animationSpec = if (optical) tween(110) else snap(), label = "Prism answer press")
    val pressLight by animateFloatAsState(if (pressed && enabled && optical) 1f else 0f,
        animationSpec = if (optical) tween(125) else snap(), label = "Prism decision reflection")
    Surface(onClick = action, enabled = enabled, modifier = modifier.heightIn(min = 87.dp),
        interactionSource = interaction, shape = RoundedCornerShape(24.dp), color = Color.Transparent, contentColor = MaterialTheme.colorScheme.onSurface) {
        Column(Modifier.padding(horizontal = 4.dp, vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Surface(Modifier.size(64.dp).graphicsLayer { scaleX=scale; scaleY=scale }, color = if (enabled) face else MaterialTheme.colorScheme.surfaceContainerHighest,
                contentColor = if (enabled) foreground else MaterialTheme.colorScheme.onSurfaceVariant, shape = CircleShape) {
                Box(Modifier.fillMaxSize().then(if(optical)Modifier.prismActionSheen(pressLight) else Modifier),
                    contentAlignment = Alignment.Center) {
                    Glyph(PhoneGlyph.Call, Modifier.size(30.dp).rotate(if (positive) 0f else 135f))
                }
            }
            Text(label, Modifier.testTag(if(positive)"call_answer_label" else "call_decline_label"),
                textAlign = TextAlign.Center, style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable private fun PrismEndButton(label: String, enabled: Boolean, targetHint: String? = null,
                                      action: () -> Unit) {
    val optical = LocalCallGlass.current && LocalCallOpticsReady.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pressScale by animateFloatAsState(if (pressed && enabled && optical) .94f else 1f,
        animationSpec = if (optical) tween(110) else snap(), label = "Prism end press")
    val colors=MaterialTheme.colorScheme
    val light=colors.surface.luminance()>.5f
    val endFace=if(light)Color(0xFFA22F3E) else Color(0xFF8B3041)
    Button(onClick = action, enabled = enabled, interactionSource = interaction, modifier = Modifier.widthIn(max = 208.dp)
        .fillMaxWidth(.9f).heightIn(min = 52.dp).testTag("call_end")
        .semantics { if (!targetHint.isNullOrBlank()) contentDescription = label + ": " + targetHint },
        shape = CircleShape, colors = ButtonDefaults.buttonColors(
            containerColor = endFace, contentColor = Color(0xFFFFF1F3)),
        border = if(optical&&enabled)BorderStroke(1.dp,Color.White.copy(alpha=.44f)) else null,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)) {
        Glyph(PhoneGlyph.Call, Modifier.size(25.dp).graphicsLayer { scaleX=pressScale; scaleY=pressScale }.rotate(135f))
        Spacer(Modifier.width(7.dp))
        Text(label, Modifier.testTag("call_end_label"), style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable internal fun PrismEndedScreen(ended: EndedCall?, recovering: Boolean, onClose: () -> Unit) =
    PrismEndedScreen(ended, recovering, onClose, null)

@Composable internal fun PrismEndedScreen(ended: EndedCall?, recovering: Boolean, onClose: () -> Unit,
                                  testResult: PrismTestEnd?) {
    val c = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val message = when {
        testResult != null && !recovering -> testResult.message
        recovering -> c.tr("Connecting to phone service…", "Подключение к службе телефона…")
        ended == null -> c.tr("No active call", "Нет активного вызова")
        else -> when (ended.reason) {
            EndReason.Busy -> c.tr("Line busy", "Линия занята")
            EndReason.Missed -> c.tr("Missed call", "Пропущенный вызов")
            EndReason.Rejected -> c.tr("Call declined", "Вызов отклонён")
            EndReason.Canceled -> c.tr("Call canceled", "Вызов отменён")
            EndReason.Error -> c.tr("Call failed", "Не удалось выполнить вызов")
            EndReason.Restricted -> c.tr("Call restricted", "Вызов ограничен")
            else -> c.tr("Call ended", "Вызов завершён")
        }
    }
    val resultMotion by rememberPrismSceneMotion(listOf(message, recovering, testResult != null), LocalPrismRenderPolicy.current.motionEnabled && !recovering)
    Surface(Modifier.fillMaxSize(), color = colors.surface, contentColor = colors.onSurface) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(22.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                if (testResult != null) Text(c.tr("TEST", "ТЕСТ"), color = colors.tertiary,
                    style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(12.dp))
                Surface(Modifier.size(82.dp).testTag("prism_ended_icon"),
                    color = lerp(colors.surfaceContainerHighest, colors.primaryContainer, .24f*(1f-resultMotion)),
                    contentColor = colors.onSurface, shape = CircleShape) {
                    Box(contentAlignment = Alignment.Center) {
                        if (recovering) CircularProgressIndicator(Modifier.size(32.dp))
                        else Glyph(PhoneGlyph.Call, Modifier.size(34.dp).graphicsLayer {
                            scaleX = .90f + .10f*resultMotion; scaleY = .90f + .10f*resultMotion
                        }.rotate(135f))
                    }
                }
                Spacer(Modifier.height(18.dp))
                Text(message, textAlign = TextAlign.Center, color = colors.onSurface,
                    style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.testTag("debug_lab_outcome").semantics { liveRegion = LiveRegionMode.Polite })
                (testResult?.durationSeconds ?: ended?.durationSeconds?.takeUnless { recovering })?.let {
                    Text(durationLabel(it), Modifier.testTag("prism_ended_duration"), color = colors.onSurfaceVariant,
                        style = MaterialTheme.typography.titleMedium, fontFamily = FontFamily.Monospace)
                }
            }
            if (testResult != null && !recovering) {
                Button(testResult.onRepeat, Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("debug_lab_repeat")) {
                    Text(c.tr("Repeat", "Повторить"))
                }
                Spacer(Modifier.height(8.dp))
            }
            FilledTonalButton(onClose, Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("debug_lab_reset")) {
                Text(if (testResult != null) c.tr("Back to setup", "К настройке") else c.tr("Close", "Закрыть"))
            }
        }
    }
}

internal data class PrismTestEnd(val message: String, val durationSeconds: Long? = null, val onRepeat: () -> Unit)
