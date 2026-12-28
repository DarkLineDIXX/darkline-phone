// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.businesscard

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal object CardStorage {
    // App-private, excluded from Android backup by the existing application configuration.
    private fun prefs(context: Context) = context.getSharedPreferences("personal_business_card", Context.MODE_PRIVATE)
    private const val ALIAS = "darkline_business_card_v1"
    private fun vault() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    @Synchronized private fun key(create: Boolean): SecretKey {
        val store = vault()
        val existing = store.getKey(ALIAS, null) as? SecretKey
        if (existing != null) return existing
        check(create) { "Card key unavailable" }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build())
            generateKey()
        }
    }
    fun load(context: Context): Map<CardField, String> {
        val raw = prefs(context).getString("fields_encrypted", null) ?: return emptyMap()
        val bytes = Base64.decode(raw, Base64.NO_WRAP)
        require(bytes.size in 29..32768)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        val json = JSONObject(cipher.doFinal(bytes.copyOfRange(12, bytes.size)).toString(Charsets.UTF_8))
        return CardField.entries.associateWith { json.optString(it.name, "").take(it.maxLength) }
    }
    fun save(context: Context, values: Map<CardField, String>): Boolean {
        val json = JSONObject()
        values.forEach { (key, value) -> if (value.isNotBlank()) json.put(key.name, value.take(key.maxLength)) }
        if (json.length() == 0) return prefs(context).edit().remove("fields_encrypted").commit()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(true))
        require(cipher.iv.size == 12)
        val bytes = cipher.iv + cipher.doFinal(json.toString().toByteArray(Charsets.UTF_8))
        return prefs(context).edit().putString("fields_encrypted", Base64.encodeToString(bytes, Base64.NO_WRAP)).commit()
    }

    private fun folder(context: Context) = File(context.cacheDir, "business-card-share")
    private const val DAY_MS = 24 * 60 * 60 * 1000L
    fun cleanup(context: Context, makeRoom: Boolean = false) {
        val directory = folder(context)
        if (!directory.exists()) return
        val files = directory.listFiles() ?: error("Unavailable card cache")
        val now = System.currentTimeMillis()
        files.filter { now - it.lastModified() >= DAY_MS || it.lastModified() > now }.forEach {
            check(it.delete()) { "Card cache cleanup failed" }
        }
        val retained = directory.listFiles()?.sortedByDescending { it.lastModified() }
            ?: error("Unavailable card cache")
        retained.drop(if (makeRoom) 4 else 5).forEach { check(it.delete()) }
    }

    fun shareVcard(context: Context, vcard: String) = share(context, "vcf", "text/x-vcard") {
        it.writeText(vcard, Charsets.UTF_8)
    }
    fun shareQr(context: Context, bitmap: Bitmap) = share(context, "png", "image/png") {
        it.outputStream().use { stream -> check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)) }
    }
    private fun share(context: Context, extension: String, mime: String, writer: (File) -> Unit) {
        cleanup(context, true)
        val directory = folder(context).apply { check(isDirectory || mkdirs()) }
        val file = File(directory, "contact-${UUID.randomUUID()}.$extension")
        try {
            writer(file)
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.businesscard", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newRawUri("Contact", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, null))
        } catch (error: Exception) {
            file.delete()
            throw error
        }
    }
}

class BusinessCardFileProvider : FileProvider()
