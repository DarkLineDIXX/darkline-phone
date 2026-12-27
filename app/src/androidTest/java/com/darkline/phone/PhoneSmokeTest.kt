// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.content.pm.PackageManager
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.darkline.phone.ui.MainActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhoneSmokeTest {
    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test fun launcherStartsAndRendersWithoutDialerGrant() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                assertFalse(activity.isFinishing)
                assertNotNull(activity.window.decorView)
            }
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
        }
    }

    @Test fun dialIntentOpensInputWithoutPlacingCall() {
        // The reserved fictional test number is only inserted in the dialer, never dialed.
        val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:5550100"), context, MainActivity::class.java)
        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            scenario.onActivity { activity -> assertNotNull(activity.window.decorView) }
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
        }
    }

    @Suppress("DEPRECATION")
    @Test fun manifestExposesDialerAndProtectsBindingServices() {
        val pm = context.packageManager
        val pkg = context.packageName
        val resolver = Intent(Intent.ACTION_DIAL, Uri.parse("tel:5550100")).setPackage(pkg)
        assertTrue(pm.queryIntentActivities(resolver, PackageManager.MATCH_DEFAULT_ONLY).any {
            it.activityInfo.name == "com.darkline.phone.ui.MainActivity"
        })
        val inCall = pm.getServiceInfo(ComponentName(pkg, "$pkg.telecom.DarkLineInCallService"), 0)
        val screening = pm.getServiceInfo(ComponentName(pkg, "$pkg.screening.DarkLineScreeningService"), 0)
        assertEquals("android.permission.BIND_INCALL_SERVICE", inCall.permission)
        assertEquals("android.permission.BIND_SCREENING_SERVICE", screening.permission)
        assertTrue(inCall.exported)
        assertTrue(screening.exported)
        assertFalse(pm.getActivityInfo(ComponentName(pkg, "$pkg.telecom.InCallActivity"), 0).exported)
    }
}
