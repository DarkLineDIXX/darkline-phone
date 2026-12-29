// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.telecom.PhoneAccountHandle
import android.util.Base64
import com.darkline.phone.screening.RawPreferenceRollback
import org.json.JSONObject
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal enum class SimPreferenceMode { SYSTEM, ASK, SPECIFIC }

internal data class SimPreference(val mode: SimPreferenceMode, val fingerprint: String? = null) {
    init {
        require((mode == SimPreferenceMode.SPECIFIC) == (fingerprint != null))
        require(fingerprint == null || fingerprint.matches(FINGERPRINT_FORMAT))
    }
}

internal data class SimAlias(val label: String, val colorIndex: Int) {
    init {
        require(label.isNotBlank() && label.length <= 40 && label.none { it.isISOControl() })
        require(colorIndex in 0..7)
    }
}

internal sealed interface SimRouting {
    data object Ask : SimRouting
    data object SystemDefault : SimRouting
    data class Specific(val handle: PhoneAccountHandle) : SimRouting
}

private val FINGERPRINT_FORMAT = Regex("[0-9a-f]{64}")

/** Distinguish a full enabled system handle, never a list index or carrier label.
 * Only the hash is stored, inside the encrypted preferences, not ICCID or IMSI. */
internal fun simAccountFingerprint(handle: PhoneAccountHandle): String {
    val digest = MessageDigest.getInstance("SHA-256")
    for (field in listOf(handle.componentName.flattenToString(), handle.id, handle.userHandle.toString())) {
        val bytes = field.toByteArray(Charsets.UTF_8)
        digest.update(ByteBuffer.allocate(4).putInt(bytes.size).array())
        digest.update(bytes)
    }
    return digest.digest().joinToString("") { String.format(Locale.ROOT, "%02x", it.toInt() and 255) }
}

internal fun resolveSimPreference(preference: SimPreference, accounts: List<PhoneAccountHandle>): SimRouting =
    when (preference.mode) {
        SimPreferenceMode.ASK -> SimRouting.Ask
        SimPreferenceMode.SYSTEM -> SimRouting.SystemDefault
        SimPreferenceMode.SPECIFIC -> accounts.distinct().filter {
            runCatching { simAccountFingerprint(it) == preference.fingerprint }.getOrDefault(false)
        }.singleOrNull()?.let { SimRouting.Specific(it) } ?: SimRouting.Ask
    }

/** Device-local explicit choices. A moved/replaced or ambiguous handle is never silently
 * remapped. A corrupt file/invalidated key fails to Ask, and mutation does not overwrite it.
 * All methods perform blocking Keystore/shared-preference I/O: call off the UI thread. */
internal class SimPreferenceStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private data class State(
        val global: SimPreference = SimPreference(SimPreferenceMode.ASK),
        val contacts: Map<String, SimPreference> = emptyMap(),
        val aliases: Map<String, SimAlias> = emptyMap(),
    )

    fun global(): SimPreference = synchronized(lock) {
        runCatching { load().global }.getOrDefault(SimPreference(SimPreferenceMode.ASK))
    }

    fun contact(lookupKey: String?, raw: String, region: String?): SimPreference? = synchronized(lock) {
        val key = contactKey(lookupKey, raw, region) ?: return null
        runCatching { load().contacts[key] }.getOrNull()
    }

    fun resolve(lookupKey: String?, raw: String, region: String?,
        accounts: List<PhoneAccountHandle>): SimRouting = synchronized(lock) {
        runCatching {
            val current = load()
            val key = contactKey(lookupKey, raw, region)
            resolveSimPreference(key?.let(current.contacts::get) ?: current.global, accounts)
        }.getOrDefault(SimRouting.Ask)
    }

    /** Expose an explicit failure instead of confusing unreadable data with a fresh store. */
    fun isReadable(): Boolean = synchronized(lock) { runCatching { load() }.isSuccess }

    fun setGlobal(mode: SimPreferenceMode, handle: PhoneAccountHandle? = null): Boolean {
        val value = preference(mode, handle) ?: return false
        return mutate { it.copy(global = value) }
    }

    fun setContact(lookupKey: String?, raw: String, region: String?, mode: SimPreferenceMode,
        handle: PhoneAccountHandle? = null): Boolean {
        val key = contactKey(lookupKey, raw, region) ?: return false
        val value = preference(mode, handle) ?: return false
        return mutate { current ->
            require(key in current.contacts || current.contacts.size < MAX_CONTACTS)
            current.copy(contacts = current.contacts + (key to value))
        }
    }

    fun clearContact(lookupKey: String?, raw: String, region: String?): Boolean {
        val key = contactKey(lookupKey, raw, region) ?: return false
        return mutate { it.copy(contacts = it.contacts - key) }
    }

    fun alias(handle: PhoneAccountHandle): SimAlias? = synchronized(lock) {
        runCatching { load().aliases[simAccountFingerprint(handle)] }.getOrNull()
    }

    fun setAlias(handle: PhoneAccountHandle, label: String, colorIndex: Int): Boolean {
        val value = runCatching { SimAlias(label.trim(), colorIndex) }.getOrNull() ?: return false
        val key = runCatching { simAccountFingerprint(handle) }.getOrNull() ?: return false
        return mutate { current ->
            require(key in current.aliases || current.aliases.size < MAX_ALIASES)
            current.copy(aliases = current.aliases + (key to value))
        }
    }

    fun clearAlias(handle: PhoneAccountHandle): Boolean {
        val key = runCatching { simAccountFingerprint(handle) }.getOrNull() ?: return false
        return mutate { it.copy(aliases = it.aliases - key) }
    }

    private fun preference(mode: SimPreferenceMode, handle: PhoneAccountHandle?): SimPreference? = runCatching {
        require((mode == SimPreferenceMode.SPECIFIC) == (handle != null))
        SimPreference(mode, handle?.let(::simAccountFingerprint))
    }.getOrNull()

    private fun contactKey(lookupKey: String?, raw: String, region: String?): String? {
        if (lookupKey == null || lookupKey.isBlank() || lookupKey.length > 512 ||
            lookupKey.any { it.isISOControl() }) return null
        val e164 = strictCanonicalNumber(raw, region) ?: return null
        return "$lookupKey\u0000$e164"
    }

    private fun mutate(transform: (State) -> State): Boolean = synchronized(lock) {
        runCatching {
            val current = load() // Do not recreate unreadable previous choices.
            val replacement = transform(current)
            save(replacement)
        }.getOrDefault(false)
    }

    private fun load(): State {
        val encoded = rollback.read(KEY) { prefs.getString(it, null) } ?: return State()
        require(encoded.length <= 2L * MAX_BYTES)
        val bytes = Base64.decode(encoded, Base64.NO_WRAP)
        require(bytes.size in 29..(MAX_BYTES + 28))
        val key = keyStore().getKey(ALIAS, null) as? SecretKey ?: error("SIM preference key unavailable")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        cipher.updateAAD(AAD)
        val plain = cipher.doFinal(bytes, 12, bytes.size - 12)
        try {
            val json = JSONObject(plain.toString(Charsets.UTF_8))
            require(json.get("version") == 1)
            val contacts = json.getJSONObject("contacts")
            val aliases = json.getJSONObject("aliases")
            require(contacts.length() <= MAX_CONTACTS && aliases.length() <= MAX_ALIASES)
            return State(
                decodePreference(json.getJSONObject("global")),
                contacts.keys().asSequence().associateWith { k ->
                    val split = k.split('\u0000')
                    require(split.size == 2 && contactKey(split[0], split[1], null) == k)
                    decodePreference(contacts.getJSONObject(k))
                },
                aliases.keys().asSequence().associateWith { k ->
                    require(k.matches(FINGERPRINT_FORMAT))
                    val a = aliases.getJSONObject(k)
                    SimAlias(a.get("label") as? String ?: error("Invalid alias"),
                        a.get("color") as? Int ?: error("Invalid color"))
                },
            )
        } finally { plain.fill(0) }
    }

    private fun save(state: State): Boolean {
        val contacts = JSONObject()
        state.contacts.forEach { (key, v) -> contacts.put(key, encodePreference(v)) }
        val aliases = JSONObject()
        state.aliases.forEach { (key, v) -> aliases.put(key, JSONObject().put("label", v.label).put("color", v.colorIndex)) }
        val plain = JSONObject().put("version", 1)
            .put("global", encodePreference(state.global)).put("contacts", contacts)
            .put("aliases", aliases).toString().toByteArray(Charsets.UTF_8)
        try {
            require(plain.size <= MAX_BYTES)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            cipher.updateAAD(AAD)
            require(cipher.iv.size == 12)
            val encoded = Base64.encodeToString(cipher.iv + cipher.doFinal(plain), Base64.NO_WRAP)
            return rollback.replace(mapOf(KEY to encoded), { prefs.getString(it, null) }) { entries ->
                val edit = prefs.edit()
                for ((key, value) in entries) {
                    if (value == null) edit.remove(key) else edit.putString(key, value)
                }
                edit.commit()
            }
        } finally { plain.fill(0) }
    }

    private fun encodePreference(value: SimPreference): JSONObject = JSONObject().put("mode", value.mode.name).apply {
        value.fingerprint?.let { put("fingerprint", it) }
    }

    private fun decodePreference(json: JSONObject): SimPreference = SimPreference(
        SimPreferenceMode.valueOf(json.get("mode") as? String ?: error("Invalid mode")),
        if (json.has("fingerprint")) json.get("fingerprint") as? String ?: error("Invalid handle") else null,
    )

    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun getOrCreateKey(): SecretKey =
        (keyStore().getKey(ALIAS, null) as? SecretKey) ?: KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore",
        ).run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build())
            generateKey()
        }

    private companion object {
        private const val PREFS = "darkline_sim_preferences"
        private const val KEY = "sealed_v1"
        private const val ALIAS = "DarkLinePhone.SIM.Preferences.AES.v1"
        private const val MAX_CONTACTS = 2_000
        private const val MAX_ALIASES = 32
        private const val MAX_BYTES = 1_800_000
        private val AAD = "DarkLine Phone SIM preferences v1".toByteArray(Charsets.UTF_8)
        private val lock = Any()
        private val rollback = RawPreferenceRollback()
    }
}
