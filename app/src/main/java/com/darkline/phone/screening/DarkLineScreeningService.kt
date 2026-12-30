package com.darkline.phone.screening

import android.Manifest
import android.app.role.RoleManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.ContactsContract
import android.telecom.Call
import android.telecom.CallScreeningService
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import com.darkline.phone.data.PortableBackupRecovery
import com.darkline.phone.diagnostics.DiagnosticEvent as DE
import com.darkline.phone.diagnostics.DiagnosticStage as DS
import com.darkline.phone.diagnostics.DiagnosticOutcome as DO
import com.darkline.phone.diagnostics.DiagnosticReason as DR
import com.darkline.phone.diagnostics.DiagnosticRuntime
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Only local I/O is considered when deciding whether to ring. Respond to Telecom once.
 * Keep the application budget well below Android's five-second deadline.
 */
class DarkLineScreeningService : CallScreeningService() {
    private val main = Handler(Looper.getMainLooper())

    override fun onScreenCall(callDetails: Call.Details) {
        if (callDetails.callDirection != Call.Details.DIRECTION_INCOMING) return
        val receivedAt = Instant.now()
        val startedMs = SystemClock.elapsedRealtime()
        val diagnostic = DiagnosticRuntime.operation(DE.SCREENING).also { it.mark(DS.REQUEST, DO.BEGIN) }
        val hidden = callDetails.handlePresentation == TelecomManager.PRESENTATION_RESTRICTED
        // Unknown/non-allowed presentation is not evidence that the number may be examined.
        // Only explicit RESTRICTED is eligible for a user-authored hidden-number rule.
        val rawNumber = callDetails.handle?.takeIf {
            callDetails.handlePresentation == TelecomManager.PRESENTATION_ALLOWED && it.scheme == PhoneAccount.SCHEME_TEL
        }?.schemeSpecificPart
        val finished = AtomicBoolean(false)
        val cancellation = CancellationSignal()
        val recovery = ScreeningRecoveryGuard(
            PortableBackupRecovery::epoch,
            { PortableBackupRecovery.hasPending(applicationContext) },
        )

        fun finish(proposed: ScreeningEvent, snapshotEpoch: Long? = null, policyEpoch: Long? = null) {
            if (!finished.compareAndSet(false, true)) return
            val elapsed = SystemClock.elapsedRealtime() - startedMs
            val event = when {
                elapsed >= RESPONSE_BUDGET_MS -> ScreeningEvent(receivedAt, null, ScreeningDecision(reason = ScreeningReason.TIMEOUT))
                proposed.decision.action != ScreeningAction.ALLOW && runCatching {
                    applicationContext.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_CALL_SCREENING) != true
                }.getOrDefault(true) -> ScreeningEvent(receivedAt, null, ScreeningDecision(reason = ScreeningReason.PLATFORM))
                policyEpoch != null && !ScreeningStore.isPolicyCurrent(policyEpoch) ->
                    ScreeningEvent(receivedAt, null, ScreeningDecision(reason = ScreeningReason.ERROR))
                else -> recovery.finalEvent(proposed, snapshotEpoch)
            }
            // Only the final, policy-revalidated decision category is exposed. No rule, number,
            // account, contact relationship, mask, or provider payload enters the breadcrumb ring.
            val reason = when (event.decision.reason) {
                ScreeningReason.TIMEOUT -> DR.TIMEOUT
                ScreeningReason.PLATFORM -> DR.NOT_AVAILABLE
                ScreeningReason.ERROR, ScreeningReason.FACT_UNAVAILABLE -> DR.UNKNOWN
                else -> null
            }
            when (event.decision.action) {
                ScreeningAction.ALLOW -> diagnostic.mark(DS.EVALUATE, DO.OK, reason = reason)
                ScreeningAction.REJECT -> diagnostic.mark(DS.EVALUATE, DO.BLOCKED, reason = reason)
                ScreeningAction.SILENCE -> diagnostic.mark(DS.ALERT, DO.BLOCKED, reason = reason)
            }
            val submitted = try {
                respondToCall(callDetails, event.decision.toPlatformResponse())
                ScreeningResponse.SUBMITTED
            } catch (_: RuntimeException) {
                // A proposed action was NOT submitted. Never claim an operator applied it.
                ScreeningResponse.FAILED
            }
            diagnostic.mark(DS.DISPATCH, if (submitted == ScreeningResponse.SUBMITTED) DO.OK else DO.FAILED,
                reason = if (submitted == ScreeningResponse.FAILED) DR.DENIED else null)
            // respondToCall returns no confirmed network or handset outcome.
            if (submitted == ScreeningResponse.SUBMITTED) diagnostic.mark(DS.RESULT, DO.UNKNOWN)
            val latency = when {
                elapsed >= RESPONSE_BUDGET_MS -> ScreeningLatency.TIMEOUT
                elapsed >= 1000 -> ScreeningLatency.NEAR_BUDGET
                elapsed >= 500 -> ScreeningLatency.NORMAL
                else -> ScreeningLatency.FAST
            }
            try {
                auditExecutor.execute {
                    runCatching {
                        ScreeningStore.append(applicationContext, event.copy(
                            decisionId = UUID.randomUUID().toString(), response = submitted, latency = latency,
                        ))
                    }
                }
            } catch (_: RejectedExecutionException) {
                // Losing an audit entry is safer than delaying an incoming phone call.
            }
        }

        val fallback = Runnable {
            finish(ScreeningEvent(receivedAt, null, ScreeningDecision(reason = ScreeningReason.TIMEOUT)))
            // A remote provider may take time to cancel; never wait for cancellation before responding.
            try {
                auditExecutor.execute { runCatching { cancellation.cancel() } }
            } catch (_: RejectedExecutionException) {
                // The bounded worker queue and main-thread response still protect Telecom.
            }
        }

        main.postDelayed(fallback, RESPONSE_BUDGET_MS)
        try {
            screeningExecutor.execute {
                if (finished.get()) return@execute
                var snapshotEpoch: Long? = null
                var policyEpoch: Long? = null
                val event = runCatching {
                    // A stale service binding after losing its role must not reject a call.
                    if (applicationContext.getSystemService(RoleManager::class.java)
                            ?.isRoleHeld(RoleManager.ROLE_CALL_SCREENING) != true) {
                        return@runCatching ScreeningEvent(receivedAt, null, ScreeningDecision(reason = ScreeningReason.PLATFORM))
                    }
                    val normalized = ScreeningPlatform.normalize(applicationContext, rawNumber)
                    val compact = rawNumber?.let(RuleEngine::compactNumber)
                    val emergency = callDetails.hasProperty(Call.Details.PROPERTY_EMERGENCY_CALLBACK_MODE) ||
                        ScreeningPlatform.protectNumber(applicationContext, compact)
                    if (emergency) {
                        ScreeningEvent(receivedAt, null, ScreeningDecision(reason = ScreeningReason.EMERGENCY))
                    } else {
                        // Telecom may start this process before an Activity recovers an interrupted
                        // backup restore. Never let partially imported rules block a call.
                        val capturedEpoch = recovery.capture()
                            ?: return@runCatching ScreeningEvent(receivedAt, null, ScreeningDecision(reason = ScreeningReason.ERROR))
                        snapshotEpoch = capturedEpoch
                        val database = readScreeningSnapshot(applicationContext, recovery, capturedEpoch)
                            ?: return@runCatching ScreeningEvent(receivedAt, null, ScreeningDecision(reason = ScreeningReason.ERROR))
                        policyEpoch = database.policyEpoch
                        val actualAccount = callDetails.accountHandle?.let(ScreeningPlatform::accountKey)
                        if (ScreeningStore.isPaused(applicationContext, database.pause)) {
                            return@runCatching ScreeningEvent(receivedAt, normalized,
                                ScreeningDecision(reason = ScreeningReason.PAUSED),
                                policyRevision = database.policyRevision,
                                accountKnown = actualAccount != null)
                        }
                        val useContacts = database.rules.any { it.enabled && it.target in CONTACT_TARGETS }
                        val contact = if (useContacts && rawNumber != null && normalized != null) {
                            ScreeningPlatform.contactStatus(applicationContext, rawNumber, cancellation)
                        } else ContactStatus.UNAVAILABLE
                        val facts = CallFacts(
                            number = normalized,
                            hidden = hidden,
                            contact = contact,
                            // Normally not provided by screening; do not infer SIM from a caller number.
                            accountKey = actualAccount,
                            receivedAt = receivedAt,
                        )
                        val observed = normalized?.let { number ->
                            database.events.count { it.number == number && it.at <= receivedAt }
                        }
                        ScreeningEvent(receivedAt, normalized, RuleEngine.evaluate(
                            facts, database.rules, database.events, ZoneId.systemDefault(),
                        ), policyRevision = database.policyRevision,
                            contactStatus = contact, accountKnown = actualAccount != null,
                            priorObserved = observed)
                    }
                }.getOrElse { ScreeningEvent(receivedAt, null, ScreeningDecision(reason = ScreeningReason.ERROR)) }
                main.post {
                    main.removeCallbacks(fallback)
                    finish(event, snapshotEpoch, policyEpoch)
                }
            }
        } catch (_: RejectedExecutionException) {
            main.removeCallbacks(fallback)
            finish(ScreeningEvent(receivedAt, null, ScreeningDecision(reason = ScreeningReason.ERROR)))
        }
    }

    companion object {
        private const val RESPONSE_BUDGET_MS = 2_000L
        private val CONTACT_TARGETS = setOf(ScreeningTarget.CONTACT, ScreeningTarget.NOT_CONTACT)
        private val screeningExecutor = workerPool("DarkLine-screening", 2, 8)
        private val auditExecutor = workerPool("DarkLine-screening-audit", 1, 16)

        private fun workerPool(prefix: String, threads: Int, queue: Int) = ThreadPoolExecutor(
            threads, threads, 30, TimeUnit.SECONDS, ArrayBlockingQueue(queue),
            ThreadFactory { r -> Thread(r, prefix).apply { isDaemon = true } },
            ThreadPoolExecutor.AbortPolicy(),
        ).apply { allowCoreThreadTimeOut(true) }
    }
}

/** Only a complete authenticated snapshot within the same recovery epoch is usable. */
internal fun readScreeningSnapshot(
    context: Context,
    recovery: ScreeningRecoveryGuard,
    epoch: Long,
): ScreeningStore.Snapshot? = runCatching {
    if (!recovery.isCurrent(epoch)) return null
    val snapshot = ScreeningStore.snapshot(context, includeLabels = false)
    if (recovery.isCurrent(epoch)) snapshot else null
}.getOrNull()

/** Exact Telecom response used by the service, also exercised on Android API 29+. */
internal fun ScreeningDecision.toPlatformResponse(): CallScreeningService.CallResponse =
    CallScreeningService.CallResponse.Builder().apply {
        when (action) {
            ScreeningAction.ALLOW -> Unit
            ScreeningAction.SILENCE -> setSilenceCall(true)
            ScreeningAction.REJECT -> {
                setDisallowCall(true)
                setRejectCall(true)
                setSkipCallLog(false)
                // Actually disallowed calls remain BLOCKED_TYPE in system history/local audit,
                // but must not generate a misleading missed-call notification. SILENCE/ALLOW
                // do not enter this branch and retain ordinary missed-call behavior.
                setSkipNotification(true)
            }
        }
    }.build()

internal object ScreeningPlatform {
    fun normalize(context: Context, input: String?): String? {
        val compact = input?.let(RuleEngine::compactNumber) ?: return null
        if (compact.startsWith("+")) return compact
        val tm = context.getSystemService(TelephonyManager::class.java)
        val region = sequenceOf(
            runCatching { tm?.networkCountryIso }.getOrNull(),
            runCatching { tm?.simCountryIso }.getOrNull(),
            Locale.getDefault().country,
        ).filterNotNull().firstOrNull { it.length == 2 }?.uppercase(Locale.ROOT)
        return region?.let { runCatching { PhoneNumberUtils.formatNumberToE164(compact, it) }.getOrNull() } ?: compact
    }

    fun protectNumber(context: Context, number: String?): Boolean {
        if (number == null) return false
        // Don't reject a short service number even if the modem or emergency database is absent.
        if (number.count(Char::isDigit) <= 6) return true
        return runCatching {
            context.getSystemService(TelephonyManager::class.java)?.isEmergencyNumber(number) ?: true
        }.getOrDefault(true)
    }

    fun accountKey(handle: PhoneAccountHandle): String =
        handle.componentName.flattenToShortString() + "/" + handle.id

    fun contactStatus(context: Context, input: String, cancellation: CancellationSignal): ContactStatus {
        if (context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return ContactStatus.UNAVAILABLE
        }
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(input))
        return runCatching {
            context.contentResolver.query(
                uri, arrayOf(ContactsContract.PhoneLookup._ID), null, null, null, cancellation,
            )?.use { if (it.moveToFirst()) ContactStatus.KNOWN else ContactStatus.ABSENT }
                ?: ContactStatus.UNAVAILABLE
        }.getOrDefault(ContactStatus.UNAVAILABLE)
    }
}

internal const val TWILIO_CNAM = "Twilio CNAM"

data class ProviderCallerLabel(val name: String, val source: String, val lookedUpAt: Instant)

/** Local-only label lookups. All methods perform I/O; call on a worker thread. */
object CallerLabels {
    private fun recovery(context: Context) = ScreeningRecoveryGuard(
        PortableBackupRecovery::epoch, { PortableBackupRecovery.hasPending(context) },
    )

    fun all(context: Context): Map<String, String> = runCatching {
        val guard = recovery(context)
        val epoch = guard.capture() ?: return emptyMap()
        val labels = ScreeningStore.allLabels(context)
        if (guard.isCurrent(epoch)) labels else emptyMap()
    }.getOrDefault(emptyMap())

    fun lookup(context: Context, rawNumber: String): String? = runCatching {
        val guard = recovery(context)
        val epoch = guard.capture() ?: return null
        val normalized = ScreeningPlatform.normalize(context, rawNumber) ?: return null
        val label = ScreeningStore.lookupLabel(context, normalized)
        if (guard.isCurrent(epoch)) label else null
    }.getOrNull()

    fun lookupProvider(context: Context, rawNumber: String): ProviderCallerLabel? = runCatching {
        val normalized = ScreeningPlatform.normalize(context, rawNumber) ?: return null
        ScreeningStore.providerLabel(context, normalized)
    }.getOrNull()
}
