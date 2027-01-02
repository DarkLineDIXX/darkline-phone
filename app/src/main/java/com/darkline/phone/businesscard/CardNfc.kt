// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.businesscard

import com.darkline.phone.diagnostics.DiagnosticRuntime
import com.darkline.phone.diagnostics.DiagnosticEvent
import com.darkline.phone.diagnostics.DiagnosticStage
import com.darkline.phone.diagnostics.DiagnosticOutcome
import com.darkline.phone.diagnostics.DiagnosticReason
import com.darkline.phone.diagnostics.DiagnosticOperation

import android.app.Activity
import android.content.Context
import android.media.AudioManager
import android.Manifest
import android.annotation.SuppressLint
import android.telecom.TelecomManager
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
import com.darkline.phone.telecom.Session

/** Refuse transfers while locked, not interactive, or a known call/communication is active.
 * No permission is requested here. If phone-state access was granted, also confirm Telecom idle. */
@SuppressLint("MissingPermission")
internal fun safeCardExchange(context: Context): Boolean = runCatching {
    if (Session.stream.value.calls.isNotEmpty()) return@runCatching false
    val keyguard = context.getSystemService(KeyguardManager::class.java) ?: return@runCatching false
    if (keyguard.isDeviceLocked || keyguard.isKeyguardLocked ||
        context.getSystemService(PowerManager::class.java)?.isInteractive != true) return@runCatching false
    if (context.getSystemService(AudioManager::class.java)?.mode != AudioManager.MODE_NORMAL) return@runCatching false
    if (context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED &&
        context.getSystemService(TelecomManager::class.java)?.isInCall != false) return@runCatching false
    true
}.getOrDefault(false)

internal object CardNfcSession {
    data class Session(val id: Long, val expires: Long, val bytes: ByteArray, val isForegroundAllowed: () -> Boolean, val trace: DiagnosticOperation)
    private val next = AtomicLong()
    @Volatile private var session: Session? = null
    @Synchronized fun start(vcard: String, isForegroundAllowed: () -> Boolean, trace: DiagnosticOperation) {
        val ndef = NdefMessage(NdefRecord.createMime("text/x-vcard", vcard.toByteArray(Charsets.UTF_8))).toByteArray()
        if (ndef.size > NdefTagProtocol.MAX_NDEF_BYTES) { ndef.fill(0); error("Oversized NFC card") }
        stop()
        session = Session(next.incrementAndGet(), SystemClock.elapsedRealtime() + 60_000, ndef, isForegroundAllowed, trace)
    }
    @Synchronized fun stop(reason: DiagnosticReason = DiagnosticReason.CANCELLED_BY_SYSTEM) {
        val old = session ?: return
        old.bytes.fill(0)
        session = null
        old.trace.mark(DiagnosticStage.RELEASE, DiagnosticOutcome.OK, reason)
    }
    @Synchronized fun active(): Session? {
        val current = session ?: return null
        if (SystemClock.elapsedRealtime() >= current.expires || !runCatching(current.isForegroundAllowed).getOrDefault(false) || com.darkline.phone.telecom.Session.stream.value.calls.isNotEmpty()) {
            stop(if (SystemClock.elapsedRealtime() >= current.expires) DiagnosticReason.TIMEOUT else DiagnosticReason.BACKGROUND); return null
        }
        return current
    }
}

/** No card data is stored in a service, and there is no active session after process death. */
class BusinessCardNfcService : HostApduService() {
    private var generation = -1L
    private var tag: NdefTagProtocol? = null
    private var responseReported = false

    override fun processCommandApdu(commandApdu: ByteArray?, extras: Bundle?): ByteArray {
        val session = CardNfcSession.active()
        if (session == null || !safeCardExchange(this)) {
            CardNfcSession.stop()
            onDeactivated(0)
            return NdefTagProtocol.DENIED
        }
        if (generation != session.id) {
            tag?.clear()
            generation = session.id
            responseReported = false
            tag = NdefTagProtocol(session.bytes)
        }
        val response = commandApdu?.let { tag?.response(it) } ?: NdefTagProtocol.DENIED
        if (CardNfcSession.active()?.id != session.id || !safeCardExchange(this)) {
            response.fill(0); CardNfcSession.stop(); onDeactivated(0); return NdefTagProtocol.DENIED
        }
        if (!responseReported && response.size >= 2 &&
            response[response.size - 2] == NdefTagProtocol.OK[0] && response.last() == NdefTagProtocol.OK[1]) {
            responseReported = true
            // A successful local APDU response is only evidence of reader interaction, not full delivery.
            session.trace.mark(DiagnosticStage.DISPATCH, DiagnosticOutcome.OK)
        }
        return response
    }

    override fun onDeactivated(reason: Int) {
        if (generation != -1L) CardNfcSession.active()?.takeIf { it.id == generation }
            ?.trace?.mark(DiagnosticStage.RESULT,
                if (responseReported) DiagnosticOutcome.UNKNOWN else DiagnosticOutcome.CANCELLED,
                if (responseReported) null else DiagnosticReason.CANCELLED_BY_SYSTEM)
        // A reader interaction is not evidence of delivery, even after deactivation.
        generation = -1
        responseReported = false
        tag?.clear()
        tag = null
    }
    override fun onDestroy() { onDeactivated(0); CardNfcSession.stop(); super.onDestroy() }
}

internal class CardNfc(private val activity: Activity) {
    private val adapter = activity.getSystemService(NfcManager::class.java)?.defaultAdapter
    private var preferred = false
    private var reading = false
    private var readTrace: DiagnosticOperation? = null
    @Volatile private var readToken = 0L
    @Volatile private var readDeadline = 0L
    val available get() = adapter?.isEnabled == true
    val canSend get() = available &&
        activity.packageManager.hasSystemFeature(PackageManager.FEATURE_NFC_HOST_CARD_EMULATION)

    fun startSend(vcard: String, foregroundAllowed: () -> Boolean = { activity.hasWindowFocus() &&
        (activity as? androidx.lifecycle.LifecycleOwner)?.lifecycle?.currentState?.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) == true }): Boolean {
        stop()
        val trace = DiagnosticRuntime.operation(DiagnosticEvent.NFC_SHARE)
        trace.mark(DiagnosticStage.REQUEST, DiagnosticOutcome.BEGIN)
        fun blocked(reason: DiagnosticReason): Boolean {
            trace.mark(DiagnosticStage.SAFETY, DiagnosticOutcome.BLOCKED, reason)
            return false
        }
        val nfc = adapter ?: return blocked(DiagnosticReason.UNSUPPORTED)
        if (!canSend) return blocked(DiagnosticReason.NOT_AVAILABLE)
        if (!safeCardExchange(activity) || !foregroundAllowed()) return blocked(DiagnosticReason.DENIED)
        return try {
            preferred = CardEmulation.getInstance(nfc).setPreferredService(
                activity, ComponentName(activity, BusinessCardNfcService::class.java)
            )
            if (preferred) CardNfcSession.start(vcard, foregroundAllowed, trace)
            preferred.also { ready -> trace.mark(DiagnosticStage.START,
                if (ready) DiagnosticOutcome.OK else DiagnosticOutcome.BLOCKED, if (ready) null else DiagnosticReason.DENIED) }
        } catch (error: Exception) {
            stop()
            trace.mark(DiagnosticStage.START, DiagnosticOutcome.FAILED, DiagnosticReason.INIT_FAILED, failure = error)
            false
        }
    }

    fun startRead(result: (String?) -> Unit): Boolean {
        stop()
        val trace = DiagnosticRuntime.operation(DiagnosticEvent.NFC_READ)
        trace.mark(DiagnosticStage.REQUEST, DiagnosticOutcome.BEGIN)
        fun blocked(reason: DiagnosticReason): Boolean {
            trace.mark(DiagnosticStage.SAFETY, DiagnosticOutcome.BLOCKED, reason)
            return false
        }
        val nfc = adapter ?: return blocked(DiagnosticReason.UNSUPPORTED)
        if (!available) return blocked(DiagnosticReason.NOT_AVAILABLE)
        if (!safeCardExchange(activity)) return blocked(DiagnosticReason.DENIED)
        val token = ++readToken
        readDeadline = SystemClock.elapsedRealtime() + 60_000L
        return try {
            nfc.enableReaderMode(activity, { tag ->
                val card = runCatching { read(tag, token) }.onFailure { error ->
                    trace.mark(DiagnosticStage.RESULT, DiagnosticOutcome.FAILED, DiagnosticReason.IO_FAILED, failure = error)
                }.getOrNull()
                activity.runOnUiThread {
                    if (reading && token == readToken && SystemClock.elapsedRealtime() < readDeadline && safeCardExchange(activity)) {
                        readTrace = null
                        stop()
                        trace.mark(DiagnosticStage.COMPLETE, if (card != null) DiagnosticOutcome.OK else DiagnosticOutcome.FAILED,
                            if (card != null) null else DiagnosticReason.IO_FAILED)
                        result(card)
                    }
                }
            }, NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK, null)
            reading = true
            readTrace = trace
            trace.mark(DiagnosticStage.START, DiagnosticOutcome.OK)
            true
        } catch (error: Exception) {
            stop()
            trace.mark(DiagnosticStage.START, DiagnosticOutcome.FAILED, DiagnosticReason.INIT_FAILED, failure = error)
            false
        }
    }

    fun stop() {
        CardNfcSession.stop()
        readToken++
        readDeadline = 0L
        val trace = readTrace
        readTrace = null
        if (reading) runCatching { adapter?.disableReaderMode(activity) }
            .onFailure { trace?.mark(DiagnosticStage.RELEASE, DiagnosticOutcome.FAILED, DiagnosticReason.IO_FAILED, failure = it) }
            .onSuccess { trace?.mark(DiagnosticStage.RELEASE, DiagnosticOutcome.OK, DiagnosticReason.CANCELLED_BY_SYSTEM) }
        if (preferred) runCatching { adapter?.let { CardEmulation.getInstance(it).unsetPreferredService(activity) } }
            .onFailure { DiagnosticRuntime.operation(DiagnosticEvent.NFC_SHARE)
                .mark(DiagnosticStage.RELEASE, DiagnosticOutcome.FAILED, DiagnosticReason.IO_FAILED, failure = it) }
        reading = false
        preferred = false
    }

    private fun read(tag: Tag, token: Long): String {
        fun checkActive() = check(token == readToken && SystemClock.elapsedRealtime() < readDeadline && safeCardExchange(activity))
        checkActive()
        val dep = IsoDep.get(tag) ?: error("Unsupported NFC tag")
        dep.use {
            dep.connect()
            dep.timeout = 2000
            fun exchange(command: ByteArray): ByteArray {
                checkActive()
                val response = dep.transceive(command)
                checkActive()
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
            checkActive()
            require(BusinessCard.validReceived(value))
            return value
        }
    }
    private companion object { const val READ_CHUNK = 200 }
}
