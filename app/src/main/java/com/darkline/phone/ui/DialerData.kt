// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.provider.CallLog
import android.provider.ContactsContract
import android.telephony.TelephonyManager
import java.util.Locale

internal data class DirectorySnapshot(
    val contacts: List<ContactNumber> = emptyList(),
    val events: List<HistoryEvent> = emptyList(),
    val canReadContacts: Boolean = false,
    val canReadHistory: Boolean = false,
    val contactsError: Boolean = false,
    val historyError: Boolean = false,
)

internal fun Context.hasGrant(permission: String) =
    checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

internal fun Context.regionForDialing(): String? {
    val telephony = getSystemService(TelephonyManager::class.java)
    val sim = runCatching { telephony?.simCountryIso }.getOrNull()
    val network = runCatching { telephony?.networkCountryIso }.getOrNull()
    return sequenceOf(sim, network, resources.configuration.locales[0]?.country)
        .filterNotNull().firstOrNull { it.length == 2 }?.uppercase(Locale.ROOT)
}

internal fun Context.readDirectory(): DirectorySnapshot {
    val canReadContacts = hasGrant(Manifest.permission.READ_CONTACTS)
    val canReadHistory = hasGrant(Manifest.permission.READ_CALL_LOG)
    val contacts = runCatching { if (canReadContacts) queryPhoneContacts() else emptyList() }
    val calls = runCatching { if (canReadHistory) queryHistory() else emptyList() }
    return DirectorySnapshot(
        contacts = contacts.getOrDefault(emptyList()),
        events = calls.getOrDefault(emptyList()),
        canReadContacts = canReadContacts,
        canReadHistory = canReadHistory,
        contactsError = contacts.isFailure,
        historyError = calls.isFailure,
    )
}

internal fun Context.queryPhoneContacts(): List<ContactNumber> {
    // Keep the projection to phone rows; never read emails, addresses, or account details.
    val columns = arrayOf(
        ContactsContract.CommonDataKinds.Phone._ID,
        ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
        ContactsContract.CommonDataKinds.Phone.LOOKUP_KEY,
        ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY,
        ContactsContract.CommonDataKinds.Phone.NUMBER,
        ContactsContract.CommonDataKinds.Phone.NORMALIZED_NUMBER,
        ContactsContract.CommonDataKinds.Phone.STARRED,
    )
    return contentResolver.query(
        ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
        columns, null, null,
        "${ContactsContract.CommonDataKinds.Phone.SORT_KEY_PRIMARY} ASC",
    )?.use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                val number = cursor.string(4)?.trim()?.takeIf(String::isNotEmpty) ?: continue
                add(
                    ContactNumber(
                        id = cursor.getLong(0),
                        contactId = cursor.getLong(1),
                        lookupKey = cursor.string(2),
                        name = cursor.string(3)?.trim().orEmpty().ifBlank { number },
                        number = number,
                        normalized = cursor.string(5),
                        starred = cursor.getInt(6) != 0,
                    ),
                )
            }
        }
    } ?: emptyList()
}

private fun Context.queryHistory(): List<HistoryEvent> {
    val columns = arrayOf(
        CallLog.Calls._ID,
        CallLog.Calls.NUMBER,
        CallLog.Calls.CACHED_FORMATTED_NUMBER,
        CallLog.Calls.CACHED_NAME,
        CallLog.Calls.DATE,
        CallLog.Calls.DURATION,
        CallLog.Calls.TYPE,
        CallLog.Calls.PHONE_ACCOUNT_ID,
        CallLog.Calls.COUNTRY_ISO,
        CallLog.Calls.FEATURES,
        CallLog.Calls.NUMBER_PRESENTATION,
    )
    return contentResolver.query(
        CallLog.Calls.CONTENT_URI, columns, null, null,
        "${CallLog.Calls.DATE} DESC, ${CallLog.Calls._ID} DESC",
    )?.use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                val present = cursor.isNull(10) || cursor.getInt(10) == CallLog.Calls.PRESENTATION_ALLOWED
                val number = cursor.string(1)?.takeIf { present && dialString(it) != null }
                add(
                    HistoryEvent(
                        id = cursor.getLong(0),
                        number = number,
                        formatted = cursor.string(2)?.takeIf { number != null },
                        cachedName = cursor.string(3)?.takeIf { number != null && it.isNotBlank() },
                        timestamp = cursor.getLong(4),
                        durationSeconds = cursor.getLong(5).coerceAtLeast(0),
                        kind = when (cursor.getInt(6)) {
                            CallLog.Calls.INCOMING_TYPE -> CallKind.Incoming
                            CallLog.Calls.OUTGOING_TYPE -> CallKind.Outgoing
                            CallLog.Calls.MISSED_TYPE -> CallKind.Missed
                            CallLog.Calls.REJECTED_TYPE -> CallKind.Rejected
                            CallLog.Calls.BLOCKED_TYPE -> CallKind.Blocked
                            CallLog.Calls.VOICEMAIL_TYPE -> CallKind.Voicemail
                            else -> CallKind.Other
                        },
                        accountId = cursor.string(7),
                        regionIso = cursor.string(8)?.takeIf { it.length == 2 },
                        video = cursor.getInt(9) and CallLog.Calls.FEATURES_VIDEO != 0,
                    ),
                )
            }
        }
    } ?: emptyList()
}

private fun Cursor.string(index: Int): String? = if (isNull(index)) null else getString(index)

