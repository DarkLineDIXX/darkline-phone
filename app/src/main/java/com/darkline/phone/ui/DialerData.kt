// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.provider.CallLog
import android.provider.ContactsContract
import android.telephony.TelephonyManager
import com.google.i18n.phonenumbers.PhoneNumberUtil
import java.text.Normalizer
import java.util.Locale

internal enum class CallKind { Incoming, Outgoing, Missed, Rejected, Blocked, Voicemail, Other }

internal data class HistoryEvent(
    val id: Long,
    val number: String?,
    val formatted: String?,
    val cachedName: String?,
    val timestamp: Long,
    val durationSeconds: Long,
    val kind: CallKind,
    val accountId: String?,
    val regionIso: String?,
    val video: Boolean,
)

internal data class HistoryGroup(
    val key: String,
    val entries: List<HistoryEvent>,
) {
    val latest: HistoryEvent get() = entries.first()
}

internal data class ContactNumber(
    val id: Long,
    val contactId: Long,
    val lookupKey: String?,
    val name: String,
    val number: String,
    val normalized: String?,
    val starred: Boolean,
) {
    val lookupUri: Uri?
        get() = lookupKey?.let { ContactsContract.Contacts.getLookupUri(contactId, it) }
}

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
    val contacts = runCatching { if (canReadContacts) queryContacts() else emptyList() }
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

private fun Context.queryContacts(): List<ContactNumber> {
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

/** Accept formatted telephone digits and USSD symbols, not URLs or post-dial instructions. */
internal fun dialString(value: String): String? {
    val out = StringBuilder()
    for (c in value.trim()) {
        val digit = Character.digit(c, 10)
        when {
            digit >= 0 -> out.append(digit)
            c == '*' || c == '#' || (c == '+' && out.isEmpty()) -> out.append(c)
            c.isWhitespace() || c in "()-." || c == '\u200e' || c == '\u200f' ||
                c in '\u2066'..'\u2069' -> Unit
            else -> return null
        }
        if (out.length > 64) return null
    }
    return out.toString().takeIf { s ->
        s.any(Char::isDigit) && (!s.startsWith('+') || s.drop(1).all(Char::isDigit))
    }
}

internal fun compactDigits(text: String): String =
    text.mapNotNull { Character.digit(it, 10).takeIf { d -> d >= 0 } }.joinToString("")

private val phoneUtil by lazy { PhoneNumberUtil.getInstance() }

internal fun canonicalNumber(value: String?, region: String?): String? {
    val clean = value?.let(::dialString) ?: return null
    return formatDialString(clean, region, PhoneNumberUtil.PhoneNumberFormat.E164)
}

internal fun displayNumber(value: String, region: String?): String {
    val clean = dialString(value) ?: return value
    return formatDialString(
        clean, region,
        if (clean.startsWith('+')) PhoneNumberUtil.PhoneNumberFormat.INTERNATIONAL else PhoneNumberUtil.PhoneNumberFormat.NATIONAL,
    )
}

private fun formatDialString(clean: String, region: String?, format: PhoneNumberUtil.PhoneNumberFormat): String {
    if (('*' in clean) || ('#' in clean) || (!clean.startsWith('+') && region.isNullOrBlank())) return clean
    return runCatching {
        val parsed = phoneUtil.parse(clean, region ?: "ZZ")
        if (phoneUtil.isPossibleNumber(parsed)) phoneUtil.format(parsed, format) else clean
    }.getOrDefault(clean)
}

internal fun foldSearch(text: String): String = Normalizer
    .normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD)
    .replace(Regex("\\p{M}+"), "")
    .trim()

private val t9Alpha = listOf("abcабвг", "defдежз", "ghiийкл", "jklмноп", "mnoрсту", "pqrsфхцч", "tuvшщъы", "wxyzьэюя")

internal fun t9Digits(name: String): String = buildString {
    for (c in foldSearch(name)) {
        val group = t9Alpha.indexOfFirst { c in it }
        val digit = Character.digit(c, 10)
        when {
            group >= 0 -> append(group + 2)
            digit >= 0 -> append(digit)
        }
    }
}

internal fun contactMatches(row: ContactNumber, query: String): Boolean {
    val search = foldSearch(query)
    if (search.isEmpty()) return true
    if (foldSearch(row.name).contains(search)) return true
    val digits = compactDigits(search)
    if (digits.isEmpty() || search.any(Char::isLetter)) return false
    return compactDigits(row.number).contains(digits) ||
        t9Digits(row.name).startsWith(digits) ||
        row.name.split(Regex("\\s+")).any { t9Digits(it).startsWith(digits) }
}

internal fun groupHistory(
    events: List<HistoryEvent>,
    search: String,
    filter: CallKind?,
    region: String?,
    contactByNumber: Map<String, ContactNumber>,
): List<HistoryGroup> {
    val searchFolded = foldSearch(search)
    val searchDigits = compactDigits(search)
    val allowDigits = searchDigits.isNotEmpty() && search.none(Char::isLetter)
    val groups = linkedMapOf<String, MutableList<HistoryEvent>>()
    for (event in events) {
        if (filter != null && event.kind != filter) continue
        val normalized = canonicalNumber(event.number, event.regionIso?.uppercase(Locale.ROOT) ?: region)
        val name = normalized?.let(contactByNumber::get)?.name ?: event.cachedName.orEmpty()
        if (searchFolded.isNotEmpty() &&
            !foldSearch(name).contains(searchFolded) &&
            !(allowDigits && compactDigits(event.number.orEmpty()).contains(searchDigits))
        ) continue
        // Hidden/unknown callers cannot be identified as one single caller.
        val key = normalized ?: "hidden:${event.id}"
        groups.getOrPut(key) { mutableListOf() }.add(event)
    }
    return groups.map { (key, rows) -> HistoryGroup(key, rows) }
}
