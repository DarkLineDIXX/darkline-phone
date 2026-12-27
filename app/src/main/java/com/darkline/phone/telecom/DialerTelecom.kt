package com.darkline.phone.telecom

import android.Manifest
import android.app.role.RoleManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telecom.VideoProfile
import android.telephony.TelephonyManager

data class DialAccount(val handle: PhoneAccountHandle, val label: String, val supportsVideo: Boolean)
enum class DialResult { Placed, NoRole, NoPermission, InvalidNumber, Unavailable }

object DialerTelecom {
    fun accounts(context: Context): List<DialAccount> = runCatching {
        val tm = context.getSystemService(TelecomManager::class.java) ?: return emptyList()
        tm.callCapablePhoneAccounts.mapNotNull { handle ->
            val a = tm.getPhoneAccount(handle) ?: return@mapNotNull null
            if (!a.supportsUriScheme(PhoneAccount.SCHEME_TEL)) return@mapNotNull null
            DialAccount(handle, a.label.toString(), a.hasCapabilities(PhoneAccount.CAPABILITY_VIDEO_CALLING))
        }
    }.getOrDefault(emptyList())

    /** Only call on an explicit user press, never on parsing an incoming ACTION_DIAL intent. */
    fun placeCall(context: Context, raw: String, account: PhoneAccountHandle? = null, video: Boolean = false): DialResult {
        val number = DialString.normalize(raw) ?: return DialResult.InvalidNumber
        val tm = context.getSystemService(TelecomManager::class.java) ?: return DialResult.Unavailable
        if (context.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_DIALER) != true) return DialResult.NoRole
        if (context.checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) return DialResult.NoPermission
        val emergency = runCatching { context.getSystemService(TelephonyManager::class.java)?.isEmergencyNumber(number) }.getOrNull()
        val extras = Bundle()
        // Telecom is authoritative for emergency routing. If locally uncertain, omit all routing hints.
        if (emergency == false) {
            if (account != null) {
                val selected = accounts(context).find { it.handle == account } ?: return DialResult.Unavailable
                if (video && !selected.supportsVideo) return DialResult.Unavailable
                extras.putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, account)
            }
            if (video) extras.putInt(TelecomManager.EXTRA_START_CALL_WITH_VIDEO_STATE, VideoProfile.STATE_BIDIRECTIONAL)
        }
        return try {
            tm.placeCall(Uri.fromParts(PhoneAccount.SCHEME_TEL, number, null), extras)
            DialResult.Placed // Telecom accepted this request, not a claim that the remote side answered.
        } catch (_: SecurityException) { DialResult.NoPermission }
          catch (_: RuntimeException) { DialResult.Unavailable }
    }
}
