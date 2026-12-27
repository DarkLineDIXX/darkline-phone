// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateClientTest {
    @Test fun comparesStableVersionsNumericallyAndRejectsPreReleases() {
        assertTrue(ReleaseVersion.parse("v1.10.0")!! > ReleaseVersion.parse("1.2.9")!!)
        assertEquals(ReleaseVersion.parse("v1.0"), ReleaseVersion.parse("1.0.0"))
        assertNull(ReleaseVersion.parse("1.0.0-beta"))
        assertNull(ReleaseVersion.parse("2147483648.0"))
    }

    @Test fun assetUrlMustBePinnedToCanonicalHttpsRelease() {
        val base = "https://github.com/DarkLineDIXX/darkline-phone/releases/download/v1.0/"
        assertTrue(UpdatePolicy.isReleaseAsset(base + "DarkLine-Phone.apk", "v1.0", "DarkLine-Phone.apk"))
        assertTrue(UpdatePolicy.isReleaseAsset(base.replace("darkline-phone", "DarkLine-Phone") + "DarkLine-Phone.apk",
            "v1.0", "DarkLine-Phone.apk"))
        assertFalse(UpdatePolicy.isReleaseAsset(base.replace("/v1.0/", "/v2.0/") + "DarkLine-Phone.apk",
            "v1.0", "DarkLine-Phone.apk"))
        assertFalse(UpdatePolicy.isReleaseAsset(base.replace("https:", "http:") + "DarkLine-Phone.apk",
            "v1.0", "DarkLine-Phone.apk"))
        assertFalse(UpdatePolicy.isReleaseAsset(base.replace("github.com", "github.com.example.com") + "DarkLine-Phone.apk",
            "v1.0", "DarkLine-Phone.apk"))
        assertFalse(UpdatePolicy.isReleaseAsset(base + "DarkLine-Phone.apk?x=y", "v1.0", "DarkLine-Phone.apk"))
    }

    @Test fun checksumMatchesExactAssetAndRejectsConflicts() {
        val asset = "DarkLine-Phone.apk"
        val a = "a".repeat(64)
        val b = "b".repeat(64)
        assertEquals(a, UpdatePolicy.parseChecksum(a, asset, "$asset.sha256"))
        assertEquals(a, UpdatePolicy.parseChecksum("$a *$asset\n$b  other.apk", asset, "SHA256SUMS"))
        assertNull(UpdatePolicy.parseChecksum("$a  other.apk", asset, "SHA256SUMS"))
        assertNull(UpdatePolicy.parseChecksum("$a  $asset\n$b  $asset", asset, "SHA256SUMS"))
    }
}
