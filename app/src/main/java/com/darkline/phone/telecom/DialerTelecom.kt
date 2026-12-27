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
    fun accounts(context: Context): List<DialAccount> {
        if (context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) return emptyList()
        return try {
            val tm = context.getSystemService(TelecomManager::class.java) ?: return emptyList()
            tm.callCapablePhoneAccounts.mapIndexedNotNull { index, handle ->
                // AOSP TelecomServiceImpl.canGetPhoneAccount permits the default dialer
                // without READ_PHONE_NUMBERS. On an OEM that refuses details, retain only
                // the enabled system handle, without inspecting or exposing the line number.
                val a = try { tm.getPhoneAccount(handle) } catch (_: SecurityException) { null }
                    catch (_: RuntimeException) { null }
                if (a != null && !a.supportsUriScheme(PhoneAccount.SCHEME_TEL)) return@mapIndexedNotNull null
                val fallback = if (context.resources.configuration.locales[0].language == "ru")
                    "Линия ${index + 1}" else "Line ${index + 1}"
                val label = CallerText.clean(a?.label?.toString(), 80) ?: fallback
                DialAccount(handle, label, a?.hasCapabilities(PhoneAccount.CAPABILITY_VIDEO_CALLING) == true)
            }
        } catch (_: SecurityException) { emptyList() }
          catch (_: RuntimeException) { emptyList() }
    }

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
