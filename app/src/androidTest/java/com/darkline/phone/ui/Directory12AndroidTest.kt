// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.Process
import android.telecom.PhoneAccountHandle
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class Directory12AndroidTest {
    @Test fun simFavoritesAreScopedExactAndEncrypted() {
        // Use private synthetic preference namespaces. Do not read or modify real
        // contacts, call history, phone accounts, routing or user choices.
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val prefix = "dl12_directory_fixture_${UUID.randomUUID()}_"
        val ctx = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                base.getSharedPreferences(prefix + name, mode)
        }
        val component = ComponentName("com.darkline.phone.fixture", "com.darkline.phone.fixture.CallService")
        val a = PhoneAccountHandle(component, "synthetic-a", Process.myUserHandle())
        val b = PhoneAccountHandle(component, "synthetic-b", Process.myUserHandle())
        val number = "+12025550123"
        val other = "+12025550124"
        val sim = SimPreferenceStore(ctx)
        val favorites = ContactFavoritesStore(ctx)
        try {
            assertEquals(SimPreferenceMode.ASK, sim.global().mode)
            assertTrue(sim.setGlobal(SimPreferenceMode.SPECIFIC, a))
            assertEquals(SimRouting.Specific(a), sim.resolve(null, number, "US", listOf(a, b)))
            assertEquals(SimRouting.Ask, sim.resolve(null, number, "US", listOf(b)))
            assertTrue(sim.setContact("synthetic-ref", number, "US", SimPreferenceMode.SYSTEM))
            assertEquals(SimRouting.SystemDefault, sim.resolve("synthetic-ref", number, "US", listOf(a,b)))
            assertEquals(SimRouting.Specific(a), sim.resolve("synthetic-ref", other, "US", listOf(a,b)))
            assertEquals(SimRouting.Specific(a), sim.resolve("other-ref", number, "US", listOf(a,b)))
            assertTrue(sim.setAlias(b, "Synthetic work line", 3))
            assertEquals(SimAlias("Synthetic work line", 3), SimPreferenceStore(ctx).alias(b))
            assertTrue(favorites.setPinned("synthetic-ref", number, "US", true))
            assertTrue(favorites.setPinned("synthetic-ref", other, "US", true))
            assertTrue(favorites.move("synthetic-ref", other, "US", -1))
            assertEquals(listOf(other, number), ContactFavoritesStore(ctx).entries().map { it.canonical })
            assertTrue(favorites.setPinned("synthetic-ref", number, "US", false))
            assertEquals(listOf(other), ContactFavoritesStore(ctx).entries().map { it.canonical })
            for (file in listOf("darkline_sim_preferences", "darkline_local_favorites")) {
                val raw = base.getSharedPreferences(prefix + file, Context.MODE_PRIVATE).all
                assertTrue(raw.isNotEmpty())
                assertTrue(raw.values.none { it.toString().contains(number) || it.toString().contains(other) ||
                    it.toString().contains("synthetic-ref") || it.toString().contains("Synthetic work line") ||
                    it.toString().contains("synthetic-a") })
            }
        } finally {
            for (file in listOf("darkline_sim_preferences", "darkline_local_favorites")) {
                base.deleteSharedPreferences(prefix + file)
            }
        }
    }
}
