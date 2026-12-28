// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.businesscard

import android.app.Activity
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.pm.PackageManager
import android.nfc.NdefMessage
import android.nfc.NdefRecord
import android.nfc.NfcAdapter
import android.nfc.NfcManager
import android.nfc.Tag
import android.nfc.cardemulation.CardEmulation
import android.nfc.cardemulation.HostApduService
import android.nfc.tech.IsoDep
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicLong

internal object CardNfcSession {
    data class Session(val id: Long, val expires: Long, val bytes: ByteArray)
    private val next = AtomicLong()
    @Volatile private var session: Session? = null
    @Synchronized fun start(vcard: String) {
        val ndef = NdefMessage(NdefRecord.createMime("text/x-vcard", vcard.toByteArray(Charsets.UTF_8))).toByteArray()
        require(ndef.size <= NdefTagProtocol.MAX_NDEF_BYTES)
        session = Session(next.incrementAndGet(), SystemClock.elapsedRealtime() + 60_000, ndef)
    }
    @Synchronized fun stop() { session = null }
    fun active(): Session? = session?.takeIf { SystemClock.elapsedRealtime() < it.expires }
}

/** No card data is stored in a service, and there is no active session after process death. */
class BusinessCardNfcService : HostApduService() {
    private var generation = -1L
    private var tag: NdefTagProtocol? = null

    override fun processCommandApdu(commandApdu: ByteArray?, extras: Bundle?): ByteArray {
        val session = CardNfcSession.active()
        val keyguard = getSystemService(KeyguardManager::class.java)
        val power = getSystemService(PowerManager::class.java)
        if (session == null || keyguard == null || keyguard.isDeviceLocked || power?.isInteractive != true) {
            onDeactivated(0)
            return NdefTagProtocol.DENIED
        }
        if (generation != session.id) {
            generation = session.id
            tag = NdefTagProtocol(session.bytes)
        }
        return commandApdu?.let { tag?.response(it) } ?: NdefTagProtocol.DENIED
    }

    override fun onDeactivated(reason: Int) {
        generation = -1
        tag = null
    }
}

internal class CardNfc(private val activity: Activity) {
    private val adapter = activity.getSystemService(NfcManager::class.java)?.defaultAdapter
    private var preferred = false
    private var reading = false
    @Volatile private var readToken = 0L
    val available get() = adapter?.isEnabled == true
    val canSend get() = available &&
        activity.packageManager.hasSystemFeature(PackageManager.FEATURE_NFC_HOST_CARD_EMULATION)

    fun startSend(vcard: String): Boolean {
        stop()
        val nfc = adapter ?: return false
        if (!canSend) return false
        return try {
            preferred = CardEmulation.getInstance(nfc).setPreferredService(
                activity, ComponentName(activity, BusinessCardNfcService::class.java)
            )
            if (preferred) CardNfcSession.start(vcard)
            preferred
        } catch (_: Exception) {
            stop()
            false
        }
    }

    fun startRead(result: (String?) -> Unit): Boolean {
        stop()
        val nfc = adapter ?: return false
        if (!available) return false
        val token = ++readToken
        return try {
            nfc.enableReaderMode(activity, { tag ->
                val card = runCatching { read(tag) }.getOrNull()
                activity.runOnUiThread {
                    if (reading && token == readToken) {
                        stop()
                        result(card)
                    }
                }
            }, NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK, null)
            reading = true
            true
        } catch (_: Exception) {
            stop()
            false
        }
    }

    fun stop() {
        CardNfcSession.stop()
        readToken++
        if (reading) runCatching { adapter?.disableReaderMode(activity) }
        if (preferred) runCatching { adapter?.let { CardEmulation.getInstance(it).unsetPreferredService(activity) } }
        reading = false
        preferred = false
    }

    private fun read(tag: Tag): String {
        val dep = IsoDep.get(tag) ?: error("Unsupported NFC tag")
        dep.use {
            dep.connect()
            dep.timeout = 2000
            fun exchange(command: ByteArray): ByteArray {
                val response = dep.transceive(command)
                require(response.size >= 2 &&
                    response.copyOfRange(response.size - 2, response.size).contentEquals(NdefTagProtocol.OK))
                return response.copyOf(response.size - 2)
            }
            exchange(NdefTagProtocol.SELECT_AID)
            exchange(NdefTagProtocol.SELECT_NDEF)
            val length = exchange(NdefTagProtocol.readCommand(0, 2))
            require(length.size == 2)
            val count = ((length[0].toInt() and 255) shl 8) or (length[1].toInt() and 255)
            require(count in 1..NdefTagProtocol.MAX_NDEF_BYTES)
            val bytes = ByteArray(count)
            var offset = 0
            while (offset < count) {
                val size = minOf(READ_CHUNK, count - offset)
                val part = exchange(NdefTagProtocol.readCommand(offset + 2, size))
                require(part.size == size)
                part.copyInto(bytes, offset)
                offset += size
            }
            val record = NdefMessage(bytes).records.single()
            require(record.tnf == NdefRecord.TNF_MIME_MEDIA &&
                record.type.toString(Charsets.US_ASCII).lowercase(java.util.Locale.ROOT) in setOf("text/x-vcard", "text/vcard"))
            val value = Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(record.payload)).toString()
            require(BusinessCard.validReceived(value))
            return value
        }
    }
    private companion object { const val READ_CHUNK = 200 }
}
