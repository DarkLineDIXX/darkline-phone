// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.darkline.phone.screening.RawPreferenceRollback
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal data class FavoriteContact(val lookupKey: String, val canonical: String) {
    init {
        require(lookupKey.isNotBlank() && lookupKey.length <= 512 && lookupKey.none { it.isISOControl() })
        require(strictCanonicalNumber(canonical, null) == canonical)
    }
}

/** Ordered explicit local favorites; system STARRED is independent and read-only here.
 * Store stable contact reference + full destination, not a mirrored phone book or row ID.
 * All I/O is blocking; call on a worker thread. */
internal class ContactFavoritesStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun entries(): List<FavoriteContact> = synchronized(lock) {
        runCatching { load() }.getOrDefault(emptyList())
    }

    fun isReadable(): Boolean = synchronized(lock) { runCatching { load() }.isSuccess }

    fun setPinned(lookupKey: String?, raw: String, region: String?, pinned: Boolean): Boolean {
        val item = item(lookupKey, raw, region) ?: return false
        return mutate { rows ->
            if (pinned && item !in rows) {
                require(rows.size < MAX_FAVORITES)
                rows + item
            } else if (pinned) rows else rows - item
        }
    }

    fun move(lookupKey: String?, raw: String, region: String?, delta: Int): Boolean {
        val item = item(lookupKey, raw, region) ?: return false
        if (delta !in setOf(-1, 1)) return false
        return mutate { rows ->
            val i = rows.indexOf(item)
            val target = i + delta
            require(i in rows.indices && target in rows.indices)
            rows.toMutableList().apply { add(target, removeAt(i)) }
        }
    }

    private fun item(lookupKey: String?, raw: String, region: String?): FavoriteContact? = runCatching {
        FavoriteContact(requireNotNull(lookupKey), requireNotNull(strictCanonicalNumber(raw, region)))
    }.getOrNull()

    private fun mutate(changes: (List<FavoriteContact>) -> List<FavoriteContact>): Boolean = synchronized(lock) {
        runCatching {
            val old = load() // do not overwrite an unreadable previous list
            val updated = changes(old)
            if (old == updated) true else save(updated)
        }.getOrDefault(false)
    }

    private fun load(): List<FavoriteContact> {
        val encoded = rollback.read(KEY) { prefs.getString(it, null) } ?: return emptyList()
        require(encoded.length <= 2L * MAX_BYTES)
        val bytes = Base64.decode(encoded, Base64.NO_WRAP)
        require(bytes.size in 29..(MAX_BYTES + 28))
        val key = store().getKey(ALIAS, null) as? SecretKey ?: error("Favorite key unavailable")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        cipher.updateAAD(AAD)
        val plain = cipher.doFinal(bytes, 12, bytes.size - 12)
        try {
            val json = JSONObject(plain.toString(Charsets.UTF_8))
            require(json.get("version") == 1)
            val entries = json.getJSONArray("favorites")
            require(entries.length() <= MAX_FAVORITES)
            return (0 until entries.length()).map { i ->
                val row = entries.getJSONObject(i)
                FavoriteContact(row.get("lookup") as? String ?: error("Invalid contact key"),
                    row.get("number") as? String ?: error("Invalid contact number"))
            }.also { require(it.distinct().size == it.size) }
        } finally { plain.fill(0) }
    }

    private fun save(rows: List<FavoriteContact>): Boolean {
        require(rows.size <= MAX_FAVORITES && rows.distinct().size == rows.size)
        val array = JSONArray()
        rows.forEach { array.put(JSONObject().put("lookup", it.lookupKey).put("number", it.canonical)) }
        val plain = JSONObject().put("version", 1).put("favorites", array)
            .toString().toByteArray(Charsets.UTF_8)
        try {
            require(plain.size <= MAX_BYTES)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            cipher.updateAAD(AAD)
            require(cipher.iv.size == 12)
            val encoded = Base64.encodeToString(cipher.iv + cipher.doFinal(plain), Base64.NO_WRAP)
            return rollback.replace(mapOf(KEY to encoded), { prefs.getString(it, null) }) { entries ->
                val edit = prefs.edit()
                for ((k, v) in entries) {
                    if (v == null) edit.remove(k) else edit.putString(k, v)
                }
                edit.commit()
            }
        } finally { plain.fill(0) }
    }

    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun getOrCreateKey(): SecretKey =
        (store().getKey(ALIAS, null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).build())
            generateKey()
        }

    private companion object {
        private const val PREFS = "darkline_local_favorites"
        private const val KEY = "sealed_v1"
        private const val ALIAS = "DarkLinePhone.Contacts.Favorites.AES.v1"
        private const val MAX_BYTES = 400_000
        private const val MAX_FAVORITES = 512
        private val AAD = "DarkLine Phone local favorites v1".toByteArray(Charsets.UTF_8)
        private val lock = Any()
        private val rollback = RawPreferenceRollback()
    }
}
