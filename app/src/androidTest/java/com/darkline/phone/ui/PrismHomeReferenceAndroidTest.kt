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
            metrics("prism_dialpad_sheet").matches(Regex("[0-9]+(,[0-9]+){4}")) &&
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

    /** Actual middle-of-list return with a live user-selected filter, unlike
     * the independent last-row fixture. Only synthetic provider rows, no calls. */
    @Test fun middleActiveFilterRetainsExactViewport() {
        assertTrue(Build.HARDWARE in setOf("ranchu","goldfish"))
        assertEquals(PackageManager.PERMISSION_GRANTED,c.checkSelfPermission(Manifest.permission.READ_CONTACTS))
        assertEquals(PackageManager.PERMISSION_GRANTED,c.checkSelfPermission(Manifest.permission.READ_CALL_LOG))
        assertTrue(c.getSystemService(RoleManager::class.java)!!.isRoleHeld(RoleManager.ROLE_DIALER))
        assertFalse(c.getSystemService(TelecomManager::class.java)!!.isInCall)
        assertEquals(0,count(ContactsContract.Contacts.CONTENT_URI,ContactsContract.Contacts._ID))
        assertEquals(0,count(CallLog.Calls.CONTENT_URI,CallLog.Calls._ID))
        val legal=c.getSharedPreferences(LegalAcknowledgement.PREFS,Context.MODE_PRIVATE)
        val hadLegal=legal.contains(LegalAcknowledgement.KEY);val oldLegal=LegalAcknowledgement.currentRevision(c)
        val displayPrefs=c.getSharedPreferences("darkline_contact_display",Context.MODE_PRIVATE)
        val hadFavorite=displayPrefs.contains("favorites_only");val oldFavorite=displayPrefs.getBoolean("favorites_only",false)
        val media=MediaPreferences(c);val oldTheme=media.themeMode;val oldPalette=media.paletteMode;val oldGlass=media.glassMode
        val raws=mutableListOf<Uri>();val calls=mutableListOf<Uri>()
        val note=org.json.JSONObject().put("synthetic_only",true).put("real_calls",false)
        val states=org.json.JSONArray();note.put("states",states)
        val out=File(c.cacheDir,"prism-ux-evidence").apply{mkdirs()}
        val names=(1..56).map{"Prism Middle "+it.toString().padStart(2,'0')}
        val args=InstrumentationRegistry.getArguments()
        val selectedTheme=args.getString("prism_reference_theme")?.takeIf{it in setOf("dark","light","amoled")} ?: "dark"
        val failure=mutableListOf<Throwable>()
        fun sameMetrics(tag:String)=ui.onNodeWithTag(tag,useUnmergedTree=true).fetchSemanticsNode().config[PrismBrowseMetricsKey]
        fun display(matcher:SemanticsMatcher)=runCatching{ui.onNode(matcher).assertIsDisplayed();true}.getOrDefault(false)
        fun stable(predicate:()->Boolean){
            var count=0
            ui.waitUntil(10_000L){if(predicate())count++ else count=0;if(count<3)Thread.sleep(100L);count>=3}
        }
        fun sheetVisible()=runCatching{ui.onNodeWithTag("prism_dialpad_sheet",useUnmergedTree=true).assertIsDisplayed();true}.getOrDefault(false)
        fun filteredMiddle(
            scenario:ActivityScenario<MainActivity>,label:String,tab:Int,listTag:String,rowMatcher:(String)->SemanticsMatcher,
            allowedNames:Set<String>,filterDescription:String
        ){
            val j=org.json.JSONObject().put("surface",label).put("active_filter",filterDescription)
            states.put(j)
            val list=ui.onNodeWithTag(listTag)
            var stage="middle_scroll"
            try{
                list.performScrollToIndex(12);ui.waitForIdle()
                // Use a slow real swipe so a nonzero in-item offset is also
                // covered, rather than testing only item-aligned positions.
                list.performTouchInput{swipeUp(startY=center.y,endY=(center.y-57f).coerceAtLeast(4f),durationMillis=650L)}
                ui.waitForIdle();instrument.waitForIdleSync()
                var before=sameMetrics(listTag)
                if(before.split(",")[1].toInt()==0){
                    list.performTouchInput{swipeUp(startY=center.y,endY=(center.y-31f).coerceAtLeast(4f),durationMillis=650L)}
                    ui.waitForIdle();instrument.waitForIdleSync();before=sameMetrics(listTag)
                }
                val parts=before.split(",").map{it.toInt()}
                j.put("before",before)
                assertTrue("True middle position, not boundary",parts.size==5 && parts[0]>=5 && parts[0]<parts[2]-6)
                assertTrue("True nonzero in-row offset",parts[1]>0)
                assertTrue("42 selected rows plus headers, rather than all 56",parts[2] in 42..55)
                val dock=ui.onNodeWithTag("prism_navigation_dock").fetchSemanticsNode().boundsInRoot
                val viewport=list.fetchSemanticsNode().boundsInRoot
                val density=c.resources.displayMetrics.density
                val row=allowedNames.firstOrNull{n->runCatching{
                    val candidate=ui.onNode(rowMatcher(n))
                    val b=candidate.fetchSemanticsNode().boundsInRoot
                    val u=candidate.getUnclippedBoundsInRoot()
                    b.top>=viewport.top && b.bottom<=dock.top && b.height/density>=47.5f &&
                        kotlin.math.abs(b.height/density-(u.bottom-u.top).value)<=1f
                }.getOrDefault(false)}?:error("No complete representative filtered row")
                val matcher=rowMatcher(row)
                val rowBefore=ui.onNode(matcher).fetchSemanticsNode().boundsInRoot
                j.put("fixture_row",row).put("row_before",rowBefore.toString())
                capture(scenario,"middle-$label-before.png")
                stage="open"
                tapTab(R.string.ui_keypad);stable{sheetVisible() &&
                    runCatching{sameMetrics("prism_dialpad_sheet").matches(Regex("[0-9]+(,[0-9]+){4}"))}.getOrDefault(false)}
                val during=sameMetrics("prism_dialpad_sheet")
                j.put("during",during)
                val keys="123456789*0#".map{ui.onNodeWithTag("dialpad_digit_$it",useUnmergedTree=true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot}
                assertEquals(12,keys.size)
                assertTrue(keys.all{it.width/density>=47.5f && it.height/density>=47.5f})
                capture(scenario,"middle-$label-during.png")
                stage="close"
                assertTrue(automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
                waitTab(tab)
                stable{!sheetVisible()}
                ui.waitForIdle();instrument.waitForIdleSync()
                j.put("after_first",sameMetrics(listTag))
                // Do not use scrollToItem to fix a failure. Wait only for the
                // existing user-visible return then inspect the same row.
                runCatching{stable{sameMetrics(listTag)==before && display(matcher)}}
                val after=sameMetrics(listTag)
                val rowAfter=runCatching{ui.onNode(matcher).fetchSemanticsNode().boundsInRoot}.getOrNull()
                j.put("after",after).put("row_after",rowAfter?.toString()?:"not_visible")
                capture(scenario,"middle-$label-after.png")
                assertEquals("Covered filtered list exact index offset count width height",before,during)
                assertEquals("Returned filtered list exact index offset count width height",before,after)
                assertEquals("Returned same actual filtered row bounds",rowBefore,rowAfter)
                j.put("passed",true)
            }catch(t:Throwable){
                j.put("passed",false).put("failed_stage",stage).put("exception",t.javaClass.name)
                if(nativeTab(tab)?.isSelected==true && !sheetVisible())runCatching{capture(scenario,"middle-$label-failure.png")}
                failure.add(t)
                if(sheetVisible())throw t
            }
        }
        try{
            assertTrue(LegalAcknowledgement.acknowledge(c))
            assertTrue(displayPrefs.edit().putBoolean("favorites_only",false).commit())
            assertTrue(media.prefs.edit().putString("theme_mode",selectedTheme).putString("palette_mode","prism").putString("glass_mode","auto").commit())
            writeFixtures{
                val fixedTime=1798549200000L
                for(i in 1..56){
                    val number="+120255501"+i.toString().padStart(2,'0')
                    val raw=fixture(names[i-1],number);raws+=raw
                    if(i%4!=0)assertEquals(1,c.contentResolver.update(raw,ContentValues().apply{put(RawContacts.STARRED,1)},null,null))
                    calls+=insertCall(number,if(i%4!=0)CallLog.Calls.MISSED_TYPE else CallLog.Calls.INCOMING_TYPE,
                        fixedTime+i*60_000L)
                }
            }
            ui.waitUntil(10_000L){count(ContactsContract.Contacts.CONTENT_URI,ContactsContract.Contacts._ID)==56}
            assertEquals(56,count(CallLog.Calls.CONTENT_URI,CallLog.Calls._ID))
            val selected=names.filterIndexed{i,_->(i+1)%4!=0}.toSet()
            ActivityScenario.launch(MainActivity::class.java).use{scenario->
                waitTab(R.string.ui_recent)
                stable{display(hasTestTag("prism_history_missed"))}
                ui.onNodeWithTag("prism_history_missed").performClick()
                stable{display(hasTestTag("prism_history_filter") and hasText(c.getString(R.string.ui_kind_missed),substring=true)) ||
                    runCatching{ui.onNodeWithTag("prism_history_missed").assertIsSelected();true}.getOrDefault(false)}
                filteredMiddle(scenario,"journal",R.string.ui_recent,"prism_history_list",{n->hasTestTag("prism_history_group") and hasText(n,substring=true)},selected,"missed")
                tapTab(R.string.ui_contacts);waitTab(R.string.ui_contacts)
                stable{display(hasText(c.getString(R.string.ui11_contact_count,56),substring=false))}
                ui.onNode(hasContentDescription(c.getString(R.string.ui_settings)) and hasClickAction()).performClick()
                ui.waitUntil(10_000L){runCatching{ui.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("settings_category_contacts"));true}.getOrDefault(false)}
                stable{display(hasTestTag("settings_category_contacts"))}
                ui.onNodeWithTag("settings_category_contacts").performClick()
                stable{display(hasTestTag("settings_destination_contacts"))}
                ui.onNodeWithTag("settings_destination_contacts").performClick()
                val favoriteToggle=ui.onNode(hasContentDescription(c.getString(R.string.ui11_favorites_only)) and hasClickAction())
                ui.waitUntil(10_000L){runCatching{ui.onAllNodes(hasScrollToIndexAction()).onFirst()
                    .performScrollToNode(hasContentDescription(c.getString(R.string.ui11_favorites_only)) and hasClickAction());favoriteToggle.assertIsDisplayed();true}.getOrDefault(false)}
                favoriteToggle.assertIsOff().performClick().assertIsOn()
                assertTrue(automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
                for(attempt in 0..2){
                    ui.waitForIdle();instrument.waitForIdleSync()
                    if(nativeTab(R.string.ui_contacts)?.isSelected==true)break
                    assertTrue("Return only from our Settings route",display(hasTestTag("settings_header")))
                    assertTrue(automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
                }
                waitTab(R.string.ui_contacts)
                stable{display(hasText(c.getString(R.string.ui11_contact_count,42),substring=false))}
                // The account selector is another active, visible criterion;
                // all rows originate from the local synthetic provider.
                ui.onNode(hasText(c.tr("All accounts","Все аккаунты"),substring=false) and hasClickAction()).performClick()
                stable{display(hasText(c.tr("On device","На устройстве"),substring=false) and hasClickAction())}
                ui.onNode(hasText(c.tr("On device","На устройстве"),substring=false) and hasClickAction()).performClick()
                stable{display(hasText(c.tr("On device","На устройстве"),substring=false)) &&
                    display(hasText(c.getString(R.string.ui11_contact_count,42),substring=false))}
                filteredMiddle(scenario,"contacts",R.string.ui_contacts,"prism_contacts_list",{n-> hasText(n,substring=false) and hasClickAction()},selected,"favorites+local_account")
                // The UI setting is independently still active, not a reset to all.
                assertTrue(displayPrefs.getBoolean("favorites_only",false))
                assertFalse(c.getSystemService(TelecomManager::class.java)!!.isInCall)
                assertEquals(56,count(CallLog.Calls.CONTENT_URI,CallLog.Calls._ID))
                if(failure.isNotEmpty())throw AssertionError("One or more filtered middle browse returns failed").apply{failure.forEach(::addSuppressed)}
            }
        }finally{
            try{File(out,"middle-active-filter-proof.json").writeText(note.toString(2))}
            finally{
                try{
                    writeFixtures{
                        val errors=mutableListOf<Throwable>()
                        calls.forEach{uri->runCatching{
                            val collection=CallLog.Calls.CONTENT_URI;val id=requireNotNull(uri.lastPathSegment).toLong()
                            require(id>=0 && uri.scheme==collection.scheme && uri.authority==collection.authority && uri.pathSegments==collection.pathSegments+id.toString())
                            assertEquals(1,c.contentResolver.delete(collection,"${CallLog.Calls._ID}=?",arrayOf(id.toString())))
                        }.exceptionOrNull()?.let(errors::add)}
                        raws.forEach{runCatching{c.contentResolver.delete(it,null,null)}.exceptionOrNull()?.let(errors::add)}
                        if(errors.isNotEmpty())throw AssertionError("Synthetic fixture cleanup failed").apply{errors.forEach(::addSuppressed)}
                    }
                }finally{
                    val edit=displayPrefs.edit()
                    if(hadFavorite)edit.putBoolean("favorites_only",oldFavorite)else edit.remove("favorites_only")
                    assertTrue(edit.commit())
                    assertTrue(media.prefs.edit().putString("theme_mode",oldTheme).putString("palette_mode",oldPalette).putString("glass_mode",oldGlass).commit())
                    val restore=legal.edit()
                    if(hadLegal)restore.putInt(LegalAcknowledgement.KEY,oldLegal)else restore.remove(LegalAcknowledgement.KEY)
                    assertTrue(restore.commit())
                }
            }
        }
    }
}
