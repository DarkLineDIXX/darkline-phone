// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PrismDialpadGeometryTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun t9NeverMovesVisibleDigits() {
        val number=mutableStateOf("")
        val suggestions=mutableStateOf(emptyList<ContactNumber>())
        fun row(i:Int)=ContactNumber(i.toLong(),i.toLong(),"fixture-$i","Test contact $i","+1202555010"+i,null,false)
        rule.runOnUiThread {
            rule.activity.setContent {
                MaterialTheme { Surface(Modifier.fillMaxSize().systemBarsPadding()) {
                    DialPad(number=number.value,suggestions=suggestions.value,region="US",accounts=emptyList(),
                        lineLabel={it.label},onKey={},onDigitHold={},onErase={},onClear={},onPaste={},onCopyNumber={},
                        onSuggested={},onDial={},onProvider={},onContact={})
                } }
            }
        }
        rule.waitForIdle()
        fun bounds()=listOf("1","2","3","4","5","6","7","8","9","*","0","#").map {
            rule.onNodeWithTag("dialpad_digit_$it").fetchSemanticsNode().boundsInRoot
        }
        val empty=bounds()
        rule.runOnIdle { number.value="2";suggestions.value=listOf(row(1)) }
        rule.waitForIdle()
        assertEquals(empty,bounds())
        rule.runOnIdle { number.value="20";suggestions.value=(1..9).map(::row) }
        rule.waitForIdle()
        assertEquals(empty,bounds())
        rule.runOnIdle { number.value="2025550100";suggestions.value=emptyList() }
        rule.waitForIdle()
        assertEquals(empty,bounds())
    }
}
