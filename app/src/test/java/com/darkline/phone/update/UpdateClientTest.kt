// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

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

    @Test fun prefersDeviceAbiAndNeverSelectsIncompatibleOrUniversalNames() {
        val names = UpdatePolicy.supportedApkAbis.mapNotNull(UpdatePolicy::apkName)
        for (abi in UpdatePolicy.supportedApkAbis) {
            assertEquals(UpdatePolicy.apkName(abi), UpdatePolicy.selectApkName(listOf(abi), names))
        }
        val arm64 = "DarkLine-Phone-arm64-v8a.apk"
        val arm32 = "DarkLine-Phone-armeabi-v7a.apk"
        val x64 = "DarkLine-Phone-x86_64.apk"
        val x86 = "DarkLine-Phone-x86.apk"
        assertEquals(arm64, UpdatePolicy.selectApkName(listOf("arm64-v8a", "armeabi-v7a"), names.reversed()))
        assertEquals(x64, UpdatePolicy.selectApkName(listOf("x86_64", "x86"), names))
        assertEquals(arm32, UpdatePolicy.selectApkName(listOf("arm64-v8a", "armeabi-v7a"), listOf(arm32)))
        assertEquals(x86, UpdatePolicy.selectApkName(listOf("unknown-abi", "x86"), names))
        assertNull(UpdatePolicy.selectApkName(listOf("arm64-v8a"), listOf(x64, arm32, "DarkLine-Phone.apk")))
        assertNull(UpdatePolicy.selectApkName(listOf("riscv64"), names))
        assertNull(UpdatePolicy.selectApkName(emptyList(), names))
        assertNull(UpdatePolicy.selectApkName(listOf("arm64-v8a", "armeabi-v7a"), listOf(arm64, arm64, arm32)))
        assertNull(UpdatePolicy.selectApkName(listOf("arm64-v8a"), listOf("DarkLine-Phone-arm64-v8a.apk.exe")))
        assertNull(UpdatePolicy.selectApkName(listOf("arm64-v8a"), listOf("darkline-phone-arm64-v8a.apk")))
    }

    @Test fun exactNativeAbiInventoryRejectsUniversalWrongMissingAndMalformedArchives() {
        fun withZip(names: List<String>, body: (File) -> Unit) {
            val file = File.createTempFile("darkline-abi-", ".apk")
            try {
                ZipOutputStream(file.outputStream()).use { zip ->
                    for (name in names) {
                        zip.putNextEntry(ZipEntry(name))
                        zip.write(byteArrayOf(1))
                        zip.closeEntry()
                    }
                }
                body(file)
            } finally { file.delete() }
        }
        withZip(listOf("AndroidManifest.xml", "lib/arm64-v8a/liblinphone.so", "lib/arm64-v8a/libm.so")) {
            assertTrue(UpdatePolicy.hasExactlyNativeAbi(it, "arm64-v8a"))
            assertFalse(UpdatePolicy.hasExactlyNativeAbi(it, "x86_64"))
        }
        withZip(listOf("lib/arm64-v8a/liblinphone.so", "lib/armeabi-v7a/liblinphone.so")) {
            assertFalse(UpdatePolicy.hasExactlyNativeAbi(it, "arm64-v8a"))
        }
        withZip(listOf("AndroidManifest.xml")) {
            assertFalse(UpdatePolicy.hasExactlyNativeAbi(it, "arm64-v8a"))
        }
        withZip(listOf("lib/arm64-v8a/nested/liblinphone.so")) {
            assertFalse(UpdatePolicy.hasExactlyNativeAbi(it, "arm64-v8a"))
        }
        val malformed = File.createTempFile("darkline-abi-invalid-", ".apk")
        try {
            malformed.writeText("not an APK")
            assertFalse(UpdatePolicy.hasExactlyNativeAbi(malformed, "arm64-v8a"))
        } finally { malformed.delete() }
    }
}
