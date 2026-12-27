// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.data

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import com.darkline.phone.screening.ScreeningStore
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import org.json.JSONArray
import org.json.JSONObject

internal object PhoneBackup {
    private const val mediaPrefs = "darkline_media"
    private const val schema = 1
    private val mediaBools = setOf(
        "vibrate_on_connect", "vibrate_on_disconnect", "announce_on_lock",
        "sip_noise_suppression", "answering_signal", "crop_video", "flip_to_silence",
    )
    private val mediaInts = mapOf(
        "answering_delay_s" to 3..60,
        "answering_start_hour" to 0..23,
        "answering_end_hour" to 0..23,
    )
    private val mediaEnums = mapOf(
        "announce_mode" to setOf("off", "headset", "always"),
        "theme_mode" to setOf("system", "light", "dark", "amoled"),
    )

    data class Preview internal constructor(
        val media: Map<String, Any>,
        val rules: String,
        val ruleCount: Int,
        val labelCount: Int,
    ) {
        val settingsCount: Int get() = media.size
    }

    fun export(context: Context, uri: Uri, password: CharArray) {
        val prefs = context.getSharedPreferences(mediaPrefs, Context.MODE_PRIVATE)
        val data = JSONObject()
            .put("schema", schema)
            .put("media", JSONObject(validSettings(prefs.all.filterValues { it != null }.mapValues { it.value!! })))
            .put("rules", ScreeningStore.exportRules(context))
        val plaintext = data.toString().toByteArray(Charsets.UTF_8)
        val encrypted = try { BackupCipher.encrypt(plaintext, password) } finally { plaintext.fill(0) }
        context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(encrypted) }
            ?: throw IOException("Cannot open export")
    }

    fun preview(context: Context, uri: Uri, password: CharArray): Preview {
        val encrypted = context.contentResolver.openInputStream(uri)?.use { readBounded(it, BackupCipher.maxContainer) }
            ?: throw IOException("Cannot open backup")
        val plaintext = BackupCipher.decrypt(encrypted, password)
        return try {
            val root = JSONObject(plaintext.toString(Charsets.UTF_8))
            if (root.getInt("schema") != schema)
                throw BackupCipher.InvalidBackup(BackupCipher.InvalidBackup.Kind.VERSION)
            val media = root.getJSONObject("media")
            val rules = root.getString("rules")
            if (!ScreeningStore.validateRules(rules))
                throw BackupCipher.InvalidBackup(BackupCipher.InvalidBackup.Kind.FORMAT)
            val settings = buildMap<String, Any> { media.keys().forEach { put(it, media.get(it)) } }
            val contents = if (rules.trimStart().startsWith("[")) null else JSONObject(rules)
            val rulesCount = contents?.getJSONArray("rules")?.length() ?: JSONArray(rules).length()
            Preview(validSettings(settings), rules, rulesCount, contents?.optJSONObject("labels")?.length() ?: 0)
        } finally { plaintext.fill(0) }
    }

    @Synchronized
    fun restore(context: Context, preview: Preview) {
        val prefs = context.getSharedPreferences(mediaPrefs, Context.MODE_PRIVATE)
        val old = prefs.all.filterKeys { it in preview.media }
        val changes = prefs.edit()
        preview.media.forEach { (key, value) -> changes.write(key, value) }
        if (!changes.commit()) {
            rollbackMedia(prefs, preview.media.keys, old)
            throw IOException("Cannot restore preferences")
        }
        try {
            if (!ScreeningStore.restoreRules(context, preview.rules)) throw IOException("Cannot merge rules")
        } catch (failure: Exception) {
            if (!rollbackMedia(prefs, preview.media.keys, old))
                failure.addSuppressed(IOException("Cannot restore previous preferences"))
            throw failure
        }
    }

    private fun rollbackMedia(
        prefs: SharedPreferences, keys: Set<String>, old: Map<String, *>,
    ): Boolean {
        val rollback = prefs.edit()
        keys.forEach { key -> old[key]?.let { rollback.write(key, it) } ?: rollback.remove(key) }
        return rollback.commit()
    }

    private fun SharedPreferences.Editor.write(key: String, value: Any) {
        when (value) {
            is Boolean -> putBoolean(key, value)
            is Int -> putInt(key, value)
            is String -> putString(key, value)
            is Float -> putFloat(key, value)
            is Long -> putLong(key, value)
            is Set<*> -> putStringSet(key, value.filterIsInstance<String>().toSet())
        }
    }

    private fun validSettings(values: Map<String, Any>): Map<String, Any> =
        values.filter { (name, value) ->
            (name in mediaBools && value is Boolean) ||
                (value is Int && mediaInts[name]?.contains(value) == true) ||
                (value is String && mediaEnums[name]?.contains(value) == true)
        }

    private fun readBounded(input: InputStream, max: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val chunk = ByteArray(8192)
        while (true) {
            val n = input.read(chunk)
            if (n < 0) break
            if (out.size() + n > max) throw BackupCipher.InvalidBackup(BackupCipher.InvalidBackup.Kind.FORMAT)
            out.write(chunk, 0, n)
        }
        return out.toByteArray()
    }
}
