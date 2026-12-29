// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.darkline.phone.screening.RawPreferenceRollback
import com.darkline.phone.data.PortableBackupRecovery
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Device-local encrypted shortcuts. Missing/invalid keys are never recovered as clear text.
 * Slots 2–9 contain dial destinations, not a permission to initiate a call. */
internal class SpeedDialStore(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("darkline_speed_dial", Context.MODE_PRIVATE)
    private val alias = "darkline.phone.speed-dial.v1"

    fun get(slot: String): String? = synchronized(lock) {
        if (!isSlot(slot) || PortableBackupRecovery.hasPending(app)) return null
        runCatching { getStrict(slot) }.getOrNull()
    }

    fun put(slot: String, number: String): Boolean = synchronized(lock) {
        if (!isSlot(slot) || PortableBackupRecovery.hasPending(app)) return false
        val validated = dialString(number) ?: return false
        runCatching { replaceExact(readAll() + (slot to validated)) }.getOrDefault(false)
    }

    fun remove(slot: String): Boolean = synchronized(lock) {
        if (!isSlot(slot) || PortableBackupRecovery.hasPending(app)) return false
        runCatching { replaceExact(readAll() - slot) }.getOrDefault(false)
    }

    /** Strict snapshot for the explicitly selected password-encrypted portable backup.
     * Do not turn a corrupt slot into a silently missing shortcut. */
    internal fun exportPortable(): Map<String, String> = synchronized(lock) { readAll() }

    /** Exact restoration, used only after the authenticated backup preview and durable
     * recovery journal have recorded the previous shortcuts. */
    internal fun restorePortableSnapshot(entries: Map<String, String>): Boolean = synchronized(lock) {
        require(validPortable(entries))
        replaceExact(entries)
    }

    private fun readAll(): Map<String, String> = buildMap {
        for (slot in slots) getStrict(slot)?.let { put(slot, it) }
    }

    private fun getStrict(slot: String): String? {
        val encoded = rollback.read(slot) { prefs.getString(it, null) } ?: return null
        require(encoded.length <= 256)
        val data = Base64.decode(encoded, Base64.NO_WRAP)
        require(data.size in 29..(64 + 28))
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val key = loadStore().getKey(alias, null) as? SecretKey ?: error("Shortcut key unavailable")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data.copyOfRange(0, 12)))
        cipher.updateAAD(slot.toByteArray(Charsets.UTF_8))
        val plain = cipher.doFinal(data, 12, data.size - 12)
        return try {
            val number = plain.toString(Charsets.UTF_8)
            require(dialString(number) == number)
            number
        } finally { plain.fill(0) }
    }

    private fun replaceExact(entries: Map<String, String>): Boolean {
        require(validPortable(entries))
        val key = if (entries.isEmpty()) null else getOrCreateKey()
        val desired: Map<String, String?> = slots.associateWith { slot ->
            entries[slot]?.let { plaintext ->
                val plain = plaintext.toByteArray(Charsets.UTF_8)
                try {
                    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                    cipher.init(Cipher.ENCRYPT_MODE, requireNotNull(key))
                    cipher.updateAAD(slot.toByteArray(Charsets.UTF_8))
                    require(cipher.iv.size == 12)
                    Base64.encodeToString(cipher.iv + cipher.doFinal(plain), Base64.NO_WRAP)
                } finally { plain.fill(0) }
            }
        }
        return rollback.replace(desired, { prefs.getString(it, null) }) { values ->
            val edit = prefs.edit()
            values.forEach { (slot, value) -> if (value == null) edit.remove(slot) else edit.putString(slot, value) }
            edit.commit()
        }
    }

    private fun loadStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun getOrCreateKey(): SecretKey =
        (loadStore().getKey(alias, null) as? SecretKey)
            ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
                init(
                    KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                        .setKeySize(256)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .build(),
                )
                generateKey()
            }

    companion object {
        private val lock = Any()
        private val rollback = RawPreferenceRollback()
        private val slots = ('2'..'9').map(Char::toString)
        private fun isSlot(slot: String) = slot in slots
        internal fun validPortable(entries: Map<String, String>): Boolean =
            entries.size <= slots.size && entries.all { (slot, number) -> isSlot(slot) && dialString(number) == number }
    }
}
