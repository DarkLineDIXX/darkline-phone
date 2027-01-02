// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.diagnostics

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.IdentityHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.io.OutputStream

internal enum class ReportOrigin { MANUAL, SHAKE, CRASH, HANDLED_ERROR }
internal enum class DiagnosticEvent {
    APP_START, MAIN_STARTUP, HOME_LIFECYCLE, CALL_UI_LIFECYCLE, UPDATE_UI_LIFECYCLE, REPORT_LIFECYCLE,
    ROLE_DIALER, ROLE_SCREENING, PERMISSION_CALL_PHONE, PERMISSION_PHONE_STATE, PERMISSION_CALL_LOG,
    PERMISSION_READ_CONTACTS, PERMISSION_WRITE_CONTACTS, PERMISSION_NOTIFICATION, PERMISSION_FULL_SCREEN,
    PERMISSION_MICROPHONE, PERMISSION_CAMERA, PROCESS_EXIT,
    UI_EXPORT_FAILURE, UI_QUICK_FAILURE, UI_CALL_UNAVAILABLE, CONTACT_UPDATE, CONTACT_SOCIAL_OPEN, CONTACT_EMAIL_OPEN,
    HOME, CARRIER_CALL_UI, SIP_CALL_UI, UPDATE_UI, REPORT_OPEN, CRASH, HANDLED_ERROR,
    NOISE_REFERENCE_PLAYBACK, NOISE_MIC_CAPTURE, NOISE_CAPTURE_PLAYBACK, ARCHIVE_PLAYBACK,
    CALL_LIFECYCLE, CALL_COMMAND, CALL_MERGE, CALL_NOTIFICATION, CALL_PROXIMITY,
    CALL_INCOMING, CALL_OUTGOING, CALL_CONNECTED, CALL_ENDED,
    CALL_ANSWER, CALL_REJECT, CALL_END, CALL_HOLD, CALL_RESUME, CALL_MUTE, CALL_AUDIO_ROUTE,
    CALL_DTMF, CALL_QUICK_REPLY, CALL_ADD, CALL_SWITCH, CALL_SILENCE,
    NOTIFICATION_POST, NOTIFICATION_CANCEL, FULL_SCREEN_REQUEST,
    NFC_SHARE, NFC_READ, DEBUG_SIMULATION, DEBUG_TIMER, DEBUG_INCOMING, DEBUG_ANSWER,
    DEBUG_REJECT, DEBUG_END, DEBUG_MISSED, DEBUG_REMOTE_END, DEBUG_SOUND,
    UPDATE_CHECK, UPDATE_DOWNLOAD, UPDATE_VERIFY, UPDATE_PREPARE_INSTALL,
    CONTACT_SAVE, CONTACT_ORGANIZATION, CONTACT_WEBSITE, CONTACT_OPTIONAL_GROUP,
    SETTINGS_ACTION, PROVIDER_HANDOFF, PROVIDER_CALL, PROVIDER_CHAT, PROVIDER_VIDEO, PROVIDER_OPEN_APP, SCREENING,
}
internal enum class DiagnosticStage {
    REQUEST, SAFETY, SOURCE, OPEN, WRITE, START, ROUTE, PROGRESS, PAUSE, RESUME,
    COMPLETE, CANCEL, RELEASE, SNAPSHOT, DISPATCH, RESULT,
    CREATE, CONTENT, STOP, DESTROY,
    EVALUATE, POST, CLEAR, FULL_SCREEN, ALERT, TRANSITION, CHECK, VERIFY, INSTALL,
}
internal enum class DiagnosticOutcome { BEGIN, OK, FAILED, BLOCKED, CANCELLED, IN_PROGRESS, UNKNOWN }
internal enum class DiagnosticReason {
    NOT_AVAILABLE, PERMISSION, LOCKED, BACKGROUND, REAL_CALL, COMMUNICATION_MODE, UNSUPPORTED,
    STALE_TARGET, DENIED, TIMEOUT, INIT_FAILED, WRITE_FAILED, START_FAILED, IO_FAILED,
    AUDIO_FOCUS_LOST, AUDIO_FOCUS_DENIED, MUTED_VOLUME, UNKNOWN, USER_CANCELLED,
    ROLE_MISSING, FSI_DISABLED, NOTIFICATION_PERMISSION, CHANNEL_DISABLED, DND, NO_SENSOR,
    CANCELLED_BY_SYSTEM, BUSY, INCOMPATIBLE, INTEGRITY_FAILED,
    EXIT_ANR, EXIT_NATIVE_CRASH, EXIT_JAVA_CRASH, EXIT_LOW_MEMORY, EXIT_PERMISSION_CHANGE,
    EXIT_USER_REQUESTED, EXIT_OTHER,
}
internal enum class DiagnosticRoute { SPEAKER, EARPIECE, WIRED, BLUETOOTH, USB, OTHER, UNKNOWN }
internal enum class DiagnosticVolume { MUTED, NONZERO, UNKNOWN }
internal enum class DiagnosticSource { REFERENCE_RU, REFERENCE_EN, SYNTHETIC, MICROPHONE, LOCAL_ARCHIVE }
internal data class Breadcrumb(
    val event: DiagnosticEvent,
    val time: Long,
    val sequence: Int? = null,
    val operation: Int? = null,
    val elapsedMs: Long? = null,
    val stage: DiagnosticStage? = null,
    val outcome: DiagnosticOutcome? = null,
    val reason: DiagnosticReason? = null,
    val route: DiagnosticRoute? = null,
    val volume: DiagnosticVolume? = null,
    val source: DiagnosticSource? = null,
    val count: Int? = null,
    val capability: Boolean? = null,
    val failure: SafeFailure? = null,
)
internal data class SafeFrame(val component: String, val method: String?, val line: Int?)
internal data class SafeFailure(val kind: String, val frames: List<SafeFrame>)
internal data class CrashRecord(val id: String, val time: Long, val onMainThread: Boolean,
                                val failures: List<SafeFailure>, val events: List<Breadcrumb>)

/**
 * The collector accepts only typed, enumerated fields. It never reads Logcat, exception
 * messages, Intent data, contact/call providers, user prefs, phone identities, or network URLs.
 */
internal object DiagnosticPrivacy {
    // Public, dedicated DarkLine support mailbox approved by the project owner.
    const val DEFAULT_SUPPORT_EMAIL = "report_darklinedixx@outlook.com"
    // The same ring may appear in both a crash marker and a current report. Bound
    // both copies to retain space for the exact formatted JSON and the other fields.
    const val MAX_EVENTS = 128
    const val MAX_CRASH_EVENTS = 48
    const val MAX_OPERATION_MS = 600_000L
    const val MAX_EVENT_COUNT = 4096
    const val MAX_FAILURES = 6
    const val MAX_FRAMES = 20
    const val MAX_TEXT_BYTES = 96 * 1024
    const val MAX_SCREENSHOT_BYTES = 7 * 1024 * 1024
    private val knownExceptions = setOf(
        "ArithmeticException", "IllegalArgumentException", "IllegalStateException", "NullPointerException",
        "IndexOutOfBoundsException", "ArrayIndexOutOfBoundsException", "SecurityException",
        "IOException", "FileNotFoundException", "SocketException", "SocketTimeoutException",
        "RuntimeException", "UnsupportedOperationException", "IllegalAccessException",
        "OutOfMemoryError", "StackOverflowError", "LinkageError", "AssertionError", "CancellationException",
        "VerifyError", "NoClassDefFoundError", "ClassNotFoundException", "ExceptionInInitializerError",
        "ClassCastException", "NoSuchMethodError", "NoSuchFieldError", "IncompatibleClassChangeError",
        "UnsatisfiedLinkError", "AbstractMethodError", "IllegalMonitorStateException", "InterruptedException",
        "OperationApplicationException", "DeadObjectException", "DeadSystemException", "RemoteException",
        "TransactionTooLargeException", "BadParcelableException", "SQLiteException", "SQLiteConstraintException",
        "SQLiteDiskIOException", "SQLiteFullException", "SQLiteDatabaseLockedException", "ActivityNotFoundException",
        "ForegroundServiceStartNotAllowedException", "WindowManagerBadTokenException", "BadTokenException",
        "TagLostException", "FormatException", "MalformedInputException", "TimeoutException", "RemoteServiceException",
    )
    private val appSources = mapOf(
        "data" to setOf("BackupCipher", "BackupRecoveryApplication", "BackupSettings", "BackupStreamCipher", "PhoneBackup", "PortableBackupRecovery"),
        "media" to setOf("AnnouncementPrivacy", "ArchivePolicy", "ArchiveRetentionScheduler", "ArchiveRetentionJob", "EncryptedRecordingReader", "GreetingRecorder", "GreetingWav", "IncomingMedia", "MediaPreferences", "MediaRules", "MediaSecretStore", "PhoneSettings", "PortableArchivePolicy", "PortableArchiveSession", "PortableDedupCache", "RecordingArchive", "RecordingEntry", "RestoreEpochPolicy", "SignalPreview", "NoisePreviewScreen", "LocalPreviewPlayback", "PreviewAudioFocus", "VoiceReference"),
        "screening" to setOf("DarkLineScreeningService", "RawPreferenceRollback", "RuleEngine", "RulePreview", "ScreeningRecoveryGuard", "ScreeningSettings", "ScreeningStore", "TwilioLookup", "TwilioLookupScreen"),
        "sip" to setOf("SipActionGuard", "SipActions", "SipAddress", "SipPcm", "SipService", "SipCallActivity", "SipSettings", "SipVault"),
        "telecom" to setOf("CallNotices", "CallActionReceiver", "CallerCard", "CarrierVideo", "DarkLineInCallService", "DialString", "DialerTelecom", "GestureGate", "InCallActivity", "IncomingGestures", "Session", "CallProximityController", "PrismCallScreen"),
        "contactdetail" to setOf("ContactData", "ContactDraftPolicy", "InternalContactEditor", "ContactRepository", "ContactEditor", "ContactQuickActions", "ContactQuickActionDispatcher", "ContactQuickLinkPolicy", "ContactPortrait"),
        "quickreply" to setOf("QuickReply", "QuickReplyStore", "QuickReplyScreen"),
        "ui" to setOf("DialerData", "DialerQuery", "HistoryExport", "MainActivity", "PhoneHome", "PhonePanels", "PhoneUi", "QuickBlock", "SpeedDialStore"),
        "update" to setOf("UpdateClient", "UpdatePolicy", "UpdateScheduler", "UpdateCheckJob", "UpdateSettings", "UpdateActivity"),
        "debug" to setOf("DebugLabScreen", "DebugLabModel", "DebugLabBackground"),
        "businesscard" to setOf("BusinessCardScreen", "CardNfc", "CardNfcSession", "BusinessCardNfcService", "PersonalCardForeground", "CardStorage", "BusinessCard"),
        "integrations" to setOf("ProviderCalls"),
        "diagnostics" to setOf("DiagnosticModel", "DiagnosticRuntime", "DiagnosticCache", "DiagnosticExports", "DiagnosticsActivity", "DiagnosticPrivacy", "DiagnosticCrashStore", "DiagnosticJournal", "DiagnosticJournalStore", "DiagnosticImages", "ForegroundDiagnostics", "DiagnosticsCollector", "DiagnosticZip"),
    )
    private val staticMethods = setOf("onCreate", "onStart", "onResume", "onPause", "onDestroy",
        "onStartCommand", "onBind", "onScreenCall", "onCallAdded", "onCallRemoved",
        "onNewIntent", "onReceive", "onStop", "onDeactivated", "processCommandApdu", "startSend", "startRead", "stop", "create", "update", "appendExtra", "appendCreatedPhoto", "invoke", "invokeSuspend", "run", "<init>", "<clinit>")

    private val suspiciousDigits = Regex("[0-9]{7,}")
    private val safeHardware = Regex("""[A-Za-z0-9][A-Za-z0-9 ._()/\-]{0,63}""")
    // Android uses the ICU regex engine, which need not support JVM inline flags.
    // Compile optional text masking lazily; if a future platform rejects a pattern,
    // suppress the description instead of failing the collector or leaking raw input.
    private val privatePatterns: List<Regex>? by lazy {
        runCatching {
            listOf(
                Regex("""(?<![\p{L}\p{N}_])(?:password|passphrase|passwd|pass|pwd|secret|token|authorization|bearer|api[_ -]?key|пароль|секрет|токен)(?![\p{L}\p{N}_])(?:\s*[:=]\s*|\s+(?:is|это)\s+|\s+)(?:"[^"\n]*"|'[^'\n]*'|[^\s;,\n]+)""", RegexOption.IGNORE_CASE),
                Regex("""\b[A-Z0-9._%+-]+@[A-Z0-9.-]+\.[A-Z]{2,}\b""", RegexOption.IGNORE_CASE),
                Regex("""\b(?:https?://|sips?:|tel:|mailto:|file:|content:)\S+""", RegexOption.IGNORE_CASE),
                Regex("""(?<!\w)\+?(?:\d[().\s-]?){6,}\d(?!\w)"""),
                Regex("""(?<!\w)(?:\d{1,3}\.){3}\d{1,3}(?!\w)"""),
                Regex("""\b[A-Za-z0-9_/-]{32,}={0,2}\b"""),
            )
        }.getOrNull()
    }
    private val recipient = Regex("""[A-Za-z0-9.!#$%&'*+/=?^_{}|~-]{1,64}@[A-Za-z0-9](?:[A-Za-z0-9-]{0,62}[A-Za-z0-9])?(?:\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,62}[A-Za-z0-9])?)+""")
    private val frameBuckets = setOf("android", "androidx", "kotlin", "java", "linphone", "other", "darkline") + appSources.keys.map { "darkline." + it }
    val abis = setOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64", "riscv64")

    /** Device metadata is supplied by the OS, never a user-authored device name. */
    fun hardware(raw: String?): String = raw?.takeIf {
        safeHardware.matches(it) && !suspiciousDigits.containsMatchIn(it)
    } ?: "unknown"

    fun supportAddress(raw: String): String? = raw.trim().takeIf {
        it.length <= 254 && recipient.matches(it) &&
            !it.substringBefore('@').startsWith('.') && !it.substringBefore('@').endsWith('.') &&
            !it.contains("..")
    }

    /** No stored preference means the public default; a cleared/invalid override stays blank. */
    fun effectiveSupportRecipient(stored: String?): String =
        supportAddress(stored ?: DEFAULT_SUPPORT_EMAIL).orEmpty()

    /** Only explicit, optional user text. Show exactly this output to the author for review.
     * Pattern redaction is best-effort; arbitrary names/text cannot be reliably identified. */
    fun redactDescription(raw: String): String {
        var result = raw.take(2000).filter { it == '\n' || it == '\t' || !it.isISOControl() }
        val patterns = privatePatterns ?: return if (result.isBlank()) "" else "[redacted]"
        return runCatching {
            for (pattern in patterns) result = pattern.replace(result, "[redacted]")
            result.take(2000).trim()
        }.getOrElse { if (raw.isBlank()) "" else "[redacted]" }
    }

    fun safeId(raw: String): String? = runCatching { UUID.fromString(raw).toString() }
        .getOrNull()?.takeIf { it == raw && raw.length == 36 }
    fun time(raw: Long) = raw.coerceIn(0L, 4102444800000L)

    fun frame(className: String, method: String?, line: Int?): SafeFrame {
        if (className.startsWith("com.darkline.phone.") && className.length <= 180) {
            val parts = className.removePrefix("com.darkline.phone.").split('.')
            val module = parts.firstOrNull()
            if (module != null && module in appSources) {
                val source = parts.getOrNull(1)?.substringBefore('$')?.removeSuffix("Kt")
                if (source != null && source in appSources.getValue(module)) {
                    return SafeFrame("com.darkline.phone." + module + "." + source,
                        method?.takeIf { it in staticMethods }, line?.takeIf { it in 1..100_000 })
                }
                return SafeFrame("darkline." + module, null, null)
            }
            return SafeFrame("darkline", null, null)
        }
        val component = when {
            className in frameBuckets -> className
            className.startsWith("android.") || className.startsWith("com.android.") -> "android"
            className.startsWith("androidx.") -> "androidx"
            className.startsWith("kotlin.") || className.startsWith("kotlinx.") -> "kotlin"
            className.startsWith("java.") || className.startsWith("javax.") -> "java"
            className.startsWith("org.linphone.") -> "linphone"
            else -> "other"
        }
        return SafeFrame(component, null, null)
    }

    fun exceptionKind(name: String): String = name.takeIf { it in knownExceptions } ?: "Other"
    fun failureChain(error: Throwable): List<SafeFailure> {
        var item: Throwable? = error
        val visited = IdentityHashMap<Throwable, Boolean>()
        val result = ArrayList<SafeFailure>()
        while (item != null && result.size < MAX_FAILURES && visited.put(item, true) == null) {
            val current = item
            val frames = current.stackTrace.take(MAX_FRAMES).map {
                frame(it.className, it.methodName, it.lineNumber)
            }
            result += SafeFailure(exceptionKind(current.javaClass.simpleName), frames)
            item = current.cause
        }
        return result
    }

    private fun eventJson(event: Breadcrumb) = JSONObject().put("event", event.event.name)
        .put("time_unix_ms", time(event.time)).apply {
            event.sequence?.takeIf { it > 0 }?.let { put("sequence", it) }
            event.operation?.takeIf { it > 0 }?.let { put("operation", it) }
            event.elapsedMs?.takeIf { it in 0L..MAX_OPERATION_MS }?.let { put("elapsed_ms", it) }
            event.stage?.let { put("stage", it.name) }
            event.outcome?.let { put("outcome", it.name) }
            event.reason?.let { put("reason", it.name) }
            event.route?.let { put("route", it.name) }
            event.volume?.let { put("volume", it.name) }
            event.source?.let { put("source", it.name) }
            event.count?.takeIf { it in 0..MAX_EVENT_COUNT }?.let { put("count", it) }
            event.capability?.let { put("capability", it) }
            event.failure?.let { put("failure", failureJson(it, 1)) }
        }

    fun compactFailure(error: Throwable): SafeFailure? = runCatching {
        // No source text, arbitrary class names, thread or exception messages.
        val chain = failureChain(error)
        val first = chain.firstOrNull() ?: return@runCatching null
        val frame = chain.flatMap { it.frames }.firstOrNull { it.component.startsWith("com.darkline.phone.") }
            ?: first.frames.firstOrNull()
        SafeFailure(first.kind, listOfNotNull(frame))
    }.getOrNull()

    // Persisted data is untrusted. Only fixed enum symbols and actual bounded numeric /
    // boolean values survive. In particular optInt/optLong coercion of strings isn't used.
    private inline fun <reified T : Enum<T>> enumField(obj: JSONObject, field: String): T? =
        (obj.opt(field) as? String)?.let { raw -> enumValues<T>().firstOrNull { it.name == raw } }
    private fun intField(obj: JSONObject, field: String, range: IntRange): Int? =
        (obj.opt(field) as? Number)?.let { value ->
            val n = value.toLong()
            n.takeIf { value.toDouble() == n.toDouble() && n in range.first.toLong()..range.last.toLong() }?.toInt()
        }
    private fun longField(obj: JSONObject, field: String, range: LongRange): Long? =
        (obj.opt(field) as? Number)?.let { value ->
            val n = value.toLong()
            n.takeIf { value.toDouble() == n.toDouble() && n in range }
        }
    fun eventArray(events: List<Breadcrumb>, maxEvents: Int = MAX_EVENTS) = JSONArray(
        events.takeLast(maxEvents.coerceIn(0, MAX_EVENTS)).map(::eventJson))
    private fun frameJson(value: SafeFrame): JSONObject {
        val normalized = frame(value.component, value.method, value.line)
        return JSONObject().put("component", normalized.component).apply {
            normalized.method?.let { put("method", it) }
            normalized.line?.let { put("line", it) }
        }
    }

    private fun failureJson(failure: SafeFailure, maxFrames: Int) = JSONObject()
        .put("kind", exceptionKind(failure.kind))
        .put("frames", JSONArray(failure.frames.take(maxFrames).map(::frameJson)))

    private fun parseFailure(f: JSONObject, maxFrames: Int): SafeFailure {
        val frames = f.optJSONArray("frames") ?: JSONArray()
        return SafeFailure(exceptionKind(f.optString("kind")),
            (0 until minOf(frames.length(), maxFrames)).mapNotNull { j ->
                val fr = frames.optJSONObject(j) ?: return@mapNotNull null
                frame(fr.optString("component"), fr.optString("method").takeIf { it.isNotEmpty() },
                    intField(fr, "line", 1..100_000))
            })
    }

    fun parseEvents(events: JSONArray, maxEvents: Int = MAX_EVENTS): List<Breadcrumb> {
        return (maxOf(0, events.length() - maxEvents.coerceIn(0, MAX_EVENTS)) until events.length()).mapNotNull { i ->
            val e = events.optJSONObject(i) ?: return@mapNotNull null
            val kind = enumField<DiagnosticEvent>(e, "event") ?: return@mapNotNull null
            val eventTime = longField(e, "time_unix_ms", 0L..4102444800000L) ?: 0L
            Breadcrumb(kind, eventTime, intField(e, "sequence", 1..Int.MAX_VALUE),
                intField(e, "operation", 1..Int.MAX_VALUE), longField(e, "elapsed_ms", 0L..MAX_OPERATION_MS),
                enumField<DiagnosticStage>(e, "stage"), enumField<DiagnosticOutcome>(e, "outcome"),
                enumField<DiagnosticReason>(e, "reason"), enumField<DiagnosticRoute>(e, "route"),
                enumField<DiagnosticVolume>(e, "volume"), enumField<DiagnosticSource>(e, "source"),
                intField(e, "count", 0..MAX_EVENT_COUNT), e.opt("capability") as? Boolean,
                e.optJSONObject("failure")?.let { parseFailure(it, 1) })
        }
    }

    /** Keep newest evidence and the fatal cause chain intact even when every event has
     * a failure frame. Leave room for the exact user-reviewed description and metadata. */
    fun boundedReport(report: JSONObject): JSONObject {
        val budget = MAX_TEXT_BYTES - 12288
        fun size() = report.toString(2).toByteArray(Charsets.UTF_8).size
        fun trim(owner: JSONObject, field: String): Boolean {
            val source = owner.optJSONArray(field) ?: return false
            if (source.length() <= 1) return false
            val skip = minOf(8, source.length() - 1)
            val remaining = JSONArray()
            for (i in skip until source.length()) remaining.put(source.get(i))
            owner.put(field, remaining)
            return true
        }
        while (size() > budget) {
            if (!trim(report, "previous_session_events") && !trim(report, "events") &&
                !(report.optJSONObject("crash")?.let { trim(it, "events") } ?: false)) break
            report.put("trace_truncated", true)
        }
        require(size() <= budget)
        return report
    }

    fun crashJson(crash: CrashRecord) = JSONObject()
        .put("crash_id", requireNotNull(safeId(crash.id)))
        .put("time_unix_ms", time(crash.time))
        .put("main_thread", crash.onMainThread)
        .put("failures", JSONArray(crash.failures.take(MAX_FAILURES).map { failureJson(it, MAX_FRAMES) }))
        .put("events", eventArray(crash.events, MAX_CRASH_EVENTS))

    /** Corrupt or unexpected persisted strings are never copied through untouched. */
    fun parseCrash(raw: String): CrashRecord? = runCatching {
        require(raw.toByteArray(Charsets.UTF_8).size <= MAX_TEXT_BYTES)
        val obj = JSONObject(raw)
        val id = requireNotNull(safeId(obj.getString("crash_id")))
        val failuresArray = obj.getJSONArray("failures")
        val failures = (0 until minOf(failuresArray.length(), MAX_FAILURES)).map { i ->
            parseFailure(failuresArray.getJSONObject(i), MAX_FRAMES)
        }
        require(failures.isNotEmpty())
        val events = parseEvents(obj.optJSONArray("events") ?: JSONArray(), MAX_CRASH_EVENTS)
        CrashRecord(id, time(obj.getLong("time_unix_ms")), obj.getBoolean("main_thread"), failures, events)
    }.getOrNull()
}

/** Three deliberately separated strong peaks. The clock is elapsedRealtime, not wall clock. */
internal class ShakeDetector {
    private val peaks = ArrayDeque<Long>()
    private var above = false
    private var lastTrigger = -10_000L
    fun reset() { peaks.clear(); above = false }
    fun accept(g: Float, nowMs: Long): Boolean {
        if (!g.isFinite() || nowMs < 0 || nowMs < lastTrigger) { reset(); return false }
        if (g < 1.4f) { above = false; return false }
        if (above || g < 2.2f) return false
        above = true
        if (nowMs - lastTrigger < 4_000L) return false
        while (peaks.isNotEmpty() && nowMs - peaks.first() > 1500L) peaks.removeFirst()
        if (peaks.isNotEmpty() && nowMs - peaks.last() < 120L) return false
        peaks.addLast(nowMs)
        if (peaks.size < 3) return false
        peaks.clear()
        lastTrigger = nowMs
        return true
    }
}

internal object DiagnosticZip {
    /** ZIP entries are a fixed allowlist; no original paths, filenames, URI or metadata. */
    fun write(output: OutputStream, previewJson: String, screenshot: ByteArray?) {
        val report = previewJson.toByteArray(Charsets.UTF_8)
        require(report.size in 1..DiagnosticPrivacy.MAX_TEXT_BYTES)
        require(screenshot == null || screenshot.size in 1..DiagnosticPrivacy.MAX_SCREENSHOT_BYTES)
        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry("report.json"))
            zip.write(report)
            zip.closeEntry()
            if (screenshot != null) {
                zip.putNextEntry(ZipEntry("screenshot.png"))
                zip.write(screenshot)
                zip.closeEntry()
            }
        }
    }
}
