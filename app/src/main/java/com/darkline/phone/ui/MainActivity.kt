// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import android.Manifest
import android.app.NotificationManager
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
import com.darkline.phone.telecom.DialResult
import com.darkline.phone.telecom.DialerTelecom
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    internal var changes by mutableIntStateOf(0)
        private set
    internal var roleHelpRequested by mutableStateOf(false)
        private set
    internal var recoveryRetry by mutableStateOf(false)
        private set
    internal var dialIntent by mutableStateOf<Pair<Int, String>?>(null)
        private set
    private var dialIntentSequence = 0
    private val refreshHandler = Handler(Looper.getMainLooper())
    private val refresh = Runnable { changes++ }
    private val observer = object : ContentObserver(refreshHandler) {
        override fun onChange(selfChange: Boolean) {
            refreshHandler.removeCallbacks(refresh)
            refreshHandler.postDelayed(refresh, 150)
        }
    }

    private val roleResult = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        // A canceled or refused result is not proof of any particular OS restriction.
        roleHelpRequested = !isDefaultDialer()
        registerContentObserver()
        changes++
    }
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        registerContentObserver()
        changes++
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.darkline.phone.update.UpdateScheduler.ensureScheduled(applicationContext)
        if (savedInstanceState == null) acceptDialIntent(intent)
        setContent { DarkLinePhoneTheme { PhoneHome(this) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        acceptDialIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        if (isDefaultDialer()) roleHelpRequested = false
        registerContentObserver()
        changes++
    }

    override fun onPause() {
        refreshHandler.removeCallbacks(refresh)
        runCatching { contentResolver.unregisterContentObserver(observer) }
        super.onPause()
    }

    private fun registerContentObserver() {
        runCatching { contentResolver.unregisterContentObserver(observer) }
        if (hasGrant(Manifest.permission.READ_CONTACTS)) runCatching {
            contentResolver.registerContentObserver(ContactsContract.Contacts.CONTENT_URI, true, observer)
        }
        if (hasGrant(Manifest.permission.READ_CALL_LOG)) runCatching {
            contentResolver.registerContentObserver(CallLog.Calls.CONTENT_URI, true, observer)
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
        val manager = getSystemService(NotificationManager::class.java) ?: return NotificationGate.None
        if (!manager.areNotificationsEnabled()) return NotificationGate.Notifications
        if (Build.VERSION.SDK_INT >= 34 && !manager.canUseFullScreenIntent()) return NotificationGate.FullScreen
        return NotificationGate.None
    }

    internal fun openAlertSettings(gate: NotificationGate): Boolean {
        if (gate == NotificationGate.FullScreen && Build.VERSION.SDK_INT >= 34) {
            return launch(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.fromParts("package", packageName, null)))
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
    ): Int? = when (DialerTelecom.placeCall(this, number, account, video)) {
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

    /** Open Meet without passing telephone numbers or attempting to start a call. */
    internal fun openMeet(): Int? {
        val uri = Uri.parse("https://meet.google.com")
        val opened = launch(Intent(Intent.ACTION_VIEW, uri).setPackage("com.google.android.apps.tachyon")) ||
            launch(Intent(Intent.ACTION_VIEW, uri).setPackage("com.google.android.apps.meetings")) ||
            launch(Intent(Intent.ACTION_VIEW, uri))
        return if (opened) null else R.string.ui_app_unavailable
    }

    internal fun openChat(number: String, whatsApp: Boolean): Int? {
        val normalized = canonicalNumber(number, regionForDialing())
        if (normalized == null || !normalized.matches(Regex("\\+[1-9][0-9]{5,14}"))) {
            return R.string.ui_chat_number_error
        }
        val uri = if (whatsApp) {
            Uri.Builder().scheme("https").authority("wa.me").appendPath(normalized.drop(1)).build()
        } else {
            Uri.Builder().scheme("tg").authority("resolve")
                .appendQueryParameter("phone", normalized).build()
        }
        val opened = if (whatsApp) {
            launch(Intent(Intent.ACTION_VIEW, uri).setPackage("com.whatsapp")) ||
                launch(Intent(Intent.ACTION_VIEW, uri).setPackage("com.whatsapp.w4b"))
        } else {
            launch(Intent(Intent.ACTION_VIEW, uri).setPackage("org.telegram.messenger")) ||
                launch(Intent(Intent.ACTION_VIEW, uri).setPackage("org.telegram.messenger.web")) ||
                launch(Intent(Intent.ACTION_VIEW, uri).setPackage("org.thunderdog.challegram"))
        }
        return if (opened) null else R.string.ui_app_unavailable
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

internal enum class NotificationGate { None, Notifications, FullScreen }

internal enum class SettingsRecoveryGate { Open, Active, Blocked }
