// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.debug

import com.darkline.phone.diagnostics.DiagnosticRuntime
import com.darkline.phone.diagnostics.DiagnosticEvent
import com.darkline.phone.diagnostics.DiagnosticStage
import com.darkline.phone.diagnostics.DiagnosticOutcome
import com.darkline.phone.diagnostics.DiagnosticReason

import android.content.ContextWrapper
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import android.telecom.Call
import androidx.activity.compose.BackHandler
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.darkline.phone.ui.DebugDeviceCapabilities
import com.darkline.phone.ui.Glyph
import com.darkline.phone.ui.PhoneGlyph
import com.darkline.phone.R
import com.darkline.phone.telecom.AudioPort
import com.darkline.phone.telecom.AudioPortKind
import com.darkline.phone.telecom.CallAvailability
import com.darkline.phone.telecom.CallScreen
import com.darkline.phone.telecom.CallScreenBindings
import com.darkline.phone.telecom.LiveCall
import com.darkline.phone.telecom.PrismEndedScreen
import com.darkline.phone.telecom.PrismTestEnd
import com.darkline.phone.telecom.Session
import com.darkline.phone.telecom.tr
import com.darkline.phone.quickreply.ReplyChoice
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * Local lab, not a Telecom activity: no Session writes, real call notifications, contact lookup,
 * caller-ID provider, microphone, camera, report, phone-account changes or outbound intents.
 * Fixture data remains in memory. An explicitly armed background test only offers an ordinary
 * TEST notification; its one-time tap opens a synthetic screen. The optional media slots are
 * separately entered user-initiated local previews; they are not call actions.
 */
@Composable
internal fun DebugLabScreen(
    onBack: () -> Unit,
    videoPreview: (@Composable (Modifier) -> Unit)? = null,
    noisePreview: (@Composable (() -> Unit) -> Unit)? = null,
    initialFixture: BackgroundLabFixture? = null,
) {
    val context = LocalContext.current
    val activity = remember(context) { generateSequence(context) { (it as? ContextWrapper)?.baseContext }
        .filterIsInstance<ComponentActivity>().firstOrNull() }
    var foreground by remember(activity) { mutableStateOf(activity?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == true) }
    val alert = remember(context) { DebugAlertController(AndroidDebugAlertOutput(context.applicationContext)) }
    var alertStatus by remember { mutableStateOf(DebugAlertStatus.Idle) }
    // Read only a Boolean priority signal; never retain caller identity or modify the real Session.
    val realCallSignal: Boolean? by remember {
        Session.stream.map { snapshot -> when {
            snapshot.calls.isNotEmpty() -> true
            snapshot.availability == CallAvailability.Ready -> false
            else -> null
        } }.distinctUntilChanged()
    }.collectAsState(initial = null)
    LaunchedEffect(context) { Session.refreshIfBound(context) }
    // Unknown is fail-closed for starting a simulation, but only a confirmed real call exits the lab.
    val realCallInProgress = realCallSignal != false
    val defaultContact = DebugContact(
        name = stringResource(R.string.lab_default_name),
        company = stringResource(R.string.lab_default_company),
        label = stringResource(R.string.lab_default_label),
        country = stringResource(R.string.lab_default_region),
        secondaryName = stringResource(R.string.lab_default_secondary),
        initials = "", // derive localized defaults from the displayed name
    )
    var contact by remember(initialFixture) { mutableStateOf(initialFixture?.contact ?: defaultContact) }
    var scenario by remember(initialFixture) { mutableStateOf(initialFixture?.scenario ?: DebugScenario.INCOMING) }
    var delaySeconds by remember { mutableIntStateOf(3) }
    var delayInput by remember { mutableStateOf("3") }
    val validDelay = delayInput.toIntOrNull()?.takeIf { it in 0..300 }
    fun updateDelay(seconds: Int) { delaySeconds = seconds; delayInput = seconds.toString() }
    var remaining by remember { mutableIntStateOf(0) }
    var foregroundDue by remember { mutableLongStateOf(0L) }
    var backgroundMode by remember { mutableStateOf(false) }
    val backgroundStatus by DebugLabBackground.status.collectAsState()
    val backgroundPending = backgroundStatus is BackgroundLabStatus.Counting || backgroundStatus is BackgroundLabStatus.Ready
    var backgroundRemaining by remember { mutableIntStateOf(0) }
    var backgroundAvailable by remember { mutableStateOf(DebugLabBackground.available(context)) }
    var initialConsumed by remember(initialFixture) { mutableStateOf(false) }
    var showCommands by remember { mutableStateOf(false) }
    var runId by remember { mutableIntStateOf(0) }
    var counting by remember { mutableStateOf(false) }
    var state by remember { mutableStateOf<DebugLabState?>(null) }
    var keypad by remember { mutableStateOf(false) }
    var sensorNear by remember { mutableStateOf(false) }
    var chooseScenario by remember { mutableStateOf(false) }
    var useVideo by remember(initialFixture) { mutableStateOf(initialFixture?.useVideo == true) }
    var soundEnabled by remember(initialFixture) { mutableStateOf(initialFixture?.soundEnabled ?: true) }
    var vibrationEnabled by remember(initialFixture) { mutableStateOf(initialFixture?.vibrationEnabled ?: true) }
    var backgroundLeft by remember { mutableStateOf(false) }
    var showNoise by remember { mutableStateOf(false) }
    var showCapabilities by remember { mutableStateOf(false) }
    var startUnavailable by remember { mutableStateOf(false) }
    val ports = listOf(
        AudioPort("debug-earpiece", stringResource(R.string.lab_port_earpiece), AudioPortKind.EARPIECE),
        AudioPort("debug-speaker", stringResource(R.string.lab_port_speaker), AudioPortKind.SPEAKER),
        AudioPort("debug-headset", stringResource(R.string.lab_port_headset), AudioPortKind.WIRED),
        AudioPort("debug-bluetooth", "Bluetooth", AudioPortKind.BLUETOOTH),
    )
    fun trace(event: DiagnosticEvent, stage: DiagnosticStage, outcome: DiagnosticOutcome, reason: DiagnosticReason? = null) =
        DiagnosticRuntime.operation(event, com.darkline.phone.diagnostics.DiagnosticSource.SYNTHETIC).mark(stage, outcome, reason)
    fun setRun(next: DebugLabState) {
        if (state !== next) {
            val event = when (next.latest) {
                DebugEvent.STARTED, DebugEvent.WAITING -> if (next.snapshot.calls.any { it.state == Call.STATE_RINGING })
                    DiagnosticEvent.DEBUG_INCOMING else DiagnosticEvent.DEBUG_SIMULATION
                DebugEvent.CONNECTED -> if (state?.snapshot?.calls?.any { it.state == Call.STATE_RINGING } == true)
                    DiagnosticEvent.DEBUG_ANSWER else DiagnosticEvent.DEBUG_SIMULATION
                DebugEvent.REJECTED -> DiagnosticEvent.DEBUG_REJECT
                DebugEvent.ENDED -> DiagnosticEvent.DEBUG_END
                DebugEvent.MISSED -> DiagnosticEvent.DEBUG_MISSED
                DebugEvent.REMOTE_ENDED -> DiagnosticEvent.DEBUG_REMOTE_END
                else -> DiagnosticEvent.DEBUG_SIMULATION
            }
            val failed = next.latest in setOf(DebugEvent.ROUTE_ERROR, DebugEvent.BUSY, DebugEvent.NO_SIM, DebugEvent.NO_ROLE)
            trace(event, DiagnosticStage.TRANSITION, if (failed) DiagnosticOutcome.BLOCKED else DiagnosticOutcome.OK,
                if (failed) DiagnosticReason.NOT_AVAILABLE else null)
        }
        state = next
    }
    fun resetRun() {
        if (counting || state != null) trace(DiagnosticEvent.DEBUG_SIMULATION, DiagnosticStage.CANCEL, DiagnosticOutcome.CANCELLED)
        alert.stop()
        alertStatus = DebugAlertStatus.Idle
        counting = false
        remaining = 0
        runId++
        state = null
        keypad = false
        sensorNear = false
        showCommands = false
    }
    fun openRun() {
        if (!DebugAlertPolicy.realIdle(context)) { resetRun(); startUnavailable = true; return }
        startUnavailable = false
        alert.stop()
        alertStatus = DebugAlertStatus.Idle
        runId++
        setRun(DebugLabEngine.start(scenario, contact, System.currentTimeMillis(), ports,
            SystemClock.elapsedRealtime(), generation = runId))
        keypad = false
        sensorNear = false
        counting = false
        remaining = 0
    }
    fun openBackground() {
        val fixture = DebugLabBackground.takeReady() ?: return
        contact = fixture.contact
        scenario = fixture.scenario
        useVideo = fixture.useVideo
        soundEnabled = fixture.soundEnabled
        vibrationEnabled = fixture.vibrationEnabled
        openRun()
    }
    fun start() {
        if (counting || backgroundPending || state != null || realCallInProgress || validDelay == null) return
        Session.refreshIfBound(context)
        val live = Session.stream.value
        if (live.calls.isNotEmpty() || live.availability != CallAvailability.Ready || !DebugAlertPolicy.realIdle(context)) {
            startUnavailable = true; return
        }
        startUnavailable = false
        contact = contact.bounded()
        if (backgroundMode && initialFixture == null) {
            backgroundLeft = false
            DebugLabBackground.start(context,
                BackgroundLabFixture(scenario, contact, useVideo, soundEnabled, vibrationEnabled), delaySeconds)
            return
        }
        remaining = delaySeconds
        foregroundDue = SystemClock.elapsedRealtime() + delaySeconds * 1_000L
        runId++
        trace(DiagnosticEvent.DEBUG_TIMER, DiagnosticStage.START, DiagnosticOutcome.OK)
        if (remaining == 0) openRun() else counting = true
    }

    // A local foreground countdown/preview is cancelled at stop. The separately armed,
    // bounded notification test is process-owned and survives Activity stop.
    DisposableEffect(activity) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                foreground = false
                if (DebugLabBackground.status.value != null) {
                    backgroundLeft = true
                    DebugLabBackground.markBackgrounded()
                }
                alert.stop()
            }
            if (event == Lifecycle.Event.ON_STOP) resetRun()
            if (event == Lifecycle.Event.ON_RESUME) {
                foreground = true
                Session.refreshIfBound(context)
                backgroundAvailable = DebugLabBackground.available(context, soundEnabled, vibrationEnabled)
            }
        }
        activity?.lifecycle?.addObserver(observer)
        onDispose {
            activity?.lifecycle?.removeObserver(observer)
            alert.stop()
        }
    }
    LaunchedEffect(realCallSignal) {
        if (realCallSignal == true) {
            DebugLabBackground.cancel()
            resetRun()
            onBack()
        } else if (realCallSignal == null && (counting || state != null)) resetRun()
        else if (realCallSignal == false && initialFixture != null && !initialConsumed) {
            initialConsumed = true
            openRun()
        }
    }
    // Local countdown uses elapsed time, not wall-clock changes or one-second tick drift.
    LaunchedEffect(runId, counting) {
        if (counting) {
            while (counting) {
                remaining = ((foregroundDue - SystemClock.elapsedRealtime()).coerceAtLeast(0L) + 999L).div(1000L).toInt()
                if (remaining == 0) break
                delay(200)
            }
            val live = Session.stream.value
            if (counting && live.calls.isEmpty() && live.availability == CallAvailability.Ready) {
                trace(DiagnosticEvent.DEBUG_TIMER, DiagnosticStage.COMPLETE, DiagnosticOutcome.OK); openRun()
            }
            else if (counting) resetRun()
        }
    }
    LaunchedEffect(soundEnabled, vibrationEnabled, foreground) {
        backgroundAvailable = DebugLabBackground.available(context, soundEnabled, vibrationEnabled)
    }
    LaunchedEffect(backgroundStatus) {
        val pending = backgroundStatus as? BackgroundLabStatus.Counting ?: return@LaunchedEffect
        while (backgroundStatus is BackgroundLabStatus.Counting) {
            backgroundRemaining = ((pending.dueElapsed - SystemClock.elapsedRealtime()).coerceAtLeast(0L) + 999L).div(1000L).toInt()
            delay(200)
        }
    }
    // If the process-owned timer expires while the original lab is still visible, enter the
    // synthetic scenario automatically. After actual backgrounding, an explicit notification
    // tap (after unlock) or Open button is required, never a background Activity/FSI override.
    LaunchedEffect(backgroundStatus, foreground, backgroundLeft) {
        if (backgroundStatus is BackgroundLabStatus.Ready && foreground && !backgroundLeft &&
            DebugAlertPolicy.foregroundUnlocked(context)) openBackground()
    }
    val currentRing = state?.snapshot?.calls?.firstOrNull { it.state == Call.STATE_RINGING }
    val ringDue = currentRing?.id?.let { state?.ringingDeadlines?.get(it) }
    LaunchedEffect(runId, currentRing?.id, ringDue) {
        if (ringDue != null) {
            while (SystemClock.elapsedRealtime() < ringDue)
                delay((ringDue - SystemClock.elapsedRealtime()).coerceIn(1L, 250L))
            state?.let { current ->
                if (current.snapshot.calls.any { it.id == currentRing?.id }) {
                    alert.stop()
                    setRun(DebugLabEngine.expireRinging(current, SystemClock.elapsedRealtime()))
                }
            }
        }
    }
    val signalRingId = state?.let(DebugLabEngine::signalRingingId)
    LaunchedEffect(runId, signalRingId, soundEnabled, vibrationEnabled, foreground) {
        if (signalRingId == null) {
            alert.stop()
            alertStatus = if (currentRing != null) DebugAlertStatus.Quiet else DebugAlertStatus.Idle
            return@LaunchedEffect
        }
        try {
            while (state?.let(DebugLabEngine::signalRingingId) == signalRingId && foreground) {
                val gate = DebugAlertPolicy.inspect(context, soundEnabled, vibrationEnabled,
                    foreground = activity?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == true)
                val previous = alertStatus
                alertStatus = alert.pulse(gate)
                if (previous != alertStatus) {
                    val status = alertStatus
                    val requested = status in setOf(DebugAlertStatus.SoundRequested, DebugAlertStatus.BothRequested, DebugAlertStatus.VibrationRequested)
                    val failed = status in setOf(DebugAlertStatus.SoundFailed, DebugAlertStatus.VibrationFailed, DebugAlertStatus.Failed)
                    trace(DiagnosticEvent.DEBUG_SOUND, DiagnosticStage.ALERT,
                        if (requested) DiagnosticOutcome.OK else if (failed) DiagnosticOutcome.FAILED else DiagnosticOutcome.BLOCKED,
                        if (requested) null else if (failed) DiagnosticReason.START_FAILED else if (status == DebugAlertStatus.DoNotDisturb) DiagnosticReason.DND else DiagnosticReason.NOT_AVAILABLE)
                }
                // If either requested output fails, don't retry it repeatedly; a new test may
                // retry explicitly. System silence and route eligibility are rechecked otherwise.
                if (alertStatus in setOf(DebugAlertStatus.SoundFailed, DebugAlertStatus.VibrationFailed, DebugAlertStatus.Failed)) break
                delay(1_500L)
            }
        } finally { alert.stop() }
    }
    BackHandler {
        when {
            showCapabilities -> showCapabilities = false
            showNoise -> showNoise = false
            chooseScenario -> chooseScenario = false
            showCommands -> showCommands = false
            backgroundPending -> DebugLabBackground.cancel()
            counting || state != null -> { resetRun(); if (initialFixture != null) onBack() }
            else -> onBack()
        }
    }
    if (showCapabilities) {
        DebugDeviceCapabilities(activity = activity, onBack = { showCapabilities = false })
        return
    }
    if (showNoise && noisePreview != null) {
        noisePreview { showNoise = false }
        return
    }
    val running = state
    // Preserve the user's position in the timer/contact setup when cancelling or
    // finishing a synthetic run; the configuration subtree is replaced during countdown.
    val configurationScroll = rememberScrollState()
    Surface(Modifier.fillMaxSize().testTag("debug_lab_root"), color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground) {
    Column(Modifier.fillMaxSize().then(if (running == null) Modifier.safeDrawingPadding().imePadding() else Modifier)) {
        if (running == null) Surface(color = MaterialTheme.colorScheme.tertiaryContainer, modifier = Modifier.fillMaxWidth().testTag("debug_lab_config_toolbar")) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                val closeLabel = stringResource(if (counting || backgroundPending) R.string.lab_back_to_config else R.string.lab_close)
                IconButton(onClick = {
                    when {
                        backgroundPending -> DebugLabBackground.cancel()
                        counting -> { resetRun(); if (initialFixture != null) onBack() }
                        else -> onBack()
                    }
                }, modifier = Modifier.size(48.dp).testTag("debug_lab_close").semantics { contentDescription = closeLabel }) {
                    Glyph(PhoneGlyph.Close, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onTertiaryContainer)
                }
                Column(Modifier.weight(1f).padding(start = 8.dp)) {
                    Text(stringResource(R.string.lab_title), Modifier.testTag("debug_lab_config_title"), style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onTertiaryContainer, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(stringResource(R.string.lab_simulation_badge), style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onTertiaryContainer, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        when {
            backgroundPending -> Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.lab_background_title), style = MaterialTheme.typography.titleLarge)
                if (backgroundStatus is BackgroundLabStatus.Counting) {
                    Text(backgroundRemaining.toString(), style = MaterialTheme.typography.displayLarge,
                        modifier = Modifier.testTag("debug_lab_background_countdown"))
                    Text(stringResource(R.string.lab_background_armed), style = MaterialTheme.typography.bodyMedium)
                } else {
                    val ready = backgroundStatus as? BackgroundLabStatus.Ready
                    Text(stringResource(R.string.lab_background_ready), style = MaterialTheme.typography.bodyMedium)
                    if (ready?.posted == true) {
                        Text(stringResource(if (ready.highImportance) R.string.lab_background_posted
                            else R.string.lab_background_low_importance), style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.testTag("debug_lab_background_delivery"))
                        if (ready.dndActive == true) Text(stringResource(R.string.lab_background_dnd), style = MaterialTheme.typography.bodySmall)
                    }
                    Button(onClick = ::openBackground, modifier = Modifier.fillMaxWidth().testTag("debug_lab_background_open")) {
                        Text(stringResource(R.string.lab_background_open))
                    }
                }
                Button(onClick = { DebugLabBackground.cancel() }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp).testTag("debug_lab_background_cancel")) {
                    Text(stringResource(R.string.lab_cancel_countdown))
                }
            }
            counting -> Column(Modifier.weight(1f).fillMaxWidth().padding(24.dp),
                verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.lab_countdown), style = MaterialTheme.typography.titleLarge)
                Text(remaining.toString(), style = MaterialTheme.typography.displayLarge,
                    modifier = Modifier.testTag("debug_lab_countdown").semantics { liveRegion = LiveRegionMode.Polite })
                LinearProgressIndicator(progress = { if (delaySeconds > 0) remaining.toFloat() / delaySeconds else 0f },
                    modifier = Modifier.fillMaxWidth().padding(vertical = 20.dp))
                Text(stringResource(scenario.label()), style = MaterialTheme.typography.bodyLarge)
                Button(onClick = { resetRun() }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp).testTag("debug_lab_cancel")) {
                    Text(stringResource(R.string.lab_cancel_countdown))
                }
            }
            running != null -> {
                val snapshot = running.snapshot
                val protected = DebugLabEngine.proximityProtected(running, sensorNear)
                fun current(): DebugLabState? = state?.takeIf { it.generation == running.generation &&
                    DebugAlertPolicy.realIdle(context) && !DebugLabEngine.proximityProtected(it, sensorNear) }
                fun replace(next: DebugLabState) {
                    if (state?.let(DebugLabEngine::signalRingingId) != DebugLabEngine.signalRingingId(next)) alert.stop()
                    setRun(next)
                }
                val applyAction: (String, String) -> Unit = { id, action ->
                    current()?.let { replace(DebugLabEngine.action(it, id, action, System.currentTimeMillis(), SystemClock.elapsedRealtime())) }
                }
                val bindings = CallScreenBindings(
                    action = applyAction,
                    digit = { id, digit -> current()?.let { replace(DebugLabEngine.digit(it, id, digit.toString())) } },
                    route = { key -> current()?.let { replace(DebugLabEngine.route(it, key)) } },
                    addCall = { current()?.let { replace(DebugLabEngine.add(it, contact, false, System.currentTimeMillis(), SystemClock.elapsedRealtime())) } },
                    callerCard = { call -> DebugCallerCard(call, contact) },
                    initialsOverride = { call -> contact.initials.takeIf { it.isNotBlank() &&
                        call.id.startsWith("debug-primary") && !call.name.isNullOrBlank() } },
                    carrierVideo = { _ ->
                        Surface(Modifier.fillMaxWidth().height(150.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                            Box(contentAlignment = Alignment.Center) { Text(stringResource(R.string.lab_video_mock)) }
                        }
                    },
                    incomingBackdrop = { _ ->
                        if (useVideo && videoPreview != null) videoPreview(Modifier.fillMaxSize())
                    },
                    // Deliberately fictional text; never read the operator business card or
                    // personal templates and never call the real SMS/Telecom binding.
                    quickReplies = { _ -> listOf(ReplyChoice("test-generic-1", context.tr("TEST: I cannot answer right now.", "ТЕСТ: сейчас не могу ответить.")),
                        ReplyChoice("test-generic-2", context.tr("TEST: message me later.", "ТЕСТ: напишите мне позже."))) },
                    reply = { id, _, _ -> applyAction(id, "reply-fixture") },
                    canActNow = { id ->
                        val live = Session.stream.value
                        live.availability == CallAvailability.Ready && live.calls.isEmpty() &&
                            state?.let { it.generation == running.generation && !DebugLabEngine.proximityProtected(it, sensorNear) &&
                                it.snapshot.calls.any { call -> call.id == id } } == true
                    },
                    unlockedNow = { state?.locked == false },
                    simulated = true,
                    chooseLine = { call ->
                        listOf(contact.account.ifBlank { "SIM 1" }, contact.secondaryAccount.ifBlank { "SIM 2" }).forEach { line ->
                            OutlinedButton(onClick = { current()?.let { replace(DebugLabEngine.line(it, call.id, line)) } }) {
                                Text(line)
                            }
                        }
                    },
                )
                Box(Modifier.weight(1f).fillMaxWidth().testTag("debug_lab_preview")) {
                    if (snapshot.calls.isNotEmpty()) {
                        CallScreen(snapshot, keypad, running.locked, { keypad = it }, bindings,
                            banner = {
                                val alertInfo = stringResource(alertStatus.label())
                                val failed = alertStatus in setOf(DebugAlertStatus.SoundFailed, DebugAlertStatus.VibrationFailed,
                                    DebugAlertStatus.Failed, DebugAlertStatus.Unavailable)
                                TextButton(onClick = { showCommands = true }, contentPadding = PaddingValues(horizontal = 6.dp),
                                    colors = ButtonDefaults.textButtonColors(containerColor = Color(0xFF30230B), contentColor = Color(0xFFFFD180)),
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("debug_lab_commands").semantics {
                                        stateDescription = alertInfo
                                    }) {
                                    Text(stringResource(R.string.lab_test_badge) + if (failed) " !" else "",
                                        color = Color(0xFFFFD180), maxLines = 1, style = MaterialTheme.typography.labelLarge)
                                }
                            }, proximityProtected = protected)
                    } else {
                        PrismEndedScreen(ended = null, recovering = false,
                            onClose = { resetRun(); if (initialFixture != null) onBack() },
                            testResult = PrismTestEnd(message = stringResource(running.latest.label()),
                                durationSeconds = running.endedDurationSeconds,
                                onRepeat = { resetRun(); if (realCallSignal == false) openRun() }))
                    }
                }
            }
            else -> Column(Modifier.weight(1f).fillMaxWidth().testTag("debug_lab_configuration")) {
                // The complete setup scrolls independently; the one primary Start/Arm
                // action stays in its own safe, IME-aware footer at every scroll position.
                Column(Modifier.weight(1f).fillMaxWidth().testTag("debug_lab_configuration_form")
                    .verticalScroll(configurationScroll).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.lab_explanation), style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(onClick = { showCapabilities = true },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("debug_lab_device_diagnostics")) {
                    Glyph(PhoneGlyph.Settings, Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.lab_device_diagnostics))
                }
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.lab_scenario), style = MaterialTheme.typography.titleMedium)
                        OutlinedButton(onClick = { chooseScenario = true }, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(scenario.label()))
                        }
                        Text(stringResource(R.string.lab_delay, delaySeconds), style = MaterialTheme.typography.bodyLarge)
                        Slider(value = delaySeconds.toFloat(), onValueChange = { updateDelay(it.roundToInt().coerceIn(0, 300)) },
                            valueRange = 0f..300f, modifier = Modifier.testTag("debug_lab_delay"))
                        OutlinedTextField(value = delayInput, onValueChange = { raw ->
                            delayInput = raw.filter { it in '0'..'9' }.take(4)
                            delayInput.toIntOrNull()?.takeIf { it in 0..300 }?.let { delaySeconds = it }
                        }, label = { Text(stringResource(R.string.lab_delay_exact)) }, singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            isError = validDelay == null,
                            supportingText = { Text(stringResource(R.string.lab_delay_range)) },
                            modifier = Modifier.fillMaxWidth().testTag("debug_lab_delay_exact"))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(0, 3, 10, 30).forEach { seconds ->
                                FilterChip(selected = delaySeconds == seconds, onClick = { updateDelay(seconds) },
                                    label = { Text(stringResource(R.string.lab_seconds_short, seconds)) }, modifier = Modifier.weight(1f))
                            }
                        }
                        if (initialFixture == null) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(stringResource(R.string.lab_background_title))
                                    Text(stringResource(R.string.lab_background_help), style = MaterialTheme.typography.bodySmall)
                                }
                                Switch(checked = backgroundMode, onCheckedChange = { backgroundMode = it },
                                    modifier = Modifier.testTag("debug_lab_background_switch"))
                            }
                            if (backgroundMode) {
                                if (!backgroundAvailable) Text(stringResource(R.string.lab_background_permission),
                                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                                TextButton(onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)) } }) {
                                    Text(stringResource(R.string.lab_background_open_settings))
                                }
                            }
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(stringResource(R.string.lab_sound))
                                Text(stringResource(R.string.lab_sound_help), style = MaterialTheme.typography.bodySmall)
                            }
                            Switch(checked = soundEnabled, onCheckedChange = { soundEnabled = it },
                                modifier = Modifier.testTag("debug_lab_sound"))
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.lab_vibration), modifier = Modifier.weight(1f))
                            Switch(checked = vibrationEnabled, onCheckedChange = { vibrationEnabled = it },
                                modifier = Modifier.testTag("debug_lab_vibration"))
                        }
                        if (realCallSignal == null || startUnavailable) Text(stringResource(R.string.lab_phone_state_unknown), color = MaterialTheme.colorScheme.error)
                        (backgroundStatus as? BackgroundLabStatus.Unavailable)?.let { failure ->
                            Text(stringResource(when (failure.reason) {
                                BackgroundLabFailure.PHONE_UNAVAILABLE -> R.string.lab_phone_state_unknown
                                BackgroundLabFailure.NOTIFICATIONS_DISABLED -> R.string.lab_background_permission
                                BackgroundLabFailure.POST_FAILED -> R.string.lab_background_post_failed
                                BackgroundLabFailure.EXPIRED -> R.string.lab_background_expired
                                BackgroundLabFailure.INVALID_DELAY -> R.string.lab_delay_range
                            }), color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.testTag("debug_lab_background_failure"))
                        }
                    }
                }
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                        Text(stringResource(R.string.lab_contact), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.lab_contact_help), style = MaterialTheme.typography.bodySmall)
                        LabField(contact.name, R.string.lab_name, 80) { contact = contact.copy(name = it) }
                        LabField(contact.number, R.string.lab_number, 64, Modifier.testTag("debug_lab_number"), KeyboardType.Phone) { contact = contact.copy(number = it) }
                        LabField(contact.company, R.string.lab_company, 64) { contact = contact.copy(company = it) }
                        LabField(contact.label, R.string.lab_label, 64) { contact = contact.copy(label = it) }
                        LabField(contact.country, R.string.lab_region, 48) { contact = contact.copy(country = it) }
                        LabField(contact.initials, R.string.lab_initials, 2) { contact = contact.copy(initials = it) }
                        LabField(contact.account, R.string.lab_sim, 32) { contact = contact.copy(account = it) }
                        HorizontalDivider()
                        Text(stringResource(R.string.lab_secondary), style = MaterialTheme.typography.titleSmall)
                        LabField(contact.secondaryName, R.string.lab_name, 80) { contact = contact.copy(secondaryName = it) }
                        LabField(contact.secondaryNumber, R.string.lab_number, 64, keyboardType = KeyboardType.Phone) { contact = contact.copy(secondaryNumber = it) }
                        LabField(contact.secondaryAccount, R.string.lab_sim, 32) { contact = contact.copy(secondaryAccount = it) }
                        TextButton(onClick = { contact = defaultContact }) { Text(stringResource(R.string.lab_reset_contact)) }
                    }
                }
                if (videoPreview != null || noisePreview != null) Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.lab_local_media), style = MaterialTheme.typography.titleMedium)
                        if (videoPreview != null) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(stringResource(R.string.lab_use_video))
                                Text(stringResource(R.string.lab_use_video_help), style = MaterialTheme.typography.bodySmall)
                            }
                            Switch(checked = useVideo, onCheckedChange = { useVideo = it })
                        }
                        if (noisePreview != null) OutlinedButton(onClick = { showNoise = true }, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.lab_noise_preview))
                        }
                    }
                }
                    Spacer(Modifier.height(8.dp))
                }
                Surface(Modifier.fillMaxWidth().testTag("debug_lab_config_footer"),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    contentColor = MaterialTheme.colorScheme.onSurface) {
                    Column(Modifier.fillMaxWidth()) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        val disabledReason = when {
                            realCallInProgress -> stringResource(R.string.lab_phone_state_unknown)
                            validDelay == null -> stringResource(R.string.lab_delay_range)
                            backgroundMode && !backgroundAvailable -> stringResource(R.string.lab_background_permission)
                            else -> null
                        }
                        Button(onClick = { start() }, enabled = !realCallInProgress && validDelay != null &&
                            (!backgroundMode || backgroundAvailable),
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
                                .heightIn(min = 48.dp).testTag("debug_lab_start").semantics {
                                    disabledReason?.let { stateDescription = it }
                                }) {
                            Text(stringResource(if (backgroundMode) R.string.lab_background_arm else R.string.lab_start),
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                        }
                    }
                }
            }
        }
    }
    }
    if (showCommands && running != null && running.snapshot.calls.isNotEmpty()) AlertDialog(
        onDismissRequest = { showCommands = false },
        title = { Text(stringResource(R.string.lab_commands)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.lab_latest, stringResource(running.latest.label())),
                    modifier = Modifier.testTag("debug_lab_latest").semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.labelLarge)
                Text(stringResource(alertStatus.label()), modifier = Modifier.testTag("debug_lab_signal_status"),
                    style = MaterialTheme.typography.bodySmall)
                fun current(): DebugLabState? = state?.takeIf { it.generation == running.generation && DebugAlertPolicy.realIdle(context) }
                fun applyTestAction(id: String, verb: String) {
                    current()?.let { next ->
                        val updated = DebugLabEngine.action(next, id, verb, System.currentTimeMillis(), SystemClock.elapsedRealtime())
                        if (DebugLabEngine.signalRingingId(next) != DebugLabEngine.signalRingingId(updated)) alert.stop()
                        setRun(updated)
                    }
                    showCommands = false
                }
                if (running.snapshot.calls.any { it.state in setOf(Call.STATE_DIALING, Call.STATE_CONNECTING) })
                    OutlinedButton(onClick = { current()?.let { setRun(DebugLabEngine.connect(it, System.currentTimeMillis(), SystemClock.elapsedRealtime())) }; showCommands = false },
                        modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.lab_connect)) }
                if (running.snapshot.calls.size == 1 && running.snapshot.calls.single().state in setOf(Call.STATE_ACTIVE, Call.STATE_HOLDING))
                    OutlinedButton(onClick = { current()?.let { setRun(DebugLabEngine.add(it, contact, true, System.currentTimeMillis(), SystemClock.elapsedRealtime())) }; showCommands = false },
                        modifier = Modifier.fillMaxWidth().testTag("debug_lab_second")) { Text(stringResource(R.string.lab_second_incoming)) }
                OutlinedButton(onClick = { current()?.let { state = it.copy(locked = !it.locked) }; showCommands = false },
                    modifier = Modifier.fillMaxWidth()) { Text(stringResource(if (running.locked) R.string.lab_unlock else R.string.lab_lock)) }
                OutlinedButton(onClick = {
                    sensorNear = !sensorNear
                    current()?.let { state = it.event(if (sensorNear) DebugEvent.PROXIMITY_NEAR else DebugEvent.PROXIMITY_FAR) }
                    showCommands = false
                }, modifier = Modifier.fillMaxWidth().testTag("debug_lab_proximity")) {
                    Text(if (sensorNear) stringResource(R.string.lab_simulate_far) else stringResource(R.string.lab_simulate_near))
                }
                Text(stringResource(R.string.lab_proximity_help), style = MaterialTheme.typography.bodySmall)
                running.snapshot.calls.firstOrNull { it.state == Call.STATE_RINGING }?.let { incoming ->
                    OutlinedButton(onClick = { applyTestAction(incoming.id, "block-fixture") },
                        modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.lab_simulate_block)) }
                    OutlinedButton(onClick = { applyTestAction(incoming.id, "miss-fixture") },
                        modifier = Modifier.fillMaxWidth().testTag("debug_lab_missed")) { Text(stringResource(R.string.lab_simulate_missed)) }
                }
                running.snapshot.calls.forEachIndexed { index, call ->
                    OutlinedButton(onClick = { applyTestAction(call.id, "remote-end") },
                        modifier = Modifier.fillMaxWidth().testTag("debug_lab_remote_end_$index")) {
                        Text(if (running.snapshot.calls.size == 1) stringResource(R.string.lab_remote_end)
                            else stringResource(R.string.lab_remote_end_line, index + 1))
                    }
                }
                OutlinedButton(onClick = { resetRun(); if (initialFixture != null) onBack() },
                    modifier = Modifier.fillMaxWidth().testTag("debug_lab_exit_run")) {
                    Text(stringResource(R.string.lab_back_to_config))
                }
                HorizontalDivider()
                running.events.asReversed().forEachIndexed { index, event ->
                    Text("${running.events.size - index}. ${stringResource(event.label())}", style = MaterialTheme.typography.bodySmall)
                }
            }
        }, confirmButton = { TextButton(onClick = { showCommands = false }) { Text(stringResource(R.string.lab_close)) } },
    )
    if (chooseScenario) AlertDialog(onDismissRequest = { chooseScenario = false },
        title = { Text(stringResource(R.string.lab_scenario)) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                DebugScenario.entries.forEach { option ->
                    TextButton(onClick = { scenario = option; chooseScenario = false }, modifier = Modifier.fillMaxWidth()) {
                        Text((if (scenario == option) "✓  " else "") + stringResource(option.label()))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { chooseScenario = false }) { Text(stringResource(R.string.lab_close)) } })
}

@Composable
private fun LabField(value: String, label: Int, limit: Int, modifier: Modifier = Modifier,
                     keyboardType: KeyboardType = KeyboardType.Text, onChange: (String) -> Unit) {
    OutlinedTextField(value = value, onValueChange = { onChange(it.filterNot(Char::isISOControl).take(limit)) },
        label = { Text(stringResource(label)) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType), modifier = modifier.fillMaxWidth())
}

@Composable
private fun DebugCallerCard(call: LiveCall, contact: DebugContact) {
    if (call.id.startsWith("debug-secondary") || call.id.startsWith("debug-conference") || call.name.isNullOrBlank()) return
    // Renderer owns identity, initials, number and SIM. This slot is a single optional detail.
    val detail = listOf(contact.company, contact.label, contact.country).filter(String::isNotBlank).joinToString(" · ")
    if (detail.isNotBlank()) Text(detail, Modifier.testTag("prism_caller_detail"), maxLines = 1, overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.bodySmall.copy(fontSize = 14.sp))
}

private fun DebugScenario.label(): Int = when (this) {
    DebugScenario.INCOMING -> R.string.lab_scenario_incoming
    DebugScenario.UNKNOWN -> R.string.lab_scenario_unknown
    DebugScenario.HIDDEN -> R.string.lab_scenario_hidden
    DebugScenario.VIDEO_INCOMING -> R.string.lab_scenario_video_incoming
    DebugScenario.LOCKED_INCOMING -> R.string.lab_scenario_locked_incoming
    DebugScenario.OUTGOING -> R.string.lab_scenario_outgoing
    DebugScenario.CONNECTING -> R.string.lab_scenario_connecting
    DebugScenario.CHOOSE_SIM -> R.string.lab_scenario_choose_sim
    DebugScenario.ACTIVE -> R.string.lab_scenario_active
    DebugScenario.HELD -> R.string.lab_scenario_held
    DebugScenario.CALL_WAITING -> R.string.lab_scenario_call_waiting
    DebugScenario.TWO_CALLS -> R.string.lab_scenario_two_calls
    DebugScenario.CONFERENCE -> R.string.lab_scenario_conference
    DebugScenario.DTMF_WAIT -> R.string.lab_scenario_dtmf_wait
    DebugScenario.ROUTE_ERROR -> R.string.lab_scenario_route_error
    DebugScenario.MISSED -> R.string.lab_scenario_missed
    DebugScenario.REJECTED -> R.string.lab_scenario_rejected
    DebugScenario.BUSY -> R.string.lab_scenario_busy
    DebugScenario.NO_SIM -> R.string.lab_scenario_no_sim
    DebugScenario.NO_ROLE -> R.string.lab_scenario_no_role
    DebugScenario.ENDED -> R.string.lab_scenario_ended
    DebugScenario.ACTIVE_VIDEO -> R.string.lab_scenario_active_video
    DebugScenario.ACTIVE_NO_HOLD -> R.string.lab_scenario_active_no_hold
    DebugScenario.ACTIVE_NO_AUDIO_ROUTE -> R.string.lab_scenario_active_no_audio_route
    DebugScenario.ACTIVE_NO_ADD -> R.string.lab_scenario_active_no_add
    DebugScenario.TWO_CALLS_NO_MERGE -> R.string.lab_scenario_two_calls_no_merge
    DebugScenario.DISCONNECTING -> R.string.lab_scenario_disconnecting
    DebugScenario.ACTIVE_UNKNOWN_LINE -> R.string.lab_scenario_active_unknown_line
    DebugScenario.WAITING_LOCKED -> R.string.lab_scenario_waiting_locked
}

private fun DebugEvent.label(): Int = when (this) {
    DebugEvent.STARTED -> R.string.lab_event_started
    DebugEvent.CONNECTED -> R.string.lab_event_connected
    DebugEvent.REJECTED -> R.string.lab_event_rejected
    DebugEvent.ENDED -> R.string.lab_event_ended
    DebugEvent.SILENCED -> R.string.lab_event_silenced
    DebugEvent.MUTED -> R.string.lab_event_muted
    DebugEvent.UNMUTED -> R.string.lab_event_unmuted
    DebugEvent.HELD -> R.string.lab_event_held
    DebugEvent.RESUMED -> R.string.lab_event_resumed
    DebugEvent.MERGED -> R.string.lab_event_merged
    DebugEvent.SWAPPED -> R.string.lab_event_swapped
    DebugEvent.DTMF -> R.string.lab_event_dtmf
    DebugEvent.DTMF_CONTINUED -> R.string.lab_event_dtmf_continued
    DebugEvent.DTMF_CANCELLED -> R.string.lab_event_dtmf_cancelled
    DebugEvent.ROUTE -> R.string.lab_event_route
    DebugEvent.ROUTE_ERROR -> R.string.lab_event_route_error
    DebugEvent.REMOTE_ENDED -> R.string.lab_event_remote_ended
    DebugEvent.LINE_SELECTED -> R.string.lab_event_line_selected
    DebugEvent.ADDED_CALL -> R.string.lab_event_added_call
    DebugEvent.WAITING -> R.string.lab_event_waiting
    DebugEvent.MISSED -> R.string.lab_event_missed
    DebugEvent.BUSY -> R.string.lab_event_busy
    DebugEvent.NO_SIM -> R.string.lab_event_no_sim
    DebugEvent.NO_ROLE -> R.string.lab_event_no_role
    DebugEvent.BLOCKED -> R.string.lab_event_blocked
    DebugEvent.SMS_REPLY_TESTED -> R.string.lab_event_sms_reply
    DebugEvent.PROXIMITY_NEAR -> R.string.lab_event_near
    DebugEvent.PROXIMITY_FAR -> R.string.lab_event_far
}

private fun DebugAlertStatus.label(): Int = when (this) {
    DebugAlertStatus.Idle -> R.string.lab_alert_idle
    DebugAlertStatus.Quiet -> R.string.lab_alert_quiet
    DebugAlertStatus.Disabled -> R.string.lab_alert_disabled
    DebugAlertStatus.DeviceSilent -> R.string.lab_alert_silent
    DebugAlertStatus.DoNotDisturb -> R.string.lab_alert_dnd
    DebugAlertStatus.Unavailable -> R.string.lab_alert_unavailable
    DebugAlertStatus.SoundRequested -> R.string.lab_alert_sound
    DebugAlertStatus.VibrationRequested -> R.string.lab_alert_vibration
    DebugAlertStatus.BothRequested -> R.string.lab_alert_both
    DebugAlertStatus.SoundFailed -> R.string.lab_alert_sound_failed
    DebugAlertStatus.VibrationFailed -> R.string.lab_alert_vibration_failed
    DebugAlertStatus.Failed -> R.string.lab_alert_failed
}
