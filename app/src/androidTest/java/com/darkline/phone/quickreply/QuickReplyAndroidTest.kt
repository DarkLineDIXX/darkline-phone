// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.quickreply

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.darkline.phone.R
import com.darkline.phone.businesscard.CardField
import com.darkline.phone.businesscard.CardStorage
import com.darkline.phone.businesscard.PersonalCardProfile
import com.darkline.phone.businesscard.SocialProfile
import com.darkline.phone.businesscard.SocialService
import com.darkline.phone.businesscard.PersonalCardForeground
import com.darkline.phone.ui.LegalAcknowledgement
import com.darkline.phone.ui.MainActivity
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class QuickReplyAndroidTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun prefs(name: String) = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    private fun restore(prefs: SharedPreferences, key: String, previous: String?) {
        assertTrue((if (previous == null) prefs.edit().remove(key) else prefs.edit().putString(key, previous)).commit())
    }

    @Test fun localEncryptedStoreAndCardSubstitution() {
        assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish"))
        val rapid = prefs("quick_reply_templates_v1")
        val card = prefs("personal_business_card")
        val oldRapid = rapid.getString("templates_encrypted", null)
        val oldCard = card.getString("fields_encrypted", null)
        val oldLock = rapid.getBoolean("allow_personal_on_lock", false)
        try {
            assertTrue(QuickReplyStore.reset(context))
            val default = QuickReplyStore.defaults(context)
            val generic = default.first()
            assertTrue(CardStorage.save(context, mapOf(CardField.TELEGRAM to "@Sample_User",
                CardField.WHATSAPP to "+1 202 555 0142", CardField.INSTAGRAM to "@sample.name", CardField.FACEBOOK to "sample.name")))
            val saved = CardStorage.load(context)
            assertEquals("https://t.me/Sample_User", saved[CardField.TELEGRAM])
            assertEquals("https://wa.me/12025550142", saved[CardField.WHATSAPP])
            assertEquals("https://www.instagram.com/sample.name/", saved[CardField.INSTAGRAM])
            assertEquals("https://www.facebook.com/sample.name", saved[CardField.FACEBOOK])
            val custom = ReplyTemplate("custom","Private custom", setOf("telegram","instagram"))
            assertTrue(QuickReplyStore.save(context, listOf(generic, custom)))
            assertEquals(listOf(generic, custom), QuickReplyStore.load(context))
            assertFalse(rapid.getString("templates_encrypted", "").orEmpty().contains("Private custom"))
            assertFalse(card.getString("fields_encrypted", "").orEmpty().contains("Sample_User"))
            assertTrue(QuickReplyStore.setAllowPersonalLinksOnLock(context, false))
            assertEquals(listOf(generic.body), QuickReplyStore.replies(context, false))
            assertTrue(QuickReplyStore.setAllowPersonalLinksOnLock(context, true))
            val choices = QuickReplyStore.choices(context, locked = true)
            assertEquals(2, choices.size)
            assertTrue(choices[1].text.contains("https://t.me/Sample_User") && choices[1].text.contains("https://www.instagram.com/sample.name/"))
            assertTrue(QuickReplyStore.isCurrentChoice(context, custom.id, choices[1].text, true))
            assertFalse(QuickReplyStore.isCurrentChoice(context, custom.id, choices[1].text + "changed", true))
            assertTrue(CardStorage.save(context, emptyMap()))
            assertFalse(QuickReplyStore.isCurrentChoice(context, custom.id, choices[1].text, true))
            assertEquals(listOf(generic.body), QuickReplyStore.replies(context, false))
            assertTrue(QuickReplyStore.save(context, emptyList()))
            assertTrue(QuickReplyStore.replies(context, true).isEmpty())
            assertTrue(QuickReplyStore.reset(context))
            assertEquals(default, QuickReplyStore.load(context))
        } finally {
            restore(rapid, "templates_encrypted", oldRapid)
            restore(card, "fields_encrypted", oldCard)
            QuickReplyStore.setAllowPersonalLinksOnLock(context, oldLock)
            PersonalCardForeground.invalidate()
        }
    }

    @Test fun settingsEditorOpensAndSaves() {
        assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish"))
        val rapid = prefs("quick_reply_templates_v1")
        val oldRapid = rapid.getString("templates_encrypted", null)
        val legal = prefs(LegalAcknowledgement.PREFS)
        val had = legal.contains(LegalAcknowledgement.KEY)
        val previous = LegalAcknowledgement.currentRevision(context)
        try {
            assertTrue(QuickReplyStore.reset(context))
            assertTrue(LegalAcknowledgement.acknowledge(context))
            ActivityScenario.launch(MainActivity::class.java).use {
                compose.onNodeWithContentDescription(context.getString(R.string.ui_settings)).performClick()
                compose.onNode(hasSetTextAction()).performTextReplacement(context.getString(R.string.quick_reply_title))
                val row = hasTestTag("settings_destination_quick_reply") and hasClickAction()
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(row)
                compose.onNode(row).performClick()
                compose.onNodeWithTag("quick_reply_editor").assertIsDisplayed()
                compose.waitUntil(10_000L) { compose.onAllNodes(hasTestTag("quick_reply_edit_0")).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("quick_reply_edit_0").performScrollTo().performClick()
                compose.onNodeWithTag("quick_reply_text").performTextReplacement("Synthetic reply")
                compose.onNodeWithTag("quick_reply_save").performClick()
                compose.waitUntil(10_000L) { compose.onAllNodes(hasTestTag("quick_reply_status")).fetchSemanticsNodes().isNotEmpty() }
                assertEquals("Synthetic reply", QuickReplyStore.load(context).first().body)
                // Real editor, no Telecom call or message.
            }
        } finally {
            restore(rapid, "templates_encrypted", oldRapid)
            val edit = legal.edit()
            if (had) edit.putInt(LegalAcknowledgement.KEY, previous) else edit.remove(LegalAcknowledgement.KEY)
            assertTrue(edit.commit())
        }
    }
    @Test fun personalCardSelectionPersistsWithoutUnselectedFields() {
        assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish"))
        val card = prefs("personal_business_card")
        val previous = card.getString("fields_encrypted", null)
        try {
            assertTrue(CardStorage.save(context, mapOf(CardField.NAME to "Synthetic Example", CardField.EMAIL to "excluded@example.invalid")))
            assertFalse(CardStorage.loadProfile(context).shareConfigured)
            val entry = SocialProfile("s_00000000-0000-0000-0000-000000000001", SocialService.CUSTOM, "Link","https://example.invalid/me")
            val profile = PersonalCardProfile(mapOf(CardField.NAME to "Synthetic Example", CardField.EMAIL to "excluded@example.invalid"),
                listOf(entry), setOf(CardField.NAME), setOf(entry.id), true, true)
            assertTrue(CardStorage.saveProfile(context, profile))
            val loaded = CardStorage.loadProfile(context)
            assertTrue(loaded.shareConfigured && loaded.autoNfcEnabled)
            assertEquals(setOf(CardField.NAME), loaded.selectedFields)
            assertEquals(setOf(entry.id), loaded.selectedSocialIds)
            val vcard = requireNotNull(loaded.vcard())
            assertTrue(vcard.contains("https://example.invalid/me"))
            assertFalse(vcard.contains("excluded@example.invalid"))
            assertTrue(CardStorage.saveProfile(context, loaded.copy(autoNfcEnabled = false)))
            assertFalse(CardStorage.loadProfile(context).autoNfcEnabled)
            // Only persisted selection/encoding, never RF exchange or actual SMS.
        } finally {
            restore(card,"fields_encrypted",previous)
            PersonalCardForeground.invalidate()
        }
    }

}
