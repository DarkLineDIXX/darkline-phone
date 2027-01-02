// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import android.Manifest
import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.Settings
import android.telecom.TelecomManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import com.darkline.phone.R
import com.darkline.phone.data.PhoneBackup
import com.darkline.phone.data.PortableBackupRecovery
import com.darkline.phone.media.DarkLinePhoneTheme
import com.darkline.phone.telecom.CallAlertCapabilities
import com.darkline.phone.telecom.Session
import com.darkline.phone.telecom.DialResult
import com.darkline.phone.debug.DebugLabCode
import com.darkline.phone.telecom.DialerTelecom
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    // One activity-local optically eligible draw gate. No pixels or row data.
    internal var homeOpticalPermit:PrismHomeOpticsPermit?=null
    internal var changes by mutableIntStateOf(0)
        private set
    internal var contactsRevision by mutableIntStateOf(0)
        private set
    internal var historyRevision by mutableIntStateOf(0)
        private set
    internal var roleHelpRequested by mutableStateOf(false)
        private set
    internal var recoveryRetry by mutableStateOf(false)
        private set
    internal var dialIntent by mutableStateOf<Pair<Int, String>?>(null)
        private set
    private var dialIntentSequence = 0
    private val refreshHandler = Handler(Looper.getMainLooper())
    private val refreshContacts = Runnable { contactsRevision++ }
    private val refreshHistory = Runnable { historyRevision++ }
    private fun directoryObserver(refresh: Runnable) = object : ContentObserver(refreshHandler) {
        override fun onChange(selfChange: Boolean) {
            refreshHandler.removeCallbacks(refresh)
            refreshHandler.postDelayed(refresh, 150)
        }
    }
    private val contactsObserver = directoryObserver(refreshContacts)
    private val historyObserver = directoryObserver(refreshHistory)
    private fun directoryChanged() {
        changes++
        contactsRevision++
        historyRevision++
    }

    private val roleResult = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        // A canceled or refused result is not proof of any particular OS restriction.
        roleHelpRequested = !isDefaultDialer()
        registerContentObserver()
        directoryChanged()
    }
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        registerContentObserver()
        directoryChanged()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val trace = com.darkline.phone.diagnostics.DiagnosticRuntime.operation(com.darkline.phone.diagnostics.DiagnosticEvent.MAIN_STARTUP)
        trace.mark(com.darkline.phone.diagnostics.DiagnosticStage.CREATE, com.darkline.phone.diagnostics.DiagnosticOutcome.BEGIN)
        super.onCreate(savedInstanceState)
        trace.mark(com.darkline.phone.diagnostics.DiagnosticStage.CREATE, com.darkline.phone.diagnostics.DiagnosticOutcome.OK)
        com.darkline.phone.businesscard.PersonalCardForeground.attach(this)
        CallAlertCapabilities.ensureChannels(this)
        com.darkline.phone.update.UpdateScheduler.ensureScheduled(applicationContext)
        if (savedInstanceState == null) acceptDialIntent(intent)
        trace.mark(com.darkline.phone.diagnostics.DiagnosticStage.CONTENT, com.darkline.phone.diagnostics.DiagnosticOutcome.BEGIN)
        setContent { DarkLinePhoneTheme { PhoneHome(this) } }
        // setContent returning does not establish that first composition completed.
        trace.mark(com.darkline.phone.diagnostics.DiagnosticStage.CONTENT, com.darkline.phone.diagnostics.DiagnosticOutcome.OK)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        acceptDialIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        Session.refreshIfBound(this)
        if (isDefaultDialer()) roleHelpRequested = false
        registerContentObserver()
        directoryChanged()
    }

    override fun onPause() {
        refreshHandler.removeCallbacks(refreshContacts)
        refreshHandler.removeCallbacks(refreshHistory)
        runCatching { contentResolver.unregisterContentObserver(contactsObserver) }
        runCatching { contentResolver.unregisterContentObserver(historyObserver) }
        super.onPause()
    }

    private fun registerContentObserver() {
        runCatching { contentResolver.unregisterContentObserver(contactsObserver) }
        runCatching { contentResolver.unregisterContentObserver(historyObserver) }
        if (hasGrant(Manifest.permission.READ_CONTACTS)) {
            runCatching { contentResolver.registerContentObserver(ContactsContract.Contacts.CONTENT_URI, true, contactsObserver) }
            runCatching { contentResolver.registerContentObserver(ContactsContract.CommonDataKinds.Phone.CONTENT_URI, true, contactsObserver) }
        }
        if (hasGrant(Manifest.permission.READ_CALL_LOG)) runCatching {
            contentResolver.registerContentObserver(CallLog.Calls.CONTENT_URI, true, historyObserver)
        }
    }

    private fun acceptDialIntent(intent: Intent) {
        if (intent.action != Intent.ACTION_DIAL) return
        val uri = intent.data
        val number = if (uri?.scheme == "tel") dialString(uri.schemeSpecificPart.orEmpty()).orEmpty() else ""
        // An ACTION_DIAL from another app must populate the keypad, never place a call.
        dialIntent = ++dialIntentSequence to number
    }

    /**
     * BackupRecoveryApplication owns startup reconciliation. Checking the existence of its
     * journal is cheap; never read or restore backup data on the activity/UI thread.
     */
    internal fun settingsRecoveryGate(): SettingsRecoveryGate {
        val status = PortableBackupRecovery.status.value
        if (recoveryRetry || status == PortableBackupRecovery.RecoveryStatus.RESTORING ||
            status == PortableBackupRecovery.RecoveryStatus.RECOVERING) {
            return SettingsRecoveryGate.Active
        }
        // The durable journal is authoritative even if a status callback was missed.
        return if (status == PortableBackupRecovery.RecoveryStatus.FAILED ||
            runCatching { PortableBackupRecovery.hasPending(applicationContext) }.getOrDefault(true)) {
            SettingsRecoveryGate.Blocked
        } else SettingsRecoveryGate.Open
    }

    internal fun retrySettingsRecovery() {
        if (settingsRecoveryGate() != SettingsRecoveryGate.Blocked) return
        recoveryRetry = true
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    runCatching { PhoneBackup.reconcileInterruptedRestore(applicationContext) }
                }
            } finally {
                recoveryRetry = false
                changes++
            }
        }
    }

    internal fun isDefaultDialer(): Boolean =
        runCatching { getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_DIALER) == true }.getOrDefault(false)

    internal fun showRoleHelp() { if (!isDefaultDialer()) roleHelpRequested = true }

    internal fun dismissRoleHelp() { roleHelpRequested = false }

    internal fun requestDialerRole(): Int? {
        dismissRoleHelp()
        if (isDefaultDialer()) return null
        val roles = getSystemService(RoleManager::class.java)
        if (roles?.isRoleAvailable(RoleManager.ROLE_DIALER) != true) return R.string.ui_dialer_role_unavailable
        return if (runCatching {
                roleResult.launch(roles.createRequestRoleIntent(RoleManager.ROLE_DIALER))
            }.isSuccess
        ) null else R.string.ui_dialer_role_unavailable
    }

    internal fun requestContacts() = permissions.launch(arrayOf(Manifest.permission.READ_CONTACTS))

    internal fun requestPhonePermissions() {
        val wanted = listOf(
            Manifest.permission.CALL_PHONE,
            Manifest.permission.READ_CALL_LOG,
            Manifest.permission.READ_PHONE_STATE,
        ).filterNot { hasGrant(it) }
        if (wanted.isNotEmpty()) permissions.launch(wanted.toTypedArray())
    }

    internal fun notificationGate(): NotificationGate {
        val caps = CallAlertCapabilities.inspect(this)
        if (!caps.notificationsEnabled) return NotificationGate.Notifications
        if (!caps.incomingCanInterrupt) return NotificationGate.IncomingChannel
        if (!caps.activeUsable) return NotificationGate.ActiveChannel
        if (Build.VERSION.SDK_INT >= 34 && !caps.fullScreenAllowed) return NotificationGate.FullScreen
        return NotificationGate.None
    }

    internal fun openAlertSettings(gate: NotificationGate): Boolean {
        if (gate == NotificationGate.FullScreen && Build.VERSION.SDK_INT >= 34) {
            return launch(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.fromParts("package", packageName, null)))
        }
        if (gate == NotificationGate.IncomingChannel || gate == NotificationGate.ActiveChannel) {
            val channel = if (gate == NotificationGate.IncomingChannel) CallAlertCapabilities.INCOMING_CHANNEL else CallAlertCapabilities.ACTIVE_CHANNEL
            return launch(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName).putExtra(Settings.EXTRA_CHANNEL_ID, channel))
                || launch(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        }
        if (gate == NotificationGate.Notifications) {
            if (Build.VERSION.SDK_INT >= 33 && !hasGrant(Manifest.permission.POST_NOTIFICATIONS)) {
                permissions.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
                return true
            }
            return launch(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        }
        return false
    }

    internal fun appSettings(): Boolean =
        launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))

    internal fun call(
        number: String,
        account: android.telecom.PhoneAccountHandle? = null,
        video: Boolean = false,
    ): Int? = if(DebugLabCode.matches(dialString(number).orEmpty())) R.string.ui_reserved_number_unavailable else when (DialerTelecom.placeCall(this, number, account, video)) {
        DialResult.Placed -> null
        DialResult.NoRole -> {
            // Safe fallback: open the system dialer with the number, without placing the call.
            val safe = dialString(number)
            val system = runCatching { getSystemService(TelecomManager::class.java)?.systemDialerPackage }.getOrNull()
            if (safe != null && !system.isNullOrBlank() && system != packageName &&
                launch(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", safe, null)).setPackage(system))
            ) null else R.string.ui_call_no_role
        }
        DialResult.NoPermission -> R.string.ui_call_no_permission
        DialResult.InvalidNumber -> R.string.ui_call_invalid
        DialResult.Unavailable -> R.string.ui_call_unavailable
    }

    internal fun contactCard(contact: ContactNumber): Boolean =
        contact.lookupKey?.let { key ->
            ContactsContract.Contacts.getLookupUri(contact.contactId, key)?.let {
                launch(Intent(Intent.ACTION_VIEW, it))
            }
        } == true

    internal fun createContact(number: String? = null): Boolean =
        launch(
            Intent(Intent.ACTION_INSERT).setType(ContactsContract.Contacts.CONTENT_TYPE).apply {
                number?.let { putExtra(ContactsContract.Intents.Insert.PHONE, it) }
            },
        )

    internal fun numberToClipboard(number: String) {
        getSystemService(ClipboardManager::class.java)
            ?.setPrimaryClip(ClipData.newPlainText(getString(R.string.ui_number_hint), number))
    }

    internal fun numberFromClipboard(): String? {
        val clipboard = getSystemService(ClipboardManager::class.java) ?: return null
        return clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)
            ?.text?.toString()?.let(::dialString)
    }

    internal fun launch(intent: Intent): Boolean = try {
        startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}

internal enum class NotificationGate { None, Notifications, IncomingChannel, ActiveChannel, FullScreen }

internal enum class SettingsRecoveryGate { Open, Active, Blocked }
