// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Device-local encrypted shortcuts. Missing/invalid keys are never recovered as clear text. */
internal class SpeedDialStore(context: Context) {
    private val prefs = context.getSharedPreferences("darkline_speed_dial", Context.MODE_PRIVATE)
    private val alias = "darkline.phone.speed-dial.v1"

    fun get(slot: String): String? {
        if (!isSlot(slot)) return null
        return runCatching {
            val encoded = prefs.getString(slot, null) ?: return null
            val data = Base64.decode(encoded, Base64.NO_WRAP)
            require(data.size > 28)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val key = loadStore().getKey(alias, null) as? SecretKey ?: return null
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data.copyOfRange(0, 12)))
            cipher.updateAAD(slot.toByteArray(Charsets.UTF_8))
            dialString(cipher.doFinal(data.copyOfRange(12, data.size)).toString(Charsets.UTF_8))
        }.getOrNull()
    }

    fun put(slot: String, number: String): Boolean {
        if (!isSlot(slot)) return false
        val validated = dialString(number) ?: return false
        return runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            cipher.updateAAD(slot.toByteArray(Charsets.UTF_8))
            require(cipher.iv.size == 12)
            val blob = cipher.iv + cipher.doFinal(validated.toByteArray(Charsets.UTF_8))
            prefs.edit().putString(slot, Base64.encodeToString(blob, Base64.NO_WRAP)).commit()
        }.getOrDefault(false)
    }

    fun remove(slot: String) {
        if (isSlot(slot)) prefs.edit().remove(slot).apply()
    }

    private fun isSlot(slot: String) = slot.length == 1 && slot[0] in '2'..'9'

    private fun loadStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun getOrCreateKey(): SecretKey = synchronized(lock) {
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
    }

    private companion object { val lock = Any() }
}
