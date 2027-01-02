package com.darkline.phone.telecom

import com.darkline.phone.debug.DebugLabCode
import com.darkline.phone.diagnostics.DiagnosticEvent
import com.darkline.phone.diagnostics.DiagnosticOutcome
import com.darkline.phone.diagnostics.DiagnosticReason
import com.darkline.phone.diagnostics.DiagnosticStage

import android.Manifest
import android.app.role.RoleManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.annotation.SuppressLint
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telecom.VideoProfile
import android.telephony.TelephonyManager
import android.telephony.SubscriptionManager

/** Slot is the one-based logical slot only when Android supplies an unambiguous active mapping.
 * The display label is never used to select a line; only the original opaque handle is. */
data class DialAccount(
    val handle: PhoneAccountHandle, val label: String, val supportsVideo: Boolean,
    val slot: Int? = null, val carrierLabel: String? = null,
)
enum class DialResult { Placed, NoRole, NoPermission, InvalidNumber, Unavailable }

object DialerTelecom {
    @SuppressLint("MissingPermission")
    fun accounts(context: Context): List<DialAccount> {
        if (context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) return emptyList()
        return try {
            val tm = context.getSystemService(TelecomManager::class.java) ?: return emptyList()
            val telephony = context.getSystemService(TelephonyManager::class.java)
            val subscriptions = context.getSystemService(SubscriptionManager::class.java)
            data class Row(val handle: PhoneAccountHandle, val carrier: String?, val video: Boolean, val slot: Int?)
            val rows = tm.callCapablePhoneAccounts.distinct().mapNotNull { handle ->
                // Keep call-capable handles even if an OEM refuses optional PhoneAccount details.
                // Never inspect or expose line numbers, ICCID or IMSI.
                val account = runCatching { tm.getPhoneAccount(handle) }.getOrNull()
                if (account != null && !account.supportsUriScheme(PhoneAccount.SCHEME_TEL)) return@mapNotNull null
                val slot = if (Build.VERSION.SDK_INT >= 30 && telephony != null && subscriptions != null) runCatching {
                    val id = telephony.getSubscriptionId(handle)
                    if (!SubscriptionManager.isValidSubscriptionId(id)) null
                    else subscriptions.getActiveSubscriptionInfo(id)?.simSlotIndex?.takeIf { it >= 0 }?.plus(1)
                }.getOrNull() else null
                Row(handle, CallerText.clean(account?.label?.toString(), 80),
                    account?.hasCapabilities(PhoneAccount.CAPABILITY_VIDEO_CALLING) == true, slot)
            }
            val labels = CallRuntimePolicy.lineLabels(rows.map { it.slot }, rows.map { it.carrier },
                context.resources.configuration.locales[0].language == "ru")
            rows.mapIndexed { index, row ->
                val (label, slot) = labels[index]
                DialAccount(row.handle, label, row.video, slot, row.carrier)
            }
        } catch (_: SecurityException) { emptyList() }
          catch (_: RuntimeException) { emptyList() }
    }

    /** Validate only the selected enabled voice-capable handle; do not reread all SIM labels on a tap. */
    @SuppressLint("MissingPermission")
    internal fun canUseAccount(context: Context, handle: PhoneAccountHandle, video: Boolean = false): Boolean {
        if (context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) return false
        return runCatching {
            val manager = context.getSystemService(TelecomManager::class.java) ?: return@runCatching false
            if (handle !in manager.callCapablePhoneAccounts) return@runCatching false
            val account = runCatching { manager.getPhoneAccount(handle) }.getOrNull()
            if (account != null && !account.supportsUriScheme(PhoneAccount.SCHEME_TEL)) return@runCatching false
            !video || account?.hasCapabilities(PhoneAccount.CAPABILITY_VIDEO_CALLING) == true
        }.getOrDefault(false)
    }

    /** Only call on an explicit user press, never on parsing an incoming ACTION_DIAL intent. */
    @SuppressLint("MissingPermission")
    fun placeCall(context: Context, raw: String, account: PhoneAccountHandle? = null, video: Boolean = false): DialResult {
        val trace = TelecomDiagnostics.start(DiagnosticEvent.CALL_OUTGOING)
        fun rejected(result: DialResult, reason: DiagnosticReason, failure: Throwable? = null): DialResult {
            trace.mark(DiagnosticStage.RESULT,
                if (failure == null) DiagnosticOutcome.BLOCKED else DiagnosticOutcome.FAILED,
                reason, failure = failure)
            return result
        }
        val number = DialString.normalize(raw) ?: return rejected(DialResult.InvalidNumber, DiagnosticReason.INCOMPATIBLE)
        if(DebugLabCode.matches(number))return rejected(DialResult.InvalidNumber, DiagnosticReason.DENIED)
        val tm = context.getSystemService(TelecomManager::class.java) ?: return rejected(DialResult.Unavailable, DiagnosticReason.NOT_AVAILABLE)
        if (!runCatching { context.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_DIALER) == true }.getOrDefault(false)) return rejected(DialResult.NoRole, DiagnosticReason.ROLE_MISSING)
        if (context.checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) return rejected(DialResult.NoPermission, DiagnosticReason.PERMISSION)
        val emergency = runCatching { context.getSystemService(TelephonyManager::class.java)?.isEmergencyNumber(number) }.getOrNull()
        val extras = Bundle()
        // Telecom is authoritative for emergency routing. If locally uncertain, omit all routing hints.
        if (emergency == false) {
            if (account != null) {
                if (!canUseAccount(context, account, video)) return rejected(DialResult.Unavailable, DiagnosticReason.STALE_TARGET)
                extras.putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, account)
            }
            if (video) {
                if (account == null) {
                    if (context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) return rejected(DialResult.Unavailable, DiagnosticReason.PERMISSION)
                    val default = runCatching { tm.getDefaultOutgoingPhoneAccount(PhoneAccount.SCHEME_TEL) }.getOrNull()
                    if (default == null || !canUseAccount(context, default, true)) return rejected(DialResult.Unavailable, DiagnosticReason.UNSUPPORTED)
                }
                extras.putInt(TelecomManager.EXTRA_START_CALL_WITH_VIDEO_STATE, VideoProfile.STATE_BIDIRECTIONAL)
            }
        }
        trace.mark(DiagnosticStage.SAFETY, DiagnosticOutcome.OK)
        trace.mark(DiagnosticStage.DISPATCH, DiagnosticOutcome.BEGIN)
        return try {
            tm.placeCall(Uri.fromParts(PhoneAccount.SCHEME_TEL, number, null), extras)
            trace.mark(DiagnosticStage.DISPATCH, DiagnosticOutcome.OK)
            DialResult.Placed // Telecom accepted this request, not a claim that the remote side answered.
        } catch (error: SecurityException) { rejected(DialResult.NoPermission, DiagnosticReason.PERMISSION, error) }
          catch (error: RuntimeException) { rejected(DialResult.Unavailable, DiagnosticReason.NOT_AVAILABLE, error) }
    }
}
