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
class VisualArchiveDialogCompletionAndroidTest {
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
        waitUi();assertFixture()
        var secure:Activity?=null
        val roots=mutableListOf<Pair<android.view.View,Int>>()
        // This only runs after installing a fresh disposable emulator APK and synthetic
        // provider fixture. Temporarily clear SECURE on the app's own in-process test
        // dialog/popup roots, not any credential or other app windows; restore immediately.
        instr.runOnMainSync {
            val a=ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).firstOrNull{
                it.packageName==c.packageName && it.javaClass.simpleName in setOf("MainActivity","DiagnosticsActivity")
            }
            if(a!=null && a.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE!=0){
                secure=a;a.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
            for(view in android.view.inspector.WindowInspector.getGlobalWindowViews()){
                if(view.context.packageName!=c.packageName)continue
                val lp=view.layoutParams as? WindowManager.LayoutParams?:continue
                if(lp.flags and WindowManager.LayoutParams.FLAG_SECURE==0)continue
                val previous=lp.flags
                runCatching{
                    lp.flags=previous and WindowManager.LayoutParams.FLAG_SECURE.inv()
                    view.context.getSystemService(WindowManager::class.java)!!.updateViewLayout(view,lp)
                    roots+=view to previous
                }.onFailure{lp.flags=previous}
            }
        }
        if(secure!=null||roots.isNotEmpty())Thread.sleep(850)
        try{
            val bmp=auto.takeScreenshot()
            if(bmp==null){note(path,"unavailable","Android denied screenshot");return}
            val image=bmp.copy(Bitmap.Config.ARGB_8888,false);if(image!==bmp)bmp.recycle()
            try{
                val values=mutableSetOf<Int>()
                for(y in image.height/7 until image.height*6/7 step maxOf(1,image.height/40))
                    for(x in image.width/12 until image.width*11/12 step maxOf(1,image.width/36))values+=image.getPixel(x,y)
                if(values.size<8){note(path,"unavailable","Protected/blank frame");return}
                val f="%03d-%s.png".format(java.util.Locale.ROOT,++seq,path.replace(Regex("[^A-Za-z0-9_-]"),"-"))
                File(out,f).outputStream().use{assertTrue(image.compress(Bitmap.CompressFormat.PNG,100,it))}
                note(path,if(secure!=null||roots.isNotEmpty())"fixture-secure-render" else "captured",f+" | "+image.width+"x"+image.height+" | "+visibleLabels())
            }finally{image.recycle()}
        }finally{
            instr.runOnMainSync {
                roots.asReversed().forEach{(view,flags)->runCatching{
                    val lp=view.layoutParams as WindowManager.LayoutParams
                    lp.flags=flags
                    view.context.getSystemService(WindowManager::class.java)!!.updateViewLayout(view,lp)
                }}
                secure?.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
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

    @Test fun captureDialogCompletion() {
        fixture()
        note("configuration","metadata","version="+BuildConfig.VERSION_NAME+"("+BuildConfig.VERSION_CODE+") theme="+theme+" group=dialogs locale="+c.resources.configuration.locales[0]+" font="+c.resources.configuration.fontScale+" dp="+c.resources.configuration.screenWidthDp+"x"+c.resources.configuration.screenHeightDp)
        try {
            route("privacy-name-switch"){category("privacy");tag("settings_lock_name");shot("settings-privacy-name-switch-confirm")}
            route("privacy-screenshot-switch"){category("privacy");tag("settings_call_screenshots");shot("settings-privacy-screenshot-switch-confirm")}
            route("speed-slot"){destination("calls","speed");text(c.getString(R.string.ui_speed_slot,"2"));shot("settings-speed-dial-slot-editor")}
            route("compact-mode"){category("calls");id(R.string.sc_incoming_mode_compact);shot("settings-calls-compact-selected")}
            route("quick-reply-list"){destination("contacts","quick_reply");pages("settings-quick-reply-list",2)}
            route("quick-reply-add"){destination("contacts","quick_reply");tag("quick_reply_add");shot("settings-quick-reply-add-dialog")}
            route("quick-reply-edit"){destination("contacts","quick_reply");tag("quick_reply_edit_0");shot("settings-quick-reply-edit-dialog")}
            val fields=mapOf(CardField.NAME to "Вымышленная визитка",CardField.COMPANY to "Студия Пример",CardField.PHONE to "+12025550133",CardField.EMAIL to "card@example.test",CardField.TELEGRAM to "https://t.me/fixture_card")
            assertTrue(CardStorage.saveProfile(c,PersonalCardProfile(fields=fields,selectedFields=fields.keys,shareConfigured=true,autoNfcEnabled=false)))
            route("card-add-social"){destination("contacts","card");tag("business_card_add_social");shot("business-card-add-social-dialog")}
            route("card-confirm-delete"){destination("contacts","card");id(R.string.business_card_delete);shot("business-card-delete-dialog")}
            route("card-qr"){destination("contacts","card");id(R.string.business_card_mode_share);tag("business_card_open_preview");pages("business-card-qr-preview",3)}
            route("diagnostics-consent"){destination("about","diagnostics");id(R.string.diagnostics_save_zip);shot("diagnostics-save-zip-consent-dialog");back()}
            route("backup-form"){destination("about","backup");text("Создать");pages("settings-backup-create",3)}
            val archive=RecordingArchive(c)
            val bytes=ByteBuffer.allocate(48_044).order(ByteOrder.LITTLE_ENDIAN)
            bytes.put("RIFF".toByteArray()).putInt(48_036).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(8000).putInt(16000).putShort(2).putShort(16).put("data".toByteArray()).putInt(48_000).put(ByteArray(48_000))
            val tmp=archive.newTemporaryFile("wav");tmp.writeBytes(bytes.array())
            val record=archive.commitTemporary(tmp,"Тестовая запись — тишина",durationMs=3000,source="import")
            route("archive-menu"){tab(R.string.ui11_answer_tab);text("⋯");shot("archive-recording-menu-dialog");text("Удалить");shot("archive-delete-confirm-dialog");back()}
            route("archive-export"){tab(R.string.ui11_answer_tab);text("⋯");text("Экспорт");shot("archive-export-consent-dialog")}
            archive.delete(record.id)
            for(mode in listOf("light","amoled")){
                MediaPreferences(c).themeMode=mode
                route("appearance-"+mode){category("appearance");pages("settings-appearance-"+mode,2)}
                route("settings-"+mode){settings();pages("settings-catalog-"+mode,2)}
            }
            MediaPreferences(c).themeMode=theme
        }finally{cleanup();assertFixture()}
    }
}
