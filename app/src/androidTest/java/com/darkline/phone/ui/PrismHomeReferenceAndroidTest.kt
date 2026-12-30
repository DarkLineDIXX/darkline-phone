// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.app.role.RoleManager
import android.content.ContentProviderOperation
import android.content.ContentValues
import android.graphics.Rect
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.ContactsContract.RawContacts
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.telecom.TelecomManager
import android.view.PixelCopy
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.darkline.phone.R
import com.darkline.phone.BuildConfig
import com.darkline.phone.media.MediaPreferences
import com.darkline.phone.telecom.tr
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Baseline-compatible evidence: identical fixture on the old and new source.
 * Observational results report a defect rather than falsely passing layout;
 * the strict post-change contract is in PrismHomeFlowAndroidTest. */
@RunWith(AndroidJUnit4::class)
class PrismHomeReferenceAndroidTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val instrument get()=InstrumentationRegistry.getInstrumentation()
    private val c get()=instrument.targetContext
    private val automation get()=instrument.uiAutomation
    private fun count(uri:Uri,id:String):Int=c.contentResolver.query(uri,arrayOf(id),null,null,null)?.use{it.count}
        ?: error("Provider cursor unavailable")

    private fun fixture(name:String,number:String):Uri {
        val ops=arrayListOf(
            ContentProviderOperation.newInsert(RawContacts.CONTENT_URI).withValue(RawContacts.ACCOUNT_NAME,null).withValue(RawContacts.ACCOUNT_TYPE,null).build(),
            ContentProviderOperation.newInsert(Data.CONTENT_URI).withValueBackReference(Data.RAW_CONTACT_ID,0)
                .withValue(Data.MIMETYPE,StructuredName.CONTENT_ITEM_TYPE).withValue(StructuredName.DISPLAY_NAME,name).build(),
            ContentProviderOperation.newInsert(Data.CONTENT_URI).withValueBackReference(Data.RAW_CONTACT_ID,0)
                .withValue(Data.MIMETYPE,Phone.CONTENT_ITEM_TYPE).withValue(Phone.NUMBER,number).withValue(Phone.TYPE,Phone.TYPE_MOBILE).build(),
        )
        return c.contentResolver.applyBatch(ContactsContract.AUTHORITY,ops).first().uri ?: error("Fixture not inserted")
    }

    private fun <T> writeFixtures(block:()->T):T {
        // Android 10 CallLogProvider enforces the caller AppOps/UID.
        // Adopting shell identity can drop the default-dialer's own granted
        // WRITE_CALL_LOG app-op. Use the actual assigned dialer identity there.
        if(Build.VERSION.SDK_INT==29){
            assertEquals(PackageManager.PERMISSION_GRANTED,c.checkSelfPermission(Manifest.permission.WRITE_CONTACTS))
            assertEquals(PackageManager.PERMISSION_GRANTED,c.checkSelfPermission(Manifest.permission.WRITE_CALL_LOG))
            return block()
        }
        automation.adoptShellPermissionIdentity(Manifest.permission.WRITE_CONTACTS,Manifest.permission.WRITE_CALL_LOG)
        try{return block()}finally{automation.dropShellPermissionIdentity()}
    }
    private fun nativeTab(title:Int):AccessibilityNodeInfo? {
        val root=automation.rootInActiveWindow ?: return null
        val nodes=ArrayDeque<AccessibilityNodeInfo>();nodes.add(root)
        while(nodes.isNotEmpty()){
            val node=nodes.removeFirst()
            if(node.isVisibleToUser && node.contentDescription?.toString()==c.getString(title) &&
                node.className?.toString()=="android.widget.Button")return node
            for(i in 0 until node.childCount)node.getChild(i)?.let(nodes::add)
        }
        return null
    }
    private fun tapTab(title:Int){
        ui.waitUntil(10_000L){nativeTab(title)?.isClickable==true}
        assertTrue(nativeTab(title)!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }
    private fun waitTab(title:Int){ui.waitUntil(10_000L){nativeTab(title)?.isSelected==true}}

    private fun capture(scenario:ActivityScenario<MainActivity>,name:String) {
        ui.waitForIdle()
        instrument.waitForIdleSync()
        Thread.sleep(150L)
        val done=CountDownLatch(1);var status=PixelCopy.ERROR_UNKNOWN;lateinit var image:Bitmap
        scenario.onActivity{activity->
            val d=activity.window.decorView
            assertTrue(d.width>0&&d.height>0)
            image=Bitmap.createBitmap(d.width,d.height,Bitmap.Config.ARGB_8888)
            PixelCopy.request(activity.window,image,{status=it;done.countDown()},Handler(Looper.getMainLooper()))
        }
        assertTrue(done.await(10,TimeUnit.SECONDS));assertEquals(PixelCopy.SUCCESS,status)
        val dir=File(c.cacheDir,"prism-ux-evidence")
        assertTrue(dir.isDirectory || dir.mkdirs())
        File(dir,name).outputStream().use{assertTrue(image.compress(Bitmap.CompressFormat.PNG,100,it))}
        image.recycle()
    }


    private fun insertCall(number:String,kind:Int,time:Long):Uri {
        val v=ContentValues().apply{
            put(CallLog.Calls.NUMBER,number);put(CallLog.Calls.TYPE,kind);put(CallLog.Calls.DATE,time)
            put(CallLog.Calls.DURATION,if(kind==CallLog.Calls.MISSED_TYPE || kind==CallLog.Calls.BLOCKED_TYPE)0 else 13)
            put(CallLog.Calls.NEW,0);put(CallLog.Calls.IS_READ,1)
        }
        return c.contentResolver.insert(CallLog.Calls.CONTENT_URI,v)?:error("Call fixture not inserted")
    }
    private fun visibleNodes():List<AccessibilityNodeInfo>{
        val root=automation.rootInActiveWindow ?: return emptyList()
        val result=ArrayList<AccessibilityNodeInfo>();val queue=ArrayDeque<AccessibilityNodeInfo>();queue.add(root)
        while(queue.isNotEmpty()){
            val node=queue.removeFirst();if(node.isVisibleToUser)result.add(node)
            for(i in 0 until node.childCount)node.getChild(i)?.let(queue::add)
        }
        return result
    }
    private fun bounds(node:AccessibilityNodeInfo?):String {
        if(node==null)return "unavailable"
        val rect=Rect();node.getBoundsInScreen(rect);return rect.flattenToString()
    }
    private fun textNode(value:String):AccessibilityNodeInfo? {
        val hits=visibleNodes().filter{n->n.text?.toString()?.contains(value)==true || n.contentDescription?.toString()?.contains(value)==true}
        return hits.firstOrNull{it.isClickable}?:hits.firstOrNull()
    }
    @Test fun captureSameSyntheticHomeStates() {
        assertTrue("Only a disposable emulator may receive synthetic providers",Build.HARDWARE in setOf("ranchu","goldfish"))
        assertEquals(PackageManager.PERMISSION_GRANTED,c.checkSelfPermission(Manifest.permission.READ_CONTACTS))
        assertEquals(PackageManager.PERMISSION_GRANTED,c.checkSelfPermission(Manifest.permission.READ_CALL_LOG))
        assertTrue(c.getSystemService(RoleManager::class.java)!!.isRoleHeld(RoleManager.ROLE_DIALER))
        assertFalse(c.getSystemService(TelecomManager::class.java)!!.isInCall)
        assertEquals("No pre-existing personal contacts",0,count(ContactsContract.Contacts.CONTENT_URI,ContactsContract.Contacts._ID))
        assertEquals("No pre-existing call log",0,count(CallLog.Calls.CONTENT_URI,CallLog.Calls._ID))
        val prefs=c.getSharedPreferences(LegalAcknowledgement.PREFS,Context.MODE_PRIVATE)
        val had=prefs.contains(LegalAcknowledgement.KEY);val previous=LegalAcknowledgement.currentRevision(c)
        val media=MediaPreferences(c);val oldTheme=media.themeMode;val oldPalette=media.paletteMode;val oldGlass=media.glassMode
        val args=InstrumentationRegistry.getArguments()
        val scrollOnly=args.getString("prism_scroll_only")=="true"
        val expectedSheet=args.getString("prism_expected_sheet_material")?.takeIf{it in setOf("optical","opaque")}
        val theme=args.getString("prism_reference_theme")?.takeIf{it in setOf("light","dark","amoled")} ?: "dark"
        val palette=args.getString("prism_reference_palette")?.takeIf{it in setOf("system","prism")} ?: "prism"
        val glass=args.getString("prism_reference_glass")?.takeIf{it in setOf("auto","reduced","off")} ?: "auto"
        val raws=mutableListOf<Uri>();val calls=mutableListOf<Uri>()
        val notes=mutableListOf<String>();val last="Prism Fixture 24";val first="Prism Fixture 01"
        fun observe(label:String,fn:()->Unit):Boolean{
            return runCatching{fn();notes+="state.$label=reached";true}.getOrElse{
                notes+="state.$label=defect_or_unavailable:${it.javaClass.simpleName}";false
            }
        }
        fun visible(matcher:SemanticsMatcher,unmerged:Boolean=false):Boolean=runCatching{
            ui.onNode(matcher,useUnmergedTree=unmerged).assertIsDisplayed();true
        }.getOrDefault(false)
        fun awaitStable(predicate:()->Boolean){
            var consecutive=0
            ui.waitUntil(10_000L){
                if(predicate())consecutive++ else consecutive=0
                if(consecutive<3)Thread.sleep(100L)
                consecutive>=3
            }
        }
        fun metrics(tag:String):String=runCatching{
            ui.onNodeWithTag(tag,useUnmergedTree=true).fetchSemanticsNode().config[PrismBrowseMetricsKey]
        }.getOrDefault("unavailable")
        fun sheetMaterial():String {
            val backing=visible(hasTestTag("prism_dialpad_optical_backing"),true)
            return when{
                backing && visible(hasTestTag("prism_dialpad_optical_face"),true)->"optical"
                !backing && visible(hasTestTag("prism_dialpad_opaque_face"),true)->"opaque"
                else->"unavailable"
            }
        }
        fun sheetReady():Boolean=visible(hasTestTag("prism_dialpad_sheet"),true) &&
            (expectedSheet==null || sheetMaterial()==expectedSheet)
        fun scrollTo(value:String){
            ui.waitUntil(10_000L){runCatching{
                ui.onAllNodes(hasScrollToIndexAction()).onFirst().performScrollToNode(hasText(value,substring=true));true
            }.getOrDefault(false)}
        }
        try{
            assertTrue(LegalAcknowledgement.acknowledge(c))
            media.themeMode=theme;media.paletteMode=palette;media.glassMode=glass
            assertEquals(theme,media.themeMode);assertEquals(palette,media.paletteMode);assertEquals(glass,media.glassMode)
            writeFixtures{
                val fixedTime=1798549200000L
                for(i in 1..24){
                    val suffix=i.toString().padStart(2,'0');val number="+120255501"+suffix
                    raws+=fixture("Prism Fixture "+suffix,number)
                    calls+=insertCall(number,if(i%3==0)CallLog.Calls.MISSED_TYPE else if(i%2==0)CallLog.Calls.INCOMING_TYPE else CallLog.Calls.OUTGOING_TYPE,
                        fixedTime+i*60_000L)
                }
                calls+=insertCall("+12025550124",CallLog.Calls.INCOMING_TYPE,fixedTime+24*60_000L+10_000L)
                calls+=insertCall("+12025550181",CallLog.Calls.BLOCKED_TYPE,fixedTime+25*60_000L)
                calls+=insertCall("+12025550182",CallLog.Calls.BLOCKED_TYPE,fixedTime+26*60_000L)
            }
            ui.waitUntil(10_000L){count(ContactsContract.Contacts.CONTENT_URI,ContactsContract.Contacts._ID)==24}
            assertEquals(27,count(CallLog.Calls.CONTENT_URI,CallLog.Calls._ID))
            ActivityScenario.launch(MainActivity::class.java).use{scenario->
                ui.waitForIdle()
                scenario.onActivity{a->
                    val cfg=a.resources.configuration;val d=a.window.decorView;val density=a.resources.displayMetrics.density
                    val insets=ViewCompat.getRootWindowInsets(d)?.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.systemBars())
                        ?: error("Window bars not measurable")
                    fun dp(px:Int)=(px/density+.5f).toInt()
                    notes+="version=${BuildConfig.VERSION_NAME}(${BuildConfig.VERSION_CODE});viewport_dp=${cfg.screenWidthDp}x${cfg.screenHeightDp};fontScale=${cfg.fontScale};locale=${cfg.locales[0]};theme=${media.themeMode};palette=${media.paletteMode};glass=${media.glassMode}"
                    notes+="window_px=${d.width}x${d.height};window_dp=${dp(d.width)}x${dp(d.height)};density=$density;system_bars_dp=${dp(insets.left)},${dp(insets.top)},${dp(insets.right)},${dp(insets.bottom)}"
                }
                waitTab(R.string.ui_recent)
                val expand=hasTestTag("prism_history_expand") and hasContentDescription(c.getString(R.string.ui12_history_expand,2))
                val collapse=hasTestTag("prism_history_expand") and hasContentDescription(c.getString(R.string.ui12_history_collapse,2))
                val group=hasTestTag("prism_history_group") and hasText(last,substring=true)
                observe("journal_loaded"){awaitStable{visible(group) && visible(expand,true)}}
                capture(scenario,"reference-U01-history.png")
                notes+="dock_bounds="+listOf(R.string.ui_recent,R.string.ui_contacts,R.string.ui11_answer_tab,R.string.ui_keypad).joinToString(";"){bounds(nativeTab(it))}
                if(!scrollOnly){
                    observe("history_expand"){
                        awaitStable{visible(group) && visible(expand,true)}
                        ui.onNode(expand,useUnmergedTree=true).performTouchInput{click()}
                        awaitStable{visible(collapse,true)}
                    }
                    capture(scenario,"reference-U01-expanded.png")
                    observe("history_collapse"){
                        awaitStable{visible(collapse,true)}
                        ui.onNode(collapse,useUnmergedTree=true).performTouchInput{click()}
                        awaitStable{visible(expand,true)}
                    }
                }
                observe("history_last"){
                    // LazyColumn's viewport extends beneath the floating dock.
                    // performScrollToNode alone can end with the target clipped
                    // under it. Finish with real list-scroll gestures and
                    // measure the entire unclipped row against the dock.
                    scrollTo(first)
                    val row=hasTestTag("prism_history_group") and
                        (hasText(first,substring=true) or hasText("0101",substring=true))
                    val list=ui.onNodeWithTag("prism_history_list")
                    fun rowProof():Boolean{
                        val result=runCatching{
                            val node=ui.onNode(row)
                            val actual=node.getUnclippedBoundsInRoot()
                            val clipped=node.fetchSemanticsNode().boundsInRoot
                            val dock=ui.onNodeWithTag("prism_navigation_dock").getUnclippedBoundsInRoot()
                            val density=c.resources.displayMetrics.density
                            val h=(actual.bottom-actual.top).value
                            val full=h>=47.5f && kotlin.math.abs(clipped.height/density-h)<=1f &&
                                actual.bottom<=dock.top
                            notes.removeAll{it.startsWith("history_last_row_bounds_root=")}
                            notes+="history_last_row_bounds_root=${actual.left.value},${actual.top.value},${actual.right.value},${actual.bottom.value};dock_top=${dock.top.value};fully_above_dock=$full"
                            full
                        }.getOrDefault(false)
                        return result
                    }
                    for(attempt in 0..5){
                        ui.waitForIdle()
                        if(rowProof())break
                        list.performTouchInput{swipeUp(startY=center.y,endY=4f,durationMillis=260L)}
                    }
                    assertTrue("Complete final journal row above measured floating navigation",rowProof())
                }
                notes+="history_last_bounds_screen="+bounds(textNode(first)?:textNode("0101"))
                capture(scenario,"reference-U02-history-last.png")
                observe("history_pad_return"){
                    val row=hasTestTag("prism_history_group") and
                        (hasText(first,substring=true) or hasText("0101",substring=true))
                    awaitStable{visible(row)}
                    val before=ui.onNode(row).fetchSemanticsNode().boundsInRoot
                    val mBefore=metrics("prism_history_list")
                    notes+="history_last_before_pad_root=$before"
                    notes+="journal_metrics_before=$mBefore"
                    tapTab(R.string.ui_keypad)
                    ui.waitForIdle()
                    awaitStable{sheetReady()}
                    val mDuring=metrics("prism_dialpad_sheet")
                    notes+="journal_metrics_during=$mDuring"
                    notes+="journal_sheet_material="+sheetMaterial()
                    val density=c.resources.displayMetrics.density
                    val keyBounds="123456789*0#".map{digit->
                        ui.onNodeWithTag("dialpad_digit_$digit",useUnmergedTree=true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                    }
                    val minWidth=keyBounds.minOf{it.width/density}
                    val minHeight=keyBounds.minOf{it.height/density}
                    notes+="actual_key_count=${keyBounds.size};min_width_dp=$minWidth;min_height_dp=$minHeight"
                    assertTrue("All actual full/partial keypad targets >=48dp",keyBounds.size==12 && minWidth>=47.5f && minHeight>=47.5f)
                    capture(scenario,"reference-U02-history-pad.png")
                    assertTrue(automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
                    waitTab(R.string.ui_recent)
                    awaitStable{visible(row)}
                    val returned=ui.onNode(row).fetchSemanticsNode().boundsInRoot
                    val mAfter=metrics("prism_history_list")
                    notes+="history_last_return_root=$returned"
                    notes+="journal_metrics_after=$mAfter"
                    assertTrue("Actual numeric journal viewport proof",mBefore.matches(Regex("[0-9]+(,[0-9]+){4}")))
                    assertEquals("Covered Journal first index, offset, count, width, height unchanged",mBefore,mDuring)
                    assertEquals("Returned Journal first index, offset, count, width, height unchanged",mBefore,mAfter)
                    assertEquals("Original final journal row position survives dialpad",before,returned)
                }
                capture(scenario,"reference-U02-history-after-pad.png")
                if(!scrollOnly){
                    observe("blocked_list"){
                        scrollTo(c.tr("Blocked","Блокировки"))
                        ui.onNodeWithTag("prism_history_blocked").performClick()
                        awaitStable{visible(hasTestTag("prism_history_group") and hasText("0182",substring=true))}
                    }
                    capture(scenario,"reference-U01-blocked.png")

                }
                tapTab(R.string.ui_contacts);waitTab(R.string.ui_contacts)
                val lastRow=hasText(last,substring=false) and hasClickAction()
                var beforeRowBounds:androidx.compose.ui.geometry.Rect?=null
                var contactsMetricsBefore="unavailable"
                observe("contacts_last"){
                    scrollTo(last)
                    awaitStable{visible(lastRow)}
                    beforeRowBounds=ui.onNode(lastRow).fetchSemanticsNode().boundsInRoot
                    notes+="contacts_last_before_root=$beforeRowBounds"
                    contactsMetricsBefore=metrics("prism_contacts_list")
                    notes+="contacts_metrics_before=$contactsMetricsBefore"
                }
                notes+="contacts_last_before_screen="+bounds(textNode(last))
                capture(scenario,"reference-U02-contacts-before-pad.png")
                tapTab(R.string.ui_keypad);ui.waitForIdle()
                awaitStable{sheetReady()}
                val contactsMetricsDuring=metrics("prism_dialpad_sheet")
                notes+="contacts_metrics_during=$contactsMetricsDuring"
                notes+="contacts_sheet_material="+sheetMaterial()
                capture(scenario,"reference-U02-contacts-pad.png")
                assertTrue(automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
                observe("contacts_return"){
                    waitTab(R.string.ui_contacts)
                    awaitStable{visible(lastRow)}
                    val returned=ui.onNode(lastRow).fetchSemanticsNode().boundsInRoot
                    notes+="contacts_last_return_root=$returned"
                    val contactsMetricsAfter=metrics("prism_contacts_list")
                    notes+="contacts_metrics_after=$contactsMetricsAfter"
                    assertTrue("Actual numeric contact viewport proof",contactsMetricsBefore.matches(Regex("[0-9]+(,[0-9]+){4}")))
                    assertEquals("Covered Contacts first index, offset, count, width, height unchanged",contactsMetricsBefore,contactsMetricsDuring)
                    assertEquals("Returned Contacts first index, offset, count, width, height unchanged",contactsMetricsBefore,contactsMetricsAfter)
                    assertEquals("Original contact scroll position survives dialpad",beforeRowBounds,returned)
                }
                notes+="contacts_last_after_screen="+bounds(textNode(last))
                capture(scenario,"reference-U02-contacts-return.png")
                if(!scrollOnly){
                    // If the before-build loses its tab, log that separately and
                    // re-enter the exact intended source state for the search frame.
                    if(nativeTab(R.string.ui_contacts)?.isSelected!=true){tapTab(R.string.ui_contacts);waitTab(R.string.ui_contacts)}
                    observe("search"){
                        ui.onNode(hasText(c.tr("Search contacts","Поиск контактов")) and hasClickAction()).performClick()
                        val field=ui.onNode(hasSetTextAction())
                        field.performTextReplacement(last)
                        field.performImeAction()
                        ui.waitUntil(6_000L){
                            var visible=true
                            scenario.onActivity{a->visible=ViewCompat.getRootWindowInsets(a.window.decorView)
                                ?.isVisible(WindowInsetsCompat.Type.ime())!=false}
                            !visible
                        }
                        notes+="search_ime_visible=false"
                        val list=ui.onNodeWithTag("prism_search_results")
                        val contact=hasTestTag("prism_search_contact_result") and hasText(last,substring=false)
                        val contactsCount=hasTestTag("prism_search_contact_count") and hasText("1")
                        val callsCount=hasTestTag("prism_search_call_count") and hasText("2")
                        awaitStable{visible(contact) && visible(contactsCount)}
                        ui.onNodeWithTag("prism_search_facet_0").assertIsSelected()
                        list.performScrollToNode(callsCount)
                        awaitStable{visible(callsCount)}
                        for(uri in listOf(calls[23],calls[24])){
                            val event=hasTestTag("prism_search_event_"+requireNotNull(uri.lastPathSegment)) and hasText(last,substring=false)
                            list.performScrollToNode(event);awaitStable{visible(event)}
                        }
                        list.performScrollToIndex(0)
                        awaitStable{visible(contact) && visible(contactsCount)}
                        ui.onNodeWithTag("prism_search_facet_0").assertIsSelected()
                        ui.onNode(hasSetTextAction() and hasText(last,substring=false)).assertExists()
                        notes+="search_exact_counts=1,2;exact_events=2;facet=all"
                    }
                    capture(scenario,"reference-U04-search.png")
                    observe("search_calls_facet"){
                        ui.onNodeWithTag("prism_search_facet_2").performClick()
                        ui.onNodeWithTag("prism_search_facet_2").assertIsSelected()
                        val list=ui.onNodeWithTag("prism_search_results")
                        val callsCount=hasTestTag("prism_search_call_count") and hasText("2")
                        awaitStable{visible(callsCount) && ui.onAllNodes(hasTestTag("prism_search_contact_count")).fetchSemanticsNodes().isEmpty()}
                        for(uri in listOf(calls[23],calls[24])){
                            val event=hasTestTag("prism_search_event_"+requireNotNull(uri.lastPathSegment)) and hasText(last,substring=false)
                            list.performScrollToNode(event);awaitStable{visible(event)}
                        }
                        list.performScrollToIndex(0)
                        awaitStable{visible(callsCount)}
                        notes+="search_calls_exact_count=2;exact_events=2;facet=calls"
                    }
                    capture(scenario,"reference-U04-calls-facet.png")
                }
            }
            assertFalse(c.getSystemService(TelecomManager::class.java)!!.isInCall)
            assertEquals("No real call caused by UI fixture",27,count(CallLog.Calls.CONTENT_URI,CallLog.Calls._ID))
        }finally{
            try{
                val evidence=File(c.cacheDir,"prism-ux-evidence")
                if(evidence.isDirectory||evidence.mkdirs())File(evidence,"reference-U01-U02-U04-observations.txt").writeText(notes.joinToString("\n"))
            }finally{
                try{
                    writeFixtures{
                        val failures=mutableListOf<Throwable>()
                        calls.forEach{uri->
                            runCatching{
                                val collection=CallLog.Calls.CONTENT_URI
                                val id=requireNotNull(uri.lastPathSegment).toLong()
                                require(id>=0 && uri.scheme==collection.scheme && uri.authority==collection.authority &&
                                    uri.pathSegments==collection.pathSegments+id.toString())
                                // The Android call-log provider accepts only its collection
                                // for deletion. Restrict every operation to an inserted ID.
                                assertEquals(1,c.contentResolver.delete(collection,"${CallLog.Calls._ID}=?",arrayOf(id.toString())))
                            }.exceptionOrNull()?.let(failures::add)
                        }
                        raws.forEach{runCatching{c.contentResolver.delete(it,null,null)}.exceptionOrNull()?.let(failures::add)}
                        if(failures.isNotEmpty())throw AssertionError("Synthetic fixture cleanup failed").apply{failures.forEach(::addSuppressed)}
                    }
                }finally{
                    try{media.themeMode=oldTheme;media.paletteMode=oldPalette;media.glassMode=oldGlass}
                    finally{
                        val edit=prefs.edit();if(had)edit.putInt(LegalAcknowledgement.KEY,previous)else edit.remove(LegalAcknowledgement.KEY)
                        assertTrue(edit.commit())
                    }
                }
            }
        }
    }
}
