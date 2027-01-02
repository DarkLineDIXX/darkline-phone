// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.contactdetail

import android.app.Activity
import android.app.Instrumentation
import android.content.ContentUris
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.os.Build
import android.os.PatternMatcher
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.Website
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.RawContacts
import androidx.activity.compose.setContent
import androidx.activity.compose.LocalActivityResultRegistryOwner
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.darkline.phone.R
import com.darkline.phone.diagnostics.DiagnosticEvent
import com.darkline.phone.diagnostics.DiagnosticRuntime
import com.darkline.phone.diagnostics.DiagnosticsCollector
import com.darkline.phone.diagnostics.ReportOrigin
import com.darkline.phone.media.DarkLinePhoneTheme
import com.darkline.phone.media.MediaPreferences
import com.darkline.phone.ui.ContactNumber
import com.darkline.phone.ui.MainActivity
import com.darkline.phone.ui.LegalAcknowledgement
import com.darkline.phone.ui.queryPhoneContacts
import java.io.File
import java.util.Locale
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** All contacts/addresses are fabricated. Intent monitors block app/browser handoff. */
@RunWith(AndroidJUnit4::class)
class ContactQuickActionsAndroidTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val instr get()=InstrumentationRegistry.getInstrumentation()
    private val c get()=instr.targetContext
    private val r get()=c.contentResolver
    private val repo get()=ContactRepository(c)
    private val created=mutableListOf<Long>()

    private fun web(provider:String,url:String)=ContactDraftField.fresh(ContactFieldKind.WEBSITE,
        mapOf(Data.DATA1 to url,Data.DATA2 to Website.TYPE_CUSTOM.toString(),Data.DATA3 to provider))
    private fun mail(address:String)=ContactDraftField.fresh(ContactFieldKind.EMAIL,
        mapOf(Data.DATA1 to address,Data.DATA2 to Email.TYPE_WORK.toString()))
    private fun seed(name:String,number:String,extras:List<ContactDraftField>):ContactNumber {
        assertTrue(Build.HARDWARE in setOf("ranchu","goldfish"))
        assertEquals(0,r.query(Phone.CONTENT_URI,arrayOf(Phone._ID),Phone.NUMBER+"=?",arrayOf(number),null)!!.use{it.count})
        val draft=ContactDraft(listOf(ContactDraftField.fresh(ContactFieldKind.NAME,mapOf(Data.DATA1 to name)),
            ContactDraftField.fresh(ContactFieldKind.PHONE,mapOf(Data.DATA1 to number,Data.DATA2 to Phone.TYPE_MOBILE.toString())))+extras)
        val save=repo.create(repo.localSource(),draft)
        assertTrue("Synthetic explicit fields must save",save is ContactSave.Stored)
        val raw=(save as ContactSave.Stored).rawId;created+=raw
        return r.query(Phone.CONTENT_URI,arrayOf(Phone._ID,Phone.CONTACT_ID,Phone.LOOKUP_KEY),
            Phone.RAW_CONTACT_ID+"=?",arrayOf(raw.toString()),null)!!.use{cursor->
            assertTrue(cursor.moveToFirst());ContactNumber(cursor.getLong(0),cursor.getLong(1),cursor.getString(2),name,number,null,false)
        }
    }
    private fun cleanup() { created.forEach{r.delete(ContentUris.withAppendedId(RawContacts.CONTENT_URI,it),null,null)};created.clear() }
    private fun ready(tag:String, expected:Boolean=true) {
        ui.waitUntil(20000) {
            try { ui.onAllNodesWithTag(tag,useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty()==expected }
            catch(e:IllegalStateException) {
                if(e.message?.startsWith("No compose hierarchies found in the app.")==true) false else throw e
            }
        }
    }
    private fun portraitVisible(tag:String) {
        ui.onNodeWithTag("contact_portrait").performScrollToNode(hasTestTag(tag))
        ui.onNodeWithTag(tag).assertIsDisplayed().assertHasClickAction()
    }
    private fun openDirectory() {
        val label=c.getString(R.string.ui_contacts)
        val acknowledge=c.getString(R.string.legal_ack_continue)
        var button:AccessibilityNodeInfo?=null
        ui.waitUntil(12000){
            val root=instr.uiAutomation.rootInActiveWindow?:return@waitUntil false
            val stack=java.util.ArrayDeque<AccessibilityNodeInfo>();stack.add(root)
            while(stack.isNotEmpty()){
                val n=stack.removeFirst()
                if(n.packageName?.toString()==c.packageName && n.isVisibleToUser && n.isClickable){
                    if(n.contentDescription?.toString()==label){button=n;break}
                    if(n.text?.toString()==acknowledge || (0 until n.childCount).any{n.getChild(it)?.text?.toString()==acknowledge}){
                        n.performAction(AccessibilityNodeInfo.ACTION_CLICK);break
                    }
                }
                for(i in 0 until n.childCount)n.getChild(i)?.let(stack::addLast)
            };button!=null
        }
        assertTrue(requireNotNull(button).performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }

    @Test fun actualDirectoryPortraitHasOnlyExplicitZeroOneTwoOrSeveralButtons() {
        try {
        assertTrue("A synthetic AVD only",Build.HARDWARE in setOf("ranchu","goldfish"))
        assertTrue(LegalAcknowledgement.acknowledge(c))
        val contacts=listOf(
            seed("Synthetic quick none","+12025550161",emptyList()),
            seed("Synthetic quick one","+12025550162",listOf(mail("single@example.test"))),
            seed("Synthetic quick two","+12025550163",listOf(web("Telegram","https://t.me/fixture_quick"),mail("pair@example.test"))),
            seed("Synthetic quick many","+12025550164",listOf(web("Telegram","https://t.me/fixture_many"),web("WhatsApp","https://wa.me/12025550164"),
                web("Instagram","https://www.instagram.com/fixture_many/"),mail("many@example.test")))
        )
            val fixtureIds=contacts.map{it.id}.toSet()
            val fixtureRawIds=r.query(RawContacts.CONTENT_URI,arrayOf(RawContacts._ID),RawContacts.DELETED+"=0",null,null)!!.use{cur->
                buildSet{while(cur.moveToNext())add(cur.getLong(0))}
            }
            assertEquals("Only fixture raw contacts are allowed",created.toSet(),fixtureRawIds)
            fun providerIdentity():String {
                val rows=c.queryPhoneContacts()
                assertEquals("No external contacts in fixture",fixtureIds,rows.map{it.id}.toSet())
                return rows.joinToString(";"){row->
                    val i=contacts.indexOfFirst{it.id==row.id}
                    "index=$i:id=${row.id}:aggregate=${row.contactId}:lookup=${row.lookupKey.hashCode()}:account=${row.accountType}:numberMatch=${row.number==contacts[i].number}"
                }
            }
            for((index,contact) in contacts.withIndex()) {
                println("DIRECTORY_FIXTURE_BEFORE index=$index ${providerIdentity()}")
                ActivityScenario.launch<MainActivity>(Intent(c,MainActivity::class.java).setAction(Intent.ACTION_MAIN)).use{frame->
                    openDirectory()
                    ui.onNodeWithTag("prism_contacts_list").performScrollToNode(hasText(contact.name))
                    val matcher=hasText(contact.name) and hasClickAction()
                    ui.waitUntil(12000){ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() || ui.onAllNodes(matcher,useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty()}
                    fun actualRow():SemanticsNodeInteraction {
                        val matches=ui.onAllNodes(matcher).fetchSemanticsNodes()
                        return if(matches.size==1)ui.onNode(matcher) else ui.onNode(matcher,useUnmergedTree=true)
                    }
                    // The dock floats above the LazyColumn. Compose's partial visibility alone
                    // is insufficient for a real tap, especially on API36 portrait emulators.
                    val rootBounds=ui.onRoot().fetchSemanticsNode().boundsInRoot
                    val safeBottom=rootBounds.bottom-100*c.resources.displayMetrics.density
                    if(actualRow().fetchSemanticsNode().boundsInRoot.bottom>safeBottom){
                        ui.onNodeWithTag("prism_contacts_list").performTouchInput{swipeUp(startY=height*.72f,endY=height*.27f,durationMillis=350)}
                        ui.waitForIdle()
                    }
                    val row=actualRow().assertIsDisplayed().assertHasClickAction()
                    assertTrue("Fixture row $index must be above the floating dock before real tap",row.fetchSemanticsNode().boundsInRoot.bottom<=safeBottom)
                    row.performTouchInput{click()}
                    ui.waitForIdle()
                    try { ready("contact_portrait") }
                    catch(failure:Throwable) {
                        // Only fixture contacts are present; capture stage, no raw device log.
                        val folder=File(c.cacheDir,"quick-link-proof").apply{mkdirs()}
                        File(folder,"directory-failure-$index.txt").writeText("DIRECTORY_FIXTURE_AFTER index=$index ${providerIdentity()}\n"+ui.onRoot(useUnmergedTree=true).printToString().take(12000))
                        val screenshot=ui.onRoot().captureToImage().asAndroidBitmap()
                        File(folder,"directory-failure-$index.png").outputStream().use{screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)}
                        throw AssertionError("Actual directory failed opening synthetic contact index $index",failure)
                    }
                    if(index==0) {
                        ui.onNodeWithTag("contact_portrait").performScrollToNode(hasTestTag("portrait_number_"+contact.id))
                        ui.onNodeWithTag("portrait_quick_actions",useUnmergedTree=true).assertDoesNotExist()
                    } else {
                        portraitVisible("portrait_quick_EMAIL")
                        if(index>=2)portraitVisible("portrait_quick_TELEGRAM")
                        if(index==3){portraitVisible("portrait_quick_WHATSAPP");portraitVisible("portrait_quick_INSTAGRAM")}
                        else {ui.onNodeWithTag("portrait_quick_WHATSAPP").assertDoesNotExist();ui.onNodeWithTag("portrait_quick_INSTAGRAM").assertDoesNotExist()}
                    }
                    ui.onNodeWithTag("contact_portrait").performScrollToIndex(0)
                    frame.onActivity{it.onBackPressedDispatcher.onBackPressed()}
                    ready("contact_portrait",false)
                }
            }
        }finally{cleanup()}
    }

    @Test fun exactProfileAndMailChooserDispatchThroughActualContactCard() {
        val contact=seed("Synthetic chooser","+12025550165",listOf(
            web("Telegram","https://t.me/fixture_first"),
            web("Telegram","https://t.me/fixture_second"),
            web("Telegram","https://t.me/Fixture_First"),
            web("WhatsApp","https://wa.me/12025550165"),
            mail("one@example.test"),mail("two@example.test"),mail("one@EXAMPLE.TEST")
        ))
        // Exact intent filters only, blocking before any system/external app starts.
        val telegram=instr.addMonitor(IntentFilter(Intent.ACTION_VIEW).apply{
            addDataScheme("https");addDataAuthority("t.me",null);addDataPath("/fixture_second",PatternMatcher.PATTERN_LITERAL)
        },Instrumentation.ActivityResult(Activity.RESULT_OK,null),true)
        val email=instr.addMonitor(IntentFilter(Intent.ACTION_SENDTO).apply{
            addDataScheme("mailto");addDataSchemeSpecificPart("two@example.test",PatternMatcher.PATTERN_LITERAL)
        },Instrumentation.ActivityResult(Activity.RESULT_OK,null),true)
        val whatsapp=instr.addMonitor(IntentFilter(Intent.ACTION_VIEW).apply{
            addDataScheme("https");addDataAuthority("wa.me",null);addDataPath("/12025550165",PatternMatcher.PATTERN_LITERAL)
        },Instrumentation.ActivityResult(Activity.RESULT_OK,null),true)
        val unexpectedView=instr.addMonitor(IntentFilter(Intent.ACTION_VIEW).apply{
            listOf("https","http","tg","whatsapp","intent","file","content","tel").forEach(::addDataScheme)
        },Instrumentation.ActivityResult(Activity.RESULT_CANCELED,null),true)
        val unexpectedSend=instr.addMonitor(IntentFilter(Intent.ACTION_SENDTO).apply{
            listOf("mailto","sms","smsto","tel").forEach(::addDataScheme)
        },Instrumentation.ActivityResult(Activity.RESULT_CANCELED,null),true)
        try {
            ActivityScenario.launch<MainActivity>(Intent(c,MainActivity::class.java).setAction(Intent.ACTION_DIAL)).use{frame->
                frame.onActivity{a->a.setContent{DarkLinePhoneTheme{
                    InternalContactDetail(a,contact,listOf(contact),onDial={fail("No call")},onCopy={},onProvider={_,_->fail("No invented provider call")},onEdit={})
                }}}
                ready("contact_portrait")
                portraitVisible("portrait_quick_TELEGRAM")
                ui.onNodeWithTag("portrait_quick_TELEGRAM").performClick()
                ready("portrait_quick_chooser")
                ui.onNodeWithTag("portrait_quick_choice_0").assertIsDisplayed()
                ui.onNodeWithTag("portrait_quick_choice_1").assertIsDisplayed()
                ui.onNodeWithTag("portrait_quick_choice_2").assertDoesNotExist()
                ui.onNodeWithTag("portrait_quick_choice_1").assertTextContains("https://t.me/fixture_second").performClick()
                ui.waitUntil(5000){telegram.hits==1}
                portraitVisible("portrait_quick_EMAIL")
                ui.onNodeWithTag("portrait_quick_EMAIL").performClick()
                ready("portrait_quick_chooser")
                ui.onNodeWithTag("portrait_quick_choice_2").assertDoesNotExist()
                ui.onNodeWithTag("portrait_quick_choice_1").assertTextContains("two@example.test").performClick()
                ui.waitUntil(5000){email.hits==1}
                portraitVisible("portrait_quick_WHATSAPP")
                ui.onNodeWithTag("portrait_quick_WHATSAPP").performClick()
                ui.waitUntil(5000){whatsapp.hits==1}
                assertEquals(1,telegram.hits);assertEquals(1,email.hits);assertEquals(1,whatsapp.hits)
                assertEquals(0,unexpectedView.hits);assertEquals(0,unexpectedSend.hits)
            }
        }finally{instr.removeMonitor(telegram);instr.removeMonitor(email);instr.removeMonitor(whatsapp);instr.removeMonitor(unexpectedView);instr.removeMonitor(unexpectedSend);cleanup()}
    }

    @Test fun compactGridEqualHeightAndReadableLabelsAcrossThemesAtLargeFont() {
        val contact=seed("Synthetic themes","+12025550166",listOf(
            web("Telegram","https://t.me/fixture_theme"),web("WhatsApp","https://wa.me/12025550166"),
            web("Instagram","https://www.instagram.com/fixture_theme/"),mail("theme@example.test")))
        val prefs=MediaPreferences(c);val original=prefs.themeMode
        val output=File(c.cacheDir,"quick-link-proof").apply{mkdirs()}
        try{
            for((theme,language) in listOf("light" to "en","dark" to "ru","amoled" to "ru")) {
                assertTrue(prefs.prefs.edit().putString("theme_mode",theme).commit())
                ActivityScenario.launch<MainActivity>(Intent(c,MainActivity::class.java).setAction(Intent.ACTION_DIAL)).use{frame->
                    frame.onActivity{a->a.setContent{DarkLinePhoneTheme{
                        val d=LocalDensity.current.density
                        val config=Configuration(a.resources.configuration).apply{setLocale(Locale.forLanguageTag(language))}
                        CompositionLocalProvider(LocalDensity provides Density(d,1.15f), LocalContext provides a.createConfigurationContext(config), LocalConfiguration provides config,
                            LocalActivityResultRegistryOwner provides a) {
                            Box(Modifier.fillMaxSize(),contentAlignment=Alignment.TopCenter){
                                Box(Modifier.width(320.dp).fillMaxHeight()){
                                    InternalContactDetail(a,contact,listOf(contact),onDial={fail("No call")},onCopy={},onProvider={_,_->},onEdit={})
                                }
                            }
                        }
                    }}}
                    ready("contact_portrait")
                    portraitVisible("portrait_quick_EMAIL")
                    val bounds=listOf("TELEGRAM","WHATSAPP","INSTAGRAM","EMAIL").map{
                        ui.onNodeWithTag("portrait_quick_"+it).assertIsDisplayed().assertHasClickAction().fetchSemanticsNode().boundsInRoot
                    }
                    val scale=c.resources.displayMetrics.density
                    assertTrue(bounds.all{it.width>=48*scale && it.height>=48*scale})
                    assertTrue(bounds.maxOf{it.height}-bounds.minOf{it.height}<=2f)
                    val emailLabel=if(language=="ru")"Почта" else "Email"
                    ui.onNodeWithTag("portrait_quick_EMAIL").assertIsDisplayed().assertTextContains(emailLabel).assertContentDescriptionEquals(emailLabel)
                    val bitmap=ui.onRoot().captureToImage().asAndroidBitmap()
                    File(output,"$theme.png").outputStream().use{assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it))}
                }
            }
        }finally{prefs.prefs.edit().putString("theme_mode",original).commit();cleanup()}
    }

    @Test fun rejectedHandoffOffersStructuredPrivateReportFromActualAction() {
        assertTrue(Build.HARDWARE in setOf("ranchu","goldfish"))
        val privateAddress="fixture_private@example.test"
        val target=ContactQuickTarget(ContactQuickChannel.EMAIL,privateAddress)
        ActivityScenario.launch<MainActivity>(Intent(c,MainActivity::class.java).setAction(Intent.ACTION_DIAL)).use{frame->
            frame.onActivity{a->a.setContent{DarkLinePhoneTheme{
                ContactQuickActions(listOf(ContactQuickGroup(ContactQuickChannel.EMAIL,null,listOf(target))),true,{false})
            }}}
            ready("portrait_quick_EMAIL")
            ui.onNodeWithTag("portrait_quick_EMAIL").performClick()
            ready("portrait_quick_failure")
            ui.onNodeWithTag("portrait_quick_report").assertIsDisplayed().performClick()
            val review=c.getString(R.string.diagnostics_show_preview)
            ui.waitUntil(12000) {
                try{ui.onAllNodesWithText(review).fetchSemanticsNodes().isNotEmpty()}
                catch(e:IllegalStateException){if(e.message?.startsWith("No compose hierarchies found in the app.")==true)false else throw e}
            }
            ui.onNodeWithText(review).performScrollTo().performClick()
            val exact=ui.onNodeWithTag("diagnostics_exact_preview",useUnmergedTree=true).fetchSemanticsNode()
                .config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString{it.text}
            val json=org.json.JSONObject(exact)
            assertTrue(exact.contains("CONTACT_EMAIL_OPEN"));assertFalse(exact.contains(privateAddress))
            assertFalse(json.has("user_description"));assertFalse(json.has("crash"));assertFalse(json.getBoolean("screenshot_attached"))
            ui.onNodeWithText(c.getString(R.string.diagnostics_back)).performClick()
        }
    }

    @Test fun handoffFailuresAreTypedAndDoNotLeakRecipientOrUrl() {
        val target=ContactQuickTarget(ContactQuickChannel.TELEGRAM,"https://t.me/fixture_sensitive")
        var invoked=0
        assertFalse(ContactQuickActionDispatcher.open(target){intent->
            invoked++;assertEquals(Intent.ACTION_VIEW,intent.action);assertEquals(target.value,intent.data.toString());false
        })
        assertEquals(1,invoked)
        assertFalse(ContactQuickActionDispatcher.open(ContactQuickTarget(ContactQuickChannel.EMAIL,"fixture@example.test?bcc=bad@example.test")){
            fail("Unsafe address must never launch");true
        })
        val current=DiagnosticRuntime.breadcrumbs()
        assertTrue(current.any{it.event==DiagnosticEvent.CONTACT_SOCIAL_OPEN && it.outcome==com.darkline.phone.diagnostics.DiagnosticOutcome.FAILED})
        assertTrue(current.any{it.event==DiagnosticEvent.CONTACT_EMAIL_OPEN && it.outcome==com.darkline.phone.diagnostics.DiagnosticOutcome.BLOCKED})
        val report=DiagnosticsCollector.collect(c,ReportOrigin.HANDLED_ERROR,null).toString()
        assertTrue(report.contains("CONTACT_SOCIAL_OPEN"));assertTrue(report.contains("CONTACT_EMAIL_OPEN"))
        assertFalse(report.contains("fixture_sensitive"));assertFalse(report.contains("fixture@example.test"))
    }
}
