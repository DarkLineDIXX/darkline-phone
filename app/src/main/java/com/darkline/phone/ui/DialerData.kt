// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.os.CancellationSignal
import android.provider.CallLog
import android.provider.ContactsContract
import android.telephony.TelephonyManager
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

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

/** Read independently: a contact-provider outage must not make the call log disappear. */
internal fun Context.readContactsSnapshot(cancellation: CancellationSignal? = null): DirectorySnapshot {
    if (!hasGrant(Manifest.permission.READ_CONTACTS)) return DirectorySnapshot()
    val rows = runCatching { queryPhoneContacts(cancellation) }
    // A permission revocation during the query invalidates even a successful cursor.
    if (!hasGrant(Manifest.permission.READ_CONTACTS)) return DirectorySnapshot()
    return DirectorySnapshot(
        contacts = rows.getOrDefault(emptyList()),
        canReadContacts = true,
        contactsError = rows.isFailure,
    )
}

internal fun Context.readHistorySnapshot(cancellation: CancellationSignal? = null): DirectorySnapshot {
    if (!hasGrant(Manifest.permission.READ_CALL_LOG)) return DirectorySnapshot()
    val rows = runCatching { queryHistory(cancellation) }
    if (!hasGrant(Manifest.permission.READ_CALL_LOG)) return DirectorySnapshot()
    return DirectorySnapshot(
        events = rows.getOrDefault(emptyList()),
        canReadHistory = true,
        historyError = rows.isFailure,
    )
}

/** Compatibility entry point for callers not yet using independent refresh streams. */
internal fun Context.readDirectory(): DirectorySnapshot {
    val contacts = readContactsSnapshot()
    val history = readHistorySnapshot()
    return contacts.copy(events = history.events, canReadHistory = history.canReadHistory,
        historyError = history.historyError)
}

/** Cancellable, independently bounded provider workers. Cancellation of a remote cursor
 * can itself block, so do not call CancellationSignal.cancel() on the UI thread. */
private object DirectoryWorkers {
    private fun pool(name: String, capacity: Int) = ThreadPoolExecutor(
        1, 1, 30, TimeUnit.SECONDS, ArrayBlockingQueue(capacity),
        { runnable -> Thread(runnable, name).apply { isDaemon = true } },
        ThreadPoolExecutor.AbortPolicy(),
    ).apply { allowCoreThreadTimeOut(true) }

    val contacts = pool("DarkLine-contacts", 3)
    val history = pool("DarkLine-call-log", 3)
    val cancellation = pool("DarkLine-directory-cancel", 4)
}

private suspend fun Context.fetchDirectoryPart(contacts: Boolean): DirectorySnapshot =
    suspendCancellableCoroutine { continuation ->
        val app = applicationContext
        val pool = if (contacts) DirectoryWorkers.contacts else DirectoryWorkers.history
        val signal = CancellationSignal()
        val work = Runnable {
            if (!continuation.isActive) return@Runnable
            val result = if (contacts) app.readContactsSnapshot(signal) else app.readHistorySnapshot(signal)
            continuation.resume(result)
        }
        continuation.invokeOnCancellation {
            pool.remove(work)
            try { DirectoryWorkers.cancellation.execute { runCatching { signal.cancel() } } }
            catch (_: RejectedExecutionException) { /* Result is still discarded on cancellation. */ }
        }
        if (!continuation.isActive) return@suspendCancellableCoroutine
        try { pool.execute(work) } catch (_: RejectedExecutionException) {
            val grant = app.hasGrant(if (contacts) Manifest.permission.READ_CONTACTS else Manifest.permission.READ_CALL_LOG)
            continuation.resume(if (contacts) DirectorySnapshot(canReadContacts = grant, contactsError = grant)
                else DirectorySnapshot(canReadHistory = grant, historyError = grant))
        }
    }

internal suspend fun Context.fetchContactsSnapshot(): DirectorySnapshot = fetchDirectoryPart(true)
internal suspend fun Context.fetchHistorySnapshot(): DirectorySnapshot = fetchDirectoryPart(false)

internal fun Context.queryPhoneContacts(cancellation: CancellationSignal? = null): List<ContactNumber> {
    // Keep projection to phone rows and the owning account label for local list filtering. No contact emails or addresses are read.
    val columns = arrayOf(
        ContactsContract.CommonDataKinds.Phone._ID,
        ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
        ContactsContract.CommonDataKinds.Phone.LOOKUP_KEY,
        ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY,
        ContactsContract.CommonDataKinds.Phone.NUMBER,
        ContactsContract.CommonDataKinds.Phone.NORMALIZED_NUMBER,
        ContactsContract.CommonDataKinds.Phone.STARRED,
    )
    val metadata = arrayOf(
        ContactsContract.CommonDataKinds.Phone.TYPE,
        ContactsContract.CommonDataKinds.Phone.LABEL,
        ContactsContract.Contacts.PHOTO_THUMBNAIL_URI,
    )
    // Raw-contact account belongs to the local Android contact provider, not a network lookup.
    val accountColumns = arrayOf("account_name", "account_type")
    val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
    val sort = "${ContactsContract.CommonDataKinds.Phone.SORT_KEY_PRIMARY} ASC"
    // OEMs can refuse projection extensions. Retry with the existing supported projection
    // only for an unsupported column, not for errors, a null cursor or denied permission.
    val cursor = try {
        contentResolver.query(uri, columns + metadata + accountColumns, null, null, sort, cancellation)
    } catch (_: IllegalArgumentException) {
        try { contentResolver.query(uri, columns + metadata, null, null, sort, cancellation) }
        catch (_: IllegalArgumentException) { contentResolver.query(uri, columns, null, null, sort, cancellation) }
    } ?: error("Contacts provider returned no cursor")
    return cursor.use { row ->
        val typeIndex = row.getColumnIndex(ContactsContract.CommonDataKinds.Phone.TYPE)
        val labelIndex = row.getColumnIndex(ContactsContract.CommonDataKinds.Phone.LABEL)
        val photoIndex = row.getColumnIndex(ContactsContract.Contacts.PHOTO_THUMBNAIL_URI)
        val accountNameIndex = row.getColumnIndex("account_name")
        val accountTypeIndex = row.getColumnIndex("account_type")
        val cursor = row
        buildList {
            while (cursor.moveToNext()) {
                cancellation?.throwIfCanceled()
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
                        type = typeIndex.takeIf { it >= 0 && !cursor.isNull(it) }?.let(cursor::getInt),
                        label = labelIndex.takeIf { it >= 0 }?.let(cursor::string)?.take(80),
                        accountName = accountNameIndex.takeIf { it >= 0 }?.let(cursor::string),
                        accountType = accountTypeIndex.takeIf { it >= 0 }?.let(cursor::string),
                        photoUri = photoIndex.takeIf { it >= 0 }?.let(cursor::string)?.takeIf {
                            it.length <= 2048 && it.startsWith("content://")
                        },
                    ),
                )
            }
        }
    }
}

private fun Context.queryHistory(cancellation: CancellationSignal? = null): List<HistoryEvent> {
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
        "${CallLog.Calls.DATE} DESC, ${CallLog.Calls._ID} DESC", cancellation,
    )?.use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                cancellation?.throwIfCanceled()
                // Unknown/withheld presentation is not evidence of permission to expose a number.
                val present = !cursor.isNull(10) && cursor.getInt(10) == CallLog.Calls.PRESENTATION_ALLOWED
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
                        regionIso = cursor.string(8)?.takeIf { number != null && it.length == 2 },
                        video = cursor.getInt(9) and CallLog.Calls.FEATURES_VIDEO != 0,
                    ),
                )
            }
        }
    } ?: error("Call log provider returned no cursor")
}

private fun Cursor.string(index: Int): String? = if (isNull(index)) null else getString(index)



/** User-confirmed, exact one-row deletion. No broad number/period deletion and no
 * hidden, rejected or missed event can be deleted through this path. */
@android.annotation.SuppressLint("MissingPermission")
internal fun removeExactBlockedCall(context:Context,event:HistoryEvent):Boolean {
    if(event.kind!=CallKind.Blocked || !context.hasGrant(android.Manifest.permission.WRITE_CALL_LOG) ||
        !context.hasGrant(android.Manifest.permission.READ_CALL_LOG))return false
    return runCatching {
        if(context.getSystemService(android.app.role.RoleManager::class.java)?.isRoleHeld(android.app.role.RoleManager.ROLE_DIALER)!=true)return false
        val uri=android.content.ContentUris.withAppendedId(CallLog.Calls.CONTENT_URI,event.id)
        val baseSelection="${CallLog.Calls._ID}=? AND ${CallLog.Calls.DATE}=? AND ${CallLog.Calls.TYPE}=?"
        val baseArgs=arrayOf(event.id.toString(),event.timestamp.toString(),CallLog.Calls.BLOCKED_TYPE.toString())
        val selection=baseSelection+if(event.number!=null)" AND ${CallLog.Calls.NUMBER}=? AND ${CallLog.Calls.NUMBER_PRESENTATION}=?" else " AND ${CallLog.Calls.NUMBER_PRESENTATION}<>?"
        val args=baseArgs+if(event.number!=null)arrayOf(event.number,CallLog.Calls.PRESENTATION_ALLOWED.toString())else arrayOf(CallLog.Calls.PRESENTATION_ALLOWED.toString())
        val matches=context.contentResolver.query(CallLog.Calls.CONTENT_URI,arrayOf(CallLog.Calls._ID,CallLog.Calls.NUMBER,CallLog.Calls.NUMBER_PRESENTATION),selection,args,null)?.use{cursor->
            cursor.moveToFirst() && cursor.getLong(0)==event.id &&
                ((event.number==null && cursor.getInt(2)!=CallLog.Calls.PRESENTATION_ALLOWED) || (event.number!=null && cursor.getInt(2)==CallLog.Calls.PRESENTATION_ALLOWED && cursor.getString(1)==event.number)) &&
                !cursor.moveToNext()
        }==true
        if(!matches)return false
        context.contentResolver.delete(uri,selection,args)==1
    }.getOrDefault(false)
}
