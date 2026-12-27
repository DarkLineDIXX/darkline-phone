package com.darkline.phone.sip

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import java.io.File
import android.util.AtomicFile

internal data class SipProfile(val user:String, val registrar:String, val domain:String, val authUser:String, val password:String, val transport:String="TLS", val srtp:Boolean=true, val stun:String="") {
    override fun toString() = "SipProfile(<private>)"
    fun valid() = SipAddress.user(user) && SipAddress.host(registrar) && SipAddress.host(domain) &&
        authUser.length <= 128 && authUser.none { it.isISOControl() } && password.length in 1..1024 &&
        (stun.isBlank() || SipAddress.host(stun)) && transport in setOf("TLS","TCP","UDP") && (!srtp || transport == "TLS")
}
internal class SipVault(ctx: Context) {
    private val alias = "darkline.sip.profile.v1"
    private val store = AtomicFile(File(ctx.noBackupFilesDir, "sip-profile.v1"))
    private fun key(create:Boolean): SecretKey {
        val ks=KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias,null) as? SecretKey)?.let { return it }
        check(create) { "Credential key unavailable" }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    fun read(): SipProfile? {
        val bytes=try { store.openRead().use { it.readBytes() } } catch(_: java.io.FileNotFoundException) { return null }
        require(bytes.size in 29..16384 && bytes[0].toInt()==1)
        val cipher=Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE,key(false),GCMParameterSpec(128,bytes,1,12)) }
        val plain=cipher.doFinal(bytes,13,bytes.size-13)
        return try {
            val obj=JSONObject(plain.toString(Charsets.UTF_8))
            SipProfile(obj.getString("u"),obj.getString("r"),obj.getString("d"),obj.getString("a"),obj.getString("p"),obj.getString("t"),obj.getBoolean("s"),obj.optString("stun","")).also { require(it.valid()) }
        } finally {plain.fill(0)}
    }
    fun save(p:SipProfile) {
        require(p.valid())
        val plain=JSONObject().put("u",p.user).put("r",p.registrar).put("d",p.domain).put("a",p.authUser).put("p",p.password).put("t",p.transport).put("s",p.srtp).put("stun",p.stun).toString().toByteArray()
        val cipher=Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE,key(true)) }
        val bytes=try { cipher.doFinal(plain) } finally {plain.fill(0)}
        require(cipher.iv.size==12)
        val out=store.startWrite()
        try {out.write(1);out.write(cipher.iv);out.write(bytes);store.finishWrite(out)} catch(ex:Exception){store.failWrite(out);throw ex}
    }
    fun forget() { store.delete(); KeyStore.getInstance("AndroidKeyStore").apply {load(null);deleteEntry(alias)} }
}
