// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import android.Manifest
import android.app.ActivityManager
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.media.AudioManager
import android.media.audiofx.NoiseSuppressor
import android.net.Uri
import android.nfc.NfcAdapter
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.telecom.TelecomManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.darkline.phone.R
import com.darkline.phone.debug.DebugLabCode
import com.darkline.phone.quickreply.QuickReplyEditor
import com.darkline.phone.telecom.CallAlertCapabilities
import com.darkline.phone.telecom.CallPrivacy
import com.darkline.phone.telecom.DialerTelecom
import com.darkline.phone.telecom.IncomingNoticeStatus
import com.darkline.phone.telecom.Session
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class CapabilityAction { PHONE_ROLE, SCREENING_ROLE, APP, NOTIFICATIONS, INCOMING, ACTIVE, FULL_SCREEN, BATTERY, NFC, SOUND, DND }
private data class CapabilityRow(
    val title: Int, val detail: Int, val state: CapabilityState, val action: CapabilityAction? = null,
    val amount: Int? = null, val extra: Int? = null, val limit: Int? = null,
)

private data class CapabilitiesSnapshot(val revision: Int, val refresh: Int, val rows: List<CapabilityRow>)

/** Passive, local Android capability checks only; do not activate sensors, initiate calls or resolve personal contacts. */
private fun collectCapabilities(context: Context): List<CapabilityRow> {
    val policy = SettingsCapabilityPolicy
    val pm = context.packageManager
    val roles = context.getSystemService(RoleManager::class.java)
    fun roleState(role: String): CapabilityState = runCatching {
        when {
            roles == null -> CapabilityState.UNCHECKED
            !roles.isRoleAvailable(role) -> CapabilityState.UNSUPPORTED
            roles.isRoleHeld(role) -> CapabilityState.READY
            else -> CapabilityState.ACTION
        }
    }.getOrDefault(CapabilityState.UNCHECKED)
    fun hasGrant(permission: String): Boolean? = runCatching {
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    }.getOrNull()
    fun feature(name: String): Boolean? = runCatching { pm.hasSystemFeature(name) }.getOrNull()
    val alerts = runCatching { CallAlertCapabilities.inspect(context) }.getOrNull()
    val incoming = alerts?.incomingImportance
    val active = alerts?.activeImportance
    fun channelDetail(importance: Int?, minimum: Int) = when {
        importance == null || importance < 0 -> R.string.sc_channel_missing
        importance == NotificationManager.IMPORTANCE_NONE -> R.string.sc_channel_blocked
        importance < minimum -> R.string.sc_channel_low
        else -> R.string.sc_channel_ok
    }
    val manager = runCatching { context.getSystemService(NotificationManager::class.java) }.getOrNull()
    val interruption = runCatching { manager?.currentInterruptionFilter }.getOrNull()
    val audio = runCatching { context.getSystemService(AudioManager::class.java) }.getOrNull()
    val ringerMode = runCatching { audio?.ringerMode }.getOrNull()
    fun streamVolume(stream: Int): Pair<Int, Int>? = runCatching {
        audio?.let { it.getStreamVolume(stream) to it.getStreamMaxVolume(stream) }
    }.getOrNull()
    val ringVolume = streamVolume(AudioManager.STREAM_RING)
    val mediaVolume = streamVolume(AudioManager.STREAM_MUSIC)
    val restricted = runCatching { context.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted }.getOrNull()
    val phoneGrant = hasGrant(Manifest.permission.READ_PHONE_STATE)
    val telecom = runCatching { context.getSystemService(TelecomManager::class.java) }.getOrNull()
    val accounts = if (phoneGrant == true && telecom != null)
        runCatching { DialerTelecom.accounts(context) }.getOrNull() else null
    val sensor = runCatching { context.getSystemService(SensorManager::class.java) }.getOrNull()
    fun sensorAvailable(type: Int): Boolean? = runCatching { sensor?.getDefaultSensor(type) != null }
        .getOrNull()?.takeIf { sensor != null }
    val pmPower = runCatching { context.getSystemService(PowerManager::class.java) }.getOrNull()
    val batteryExempt = runCatching { pmPower?.isIgnoringBatteryOptimizations(context.packageName) }.getOrNull()
    val saver = runCatching { pmPower?.isPowerSaveMode }.getOrNull()
    val nfcFeature = feature(PackageManager.FEATURE_NFC)
    val nfc = if (nfcFeature == true) runCatching { NfcAdapter.getDefaultAdapter(context) }.getOrNull() else null
    val nfcEnabled = runCatching { nfc?.isEnabled }.getOrNull()
    val tts = runCatching { pm.queryIntentServices(Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), 0).isNotEmpty() }.getOrNull()
    val ns = runCatching { NoiseSuppressor.isAvailable() }.getOrNull()
    val visibleProviders = runCatching {
        listOf(
            listOf("org.telegram.messenger", "org.telegram.messenger.web"),
            listOf("com.whatsapp", "com.whatsapp.w4b"),
            listOf("com.google.android.apps.tachyon", "com.google.android.apps.meetings"),
        ).count { variants ->
            variants.any { pkg ->
                try { pm.getApplicationInfo(pkg, 0).enabled }
                catch (_: PackageManager.NameNotFoundException) { false }
            }
        }
    }.getOrNull()

    val notificationsEnabled = alerts?.notificationsEnabled
    val incomingState = if (notificationsEnabled == false && incoming != null) CapabilityState.ACTION else
        policy.channel(incoming, NotificationManager.IMPORTANCE_HIGH)
    val activeState = if (notificationsEnabled == false && active != null) CapabilityState.ACTION else
        policy.channel(active, NotificationManager.IMPORTANCE_LOW)
    return listOf(
        CapabilityRow(R.string.sc_role_phone, R.string.sc_role_phone_detail, roleState(RoleManager.ROLE_DIALER), CapabilityAction.PHONE_ROLE),
        CapabilityRow(R.string.sc_role_screening, R.string.sc_role_screening_detail, roleState(RoleManager.ROLE_CALL_SCREENING), CapabilityAction.SCREENING_ROLE),
        CapabilityRow(R.string.sc_phone_perm, R.string.sc_phone_perm_detail, policy.gate(hasGrant(Manifest.permission.CALL_PHONE)), CapabilityAction.APP),
        CapabilityRow(R.string.sc_state_perm, R.string.sc_state_perm_detail, policy.gate(phoneGrant), CapabilityAction.APP),
        CapabilityRow(R.string.sc_history_perm, R.string.sc_history_perm_detail, policy.gate(hasGrant(Manifest.permission.READ_CALL_LOG)), CapabilityAction.APP),
        CapabilityRow(R.string.sc_contacts_perm, R.string.sc_contacts_perm_detail, policy.gate(hasGrant(Manifest.permission.READ_CONTACTS)), CapabilityAction.APP),
        CapabilityRow(R.string.sc_notifications, R.string.sc_notifications_detail, policy.gate(notificationsEnabled), CapabilityAction.NOTIFICATIONS),
        CapabilityRow(R.string.sc_incoming_channel, R.string.sc_incoming_detail, incomingState,
            if (incoming == null) CapabilityAction.NOTIFICATIONS else CapabilityAction.INCOMING,
            extra = channelDetail(incoming, NotificationManager.IMPORTANCE_HIGH)),
        CapabilityRow(R.string.sc_active_channel, R.string.sc_active_detail, activeState,
            if (active == null) CapabilityAction.NOTIFICATIONS else CapabilityAction.ACTIVE,
            extra = channelDetail(active, NotificationManager.IMPORTANCE_LOW)),
        CapabilityRow(R.string.sc_fullscreen,
            if (Build.VERSION.SDK_INT >= 34) R.string.sc_fullscreen_detail else R.string.sc_fullscreen_legacy,
            if (Build.VERSION.SDK_INT >= 34) policy.gate(alerts?.fullScreenAllowed) else CapabilityState.INFO,
            if (Build.VERSION.SDK_INT >= 34) CapabilityAction.FULL_SCREEN else null),
        CapabilityRow(R.string.sc_dnd, when(interruption) {
            NotificationManager.INTERRUPTION_FILTER_ALL -> R.string.sc_dnd_all
            NotificationManager.INTERRUPTION_FILTER_PRIORITY -> R.string.sc_dnd_priority
            NotificationManager.INTERRUPTION_FILTER_ALARMS -> R.string.sc_dnd_alarms
            NotificationManager.INTERRUPTION_FILTER_NONE -> R.string.sc_dnd_none
            else -> R.string.sc_dnd_unknown
        }, if (interruption == null || interruption == NotificationManager.INTERRUPTION_FILTER_UNKNOWN) CapabilityState.UNCHECKED else CapabilityState.INFO, CapabilityAction.DND, extra = R.string.sc121_dnd_note),
        CapabilityRow(R.string.sc_ringer, when(ringerMode) {
            AudioManager.RINGER_MODE_NORMAL -> R.string.sc_ringer_normal
            AudioManager.RINGER_MODE_VIBRATE -> R.string.sc_ringer_vibrate
            AudioManager.RINGER_MODE_SILENT -> R.string.sc_ringer_silent
            else -> R.string.sc_ringer_unknown
        }, if (ringerMode == null) CapabilityState.UNCHECKED else CapabilityState.INFO, CapabilityAction.SOUND),
        CapabilityRow(R.string.sc_ring_volume, if (ringVolume == null) R.string.sc_volume_unknown else R.string.sc_volume_report,
            if (ringVolume == null) CapabilityState.UNCHECKED else CapabilityState.INFO, CapabilityAction.SOUND,
            amount = ringVolume?.first, limit = ringVolume?.second),
        CapabilityRow(R.string.sc_media_volume, if (mediaVolume == null) R.string.sc_volume_unknown else R.string.sc_volume_report,
            if (mediaVolume == null) CapabilityState.UNCHECKED else CapabilityState.INFO, CapabilityAction.SOUND,
            amount = mediaVolume?.first, limit = mediaVolume?.second, extra = R.string.sc_media_note),
        CapabilityRow(R.string.sc_background, when(restricted) {
            true -> R.string.sc_background_restricted; false -> R.string.sc_background_normal; null -> R.string.sc_background_unknown
        }, if (restricted == true) CapabilityState.ACTION else if (restricted == false) CapabilityState.INFO else CapabilityState.UNCHECKED, CapabilityAction.APP),
        CapabilityRow(R.string.sc_battery, when(batteryExempt) {
            true -> R.string.sc_battery_unrestricted; false -> R.string.sc_battery_limited; null -> R.string.sc_battery_unknown
        }, if (batteryExempt == null) CapabilityState.UNCHECKED else CapabilityState.INFO, CapabilityAction.BATTERY),
        CapabilityRow(R.string.sc_saver, if (saver == true) R.string.sc_saver_on else if (saver == false) R.string.sc_saver_off else R.string.sc_battery_unknown,
            if (saver == null) CapabilityState.UNCHECKED else CapabilityState.INFO, CapabilityAction.BATTERY),
        CapabilityRow(R.string.sc_sim, if (accounts == null) R.string.sc_sim_unknown else R.string.sc_sim_count,
            if (accounts == null) CapabilityState.UNCHECKED else CapabilityState.INFO, amount = accounts?.size),
        CapabilityRow(R.string.sc_video, if (accounts?.any { it.supportsVideo } == true) R.string.sc_video_available else R.string.sc_video_unknown,
            if (accounts?.any { it.supportsVideo } == true) CapabilityState.INFO else CapabilityState.UNCHECKED),
        CapabilityRow(R.string.sc_nfc, when {
            nfcFeature == false -> R.string.sc_nfc_absent
            nfcEnabled == true -> R.string.sc_nfc_on
            nfcEnabled == false -> R.string.sc_nfc_off
            else -> R.string.sc_nfc_unknown
        }, if (nfcFeature == false) CapabilityState.UNSUPPORTED else policy.gate(nfcEnabled), if (nfcFeature == true) CapabilityAction.NFC else null),
        CapabilityRow(R.string.sc_nfc_hce, R.string.sc_nfc_hce_detail, policy.feature(feature(PackageManager.FEATURE_NFC_HOST_CARD_EMULATION))),
        CapabilityRow(R.string.sc_accel, R.string.sc_accel_detail, policy.feature(sensorAvailable(Sensor.TYPE_ACCELEROMETER))),
        CapabilityRow(R.string.sc_proximity, R.string.sc_proximity_detail, policy.feature(sensorAvailable(Sensor.TYPE_PROXIMITY))),
        CapabilityRow(R.string.sc_tts, R.string.sc_tts_detail, policy.feature(tts)),
        CapabilityRow(R.string.sc_camera, R.string.sc_camera_detail, policy.feature(feature(PackageManager.FEATURE_CAMERA_ANY))),
        CapabilityRow(R.string.sc_mic, R.string.sc_mic_detail, policy.feature(feature(PackageManager.FEATURE_MICROPHONE))),
        CapabilityRow(R.string.sc_ns, R.string.sc_ns_detail, policy.feature(ns)),
        CapabilityRow(R.string.sc_providers, if (visibleProviders == null) R.string.sc_provider_unknown else R.string.sc_providers_detail,
            if (visibleProviders == null) CapabilityState.UNCHECKED else CapabilityState.INFO, amount = visibleProviders),
        CapabilityRow(R.string.sc_sim_record, R.string.sc_sim_record_detail, CapabilityState.UNSUPPORTED),
    )
}

private enum class SettingsDestination {
    SOUND, APPEARANCE, VIDEO, SCREENING, SPEED, SIM, QUICK_REPLY, EXPORT, CARD, CONTACTS, NOISE, BACKUP, ARCHIVE, UPDATE, DIAGNOSTICS, LAB, LEGAL, ABOUT, SOURCE, LEGACY
}
private data class SettingsLink(val destination: SettingsDestination, val glyph: PhoneGlyph, val title: Int, val detail: Int?)
private data class SettingsCategory(val title: Int, val keys: Int, val summary: Int, val glyph: PhoneGlyph, val links: List<SettingsLink>)
private val settingsCategories = listOf(
    SettingsCategory(R.string.sc_calls_group, R.string.sc_calls_key, R.string.sc121_calls_summary, PhoneGlyph.Keypad, listOf(
        SettingsLink(SettingsDestination.SPEED, PhoneGlyph.Keypad, R.string.ui_speed_setup, R.string.ui_speed_details),
        SettingsLink(SettingsDestination.SIM, PhoneGlyph.Tune, R.string.sc_sim_preferences, R.string.sc_sim_preferences_detail),
        SettingsLink(SettingsDestination.LAB, PhoneGlyph.Tune, R.string.sc_lab_title, R.string.sc_lab_detail),
    )),
    SettingsCategory(R.string.sc121_privacy, R.string.sc121_privacy, R.string.sc121_privacy_summary, PhoneGlyph.Shield, emptyList()),
    SettingsCategory(R.string.sc_screening_group, R.string.sc_screening_key, R.string.sc121_screen_summary, PhoneGlyph.Shield, listOf(
        SettingsLink(SettingsDestination.SCREENING, PhoneGlyph.Shield, R.string.ui_screening, R.string.ui_screening_note),
    )),
    SettingsCategory(R.string.sc121_appearance, R.string.sc121_appearance, R.string.sc121_appearance_summary, PhoneGlyph.Tune, listOf(
        SettingsLink(SettingsDestination.APPEARANCE, PhoneGlyph.Tune, R.string.sc121_theme_title, R.string.sc121_appearance_summary),
    )),
    SettingsCategory(R.string.sc_contacts_group, R.string.sc_contacts_key, R.string.sc121_contacts_summary, PhoneGlyph.Person, listOf(
        SettingsLink(SettingsDestination.CONTACTS, PhoneGlyph.Person, R.string.sc_contacts_title, R.string.sc_contacts_detail),
        SettingsLink(SettingsDestination.CARD, PhoneGlyph.Person, R.string.business_card_title, null),
        SettingsLink(SettingsDestination.QUICK_REPLY, PhoneGlyph.Tune, R.string.quick_reply_title, R.string.quick_reply_settings_detail),
    )),
    SettingsCategory(R.string.sc_sound_group, R.string.sc_sound_key, R.string.sc121_sound_summary, PhoneGlyph.Tune, listOf(
        SettingsLink(SettingsDestination.SOUND, PhoneGlyph.Tune, R.string.sc_sound_title, R.string.sc_sound_detail),
        SettingsLink(SettingsDestination.VIDEO, PhoneGlyph.Tune, R.string.sc_video_title, R.string.sc_video_detail),
        SettingsLink(SettingsDestination.NOISE, PhoneGlyph.Tune, R.string.ui12_noise_preview, R.string.ui12_noise_preview_note),
        SettingsLink(SettingsDestination.ARCHIVE, PhoneGlyph.History, R.string.sc_archive_title, R.string.sc_archive_detail),
    )),
    SettingsCategory(R.string.sc121_updates, R.string.sc121_updates, R.string.sc121_updates_summary, PhoneGlyph.Tune, listOf(
        SettingsLink(SettingsDestination.UPDATE, PhoneGlyph.Tune, R.string.sc_updates_title, R.string.sc_updates_detail),
    )),
    SettingsCategory(R.string.sc_about_group, R.string.sc_about_key, R.string.sc121_about_summary, PhoneGlyph.Link, listOf(
        SettingsLink(SettingsDestination.DIAGNOSTICS, PhoneGlyph.Tune, R.string.ui11_diagnostics, null),
        SettingsLink(SettingsDestination.LEGAL, PhoneGlyph.Shield, R.string.legal_title, R.string.legal_settings_row_detail),
        SettingsLink(SettingsDestination.ABOUT, PhoneGlyph.Tune, R.string.about_title, null),
        SettingsLink(SettingsDestination.SOURCE, PhoneGlyph.Link, R.string.ui_app_source, null),
        SettingsLink(SettingsDestination.EXPORT, PhoneGlyph.History, R.string.ui_export_history, R.string.ui11_export_history_note),
        SettingsLink(SettingsDestination.BACKUP, PhoneGlyph.Copy, R.string.sc_backup_title, R.string.sc_backup_detail),
        SettingsLink(SettingsDestination.LEGACY, PhoneGlyph.Tune, R.string.sc_legacy_title, R.string.sc_legacy_detail),
    )),
)

/**
 * Settings hub used by PhoneHome. Search and list entries share the same typed destination table,
 * so a search cannot navigate to a different or nonfunctional settings screen.
 */
@Composable
internal fun SettingsCenter(
    activity: MainActivity,
    onPhone: (String) -> Unit,
    onScreening: () -> Unit,
    onSpeed: () -> Unit,
    onExportHistory: () -> Unit,
    onSource: () -> Unit,
    onLegal: () -> Unit,
    onBusinessCard: () -> Unit,
    onAbout: () -> Unit,
    onNoise: () -> Unit,
    onDiagnostics: (() -> Unit)? = null,
    onContacts: (() -> Unit)? = null,
    onLab: (() -> Unit)? = null,
    onSim: (() -> Unit)? = null,
) {
    var showQuickReplies by remember { mutableStateOf(false) }
    if (showQuickReplies) {
        QuickReplyEditor(activity) { showQuickReplies = false }
        return
    }
    val colors = MaterialTheme.colorScheme
    // This is a process-local observation, never a persistent call log or proof
    // of delivered sound/screen. No caller identity is accessed.
    val lastIncoming by Session.latestIncoming.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var selectedCategory by rememberSaveable { mutableStateOf<Int?>(null) }
    BackHandler(enabled = selectedCategory != null) { selectedCategory = null; query = "" }
    var openCaps by rememberSaveable { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var actionFailure by remember { mutableStateOf(false) }
    var confirmName by remember { mutableStateOf(false) }
    var confirmScreenshots by remember { mutableStateOf(false) }
    var enableLabCode by remember(activity) { mutableStateOf(DebugLabCode.enabled(activity.applicationContext)) }
    var showName by remember(activity, activity.changes) {
        mutableStateOf(CallPrivacy.showKnownContactOnLock(activity.applicationContext))
    }
    var allowScreenshots by remember(activity, activity.changes) {
        mutableStateOf(CallPrivacy.allowUnlockedCallScreenshots(activity.applicationContext))
    }
    val revision = activity.changes
    val state by produceState<CapabilitiesSnapshot?>(null, activity, revision, refresh) {
        val rows = withContext(Dispatchers.IO) { runCatching { collectCapabilities(activity.applicationContext) }.getOrDefault(emptyList()) }
        value = CapabilitiesSnapshot(revision, refresh, rows)
    }
    val rows = state?.takeIf { it.revision == revision && it.refresh == refresh }?.rows
    val roleRequest = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { refresh++ }
    fun open(cap: CapabilityAction) {
        actionFailure = !runCatching {
            when (cap) {
                CapabilityAction.PHONE_ROLE -> activity.requestDialerRole() == null
                CapabilityAction.SCREENING_ROLE -> {
                    val manager = activity.getSystemService(RoleManager::class.java)
                    if (manager?.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING) != true) false
                    else { roleRequest.launch(manager.createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING)); true }
                }
                CapabilityAction.APP -> activity.appSettings()
                CapabilityAction.NOTIFICATIONS -> activity.launch(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName))
                CapabilityAction.INCOMING, CapabilityAction.ACTIVE -> activity.launch(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName).putExtra(Settings.EXTRA_CHANNEL_ID,
                        if (cap == CapabilityAction.INCOMING) CallAlertCapabilities.INCOMING_CHANNEL else CallAlertCapabilities.ACTIVE_CHANNEL))
                CapabilityAction.FULL_SCREEN -> if (Build.VERSION.SDK_INT >= 34) activity.launch(
                    Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.fromParts("package", activity.packageName, null))
                ) else false
                CapabilityAction.BATTERY -> activity.launch(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                CapabilityAction.NFC -> activity.launch(Intent(Settings.ACTION_NFC_SETTINGS))
                CapabilityAction.SOUND -> activity.launch(Intent(Settings.ACTION_SOUND_SETTINGS))
                CapabilityAction.DND -> activity.launch(Intent("android.settings.ZEN_MODE_SETTINGS")) || activity.launch(Intent(Settings.ACTION_SOUND_SETTINGS))
            }
        }.getOrDefault(false)
    }
    fun available(destination: SettingsDestination): Boolean = when(destination) {
        SettingsDestination.DIAGNOSTICS -> onDiagnostics != null
        SettingsDestination.CONTACTS -> onContacts != null
        SettingsDestination.LAB -> onLab != null
        SettingsDestination.SIM -> onSim != null
        else -> true
    }
    fun navigate(destination: SettingsDestination) {
        when(destination) {
            SettingsDestination.SOUND, SettingsDestination.APPEARANCE -> onPhone("alerts")
            SettingsDestination.VIDEO -> onPhone("video")
            SettingsDestination.ARCHIVE -> onPhone("recordings")
            SettingsDestination.BACKUP -> onPhone("backup")
            SettingsDestination.UPDATE -> onPhone("updates")
            SettingsDestination.LEGACY -> onPhone("legacy")
            SettingsDestination.SCREENING -> onScreening()
            SettingsDestination.SPEED -> onSpeed()
            SettingsDestination.SIM -> onSim?.invoke()
            SettingsDestination.QUICK_REPLY -> showQuickReplies = true
            SettingsDestination.EXPORT -> onExportHistory()
            SettingsDestination.CARD -> onBusinessCard()
            SettingsDestination.CONTACTS -> onContacts?.invoke()
            SettingsDestination.NOISE -> onNoise()
            SettingsDestination.DIAGNOSTICS -> onDiagnostics?.invoke()
            SettingsDestination.LAB -> onLab?.invoke()
            SettingsDestination.LEGAL -> onLegal()
            SettingsDestination.ABOUT -> onAbout()
            SettingsDestination.SOURCE -> onSource()
        }
    }
    val policy = SettingsCapabilityPolicy
    val capSearch = stringResource(R.string.sc_capabilities) + " " + stringResource(R.string.sc_cap_detail) + " " + stringResource(R.string.sc_cap_key)
    // Capability facts are never used as search input beyond these static non-personal strings.
    val matchingCaps = rows.orEmpty().filter {
        policy.matches(query, stringResource(it.title) + " " + stringResource(
            if (it.amount == null) it.detail else when(it.title) {
                R.string.sc_sim -> R.string.sc_sim_unknown
                R.string.sc_providers -> R.string.sc_provider_unknown
                R.string.sc_ring_volume, R.string.sc_media_volume -> R.string.sc_volume_unknown
                else -> it.detail
            }))
    }
    val showCapCard = selectedCategory == null && (query.isBlank() || policy.matches(query, capSearch) || matchingCaps.isNotEmpty())
    val lockText = stringResource(R.string.sc_lock_name) + " " + stringResource(R.string.sc_lock_name_detail) + " " + stringResource(R.string.sc_calls_key)
    val showLock = policy.matches(query, lockText)
    val showScreenshots = policy.matches(query, stringResource(R.string.sc_call_screenshots) + " " + stringResource(R.string.sc_call_screenshots_detail) + " " + stringResource(R.string.sc_calls_key))
    val showLabCode = policy.matches(query, stringResource(R.string.sc_lab_code) + " " + stringResource(R.string.sc_lab_code_detail))
    val catalog = selectedCategory == null && query.isBlank()
    val visibleGroups = settingsCategories.filter { selectedCategory == null || it.title == selectedCategory }.mapNotNull { category ->
        val key = stringResource(category.title) + " " + stringResource(category.keys)
        val links = category.links.filter { link ->
            available(link.destination) && (policy.matches(query, key) ||
                policy.matches(query, stringResource(link.title) + " " + (link.detail?.let { stringResource(it) } ?: "")))
        }
        if (links.isEmpty() && !(category.title == R.string.sc121_privacy && (showLock || showScreenshots)) &&
            !(category.title == R.string.sc_calls_group && showLabCode && onLab != null)) null
        else category.copy(links = links)
    }
    LazyColumn(state = rememberLazyListState(), modifier = Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (selectedCategory != null) item("category_back") {
            TextButton(onClick = { selectedCategory = null; query = "" }) { Text(stringResource(R.string.quick_reply_back)) }
        }
        if (selectedCategory == null) item("search") {
            OutlinedTextField(value = query, onValueChange = { query = it.take(120) },
                modifier = Modifier.fillMaxWidth(), singleLine = true,
                label = { Text(stringResource(R.string.sc_search)) },
                trailingIcon = if (query.isNotBlank()) { { TextButton(onClick = { query = "" }) { Text(stringResource(R.string.sc_clear)) } } } else null)
        }
        if (actionFailure) item("action-error") {
            Text(stringResource(R.string.sc_action_failed), color = colors.error, style = MaterialTheme.typography.bodyMedium)
        }
        if (showCapCard) item("capabilities") {
            SettingsCenterCard {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.sc_capabilities), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    Text(stringResource(R.string.sc_cap_detail), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                    val expanded = openCaps || query.isNotBlank()
                    if (query.isBlank()) OutlinedButton(onClick = { openCaps = !openCaps }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(if (expanded) R.string.sc_cap_collapse else R.string.sc_cap_expand))
                    }
                    if (expanded) {
                        TextButton(onClick = { refresh++ }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.sc_cap_refresh)) }
                        when {
                            rows == null -> Text(stringResource(R.string.sc_cap_loading), color = colors.onSurfaceVariant)
                            rows.isEmpty() -> Text(stringResource(R.string.sc_cap_failure), color = colors.error)
                            else -> {
                                Text(stringResource(R.string.sc_checked_local), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                                Text(stringResource(R.string.sc_real_call_checklist), style = MaterialTheme.typography.bodyMedium)
                                HorizontalDivider(color = colors.outlineVariant.copy(alpha = .65f))
                                Text(stringResource(R.string.sc_incoming_observation), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
                                val observation = lastIncoming
                                if (observation == null) Text(stringResource(R.string.sc_incoming_observation_none), style = MaterialTheme.typography.bodySmall)
                                else {
                                    val elapsed = (SystemClock.elapsedRealtime() - observation.atElapsed).coerceAtLeast(0L) / 1000L
                                    Text(stringResource(R.string.sc_incoming_observation_age, elapsed),
                                        style = MaterialTheme.typography.bodyMedium)
                                    Text(stringResource(when (observation.silentRingingRequested) {
                                        true -> R.string.sc_observed_silent
                                        false -> R.string.sc_observed_not_silent
                                        null -> R.string.sc_observed_silent_unknown
                                    }), style = MaterialTheme.typography.bodySmall)
                                    Text(stringResource(when (observation.notification) {
                                        IncomingNoticeStatus.NotAttempted -> R.string.sc_observed_notice_not_attempted
                                        IncomingNoticeStatus.Submitted -> R.string.sc_observed_notice_submitted
                                        IncomingNoticeStatus.Blocked -> R.string.sc_observed_notice_blocked
                                        IncomingNoticeStatus.Failed -> R.string.sc_observed_notice_failed
                                    }), style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            }
        }
        if (showCapCard && (openCaps || query.isNotBlank())) {
            val displayed = if (query.isNotBlank() && matchingCaps.isNotEmpty()) matchingCaps else rows.orEmpty()
            displayed.forEach { cap ->
                item("cap-"+cap.title) { CapabilityItem(cap, ::open) }
            }
        }
        if (catalog) item("catalog") {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.sc121_sections), style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
                SettingsCenterCard {
                    settingsCategories.forEachIndexed { index, category ->
                        if (index > 0) HorizontalDivider(modifier = Modifier.padding(start = 62.dp), color = colors.outlineVariant.copy(alpha = .65f))
                        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable { selectedCategory = category.title }
                            .padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Surface(shape = RoundedCornerShape(18.dp), color = colors.primaryContainer.copy(alpha = .64f)) {
                                Box(Modifier.size(38.dp), contentAlignment = Alignment.Center) { Glyph(category.glyph, Modifier.size(23.dp), tint = colors.onPrimaryContainer) }
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(stringResource(category.title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                Text(stringResource(category.summary), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                            }
                            Glyph(PhoneGlyph.Chevron, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        if (!catalog) visibleGroups.forEach { category ->
            item("group-"+category.title) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(category.title), style = if (selectedCategory != null) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleMedium, color = colors.primary,
                        modifier = Modifier.padding(start = 7.dp), fontWeight = FontWeight.SemiBold)
                    SettingsCenterCard {
                        category.links.forEachIndexed { i, link ->
                            if (i > 0) HorizontalDivider(color = colors.outlineVariant.copy(alpha = .65f))
                            SettingsCenterRow(link) { navigate(link.destination) }
                        }
                        if (category.title == R.string.sc_tools_group && showLabCode && onLab != null) {
                            if (category.links.isNotEmpty()) HorizontalDivider(color = colors.outlineVariant.copy(alpha = .65f))
                            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                val label = stringResource(R.string.sc_lab_code)
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                                    Switch(checked = enableLabCode, onCheckedChange = { value ->
                                        runCatching { DebugLabCode.setEnabled(activity.applicationContext, value) }
                                        enableLabCode = DebugLabCode.enabled(activity.applicationContext)
                                        actionFailure = enableLabCode != value
                                    }, modifier = Modifier.semantics { contentDescription = label })
                                }
                                Text(stringResource(R.string.sc_lab_code_detail), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        if (category.title == R.string.sc121_privacy && showLock) {
                            if (category.links.isNotEmpty()) HorizontalDivider(color = colors.outlineVariant.copy(alpha = .65f))
                            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    val title = stringResource(R.string.sc_lock_name)
                                    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                                    Switch(checked = showName, onCheckedChange = {
                                        if (it) confirmName = true else {
                                            runCatching { CallPrivacy.setShowKnownContactOnLock(activity, false) }
                                            showName = CallPrivacy.showKnownContactOnLock(activity)
                                            actionFailure = showName
                                        }
                                    }, modifier = Modifier.semantics { contentDescription = title })
                                }
                                Text(stringResource(R.string.sc_lock_name_detail), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        if (category.title == R.string.sc121_privacy && showScreenshots) {
                            if (category.links.isNotEmpty() || showLock) HorizontalDivider(color = colors.outlineVariant.copy(alpha = .65f))
                            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    val title = stringResource(R.string.sc_call_screenshots)
                                    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                                    Switch(checked = allowScreenshots, onCheckedChange = { enabled ->
                                        if (enabled) confirmScreenshots = true else {
                                            runCatching { CallPrivacy.setAllowUnlockedCallScreenshots(activity, false) }
                                            allowScreenshots = CallPrivacy.allowUnlockedCallScreenshots(activity)
                                            actionFailure = allowScreenshots
                                        }
                                    }, modifier = Modifier.semantics { contentDescription = title })
                                }
                                Text(stringResource(R.string.sc_call_screenshots_detail), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
        if (selectedCategory == R.string.sc_calls_group || selectedCategory == R.string.sc121_privacy) {
            val wanted = if (selectedCategory == R.string.sc_calls_group) setOf(R.string.sc_role_phone, R.string.sc_fullscreen, R.string.sc_dnd, R.string.sc_proximity)
                else setOf(R.string.sc_notifications, R.string.sc_incoming_channel, R.string.sc_active_channel, R.string.sc_fullscreen, R.string.sc_dnd)
            item("category_cap_title") { Text(stringResource(R.string.sc121_device_checks), style = MaterialTheme.typography.titleMedium, color = colors.primary) }
            rows.orEmpty().filter { it.title in wanted }.forEach { cap -> item("selected-cap-"+cap.title) { CapabilityItem(cap, ::open) } }
        }
        if (!catalog && !showCapCard && visibleGroups.isEmpty()) item("empty") {
            Text(stringResource(R.string.sc_empty), color = colors.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(12.dp))
        }
    }
    if (confirmName) AlertDialog(onDismissRequest = { confirmName = false },
        title = { Text(stringResource(R.string.sc_lock_name)) },
        text = { Text(stringResource(R.string.sc_lock_confirm)) },
        confirmButton = { TextButton(onClick = {
            confirmName = false
            runCatching { CallPrivacy.setShowKnownContactOnLock(activity, true) }
            showName = CallPrivacy.showKnownContactOnLock(activity)
            actionFailure = !showName
        }) { Text(stringResource(R.string.sc_lock_enable)) } },
        dismissButton = { TextButton(onClick = { confirmName = false }) { Text(stringResource(R.string.sc_cancel)) } })
    if (confirmScreenshots) AlertDialog(onDismissRequest = { confirmScreenshots = false },
        title = { Text(stringResource(R.string.sc_call_screenshots)) },
        text = { Text(stringResource(R.string.sc_call_screenshots_confirm)) },
        confirmButton = { TextButton(onClick = {
            confirmScreenshots = false
            runCatching { CallPrivacy.setAllowUnlockedCallScreenshots(activity, true) }
            allowScreenshots = CallPrivacy.allowUnlockedCallScreenshots(activity)
            actionFailure = !allowScreenshots
        }) { Text(stringResource(R.string.sc_lock_enable)) } },
        dismissButton = { TextButton(onClick = { confirmScreenshots = false }) { Text(stringResource(R.string.sc_cancel)) } })
}

@Composable
private fun SettingsCenterCard(content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp),
        color = colors.surfaceContainer, contentColor = colors.onSurface,
        border = BorderStroke(1.dp, colors.outlineVariant)) {
        Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(colors.surfaceVariant.copy(alpha = .38f), colors.surfaceContainer.copy(alpha = 0f))))) { content() }
    }
}

@Composable
private fun SettingsCenterRow(link: SettingsLink, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().heightIn(min = 58.dp)
        .testTag("settings_destination_${link.destination.name.lowercase(java.util.Locale.ROOT)}")
        .clickable(onClick = onClick).padding(14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
            Glyph(link.glyph, Modifier.size(24.dp), tint = colors.primary)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(stringResource(link.title), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            link.detail?.let { Text(stringResource(it), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall) }
        }
        Glyph(PhoneGlyph.Chevron, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
    }
}

@Composable
private fun CapabilityItem(cap: CapabilityRow, onAction: (CapabilityAction) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val stateTitle = when(cap.state) {
        CapabilityState.READY -> R.string.sc_ready
        CapabilityState.ACTION -> R.string.sc_action
        CapabilityState.UNSUPPORTED -> R.string.sc_unsupported
        CapabilityState.UNCHECKED -> R.string.sc_unchecked
        CapabilityState.INFO -> R.string.sc_info
    }
    SettingsCenterCard {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(stringResource(cap.title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(stringResource(stateTitle), style = MaterialTheme.typography.labelLarge,
                color = if (cap.state == CapabilityState.ACTION) colors.error else if (cap.state == CapabilityState.READY) colors.primary else colors.onSurfaceVariant)
            Text(when {
                cap.amount == null -> stringResource(cap.detail)
                cap.limit != null -> stringResource(cap.detail, cap.amount, cap.limit)
                else -> stringResource(cap.detail, cap.amount)
            },
                style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            cap.extra?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant) }
            val action = cap.action
            if (action != null && cap.state != CapabilityState.READY && cap.state != CapabilityState.UNSUPPORTED) {
                OutlinedButton(onClick = { onAction(action) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(stringResource(if (action in setOf(CapabilityAction.PHONE_ROLE, CapabilityAction.SCREENING_ROLE))
                        R.string.sc_role_request else R.string.sc_system_settings))
                }
            }
        }
    }
}
