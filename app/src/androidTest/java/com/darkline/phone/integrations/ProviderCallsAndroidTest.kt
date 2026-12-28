package com.darkline.phone.integrations

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProviderCallsAndroidTest {
    @Test fun missingOrInvalidContactNeverCreatesNativeCallPlan() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        for (provider in CallProvider.entries) {
            for (raw in listOf("", "*#06#", "112", "+998901234567;123")) {
                val plan = ProviderCalls.prepare(context, provider, raw, "UZ")
                assertNotEquals(ProviderCallKind.NativeCall, plan.kind)
                if (provider != CallProvider.Meet) assertEquals(ProviderCallKind.Unavailable, plan.kind)
                // Intentionally no launch: this test cannot ring anyone.
            }
        }
    }
}
