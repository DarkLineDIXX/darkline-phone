// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.media

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.util.Base64
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.darkline.phone.ui.MainActivity
import java.io.File
import java.util.UUID
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VideoBackdropAndroidTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun disposableOnly() = assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish"))

    private fun fixtureFile(): File {
        val folder = File(context.cacheDir, "darkline-updates").apply { mkdirs() }
        check(folder.isDirectory)
        // This text-only, self-contained fixture was generated from solid color and a rectangle;
        // H.264, 96 x 160, 1.5 seconds, no audio or real persons. Never shared outside this app.
        return File(folder, "synthetic-video-${UUID.randomUUID()}.mp4").apply {
            writeBytes(Base64.decode(FIXTURE, Base64.NO_WRAP))
        }
    }

    private fun uri(file: File) = FileProvider.getUriForFile(context, context.packageName + ".updates", file)
    private fun waitForTag(tag: String) {
        compose.waitUntil(20_000L) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(tag).assertIsDisplayed()
    }

    private fun isolatedPreferences(isolatedName: String): MediaPreferences {
        val isolated = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
                context.getSharedPreferences("$isolatedName.$name", mode)
        }
        return MediaPreferences(isolated)
    }

    private fun display(scenario: ActivityScenario<MainActivity>, prefs: MediaPreferences) {
        // Exercise the exact production video settings entry and full-screen preview action.
        // Only the preference namespace is isolated, not the player or preview implementation.
        scenario.onActivity { activity ->
            activity.setContent {
                DarkLinePhoneTheme { IncomingVideoSettings(onBack = {}, preferences = prefs) }
            }
        }
        compose.onNodeWithTag("video-settings-preview").performScrollTo().performClick()
    }

    @Test fun syntheticDocumentValidationAndPlaybackPreview() {
        disposableOnly()
        val file = fixtureFile()
        val isolatedName = "video-preview-fixture-${UUID.randomUUID()}"
        try {
            val video = uri(file)
            val info = requireNotNull(inspectVideoDocument(context, video))
            assertEquals(96, info.width); assertEquals(160, info.height)
            assertTrue((info.durationMs ?: 0L) > 0L)
            assertNull(inspectVideoDocument(context, Uri.fromFile(file)))
            // Same-app provider URI is readable but not an Android persistable picker grant.
            // The save path must reject it and preserve prior preferences.
            val prefs = isolatedPreferences(isolatedName)
            assertEquals(VideoSelectionResult.ACCESS_FAILED, saveVideoSelection(context, prefs, video, null))
            assertNull(prefs.globalVideoUri)
            assertFalse(prefs.referencesMediaUri(video))
            prefs.setVideoOverride("+12025550100", video)
            assertTrue(prefs.referencesMediaUri(video))
            assertEquals(listOf(requireNotNull(videoBackgroundNumber("+12025550100"))), prefs.videoOverrideNumbers())
            prefs.setVideoOverride("+12025550100", null)
            assertTrue(prefs.videoOverrideNumbers().isEmpty())
            prefs.greetingUri = video
            assertTrue(prefs.referencesMediaUri(video))
            prefs.greetingUri = null
            assertFalse(prefs.referencesMediaUri(video))
            // Isolated fixture seed; real document-picker grants remain mandatory in production.
            prefs.globalVideoUri = video
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                display(scenario, prefs)
                // This marker appears only when MediaPlayer reports the first decoded/rendered frame.
                waitForTag("video-preview-ready")
                scenario.moveToState(Lifecycle.State.STARTED)
                scenario.moveToState(Lifecycle.State.RESUMED)
                waitForTag("video-preview-ready")
                compose.onNodeWithTag("call_answer").performClick()
                waitForTag("video-preview-result")
                assertTrue(compose.onAllNodesWithTag("video-preview-ready").fetchSemanticsNodes().isEmpty())
                compose.onNodeWithTag("video-preview-close").performClick()
                compose.waitUntil(5_000L) { compose.onAllNodesWithTag("video-preview-result").fetchSemanticsNodes().isEmpty() }
            }
        } finally { file.delete(); context.deleteSharedPreferences("$isolatedName.darkline_media") }
    }

    @Test fun missingDocumentShowsSafeFallback() {
        disposableOnly()
        val file = fixtureFile()
        val video = uri(file)
        val isolatedName = "missing-video-fixture-${UUID.randomUUID()}"
        try {
            assertTrue(file.delete())
            assertNull(inspectVideoDocument(context, video))
            val prefs = isolatedPreferences(isolatedName)
            prefs.globalVideoUri = video
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                display(scenario, prefs)
                waitForTag("video-preview-failed")
                compose.onNodeWithTag("call_decline").performClick()
                waitForTag("video-preview-result")
                compose.onNodeWithTag("video-preview-close").performClick()
                compose.waitUntil(5_000L) { compose.onAllNodesWithTag("video-preview-result").fetchSemanticsNodes().isEmpty() }
            }
        } finally { file.delete(); context.deleteSharedPreferences("$isolatedName.darkline_media") }
    }

    private companion object {
        const val FIXTURE = "AAAAIGZ0eXBpc29tAAACAGlzb21pc28yYXZjMW1wNDEAAANfbW9vdgAAAGxtdmhkAAAAAAAAAAAAAAAAAAAD6AAABdwAAQAAAQAAAAAAAAAAAAAAAAEAAAAAAAAAAAAAAAAAAAABAAAAAAAAAAAAAAAAAABAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAgAAAop0cmFrAAAAXHRraGQAAAADAAAAAAAAAAAAAAABAAAAAAAABdwAAAAAAAAAAAAAAAAAAAAAAAEAAAAAAAAAAAAAAAAAAAABAAAAAAAAAAAAAAAAAABAAAAAAGAAAACgAAAAAAAkZWR0cwAAABxlbHN0AAAAAAAAAAEAAAXcAAAAAAABAAAAAAICbWRpYQAAACBtZGhkAAAAAAAAAAAAAAAAAAAoAAAAPABVxAAAAAAALWhkbHIAAAAAAAAAAHZpZGUAAAAAAAAAAAAAAABWaWRlb0hhbmRsZXIAAAABrW1pbmYAAAAUdm1oZAAAAAEAAAAAAAAAAAAAACRkaW5mAAAAHGRyZWYAAAAAAAAAAQAAAAx1cmwgAAAAAQAAAW1zdGJsAAAAuXN0c2QAAAAAAAAAAQAAAKlhdmMxAAAAAAAAAAEAAAAAAAAAAAAAAAAAAAAAAGAAoABIAAAASAAAAAAAAAABFUxhdmM2MS4xOS4xMDEgbGlieDI2NAAAAAAAAAAAAAAAGP//AAAAL2F2Y0MBQsAK/+EAF2dCwArbGFbARAAAAwAEAAADAFA8SJuAAQAFaMqBksgAAAAQcGFzcAAAAAEAAAABAAAAFGJ0cnQAAAAAAAASugAAAAAAAAAYc3R0cwAAAAAAAAABAAAADwAABAAAAAAUc3RzcwAAAAAAAAABAAAAAQAAABxzdHNjAAAAAAAAAAEAAAABAAAADwAAAAEAAABQc3RzegAAAAAAAAAAAAAADwAAAv0AAAAJAAAACQAAAAkAAAAJAAAACQAAAAkAAAAKAAAACgAAAAoAAAAKAAAACgAAAAoAAAAKAAAACgAAABRzdGNvAAAAAAAAAAEAAAOPAAAAYXVkdGEAAABZbWV0YQAAAAAAAAAhaGRscgAAAAAAAAAAbWRpcmFwcGwAAAAAAAAAAAAAAAAsaWxzdAAAACSpdG9vAAAAHGRhdGEAAAABAAAAAExhdmY2MS43LjEwMwAAAAhmcmVlAAADi21kYXQAAAJxBgX//23cRem95tlIt5Ys2CDZI+7veDI2NCAtIGNvcmUgMTY0IHIzMTA4IDMxZTE5ZjkgLSBILjI2NC9NUEVHLTQgQVZDIGNvZGVjIC0gQ29weWxlZnQgMjAwMy0yMDIzIC0gaHR0cDovL3d3dy52aWRlb2xhbi5vcmcveDI2NC5odG1sIC0gb3B0aW9uczogY2FiYWM9MCByZWY9MiBkZWJsb2NrPTE6MDowIGFuYWx5c2U9MHgxOjB4MTExIG1lPWhleCBzdWJtZT02IHBzeT0xIHBzeV9yZD0xLjAwOjAuMDAgbWl4ZWRfcmVmPTEgbWVfcmFuZ2U9MTYgY2hyb21hX21lPTEgdHJlbGxpcz0xIDh4OGRjdD0wIGNxbT0wIGRlYWR6b25lPTIxLDExIGZhc3RfcHNraXA9MSBjaHJvbWFfcXBfb2Zmc2V0PS0yIHRocmVhZHM9NSBsb29rYWhlYWRfdGhyZWFkcz0xIHNsaWNlZF90aHJlYWRzPTAgbnI9MCBkZWNpbWF0ZT0xIGludGVybGFjZWQ9MCBibHVyYXlfY29tcGF0PTAgY29uc3RyYWluZWRfaW50cmE9MCBiZnJhbWVzPTAgd2VpZ2h0cD0wIGtleWludD0yNTAga2V5aW50X21pbj0xMCBzY2VuZWN1dD00MCBpbnRyYV9yZWZyZXNoPTAgcmNfbG9va2FoZWFkPTMwIHJjPWNyZiBtYnRyZWU9MSBjcmY9MzIuMCBxY29tcD0wLjYwIHFwbWluPTAgcXBtYXg9NjkgcXBzdGVwPTQgaXBfcmF0aW89MS40MCBhcT0xOjEuMDAAgAAAAIRliITxGA4AAgDADh8eCEiABBEzABv/8Rh8FuDiAJThR9gkWXCzc8K7mIh+jsnJ1zYpjsdp6euv8Ih/wWB7BxAERhWNglCWFmX4Vy+14C3/8FfgCq20qt08CZvp/w976Yfrrm6O0trXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXgAAAAFQZo54PYAAAAFQZpDwewAAAAFQZphcHsAAAAFQZqBcHsAAAAFQZqhcHsAAAAFQZrBcHsAAAAGQZrgnB7AAAAABkGbAJwewAAAAAZBmyDcHsAAAAAGQZtA3B7AAAAABkGbYEcHsAAAAAZBm4BXB7AAAAAGQZugZwewAAAABkGbwCHB7A=="
    }
}
