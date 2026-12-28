// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONArray
import org.json.JSONObject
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

    @Test fun acceptsOnlyUniqueCanonicalUniversalApkName() {
        val generic = "DarkLine-Phone.apk"
        assertEquals(generic, UpdatePolicy.selectUniversalApkName(listOf(generic, "SHA256SUMS", "source.tar.gz")))
        assertNull(UpdatePolicy.selectUniversalApkName(listOf(generic, generic)))
        assertNull(UpdatePolicy.selectUniversalApkName(listOf(generic, "DarkLine-Phone-arm64-v8a.apk")))
        assertNull(UpdatePolicy.selectUniversalApkName(listOf("DarkLine-Phone-x86.apk")))
        assertNull(UpdatePolicy.selectUniversalApkName(listOf("darkline-phone.apk")))
        assertNull(UpdatePolicy.selectUniversalApkName(listOf("DarkLine-Phone.apk.exe")))
    }

    @Test fun universalNativeInventoryAcceptsDexOnlyOrCompleteCompatibleAbiCoverage() {
        fun withZip(names: List<String>, body: (File) -> Unit) {
            val file = File.createTempFile("darkline-universal-", ".apk")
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
        val generic = listOf("AndroidManifest.xml", "classes.dex")
        withZip(generic) {
            assertTrue(UpdatePolicy.hasCompatibleUniversalNativeCode(it, listOf("arm64-v8a")))
            assertTrue(UpdatePolicy.hasCompatibleUniversalNativeCode(it, listOf("riscv64")))
            assertFalse(UpdatePolicy.hasCompatibleUniversalNativeCode(it, emptyList()))
        }
        val native = UpdatePolicy.supportedApkAbis.map { "lib/$it/libandroidx.graphics.path.so" }
        withZip(generic + native) {
            for (abi in UpdatePolicy.supportedApkAbis) {
                assertTrue(UpdatePolicy.hasCompatibleUniversalNativeCode(it, listOf(abi)))
            }
            assertFalse(UpdatePolicy.hasCompatibleUniversalNativeCode(it, listOf("riscv64")))
        }
        withZip(generic + native.dropLast(1)) {
            assertFalse(UpdatePolicy.hasCompatibleUniversalNativeCode(it, listOf("arm64-v8a")))
        }
        withZip(generic + native + "lib/arm64-v8a/libExtra.so") {
            assertFalse(UpdatePolicy.hasCompatibleUniversalNativeCode(it, listOf("arm64-v8a")))
        }
        withZip(generic + "lib/arm64-v8a/nested/libBad.so") {
            assertFalse(UpdatePolicy.hasCompatibleUniversalNativeCode(it, listOf("arm64-v8a")))
        }
        withZip(generic + "assets/hidden.so") {
            assertFalse(UpdatePolicy.hasCompatibleUniversalNativeCode(it, listOf("arm64-v8a")))
        }
        val malformed = File.createTempFile("darkline-invalid-", ".apk")
        try {
            malformed.writeText("not an APK")
            assertFalse(UpdatePolicy.hasCompatibleUniversalNativeCode(malformed, listOf("arm64-v8a")))
        } finally { malformed.delete() }
    }

    @Test fun manualAndScheduledChecksUseExactStableUniversalMetadata() {
        val tag = "v1.2.0"
        val digest = "a".repeat(64)
        val generic = "DarkLine-Phone.apk"
        val split = "DarkLine-Phone-x86_64.apk"
        fun asset(name: String, size: Long = 100, sha: String? = digest,
                  state: String = "uploaded", host: String = "github.com") =
            JSONObject().put("name", name).put("state", state).put("size", size)
                .put("browser_download_url", "https://$host/DarkLineDIXX/darkline-phone/releases/download/$tag/$name")
                .apply { if (sha != null) put("digest", "sha256:$sha") }
        fun release(vararg assets: JSONObject, draft: Boolean = false, preview: Boolean = false): String =
            JSONObject().put("tag_name", tag).put("draft", draft).put("prerelease", preview)
                .put("assets", JSONArray(assets.toList())).toString()
        val valid = UpdateClient.parseRelease(release(asset(generic), asset("source.tar.gz")))!!
        assertEquals(generic, valid.apk?.name)
        assertEquals(digest, valid.apk?.digest)
        assertNull(valid.checksumAsset)
        assertNull(UpdateClient.parseRelease(release(asset(generic), asset(split)))?.apk)
        assertNull(UpdateClient.parseRelease(release(asset(generic), asset(split, state = "new")))?.apk)
        assertNull(UpdateClient.parseRelease(release(asset(split)))?.apk)
        assertNull(UpdateClient.parseRelease(release(asset(generic), draft = true)))
        assertNull(UpdateClient.parseRelease(release(asset(generic), preview = true)))
        assertNull(UpdateClient.parseRelease(release(asset(generic), asset(generic)))?.apk)
        assertNull(UpdateClient.parseRelease(release(asset(generic, UpdatePolicy.maxApkBytes + 1)))?.apk)
        assertNull(UpdateClient.parseRelease(release(asset(generic, host = "github.com.example.org")))?.apk)
        assertNull(UpdateClient.parseRelease(release(asset(generic, state = "new")))?.apk)
        val noDigest = UpdateClient.parseRelease(release(asset(generic, sha = null), asset("$generic.sha256")))!!
        assertEquals(generic, noDigest.apk?.name)
        assertEquals("$generic.sha256", noDigest.checksumAsset?.name)
        val fallback = UpdateClient.parseRelease(release(asset(generic, sha = null), asset("SHA256SUMS")))!!
        assertEquals("SHA256SUMS", fallback.checksumAsset?.name)
        val wrongChecksum = UpdateClient.parseRelease(release(asset(generic, sha = null), asset("$split.sha256")))!!
        assertNull(wrongChecksum.checksumAsset)
    }
}
