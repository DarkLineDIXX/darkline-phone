// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import android.Manifest
import android.app.role.RoleManager
import android.content.ContentProviderOperation
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.provider.ContactsContract
import android.provider.ContactsContract.RawContacts
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.telecom.TelecomManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.darkline.phone.R
import com.darkline.phone.media.MediaPreferences
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

/** Actual local dock optical response vs opaque fallback on the native app.
 * Only isolated emulator synthetic contacts are rendered. Archive is checked
 * by exact material readiness semantics; it is never captured. */
@RunWith(AndroidJUnit4::class)
class PrismDockMaterialAndroidTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val instrument get()=InstrumentationRegistry.getInstrumentation()
    private val c get()=instrument.targetContext
    private val automation get()=instrument.uiAutomation

    private fun count():Int=c.contentResolver.query(ContactsContract.Contacts.CONTENT_URI,
        arrayOf(ContactsContract.Contacts._ID),null,null,null)!!.use{it.count}
    private fun fixture(i:Int):Uri{
        val name=if(i%2==0)"Prism Local Pattern "+i.toString().padStart(2,'0') else "Prism "+i.toString().padStart(2,'0')
        val number="+120255501"+i.toString().padStart(2,'0')
        val ops=arrayListOf(
            ContentProviderOperation.newInsert(RawContacts.CONTENT_URI)
                .withValue(RawContacts.ACCOUNT_NAME,null).withValue(RawContacts.ACCOUNT_TYPE,null).build(),
            ContentProviderOperation.newInsert(Data.CONTENT_URI).withValueBackReference(Data.RAW_CONTACT_ID,0)
                .withValue(Data.MIMETYPE,StructuredName.CONTENT_ITEM_TYPE).withValue(StructuredName.DISPLAY_NAME,name).build(),
            ContentProviderOperation.newInsert(Data.CONTENT_URI).withValueBackReference(Data.RAW_CONTACT_ID,0)
                .withValue(Data.MIMETYPE,Phone.CONTENT_ITEM_TYPE).withValue(Phone.NUMBER,number)
                .withValue(Phone.TYPE,Phone.TYPE_MOBILE).build())
        return requireNotNull(c.contentResolver.applyBatch(ContactsContract.AUTHORITY,ops).first().uri)
    }
    private fun node(title:Int):AccessibilityNodeInfo?{
        val root=automation.rootInActiveWindow ?: return null
        val q=ArrayDeque<AccessibilityNodeInfo>();q.add(root)
        while(q.isNotEmpty()){
            val n=q.removeFirst()
            if(n.isVisibleToUser && n.contentDescription?.toString()==c.getString(title) &&
                n.className?.toString()=="android.widget.Button")return n
            for(i in 0 until n.childCount)n.getChild(i)?.let(q::add)
        }
        return null
    }
    private fun tapTab(title:Int){
        ui.waitUntil(10_000){node(title)?.isClickable==true}
        assertTrue(node(title)!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        ui.waitUntil(10_000){node(title)?.isSelected==true}
    }
    private fun visible(tag:String)=ui.onAllNodes(hasTestTag(tag),useUnmergedTree=true)
        .fetchSemanticsNodes().isNotEmpty()
    private fun mode(optical:Boolean){
        val want=if(optical)"prism_dock_optical_face" else "prism_dock_opaque_face"
        ui.waitUntil(10_000){visible(want)}
        assertEquals(optical,visible("prism_dock_optical_backing"))
    }
    private fun capture(out:File,tag:String):Bitmap{
        ui.waitForIdle();instrument.waitForIdleSync();Thread.sleep(180)
        val dock=ui.onNodeWithTag("prism_navigation_dock").captureToImage().asAndroidBitmap()
        val main=ui.onRoot().captureToImage().asAndroidBitmap()
        File(out,"${tag}-dock.png").outputStream().use{assertTrue(dock.compress(Bitmap.CompressFormat.PNG,100,it))}
        File(out,"${tag}-screen.png").outputStream().use{assertTrue(main.compress(Bitmap.CompressFormat.PNG,100,it))}
        return dock.copy(Bitmap.Config.ARGB_8888,false)
    }
    private fun difference(a:Bitmap,b:Bitmap):Pair<Double,Int>{
        assertEquals(a.width,b.width);assertEquals(a.height,b.height)
        var total=0L;var count=0;var changed=0
        // Exclude the transparent rounded corners and sample the composited
        // interior. Foreground controls are fixed; any additional difference
        // comes from the source beneath the optical material.
        for(y in a.height/10 until a.height*9/10 step 2)
            for(x in a.width/8 until a.width*7/8 step 2){
                val p=a.getPixel(x,y);val q=b.getPixel(x,y)
                val d=abs(Color.red(p)-Color.red(q))+abs(Color.green(p)-Color.green(q))+abs(Color.blue(p)-Color.blue(q))
                total+=d;count++;if(d>12)changed++
            }
        return total.toDouble()/(count.coerceAtLeast(1)*3) to changed
    }

    @Test fun nativeDockSamplesOnlyLocalBrowseLayerAndOpaqueOffIsStable(){
        assertTrue("Synthetic-only disposable AVD",Build.HARDWARE in setOf("ranchu","goldfish"))
        assertTrue("Optical test runs on reviewed modern API",Build.VERSION.SDK_INT>=33)
        assertEquals(PackageManager.PERMISSION_GRANTED,c.checkSelfPermission(Manifest.permission.READ_CONTACTS))
        assertEquals(PackageManager.PERMISSION_GRANTED,c.checkSelfPermission(Manifest.permission.WRITE_CONTACTS))
        assertTrue(c.getSystemService(RoleManager::class.java)!!.isRoleHeld(RoleManager.ROLE_DIALER))
        assertFalse(c.getSystemService(TelecomManager::class.java)!!.isInCall)
        assertEquals(0,count())
        val raws=mutableListOf<Uri>()
        val prefs=MediaPreferences(c);val oldTheme=prefs.themeMode;val oldPalette=prefs.paletteMode;val oldGlass=prefs.glassMode
        val legal=c.getSharedPreferences(LegalAcknowledgement.PREFS,0)
        val oldLegal=LegalAcknowledgement.currentRevision(c);val hadLegal=legal.contains(LegalAcknowledgement.KEY)
        val proof=JSONObject().put("synthetic_only",true).put("screen_capture_for_test_only",true)
        val out=File(c.cacheDir,"prism-material-proof").apply{mkdirs()}
        try{
            assertTrue(LegalAcknowledgement.acknowledge(c))
            assertTrue(prefs.prefs.edit().putString("theme_mode","dark").putString("palette_mode","prism").putString("glass_mode","auto").commit())
            for(i in 1..28)raws+=fixture(i)
            ui.waitUntil(10_000){count()==28}
            ActivityScenario.launch(MainActivity::class.java).use{
                tapTab(R.string.ui_contacts)
                val list=ui.onNodeWithTag("prism_contacts_list")
                ui.waitUntil(10_000){
                    ui.onAllNodes(hasText("Prism 01",substring=true)).fetchSemanticsNodes().isNotEmpty()
                }
                mode(true)
                val dock=ui.onNodeWithTag("prism_navigation_dock")
                val bounds=dock.getUnclippedBoundsInRoot()
                list.performScrollToIndex(3)
                val autoA=capture(out,"auto-a")
                list.performScrollToIndex(10)
                val autoB=capture(out,"auto-b")
                val autoDiff=difference(autoA,autoB)
                proof.put("auto_difference_mean",autoDiff.first).put("auto_changed_pixels",autoDiff.second)
                assertTrue(prefs.prefs.edit().putString("glass_mode","off").commit())
                mode(false)
                assertEquals("Exact dock geometry when effects disabled",bounds,dock.getUnclippedBoundsInRoot())
                list.performScrollToIndex(3)
                val offA=capture(out,"off-a")
                list.performScrollToIndex(10)
                val offB=capture(out,"off-b")
                val offDiff=difference(offA,offB)
                proof.put("off_difference_mean",offDiff.first).put("off_changed_pixels",offDiff.second)
                    .put("same_geometry",true)
                assertTrue("Actual local optic changes with underlying rows; opaque fallback does not",
                    autoDiff.second>=20 && autoDiff.first>offDiff.first+.12 && offDiff.first<=.20)
                listOf(autoA,autoB,offA,offB).forEach{it.recycle()}
                assertTrue(prefs.prefs.edit().putString("glass_mode","auto").commit())
                mode(true)
                tapTab(R.string.ui11_answer_tab)
                mode(false)
                proof.put("archive_opaque_no_optical_recording",true).put("archive_captured",false)
            }
        }finally{
            File(out,"proof.json").writeText(proof.toString(2))
            val cleanup=raws.mapNotNull{runCatching{c.contentResolver.delete(it,null,null)}.exceptionOrNull()}
            assertTrue(prefs.prefs.edit().putString("theme_mode",oldTheme).putString("palette_mode",oldPalette).putString("glass_mode",oldGlass).commit())
            val edit=legal.edit();if(hadLegal)edit.putInt(LegalAcknowledgement.KEY,oldLegal)else edit.remove(LegalAcknowledgement.KEY)
            assertTrue(edit.commit())
            if(cleanup.isNotEmpty())throw AssertionError("Synthetic contact cleanup failed").apply{cleanup.forEach(::addSuppressed)}
        }
    }
    @Test fun nativeApi29MaterialIsOpaqueWithoutAnyLocalLens(){
        assertTrue(Build.HARDWARE in setOf("ranchu","goldfish"))
        assertEquals(29,Build.VERSION.SDK_INT)
        assertEquals(0,count())
        val prefs=MediaPreferences(c);val oldTheme=prefs.themeMode;val oldPalette=prefs.paletteMode;val oldGlass=prefs.glassMode
        val out=File(c.cacheDir,"prism-material-proof").apply{mkdirs()}
        try{
            assertTrue(prefs.prefs.edit().putString("theme_mode","light").putString("palette_mode","prism").putString("glass_mode","auto").commit())
            ActivityScenario.launch(MainActivity::class.java).use{
                tapTab(R.string.ui_contacts)
                mode(false)
                val dock=ui.onNodeWithTag("prism_navigation_dock")
                val before=dock.getUnclippedBoundsInRoot()
                capture(out,"api29-fallback").recycle()
                assertTrue(prefs.prefs.edit().putString("glass_mode","off").commit())
                mode(false)
                assertEquals(before,dock.getUnclippedBoundsInRoot())
                openPad(false)
                captureSheet(out,"api29-sheet-fallback").recycle()
                closeContactsPad()
                File(out,"api29-proof.json").writeText(JSONObject().put("platform_api",29)
                    .put("opaque_auto",true).put("opaque_off",true).put("same_geometry",true)
                    .put("sheet_opaque",true).put("local_optical_backing",false).toString(2))
            }
        }finally{
            assertTrue(prefs.prefs.edit().putString("theme_mode",oldTheme).putString("palette_mode",oldPalette).putString("glass_mode",oldGlass).commit())
        }
    }

    private fun browseMetrics(tag:String):String=
        ui.onNodeWithTag(tag,useUnmergedTree=true).fetchSemanticsNode().config[PrismBrowseMetricsKey]

    private fun openPad(optical:Boolean){
        ui.waitUntil(10_000){node(R.string.ui_keypad)?.isClickable==true}
        assertTrue(node(R.string.ui_keypad)!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        val face=if(optical)"prism_dialpad_optical_face" else "prism_dialpad_opaque_face"
        ui.waitUntil(10_000){visible(face)}
        assertEquals(optical,visible("prism_dialpad_optical_backing"))
    }
    private fun closeContactsPad(){
        assertTrue(automation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK))
        ui.waitUntil(10_000){node(R.string.ui_contacts)?.isSelected==true}
    }
    private fun captureSheet(out:File,label:String):Bitmap{
        ui.waitForIdle();instrument.waitForIdleSync();Thread.sleep(180)
        val sheet=ui.onNodeWithTag("prism_dialpad_sheet",useUnmergedTree=true).captureToImage().asAndroidBitmap()
        val main=ui.onRoot().captureToImage().asAndroidBitmap()
        File(out,"${label}-sheet.png").outputStream().use{assertTrue(sheet.compress(Bitmap.CompressFormat.PNG,100,it))}
        File(out,"${label}-screen.png").outputStream().use{assertTrue(main.compress(Bitmap.CompressFormat.PNG,100,it))}
        return sheet.copy(Bitmap.Config.ARGB_8888,false)
    }
    private fun captureBrowse(out:File,label:String){
        ui.waitForIdle();instrument.waitForIdleSync()
        val bmp=ui.onRoot().captureToImage().asAndroidBitmap()
        File(out,"${label}-browse.png").outputStream().use{assertTrue(bmp.compress(Bitmap.CompressFormat.PNG,100,it))}
    }
    private fun luminance(p:Int):Double{
        fun ch(v:Int):Double{val x=v/255.0;return if(x<=.04045)x/12.92 else Math.pow((x+.055)/1.055,2.4)}
        return .2126*ch(Color.red(p))+.7152*ch(Color.green(p))+.0722*ch(Color.blue(p))
    }
    private fun titleContrast():Int{
        val title=ui.onNode(hasText("Набор номера",substring=false) or hasText("Dial number",substring=false),
            useUnmergedTree=true).assertIsDisplayed().captureToImage().asAndroidBitmap()
        val border=buildList<Double>{
            for(y in 0 until (title.height/5).coerceAtLeast(1) step 2)
                for(x in 0 until title.width step 2)add(luminance(title.getPixel(x,y)))
        }.sorted()
        val bg=border[border.size/2]
        var ink=0
        for(y in 0 until title.height)for(x in 0 until title.width){
            val v=luminance(title.getPixel(x,y));val ratio=(maxOf(v,bg)+.05)/(minOf(v,bg)+.05)
            if(ratio>=4.5)ink++
        }
        return ink
    }
    private fun keypadBounds():List<androidx.compose.ui.geometry.Rect>{
        val digits="123456789*0#".map{digit->ui.onNodeWithTag("dialpad_digit_$digit").fetchSemanticsNode().boundsInRoot}
        val density=c.resources.displayMetrics.density
        digits.forEach{assertTrue("All actual keypad targets at least 48dp",it.width/density>=47.5f && it.height/density>=47.5f)}
        return digits+ui.onNodeWithTag("dialpad_lines").fetchSemanticsNode().boundsInRoot+
            ui.onNodeWithTag("prism_dialpad_sheet",useUnmergedTree=true).fetchSemanticsNode().boundsInRoot
    }

    
    private data class LocalOpticsState(val allowed:Boolean,val records:Long,val draws:Long,val resumed:Boolean,val interactive:Boolean,val locked:Boolean)
    private fun localOptics(scenario:ActivityScenario<MainActivity>):LocalOpticsState{
        lateinit var observed:LocalOpticsState
        scenario.onActivity{a->
            val permit=requireNotNull(a.homeOpticalPermit)
            val power=a.getSystemService(android.os.PowerManager::class.java)
            val keyguard=a.getSystemService(android.app.KeyguardManager::class.java)
            observed=LocalOpticsState(permit.canSample(),permit.debugRecords,permit.debugDraws,
                a.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED),
                power?.isInteractive==true,keyguard?.isDeviceLocked!=false || keyguard?.isKeyguardLocked!=false)
        }
        return observed
    }
    private fun noSamplingWhile(scenario:ActivityScenario<MainActivity>,proof:JSONObject,label:String,requireNonInteractive:Boolean=false){
        val first=localOptics(scenario)
        assertFalse("Actual draw-time permit denied",first.allowed)
        if(requireNonInteractive)assertFalse(first.interactive)
        Thread.sleep(350)
        val second=localOptics(scenario)
        assertFalse(second.allowed)
        if(requireNonInteractive)assertFalse(second.interactive)
        assertEquals("Actual record branch remains idle",first.records,second.records)
        assertEquals("Actual draw branch remains idle",first.draws,second.draws)
        proof.put(label,JSONObject().put("allowed",second.allowed).put("resumed",second.resumed)
            .put("interactive",second.interactive).put("locked",second.locked)
            .put("records_before",first.records).put("records_after",second.records)
            .put("draws_before",first.draws).put("draws_after",second.draws))
    }
    private fun verifyBackgroundPermit(scenario:ActivityScenario<MainActivity>,proof:JSONObject){
        val foreground=localOptics(scenario)
        assertTrue("Actual foreground lens record and draw branches executed",foreground.allowed && foreground.records>0 && foreground.draws>0)
        proof.put("foreground_records",foreground.records).put("foreground_draws",foreground.draws)
        scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
        noSamplingWhile(scenario,proof,"paused")
        proof.put("background_opaque_no_local_recording",true)
        scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        ui.waitUntil(10_000){visible("prism_dialpad_optical_face")}
        assertTrue(localOptics(scenario).allowed)
    }
    private fun verifyArchiveNoSampling(scenario:ActivityScenario<MainActivity>,proof:JSONObject){
        closeContactsPad()
        tapTab(R.string.ui11_answer_tab);mode(false)
        val before=localOptics(scenario)
        openPad(false)
        assertFalse(visible("prism_dialpad_optical_backing"))
        ui.waitForIdle();instrument.waitForIdleSync();Thread.sleep(350)
        val after=localOptics(scenario)
        assertEquals("Archive never records a local browse layer",before.records,after.records)
        assertEquals("Archive never draws a local browse layer",before.draws,after.draws)
        proof.put("archive_full_sheet_opaque_no_local_recording",true)
        proof.put("archive_records_before",before.records).put("archive_records_after",after.records)
        proof.put("archive_draws_before",before.draws).put("archive_draws_after",after.draws)
        assertTrue(automation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK))
    }
    @Test fun nativePausedLockedAndArchiveGateNeverSamples()=nativeSafety("all")
    @Test fun nativeWakeAfterActualLockRestoresOnlyWhenAllowed()=nativeSafety("wake")
    @Test fun nativeArchiveGateNeverSamples()=nativeSafety("archive")
    private fun nativeSafety(modeName:String){
        assertTrue(Build.HARDWARE in setOf("ranchu","goldfish"))
        assertTrue(Build.VERSION.SDK_INT>=33)
        assertEquals(0,count());assertFalse(c.getSystemService(TelecomManager::class.java)!!.isInCall)
        val raws=mutableListOf<Uri>()
        val prefs=MediaPreferences(c);val oldTheme=prefs.themeMode;val oldPalette=prefs.paletteMode;val oldGlass=prefs.glassMode
        val legal=c.getSharedPreferences(LegalAcknowledgement.PREFS,0)
        val oldLegal=LegalAcknowledgement.currentRevision(c);val hadLegal=legal.contains(LegalAcknowledgement.KEY)
        val proof=JSONObject().put("mode",modeName).put("synthetic_only",true).put("archive_captured",false).put("background_captured",false).put("locked_captured",false)
        val out=File(c.cacheDir,"prism-safe-proof").apply{mkdirs()}
        fun shell(command:String){android.os.ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).use{it.readBytes()}}
        fun awaitSystem(timeout:Long=10_000,predicate:()->Boolean){
            val until=android.os.SystemClock.elapsedRealtime()+timeout
            while(!predicate()){
                if(android.os.SystemClock.elapsedRealtime()>=until)throw AssertionError("Actual lifecycle/power change timeout")
                Thread.sleep(100)
            }
        }
        var stage="fixture"
        fun stateJson(s:LocalOpticsState)=JSONObject().put("allowed",s.allowed).put("resumed",s.resumed).put("interactive",s.interactive).put("locked",s.locked).put("records",s.records).put("draws",s.draws)
        fun observe(scenario:ActivityScenario<MainActivity>,label:String):LocalOpticsState?=runCatching{localOptics(scenario)}.getOrNull().also{if(it!=null)proof.put(label,stateJson(it))}
        try{
            assertTrue(LegalAcknowledgement.acknowledge(c))
            assertTrue(prefs.prefs.edit().putString("theme_mode","dark").putString("palette_mode","prism").putString("glass_mode","auto").commit())
            for(i in 1..28)raws+=fixture(i)
            ui.waitUntil(10_000){count()==28}
            ActivityScenario.launch(MainActivity::class.java).use{scenario->
                stage="contacts"
                tapTab(R.string.ui_contacts);mode(true)
                ui.waitUntil(10_000){ui.onAllNodes(hasText("Prism 01",substring=true)).fetchSemanticsNodes().isNotEmpty()}
                openPad(true)
                if(modeName!="archive"){
                    if(modeName=="all"){stage="paused";verifyBackgroundPermit(scenario,proof)}
                    stage="screen_off"
                    // Disposable AVD only. No paused Compose tree or private screenshot.
                    shell("input keyevent 223")
                    awaitSystem{observe(scenario,"sleep_last")?.let{!it.interactive && !it.allowed}==true}
                    if(modeName=="all"){
                        noSamplingWhile(scenario,proof,"screen_off",requireNonInteractive=true)
                        proof.put("screen_off_no_local_recording",true)
                    }
                    stage="wake_power"
                    shell("input keyevent 224")
                    awaitSystem(15_000){observe(scenario,"wake_power_last")?.interactive==true}
                    stage="wake_keyguard"
                    // Dismiss only the emulator's unsecured keyguard AFTER
                    // the actual display has become interactive.
                    shell("wm dismiss-keyguard")
                    awaitSystem(15_000){observe(scenario,"wake_keyguard_last")?.locked==false}
                    stage="wake_activity"
                    scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                    awaitSystem(15_000){observe(scenario,"wake_activity_last")?.let{it.resumed && it.interactive && !it.locked}==true}
                    stage="wake_optical_permit"
                    awaitSystem(15_000){observe(scenario,"wake_permit_last")?.allowed==true}
                    ui.waitUntil(10_000){visible("prism_dialpad_optical_face")}
                    proof.put("resumed_optical",true)
                }
                if(modeName!="wake"){
                    stage="archive"
                    verifyArchiveNoSampling(scenario,proof)
                }
                proof.put("passed",true)
            }
        }catch(t:Throwable){proof.put("failed_stage",stage).put("exception_type",t.javaClass.name);throw t}
        finally{
            File(out,"proof.json").writeText(proof.toString(2))
            runCatching{shell("input keyevent 224");shell("wm dismiss-keyguard")}
            val errors=raws.mapNotNull{runCatching{c.contentResolver.delete(it,null,null)}.exceptionOrNull()}
            assertTrue(prefs.prefs.edit().putString("theme_mode",oldTheme).putString("palette_mode",oldPalette).putString("glass_mode",oldGlass).commit())
            val edit=legal.edit();if(hadLegal)edit.putInt(LegalAcknowledgement.KEY,oldLegal)else edit.remove(LegalAcknowledgement.KEY)
            assertTrue(edit.commit())
            if(errors.isNotEmpty())throw AssertionError("Synthetic cleanup failed").apply{errors.forEach(::addSuppressed)}
        }
    }

@Test fun nativePartialKeypadRefractsSafeBrowseAndOpaqueControlsStayFixed(){
        assertTrue(Build.HARDWARE in setOf("ranchu","goldfish"))
        assertTrue(Build.VERSION.SDK_INT>=33)
        assertEquals(0,count());assertFalse(c.getSystemService(TelecomManager::class.java)!!.isInCall)
        val raws=mutableListOf<Uri>()
        val prefs=MediaPreferences(c);val oldTheme=prefs.themeMode;val oldPalette=prefs.paletteMode;val oldGlass=prefs.glassMode
        val legal=c.getSharedPreferences(LegalAcknowledgement.PREFS,0)
        val oldLegal=LegalAcknowledgement.currentRevision(c);val hadLegal=legal.contains(LegalAcknowledgement.KEY)
        val out=File(c.cacheDir,"prism-sheet-proof").apply{mkdirs()}
        val themes=org.json.JSONArray()
        val proof=JSONObject().put("synthetic_only",true).put("themes",themes)
            .put("archive_captured",false).put("background_captured",false)
        var geometry:List<androidx.compose.ui.geometry.Rect>?=null
        var stage="prepare"
        val returnFailures=org.json.JSONArray()
        proof.put("return_failures",returnFailures)
        try{
            stage="fixture_insert"
            assertTrue(LegalAcknowledgement.acknowledge(c))
            assertTrue(prefs.prefs.edit().putString("theme_mode","dark").putString("palette_mode","prism").putString("glass_mode","auto").commit())
            for(i in 1..28)raws+=fixture(i)
            ui.waitUntil(10_000){count()==28}
            stage="launch"
            ActivityScenario.launch(MainActivity::class.java).use{scenario->
                stage="contacts_tab"
                tapTab(R.string.ui_contacts)
                stage="contacts_ready"
                val list=ui.onNodeWithTag("prism_contacts_list")
                ui.waitUntil(10_000){ui.onAllNodes(hasText("Prism 01",substring=true)).fetchSemanticsNodes().isNotEmpty()}
                mode(true)
                ui.waitForIdle();instrument.waitForIdleSync()
                for(theme in listOf("dark","light","amoled")){
                    val themeProof=JSONObject().put("theme",theme);themes.put(themeProof)
                    val shots=mutableMapOf<String,Bitmap>()
                    for(glass in listOf("auto","off")){
                        stage="theme_"+theme+"_"+glass
                        assertTrue(prefs.prefs.edit().putString("theme_mode",theme).putString("glass_mode",glass).commit())
                        mode(glass=="auto")
                        for((variant,index) in listOf("a" to 3,"b" to 10)){
                            val label="$theme-$glass-$variant"
                            stage="scroll_"+label
                            list.performScrollToIndex(index);ui.waitForIdle()
                            val before=browseMetrics("prism_contacts_list")
                            val metric=JSONObject().put("before",before)
                            themeProof.put("metrics_"+glass+"_"+variant,metric)
                            stage="capture_browse_"+label
                            captureBrowse(out,label)
                            stage="open_pad_"+label
                            openPad(glass=="auto")
                            stage="geometry_"+label
                            // Wait for the real ready browse metric, not a
                            // retained placeholder index while source reloads.
                            ui.waitUntil(10_000){runCatching{
                                browseMetrics("prism_dialpad_sheet").matches(Regex("[0-9]+(,[0-9]+){4}"))
                            }.getOrDefault(false)}
                            val during=browseMetrics("prism_dialpad_sheet")
                            metric.put("during",during)
                            assertEquals("Actual browse viewport under partial sheet remains exact",before,during)
                            if(theme=="dark" && glass=="auto" && variant=="b"){
                                stage="provider_refresh_"+label
                                var oldRevision=0
                                scenario.onActivity{oldRevision=it.contactsRevision}
                                // Same-value mutation only on our synthetic raw.
                                // The provider observation path really changes,
                                // but the directory identity and rows do not.
                                assertEquals(1,c.contentResolver.update(raws.first(),
                                    android.content.ContentValues().apply{put(RawContacts.STARRED,0)},null,null))
                                var lastRevision=oldRevision
                                ui.waitUntil(10_000){scenario.onActivity{lastRevision=it.contactsRevision};lastRevision>oldRevision}
                                metric.put("provider_revision_before",oldRevision).put("provider_revision_after",lastRevision)
                                try {
                                    ui.waitUntil(10_000){visible("prism_dialpad_optical_face") &&
                                        runCatching{browseMetrics("prism_dialpad_sheet")==before}.getOrDefault(false)}
                                }finally{
                                    metric.put("after_provider_refresh",runCatching{browseMetrics("prism_dialpad_sheet")}.getOrElse{"unavailable"})
                                }
                                assertEquals("Same-value real provider refresh preserves covered viewport",before,browseMetrics("prism_dialpad_sheet"))
                            }
                            val bounds=keypadBounds()
                            if(geometry==null)geometry=bounds else assertEquals("Keypad positions invariant across backdrop, theme and off",geometry,bounds)
                            stage="title_contrast_"+label
                            val ink=titleContrast()
                            themeProof.put("${glass}_${variant}_title_ink_4_5",ink)
                            assertTrue("Actual title ink reaches 4.5:1 on material",ink>=64)
                            stage="capture_sheet_"+label
                            shots["$glass-$variant"]=captureSheet(out,label)
                            stage="close_pad_"+label
                            try {
                                closeContactsPad()
                                ui.waitForIdle();instrument.waitForIdleSync()
                                metric.put("after_first",runCatching{browseMetrics("prism_contacts_list")}.getOrElse{"not_visible"})
                                ui.waitUntil(10_000){runCatching{browseMetrics("prism_contacts_list")==before}.getOrDefault(false)}
                                val after=browseMetrics("prism_contacts_list")
                                metric.put("after",after)
                                assertEquals(before,after)
                            } catch (error:Throwable) {
                                metric.put("after_failure",runCatching{browseMetrics("prism_contacts_list")}.getOrElse{"not_visible"})
                                    .put("sheet_visible",runCatching{visible("prism_dialpad_sheet")}.getOrDefault(false))
                                    .put("contacts_selected",runCatching{node(R.string.ui_contacts)?.isSelected==true}.getOrDefault(false))
                                // Only synthetic Contacts, never Archive or background.
                                returnFailures.put(label)
                                if(metric.optBoolean("contacts_selected") && !metric.optBoolean("sheet_visible")){
                                    runCatching{captureBrowse(out,label+"-return-failure")}
                                    // Continue independent pixel captures, but fail the final
                                    // strict gate for every observed retention defect.
                                } else throw error
                            }
                        }
                    }
                    stage="pixel_difference_"+theme
                    val auto=difference(shots.getValue("auto-a"),shots.getValue("auto-b"))
                    val off=difference(shots.getValue("off-a"),shots.getValue("off-b"))
                    themeProof.put("auto_difference_mean",auto.first).put("auto_changed_pixels",auto.second)
                        .put("off_difference_mean",off.first).put("off_changed_pixels",off.second).put("same_geometry",true)
                    shots.values.forEach{it.recycle()}
                    assertTrue("Actual local sheet optic responds to underlying rows only when enabled",
                        auto.second>=20 && auto.first>off.first+.12 && off.first<=.20)
                }
                assertTrue(prefs.prefs.edit().putString("theme_mode","dark").putString("glass_mode","auto").commit())
                mode(true)
                openPad(true)
                stage="background_opaque"
                verifyBackgroundPermit(scenario,proof)
                stage="archive_opaque"
                verifyArchiveNoSampling(scenario,proof)
                stage="retained_arbitrary_scroll_gate"
                assertEquals("Every arbitrary browse return preserves exact geometry",0,returnFailures.length())
            }
        }catch(failure:Throwable){
            val safeMessages=listOf("Start/end imbalance","Expected applyChanges() to have been called","Invalid applier","Invalid slot table detected","Missed recording an endGroup","Missed recording a startGroup","Unexpectedly reached the root of the composition","No pending composition","Key was already used","Cannot schedule a compose","Cannot modify state","LayoutNode","Cannot read","already attached","already detached","Unexpected or incorrect use of the Compose internal runtime API")
            val errors=org.json.JSONArray()
            generateSequence(failure){it.cause}.take(5).forEach{cause->
                errors.put(JSONObject().put("type",cause.javaClass.name)
                    .put("fixed_message_categories",org.json.JSONArray(safeMessages.filter{cause.message?.contains(it,ignoreCase=true)==true}))
                    .put("app_frames",org.json.JSONArray(cause.stackTrace.filter{it.className.startsWith("com.darkline.phone.")}.take(15).map{it.className+"."+it.methodName+":"+it.lineNumber})))
            }
            proof.put("failed_stage",stage).put("failure_chain",errors)
            throw failure
        }finally{
            File(out,"proof.json").writeText(proof.toString(2))
            val errors=raws.mapNotNull{runCatching{c.contentResolver.delete(it,null,null)}.exceptionOrNull()}
            assertTrue(prefs.prefs.edit().putString("theme_mode",oldTheme).putString("palette_mode",oldPalette).putString("glass_mode",oldGlass).commit())
            val edit=legal.edit();if(hadLegal)edit.putInt(LegalAcknowledgement.KEY,oldLegal)else edit.remove(LegalAcknowledgement.KEY)
            assertTrue(edit.commit())
            if(errors.isNotEmpty())throw AssertionError("Synthetic cleanup failed").apply{errors.forEach(::addSuppressed)}
        }
    }

}
