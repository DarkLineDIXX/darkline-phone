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
internal enum class DiagnosticEvent { HOME, CARRIER_CALL_UI, SIP_CALL_UI, UPDATE_UI, REPORT_OPEN, CRASH, HANDLED_ERROR }
internal data class Breadcrumb(val event: DiagnosticEvent, val time: Long)
internal data class SafeFrame(val component: String, val method: String?, val line: Int?)
internal data class SafeFailure(val kind: String, val frames: List<SafeFrame>)
internal data class CrashRecord(val id: String, val time: Long, val onMainThread: Boolean,
                                val failures: List<SafeFailure>, val events: List<Breadcrumb>)

/**
 * The collector accepts only typed, enumerated fields. It never reads Logcat, exception
 * messages, Intent data, contact/call providers, user prefs, phone identities, or network URLs.
 */
internal object DiagnosticPrivacy {
    const val MAX_EVENTS = 24
    const val MAX_FAILURES = 3
    const val MAX_FRAMES = 12
    const val MAX_TEXT_BYTES = 48 * 1024
    const val MAX_SCREENSHOT_BYTES = 7 * 1024 * 1024
    private val knownExceptions = setOf(
        "ArithmeticException", "IllegalArgumentException", "IllegalStateException", "NullPointerException",
        "IndexOutOfBoundsException", "ArrayIndexOutOfBoundsException", "SecurityException",
        "IOException", "FileNotFoundException", "SocketException", "SocketTimeoutException",
        "RuntimeException", "UnsupportedOperationException", "IllegalAccessException",
        "OutOfMemoryError", "StackOverflowError", "LinkageError", "AssertionError", "CancellationException",
    )
    private val appSources = mapOf(
        "data" to setOf("BackupCipher", "BackupRecoveryApplication", "BackupSettings", "BackupStreamCipher", "PhoneBackup", "PortableBackupRecovery"),
        "media" to setOf("AnnouncementPrivacy", "ArchivePolicy", "ArchiveRetentionScheduler", "ArchiveRetentionJob", "EncryptedRecordingReader", "GreetingRecorder", "GreetingWav", "IncomingMedia", "MediaPreferences", "MediaRules", "MediaSecretStore", "PhoneSettings", "PortableArchivePolicy", "PortableArchiveSession", "PortableDedupCache", "RecordingArchive", "RecordingEntry", "RestoreEpochPolicy", "SignalPreview"),
        "screening" to setOf("DarkLineScreeningService", "RawPreferenceRollback", "RuleEngine", "RulePreview", "ScreeningRecoveryGuard", "ScreeningSettings", "ScreeningStore", "TwilioLookup", "TwilioLookupScreen"),
        "sip" to setOf("SipActionGuard", "SipActions", "SipAddress", "SipPcm", "SipService", "SipCallActivity", "SipSettings", "SipVault"),
        "telecom" to setOf("CallNotices", "CallActionReceiver", "CallerCard", "CarrierVideo", "DarkLineInCallService", "DialString", "DialerTelecom", "GestureGate", "InCallActivity", "IncomingGestures", "Session"),
        "ui" to setOf("DialerData", "DialerQuery", "HistoryExport", "MainActivity", "PhoneHome", "PhonePanels", "PhoneUi", "QuickBlock", "SpeedDialStore"),
        "update" to setOf("UpdateClient", "UpdatePolicy", "UpdateScheduler", "UpdateCheckJob", "UpdateSettings", "UpdateActivity"),
        "diagnostics" to setOf("DiagnosticModel", "DiagnosticRuntime", "DiagnosticExports", "DiagnosticsActivity", "DiagnosticPrivacy", "DiagnosticCrashStore", "DiagnosticImages", "ForegroundDiagnostics", "DiagnosticsCollector", "DiagnosticZip"),
    )
    private val staticMethods = setOf("onCreate", "onStart", "onResume", "onPause", "onDestroy",
        "onStartCommand", "onBind", "onScreenCall", "onCallAdded", "onCallRemoved",
        "onNewIntent", "onReceive", "invoke", "invokeSuspend", "run", "<init>", "<clinit>")

    private val suspiciousDigits = Regex("[0-9]{7,}")
    private val safeHardware = Regex("""[A-Za-z0-9][A-Za-z0-9 ._()/\-]{0,63}""")
    private val privatePatterns = listOf(
        Regex("""(?iu)\b(?:password|passphrase|passwd|pass|pwd|secret|token|authorization|bearer|api[_ -]?key|пароль|секрет|токен)\s*[:=]?\s*\S+"""),
        Regex("""(?iu)\b[A-Z0-9._%+-]+@[A-Z0-9.-]+\.[A-Z]{2,}\b"""),
        Regex("""(?iu)\b(?:https?://|sips?:|tel:|mailto:|file:|content:)\S+"""),
        Regex("""(?<!\w)\+?(?:\d[().\s-]?){6,}\d(?!\w)"""),
        Regex("""(?<!\w)(?:\d{1,3}\.){3}\d{1,3}(?!\w)"""),
        Regex("""\b[A-Za-z0-9_/-]{32,}={0,2}\b"""),
    )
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

    /** Only explicit, optional user text. Show exactly this output to the author for review.
     * Pattern redaction is best-effort; arbitrary names/text cannot be reliably identified. */
    fun redactDescription(raw: String): String {
        var result = raw.take(2000).filter { it == '\n' || it == '\t' || !it.isISOControl() }
        for (pattern in privatePatterns) result = pattern.replace(result, "[redacted]")
        return result.take(2000).trim()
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
        .put("time_unix_ms", time(event.time))
    fun eventArray(events: List<Breadcrumb>) = JSONArray(
        events.takeLast(MAX_EVENTS).map(::eventJson))
    private fun frameJson(value: SafeFrame): JSONObject {
        val normalized = frame(value.component, value.method, value.line)
        return JSONObject().put("component", normalized.component).apply {
            normalized.method?.let { put("method", it) }
            normalized.line?.let { put("line", it) }
        }
    }

    fun crashJson(crash: CrashRecord) = JSONObject()
        .put("crash_id", requireNotNull(safeId(crash.id)))
        .put("time_unix_ms", time(crash.time))
        .put("main_thread", crash.onMainThread)
        .put("failures", JSONArray(crash.failures.take(MAX_FAILURES).map { failure ->
            JSONObject().put("kind", exceptionKind(failure.kind))
                .put("frames", JSONArray(failure.frames.take(MAX_FRAMES).map(::frameJson)))
        }))
        .put("events", eventArray(crash.events))

    /** Corrupt or unexpected persisted strings are never copied through untouched. */
    fun parseCrash(raw: String): CrashRecord? = runCatching {
        require(raw.toByteArray(Charsets.UTF_8).size <= MAX_TEXT_BYTES)
        val obj = JSONObject(raw)
        val id = requireNotNull(safeId(obj.getString("crash_id")))
        val failuresArray = obj.getJSONArray("failures")
        val failures = (0 until minOf(failuresArray.length(), MAX_FAILURES)).map { i ->
            val f = failuresArray.getJSONObject(i)
            val framesArray = f.getJSONArray("frames")
            SafeFailure(exceptionKind(f.optString("kind")), (0 until minOf(framesArray.length(), MAX_FRAMES)).map { j ->
                val fr = framesArray.getJSONObject(j)
                frame(fr.optString("component"), fr.optString("method").takeIf { it.isNotEmpty() },
                    fr.optInt("line").takeIf { it > 0 })
            })
        }
        require(failures.isNotEmpty())
        val eventsArray = obj.optJSONArray("events") ?: JSONArray()
        val events = (maxOf(0, eventsArray.length() - MAX_EVENTS) until eventsArray.length()).mapNotNull { i ->
            val e = eventsArray.optJSONObject(i) ?: return@mapNotNull null
            val kind = DiagnosticEvent.entries.firstOrNull { it.name == e.optString("event") }
                ?: return@mapNotNull null
            Breadcrumb(kind, time(e.optLong("time_unix_ms")))
        }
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
)?.removeSuffix("Kt")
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
        .put("time_unix_ms", time(event.time))
    fun eventArray(events: List<Breadcrumb>) = JSONArray(
        events.takeLast(MAX_EVENTS).map(::eventJson))
    private fun frameJson(value: SafeFrame): JSONObject {
        val normalized = frame(value.component, value.method, value.line)
        return JSONObject().put("component", normalized.component).apply {
            normalized.method?.let { put("method", it) }
            normalized.line?.let { put("line", it) }
        }
    }

    fun crashJson(crash: CrashRecord) = JSONObject()
        .put("crash_id", requireNotNull(safeId(crash.id)))
        .put("time_unix_ms", time(crash.time))
        .put("main_thread", crash.onMainThread)
        .put("failures", JSONArray(crash.failures.take(MAX_FAILURES).map { failure ->
            JSONObject().put("kind", exceptionKind(failure.kind))
                .put("frames", JSONArray(failure.frames.take(MAX_FRAMES).map(::frameJson)))
        }))
        .put("events", eventArray(crash.events))

    /** Corrupt or unexpected persisted strings are never copied through untouched. */
    fun parseCrash(raw: String): CrashRecord? = runCatching {
        require(raw.toByteArray(Charsets.UTF_8).size <= MAX_TEXT_BYTES)
        val obj = JSONObject(raw)
        val id = requireNotNull(safeId(obj.getString("crash_id")))
        val failuresArray = obj.getJSONArray("failures")
        val failures = (0 until minOf(failuresArray.length(), MAX_FAILURES)).map { i ->
            val f = failuresArray.getJSONObject(i)
            val framesArray = f.getJSONArray("frames")
            SafeFailure(exceptionKind(f.optString("kind")), (0 until minOf(framesArray.length(), MAX_FRAMES)).map { j ->
                val fr = framesArray.getJSONObject(j)
                frame(fr.optString("component"), fr.optString("method").takeIf { it.isNotEmpty() },
                    fr.optInt("line").takeIf { it > 0 })
            })
        }
        require(failures.isNotEmpty())
        val eventsArray = obj.optJSONArray("events") ?: JSONArray()
        val events = (maxOf(0, eventsArray.length() - MAX_EVENTS) until eventsArray.length()).mapNotNull { i ->
            val e = eventsArray.optJSONObject(i) ?: return@mapNotNull null
            val kind = DiagnosticEvent.entries.firstOrNull { it.name == e.optString("event") }
                ?: return@mapNotNull null
            Breadcrumb(kind, time(e.optLong("time_unix_ms")))
        }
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
