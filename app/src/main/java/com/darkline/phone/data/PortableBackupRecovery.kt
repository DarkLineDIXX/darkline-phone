// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.data

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import com.darkline.phone.media.MediaPreferences
import com.darkline.phone.media.RecordingArchive
import com.darkline.phone.screening.ScreeningStore
import com.darkline.phone.ui.SpeedDialStore
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Device-key encrypted write-ahead journal. Register new audio IDs before publication
 * and save exact previous configuration before any write. A restart before commit
 * reverts this restore only, never the call audit or pre-existing recordings.
 */
internal object PortableBackupRecovery {
    private const val fileName = "darkline-portable-restore.journal"
    private const val alias = "darkline.phone.backup.restore.v1"
    private val marker = byteArrayOf(0x44, 0x4c, 0x52, 0x4a, 0x01)
    private const val nonceSize = 12
    private const val maxPlain = 2 * 1024 * 1024
    enum class RecoveryStatus { IDLE, RESTORING, RECOVERING, FAILED }
    private val mutableStatus = MutableStateFlow(RecoveryStatus.IDLE)
    val status: StateFlow<RecoveryStatus> = mutableStatus.asStateFlow()
    // Odd means a local transition is in progress; even means stable. Services also
    // check the durable marker, which covers process death where this counter resets.
    private val restoreEpoch = AtomicLong(0L)
    fun epoch(): Long = restoreEpoch.get()
    private fun enterEpoch() { restoreEpoch.updateAndGet { it + if (it % 2L == 0L) 1L else 2L } }
    private fun leaveEpoch() { restoreEpoch.updateAndGet { it + if (it % 2L != 0L) 1L else 2L } }
    private val allowedKeys = setOf(
        "vibrate_on_connect", "vibrate_on_disconnect", "announce_on_lock",
        "sip_noise_suppression", "answering_signal", "crop_video", "flip_to_silence",
        "record_all", "record_unknown", "record_hidden", "answering_delay_s",
        "answering_start_hour", "answering_end_hour", "announce_mode", "theme_mode",
        "answering_signal_hz", "answering_days", "sip_auto_record", "answering_enabled",
    )

    data class Configuration(
        val keys: Set<String>,
        val oldMedia: Map<String, Any>,
        val oldNumberSets: Map<String, Set<String>>?,
        val oldRules: String,
        val oldShortcuts: Map<String, String>? = null,
    )
    private data class State(
        val created: List<String> = emptyList(),
        val config: Configuration? = null,
        val committed: Boolean = false,
    )

    class Journal internal constructor(private val context: Context) {
        private var state = State()
        fun start() = persist(context, state)
        /** Called synchronously under the archive lock before publishing the new ID. */
        fun beforePublish(id: String) {
            require(validId(id) && id !in state.created && state.created.size < 512)
            val updated = state.copy(created = state.created + id)
            persist(context, updated)
            state = updated
        }
        fun beforeConfig(snapshot: Configuration) {
            check(state.config == null && !state.committed)
            require(snapshot.keys.all { it in allowedKeys } && snapshot.oldMedia.keys.all { it in snapshot.keys })
            require(snapshot.oldShortcuts == null || SpeedDialStore.validPortable(snapshot.oldShortcuts))
            val updated = state.copy(config = snapshot)
            persist(context, updated)
            state = updated
        }
        fun commit() {
            // Persist a committed marker before deleting the journal; a restart between
            // these steps must keep the already applied backup and merely clear the marker.
            try {
                persist(context, State(committed = true))
                state = State(committed = true)
                remove(context)
                mutableStatus.value = if (hasPending(context)) RecoveryStatus.FAILED else RecoveryStatus.IDLE
            } finally { leaveEpoch() }
        }
    }

    /** Fast fail-open guard for Telecom services before startup recovery completes. */
    fun hasPending(context: Context): Boolean = runCatching {
        val path = path(context)
        path.parentFile?.isDirectory != true || path.exists() || File(path.path + ".bak").exists() ||
            File(path.path + ".new").exists()
    }.getOrDefault(true)

    fun begin(context: Context): Journal {
        enterEpoch()
        var started = false
        try {
            if (hasPending(context)) throw IOException("Another restore is incomplete")
            mutableStatus.value = RecoveryStatus.RESTORING
            return Journal(context.applicationContext).also { journal -> journal.start(); started = true }
        } catch (failure: Exception) {
            mutableStatus.value = if (hasPending(context)) RecoveryStatus.FAILED else RecoveryStatus.IDLE
            throw failure
        } finally {
            if (!started) leaveEpoch()
        }
    }

    /** Worker-thread only. If recovery fails, keep encrypted evidence and retry later. */
    fun reconcile(context: Context): Boolean {
        enterEpoch()
        try {
            if (hasPending(context)) mutableStatus.value = RecoveryStatus.RECOVERING
            val result = reconcileState(context)
            mutableStatus.value = if (result) RecoveryStatus.IDLE else RecoveryStatus.FAILED
            return result
        } finally { leaveEpoch() }
    }

    private fun reconcileState(context: Context): Boolean = try {
        val state = load(context)
        if (state == null || state.committed) {
            remove(context)
            !hasPending(context)
        } else {
            var ok = true
            state.config?.let { snapshot ->
                val prefs = context.getSharedPreferences("darkline_media", Context.MODE_PRIVATE)
                val editor = prefs.edit()
                snapshot.keys.forEach { key ->
                    snapshot.oldMedia[key]?.let { editor.write(key, it) } ?: editor.remove(key)
                }
                if (!runCatching { editor.commit() }.getOrDefault(false)) ok = false
                snapshot.oldNumberSets?.let {
                    if (!runCatching { MediaPreferences(context).restorePortableNumberSets(it) }.isSuccess) ok = false
                }
                if (!runCatching { ScreeningStore.restorePortableSnapshot(context, snapshot.oldRules) }.getOrDefault(false)) ok = false
                snapshot.oldShortcuts?.let {
                    if (!runCatching { SpeedDialStore(context).restorePortableSnapshot(it) }.getOrDefault(false)) ok = false
                }
            }
            val archive = RecordingArchive(context)
            for (id in state.created) {
                if (!runCatching { archive.delete(id) }.getOrDefault(false)) ok = false
            }
            if (ok) remove(context)
            ok && !hasPending(context)
        }
    } catch (_: Exception) { false }

    private fun path(context: Context) = File(context.noBackupFilesDir, fileName)
    private fun validId(id: String) = runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)

    private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        check(create) { "Restore journal key unavailable" }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
            generateKey()
        }
    }

    private fun persist(context: Context, state: State) {
        val target = AtomicFile(path(context))
        val plaintext = stateJson(state).toString().toByteArray(Charsets.UTF_8)
        try {
            require(plaintext.size in 1..maxPlain)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.ENCRYPT_MODE, key(create = !hasPending(context)))
                updateAAD(marker)
            }
            require(cipher.iv.size == nonceSize)
            val encrypted = cipher.doFinal(plaintext)
            val stream = target.startWrite()
            try {
                stream.write(marker); stream.write(cipher.iv); stream.write(encrypted)
                stream.flush()
                target.finishWrite(stream)
            } catch (failure: Exception) {
                target.failWrite(stream)
                throw failure
            }
            // AtomicFile.finishWrite can log a failed rename rather than throwing. Do not
            // publish a new recording or apply configuration unless the durable record agrees.
            val verified = load(context)
            if (verified != state) throw IOException("Restore journal write was not durable")
        } finally { plaintext.fill(0) }
    }

    private fun load(context: Context): State? {
        val base = path(context)
        // A first interrupted AtomicFile creation has no previously durable record and precedes
        // all restore writes. Discard only that incomplete encrypted staging file.
        if (!base.exists() && !File(base.path + ".bak").exists()) {
            File(base.path + ".new").delete()
            return null
        }
        val encrypted = try {
            AtomicFile(base).openRead().use { source ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val count = source.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > maxPlain + marker.size + nonceSize + 16)
                        throw IOException("Restore journal exceeds limit")
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
        } catch (e: FileNotFoundException) {
            if (!hasPending(context)) return null else throw e
        }
        require(encrypted.size > marker.size + nonceSize + 16 && encrypted.copyOf(marker.size).contentEquals(marker))
        val plaintext = Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, key(create = false),
                GCMParameterSpec(128, encrypted.copyOfRange(marker.size, marker.size + nonceSize)))
            updateAAD(marker)
            doFinal(encrypted.copyOfRange(marker.size + nonceSize, encrypted.size))
        }
        return try { parseState(JSONObject(plaintext.toString(Charsets.UTF_8))) }
        finally { plaintext.fill(0) }
    }

    private fun remove(context: Context) { AtomicFile(path(context)).delete() }

    private fun stateJson(state: State): JSONObject = JSONObject()
        .put("created", JSONArray(state.created))
        .put("committed", state.committed).apply {
            state.config?.let { snapshot ->
                val media = JSONObject().apply {
                    snapshot.oldMedia.forEach { (key, value) ->
                        put(key, if (value is Set<*>) JSONArray(value.toList()) else value)
                    }
                }
                put("config", JSONObject().put("keys", JSONArray(snapshot.keys.toList()))
                    .put("media", media).put("rules", snapshot.oldRules).apply {
                        snapshot.oldShortcuts?.let { put("shortcuts", JSONObject(it)) }
                        snapshot.oldNumberSets?.let { lists ->
                            put("numbers", JSONObject().apply {
                                lists.forEach { (key, values) -> put(key, JSONArray(values.toList())) }
                            })
                        }
                    })
            }
        }

    private fun parseState(json: JSONObject): State {
        val created = json.getJSONArray("created").strings(512)
        require(created.distinct().size == created.size && created.all(::validId))
        val committed = json.getBoolean("committed")
        val config = json.optJSONObject("config")?.let { value ->
            val keys = value.getJSONArray("keys").strings(64).toSet()
            require(keys.all { it in allowedKeys })
            val media = value.getJSONObject("media")
            val old = media.keys().asSequence().associateWith { key ->
                require(key in keys)
                when (val raw = media.get(key)) {
                    is JSONArray -> raw.strings(7).toSet()
                    is Boolean, is Int, is String -> raw
                    else -> error("Invalid media value")
                }
            }
            val numbers = value.optJSONObject("numbers")?.let { values ->
                require(values.keys().asSequence().toSet() ==
                    setOf("record_numbers", "answering_exceptions", "answering_immediate"))
                values.keys().asSequence().associateWith { key -> values.getJSONArray(key).strings(500).toSet() }
            }
            val shortcuts = value.optJSONObject("shortcuts")?.let { json ->
                val map = json.keys().asSequence().associateWith { k ->
                    json.get(k) as? String ?: error("Invalid shortcut")
                }
                require(SpeedDialStore.validPortable(map))
                map
            }
            require(!value.has("shortcuts") || shortcuts != null)
            Configuration(keys, old, numbers, value.getString("rules"), shortcuts)
        }
        require(!committed || (created.isEmpty() && config == null))
        return State(created, config, committed)
    }

    private fun JSONArray.strings(max: Int): List<String> {
        require(length() <= max)
        return (0 until length()).map { index -> get(index) as? String ?: error("Invalid journal string") }
    }

    private fun SharedPreferences.Editor.write(key: String, value: Any) {
        when (value) {
            is Boolean -> putBoolean(key, value)
            is Int -> putInt(key, value)
            is String -> putString(key, value)
            is Set<*> -> putStringSet(key, value.filterIsInstance<String>().toSet())
            else -> error("Unsupported journal value")
        }
    }
}
