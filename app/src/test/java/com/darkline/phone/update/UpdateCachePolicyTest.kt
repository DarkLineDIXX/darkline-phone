// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.update

import org.junit.Assert.*
import org.junit.Test

class UpdateCachePolicyTest {
    private val hash = "a".repeat(64)

    @Test fun persistedLocatorsCannotEscapePrivateStages() {
        assertTrue(UpdateCachePolicy.validDescriptor("stage-1234.apk", hash, "v1.2.0"))
        assertTrue(UpdateCachePolicy.validDescriptor("stage--123_45.apk", hash, "1.2.0"))
        for (name in listOf("../stage-a.apk", "/stage-a.apk", "stage-a/b.apk", "other.apk",
            "stage-.apk", "stage-a.zip", "stage-a.apk/other", "stage-" + "x".repeat(97) + ".apk")) {
            assertFalse(name, UpdateCachePolicy.validDescriptor(name, hash, "v1.2.0"))
        }
        assertFalse(UpdateCachePolicy.validDescriptor("stage-a.apk", "a".repeat(63), "v1.2.0"))
        assertFalse(UpdateCachePolicy.validDescriptor("stage-a.apk", "z".repeat(64), "v1.2.0"))
        assertFalse(UpdateCachePolicy.validDescriptor("stage-a.apk", hash, "v1.2.0-beta"))
    }

    @Test fun verifiedStatusIsNotAnInstallationResult() {
        assertTrue(UpdateScreenState(phase = UpdatePhase.Downloading).busy)
        assertTrue(UpdateScreenState(phase = UpdatePhase.Verifying).cancellable)
        assertTrue(UpdateScreenState(phase = UpdatePhase.Cancelling).busy)
        assertFalse(UpdateScreenState(phase = UpdatePhase.Cancelling).cancellable)
        assertTrue(UpdateScreenState(phase = UpdatePhase.PreparingInstaller).busy)
        assertFalse(UpdateScreenState(phase = UpdatePhase.InstallerHandoff).busy)
        assertNull(UpdateScreenState(phase = UpdatePhase.Verified).verified)
        // State alone never contains a cache descriptor or an APK proof.
        assertNull(UpdateScreenState(phase = UpdatePhase.InstallerHandoff).verified)
    }
}
