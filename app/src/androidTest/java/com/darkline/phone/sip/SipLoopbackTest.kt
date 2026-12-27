// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.sip

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.darkline.phone.media.MediaPreferences
import com.darkline.phone.media.RecordingArchive
import com.darkline.phone.ui.MainActivity
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Opt-in test for a disposable emulator/host only. No public networks or real call destinations. */
@RunWith(AndroidJUnit4::class)
class SipLoopbackTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val instrument get() = InstrumentationRegistry.getInstrumentation()
    private val state get() = SipActions.state.value
    private val endpoint = "10.0.2.2"
    private fun control(command: String): Boolean = Socket().use { socket ->
        socket.connect(InetSocketAddress(endpoint, 15061), 5000)
        socket.soTimeout = 7000
        socket.getOutputStream().write((command + "\n").toByteArray(Charsets.US_ASCII))
        socket.getOutputStream().flush()
        socket.getInputStream().bufferedReader().readLine() == "OK"
    }
    private fun waitFor(label: String, timeoutMs: Long = 30_000, ready: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < end) {
            if (ready()) return
            SystemClock.sleep(100)
        }
        // Safe synthetic-only test account identifiers and non-secret state.
        fail("Timeout: $label; running=${state.running}, registration=${state.registration}, phase=${state.phase}, error=${state.error}")
    }
    private fun command(action: String, arg: String? = null, token: String? = state.callToken) {
        instrument.runOnMainSync { SipActions.send(context, action, arg, token) }
    }
    private fun grant(permission: String) {
        if (context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            instrument.uiAutomation.grantRuntimePermission(context.packageName, permission)
        }
        assertEquals(PackageManager.PERMISSION_GRANTED, context.checkSelfPermission(permission))
    }

    @Test fun digestRegistrationOutgoingAndIncomingCallsWithRemoteTone() {
        assumeTrue("Run through local fixture script", InstrumentationRegistry.getArguments().getString("sipLoopback") == "true")
        assertTrue("Synthetic emulator only; explicit acceptance must never be reported as skipped", Build.FINGERPRINT.contains("generic", true) || Build.FINGERPRINT.contains("sdk_gphone", true) || Build.MODEL.contains("sdk", true) || Build.HARDWARE in setOf("ranchu", "goldfish"))
        if (Build.VERSION.SDK_INT >= 37) grant(SipAddress.LOCAL_NETWORK_PERMISSION)
        assertTrue("PBX must be idle", control("idle"))
        grant(Manifest.permission.READ_PHONE_STATE)
        grant(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) grant(Manifest.permission.POST_NOTIFICATIONS)
        val vault = SipVault(context)
        assertNull("Refuse to overwrite an existing SIP profile", vault.read())
        assertFalse("SIP service must not be active", state.running)
        val prefs = MediaPreferences(context)
        val savedAuto = prefs.autoRecordSip
        val savedAnswer = prefs.answeringEnabled
        val archive = RecordingArchive(context)
        val originalIds = archive.listEntries().map { it.id }.toSet()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            try {
                prefs.autoRecordSip = false
                prefs.answeringEnabled = false
                val profile = SipProfile("dlp-fixture", "$endpoint:15060", "$endpoint:15060", "dlp-fixture", "darkline-synthetic-fixture-only", "TCP", false)
                vault.save(profile)
                assertEquals(profile, vault.read())
                scenario.onActivity { SipActions.send(it, SipActions.START) }
                waitFor("SIP digest registration", 45_000) { state.registered }
                assertTrue("PBX confirms registered contact", control("registered"))

                command(SipActions.DIAL, "tone-test@$endpoint:15060", null)
                waitFor("outgoing streams") { state.phase == "StreamsRunning" }
                val outgoingToken = requireNotNull(state.callToken)
                assertFalse("Local fixture deliberately tests legacy TCP/RTP only", state.encrypted)
                command(SipActions.RECORD, token = outgoingToken)
                waitFor("native SDK recording begins") { state.recording }
                // The remote PBX sends generated 997 Hz audio; no file is injected into the app.
                SystemClock.sleep(3500)
                // Exercise the real Stop recording action before the actual hangup; no fixture audio is injected into the app.
                command(SipActions.RECORD, token = outgoingToken)
                waitFor("native SDK recording finalized") { !state.recording && state.recordedSegment }
                command(SipActions.END, token = outgoingToken)
                waitFor("outgoing released") { state.callToken == null }
                waitFor("PBX outgoing channel released") { control("idle") }
                waitFor("encrypted local recording committed") { archive.listEntries().any { it.id !in originalIds && it.source == "sip" } }
                val entry = archive.listEntries().first { it.id !in originalIds && it.source == "sip" }
                val data = ByteArrayOutputStream().use { out -> archive.export(entry.id, out); out.toByteArray() }
                try { assertTrue("Recording must contain the actual PBX's 997 Hz remote signal", containsFixtureTone(data)) }
                finally { data.fill(0) }

                assertTrue("Request incoming call from local PBX", control("originate"))
                waitFor("incoming call", 40_000) { state.phase in setOf("IncomingReceived", "IncomingEarlyMedia") }
                val incomingToken = requireNotNull(state.callToken)
                assertNotEquals("New call must use a new token", outgoingToken, incomingToken)
                // A stale intent must not answer or end this real second call.
                command(SipActions.END, token = outgoingToken)
                command(SipActions.ACCEPT, token = outgoingToken)
                SystemClock.sleep(500)
                assertEquals(incomingToken, state.callToken)
                assertTrue(state.phase in setOf("IncomingReceived", "IncomingEarlyMedia"))
                command(SipActions.ACCEPT, token = incomingToken)
                waitFor("incoming streams") { state.phase == "StreamsRunning" }
                command(SipActions.MUTE, token = incomingToken)
                waitFor("incoming mute control") { state.muted }
                command(SipActions.MUTE, token = incomingToken)
                waitFor("incoming unmute control") { !state.muted }
                command(SipActions.END, token = incomingToken)
                waitFor("incoming released") { state.callToken == null }
                waitFor("PBX incoming channel released") { control("idle") }
                command(SipActions.STOP, token = null)
                waitFor("service stopped") { !state.running }
            } finally {
                if (state.callToken != null) command(SipActions.END)
                if (state.running) {
                    val deadline = SystemClock.elapsedRealtime() + 5000
                    while (state.callToken != null && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(100)
                    command(SipActions.STOP, token = null)
                    // Strong cleanup fallback, never changes an actual installed user's data: opt-in disposable test only.
                    instrument.runOnMainSync { context.stopService(android.content.Intent(context, SipService::class.java)) }
                }
                prefs.autoRecordSip = savedAuto
                prefs.answeringEnabled = savedAnswer
                vault.forget()
                archive.listEntries().filter { it.id !in originalIds }.forEach { archive.delete(it.id) }
            }
        }
    }

    /** Require sustained coherent 997 Hz, rather than any noise/mic leakage/empty WAV. PCM16, up to 8 channels. */
    private fun containsFixtureTone(wav: ByteArray): Boolean {
        if (wav.size < 44 || wav.size > 24 * 1024 * 1024) return false
        val buf = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        fun tag(at: Int) = String(wav, at, 4, Charsets.US_ASCII)
        if (tag(0) != "RIFF" || tag(8) != "WAVE") return false
        var channels = 0; var rate = 0; var offset = 12
        while (offset + 8 <= wav.size) {
            val type = tag(offset)
            val length = buf.getInt(offset + 4)
            val data = offset + 8
            if (length < 0 || length > wav.size - data) return false
            if (type == "fmt " && length >= 16) {
                if (buf.getShort(data).toInt() != 1 || buf.getShort(data + 14).toInt() != 16) return false
                channels = buf.getShort(data + 2).toInt()
                rate = buf.getInt(data + 4)
                if (channels !in 1..8 || rate !in 8000..192000) return false
            } else if (type == "data" && channels > 0) {
                val frames = length / (channels * 2)
                val window = rate / 10
                for (channel in 0 until channels) {
                    var good = 0
                    for (start in 0..(frames - window) step window) {
                        var energy = 0.0; var real = 0.0; var imaginary = 0.0
                        for (i in 0 until window) {
                            val sample = buf.getShort(data + ((start + i) * channels + channel) * 2).toDouble()
                            val phase = 2.0 * PI * 997.0 * i / rate
                            energy += sample * sample
                            real += sample * cos(phase); imaginary += sample * sin(phase)
                        }
                        if (energy / window > 2500 && 2 * (real * real + imaginary * imaginary) / (window * energy) > 0.25) {
                            if (++good >= 5) return true
                        }
                    }
                }
                return false
            }
            offset = data + length + (length and 1)
        }
        return false
    }
}
