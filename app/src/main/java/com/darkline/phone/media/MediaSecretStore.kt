package com.darkline.phone.media

import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Stores opaque app-local settings (media locations and call-specific matching lists) under
 * the Android Keystore. Ordinary preference keys and non-sensitive toggles remain portable.
 */
internal class MediaSecretStore(private val prefs: SharedPreferences) {
    fun get(key: String): String? = synchronized(lock) {
        val value = prefs.getString(key, null) ?: return@synchronized null
        val encoded = Base64.decode(value, Base64.NO_WRAP)
        require(encoded.size in 28..(96 * 1024)) { "Invalid protected setting" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey(create = false), GCMParameterSpec(128, encoded.copyOfRange(0, 12)))
        cipher.updateAAD(key.toByteArray(Charsets.UTF_8))
        cipher.doFinal(encoded, 12, encoded.size - 12).toString(Charsets.UTF_8)
    }

    fun put(key: String, value: String?) = synchronized(lock) {
        if (value == null) {
            prefs.edit().remove(key).apply()
        } else {
            val data = value.toByteArray(Charsets.UTF_8)
            require(data.size <= (90 * 1024)) { "Protected setting is too large" }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, secretKey(create = true))
            check(cipher.iv.size == 12)
            cipher.updateAAD(key.toByteArray(Charsets.UTF_8))
            val encoded = Base64.encodeToString(cipher.iv + cipher.doFinal(data), Base64.NO_WRAP)
            prefs.edit().putString(key, encoded).apply()
        }
    }

    /** Encrypt every value before one SharedPreferences commit, so portable restores are all-or-nothing. */
    fun putMany(values: Map<String, String?>) = synchronized(lock) {
        val encoded = values.mapValues { (key, value) ->
            if (value == null) null else {
                val bytes = value.toByteArray(Charsets.UTF_8)
                require(bytes.size <= 90 * 1024)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, secretKey(create = true))
                check(cipher.iv.size == 12)
                cipher.updateAAD(key.toByteArray(Charsets.UTF_8))
                Base64.encodeToString(cipher.iv + cipher.doFinal(bytes), Base64.NO_WRAP)
            }
        }
        val editor = prefs.edit()
        encoded.forEach { (key, value) -> if (value == null) editor.remove(key) else editor.putString(key, value) }
        check(editor.commit()) { "Protected preferences commit failed" }
    }

    private fun secretKey(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        check(create) { "Protected settings key unavailable" }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
            generateKey()
        }
    }

    companion object {
        private val lock = Any()
        private const val ALIAS = "darkline.media.preferences.v1"
    }
}
