// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.debug

import android.telecom.Call
import androidx.activity.compose.BackHandler
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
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
import com.darkline.phone.telecom.CallScreen
import com.darkline.phone.telecom.CallScreenBindings
import com.darkline.phone.telecom.LiveCall
import com.darkline.phone.telecom.Session
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * Local lab, not a Telecom activity: no Session writes, notifications, contact lookup, caller-ID
 * provider, microphone, camera, report, phone-account changes or outbound intents. Fields and
 * simulated state exist only while this composable is mounted. The optional media slots are
 * separately entered user-initiated local previews; they are not call actions.
 */
@Composable
internal fun DebugLabScreen(
    onBack: () -> Unit,
    videoPreview: (@Composable (Modifier) -> Unit)? = null,
    noisePreview: (@Composable (() -> Unit) -> Unit)? = null,
) {
    val context = LocalContext.current
    // Read only a Boolean priority signal; never retain caller identity or modify the real Session.
    val realCallSignal: Boolean? by remember { Session.stream.map { it.calls.isNotEmpty() }.distinctUntilChanged() }
        .collectAsState(initial = null)
    // Unknown is fail-closed for starting a simulation, but only a confirmed real call exits the lab.
    val realCallInProgress = realCallSignal != false
    val defaultContact = DebugContact(
        name = stringResource(R.string.lab_default_name),
        company = stringResource(R.string.lab_default_company),
        label = stringResource(R.string.lab_default_label),
        country = stringResource(R.string.lab_default_region),
        secondaryName = stringResource(R.string.lab_default_secondary),
    )
    var contact by remember { mutableStateOf(defaultContact) }
    var scenario by remember { mutableStateOf(DebugScenario.INCOMING) }
    var delaySeconds by remember { mutableIntStateOf(3) }
    var delayInput by remember { mutableStateOf("3") }
    val validDelay = delayInput.toIntOrNull()?.takeIf { it in 0..300 }
    fun updateDelay(seconds: Int) { delaySeconds = seconds; delayInput = seconds.toString() }
    var remaining by remember { mutableIntStateOf(0) }
    var runId by remember { mutableIntStateOf(0) }
    var counting by remember { mutableStateOf(false) }
    var state by remember { mutableStateOf<DebugLabState?>(null) }
    var keypad by remember { mutableStateOf(false) }
    var chooseScenario by remember { mutableStateOf(false) }
    var useVideo by remember { mutableStateOf(false) }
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
    }
    fun openRun() {
        state = DebugLabEngine.start(scenario, contact, System.currentTimeMillis(), ports)
        keypad = false
        counting = false
        remaining = 0
    }
    fun start() {
        if (counting || state != null || realCallInProgress || validDelay == null) return
        contact = contact.bounded()
        remaining = delaySeconds
        runId++
        if (remaining == 0) openRun() else counting = true
    }

    // Leaving the app cancels the lab timer/preview; no synthetic call appears in the background.
    val activity = context as? ComponentActivity
    DisposableEffect(activity) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) resetRun()
        }
        activity?.lifecycle?.addObserver(observer)
        onDispose { activity?.lifecycle?.removeObserver(observer) }
    }
    LaunchedEffect(realCallSignal) {
        if (realCallSignal == true) {
            resetRun()
            onBack()
        }
    }
    // Cancellation is tied to composition lifecycle and explicit run token.
    LaunchedEffect(runId, counting) {
        if (counting) {
            while (remaining > 0) {
                delay(1000)
                remaining--
            }
            if (counting && !realCallInProgress) openRun()
        }
    }
    BackHandler {
        when {
            showNoise -> showNoise = false
            chooseScenario -> chooseScenario = false
            counting || state != null -> resetRun()
            else -> onBack()
        }
    }
    if (showNoise && noisePreview != null) {
        noisePreview { showNoise = false }
        return
    }
    val running = state
    Column(Modifier.fillMaxSize().testTag("debug_lab_root")) {
        Surface(color = MaterialTheme.colorScheme.tertiaryContainer, modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { if (counting || running != null) resetRun() else onBack() }) {
                    Text(stringResource(if (counting || running != null) R.string.lab_back_to_config else R.string.lab_close))
                }
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.lab_title), style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onTertiaryContainer)
                    Text(stringResource(R.string.lab_simulation_badge), style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onTertiaryContainer)
                }
            }
        }
        when {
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
                val applyAction: (String, String) -> Unit = { id, action ->
                    state?.let { state = DebugLabEngine.action(it, id, action, System.currentTimeMillis()) }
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
                        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF23335F), Color(0xFF070D1A))))) {
                            if (useVideo && videoPreview != null) videoPreview(Modifier.fillMaxSize())
                        }
                    },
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
                        CallScreen(snapshot, keypad, running.locked, { keypad = it }, bindings)
                    } else {
                        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(stringResource(running.latest.label()), style = MaterialTheme.typography.headlineMedium,
                                modifier = Modifier.testTag("debug_lab_outcome"))
                            Spacer(Modifier.height(8.dp))
                            Text(stringResource(R.string.lab_outcome_help), style = MaterialTheme.typography.bodyMedium)
                            Button(onClick = { resetRun() }, modifier = Modifier.padding(top = 16.dp)) {
                                Text(stringResource(R.string.lab_back_to_config))
                            }
                        }
                    }
                }
                Surface(Modifier.fillMaxWidth(), tonalElevation = 3.dp) {
                    Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(stringResource(R.string.lab_latest, stringResource(running.latest.label())),
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.testTag("debug_lab_latest").semantics { liveRegion = LiveRegionMode.Polite })
                        if (snapshot.calls.isNotEmpty()) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (snapshot.calls.any { it.state in setOf(Call.STATE_DIALING, Call.STATE_CONNECTING) }) {
                                    FilledTonalButton(onClick = { state?.let { state = DebugLabEngine.connect(it, System.currentTimeMillis()) } },
                                        modifier = Modifier.weight(1f)) { Text(stringResource(R.string.lab_connect)) }
                                }
                                if (snapshot.calls.size == 1 && snapshot.calls.single().state in setOf(Call.STATE_ACTIVE, Call.STATE_HOLDING)) {
                                    FilledTonalButton(onClick = { state?.let { state = DebugLabEngine.add(it, contact, true, System.currentTimeMillis()) } },
                                        modifier = Modifier.weight(1f)) { Text(stringResource(R.string.lab_second_incoming)) }
                                }
                                OutlinedButton(onClick = { state = running.copy(locked = !running.locked) },
                                    modifier = Modifier.weight(1f)) {
                                    Text(stringResource(if (running.locked) R.string.lab_unlock else R.string.lab_lock))
                                }
                            }
                        }
                    }
                }
            }
            else -> Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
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
                        Button(onClick = { start() }, enabled = !realCallInProgress && validDelay != null, modifier = Modifier.fillMaxWidth().testTag("debug_lab_start")) {
                            Text(stringResource(R.string.lab_start))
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
    if (call.number.isNullOrBlank() && call.name.isNullOrBlank()) return
    val second = call.id == "debug-secondary"
    // A fixture never requests a real contact thumbnail or caller-ID lookup.
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(64.dp)) {
        Box(contentAlignment = Alignment.Center) {
            Text(if (second) contact.secondaryName.take(2).uppercase() else contact.initials.ifBlank { "?" },
                style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
        }
    }
    if (!call.number.isNullOrBlank() && !call.name.isNullOrBlank()) Text(call.number)
    if (!second && !call.name.isNullOrBlank()) {
        if (contact.company.isNotBlank()) Text(contact.company)
        if (contact.label.isNotBlank()) Text(contact.label, style = MaterialTheme.typography.labelLarge)
        if (contact.country.isNotBlank()) Text(contact.country, style = MaterialTheme.typography.bodySmall)
    }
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
}
