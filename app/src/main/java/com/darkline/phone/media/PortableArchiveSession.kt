package com.darkline.phone.media

import android.app.Activity
import android.app.KeyguardManager
import android.os.PowerManager
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean

/** Local, foreground-only capability after the backup screen obtains a successful device credential result. */
internal class PortableArchiveSession(
    activity: Activity,
    private val list: (() -> Unit) -> List<RecordingEntry>,
    private val export: (String, OutputStream, () -> Unit) -> Unit,
    private val restore: (RecordingEntry, InputStream, () -> Unit, (String) -> Unit) -> PortableRestoreResult,
    private val deleteCreated: (String) -> Boolean
) : AutoCloseable {
    private val context = activity.applicationContext
    private val lifecycle = (activity as? LifecycleOwner)?.lifecycle ?: error("Lifecycle unavailable")
    private val active = AtomicBoolean(true)
    private val created = mutableSetOf<String>()
    private val observer = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_DESTROY) active.set(false)
    }

    init {
        check(Looper.myLooper() == Looper.getMainLooper())
        check(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) { "Backup screen must be resumed" }
        requireActive()
        lifecycle.addObserver(observer)
    }

    private fun requireActive() {
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        val power = context.getSystemService(PowerManager::class.java)
        if (keyguard?.isDeviceSecure != true || keyguard.isKeyguardLocked || keyguard.isDeviceLocked ||
            power?.isInteractive != true) active.set(false)
        check(active.get()) { "Recording backup authorization expired" }
    }

    fun listEntries(): List<RecordingEntry> {
        requireActive()
        return list(::requireActive)
    }

    fun export(id: String, output: OutputStream) {
        requireActive()
        export.invoke(id, output, ::requireActive)
    }

    /** Source is bounded by the metadata length; the next frame remains untouched. */
    fun restorePortable(entry: RecordingEntry, input: InputStream,
                        beforePublish: (String) -> Unit = {}): PortableRestoreResult {
        requireActive()
        val result = restore(entry, input, ::requireActive, beforePublish)
        if (result.created) synchronized(created) { created.add(result.entry.id) }
        return result
    }

    /** A failed restore may roll back only entries created by this exact session, even after auth expires. */
    fun rollbackCreated(ids: List<String>): Boolean = synchronized(created) {
        var allDeleted = true
        ids.distinct().forEach { id ->
            if (id !in created) return@forEach
            if (runCatching { deleteCreated(id) }.getOrDefault(false)) created.remove(id) else allDeleted = false
        }
        allDeleted
    }

    override fun close() {
        active.set(false)
        if (Looper.myLooper() == Looper.getMainLooper()) lifecycle.removeObserver(observer)
        else Handler(Looper.getMainLooper()).post { lifecycle.removeObserver(observer) }
    }
}
