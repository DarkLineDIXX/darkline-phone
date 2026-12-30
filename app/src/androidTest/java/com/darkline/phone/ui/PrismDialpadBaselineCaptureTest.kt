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
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.darkline.phone.integrations.CallProvider
import com.darkline.phone.integrations.ProviderCallKind
import com.darkline.phone.telecom.DialAccount
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The same fixture compiles against original 1.2.1 DialPad and the U05 implementation.
 * It only records the synthetic dialpad body, not a claim of physical-provider availability.
 * Copy this file alone to the baseline test-only branch. No new tags or arguments required.
 */
@RunWith(AndroidJUnit4::class)
class PrismDialpadBaselineCaptureTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun row(i: Int) = ContactNumber(i.toLong(), i.toLong(), "synthetic-$i", "Example Contact $i",
        "+12025550${100 + i}", null, false)
    private fun sim(slot: Int) = DialAccount(PhoneAccountHandle(ComponentName("com.example.synthetic", "Fake"),
        "synthetic-sim-$slot"), "SIM $slot · Fixture", false, slot, "Fixture")

    @Test fun captureComparableSyntheticDialpadBody() {
        val number = mutableStateOf("")
        val suggestions = mutableStateOf(emptyList<ContactNumber>())
        val kinds = mutableStateOf(emptyMap<CallProvider,ProviderCallKind>())
        var outbound = 0
        val json = JSONObject()
        rule.runOnUiThread {
            rule.activity.setContent {
                MaterialTheme {
                    Surface(Modifier.fillMaxSize().systemBarsPadding()) {
                        DialPad(number=number.value,suggestions=suggestions.value,region="US",
                            accounts=listOf(sim(1),sim(2)),lineLabel={it.label},onKey={},onDigitHold={},onErase={},
                            onClear={},onPaste={},onCopyNumber={},onSuggested={ number.value=it.number },
                            onDial={outbound++},onProvider={outbound++},onContact={},providerKinds=kinds.value)
                    }
                }
            }
        }
        fun observe(label: String) {
            rule.waitForIdle()
            val screenshot = rule.onRoot().captureToImage().asAndroidBitmap()
            File(rule.activity.cacheDir, "prism-u05-comparable-$label.png").outputStream().use {
                screenshot.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
            val positions = JSONObject()
            val density = rule.activity.resources.displayMetrics.density
            listOf("1","2","3","4","5","6","7","8","9","*","0","#").forEach { digit ->
                val bounds = runCatching {
                    rule.onNodeWithTag("dialpad_digit_$digit",useUnmergedTree=true).fetchSemanticsNode().boundsInRoot
                }.getOrNull()
                if (bounds == null || bounds.width <= 0 || bounds.height <= 0) positions.put(digit, JSONObject.NULL)
                else positions.put(digit, JSONObject().put("leftDp",bounds.left / density).put("topDp",bounds.top / density)
                    .put("rightDp",bounds.right / density).put("bottomDp",bounds.bottom / density))
            }
            json.put(label, JSONObject().put("matches",suggestions.value.size).put("widthPx",screenshot.width)
                .put("heightPx",screenshot.height).put("density",density)
                .put("fontScale",rule.activity.resources.configuration.fontScale)
                .put("language",rule.activity.resources.configuration.locales[0]?.language)
                .put("keys",positions))
        }
        observe("empty")
        rule.runOnIdle { number.value="2025550100"; suggestions.value=listOf(row(1)) }
        observe("pending")
        rule.runOnIdle {
            suggestions.value=(1..10).map(::row)
            kinds.value=mapOf(CallProvider.Telegram to ProviderCallKind.OpenChat,
                CallProvider.WhatsApp to ProviderCallKind.NativeCall,CallProvider.Meet to ProviderCallKind.NativeCall)
        }
        observe("resolved-ten")
        rule.runOnIdle {
            kinds.value=mapOf(CallProvider.Telegram to ProviderCallKind.Unavailable,
                CallProvider.WhatsApp to ProviderCallKind.OpenChat,CallProvider.Meet to ProviderCallKind.OpenApp)
        }
        observe("unavailable")
        File(rule.activity.cacheDir, "prism-u05-comparable-bounds.json").writeText(json.toString(2))
        rule.runOnIdle { assertEquals(0,outbound) }
    }
}
