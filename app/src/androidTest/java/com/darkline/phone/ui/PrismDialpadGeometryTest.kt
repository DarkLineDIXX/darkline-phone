// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import android.content.ComponentName
import android.graphics.Bitmap
import android.telecom.PhoneAccountHandle
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.darkline.phone.integrations.CallProvider
import com.darkline.phone.integrations.ProviderCallKind
import com.darkline.phone.telecom.DialAccount
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PrismDialpadGeometryTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val digits = listOf("1","2","3","4","5","6","7","8","9","*","0","#")
    private fun contact(i: Int) = ContactNumber(i.toLong(), i.toLong(), "synthetic-$i", "Example Contact $i",
        "+12025550${100 + i}", null, false)
    private fun account(slot: Int) = DialAccount(PhoneAccountHandle(ComponentName("com.example.synthetic", "Fake"),
        "synthetic-sim-$slot"), "SIM $slot · Fixture", false, slot, "Fixture")
    private fun bounds(tag: String): Rect = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
    private fun snapshot(): Map<String,Rect> {
        fun present(tag: String) = rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        val providers = if (present("dialpad_provider_menu")) listOf("dialpad_provider_menu")
            else listOf("dialpad_providers") + CallProvider.values().map { "dialpad_provider_$it" }
        val matches = if (present("dialpad_matches_action")) "dialpad_matches_action" else "dialpad_suggestions"
        return (digits.map { "dialpad_digit_$it" } +
            listOf("dialpad_sim_0","dialpad_sim_1","dialpad_number_bar",matches) + providers).associateWith(::bounds)
    }
    private fun assertCompactStack() {
        val density = rule.activity.resources.displayMetrics.density
        val number = bounds("dialpad_number_bar")
        val grid = bounds("dialpad_grid")
        val sim = bounds("dialpad_lines")
        val verticalStack = grid.left < number.right && grid.right > number.left
        if (!verticalStack) return // Landscape deliberately separates the grid as a second column.
        val topGap = (grid.top - number.bottom) / density
        val bottomGap = (sim.top - grid.bottom) / density
        assertTrue("Number-to-grid gap $topGap dp; expected 0..12", topGap in -1f..12f)
        assertTrue("Grid-to-SIM gap $bottomGap dp; expected 0..32 (includes optional hold hint)", bottomGap in -1f..32f)
    }
    private fun assertAlphabet() {
        val russian = rule.activity.resources.configuration.locales[0]?.language == "ru"
        val latin = listOf("ABC","DEF","GHI","JKL","MNO","PQRS","TUV","WXYZ")
        val cyrillic = listOf("АБВГ","ДЕЖЗ","ИЙКЛ","МНОП","РСТУ","ФХЦЧ","ШЩЪЫ","ЬЭЮЯ")
        for (index in latin.indices) {
            val digit = (index + 2).toString()
            val key = rule.onNodeWithTag("dialpad_digit_$digit", useUnmergedTree = true)
            val letters = rule.onNodeWithTag("dialpad_letters_$digit", useUnmergedTree = true)
            // The complete selected-language letters remain visible even when the other alphabet
            // must move to the explicit alphabet dialog on a cramped or enlarged-font viewport.
            letters.assertTextContains(if (russian) cyrillic[index] else latin[index], substring = true)
            key.assertContentDescriptionContains(latin[index], substring = true)
            key.assertContentDescriptionContains(cyrillic[index], substring = true)
            val k = key.fetchSemanticsNode().boundsInRoot
            val l = letters.fetchSemanticsNode().boundsInRoot
            assertTrue("Alphabet label for $digit is outside key", l.left >= k.left - .01f &&
                l.top >= k.top - .01f && l.right <= k.right + .01f && l.bottom <= k.bottom + .01f &&
                l.width > 0f && l.height > 0f)
        }
    }
    private fun assertStable(expected: Map<String,Rect>) {
        val density = rule.activity.resources.displayMetrics.density
        val next = snapshot()
        assertEquals(expected.keys, next.keys)
        next.forEach { (tag, actual) ->
            val before = requireNotNull(expected[tag])
            assertTrue("$tag horizontal center shifted over 1 dp", kotlin.math.abs(before.center.x - actual.center.x) <= density + .01f)
            assertTrue("$tag vertical center shifted over 1 dp", kotlin.math.abs(before.center.y - actual.center.y) <= density + .01f)
            assertTrue("$tag target height <48dp", actual.height / density >= 47.99f)
        }
    }
    private fun capture(name: String) {
        val image = rule.onRoot().captureToImage().asAndroidBitmap()
        File(rule.activity.cacheDir, "prism-dialpad-$name.png").outputStream().use {
            image.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Test fun t9AndProviderAvailabilityNeverMoveTheDigitsOrSimActions() {
        val number = mutableStateOf("")
        val suggestions = mutableStateOf(emptyList<ContactNumber>())
        val kinds = mutableStateOf(emptyMap<CallProvider,ProviderCallKind>())
        val accounts = listOf(account(1), account(2))
        var actualCalls = 0
        var actualProviderCalls = 0
        rule.runOnUiThread {
            rule.activity.setContent {
                MaterialTheme { Surface(Modifier.fillMaxSize().systemBarsPadding()) {
                    DialPad(number=number.value,suggestions=suggestions.value,region="US",accounts=accounts,
                        lineLabel={it.label},onKey={},onDigitHold={},onErase={},onClear={},onPaste={},onCopyNumber={},
                        onSuggested={ number.value = it.number }, onDial={actualCalls++},
                        onProvider={actualProviderCalls++}, onContact={},providerKinds=kinds.value,onClose={})
                } }
            }
        }
        rule.waitForIdle()
        val empty = snapshot()
        assertCompactStack()
        assertAlphabet()
        capture("empty")
        rule.runOnIdle { number.value = "2025550100"; suggestions.value = listOf(contact(1)) }
        rule.waitForIdle()
        assertStable(empty)
        assertCompactStack()
        capture("pending")
        rule.runOnIdle {
            suggestions.value = (1..10).map(::contact)
            kinds.value = mapOf(CallProvider.Telegram to ProviderCallKind.OpenChat,
                CallProvider.WhatsApp to ProviderCallKind.NativeCall, CallProvider.Meet to ProviderCallKind.NativeCall)
        }
        rule.waitForIdle()
        assertStable(empty)
        assertCompactStack()
        assertAlphabet()
        capture("resolved-ten")
        rule.runOnIdle {
            kinds.value = mapOf(CallProvider.Telegram to ProviderCallKind.Unavailable,
                CallProvider.WhatsApp to ProviderCallKind.OpenChat, CallProvider.Meet to ProviderCallKind.OpenApp)
        }
        rule.waitForIdle()
        assertStable(empty)
        assertCompactStack()
        capture("unavailable")
        assertEquals(0,actualCalls)
        assertEquals(0,actualProviderCalls)
    }

    @Test fun suggestionAndLongPressEditWithoutAnyCallAndExternalActionsAreExplicit() {
        val number = mutableStateOf("")
        val suggestions = mutableStateOf(listOf(contact(1)))
        var placed = 0
        var speed = 0
        var providers = emptyList<CallProvider>()
        rule.runOnUiThread {
            rule.activity.setContent {
                MaterialTheme { Surface(Modifier.fillMaxSize().systemBarsPadding()) {
                    DialPad(number.value,suggestions.value,"US",listOf(account(1),account(2)),{it.label},
                        onKey={number.value+=it},onDigitHold={ if(it=="0" && number.value.isBlank()) number.value="+" else speed++ },
                        onErase={number.value=number.value.dropLast(1)},onClear={number.value=""},onPaste={number.value="+12025550110"},
                        onCopyNumber={},onSuggested={number.value=it.number},onDial={placed++},onProvider={providers=providers+it},onContact={},
                        providerKinds=mapOf(CallProvider.Telegram to ProviderCallKind.OpenChat,
                            CallProvider.WhatsApp to ProviderCallKind.NativeCall,CallProvider.Meet to ProviderCallKind.Unavailable))
                } }
            }
        }
        rule.onNodeWithTag("dialpad_digit_0").performTouchInput { longClick() }
        rule.runOnIdle { assertEquals("+",number.value); assertEquals(0,placed) }
        rule.onNodeWithTag("dialpad_digit_2").performTouchInput { longClick() }
        rule.runOnIdle { assertEquals(1,speed); assertEquals(0,placed) }
        if(rule.onAllNodesWithTag("dialpad_matches_action").fetchSemanticsNodes().isNotEmpty()) {
            rule.onNodeWithTag("dialpad_matches_action").performClick()
        }
        rule.onNodeWithText("Example Contact 1").performClick()
        rule.runOnIdle { assertEquals(contact(1).number,number.value); assertEquals(0,placed); assertTrue(providers.isEmpty()) }
        if(rule.onAllNodesWithTag("dialpad_provider_menu").fetchSemanticsNodes().isNotEmpty()) {
            rule.onNodeWithTag("dialpad_provider_menu").performClick()
        }
        rule.onNodeWithTag("dialpad_provider_Meet").assertIsNotEnabled()
        rule.onNodeWithTag("dialpad_provider_Telegram").assertIsEnabled().performClick()
        rule.runOnIdle { assertEquals(listOf(CallProvider.Telegram),providers); assertEquals(0,placed) }
    }
}
