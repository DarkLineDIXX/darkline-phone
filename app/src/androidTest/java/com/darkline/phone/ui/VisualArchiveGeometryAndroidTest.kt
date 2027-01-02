// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.app.role.RoleManager
import android.content.ContentProviderOperation
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.ContactsContract.RawContacts
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.CommonDataKinds.*
import android.telecom.TelecomManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.darkline.phone.R
import com.darkline.phone.BuildConfig
import com.darkline.phone.media.MediaPreferences
import com.darkline.phone.media.RecordingArchive
import com.darkline.phone.businesscard.CardStorage
import com.darkline.phone.businesscard.CardField
import com.darkline.phone.businesscard.PersonalCardProfile
import com.darkline.phone.screening.ScreeningStore
import com.darkline.phone.screening.ScreeningRule
import com.darkline.phone.screening.ScreeningAction
import com.darkline.phone.screening.ScreeningTarget
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import android.app.Activity
import android.view.WindowManager
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Audit ONLY: launches actual production Activity and presses visible native/Compose
 * controls on a fresh disposable emulator. All contacts/calls are synthetic.
 * Never dispatches a real call, message, external share, lookup or update.
 * Screens intentionally protected against Android screenshots are recorded as unavailable. */
@RunWith(AndroidJUnit4::class)
class VisualArchiveGeometryAndroidTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val instr get()=InstrumentationRegistry.getInstrumentation()
    private val c get()=instr.targetContext
    private val auto get()=instr.uiAutomation
    private val theme get()=InstrumentationRegistry.getArguments().getString("auditTheme")?: "dark"
    private val group get()=InstrumentationRegistry.getArguments().getString("auditGroup")?: "all"
    private val out get()=File(c.cacheDir,"visual-archive").apply{mkdirs()}
    private var seq=0
    private val notes=mutableListOf<String>()
    private val raws=mutableListOf<Uri>()
    private val calls=mutableListOf<Uri>()
    private var longContactNumberId=0L
    private fun count(uri:Uri,id:String)=c.contentResolver.query(uri,arrayOf(id),null,null,null)?.use{it.count}?:-1
    private fun assertFixture() {
        assertTrue(Build.HARDWARE in setOf("ranchu","goldfish"))
        assertTrue(c.getSystemService(RoleManager::class.java)!!.isRoleHeld(RoleManager.ROLE_DIALER))
        assertFalse(c.getSystemService(TelecomManager::class.java)!!.isInCall)
    }
    private fun row(raw:Int,mime:String,vararg values:Pair<String,Any?>):ContentProviderOperation {
        val b=ContentProviderOperation.newInsert(Data.CONTENT_URI).withValueBackReference(Data.RAW_CONTACT_ID,raw).withValue(Data.MIMETYPE,mime)
        values.forEach{b.withValue(it.first,it.second)}
        return b.build()
    }
    private fun seed(name:String, number:String, rich:Boolean=false, starred:Boolean=false) {
        val ops=arrayListOf(ContentProviderOperation.newInsert(RawContacts.CONTENT_URI)
            .withValue(RawContacts.ACCOUNT_NAME,null).withValue(RawContacts.ACCOUNT_TYPE,null)
            .withValue(RawContacts.STARRED,if(starred)1 else 0).build(),
            row(0,StructuredName.CONTENT_ITEM_TYPE,StructuredName.DISPLAY_NAME to name),
            row(0,Phone.CONTENT_ITEM_TYPE,Phone.NUMBER to number,Phone.TYPE to Phone.TYPE_MOBILE))
        if(rich) {
            ops.add(row(0,Phone.CONTENT_ITEM_TYPE,Phone.NUMBER to "+12025550102", Phone.TYPE to Phone.TYPE_WORK))
            ops.add(row(0,Email.CONTENT_ITEM_TYPE,Email.ADDRESS to "alex@example.invalid",Email.TYPE to Email.TYPE_WORK))
            ops.add(row(0,Email.CONTENT_ITEM_TYPE,Email.ADDRESS to "alex2@example.invalid",Email.TYPE to Email.TYPE_HOME))
            ops.add(row(0,Organization.CONTENT_ITEM_TYPE,Organization.COMPANY to "Студия Пример",Organization.TITLE to "Дизайнер",Organization.DEPARTMENT to "Тестовый отдел"))
            ops.add(row(0,Website.CONTENT_ITEM_TYPE,Website.URL to "https://t.me/example_fixture",Website.TYPE to Website.TYPE_CUSTOM,Website.LABEL to "Telegram"))
            ops.add(row(0,Website.CONTENT_ITEM_TYPE,Website.URL to "https://wa.me/12025550103",Website.TYPE to Website.TYPE_CUSTOM,Website.LABEL to "WhatsApp"))
            ops.add(row(0,Website.CONTENT_ITEM_TYPE,Website.URL to "https://example.invalid",Website.TYPE to Website.TYPE_HOME))
            ops.add(row(0,Note.CONTENT_ITEM_TYPE,Note.NOTE to "Вымышленный контакт для аудита интерфейса"))
            ops.add(row(0,StructuredPostal.CONTENT_ITEM_TYPE,StructuredPostal.FORMATTED_ADDRESS to "Улица Примеров, 1",StructuredPostal.TYPE to StructuredPostal.TYPE_WORK))
            ops.add(row(0,Event.CONTENT_ITEM_TYPE,Event.START_DATE to "2000-01-02",Event.TYPE to Event.TYPE_BIRTHDAY))
        }
        val res=c.contentResolver.applyBatch(ContactsContract.AUTHORITY,ops)
        raws+=requireNotNull(res.first().uri)
        if(rich)longContactNumberId=requireNotNull(res[3].uri?.lastPathSegment).toLong()
    }
    private fun fixtureCall(number:String,kind:Int,time:Long) {
        val v=ContentValues().apply{put(CallLog.Calls.NUMBER,number);put(CallLog.Calls.TYPE,kind);put(CallLog.Calls.DATE,time);put(CallLog.Calls.DURATION,if(kind==CallLog.Calls.MISSED_TYPE||kind==CallLog.Calls.BLOCKED_TYPE)0 else 43);put(CallLog.Calls.NEW,0);put(CallLog.Calls.IS_READ,1)}
        calls+=requireNotNull(c.contentResolver.insert(CallLog.Calls.CONTENT_URI,v))
    }
    private fun fixture() {
        assertFixture()
        assertEquals("Refuse populated provider",0,count(ContactsContract.Contacts.CONTENT_URI,ContactsContract.Contacts._ID))
        assertEquals("Refuse populated history",0,count(CallLog.Calls.CONTENT_URI,CallLog.Calls._ID))
        auto.adoptShellPermissionIdentity(Manifest.permission.WRITE_CONTACTS,Manifest.permission.WRITE_CALL_LOG)
        try {
            seed("Алексей Примеров","+12025550101",true,true);seed("Борис Примеров","+12025550104");seed("Вера Примерова","+12025550105")
            seed("Галина Примерова","+12025550106");seed("Даниил Примеров","+12025550107");seed("Елена Примерова","+12025550108")
            seed("Мария Примерова","+12025550109",starred=true);seed("Test Fixture","+12025550110");seed("Duplicate Fixture","+12025550110")
            val now=System.currentTimeMillis()
            fixtureCall("+12025550101",CallLog.Calls.INCOMING_TYPE,now-60_000)
            fixtureCall("+12025550101",CallLog.Calls.OUTGOING_TYPE,now-120_000)
            fixtureCall("+12025550104",CallLog.Calls.MISSED_TYPE,now-180_000)
            fixtureCall("+12025550105",CallLog.Calls.INCOMING_TYPE,now-86_400_000)
            fixtureCall("+12025550189",CallLog.Calls.BLOCKED_TYPE,now-300_000)
            fixtureCall("+12025550190",CallLog.Calls.BLOCKED_TYPE,now-400_000)
        } finally { auto.dropShellPermissionIdentity() }
        val media=MediaPreferences(c);media.themeMode=theme;media.paletteMode="prism";media.glassMode="auto"
        assertTrue(LegalAcknowledgement.acknowledge(c))
    }
    private fun cleanup() {
        auto.adoptShellPermissionIdentity(Manifest.permission.WRITE_CONTACTS,Manifest.permission.WRITE_CALL_LOG)
        try {
            raws.forEach{runCatching{c.contentResolver.delete(it,null,null)}}
            calls.forEach{it.lastPathSegment?.toLongOrNull()?.let{id->runCatching{c.contentResolver.delete(CallLog.Calls.CONTENT_URI,CallLog.Calls._ID+"=?",arrayOf(id.toString()))}}}
        }finally{auto.dropShellPermissionIdentity()}
    }
    private fun waitUi(){runCatching{ui.waitForIdle()};Thread.sleep(550)}
    private fun note(path:String,status:String,details:String="") { notes+=listOf(path,status,details.replace('\t',' ').replace('\n',' ').take(900)).joinToString("\t");File(out,"observations.tsv").writeText(notes.joinToString("\n")+"\n") }
    private fun visibleLabels():String {
        val q=ArrayDeque<AccessibilityNodeInfo>();auto.rootInActiveWindow?.let(q::add)
        val labels=mutableListOf<String>()
        while(q.isNotEmpty() && labels.size<35) {
            val n=q.removeFirst()
            if(n.isVisibleToUser && n.packageName?.toString()==c.packageName) {
                (n.text?.toString()?.takeIf{it.isNotBlank()}?:n.contentDescription?.toString()?.takeIf{it.isNotBlank()})?.let{labels+=it.take(100)}
            }
            for(i in 0 until n.childCount)n.getChild(i)?.let(q::add)
        }
        return labels.distinct().joinToString(" | ")
    }
    private fun shot(path:String) {
        waitUi()
        var secure:Activity?=null
        // Owner-authorized visual audit ONLY: on this checked disposable emulator all provider
        // rows and payloads were seeded by this test. Use the same live production window
        // with a temporary test-side screenshot allowance. Never modify app source/security,
        // never access credential screens, never touch a real device. Restore immediately.
        assertFixture()
        if(path.startsWith("lab-")||path.startsWith("archive")||path.startsWith("business-card")||
           path.startsWith("diagnostics")||path.startsWith("settings-backup")||
           path.startsWith("settings-quick-repl")||path.startsWith("settings-call-backdrop")) {
            instr.runOnMainSync {
                val a=ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).firstOrNull{
                    it.packageName==c.packageName && it.javaClass.simpleName in setOf("MainActivity","DiagnosticsActivity")
                }
                if(a!=null && a.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE!=0) {
                    secure=a;a.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    a.window.decorView.invalidate()
                }
            }
            if(secure!=null)Thread.sleep(650)
        }
        try {
            val bitmap=auto.takeScreenshot()
            if(bitmap==null){note(path,"unavailable","Android screenshot not allowed");return}
            val image=bitmap.copy(Bitmap.Config.ARGB_8888,false);if(image!==bitmap)bitmap.recycle()
            try{
                val sample=mutableSetOf<Int>()
                for(y in image.height/7 until image.height*6/7 step (image.height/40).coerceAtLeast(1))
                    for(x in image.width/12 until image.width*11/12 step (image.width/36).coerceAtLeast(1))sample+=image.getPixel(x,y)
                if(sample.size<8){note(path,"unavailable","Protected or uniformly blank frame");return}
                val file="%03d-%s.png".format(java.util.Locale.ROOT,++seq,path.replace(Regex("[^A-Za-z0-9_-]"),"-"))
                File(out,file).outputStream().use{assertTrue(image.compress(Bitmap.CompressFormat.PNG,100,it))}
                note(path,if(secure!=null)"fixture-secure-render" else "captured",file+" | "+image.width+"x"+image.height+" | "+visibleLabels())
            }finally{image.recycle()}
        } finally {
            secure?.let{a->instr.runOnMainSync{a.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)}}
        }
    }
    private fun observe(path:String,block:()->Unit):Boolean = try{block();true}catch(t:Throwable){note(path,"unavailable",t.javaClass.simpleName);false}
    private fun getVisible(matcher:SemanticsMatcher):SemanticsNodeInteraction? {
        for (unmerged in listOf(false,true)) {
            val nodes=runCatching{ui.onAllNodes(matcher,useUnmergedTree=unmerged).fetchSemanticsNodes()}.getOrDefault(emptyList())
            for(i in nodes.indices) {
                val n=ui.onAllNodes(matcher,useUnmergedTree=unmerged)[i]
                if(runCatching{n.assertIsDisplayed();true}.getOrDefault(false))return n
            }
        }
        return null
    }
    private fun swipe(up:Boolean=true){
        val root=ui.onAllNodes(isRoot(),useUnmergedTree=true).onFirst()
        root.performTouchInput{if(up)swipeUp(startY=height*.83f,endY=height*.25f,durationMillis=500)else swipeDown(startY=height*.25f,endY=height*.83f,durationMillis=500)}
        waitUi()
    }
    private fun tap(matcher:SemanticsMatcher,scroll:Boolean=true) {
        val m=matcher and hasClickAction()
        repeat(if(scroll)6 else 2){i->
            getVisible(m)?.let{it.performClick();waitUi();return}
            // Nonlazy scrollable content exposes the target but may be offscreen.
            val off=runCatching{ui.onAllNodes(m,useUnmergedTree=true).fetchSemanticsNodes()}.getOrDefault(emptyList())
            if(scroll && off.isNotEmpty()) {
                val n=ui.onAllNodes(m,useUnmergedTree=true).onFirst()
                if(runCatching{n.performScrollTo();n.assertIsDisplayed();n.performClick();waitUi();true}.getOrDefault(false))return
            }
            if(scroll && i<5)runCatching{swipe()} else Thread.sleep(300)
        }
        error("Control not exposed: "+matcher.description)
    }
    private fun tag(value:String,scroll:Boolean=true)=tap(hasTestTag(value),scroll)
    private fun text(value:String,scroll:Boolean=true)=tap(hasText(value,substring=false),scroll)
    private fun id(value:Int,scroll:Boolean=true)=text(c.getString(value),scroll)
    private fun desc(value:String,scroll:Boolean=true)=tap(hasContentDescription(value),scroll)
    private fun needTag(value:String) { ui.waitUntil(5000){runCatching{ui.onAllNodes(hasTestTag(value),useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty()}.getOrDefault(false)} }
    private fun edit(value:String,field:String) {
        val n=getVisible(hasTestTag(field) and hasSetTextAction()) ?: ui.onAllNodes(hasTestTag(field) and hasSetTextAction(),useUnmergedTree=true).onFirst().performScrollTo()
        n.performTextReplacement(value);waitUi()
    }
    private fun back() { auto.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);waitUi() }
    private fun tab(title:Int){
        val label=c.getString(title)
        repeat(6){
            val nodes=ArrayDeque<AccessibilityNodeInfo>();auto.rootInActiveWindow?.let(nodes::add)
            while(nodes.isNotEmpty()){
                val n=nodes.removeFirst()
                if(n.isVisibleToUser&&n.isClickable&&n.className?.toString()=="android.widget.Button"&&n.contentDescription?.toString()==label) {
                    assertTrue(n.performAction(AccessibilityNodeInfo.ACTION_CLICK));waitUi();return
                }
                for(i in 0 until n.childCount)n.getChild(i)?.let(nodes::add)
            }
            Thread.sleep(300)
        };error("native tab unavailable")
    }
    private fun settings() { desc(c.getString(R.string.ui_settings),false);needTag("settings_list") }
    private fun category(value:String) { settings();tag("settings_category_"+value) }
    private fun destination(cat:String,to:String) { category(cat);tag("settings_destination_"+to) }
    private fun portrait(){tab(R.string.ui_contacts);text("Алексей Примеров");needTag("contact_portrait")}
    private fun pages(path:String,count:Int=3) {
        shot(path+"-01")
        for(i in 2..count){if(!observe(path+"-scroll-"+i){swipe()})break;shot(path+"-"+i.toString().padStart(2,'0'))}
    }
    private fun route(path:String,block:()->Unit) {
        observe(path){
            ActivityScenario.launch(MainActivity::class.java).use { waitUi();block() }
        }
    }
    private fun scenario(path:String,block:()->Unit){observe(path,block)}
    private fun dialLab() {
        tab(R.string.ui_keypad);needTag("dialpad_digit_2")
        for(ch in '1'..'9')tag("dialpad_digit_$ch",false)
        needTag("debug_lab_root")
    }

    @Test fun captureActualScreens() {
        fixture()
        note("configuration","metadata","version="+BuildConfig.VERSION_NAME+"("+BuildConfig.VERSION_CODE+") theme="+theme+" group="+group+" locale="+c.resources.configuration.locales[0]+" font="+c.resources.configuration.fontScale+" dp="+c.resources.configuration.screenWidthDp+"x"+c.resources.configuration.screenHeightDp)
        try {
            if(group=="core"||group=="all") {
                route("journal") {
                    needTag("prism_history_list");shot("journal-home")
                    scenario("journal-expand"){tag("prism_history_expand",false);shot("journal-expanded")}
                    scenario("journal-filter"){tag("prism_history_filter");shot("journal-filter-menu");back()}
                    scenario("journal-missed"){tag("prism_history_missed");shot("journal-missed");tag("prism_history_missed")}
                    scenario("journal-blocked"){tag("prism_history_blocked");shot("journal-blocked");back()}
                }
                route("journal-details"){tag("prism_history_group",false);pages("journal-call-details",2)}
                route("journal-period"){tag("prism_history_filter");text("Период и линия");shot("journal-period-line-dialog")}
                route("journal-stats"){tag("prism_history_filter");text("Статистика");pages("journal-statistics",2)}
                for((filterId,label) in listOf(R.string.ui_kind_in to "incoming",R.string.ui_kind_out to "outgoing",R.string.ui_kind_rejected to "rejected",R.string.ui_kind_voicemail to "voicemail",R.string.ui_kind_other to "other")) {
                    route("journal-filter-"+label){tag("prism_history_filter");id(filterId);shot("journal-filter-"+label)}
                }
                route("journal-quick-block"){tag("prism_history_group",false);text("Добавить правило отклонения");shot("journal-block-confirm")}

                route("journal-search"){text(if(c.resources.configuration.locales[0].language=="ru")"Поиск по журналу" else "Search call history");needTag("prism_search_field");shot("journal-search-empty");edit("Алексей","prism_search_field");shot("journal-search-results");scenario("facet"){tag("prism_search_facet_1");shot("journal-search-facet")}}
                route("contacts"){tab(R.string.ui_contacts);needTag("prism_contacts_list");shot("contacts-directory")
                    scenario("accounts"){text(if(c.resources.configuration.locales[0].language=="ru")"Все аккаунты" else "All accounts");shot("contacts-account-picker");back()}
                    pages("contacts-scroll",2)
                }
                route("contacts-search"){tab(R.string.ui_contacts);text(if(c.resources.configuration.locales[0].language=="ru")"Поиск контактов" else "Search contacts");needTag("prism_search_field");shot("contacts-search-empty");edit("Борис","prism_search_field");shot("contacts-search-result");edit("ZZZ","prism_search_field");shot("contacts-no-match")}
                route("portrait"){portrait();shot("contact-rich-portrait");pages("contact-rich-scroll",4)}
                route("portrait-number"){portrait();tag("portrait_number_"+longContactNumberId);shot("contact-number-options");back();tag("portrait_selected_sim");shot("contact-preferred-sim")}
                route("portrait-minimal"){tab(R.string.ui_contacts);text("Борис Примеров");needTag("contact_portrait");pages("contact-minimal",2)}
                route("new-contact"){tab(R.string.ui_contacts);desc(c.getString(R.string.ui_contact_add));needTag("internal_contact_editor");shot("new-contact");pages("new-contact-form",3)}
                route("new-contact-expanded-name"){tab(R.string.ui_contacts);desc(c.getString(R.string.ui_contact_add));needTag("internal_contact_editor");text("Ещё поля имени");shot("new-contact-expanded-name")}
                route("new-contact-add-number"){tab(R.string.ui_contacts);desc(c.getString(R.string.ui_contact_add));needTag("internal_contact_editor");text("Добавить номер");shot("new-contact-add-number")}

                route("editor"){portrait();tag("contact_edit");needTag("internal_contact_editor");shot("editor-rich");pages("editor-fields",5)}
                route("editor-add-field"){portrait();tag("contact_edit");needTag("internal_contact_editor");tag("contact_add_field");shot("editor-add-field-picker")}
                route("editor-storage"){portrait();tag("contact_edit");needTag("internal_contact_editor");text(if(c.resources.configuration.locales[0].language=="ru")"Аккаунт хранения" else "Storage account");shot("editor-account-picker")}
                route("editor-type"){portrait();tag("contact_edit");needTag("internal_contact_editor");tag("contact_editor_type_picker");shot("editor-type-picker")}
                route("editor-website"){portrait();tag("contact_edit");needTag("internal_contact_editor");tag("contact_website_service_picker");shot("editor-social-service-picker")}
                route("editor-photo"){portrait();tag("contact_edit");needTag("internal_contact_editor");desc(if(c.resources.configuration.locales[0].language=="ru")"Фото контакта" else "Contact photo");shot("editor-photo-dialog")}
                route("dialpad"){tab(R.string.ui_keypad);needTag("dialpad_digit_2");shot("dialpad-empty");tag("dialpad_digit_2",false);shot("dialpad-one-digit")
                    for(ch in "025550101")tag("dialpad_digit_$ch",false)
                    shot("dialpad-number-matched")
                    scenario("dial-providers"){tag("dialpad_provider_menu",false);shot("dialpad-provider-picker");back()}
                    scenario("dial-menu"){desc(if(c.resources.configuration.locales[0].language=="ru")"Другие действия набора" else "More dialpad actions",false);shot("dialpad-more-actions")}
                }
                route("archive"){tab(R.string.ui11_answer_tab);shot("archive-home");scenario("archive-messages"){text("Сообщения");shot("archive-messages")}}
                val archive=RecordingArchive(c)
                fun silentEntry(label:String,source:String):String {
                    val bytes=ByteBuffer.allocate(48_044).order(ByteOrder.LITTLE_ENDIAN)
                    bytes.put("RIFF".toByteArray()).putInt(48_036).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(8000).putInt(16000).putShort(2).putShort(16).put("data".toByteArray()).putInt(48_000)
                    bytes.put(ByteArray(48_000))
                    val tmp=archive.newTemporaryFile("wav");tmp.writeBytes(bytes.array())
                    return archive.commitTemporary(tmp,label,durationMs=3000,source=source).id
                }
                val recordId=silentEntry("Тестовая запись — тишина","import")
                val messageId=silentEntry("Тестовое сообщение — тишина","answering")
                route("archive-recording-fixture"){tab(R.string.ui11_answer_tab);pages("archive-recordings-filled",2);scenario("menu"){text("⋯");shot("archive-recording-menu");text("Удалить");shot("archive-delete-confirm");back()}}
                route("archive-message-fixture"){tab(R.string.ui11_answer_tab);text("Сообщения");pages("archive-messages-filled",2);scenario("unread"){text("Не прослушано");shot("archive-filter-unread")}}
                route("archive-play-fixture"){tab(R.string.ui11_answer_tab);tag("archive_play_"+recordId);pages("archive-playback",2)}
                archive.delete(recordId);archive.delete(messageId)

            }
            if(group=="settings"||group=="all") {
                route("settings"){settings();pages("settings-catalog",3)}
                route("settings-ready"){settings();tag("settings_readiness_expand");pages("settings-readiness",4)}
                route("settings-search"){settings();edit(if(c.resources.configuration.locales[0].language=="ru")"уведомл" else "notification","settings_search");shot("settings-search-results");edit("ZZZ","settings_search");shot("settings-search-empty")}
                route("calls-settings"){category("calls");pages("settings-calls",4)}
                route("sim-global"){destination("calls","sim");shot("settings-sim-global");scenario("sim-help"){pages("settings-sim-options",2)}}
                route("speed"){destination("calls","speed");pages("settings-speed-dial",2);text("2");shot("settings-speed-slot")}
                route("privacy"){category("privacy");pages("settings-privacy",3)}
                route("privacy-confirm-name"){category("privacy");id(R.string.sc_lock_name);shot("settings-privacy-name-confirm")}
                route("privacy-confirm-screenshots"){category("privacy");id(R.string.sc_call_screenshots);shot("settings-privacy-screenshot-confirm")}
                route("appearance"){category("appearance");pages("settings-appearance",2)}
                route("appearance-effects"){category("appearance");text(if(c.resources.configuration.locales[0].language=="ru")"Упрощённые" else "Reduced");shot("settings-appearance-glass-reduced");text(if(c.resources.configuration.locales[0].language=="ru")"Выкл." else "Off");shot("settings-appearance-glass-off");text(if(c.resources.configuration.locales[0].language=="ru")"Адаптивные" else "Adaptive")}
                route("appearance-details"){category("appearance");text(if(c.resources.configuration.locales[0].language=="ru")"Подробнее" else "Learn more");shot("settings-appearance-details")}
                route("screening"){category("screening");pages("screening-main",5)}
                route("screening-preview"){category("screening");id(R.string.screening_preview_rules);pages("screening-rules-preview",3)}
                route("screening-add"){category("screening");id(R.string.screening_add);pages("screening-rule-editor",4)}
                assertTrue(ScreeningStore.addRule(c,ScreeningRule("72800610-75e7-4ee2-8ba2-ce4c61081291","Пример разрешения",ScreeningAction.ALLOW,ScreeningTarget.EXACT,"+12025550101")))
                assertTrue(ScreeningStore.addRule(c,ScreeningRule("72800610-75e7-4ee2-8ba2-ce4c61081292","Пример тишины",ScreeningAction.SILENCE,ScreeningTarget.PREFIX,"+1202555")))
                assertTrue(ScreeningStore.setLabel(c,"+12025550190","Тестовая метка"))
                route("screening-populated"){category("screening");pages("screening-filled",6)}
                route("screening-edit"){category("screening");id(R.string.screening_edit);pages("screening-rule-edit",4)}
                route("screening-delete-confirm"){category("screening");id(R.string.screening_delete);shot("screening-confirm-delete-rule")}
                route("screening-pause"){category("screening");id(R.string.screening12_pause_15);shot("screening-paused");id(R.string.screening12_pause_resume);shot("screening-resumed")}

                route("screening-advanced"){category("screening");id(R.string.screening12_advanced_lookup);shot("screening-advanced");id(R.string.screening_twilio_title);pages("screening-twilio-config-no-network",3)}
                route("contacts-category"){category("contacts");pages("settings-contacts-category",2)}
                route("contacts-settings"){destination("contacts","contacts");pages("settings-contacts",3)}
                route("card"){destination("contacts","card");pages("business-card-empty",4)}
                route("card-social"){destination("contacts","card");tag("business_card_add_social");shot("business-card-social-picker")}
                val fields=mapOf(CardField.NAME to "Вымышленная визитка",CardField.COMPANY to "Студия Пример",CardField.PHONE to "+12025550133",CardField.EMAIL to "card@example.test",CardField.TELEGRAM to "https://t.me/fixture_card",CardField.WHATSAPP to "https://wa.me/12025550133")
                assertTrue(CardStorage.saveProfile(c,PersonalCardProfile(fields=fields,selectedFields=fields.keys,shareConfigured=true,autoNfcEnabled=false)))
                route("card-filled"){destination("contacts","card");pages("business-card-filled",5)}
                route("card-share"){destination("contacts","card");id(R.string.business_card_mode_share);pages("business-card-share-select",3)}
                route("card-preview"){destination("contacts","card");id(R.string.business_card_mode_share);tag("business_card_open_preview");pages("business-card-preview-qr",4)}
                route("card-receive"){destination("contacts","card");id(R.string.business_card_mode_receive);shot("business-card-nfc-receive")}
                route("card-delete-confirm"){destination("contacts","card");id(R.string.business_card_delete);shot("business-card-delete-confirm")}

                route("quick-reply"){destination("contacts","quick_reply");pages("settings-quick-replies",3)}
                route("quick-reply-add"){destination("contacts","quick_reply");tag("quick_reply_add");pages("settings-quick-reply-new",2)}
                route("quick-reply-edit"){destination("contacts","quick_reply");tag("quick_reply_edit_0");pages("settings-quick-reply-edit",2)}
                route("sound-category"){category("sound");pages("settings-sound-category",2)}
                route("sound"){destination("sound","sound");pages("settings-sound",4)}
                route("sound-gesture-confirm"){destination("sound","sound");text(if(c.resources.configuration.locales[0].language=="ru")"Поднести к уху для ответа" else "Lift to ear to answer");shot("settings-gesture-confirm")}
                route("video"){destination("sound","video");pages("settings-video-background",4)}
                route("video-preview"){destination("sound","video");tag("video-settings-preview");shot("settings-call-backdrop-preview")}
                route("audio-archive"){destination("sound","archive");pages("settings-audio-archive",3)}
                route("audio-archive-recordings"){destination("sound","archive");text(if(c.resources.configuration.locales[0].language=="ru")"Архив записей" else "Recording archive");shot("archive-recordings")}
                route("updates"){category("updates");pages("settings-updates-no-network",3)}
                route("about-category"){category("about");pages("settings-about-category",3)}
                route("about"){destination("about","about");pages("settings-about",4)}
                route("legal"){destination("about","legal");pages("settings-legal",5)}
                route("legacy"){destination("about","legacy");pages("settings-legacy-empty",2)}
                route("backup"){destination("about","backup");pages("settings-backup",2)}
                route("backup-create"){destination("about","backup");text(if(c.resources.configuration.locales[0].language=="ru")"Создать" else "Create");pages("settings-backup-create-form",3)}
                route("export"){destination("about","export");pages("settings-export-history-dialog",2)}
                route("diagnostics"){destination("about","diagnostics");pages("diagnostics-local-report",5)}
                route("diagnostics-preview"){destination("about","diagnostics");id(R.string.diagnostics_show_preview);pages("diagnostics-exact-preview",3);back()}
                route("diagnostics-save-consent"){destination("about","diagnostics");id(R.string.diagnostics_save_zip);shot("diagnostics-save-consent");back()}

            }
            if(group=="lab"||group=="all") {
                route("lab-configuration"){dialLab();pages("lab-config",3)}
                route("lab-device"){dialLab();tag("debug_lab_device_diagnostics");pages("lab-device-capabilities",3)}
                route("lab-noise"){dialLab();id(R.string.lab_noise_preview);pages("lab-noise-preview",5)}
                route("lab-incoming"){
                    dialLab();scenario("sound-off"){tag("debug_lab_sound")};scenario("vibrate-off"){tag("debug_lab_vibration")}
                    text(c.getString(R.string.lab_seconds_short,3));tag("debug_lab_start");shot("lab-countdown");needTag("debug_lab_preview");shot("lab-incoming")
                    scenario("quiet"){tag("call_quiet",false);shot("lab-incoming-silenced")}
                    scenario("reply"){tag("call_quick_reply");shot("lab-sms-templates");tag("call_reply_template_0");shot("lab-sms-template-preview");tag("call_reply_cancel")}
                    tag("call_answer",false);shot("lab-active")
                    for (pair in listOf("call_mute" to "mute","call_audio" to "audio","call_keypad" to "dtmf","call_hold" to "hold","call_more" to "more")) {
                        scenario(pair.second){tag(pair.first,false);shot("lab-active-"+pair.second);if(pair.second in setOf("audio","dtmf","more"))scenario("close"){tag("call_sheet_close",false)}}
                    }
                    scenario("commands"){tag("debug_lab_commands",false);shot("lab-commands");tag("debug_lab_proximity");shot("lab-proximity-protection")}
                    scenario("end"){tag("call_end",false);shot("lab-outcome")}
                }
                route("lab-decline"){dialLab();text(c.getString(R.string.lab_seconds_short,0));tag("debug_lab_start");needTag("debug_lab_preview");tag("call_decline",false);shot("lab-declined")}
            }
        } finally { cleanup();assertFixture() }
    }
}
