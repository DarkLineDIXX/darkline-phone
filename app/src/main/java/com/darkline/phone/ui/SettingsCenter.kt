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
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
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
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.darkline.phone.R
import com.darkline.phone.quickreply.QuickReplyEditor
import com.darkline.phone.telecom.CallAlertCapabilities
import com.darkline.phone.telecom.CallPrivacy
import com.darkline.phone.telecom.DialerTelecom
import com.darkline.phone.telecom.IncomingNoticeStatus
import com.darkline.phone.telecom.IncomingDisplayMode
import com.darkline.phone.telecom.IncomingDisplayPreferences
import com.darkline.phone.telecom.Session
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class CapabilityAction { PHONE_ROLE, SCREENING_ROLE, APP, NOTIFICATIONS, INCOMING, ACTIVE, FULL_SCREEN, BATTERY, NFC, SOUND, DND }
private data class CapabilityRow(
    val title: Int, val detail: Int, val state: CapabilityState, val action: CapabilityAction? = null,
    val amount: Int? = null, val extra: Int? = null, val limit: Int? = null,
)

private data class CapabilitiesSnapshot(val revision: Int, val refresh: Int, val rows: List<CapabilityRow>)
private data class SimModeSnapshot(val revision: Int, val simRevision: Int, val text: Int)

/**
 * Ordinary settings describe permissions and user-controllable behavior, not
 * technical logs or feature diagnostics. The full passive matrix is confined to
 * the laboratory subroute below.
 */
private val publicCapabilityIds = setOf(
    R.string.sc_role_phone, R.string.sc_role_screening, R.string.sc_phone_perm,
    R.string.sc_state_perm, R.string.sc_history_perm, R.string.sc_contacts_perm,
    R.string.sc_notifications, R.string.sc_incoming_channel, R.string.sc_active_channel,
    R.string.sc_fullscreen, R.string.sc_dnd, R.string.sc_proximity,
    R.string.sc_background, R.string.sc_battery,
)

private fun publicCapabilityTitle(row: CapabilityRow): Int = when (row.title) {
    R.string.sc_role_phone -> R.string.sc_public_phone_app
    R.string.sc_role_screening -> R.string.sc_public_screening
    R.string.sc_state_perm -> R.string.sc_public_phone_status
    R.string.sc_incoming_channel -> R.string.sc_public_incoming
    R.string.sc_active_channel -> R.string.sc_public_active
    R.string.sc_fullscreen -> R.string.sc_public_fullscreen
    R.string.sc_proximity -> R.string.sc_public_proximity
    else -> row.title
}

private fun publicCapabilityDetail(row: CapabilityRow): Int = when (row.title) {
    R.string.sc_role_phone -> R.string.sc_public_phone_app_detail
    R.string.sc_role_screening -> R.string.sc_public_screening_detail
    R.string.sc_phone_perm -> R.string.sc_public_call_detail
    R.string.sc_state_perm -> R.string.sc_public_phone_status_detail
    R.string.sc_history_perm -> R.string.sc_public_history_detail
    R.string.sc_contacts_perm -> R.string.sc_public_contacts_detail
    R.string.sc_notifications -> R.string.sc_public_notifications_detail
    R.string.sc_incoming_channel -> R.string.sc_public_incoming_detail
    R.string.sc_active_channel -> R.string.sc_public_active_detail
    R.string.sc_fullscreen -> if (row.detail == R.string.sc_incoming_mode_compact_capability) row.detail
        else if (row.action == null) R.string.sc_public_fullscreen_legacy else R.string.sc_public_fullscreen_detail
    R.string.sc_proximity -> R.string.sc_public_proximity_detail
    else -> row.detail
}

/** Passive, local Android capability checks only; do not activate sensors, initiate calls or resolve personal contacts. */
private fun collectCapabilities(context: Context, includeTechnical: Boolean = true): List<CapabilityRow> {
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
    fun feature(name: String): Boolean? = if (includeTechnical) runCatching { pm.hasSystemFeature(name) }.getOrNull() else null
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
    val audio = if (includeTechnical) runCatching { context.getSystemService(AudioManager::class.java) }.getOrNull() else null
    val ringerMode = runCatching { audio?.ringerMode }.getOrNull()
    fun streamVolume(stream: Int): Pair<Int, Int>? = runCatching {
        audio?.let { it.getStreamVolume(stream) to it.getStreamMaxVolume(stream) }
    }.getOrNull()
    val ringVolume = streamVolume(AudioManager.STREAM_RING)
    val mediaVolume = streamVolume(AudioManager.STREAM_MUSIC)
    val restricted = runCatching { context.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted }.getOrNull()
    val phoneGrant = hasGrant(Manifest.permission.READ_PHONE_STATE)
    val telecom = runCatching { context.getSystemService(TelecomManager::class.java) }.getOrNull()
    val accounts = if (includeTechnical && phoneGrant == true && telecom != null)
        runCatching { DialerTelecom.accounts(context) }.getOrNull() else null
    val sensor = runCatching { context.getSystemService(SensorManager::class.java) }.getOrNull()
    fun sensorAvailable(type: Int): Boolean? = runCatching { sensor?.getDefaultSensor(type) != null }
        .getOrNull()?.takeIf { sensor != null }
    val pmPower = runCatching { context.getSystemService(PowerManager::class.java) }.getOrNull()
    val batteryExempt = runCatching { pmPower?.isIgnoringBatteryOptimizations(context.packageName) }.getOrNull()
    val saver = if (includeTechnical) runCatching { pmPower?.isPowerSaveMode }.getOrNull() else null
    val nfcFeature = if (includeTechnical) feature(PackageManager.FEATURE_NFC) else null
    val nfc = if (nfcFeature == true) runCatching { NfcAdapter.getDefaultAdapter(context) }.getOrNull() else null
    val nfcEnabled = runCatching { nfc?.isEnabled }.getOrNull()
    val tts = if (includeTechnical) runCatching { pm.queryIntentServices(Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), 0).isNotEmpty() }.getOrNull() else null
    val ns = if (includeTechnical) runCatching { NoiseSuppressor.isAvailable() }.getOrNull() else null
    val visibleProviders = if (includeTechnical) runCatching {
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
    }.getOrNull() else null

    val notificationsEnabled = alerts?.notificationsEnabled
    val fullScreenOptional = !includeTechnical && IncomingDisplayPreferences.mode(context) == IncomingDisplayMode.COMPACT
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
            if (fullScreenOptional) R.string.sc_incoming_mode_compact_capability else
                if (Build.VERSION.SDK_INT >= 34) R.string.sc_fullscreen_detail else R.string.sc_fullscreen_legacy,
            if (!fullScreenOptional && Build.VERSION.SDK_INT >= 34) policy.gate(alerts?.fullScreenAllowed) else CapabilityState.INFO,
            if (!fullScreenOptional && Build.VERSION.SDK_INT >= 34) CapabilityAction.FULL_SCREEN else null),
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
        CapabilityRow(R.string.sc_accel, R.string.sc_accel_detail, policy.feature(if (includeTechnical) sensorAvailable(Sensor.TYPE_ACCELEROMETER) else null)),
        CapabilityRow(R.string.sc_proximity, R.string.sc_proximity_detail, policy.feature(sensorAvailable(Sensor.TYPE_PROXIMITY))),
        CapabilityRow(R.string.sc_tts, R.string.sc_tts_detail, policy.feature(tts)),
        CapabilityRow(R.string.sc_camera, R.string.sc_camera_detail, policy.feature(feature(PackageManager.FEATURE_CAMERA_ANY))),
        CapabilityRow(R.string.sc_mic, R.string.sc_mic_detail, policy.feature(feature(PackageManager.FEATURE_MICROPHONE))),
        CapabilityRow(R.string.sc_ns, R.string.sc_ns_detail, policy.feature(ns)),
        CapabilityRow(R.string.sc_providers, if (visibleProviders == null) R.string.sc_provider_unknown else R.string.sc_providers_detail,
            if (visibleProviders == null) CapabilityState.UNCHECKED else CapabilityState.INFO, amount = visibleProviders),
        CapabilityRow(R.string.sc_sim_record, R.string.sc_sim_record_detail, CapabilityState.UNSUPPORTED),
    ).filter { includeTechnical || it.title in publicCapabilityIds }
}

private enum class SettingsDestination {
    SOUND, APPEARANCE, VIDEO, SCREENING, SPEED, SIM, QUICK_REPLY, EXPORT, CARD, CONTACTS, BACKUP, ARCHIVE, UPDATE, DIAGNOSTICS, LEGAL, ABOUT, SOURCE, LEGACY
}
private data class SettingsLink(val destination: SettingsDestination, val glyph: SettingsMark, val title: Int, val detail: Int?)
private data class SettingsCategory(val title: Int, val keys: Int, val summary: Int, val glyph: SettingsMark, val links: List<SettingsLink>)
private val settingsCategories = listOf(
    SettingsCategory(R.string.sc_calls_group, R.string.sc_calls_key, R.string.sc121_calls_summary, SettingsMark.CALL, listOf(
        SettingsLink(SettingsDestination.SIM, SettingsMark.SIM, R.string.sc_sim_preferences, R.string.sc_sim_preferences_detail),
        SettingsLink(SettingsDestination.SPEED, SettingsMark.KEYPAD, R.string.ui_speed_setup, R.string.ui_speed_details),
    )),
    SettingsCategory(R.string.sc121_privacy, R.string.sc121_privacy, R.string.sc121_privacy_summary, SettingsMark.PRIVACY, emptyList()),
    SettingsCategory(R.string.sc_screening_group, R.string.sc_screening_key, R.string.sc121_screen_summary, SettingsMark.BLOCK, listOf(
        SettingsLink(SettingsDestination.SCREENING, SettingsMark.BLOCK, R.string.ui_screening, R.string.ui_screening_note),
    )),
    SettingsCategory(R.string.sc121_appearance, R.string.sc121_appearance, R.string.sc121_appearance_summary, SettingsMark.APPEARANCE, listOf(
        SettingsLink(SettingsDestination.APPEARANCE, SettingsMark.APPEARANCE, R.string.sc121_theme_title, R.string.sc121_appearance_summary),
    )),
    SettingsCategory(R.string.sc_contacts_group, R.string.sc_contacts_key, R.string.sc121_contacts_summary, SettingsMark.CONTACTS, listOf(
        SettingsLink(SettingsDestination.CONTACTS, SettingsMark.CONTACTS, R.string.sc_contacts_title, R.string.sc_contacts_detail),
        SettingsLink(SettingsDestination.CARD, SettingsMark.CARD, R.string.business_card_title, null),
        SettingsLink(SettingsDestination.QUICK_REPLY, SettingsMark.MESSAGE, R.string.quick_reply_title, R.string.quick_reply_settings_detail),
    )),
    SettingsCategory(R.string.sc_sound_group, R.string.sc_sound_key, R.string.sc_public_sound_summary, SettingsMark.SOUND, listOf(
        SettingsLink(SettingsDestination.SOUND, SettingsMark.SOUND, R.string.sc_prism_sound_title, R.string.sc_prism_sound_detail),
        SettingsLink(SettingsDestination.VIDEO, SettingsMark.VIDEO, R.string.sc_video_title, R.string.sc_video_detail),
        SettingsLink(SettingsDestination.ARCHIVE, SettingsMark.ARCHIVE, R.string.sc_archive_title, R.string.sc_archive_detail),
    )),
    SettingsCategory(R.string.sc121_updates, R.string.sc121_updates, R.string.sc121_updates_summary, SettingsMark.UPDATES, listOf(
        SettingsLink(SettingsDestination.UPDATE, SettingsMark.UPDATES, R.string.sc_updates_title, R.string.sc_updates_detail),
    )),
    SettingsCategory(R.string.sc_about_group, R.string.sc_about_key, R.string.sc121_about_summary, SettingsMark.ABOUT, listOf(
        SettingsLink(SettingsDestination.DIAGNOSTICS, SettingsMark.MESSAGE, R.string.sc_public_report, R.string.sc_public_report_detail),
        SettingsLink(SettingsDestination.LEGAL, SettingsMark.DOCUMENT, R.string.legal_title, R.string.legal_settings_row_detail),
        SettingsLink(SettingsDestination.ABOUT, SettingsMark.ABOUT, R.string.about_title, null),
        SettingsLink(SettingsDestination.SOURCE, SettingsMark.LINK, R.string.ui_app_source, null),
        SettingsLink(SettingsDestination.EXPORT, SettingsMark.EXPORT, R.string.ui_export_history, R.string.ui11_export_history_note),
        SettingsLink(SettingsDestination.BACKUP, SettingsMark.BACKUP, R.string.sc_backup_title, R.string.sc_backup_detail),
        SettingsLink(SettingsDestination.LEGACY, SettingsMark.LEGACY, R.string.sc_legacy_title, R.string.sc_legacy_detail),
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
    onDiagnostics: (() -> Unit)? = null,
    onContacts: (() -> Unit)? = null,
    onSim: (() -> Unit)? = null,
    onBack: () -> Unit = {},
    simRevision: Int = 0,
) {
    var showQuickReplies by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var selectedCategory by rememberSaveable { mutableStateOf<Int?>(null) }
    var openCaps by rememberSaveable { mutableStateOf(false) }
    val catalogState = rememberLazyListState()
    val sectionState = androidx.compose.runtime.key(selectedCategory) { rememberLazyListState() }
    if (showQuickReplies) {
        QuickReplyEditor(activity) { showQuickReplies = false }
        return
    }
    val colors = MaterialTheme.colorScheme
    fun back() {
        if (selectedCategory != null) { selectedCategory = null; query = "" }
        else if (query.isNotBlank()) query = ""
        else onBack()
    }
    BackHandler(enabled = selectedCategory != null || query.isNotBlank()) { back() }
    var refresh by remember { mutableIntStateOf(0) }
    var actionFailure by remember { mutableStateOf(false) }
    var confirmName by remember { mutableStateOf(false) }
    var confirmScreenshots by remember { mutableStateOf(false) }
    var showName by remember(activity, activity.changes) {
        mutableStateOf(CallPrivacy.showKnownContactOnLock(activity.applicationContext))
    }
    var allowScreenshots by remember(activity, activity.changes) {
        mutableStateOf(CallPrivacy.allowUnlockedCallScreenshots(activity.applicationContext))
    }
    var incomingMode by remember(activity, activity.changes) {
        mutableStateOf(IncomingDisplayPreferences.mode(activity.applicationContext))
    }
    val revision = activity.changes
    val simModeSnapshot by produceState<SimModeSnapshot?>(null, activity, revision, simRevision, selectedCategory) {
        if (selectedCategory != R.string.sc_calls_group || onSim == null) {
            value = null
            return@produceState
        }
        val label = withContext(Dispatchers.IO) {
            val app = activity.applicationContext
            runCatching {
                val store = SimPreferenceStore(app)
                if (!store.isReadable()) R.string.data12_sim_unreadable else {
                    val preference = store.global()
                    when (preference.mode) {
                        SimPreferenceMode.ASK -> R.string.data12_sim_ask
                        SimPreferenceMode.SYSTEM -> R.string.data12_sim_system
                        SimPreferenceMode.SPECIFIC -> {
                            val accounts = DialerTelecom.accounts(app)
                            if (resolveSimPreference(preference, accounts.map { it.handle }) is SimRouting.Specific)
                                R.string.sc_prism_sim_specific
                            else R.string.sc_prism_sim_unconfirmed
                        }
                    }
                }
            }.getOrDefault(R.string.data12_sim_unreadable)
        }
        value = SimModeSnapshot(revision, simRevision, label)
    }
    val simModeLabel = simModeSnapshot?.takeIf {
        it.revision == revision && it.simRevision == simRevision
    }?.text ?: R.string.sc_prism_sim_loading
    val state by produceState<CapabilitiesSnapshot?>(null, activity, revision, refresh) {
        val rows = withContext(Dispatchers.IO) { runCatching { collectCapabilities(activity.applicationContext, includeTechnical = false) }.getOrDefault(emptyList()) }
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
        SettingsDestination.SIM -> onSim != null
        else -> true
    }
    fun navigate(destination: SettingsDestination) {
        when(destination) {
            SettingsDestination.SOUND -> onPhone("sound")
            SettingsDestination.APPEARANCE -> onPhone("appearance")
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
            SettingsDestination.DIAGNOSTICS -> onDiagnostics?.invoke()
            SettingsDestination.LEGAL -> onLegal()
            SettingsDestination.ABOUT -> onAbout()
            SettingsDestination.SOURCE -> onSource()
        }
    }
    val policy = SettingsCapabilityPolicy
    val capSearch = stringResource(R.string.sc_prism_ready_title) + " " + stringResource(R.string.sc_public_readiness_detail) + " " + stringResource(R.string.sc_public_readiness_key)
    // Capability facts are never used as search input beyond these static non-personal strings.
    val matchingCaps = rows.orEmpty().filter { row ->
        policy.matches(query, stringResource(publicCapabilityTitle(row)) + " " + stringResource(publicCapabilityDetail(row)))
    }.map { row -> row to stringResource(publicCapabilityTitle(row)).equals(query.trim(), ignoreCase = true) }
        .sortedByDescending { it.second }.map { it.first }
    val specificCapabilitySearch = query.isNotBlank() && matchingCaps.isNotEmpty()
    val showCapCard = selectedCategory == null && (query.isBlank() || policy.matches(query, capSearch) || matchingCaps.isNotEmpty())
    val lockText = stringResource(R.string.sc_lock_name) + " " + stringResource(R.string.sc_lock_name_detail) + " " + stringResource(R.string.sc_calls_key)
    val showLock = policy.matches(query, lockText)
    val showScreenshots = policy.matches(query, stringResource(R.string.sc_call_screenshots) + " " + stringResource(R.string.sc_call_screenshots_detail) + " " + stringResource(R.string.sc_calls_key))
    val incomingModeText = stringResource(R.string.sc_incoming_mode) + " " +
        stringResource(R.string.sc_incoming_mode_full) + " " + stringResource(R.string.sc_incoming_mode_compact) + " " +
        stringResource(R.string.sc_incoming_mode_full_detail) + " " + stringResource(R.string.sc_incoming_mode_compact_detail)
    val showIncomingMode = policy.matches(query, incomingModeText + " " + stringResource(R.string.sc_calls_key))
    val catalog = selectedCategory == null && query.isBlank()
    val visibleGroups = settingsCategories.filter { selectedCategory == null || it.title == selectedCategory }.mapNotNull { category ->
        val key = stringResource(category.title) + " " + stringResource(category.keys)
        val links = category.links.filter { link ->
            available(link.destination) && (policy.matches(query, key) ||
                policy.matches(query, stringResource(link.title) + " " + (link.detail?.let { stringResource(it) } ?: "")))
        }
        if (links.isEmpty() && !(category.title == R.string.sc121_privacy && (showLock || showScreenshots)) &&
            !(category.title == R.string.sc_calls_group && showIncomingMode)) null
        else category.copy(links = links)
    }
    // Each level has one fixed header. PhoneHome consumes its own inset before this
    // body; standalone children use the same header's safeDrawing inset handling.
    val scope = rememberCoroutineScope()
    val coreIds = setOf(R.string.sc_role_phone, R.string.sc_phone_perm, R.string.sc_state_perm,
        R.string.sc_notifications, R.string.sc_incoming_channel, R.string.sc_active_channel,
        R.string.sc_fullscreen)
    val coreRows = rows.orEmpty().filter { it.title in coreIds }
    val attention = coreRows.count { it.state == CapabilityState.ACTION ||
        it.state == CapabilityState.UNCHECKED || it.state == CapabilityState.UNSUPPORTED }
    val readinessSummary = when {
        rows == null -> stringResource(R.string.sc_public_ready_loading)
        rows.isEmpty() -> stringResource(R.string.sc_public_ready_failure)
        attention > 0 -> stringResource(R.string.sc_public_ready_attention, attention)
        else -> stringResource(R.string.sc_public_ready_local)
    }

    @Composable
    fun RenderLink(link: SettingsLink) {
        SettingsCenterRow(link) { navigate(link.destination) }
    }
    @Composable
    fun RenderPrivacySwitches() {
        if (showLock) SettingsCenterToggle(stringResource(R.string.sc_lock_name), showName,
            stringResource(R.string.sc_lock_name_detail), "settings_lock_name") {
            if (it) confirmName = true else {
                runCatching { CallPrivacy.setShowKnownContactOnLock(activity, false) }
                showName = CallPrivacy.showKnownContactOnLock(activity)
                actionFailure = showName
            }
        }
        if (showScreenshots) {
            if (showLock) SettingsCenterRule()
            SettingsCenterToggle(stringResource(R.string.sc_call_screenshots), allowScreenshots,
                stringResource(R.string.sc_call_screenshots_detail), "settings_call_screenshots") {
                if (it) confirmScreenshots = true else {
                    runCatching { CallPrivacy.setAllowUnlockedCallScreenshots(activity, false) }
                    allowScreenshots = CallPrivacy.allowUnlockedCallScreenshots(activity)
                    actionFailure = allowScreenshots
                }
            }
        }
    }
    @Composable
    fun RenderIncomingDisplayMode() {
        if (!showIncomingMode) return
        Text(stringResource(R.string.sc_incoming_mode), Modifier.padding(start = 12.dp, top = 12.dp, end = 12.dp),
            style = settingsRowText(), fontWeight = FontWeight.SemiBold)
        SettingsCenterModeChoice(
            stringResource(R.string.sc_incoming_mode_full), stringResource(R.string.sc_incoming_mode_full_detail),
            incomingMode == IncomingDisplayMode.FULL_SCREEN, "settings_incoming_mode_full",
        ) {
            runCatching { IncomingDisplayPreferences.setMode(activity, IncomingDisplayMode.FULL_SCREEN) }
            incomingMode = IncomingDisplayPreferences.mode(activity)
            actionFailure = incomingMode != IncomingDisplayMode.FULL_SCREEN
            refresh++
        }
        SettingsCenterRule()
        SettingsCenterModeChoice(
            stringResource(R.string.sc_incoming_mode_compact), stringResource(R.string.sc_incoming_mode_compact_detail),
            incomingMode == IncomingDisplayMode.COMPACT, "settings_incoming_mode_compact",
        ) {
            runCatching { IncomingDisplayPreferences.setMode(activity, IncomingDisplayMode.COMPACT) }
            incomingMode = IncomingDisplayPreferences.mode(activity)
            actionFailure = incomingMode != IncomingDisplayMode.COMPACT
            refresh++
        }
    }
    @Composable
    fun RenderChecks(ids: Set<Int>) {
        val selectedRows = rows.orEmpty().filter { it.title in ids }
        when {
            rows == null -> Text(stringResource(R.string.sc_public_ready_loading),
                Modifier.padding(14.dp), color = colors.onSurfaceVariant)
            rows.isEmpty() -> Text(stringResource(R.string.sc_public_ready_failure),
                Modifier.padding(14.dp), color = colors.error)
            else -> selectedRows.forEachIndexed { index, cap ->
                if (index > 0) SettingsCenterRule()
                CapabilityRowContent(cap, ::open, compact = true, publicMode = true)
            }
        }
    }

    Column(Modifier.fillMaxSize().navigationBarsPadding()) {
        PrismSettingsHeader(
            selectedCategory?.let { stringResource(it) } ?: stringResource(R.string.ui_settings),
            onBack = ::back,
        )
        LazyColumn(state = if (selectedCategory == null) catalogState else sectionState,
            modifier = Modifier.weight(1f).fillMaxWidth().testTag("settings_list"),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (selectedCategory == null) item("search") {
                OutlinedTextField(value = query, onValueChange = {
                    query = it.take(120)
                    scope.launch { catalogState.scrollToItem(0) }
                }, modifier = Modifier.fillMaxWidth().testTag("settings_search"), singleLine = true,
                    shape = RoundedCornerShape(24.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = colors.surfaceContainerLow,
                        unfocusedContainerColor = colors.surfaceContainerLow,
                        focusedBorderColor = colors.primary,
                        unfocusedBorderColor = colors.outlineVariant),
                    label = { Text(stringResource(R.string.sc_search)) },
                    leadingIcon = { Glyph(PhoneGlyph.Search, Modifier.size(22.dp), tint = colors.onSurfaceVariant) },
                    trailingIcon = if (query.isNotBlank()) {
                        {
                            val label = stringResource(R.string.sc_clear)
                            IconButton(onClick = { query = "" }, modifier = Modifier.semantics { contentDescription = label }) {
                                Glyph(PhoneGlyph.Close, Modifier.size(20.dp))
                            }
                        }
                    } else null)
            }
            if (actionFailure) item("action-error") {
                Text(stringResource(R.string.sc_action_failed), color = colors.error, style = MaterialTheme.typography.bodyMedium)
            }
            if (showCapCard) item("capabilities") {
                val expanded = !specificCapabilitySearch && (openCaps || query.isNotBlank())
                SettingsCenterCard(highlighted = true) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        SettingsCenterGlyph(if (attention > 0) SettingsMark.ALERT else if (rows.isNullOrEmpty()) SettingsMark.PRIVACY else SettingsMark.READY)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(stringResource(R.string.sc_prism_ready_title),
                                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text(readinessSummary, color = colors.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall)
                        }
                        if (query.isBlank()) TextButton(
                            onClick = { openCaps = !openCaps },
                            modifier = Modifier.heightIn(min = 48.dp).testTag("settings_readiness_expand"),
                        ) {
                            Text(stringResource(if (expanded) R.string.sc_prism_hide else R.string.sc_prism_check))
                        }
                    }
                    if (specificCapabilitySearch) Text(stringResource(R.string.sc_public_readiness_checked),
                        Modifier.padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                        color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    if (expanded) {
                        SettingsCenterRule()
                        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(stringResource(R.string.sc_public_readiness_detail), color = colors.onSurfaceVariant,
                                style = MaterialTheme.typography.bodyMedium)
                            TextButton(onClick = { refresh++ }, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text(stringResource(R.string.sc_public_ready_refresh))
                            }
                        }
                    }
                }
            }
            if (showCapCard && (openCaps || query.isNotBlank())) {
                val displayed = if (query.isNotBlank() && matchingCaps.isNotEmpty()) matchingCaps else rows.orEmpty()
                displayed.forEach { cap ->
                    item("cap-"+cap.title) { SettingsCenterCard { CapabilityRowContent(cap, ::open, publicMode = true) } }
                }
            }
            if (catalog) item("catalog") {
                SettingsSection(stringResource(R.string.sc121_sections)) {
                    settingsCategories.forEachIndexed { index, category ->
                        if (index > 0) SettingsCenterRule()
                        val only = category.links.filter { available(it.destination) }.singleOrNull()
                        val direct = only != null && category.title in setOf(
                            R.string.sc_screening_group, R.string.sc121_appearance, R.string.sc121_updates)
                        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
                            .testTag("settings_category_" + settingsCategoryKey(category.title))
                            .clickable {
                                if (direct && only != null) navigate(only.destination)
                                else selectedCategory = category.title
                            }.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            SettingsCenterGlyph(category.glyph)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(stringResource(category.title), style = settingsRowText(), fontWeight = FontWeight.SemiBold)
                                Text(stringResource(category.summary), color = colors.onSurfaceVariant,
                                    style = settingsHelpText())
                            }
                            Glyph(PhoneGlyph.Chevron, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
                        }
                    }
                }
            }
            if (selectedCategory == R.string.sc_calls_group) {
                val links = settingsCategories.first { it.title == R.string.sc_calls_group }.links.filter { available(it.destination) }
                links.firstOrNull { it.destination == SettingsDestination.SIM }?.let { link ->
                    item("calls-sim") {
                        SettingsSection(stringResource(R.string.sc_prism_sim_group)) {
                            RenderLink(link.copy(title = R.string.sc_prism_sim_default, detail = simModeLabel))
                            SettingsCenterRule()
                            var simHelp by rememberSaveable { mutableStateOf(false) }
                            val simHelpState = stringResource(if (simHelp) R.string.sc_prism_hide_details else R.string.sc_prism_show_details)
                            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { simHelp = !simHelp }
                                .semantics { stateDescription = simHelpState }
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                SettingsCenterGlyph(SettingsMark.CARD)
                                Column(Modifier.weight(1f)) {
                                    Text(stringResource(R.string.sc_prism_sim_priority_title), style = settingsRowText())
                                    Text(stringResource(if (simHelp) R.string.sc_prism_hide_details else R.string.sc_prism_show_details),
                                        style = settingsHelpText(), color = colors.onSurfaceVariant)
                                }
                                Glyph(PhoneGlyph.Chevron, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
                            }
                            if (simHelp) Text(stringResource(R.string.sc_prism_contact_priority),
                                Modifier.padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                                style = settingsHelpText(), color = colors.onSurfaceVariant)
                        }
                    }
                }
                item("calls-incoming") {
                    SettingsSection(stringResource(R.string.sc_prism_incoming_group)) {
                        RenderIncomingDisplayMode()
                        if (showIncomingMode) SettingsCenterRule()
                        RenderChecks(setOf(R.string.sc_role_phone, R.string.sc_fullscreen, R.string.sc_dnd))
                    }
                }
                item("calls-active") {
                    SettingsSection(stringResource(R.string.sc_prism_active_group)) {
                        RenderChecks(setOf(R.string.sc_proximity))
                        SettingsCenterRule()
                        RenderLink(SettingsLink(SettingsDestination.APPEARANCE, SettingsMark.APPEARANCE,
                            R.string.sc121_theme_title, R.string.sc121_appearance_summary))
                    }
                }
                links.firstOrNull { it.destination == SettingsDestination.SPEED }?.let { link ->
                    item("calls-speed") { SettingsCenterCard { RenderLink(link.copy(detail = R.string.sc_prism_speed_brief)) } }
                }
            } else if (selectedCategory == R.string.sc121_privacy) {
                item("privacy-options") {
                    SettingsSection(stringResource(R.string.sc_prism_privacy_group)) { RenderPrivacySwitches() }
                }
                item("privacy-checks") {
                    SettingsSection(stringResource(R.string.sc_public_permission_group)) {
                        RenderChecks(setOf(R.string.sc_notifications, R.string.sc_incoming_channel,
                            R.string.sc_active_channel, R.string.sc_fullscreen, R.string.sc_dnd))
                    }
                }
            } else if (!catalog) {
                visibleGroups.forEach { category ->
                    item("group-"+category.title) {
                        // Catalog is the only level whose title is "Settings"; a selected
                        // category already owns its title in PrismSettingsHeader.
                        val group: @Composable () -> Unit = {
                            category.links.forEachIndexed { index, link ->
                                if (index > 0) SettingsCenterRule()
                                RenderLink(link)
                            }
                            if (category.title == R.string.sc121_privacy) RenderPrivacySwitches()
                            if (category.title == R.string.sc_calls_group && showIncomingMode) {
                                if (category.links.isNotEmpty()) SettingsCenterRule()
                                RenderIncomingDisplayMode()
                            }
                        }
                        if (selectedCategory == null) SettingsSection(stringResource(category.title), group)
                        else SettingsCenterCard(content = group)
                    }
                }
            }
            if (!catalog && !showCapCard && visibleGroups.isEmpty() && selectedCategory == null) item("empty") {
                Text(stringResource(R.string.sc_empty), color = colors.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(12.dp))
            }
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

/** Shared settings header: one accessible back target and one title. Safe insets are
 * consumed here only when an enclosing Scaffold has not already consumed them. */
/**
 * The full device facts and current-process incoming observations are reachable
 * only from DebugLabScreen. Nothing here initiates a call, records audio, runs
 * external providers or transmits a report; Android setting actions are explicit.
 */
@Composable
internal fun DebugDeviceCapabilities(activity: ComponentActivity?, onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext
    val colors = MaterialTheme.colorScheme
    var refresh by remember { mutableIntStateOf(0) }
    var actionFailure by remember { mutableStateOf(false) }
    val roleRequest = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { refresh++ }
    DisposableEffect(activity) {
        val lifecycle = activity?.lifecycle
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) refresh++ }
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer) }
    }
    val revision = (activity as? MainActivity)?.changes ?: 0
    val rows by produceState<List<CapabilityRow>?>(null, app, revision, refresh) {
        value = null
        value = withContext(Dispatchers.IO) { runCatching { collectCapabilities(app, includeTechnical = true) }.getOrDefault(emptyList()) }
    }
    val lastIncoming by Session.latestIncoming.collectAsState()
    fun start(intent: Intent): Boolean = runCatching {
        if (activity != null) activity.startActivity(intent)
        else app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrDefault(false)
    fun chooseRole(role: String): Boolean {
        if (role == RoleManager.ROLE_DIALER && activity is MainActivity) return activity.requestDialerRole() == null
        val manager = app.getSystemService(RoleManager::class.java)
        if (manager?.isRoleAvailable(role) != true) return false
        if (manager.isRoleHeld(role)) return true
        return runCatching { roleRequest.launch(manager.createRequestRoleIntent(role)); true }.getOrDefault(false)
    }
    fun open(cap: CapabilityAction) {
        actionFailure = !runCatching {
            when (cap) {
                CapabilityAction.PHONE_ROLE -> chooseRole(RoleManager.ROLE_DIALER)
                CapabilityAction.SCREENING_ROLE -> chooseRole(RoleManager.ROLE_CALL_SCREENING)
                CapabilityAction.APP -> start(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", app.packageName, null)))
                CapabilityAction.NOTIFICATIONS -> start(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, app.packageName))
                CapabilityAction.INCOMING, CapabilityAction.ACTIVE -> start(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, app.packageName).putExtra(Settings.EXTRA_CHANNEL_ID,
                        if (cap == CapabilityAction.INCOMING) CallAlertCapabilities.INCOMING_CHANNEL else CallAlertCapabilities.ACTIVE_CHANNEL))
                CapabilityAction.FULL_SCREEN -> Build.VERSION.SDK_INT >= 34 && start(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.fromParts("package", app.packageName, null)))
                CapabilityAction.BATTERY -> start(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                CapabilityAction.NFC -> start(Intent(Settings.ACTION_NFC_SETTINGS))
                CapabilityAction.SOUND -> start(Intent(Settings.ACTION_SOUND_SETTINGS))
                CapabilityAction.DND -> start(Intent("android.settings.ZEN_MODE_SETTINGS")) || start(Intent(Settings.ACTION_SOUND_SETTINGS))
            }
        }.getOrDefault(false)
    }
    BackHandler(onBack = onBack)
    Column(Modifier.fillMaxSize().navigationBarsPadding().testTag("debug_device_capabilities")) {
        PrismSettingsHeader(stringResource(R.string.sc_capabilities), onBack = onBack)
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item("debug-readiness") {
                SettingsCenterCard(highlighted = true) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.sc_cap_detail), style = MaterialTheme.typography.bodyMedium)
                        TextButton(onClick = { refresh++ }, modifier = Modifier.heightIn(min = 48.dp).testTag("debug_device_refresh")) {
                            Text(stringResource(R.string.sc_cap_refresh))
                        }
                        if (actionFailure) Text(stringResource(R.string.sc_action_failed), color = colors.error)
                        when {
                            rows == null -> Text(stringResource(R.string.sc_cap_loading), color = colors.onSurfaceVariant)
                            rows.isNullOrEmpty() -> Text(stringResource(R.string.sc_cap_failure), color = colors.error)
                            else -> Text(stringResource(R.string.sc_checked_local), color = colors.onSurfaceVariant)
                        }
                        Text(stringResource(R.string.sc_real_call_checklist), style = MaterialTheme.typography.bodyMedium)
                        SettingsCenterRule()
                        Text(stringResource(R.string.sc_incoming_observation), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
                        val observation = lastIncoming
                        if (observation == null) Text(stringResource(R.string.sc_incoming_observation_none), style = MaterialTheme.typography.bodySmall)
                        else {
                            val elapsed = (SystemClock.elapsedRealtime() - observation.atElapsed).coerceAtLeast(0L) / 1000L
                            Text(stringResource(R.string.sc_incoming_observation_age, elapsed), style = MaterialTheme.typography.bodyMedium)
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
            rows.orEmpty().forEach { cap ->
                item("debug-cap-" + cap.title) { SettingsCenterCard { CapabilityRowContent(cap, ::open) } }
            }
        }
    }
}

@Composable
internal fun PrismSettingsHeader(title: String, onBack: () -> Unit, enabled: Boolean = true) {
    val colors = MaterialTheme.colorScheme
    val backLabel = stringResource(R.string.ui_back)
    Surface(color = colors.surface, contentColor = colors.onSurface, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .heightIn(min = 56.dp).padding(horizontal = 12.dp, vertical = 4.dp)
            .testTag("settings_header"), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            IconButton(onClick = onBack, enabled = enabled,
                modifier = Modifier.size(48.dp).testTag("settings_back").semantics { contentDescription = backLabel }) {
                Surface(shape = RoundedCornerShape(24.dp), color = colors.surfaceContainerHigh,
                    border = BorderStroke(1.dp, colors.outlineVariant)) {
                    Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                        Glyph(PhoneGlyph.Back, Modifier.size(22.dp),
                            tint = colors.onSurface.copy(alpha = if (enabled) 1f else .38f))
                    }
                }
            }
            Text(title, Modifier.weight(1f).testTag("settings_title"),
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-.25).sp))
        }
    }
}

private fun settingsCategoryKey(title: Int): String = when (title) {
    R.string.sc_calls_group -> "calls"
    R.string.sc121_privacy -> "privacy"
    R.string.sc_screening_group -> "screening"
    R.string.sc121_appearance -> "appearance"
    R.string.sc_contacts_group -> "contacts"
    R.string.sc_sound_group -> "sound"
    R.string.sc121_updates -> "updates"
    R.string.sc_about_group -> "about"
    else -> "other"
}

@Composable
private fun settingsRowText() = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp, lineHeight = 20.sp)

@Composable
private fun settingsHelpText() = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 17.sp)

@Composable
private fun SettingsCenterRule() {
    HorizontalDivider(modifier = Modifier.padding(horizontal = 12.dp), thickness = .5.dp,
        color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun SettingsSection(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.SemiBold)
        SettingsCenterCard(content = content)
    }
}

@Composable
private fun SettingsCenterCard(highlighted: Boolean = false, content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp),
        color = colors.surfaceContainer, contentColor = colors.onSurface,
        border = BorderStroke(1.dp, colors.outlineVariant)) {
        Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(
            0f to colors.onSurface.copy(alpha = if (highlighted) .14f else .07f),
            .18f to colors.onSurface.copy(alpha = .018f),
            1f to colors.surfaceContainer.copy(alpha = 0f)
        ))) { content() }
    }
}

@Composable
private fun SettingsCenterRow(link: SettingsLink, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
        .testTag("settings_destination_${link.destination.name.lowercase(java.util.Locale.ROOT)}")
        .clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        SettingsCenterGlyph(link.glyph)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(link.title), style = settingsRowText(), fontWeight = FontWeight.Medium)
            link.detail?.let { Text(stringResource(it), color = colors.onSurfaceVariant, style = settingsHelpText()) }
        }
        Glyph(PhoneGlyph.Chevron, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
    }
}

/** An explicit two-choice preference, not a direct grant of system alert privileges. */
@Composable
private fun SettingsCenterModeChoice(title: String, detail: String, chosen: Boolean,
                                     tag: String, onChoose: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag(tag)
        .selectable(selected = chosen, onClick = onChoose, role = Role.RadioButton)
        .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = settingsRowText(), fontWeight = FontWeight.Medium)
            Text(detail, style = settingsHelpText(), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        RadioButton(selected = chosen, onClick = null)
    }
}

/**
 * The control is kept separate from the explanation target: opening the help
 * neither changes a setting nor moves to a system permission prompt.
 */
@Composable
private fun SettingsCenterToggle(title: String, checked: Boolean, detail: String,
                                 tag: String, onChange: (Boolean) -> Unit) {
    var expanded by rememberSaveable(tag) { mutableStateOf(false) }
    val state = stringResource(if (expanded) R.string.sc_prism_hide_details else R.string.sc_prism_show_details)
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f).heightIn(min = 48.dp)
                .clickable { expanded = !expanded }.semantics { stateDescription = state },
                verticalArrangement = Arrangement.Center) {
                Text(title, style = settingsRowText(), fontWeight = FontWeight.Medium)
                Text(state, style = settingsHelpText(), color = MaterialTheme.colorScheme.primary)
            }
            Switch(checked = checked, onCheckedChange = onChange,
                modifier = Modifier.testTag(tag).semantics { contentDescription = title })
        }
        if (expanded) Text(detail, Modifier.padding(bottom = 12.dp), style = settingsHelpText(),
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Compact device facts; the action remains visible and the longer explanation
 * is available on its own target, regardless of the action's current availability. */
@Composable
private fun CapabilityRowContent(cap: CapabilityRow, onAction: (CapabilityAction) -> Unit, compact: Boolean = false, publicMode: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val stateTitle = stringResource(when (cap.state) {
        CapabilityState.READY -> if (publicMode && cap.title == R.string.sc_proximity) R.string.sc_public_available else R.string.sc_ready
        CapabilityState.ACTION -> R.string.sc_action
        CapabilityState.UNSUPPORTED -> R.string.sc_unsupported
        CapabilityState.UNCHECKED -> R.string.sc_unchecked
        CapabilityState.INFO -> R.string.sc_info
    })
    var expanded by rememberSaveable(cap.title) { mutableStateOf(false) }
    val expandedLabel = stringResource(if (expanded) R.string.sc_prism_hide_details else R.string.sc_prism_show_details)
    val extra = if (publicMode) null else cap.extra
    val hasExplanation = cap.state != CapabilityState.INFO || extra != null || (compact && cap.title == R.string.sc_dnd)
    val detail = when {
        publicMode -> stringResource(publicCapabilityDetail(cap))
        cap.amount == null -> stringResource(cap.detail)
        cap.limit != null -> stringResource(cap.detail, cap.amount, cap.limit)
        else -> stringResource(cap.detail, cap.amount)
    }
    val compactTitle = if (publicMode) publicCapabilityTitle(cap) else if (compact) when (cap.title) {
        R.string.sc_role_phone -> R.string.sc_prism_phone_role_brief
        R.string.sc_fullscreen -> R.string.sc_prism_fullscreen_brief
        else -> cap.title
    } else cap.title
    val displayDetail = if (compact && cap.title == R.string.sc_dnd) stringResource(when (cap.detail) {
        R.string.sc_dnd_all -> R.string.sc_prism_dnd_all
        R.string.sc_dnd_priority -> R.string.sc_prism_dnd_priority
        R.string.sc_dnd_alarms -> R.string.sc_prism_dnd_alarms
        R.string.sc_dnd_none -> R.string.sc_prism_dnd_none
        else -> R.string.sc_prism_dnd_unknown
    }) else detail
    val glyph = when (cap.title) {
        R.string.sc_proximity, R.string.sc_accel -> SettingsMark.PROXIMITY
        R.string.sc_sim, R.string.sc_state_perm -> SettingsMark.SIM
        R.string.sc_video, R.string.sc_camera -> SettingsMark.VIDEO
        R.string.sc_tts, R.string.sc_mic -> SettingsMark.MIC
        R.string.sc_ns -> SettingsMark.WAVE
        R.string.sc_nfc, R.string.sc_nfc_hce -> SettingsMark.NFC
        R.string.sc_sim_record, R.string.sc_history_perm -> SettingsMark.ARCHIVE
        R.string.sc_contacts_perm -> SettingsMark.CONTACTS
        R.string.sc_providers -> SettingsMark.LINK
        else -> when (cap.action) {
            CapabilityAction.PHONE_ROLE -> SettingsMark.CALL
            CapabilityAction.SCREENING_ROLE -> SettingsMark.BLOCK
            CapabilityAction.FULL_SCREEN -> SettingsMark.FULLSCREEN
            CapabilityAction.DND -> SettingsMark.DND
            CapabilityAction.SOUND -> SettingsMark.SOUND
            CapabilityAction.NOTIFICATIONS, CapabilityAction.INCOMING, CapabilityAction.ACTIVE -> SettingsMark.NOTIFY
            CapabilityAction.BATTERY -> SettingsMark.BATTERY
            else -> SettingsMark.PRIVACY
        }
    }
    val action = cap.action
    val mayOpen = action != null && cap.state != CapabilityState.READY && cap.state != CapabilityState.UNSUPPORTED
    val c = when (cap.state) {
        CapabilityState.ACTION -> colors.error
        CapabilityState.READY -> colors.primary
        else -> colors.onSurfaceVariant
    }
    val statusMark = when (cap.state) {
        CapabilityState.READY -> SettingsMark.CHECK
        CapabilityState.ACTION -> SettingsMark.ALERT
        CapabilityState.UNSUPPORTED -> SettingsMark.MINUS
        CapabilityState.UNCHECKED -> SettingsMark.UNKNOWN
        CapabilityState.INFO -> null
    }
    @Composable
    fun MainRow(modifier: Modifier = Modifier) {
        Row(modifier.testTag("settings_cap_result_" + cap.title).heightIn(min = 48.dp).then(
            if (hasExplanation) Modifier.clickable { expanded = !expanded }.semantics { stateDescription = expandedLabel }
            else Modifier
        ).padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SettingsCenterGlyph(glyph)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(compactTitle), style = settingsRowText(), fontWeight = FontWeight.Medium)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    statusMark?.let { SettingsMarkArt(it, c, Modifier.size(13.dp)) }
                    Text(if (cap.state == CapabilityState.INFO) displayDetail else stateTitle, style = settingsHelpText(), color = c)
                }
            }
            if (hasExplanation) Glyph(PhoneGlyph.Chevron, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
        }
    }
    @Composable
    fun OpenButton() {
        if (mayOpen && action != null) TextButton(onClick = { onAction(action) },
            modifier = Modifier.heightIn(min = 48.dp).testTag("settings_cap_action_" + cap.title)) {
            Text(stringResource(if (action in setOf(CapabilityAction.PHONE_ROLE, CapabilityAction.SCREENING_ROLE))
                R.string.sc_role_request else R.string.sc_prism_check))
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (maxWidth >= 330.dp && androidx.compose.ui.platform.LocalDensity.current.fontScale <= 1.3f) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    MainRow(Modifier.weight(1f))
                    OpenButton()
                }
            } else Column {
                MainRow(Modifier.fillMaxWidth())
                OpenButton()
            }
        }
        if (expanded && hasExplanation) {
            if (cap.state != CapabilityState.INFO || displayDetail != detail) Text(detail, style = settingsHelpText(), color = colors.onSurfaceVariant)
            extra?.let { Text(stringResource(it), style = settingsHelpText(), color = colors.onSurfaceVariant) }
        }
    }
}
