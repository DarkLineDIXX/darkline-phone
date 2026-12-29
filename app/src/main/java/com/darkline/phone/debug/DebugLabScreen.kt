// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.debug

import android.content.ContextWrapper
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import android.telecom.Call
import androidx.activity.compose.BackHandler
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import com.darkline.phone.R
import com.darkline.phone.telecom.AudioPort
import com.darkline.phone.telecom.CallAvailability
import com.darkline.phone.telecom.CallScreen
import com.darkline.phone.telecom.CallScreenBindings
import com.darkline.phone.telecom.LiveCall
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
    val backgroundPending = backgroundStatus is BackgroundLabStatus.Counting || backgroundStatus == BackgroundLabStatus.Ready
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
    var showNoise by remember { mutableStateOf(false) }
    val ports = listOf(
        AudioPort("debug-earpiece", stringResource(R.string.lab_port_earpiece)),
        AudioPort("debug-speaker", stringResource(R.string.lab_port_speaker)),
        AudioPort("debug-headset", stringResource(R.string.lab_port_headset)),
        AudioPort("debug-bluetooth", "Bluetooth"),
    )
    fun resetRun() {
        counting = false
        remaining = 0
        runId++
        state = null
        keypad = false
        sensorNear = false
        showCommands = false
    }
    fun openRun() {
        state = DebugLabEngine.start(scenario, contact, System.currentTimeMillis(), ports, SystemClock.elapsedRealtime())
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
        openRun()
    }
    fun start() {
        if (counting || backgroundPending || state != null || realCallInProgress || validDelay == null) return
        Session.refreshIfBound(context)
        val live = Session.stream.value
        if (live.calls.isNotEmpty() || live.availability != CallAvailability.Ready) return
        contact = contact.bounded()
        if (backgroundMode && initialFixture == null) {
            DebugLabBackground.start(context, BackgroundLabFixture(scenario, contact, useVideo), delaySeconds)
            return
        }
        remaining = delaySeconds
        foregroundDue = SystemClock.elapsedRealtime() + delaySeconds * 1_000L
        runId++
        if (remaining == 0) openRun() else counting = true
    }

    // A local foreground countdown/preview is cancelled at stop. The separately armed,
    // bounded notification test is process-owned and survives Activity stop.
    val activity = generateSequence(context) { (it as? ContextWrapper)?.baseContext }
        .filterIsInstance<ComponentActivity>().firstOrNull()
    DisposableEffect(activity) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) resetRun()
            if (event == Lifecycle.Event.ON_RESUME) {
                Session.refreshIfBound(context)
                backgroundAvailable = DebugLabBackground.available(context)
            }
        }
        activity?.lifecycle?.addObserver(observer)
        onDispose { activity?.lifecycle?.removeObserver(observer) }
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
            if (counting && live.calls.isEmpty() && live.availability == CallAvailability.Ready) openRun()
            else if (counting) resetRun()
        }
    }
    LaunchedEffect(backgroundStatus) {
        val pending = backgroundStatus as? BackgroundLabStatus.Counting ?: return@LaunchedEffect
        while (backgroundStatus is BackgroundLabStatus.Counting) {
            backgroundRemaining = ((pending.dueElapsed - SystemClock.elapsedRealtime()).coerceAtLeast(0L) + 999L).div(1000L).toInt()
            delay(200)
        }
    }
    BackHandler {
        when {
            showNoise -> showNoise = false
            chooseScenario -> chooseScenario = false
            showCommands -> showCommands = false
            backgroundPending -> DebugLabBackground.cancel()
            counting || state != null -> if (initialFixture != null) onBack() else resetRun()
            else -> onBack()
        }
    }
    if (showNoise && noisePreview != null) {
        noisePreview { showNoise = false }
        return
    }
    val running = state
    // Preserve the user's position in the timer/contact setup when cancelling or
    // finishing a synthetic run; the configuration subtree is replaced during countdown.
    val configurationScroll = rememberScrollState()
    Column(Modifier.fillMaxSize().testTag("debug_lab_root")) {
        Surface(color = MaterialTheme.colorScheme.tertiaryContainer, modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = {
                    when {
                        backgroundPending -> DebugLabBackground.cancel()
                        counting || running != null -> if (initialFixture != null) onBack() else resetRun()
                        else -> onBack()
                    }
                }) {
                    Text(stringResource(if (counting || running != null || backgroundPending) R.string.lab_back_to_config else R.string.lab_close))
                }
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.lab_title), style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onTertiaryContainer)
                    Text(stringResource(R.string.lab_simulation_badge), style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onTertiaryContainer)
                }
                if (running != null && running.snapshot.calls.isNotEmpty()) {
                    TextButton(onClick = { showCommands = true }, modifier = Modifier.testTag("debug_lab_commands")) {
                        Text(stringResource(R.string.lab_commands))
                    }
                }
            }
        }
        when {
            backgroundPending -> Column(Modifier.weight(1f).fillMaxWidth().padding(24.dp),
                verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.lab_background_title), style = MaterialTheme.typography.titleLarge)
                if (backgroundStatus is BackgroundLabStatus.Counting) {
                    Text(backgroundRemaining.toString(), style = MaterialTheme.typography.displayLarge,
                        modifier = Modifier.testTag("debug_lab_background_countdown"))
                    Text(stringResource(R.string.lab_background_armed), style = MaterialTheme.typography.bodyMedium)
                } else {
                    Text(stringResource(R.string.lab_background_ready), style = MaterialTheme.typography.bodyMedium)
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
                val applyAction: (String, String) -> Unit = { id, action ->
                    state?.let { if (!DebugLabEngine.proximityProtected(it, sensorNear)) state = DebugLabEngine.action(it, id, action, System.currentTimeMillis(), SystemClock.elapsedRealtime()) }
                }
                val bindings = CallScreenBindings(
                    action = applyAction,
                    digit = { id, digit -> state?.let { state = DebugLabEngine.digit(it, id, digit.toString()) } },
                    route = { key -> state?.let { state = DebugLabEngine.route(it, key) } },
                    addCall = { state?.let { state = DebugLabEngine.add(it, contact, false, System.currentTimeMillis()) } },
                    callerCard = { call -> DebugCallerCard(call, contact) },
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
                    canActNow = { id -> state?.let { current -> !DebugLabEngine.proximityProtected(current, sensorNear) && current.snapshot.calls.any { it.id == id } } == true },
                    unlockedNow = { state?.locked == false },
                    simulated = true,
                    chooseLine = { call ->
                        listOf(contact.account.ifBlank { "SIM 1" }, contact.secondaryAccount.ifBlank { "SIM 2" }).forEach { line ->
                            OutlinedButton(onClick = { state?.let { state = DebugLabEngine.line(it, call.id, line) } }) {
                                Text(line)
                            }
                        }
                    },
                )
                Box(Modifier.weight(1f).fillMaxWidth().testTag("debug_lab_preview")) {
                    if (snapshot.calls.isNotEmpty()) {
                        CallScreen(snapshot, keypad, running.locked, { keypad = it }, bindings, proximityProtected = protected)
                    } else {
                        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(stringResource(running.latest.label()), style = MaterialTheme.typography.headlineMedium,
                                modifier = Modifier.testTag("debug_lab_outcome"))
                            Spacer(Modifier.height(8.dp))
                            Text(stringResource(R.string.lab_outcome_help), style = MaterialTheme.typography.bodyMedium)
                            Button(onClick = { if (initialFixture != null) onBack() else resetRun() }, modifier = Modifier.padding(top = 16.dp).testTag("debug_lab_reset")) {
                                Text(stringResource(R.string.lab_back_to_config))
                            }
                        }
                    }
                }
            }
            else -> Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(configurationScroll).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.lab_explanation), style = MaterialTheme.typography.bodyMedium)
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
                            if (backgroundMode && !backgroundAvailable) {
                                Text(stringResource(R.string.lab_background_permission), color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall)
                                TextButton(onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)) } }) {
                                    Text(stringResource(R.string.lab_background_open_settings))
                                }
                            }
                        }
                        if (realCallSignal == null) Text(stringResource(R.string.lab_phone_state_unknown), color = MaterialTheme.colorScheme.error)
                        if (backgroundStatus == BackgroundLabStatus.Unavailable)
                            Text(stringResource(R.string.lab_background_unavailable), color = MaterialTheme.colorScheme.error)
                        Button(onClick = { start() }, enabled = !realCallInProgress && validDelay != null &&
                            (!backgroundMode || backgroundAvailable), modifier = Modifier.fillMaxWidth().testTag("debug_lab_start")) {
                            Text(stringResource(if (backgroundMode) R.string.lab_background_arm else R.string.lab_start))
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
                        LabField(contact.initials, R.string.lab_initials, 4) { contact = contact.copy(initials = it) }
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
                if (running.snapshot.calls.any { it.state in setOf(Call.STATE_DIALING, Call.STATE_CONNECTING) })
                    OutlinedButton(onClick = { state?.let { state = DebugLabEngine.connect(it, System.currentTimeMillis(), SystemClock.elapsedRealtime()) }; showCommands = false },
                        modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.lab_connect)) }
                if (running.snapshot.calls.size == 1 && running.snapshot.calls.single().state in setOf(Call.STATE_ACTIVE, Call.STATE_HOLDING))
                    OutlinedButton(onClick = { state?.let { state = DebugLabEngine.add(it, contact, true, System.currentTimeMillis()) }; showCommands = false },
                        modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.lab_second_incoming)) }
                OutlinedButton(onClick = { state = running.copy(locked = !running.locked); showCommands = false },
                    modifier = Modifier.fillMaxWidth()) { Text(stringResource(if (running.locked) R.string.lab_unlock else R.string.lab_lock)) }
                OutlinedButton(onClick = {
                    sensorNear = !sensorNear
                    state = running.event(if (sensorNear) DebugEvent.PROXIMITY_NEAR else DebugEvent.PROXIMITY_FAR)
                    showCommands = false
                }, modifier = Modifier.fillMaxWidth().testTag("debug_lab_proximity")) {
                    Text(if (sensorNear) stringResource(R.string.lab_simulate_far) else stringResource(R.string.lab_simulate_near))
                }
                Text(stringResource(R.string.lab_proximity_help), style = MaterialTheme.typography.bodySmall)
                running.snapshot.calls.firstOrNull { it.state == Call.STATE_RINGING }?.let { incoming ->
                    OutlinedButton(onClick = {
                        state = DebugLabEngine.action(running, incoming.id, "block-fixture", System.currentTimeMillis())
                        showCommands = false
                    }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.lab_simulate_block)) }
                    OutlinedButton(onClick = {
                        state = DebugLabEngine.action(running, incoming.id, "miss-fixture", System.currentTimeMillis())
                        showCommands = false
                    }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.lab_simulate_missed)) }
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
    if (call.id == "debug-secondary" || call.name.isNullOrBlank()) return
    // Renderer owns identity, initials, number and SIM. This slot is a single optional detail.
    val detail = listOf(contact.company, contact.label, contact.country).filter(String::isNotBlank).joinToString(" · ")
    if (detail.isNotBlank()) Text(detail, maxLines = 1, overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.bodySmall)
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
