// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import org.junit.Assert.*
import org.junit.Test

class PrismRenderPolicyTest {
    private fun enabled(api:Int=33)=PrismRenderPolicy(mode="auto",apiLevel=api,powerSave=false,lowRam=false,
        touchExploration=false,systemAnimators=true)

    @Test fun unsupportedApiUsesOpaqueMaterialWithoutChangingMotionPolicy(){
        assertFalse(enabled(29).opticsEnabled)
        assertFalse(enabled(29).sheenEnabled)
        assertTrue(enabled(29).motionEnabled)
        assertTrue(enabled(31).opticsEnabled)
        assertTrue(enabled(33).opticsEnabled)
    }

    @Test fun eachOptOutAndDeviceConstraintUsesOpaqueMotionlessMaterial(){
        val base=enabled()
        assertTrue(base.opticsEnabled)
        for(policy in listOf(base.copy(mode="off"),base.copy(mode="reduced"),base.copy(powerSave=true),
            base.copy(lowRam=true),base.copy(touchExploration=true),base.copy(systemAnimators=false),PrismRenderPolicy())){
            assertFalse(policy.opticsEnabled)
            assertFalse(policy.sheenEnabled)
            assertFalse(policy.motionEnabled)
        }
    }
}
