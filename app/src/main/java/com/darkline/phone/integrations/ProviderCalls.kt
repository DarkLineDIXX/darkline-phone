// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.integrations

import com.darkline.phone.debug.DebugLabCode
import com.darkline.phone.telecom.DialString
import com.darkline.phone.diagnostics.DiagnosticRuntime
import com.darkline.phone.diagnostics.DiagnosticEvent
import com.darkline.phone.diagnostics.DiagnosticStage
import com.darkline.phone.diagnostics.DiagnosticOutcome
import com.darkline.phone.diagnostics.DiagnosticReason

import android.Manifest
import android.app.Activity
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.RawContacts
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class ProviderCallPlan internal constructor(
    val kind: ProviderCallKind,
    internal val provider: CallProvider,
    internal val number: String,
    internal val region: String,
    internal val target: Intent?,
) {
    // Never print a contact number or an intent carrying one.
    override fun toString(): String = "ProviderCallPlan($kind)"
}

/**
 * User-selected number only; all capability checks are local. A NativeCall plan means
 * an installed provider exposes a real call action for this exact contact row. The external
 * provider controls call confirmation, login, availability, and the eventual call result.
 */
internal object ProviderCalls {
    suspend fun prepare(context: Context, provider: CallProvider, number: String, region: String): ProviderCallPlan =
        withContext(Dispatchers.IO) {
            if(DebugLabCode.matches(DialString.normalize(number).orEmpty()))
                return@withContext ProviderCallPlan(ProviderCallKind.Unavailable,provider,number,region,null)
            val target = ProviderCallPolicy.canonical(number, region)
            val native = target?.let { runCatching { nativeIntent(context, provider, it, region) }.getOrNull() }
            if (native != null) return@withContext ProviderCallPlan(ProviderCallKind.NativeCall, provider, number, region, native)

            fun scoped(uri: Uri): Intent? = ProviderCallPolicy.packageNames(provider).firstNotNullOfOrNull { pkg ->
                Intent(Intent.ACTION_VIEW, uri).setPackage(pkg).takeIf { canStart(context, it) }
            }
            val fallback = when (provider) {
                CallProvider.WhatsApp -> target?.let {
                    scoped(Uri.Builder().scheme("https").authority("wa.me").appendPath(it.drop(1)).build())
                }
                CallProvider.Telegram -> target?.let {
                    scoped(Uri.Builder().scheme("tg").authority("resolve").appendQueryParameter("phone", it).build())
                }
                CallProvider.Meet -> ProviderCallPolicy.packageNames(provider).firstNotNullOfOrNull { pkg ->
                    context.packageManager.getLaunchIntentForPackage(pkg)?.takeIf { canStart(context, it) }
                } ?: scoped(Uri.parse("https://meet.google.com"))
                    ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://meet.google.com")).takeIf { canStart(context, it) }
            }
            val kind = when {
                fallback == null -> ProviderCallKind.Unavailable
                provider == CallProvider.Meet -> ProviderCallKind.OpenApp
                else -> ProviderCallKind.OpenChat
            }
            ProviderCallPlan(kind, provider, number, region, fallback)
        }

    /** Recheck after explicit user confirmation. If availability or row changes, fail
     * closed rather than silently initiating a different call or launching a different action. */
    suspend fun launch(context: Context, plan: ProviderCallPlan): Boolean {
        val event = when (plan.kind) {
            ProviderCallKind.NativeCall -> if (plan.target?.type in setOf(ProviderCallPolicy.telegramVideo, ProviderCallPolicy.meetVideo))
                DiagnosticEvent.PROVIDER_VIDEO else DiagnosticEvent.PROVIDER_CALL
            ProviderCallKind.OpenChat -> DiagnosticEvent.PROVIDER_CHAT
            ProviderCallKind.OpenApp -> DiagnosticEvent.PROVIDER_OPEN_APP
            ProviderCallKind.Unavailable -> DiagnosticEvent.PROVIDER_HANDOFF
        }
        val trace = DiagnosticRuntime.operation(event)
        trace.mark(DiagnosticStage.REQUEST, DiagnosticOutcome.BEGIN)
        fun blocked(reason: DiagnosticReason): Boolean {
            trace.mark(DiagnosticStage.DISPATCH, DiagnosticOutcome.BLOCKED, reason)
            return false
        }
        val old = plan.target ?: return blocked(DiagnosticReason.NOT_AVAILABLE)
        if (context !is Activity || context.isFinishing || context.isDestroyed) return blocked(DiagnosticReason.BACKGROUND)
        val fresh = prepare(context, plan.provider, plan.number, plan.region)
        val now = fresh.target ?: return blocked(DiagnosticReason.NOT_AVAILABLE)
        if (fresh.kind != plan.kind || !old.filterEquals(now)) return blocked(DiagnosticReason.STALE_TARGET)
        return withContext(Dispatchers.Main.immediate) {
            if (context.isFinishing || context.isDestroyed ||
                (context as? LifecycleOwner)?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) != true ||
                !canStart(context, now)) return@withContext blocked(DiagnosticReason.NOT_AVAILABLE)
            runCatching { context.startActivity(now); true }.getOrDefault(false).also { opened ->
                trace.mark(DiagnosticStage.DISPATCH, if (opened) DiagnosticOutcome.OK else DiagnosticOutcome.FAILED,
                    if (opened) null else DiagnosticReason.START_FAILED)
            }
        }
    }

    private fun canStart(context: Context, intent: Intent): Boolean = runCatching {
        val info = context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo ?: return@runCatching false
        val pkg = intent.`package`
        info.enabled && info.exported && (pkg == null || pkg == info.packageName) &&
            (info.permission.isNullOrBlank() || ContextCompat.checkSelfPermission(context, info.permission) == PackageManager.PERMISSION_GRANTED)
    }.getOrDefault(false)

    private data class Candidate(val row: Long, val mime: String, val pkg: String)

    private fun nativeIntent(context: Context, provider: CallProvider, target: String, region: String): Intent? {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
        val resolver = context.contentResolver
        val exactRawIds = linkedSetOf<Long>()

        // Telegram's official ContactsController stores the full international digits in
        // RawContacts.SYNC1, not necessarily a Phone row. Query only that provider and number.
        if (provider == CallProvider.Telegram) {
            resolver.query(RawContacts.CONTENT_URI, arrayOf(RawContacts._ID, RawContacts.SYNC1),
                "${RawContacts.ACCOUNT_TYPE}=? AND ${RawContacts.DELETED}=0 AND (${RawContacts.SYNC1}=? OR ${RawContacts.SYNC1}=?)",
                arrayOf("org.telegram.messenger", target.drop(1), target), null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    if (exactRawIds.size >= 32) return null
                    val raw = cursor.getString(1).orEmpty()
                    if (raw == target || raw == target.drop(1)) exactRawIds += cursor.getLong(0)
                }
            }
        }

        // PhoneLookup may be fuzzy. Require exact full normalization, then inspect
        // only Phone rows with that aggregate id, and keep the matching raw-contact id.
        val lookup = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(target))
        val aggregateIds = linkedSetOf<Long>()
        resolver.query(lookup, arrayOf(ContactsContract.PhoneLookup._ID, ContactsContract.PhoneLookup.NUMBER),
            null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                if (aggregateIds.size >= 32) return null
                if (ProviderCallPolicy.canonical(cursor.getString(1), region) == target) aggregateIds += cursor.getLong(0)
            }
        }
        val aggregateRawIds = linkedSetOf<Long>()
        for (aggregate in aggregateIds) {
            val phonesByRaw = linkedMapOf<Long, MutableList<String?>>()
            resolver.query(Data.CONTENT_URI, arrayOf(Data.RAW_CONTACT_ID, Phone.NUMBER),
                "${Data.CONTACT_ID}=? AND ${Data.MIMETYPE}=?", arrayOf(aggregate.toString(), Phone.CONTENT_ITEM_TYPE), null)?.use { cursor ->
                var count = 0
                while (cursor.moveToNext()) {
                    if (++count > 128) return null
                    phonesByRaw.getOrPut(cursor.getLong(0)) { mutableListOf() }
                        .add(ProviderCallPolicy.canonical(cursor.getString(1), region))
                }
            }
            phonesByRaw.filterValues { list -> ProviderCallPolicy.exactRawNumber(target, list) }
                .keys.forEach { exactRawIds += it }
            // A synced provider may have custom contact data but no standard Phone row.
            // Only inspect actual raw contacts under the exact matched aggregate id.
            resolver.query(RawContacts.CONTENT_URI, arrayOf(RawContacts._ID, RawContacts.ACCOUNT_TYPE),
                "${RawContacts.CONTACT_ID}=? AND ${RawContacts.DELETED}=0", arrayOf(aggregate.toString()), null)?.use { cursor ->
                var count = 0
                while (cursor.moveToNext()) {
                    if (++count > 128) return null
                    if (cursor.getString(1) in ProviderCallPolicy.accountTypes(provider)) aggregateRawIds += cursor.getLong(0)
                }
            }
        }
        val relevantRawIds = exactRawIds + aggregateRawIds
        if (relevantRawIds.size > 32) return null

        val candidates = mutableListOf<Candidate>()
        val mimes = ProviderCallPolicy.mimes(provider).toList()
        for (id in relevantRawIds) {
            // Require row owner account type, not just a public MIME string possibly
            // supplied by another contacts app.
            val owner = resolver.query(ContentUris.withAppendedId(RawContacts.CONTENT_URI, id),
                arrayOf(RawContacts.ACCOUNT_TYPE, RawContacts.DELETED), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst() && cursor.getInt(1) == 0) cursor.getString(0) else null
            } ?: continue
            if (owner !in ProviderCallPolicy.accountTypes(provider)) continue
            val args = (listOf(id.toString()) + mimes).toTypedArray()
            val marks = mimes.joinToString(",") { "?" }
            resolver.query(Data.CONTENT_URI, arrayOf(Data._ID, Data.MIMETYPE, Data.DATA2, Data.DATA3, Data.DATA1),
                "${Data.RAW_CONTACT_ID}=? AND ${Data.MIMETYPE} IN ($marks)", args, null)?.use { cursor ->
                var count = 0
                while (cursor.moveToNext()) {
                    if (++count > 32) return null
                    val row = cursor.getLong(0)
                    val mime = cursor.getString(1) ?: continue
                    val label = listOfNotNull(cursor.getString(2), cursor.getString(3)).joinToString(" ")
                    if (!ProviderCallPolicy.hasCallMeaning(provider, mime, label)) continue
                    if (id !in exactRawIds && ProviderCallPolicy.explicitRowNumber(provider, cursor.getString(4), region) != target) continue
                    // If a row also contains an explicit number and it disagrees with the
                    // raw-contact's number, fail closed rather than contact another person.
                    val explicit = ProviderCallPolicy.explicitRowNumber(provider, cursor.getString(4), region)
                    if (explicit != null && explicit != target) continue
                    // Bind the account's own app whenever possible. Telegram official
                    // Play and independently distributed variants share account type.
                    val pkgs = if (provider == CallProvider.Telegram) ProviderCallPolicy.packageNames(provider) else listOf(owner)
                    for (pkg in pkgs) {
                        val action = rowIntent(row, mime, pkg)
                        if (canStart(context, action)) candidates += Candidate(row, mime, pkg)
                    }
                }
            }
        }
        // Multiple accounts/rows for the same number may be ambiguous. Do not pick a
        // different account or person on the user's behalf.
        val selected = ProviderCallPolicy.uniqueAction(candidates) ?: return null
        return rowIntent(selected.row, selected.mime, selected.pkg)
    }

    private fun rowIntent(row: Long, mime: String, pkg: String): Intent =
        Intent(Intent.ACTION_VIEW).setDataAndType(ContentUris.withAppendedId(Data.CONTENT_URI, row), mime)
            .setPackage(pkg).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
}
