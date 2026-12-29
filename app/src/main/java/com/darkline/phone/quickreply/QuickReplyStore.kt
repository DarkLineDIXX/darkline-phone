// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.quickreply

import android.app.KeyguardManager
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.darkline.phone.R
import com.darkline.phone.businesscard.CardField
import com.darkline.phone.businesscard.CardStorage
import com.darkline.phone.businesscard.TelegramPublicLink
import org.json.JSONArray
import org.json.JSONObject
import com.darkline.phone.businesscard.SocialPublicLink
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Local encrypted preferences only; absent from the app's portable backup whitelist. No SMS or network API. */
internal object QuickReplyStore {
    private const val PREFS = "quick_reply_templates_v1"
    private const val ALIAS = "darkline_quick_replies_v1"
    private const val KEY = "templates_encrypted"
    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val change = AtomicLong()
    val revision: Long get() = change.get()
    fun markChanged() { change.incrementAndGet() }
    fun newId(): String = UUID.randomUUID().toString()
    private fun genericDefaults(context: Context) = listOf(
        ReplyTemplate("default-busy", context.getString(R.string.quick_reply_default_busy)),
        ReplyTemplate("default-later", context.getString(R.string.quick_reply_default_later)),
        ReplyTemplate("default-message", context.getString(R.string.quick_reply_default_message)),
    )
    fun defaults(context: Context): List<ReplyTemplate> = genericDefaults(context) +
        ReplyTemplate("default-social", context.getString(R.string.quick_reply_default_social), setOf("telegram"))
    fun allowPersonalLinksOnLock(context: Context): Boolean = runCatching { prefs(context).getBoolean("allow_personal_on_lock", false) }.getOrDefault(false)
    fun setAllowPersonalLinksOnLock(context: Context, value: Boolean): Boolean {
        markChanged()
        return try { prefs(context).edit().putBoolean("allow_personal_on_lock", value).commit() }
        finally { markChanged() }
    }
    @Synchronized private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = store.getKey(ALIAS, null) as? SecretKey
        if (existing != null) return existing
        check(create) { "Template key unavailable" }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build())
            generateKey()
        }
    }

    /** Blocking IO. Do not call on the main thread. A malformed or lost key is not silently reset. */
    fun load(context: Context): List<ReplyTemplate> {
        val encoded = prefs(context).getString(KEY, null) ?: return defaults(context)
        require(encoded.length <= 48_000)
        val bytes = Base64.decode(encoded, Base64.NO_WRAP)
        require(bytes.size in 29..32768)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        val array = JSONArray(cipher.doFinal(bytes.copyOfRange(12, bytes.size)).toString(Charsets.UTF_8))
        require(array.length() <= QuickReplyPolicy.MAX_COUNT)
        val values = List(array.length()) { index ->
            when(val item = array.get(index)) {
                is String -> requireNotNull(QuickReplyPolicy.legacy("legacy-$index", item))
                is JSONObject -> {
                    val body = item.get("body") as? String ?: error("Invalid template")
                    val channels = item.getJSONArray("channels")
                    require(channels.length() <= QuickReplyPolicy.MAX_CHANNELS)
                    val selected = List(channels.length()) { channels.getString(it).let { value ->
                        if (value in setOf("TELEGRAM","WHATSAPP","INSTAGRAM","FACEBOOK","EMAIL")) value.lowercase(Locale.ROOT) else value
                    } }
                    require(selected.distinct().size == selected.size)
                    ReplyTemplate(item.optString("id", "legacy-$index"), body, selected.toCollection(linkedSetOf()))
                }
                else -> error("Invalid template")
            }
        }
        return requireNotNull(QuickReplyPolicy.normalizeAll(values))
    }

    fun save(context: Context, values: List<ReplyTemplate>): Boolean {
        markChanged()
        try {
            val valid = QuickReplyPolicy.normalizeAll(values) ?: return false
            val json = JSONArray()
            valid.forEach { template ->
                val channels = JSONArray()
                template.channels.forEach { channels.put(it) }
                json.put(JSONObject().put("id", template.id).put("body", template.body).put("channels", channels))
            }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key(true))
            require(cipher.iv.size == 12)
            val bytes = cipher.iv + cipher.doFinal(json.toString().toByteArray(Charsets.UTF_8))
            require(bytes.size in 29..32768)
            return prefs(context).edit().putString(KEY, Base64.encodeToString(bytes, Base64.NO_WRAP)).commit()
        } finally { markChanged() }
    }

    /** Only on explicit user reset. Defaults track the app's current locale. */
    fun reset(context: Context): Boolean {
        markChanged()
        return try { prefs(context).edit().remove(KEY).commit() } finally { markChanged() }
    }

    /** Own saved card only. Built-in contact slots are stable even when currently empty. */
    fun contacts(context: Context): List<ReplyContact> {
        val profile = runCatching { CardStorage.loadProfile(context) }.getOrNull()
        val fields = profile?.fields.orEmpty()
        val telegram = TelegramPublicLink.fromCard(fields[CardField.TELEGRAM].orEmpty(),
            listOf(fields[CardField.LINK].orEmpty(), fields[CardField.LINK2].orEmpty()))
        val primary = fields[CardField.EMAIL].orEmpty()
        val email = (primary.ifBlank { fields[CardField.EMAIL2].orEmpty() }).trim()
        val emailShape = Regex("[A-Za-z0-9.!#$%&'*+/=?^_`{|}~-]+@[A-Za-z0-9](?:[A-Za-z0-9.-]*[A-Za-z0-9])?\\.[A-Za-z]{2,63}")
        val validEmail = email.takeIf { it.length <= 254 && emailShape.matches(it) && ".." !in it &&
            !it.startsWith(".") && !it.substringBefore("@").endsWith(".") }
        return listOf(
            ReplyContact("telegram", context.getString(R.string.quick_reply_channel_telegram), telegram),
            ReplyContact("whatsapp", context.getString(R.string.quick_reply_channel_whatsapp), SocialPublicLink.normalize(CardField.WHATSAPP, fields[CardField.WHATSAPP].orEmpty())),
            ReplyContact("instagram", context.getString(R.string.quick_reply_channel_instagram), SocialPublicLink.normalize(CardField.INSTAGRAM, fields[CardField.INSTAGRAM].orEmpty())),
            ReplyContact("facebook", context.getString(R.string.quick_reply_channel_facebook), SocialPublicLink.normalize(CardField.FACEBOOK, fields[CardField.FACEBOOK].orEmpty())),
            ReplyContact("email", context.getString(R.string.quick_reply_channel_email), validEmail),
        ) + profile?.socials.orEmpty().map { ReplyContact(it.id, it.name, it.url) }
    }

    /** IO only: stable ID and exact text, current device keyguard is checked independently. */
    fun choices(context: Context, locked: Boolean): List<ReplyChoice> = runCatching {
        val actualLocked = runCatching {
            context.getSystemService(KeyguardManager::class.java)?.let {
                it.isDeviceLocked || it.isKeyguardLocked
            } ?: true
        }.getOrDefault(true)
        val allowPersonalized = !(locked || actualLocked) || allowPersonalLinksOnLock(context)
        QuickReplyPolicy.choices(load(context), genericDefaults(context),
            if (allowPersonalized) contacts(context) else emptyList(), allowPersonalized)
    }.getOrDefault(emptyList())

    fun isCurrentChoice(context: Context, templateId: String, text: String, locked: Boolean): Boolean =
        choices(context, locked).any { it.id == templateId && it.text == text }

    fun replies(context: Context, allowTelegram: Boolean): List<String> =
        choices(context, locked = !allowTelegram).map { it.text }
}
