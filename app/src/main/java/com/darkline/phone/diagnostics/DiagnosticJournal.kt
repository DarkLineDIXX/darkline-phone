// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.diagnostics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.util.AtomicFile
import org.json.JSONObject
import org.json.JSONArray
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicLong

/** Exactly one rolling checkpoint, in private storage excluded from backups. */
internal class DiagnosticJournalStore(path: File) {
    constructor(context: Context) : this(File(context.noBackupFilesDir, "diagnostic-journal-v1.json"))
    private val file = AtomicFile(path)
    fun write(snapshot: JournalSnapshot) {
        val bytes = JSONObject().put("started", snapshot.started)
            .put("events", DiagnosticPrivacy.eventArray(snapshot.events))
            .toString().toByteArray(Charsets.UTF_8)
        require(bytes.size <= DiagnosticPrivacy.MAX_TEXT_BYTES)
        val output = file.startWrite()
        try { output.write(bytes); file.finishWrite(output) }
        catch (error: Throwable) { runCatching { file.failWrite(output) }; throw error }
    }
    fun read(now: Long = System.currentTimeMillis()): JournalSnapshot? {
        val value = runCatching {
            val json = JSONObject(file.openRead().use { boundedRead(it, DiagnosticPrivacy.MAX_TEXT_BYTES) }
                .toString(Charsets.UTF_8))
            val started = (json.opt("started") as? Number)?.toLong() ?: return@runCatching null
            require(started in 1L..now)
            val events = DiagnosticPrivacy.parseEvents(json.optJSONArray("events") ?: JSONArray())
                .filter { it.time in 1L..now && now-it.time <= RETENTION_MS }
            require(events.isNotEmpty())
            JournalSnapshot(started, events)
        }.getOrNull()
        if (value == null) clear()
        return value
    }
    fun clear() { file.delete() }
    companion object { const val RETENTION_MS = 7L * 24 * 60 * 60 * 1000 }
}
internal data class JournalSnapshot(val started: Long, val events: List<Breadcrumb>)

/** Asynchronous, coalesced atomic checkpoints, never disk I/O on Telecom/UI threads.
 * An abrupt kill may lose the last unflushed interval; fatal Java crash has a separate
 * synchronous best-effort marker. No watchdog loops, new privileges, or raw OS traces.
 */
internal class DiagnosticJournal(private val context: Context, private val snapshot: () -> List<Breadcrumb>) {
    private val start = System.currentTimeMillis()
    // Null means startup has not loaded the preference. An explicit user action must
    // win even if initialization is reading the preference concurrently.
    private val enabled = AtomicReference<Boolean?>(null)
    private val generation = AtomicLong(0)
    private data class Previous(val generation: Long, val snapshot: JournalSnapshot)
    private val pending = AtomicBoolean(false)
    private val prior = AtomicReference<Previous?>(null)
    private val executor = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "darkline-diagnostic-journal").apply { isDaemon = true }
    }
    private val store by lazy { DiagnosticJournalStore(context) }
    fun initialize() {
        executor.execute {
            runCatching {
                enabled.compareAndSet(null, DiagnosticPreferences(context).crashEnabled)
                if (enabled.get() != true) { store.clear(); prior.set(null); return@runCatching }
                val epoch = generation.get()
                val previous = store.read()
                if (generation.get() == epoch && enabled.get() == true && previous != null) {
                    prior.set(Previous(epoch, previous))
                    runCatching { reportExit(previous) }
                }
                checkpoint()
            }
        }
    }
    fun setEnabled(active: Boolean) {
        generation.incrementAndGet()
        enabled.set(active)
        prior.set(null)
        executor.execute {
            runCatching {
                if (!active) { store.clear(); prior.set(null) }
                else if (enabled.get() == true) checkpoint()
            }
        }
    }
    fun changed() {
        if (enabled.get() != true || !pending.compareAndSet(false, true)) return
        executor.schedule({
            pending.set(false)
            runCatching { if (enabled.get() == true) checkpoint() }
        }, 750, TimeUnit.MILLISECONDS)
    }
    private fun checkpoint() {
        if (enabled.get() == true) {
            val now = System.currentTimeMillis()
            store.write(JournalSnapshot(start, snapshot().filter { now-it.time in 0L..DiagnosticJournalStore.RETENTION_MS }))
        }
    }
    fun previousEvents(): List<Breadcrumb> {
        if (enabled.get() != true) return emptyList()
        val now = System.currentTimeMillis()
        return prior.get()?.takeIf { it.generation == generation.get() }?.snapshot?.events.orEmpty()
            .filter { now-it.time in 0L..DiagnosticJournalStore.RETENTION_MS }
            .takeLast(DiagnosticPrivacy.MAX_CRASH_EVENTS)
    }
    private fun reportExit(previous: JournalSnapshot?) {
        if (previous == null || Build.VERSION.SDK_INT < 30) return
        // Own process only; never request the system trace, description, PID, memory
        // figures or process name. A system-observed exit is not always a crash.
        val exit = context.getSystemService(ActivityManager::class.java)
            ?.getHistoricalProcessExitReasons(context.packageName, 0, 8)
            ?.filter { it.timestamp in previous.started..start }
            ?.maxByOrNull { it.timestamp } ?: return
        val reason = when (exit.reason) {
            ApplicationExitInfo.REASON_ANR -> DiagnosticReason.EXIT_ANR
            ApplicationExitInfo.REASON_CRASH_NATIVE -> DiagnosticReason.EXIT_NATIVE_CRASH
            ApplicationExitInfo.REASON_CRASH -> DiagnosticReason.EXIT_JAVA_CRASH
            ApplicationExitInfo.REASON_LOW_MEMORY -> DiagnosticReason.EXIT_LOW_MEMORY
            ApplicationExitInfo.REASON_PERMISSION_CHANGE -> DiagnosticReason.EXIT_PERMISSION_CHANGE
            ApplicationExitInfo.REASON_USER_REQUESTED, ApplicationExitInfo.REASON_USER_STOPPED -> DiagnosticReason.EXIT_USER_REQUESTED
            else -> DiagnosticReason.EXIT_OTHER
        }
        val outcome = when(reason) {
            DiagnosticReason.EXIT_ANR, DiagnosticReason.EXIT_NATIVE_CRASH, DiagnosticReason.EXIT_JAVA_CRASH -> DiagnosticOutcome.FAILED
            DiagnosticReason.EXIT_USER_REQUESTED -> DiagnosticOutcome.CANCELLED
            else -> DiagnosticOutcome.UNKNOWN
        }
        DiagnosticRuntime.record(Breadcrumb(DiagnosticEvent.PROCESS_EXIT, exit.timestamp,
            stage = DiagnosticStage.RESULT, outcome = outcome, reason = reason))
    }
}
