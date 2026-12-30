// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.media

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.Uri
import android.os.Build
import android.telecom.TelecomManager
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.darkline.phone.R
import com.darkline.phone.debug.DebugLabCode
import com.darkline.phone.diagnostics.Breadcrumb
import com.darkline.phone.diagnostics.DiagnosticEvent
import com.darkline.phone.diagnostics.DiagnosticOutcome
import com.darkline.phone.diagnostics.DiagnosticRuntime
import com.darkline.phone.diagnostics.DiagnosticStage
import com.darkline.phone.telecom.Session
import com.darkline.phone.ui.LegalAcknowledgement
import com.darkline.phone.ui.MainActivity
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Actual emulator audio pipeline, not audible-speaker certification. No microphone,
 * external provider, real call or user recordings are accessed by these tests. */
@RunWith(AndroidJUnit4::class)
class LocalAudioPlaybackAndroidTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private fun requireIdleEmulator() {
        assertTrue("Only disposable emulator", Build.HARDWARE in setOf("ranchu", "goldfish"))
        assertTrue("Never play a test during a real call", Session.stream.value.calls.isEmpty())
        assertEquals(PackageManager.PERMISSION_GRANTED, context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE))
        assertFalse("Never play a test during a carrier call",
            context.getSystemService(TelecomManager::class.java)?.isInCall == true)
    }

    private fun afterSequence(): Int = DiagnosticRuntime.breadcrumbs().lastOrNull()?.sequence ?: 0

    private fun event(event: DiagnosticEvent, stage: DiagnosticStage, after: Int): Breadcrumb {
        var result: Breadcrumb? = null
        ui.waitUntil(12_000L) {
            result = DiagnosticRuntime.breadcrumbs().lastOrNull {
                it.event == event && it.stage == stage && it.outcome == DiagnosticOutcome.OK &&
                    (it.sequence ?: 0) > after
            }
            result != null
        }
        return requireNotNull(result)
    }

    @Test fun staticTrackNeedsDataBeforeInitialized() {
        requireIdleEmulator()
        val input = ShortArray(1600)
        val player = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(16_000)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(input.size * 2).build()
        try {
            assertEquals("Pre-fix check would have rejected this valid static track",
                AudioTrack.STATE_NO_STATIC_DATA, player.state)
            assertEquals(input.size, player.write(input, 0, input.size, AudioTrack.WRITE_BLOCKING))
            assertEquals(AudioTrack.STATE_INITIALIZED, player.state)
        } finally { player.release(); input.fill(0) }
    }

    private fun captureUnlockedNoise(scenario:ActivityScenario<MainActivity>,name:String){
        ui.waitForIdle()
        val done=CountDownLatch(1);var result=PixelCopy.ERROR_UNKNOWN;lateinit var bitmap:Bitmap
        scenario.onActivity{a->
            assertEquals("Never capture a protected surface",0,a.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE)
            val view=a.window.decorView
            bitmap=Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888)
            PixelCopy.request(a.window,bitmap,{result=it;done.countDown()},Handler(Looper.getMainLooper()))
        }
        assertTrue(done.await(10,TimeUnit.SECONDS));assertEquals(PixelCopy.SUCCESS,result)
        val dir=File(context.cacheDir,"prism-ux-evidence").apply{mkdirs()}
        try{File(dir,name).outputStream().use{assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))}}finally{bitmap.recycle()}
    }
    @Test fun noiseReferenceThroughActualLabReachesOutputHead() {
        requireIdleEmulator()
        val previous = DebugLabCode.enabled(context)
        val proofDir = File(context.cacheDir, "prism-ux-evidence").apply { mkdirs() }
        val traceProof = JSONObject()
        val traces = JSONArray()
        traceProof.put("operations", traces)
        fun saveTrace() {
            File(proofDir, "U07-noise-trace.json").writeText(traceProof.toString(2))
        }
        try {
            // Never treat a fallback waveform as successful human source validation.
            val sourceProof = JSONObject()
            traceProof.put("humanSourceIntegrity", sourceProof)
            for (language in listOf("ru", "en")) {
                val voice = VoiceReference.load(context, language)
                sourceProof.put(language, voice != null)
                saveTrace()
                try { assertNotNull("Bundled human source: $language", voice) }
                finally { voice?.fill(0) }
            }
            DebugLabCode.setEnabled(context, true)
            val intent = Intent(context, MainActivity::class.java).setAction(Intent.ACTION_DIAL)
                .setData(Uri.fromParts("tel", "1", null))
            ActivityScenario.launch<MainActivity>(intent).use { scenario ->
                ui.waitUntil(10_000L) { ui.onAllNodes(hasTestTag("dialpad_digit_2")).fetchSemanticsNodes().isNotEmpty() }
                for (digit in '2'..'9') ui.onNodeWithTag("dialpad_digit_$digit").performClick()
                ui.onNodeWithText(context.getString(R.string.lab_noise_preview)).performScrollTo().performClick()
                scenario.onActivity {
                    assertEquals("Ordinary noise screen should permit screenshots while unlocked",
                        0, it.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE)
                }
                captureUnlockedNoise(scenario,"U07-noise-initial.png")
                for (tag in listOf("noise_play_reference", "noise_play_filtered")) {
                    val before = afterSequence()
                    ui.onNodeWithTag(tag).performScrollTo().assertIsEnabled().performClick()
                    val complete = event(DiagnosticEvent.NOISE_REFERENCE_PLAYBACK, DiagnosticStage.COMPLETE, before)
                    // Wait for actual terminal cleanup; capture typed outcomes before
                    // asserting so a missing stage remains diagnosable even on failure.
                    val operationProof = JSONObject().put("variant", if (tag == "noise_play_filtered") "filtered" else "original")
                        .put("headAdvanced", complete.capability == true)
                    traces.put(operationProof)
                    fun captureTrace(): List<Breadcrumb> {
                        val current = DiagnosticRuntime.breadcrumbs().filter { it.operation == complete.operation }
                        operationProof.put("stages", JSONArray(current.map {
                            JSONObject().put("stage", it.stage?.name).put("outcome", it.outcome?.name)
                                .put("reason", it.reason?.name).put("source", it.source?.name)
                                .put("capability", it.capability)
                        }))
                        saveTrace()
                        return current
                    }
                    captureTrace()
                    ui.waitUntil(5_000L) { DiagnosticRuntime.breadcrumbs().any {
                        it.operation == complete.operation && it.stage == DiagnosticStage.RELEASE
                    } }
                    val trace = captureTrace()
                    assertEquals(true, complete.capability) // playback-head advance, not physically heard
                    val required = listOf(DiagnosticStage.SOURCE, DiagnosticStage.SAFETY, DiagnosticStage.OPEN, DiagnosticStage.WRITE,
                        DiagnosticStage.START, DiagnosticStage.PROGRESS, DiagnosticStage.COMPLETE, DiagnosticStage.RELEASE)
                    val missing = required.filterNot { stage -> trace.any { it.stage == stage && it.outcome == DiagnosticOutcome.OK } }
                    operationProof.put("missingSuccessfulStages", JSONArray(missing.map { it.name }))
                    saveTrace()
                    assertTrue("Successful playback stages missing: " + missing.joinToString { it.name }, missing.isEmpty())
                    assertTrue("Actual human reference source did not validate", trace.any {
                        it.stage == DiagnosticStage.SOURCE && it.outcome == DiagnosticOutcome.OK &&
                            it.source in setOf(com.darkline.phone.diagnostics.DiagnosticSource.REFERENCE_RU,
                                com.darkline.phone.diagnostics.DiagnosticSource.REFERENCE_EN)
                    })
                    ui.waitUntil(5_000L) { ui.onAllNodes(hasTestTag("noise_reference_status")).fetchSemanticsNodes().isNotEmpty() }
                    ui.onNodeWithTag("noise_reference_status").performScrollTo().assertIsDisplayed()
                    assertTrue(Session.stream.value.calls.isEmpty())
                }
                captureUnlockedNoise(scenario,"U07-noise-reference.png")
            }
        } finally { DebugLabCode.setEnabled(context, previous) }
    }

    private fun createWav(archive: RecordingArchive, name: String): RecordingEntry {
        val file = archive.newTemporaryFile("wav")
        val sampleRate = 8_000
        val frames = sampleRate * 4
        val bytes = frames * 2
        val pcm = ByteBuffer.allocate(44 + bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun tag(value: String) { pcm.put(value.toByteArray(Charsets.US_ASCII)) }
        try {
            tag("RIFF"); pcm.putInt(36 + bytes); tag("WAVE"); tag("fmt ")
            pcm.putInt(16); pcm.putShort(1); pcm.putShort(1); pcm.putInt(sampleRate)
            pcm.putInt(sampleRate * 2); pcm.putShort(2); pcm.putShort(16); tag("data"); pcm.putInt(bytes)
            // Simple low-amplitude synthetic test signal, no sampled recording.
            repeat(frames) { pcm.putShort((if (it % 20 < 10) 350 else -350).toShort()) }
            file.writeBytes(pcm.array())
            return archive.commitTemporary(file, name, source = "import", mimeType = "audio/wav")
        } finally { pcm.array().fill(0); file.delete() }
    }

    private fun openArchive() {
        var target: AccessibilityNodeInfo? = null
        val title = context.getString(R.string.ui11_answer_tab)
        ui.waitUntil(8_000L) {
            val root = instrumentation.uiAutomation.rootInActiveWindow ?: return@waitUntil false
            val queue = java.util.ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            while (queue.isNotEmpty()) {
                val item = queue.removeFirst()
                if (item.packageName?.toString() == context.packageName && item.isVisibleToUser &&
                    item.isEnabled && item.isClickable && item.contentDescription?.toString() == title) {
                    target = item; break
                }
                for (i in 0 until item.childCount) item.getChild(i)?.let(queue::addLast)
            }
            target != null
        }
        assertTrue(requireNotNull(target).performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }

    @Test fun archiveActualMiniPlayerPausesResumesAndRepeatsKnownLengthFile() {
        requireIdleEmulator()
        val archive = RecordingArchive(context)
        assertFalse("Fixture requires an initially unlocked local archive", MediaPreferences(context).archiveLock)
        val entry = createWav(archive, "Synthetic four second playback fixture")
        val prefs = context.getSharedPreferences(LegalAcknowledgement.PREFS, Context.MODE_PRIVATE)
        val had = prefs.contains(LegalAcknowledgement.KEY)
        val previous = LegalAcknowledgement.currentRevision(context)
        try {
            assertTrue("Fixture duration is decoded by production archive", entry.durationMs in 3_900L..4_100L)
            assertTrue(LegalAcknowledgement.acknowledge(context))
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                openArchive()
                val playTag = "archive_play_" + entry.id
                ui.waitUntil(10_000L) { ui.onAllNodes(hasTestTag(playTag)).fetchSemanticsNodes().isNotEmpty() }
                scenario.onActivity { assertTrue(it.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0) }
                val begin = afterSequence()
                ui.onNodeWithTag(playTag).performScrollTo().performClick()
                event(DiagnosticEvent.ARCHIVE_PLAYBACK, DiagnosticStage.START, begin)
                event(DiagnosticEvent.ARCHIVE_PLAYBACK, DiagnosticStage.PROGRESS, begin)
                ui.onNodeWithTag("archive_audio_control").assertIsDisplayed().performClick()
                val paused = event(DiagnosticEvent.ARCHIVE_PLAYBACK, DiagnosticStage.PAUSE, begin)
                ui.onNodeWithTag("archive_audio_control").performClick()
                val resumed = event(DiagnosticEvent.ARCHIVE_PLAYBACK, DiagnosticStage.RESUME, requireNotNull(paused.sequence))
                event(DiagnosticEvent.ARCHIVE_PLAYBACK, DiagnosticStage.COMPLETE, requireNotNull(resumed.sequence))
                val repeat = afterSequence()
                ui.onNodeWithTag("archive_audio_control").assertIsEnabled().performClick()
                event(DiagnosticEvent.ARCHIVE_PLAYBACK, DiagnosticStage.RESUME, repeat)
                ui.onNodeWithTag("archive_audio_close").performClick()
                assertTrue(Session.stream.value.calls.isEmpty())
                // Only our synthetic fixture is removed. The already visible row is
                // now stale: actual playback must fail closed and offer a fresh retry.
                assertTrue(archive.delete(entry.id))
                val stale = afterSequence()
                ui.onNodeWithTag(playTag).performScrollTo().performClick()
                ui.waitUntil(10_000L) {
                    DiagnosticRuntime.breadcrumbs().any {
                        (it.sequence ?: 0) > stale && it.event == DiagnosticEvent.ARCHIVE_PLAYBACK &&
                            it.stage == DiagnosticStage.OPEN && it.outcome == DiagnosticOutcome.FAILED
                    }
                }
                ui.onNodeWithTag("archive_audio_retry").performScrollTo().assertIsEnabled().performClick()
                ui.waitUntil(10_000L) { DiagnosticRuntime.breadcrumbs().count {
                    (it.sequence ?: 0) > stale && it.event == DiagnosticEvent.ARCHIVE_PLAYBACK &&
                        it.stage == DiagnosticStage.OPEN && it.outcome == DiagnosticOutcome.FAILED
                } >= 2 }
                scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                ui.waitForIdle()
                scenario.onActivity {
                    assertEquals("Leaving the private archive restores normal screenshots",
                        0, it.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE)
                }
            }
        } finally {
            runCatching { archive.delete(entry.id) }
            val restore = prefs.edit()
            if (had) restore.putInt(LegalAcknowledgement.KEY, previous) else restore.remove(LegalAcknowledgement.KEY)
            assertTrue(restore.commit())
        }
    }
}
