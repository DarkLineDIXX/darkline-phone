// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import android.os.Build
import android.content.Context
import android.provider.CallLog
import android.provider.ContactsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.darkline.phone.media.MediaPreferences
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Fresh disposable emulator only: seed visual preferences and ensure prior synthetic rows are gone. */
@RunWith(AndroidJUnit4::class)
class PrismP1FixtureSetupAndroidTest {
    @Test fun freshVisualFixture() {
        assertTrue("Disposable emulator only",Build.HARDWARE in setOf("ranchu","goldfish"))
        val c=InstrumentationRegistry.getInstrumentation().targetContext
        val r=c.contentResolver
        val raw=r.query(ContactsContract.RawContacts.CONTENT_URI,arrayOf(ContactsContract.RawContacts._ID),
            ContactsContract.RawContacts.DELETED+"=0",null,null)!!.use{it.count}
        val calls=r.query(CallLog.Calls.CONTENT_URI,arrayOf(CallLog.Calls._ID),null,null,null)!!.use{it.count}
        assertEquals("No remaining contact fixture",0,raw)
        assertEquals("No remaining call fixture",0,calls)
        assertTrue(LegalAcknowledgement.acknowledge(c))
        val args=InstrumentationRegistry.getArguments()
        val theme=args.getString("prism_fixture_theme") ?: "dark"
        val palette=args.getString("prism_fixture_palette") ?: "prism"
        val glass=args.getString("prism_fixture_glass") ?: "auto"
        require(theme in setOf("dark","light","amoled") && palette in setOf("prism","system") && glass in setOf("auto","off","reduced"))
        // This test intentionally crosses am force-stop between fixture
        // calls. apply() is asynchronous, so a light/default palette may
        // otherwise be captured in a nominal dark comparison.
        assertTrue(c.getSharedPreferences("darkline_media",Context.MODE_PRIVATE).edit()
            .putString("theme_mode",theme).putString("palette_mode",palette).putString("glass_mode",glass).commit())
        val media=MediaPreferences(c)
        assertEquals(theme,media.themeMode);assertEquals(palette,media.paletteMode);assertEquals(glass,media.glassMode)
    }
}
