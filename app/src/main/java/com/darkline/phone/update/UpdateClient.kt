// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.update

import com.darkline.phone.diagnostics.DiagnosticRuntime
import com.darkline.phone.diagnostics.DiagnosticEvent
import com.darkline.phone.diagnostics.DiagnosticStage
import com.darkline.phone.diagnostics.DiagnosticOutcome
import com.darkline.phone.diagnostics.DiagnosticReason

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection
import org.json.JSONObject

internal object UpdateClient {
    const val repository = UpdatePolicy.repository
    private const val latest = "https://api.github.com/repos/$repository/releases/latest"
    const val releasesPage = "https://github.com/$repository/releases"
    private const val maxMetadataBytes = 512 * 1024
    private const val maxApkBytes = UpdatePolicy.maxApkBytes
    private const val apkMime = "application/vnd.android.package-archive"
    private val allowedDownloadHosts = setOf("github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com")
    private val responseRedirects = setOf(301, 302, 303, 307, 308)

    data class Asset(val name: String, val url: String, val size: Long, val digest: String?)
    data class Release(
        val tag: String, val notes: String, val apk: Asset?, val checksumAsset: Asset?,
    )
    data class VerifiedApk(val file: File, val sha256: String, val tag: String)
    enum class FailureKind { NETWORK, RATE_LIMIT, STORAGE, NOT_READY, NO_CHECKSUM, HASH, PACKAGE, VERSION, SIGNER, ABI }
    class Failure(val kind: FailureKind) : IOException(kind.name)

    fun installedVersion(context: Context): ReleaseVersion? =
        ReleaseVersion.parse(packageInfo(context).versionName.orEmpty())

    fun latestRelease(): Release? {
        return traced(DiagnosticEvent.UPDATE_CHECK, DiagnosticStage.CHECK) {
            getText(latest, setOf("api.github.com"), maxMetadataBytes, allowNotFound = true)?.let(::parseRelease)
        }
    }

    // The exact same metadata parser is used by manual checks and scheduled checks.
    internal fun parseRelease(text: String): Release? {
        val data = JSONObject(text)
        val tag = data.optString("tag_name")
        if (data.optBoolean("draft", true) || data.optBoolean("prerelease", true) || ReleaseVersion.parse(tag) == null)
            return null
        val assets = data.getJSONArray("assets")
        val candidates = (0 until assets.length()).mapNotNull { i ->
            val spec = assets.getJSONObject(i)
            val name = spec.optString("name")
            val url = spec.optString("browser_download_url")
            val size = spec.optLong("size", -1)
            if (size <= 0 || spec.optString("state") != "uploaded" || !UpdatePolicy.isReleaseAsset(url, tag, name)) null
            else Asset(name, url, size, spec.optString("digest").takeIf { it.startsWith("sha256:") }
                ?.removePrefix("sha256:")?.takeIf(UpdatePolicy.sha256::matches)?.lowercase())
        }
        // Count every APK from the stable metadata, not just candidates whose URL
        // and state are valid; an extra APK or duplicate generic name is ambiguous.
        val apkName = UpdatePolicy.selectUniversalApkName(
            (0 until assets.length()).map { assets.getJSONObject(it).optString("name") },
        )
        val apk = candidates.singleOrNull { it.name == apkName }?.takeIf { it.size <= maxApkBytes }
        val checksumAsset = if (apk == null || apk.digest != null) null else
            candidates.singleOrNull { it.name == "${apk.name}.sha256" && it.size <= 65536 } ?:
            candidates.singleOrNull { it.name == "SHA256SUMS" && it.size <= 65536 }
        return Release(tag, data.optString("body").take(12000), apk, checksumAsset)
    }

    fun downloadAndVerify(
        context: Context, release: Release, progress: (Int) -> Unit, checkActive: () -> Unit = {},
        onVerifying: () -> Unit = {},
    ): VerifiedApk = traced(DiagnosticEvent.UPDATE_DOWNLOAD, DiagnosticStage.COMPLETE) {
        checkActive()
        val asset = release.apk ?: throw Failure(FailureKind.NOT_READY)
        if (asset.name != UpdatePolicy.publicApkName || asset.size !in 1L..maxApkBytes ||
            !UpdatePolicy.isReleaseAsset(asset.url, release.tag, asset.name))
            throw Failure(FailureKind.NOT_READY)
        val checksum = asset.digest ?: release.checksumAsset?.let {
            UpdatePolicy.parseChecksum(getText(it.url, allowedDownloadHosts, 65536).orEmpty(), asset.name, it.name)
        } ?: throw Failure(FailureKind.NO_CHECKSUM)
        checkActive()
        val folder = File(context.cacheDir, "darkline-updates")
        if (!folder.exists() && !folder.mkdirs()) throw Failure(FailureKind.STORAGE)
        // Do not begin a large download when the device reports insufficient space.
        val usable = folder.usableSpace
        if (usable > 0L && usable < asset.size + 1024L * 1024L) throw Failure(FailureKind.STORAGE)
        folder.listFiles()?.filter { it.isFile && it.name.startsWith("stage-") &&
            System.currentTimeMillis() - it.lastModified() > 3 * 24 * 60 * 60 * 1000L }?.forEach(File::delete)
        val stage = File.createTempFile("stage-", ".apk", folder)
        try {
            val hash = MessageDigest.getInstance("SHA-256")
            open(asset.url, allowedDownloadHosts, userAgent = "DarkLinePhone").use { response ->
                if (response.connection.responseCode != 200) throw httpFailure(response.connection)
                val declared = response.connection.contentLengthLong
                if (declared > maxApkBytes || (declared >= 0 && declared != asset.size))
                    throw Failure(FailureKind.HASH)
                response.connection.inputStream.use { input ->
                    stage.outputStream().buffered().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var received = 0L
                        var lastProgress = -1
                        while (true) {
                            checkActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            received += count
                            if (received > asset.size || received > maxApkBytes) throw Failure(FailureKind.HASH)
                            hash.update(buffer, 0, count)
                            output.write(buffer, 0, count)
                            val percent = (received * 100 / asset.size).toInt()
                            if (percent != lastProgress) { progress(percent); lastProgress = percent }
                        }
                        if (received != asset.size) throw Failure(FailureKind.HASH)
                    }
                }
            }
            checkActive()
            onVerifying()
            traced(DiagnosticEvent.UPDATE_VERIFY, DiagnosticStage.VERIFY) {
                val actual = hex(hash.digest())
                if (!MessageDigest.isEqual(actual.toByteArray(Charsets.US_ASCII), checksum.toByteArray(Charsets.US_ASCII)))
                    throw Failure(FailureKind.HASH)
                validateApk(context, stage, release.tag)
                checkActive()
                VerifiedApk(stage, actual, release.tag)
            }
        } catch (failure: Exception) {
            stage.delete()
            throw failure
        }
    }

    // A saved cache descriptor is only a locator. It never establishes verification.
    // Every restored APK and installer handoff rechecks the complete bytes, package,
    // version, ABI and the signing certificate of the installed app.
    fun restoreVerified(context: Context, fileName: String, sha256: String, tag: String): VerifiedApk {
        if (!UpdateCachePolicy.validDescriptor(fileName, sha256, tag)) throw Failure(FailureKind.PACKAGE)
        val verified = VerifiedApk(File(File(context.cacheDir, "darkline-updates"), fileName), sha256.lowercase(), tag)
        validateVerified(context, verified)
        return verified
    }

    fun installerIntent(context: Context, verified: VerifiedApk): Intent {
        validateVerified(context, verified)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(FileProvider.getUriForFile(context, "${context.packageName}.updates", verified.file), apkMime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    private fun validateVerified(context: Context, verified: VerifiedApk) = traced(DiagnosticEvent.UPDATE_VERIFY, DiagnosticStage.VERIFY) {
        val parent = File(context.cacheDir, "darkline-updates").canonicalFile
        val file = verified.file.canonicalFile
        if (!UpdateCachePolicy.validDescriptor(verified.file.name, verified.sha256, verified.tag) ||
            file.parentFile != parent || file.name != verified.file.name || !file.isFile) throw Failure(FailureKind.PACKAGE)
        try {
            if (file.length() !in 1L..maxApkBytes) throw Failure(FailureKind.HASH)
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered().use { input ->
                val buffer = ByteArray(64 * 1024)
                var received = 0L
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    received += n
                    if (received > maxApkBytes) throw Failure(FailureKind.HASH)
                    digest.update(buffer, 0, n)
                }
            }
            if (!MessageDigest.isEqual(hex(digest.digest()).toByteArray(Charsets.US_ASCII),
                    verified.sha256.lowercase().toByteArray(Charsets.US_ASCII))) throw Failure(FailureKind.HASH)
            validateApk(context, file, verified.tag)
        } catch (failure: Exception) {
            file.delete()
            throw failure
        }
    }

    /** Private stage cleanup; never touch arbitrary names, paths or external storage. */
    fun removeCached(context: Context, verified: VerifiedApk): Boolean {
        val parent = File(context.cacheDir, "darkline-updates").canonicalFile
        val file = verified.file.canonicalFile
        if (!UpdateCachePolicy.validName(verified.file.name) || file.parentFile != parent ||
            file.name != verified.file.name) return false
        return !file.exists() || file.delete()
    }

    /** Called only when the updater owns no active download. */
    fun removeOrphanedStages(context: Context, keepName: String?) {
        val folder = File(context.cacheDir, "darkline-updates").canonicalFile
        folder.listFiles()?.forEach { f ->
            if (f.name != keepName && UpdateCachePolicy.validName(f.name) &&
                f.canonicalFile == f.absoluteFile && f.canonicalFile.parentFile == folder && f.isFile) f.delete()
        }
    }

    private fun validateApk(context: Context, apk: File, tag: String) {
        val pm = context.packageManager
        val incoming = (if (Build.VERSION.SDK_INT >= 33)
            pm.getPackageArchiveInfo(apk.path, PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()))
        else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNING_CERTIFICATES)
        }) ?: throw Failure(FailureKind.PACKAGE)
        val current = packageInfo(context)
        if (incoming.packageName != context.packageName) throw Failure(FailureKind.PACKAGE)
        val expectedVersion = ReleaseVersion.parse(tag) ?: throw Failure(FailureKind.VERSION)
        val currentVersion = ReleaseVersion.parse(current.versionName.orEmpty()) ?: throw Failure(FailureKind.VERSION)
        if (incoming.longVersionCode <= current.longVersionCode || expectedVersion <= currentVersion ||
            ReleaseVersion.parse(incoming.versionName.orEmpty()) != expectedVersion)
            throw Failure(FailureKind.VERSION)
        val old = signatures(current)
        val next = signatures(incoming)
        if (old.isEmpty() || next.isEmpty() || old != next) throw Failure(FailureKind.SIGNER)
        if (!UpdatePolicy.hasCompatibleUniversalNativeCode(apk, Build.SUPPORTED_ABIS.toList()))
            throw Failure(FailureKind.ABI)
    }

    private inline fun <T> traced(event: DiagnosticEvent, stage: DiagnosticStage, block: () -> T): T {
        val trace = DiagnosticRuntime.operation(event)
        trace.mark(DiagnosticStage.REQUEST, DiagnosticOutcome.BEGIN)
        return try {
            block().also { trace.mark(stage, DiagnosticOutcome.OK) }
        } catch (e: java.util.concurrent.CancellationException) {
            trace.mark(stage, DiagnosticOutcome.CANCELLED, DiagnosticReason.USER_CANCELLED)
            throw e
        } catch (e: Exception) {
            val reason = when ((e as? Failure)?.kind) {
                FailureKind.NETWORK, FailureKind.RATE_LIMIT, FailureKind.STORAGE -> DiagnosticReason.IO_FAILED
                FailureKind.NOT_READY -> DiagnosticReason.NOT_AVAILABLE
                FailureKind.NO_CHECKSUM, FailureKind.HASH, FailureKind.PACKAGE, FailureKind.SIGNER -> DiagnosticReason.INTEGRITY_FAILED
                FailureKind.VERSION, FailureKind.ABI -> DiagnosticReason.INCOMPATIBLE
                null -> DiagnosticReason.UNKNOWN
            }
            trace.mark(stage, DiagnosticOutcome.FAILED, reason)
            throw e
        }
    }

    private fun signatures(info: PackageInfo): Set<String> =
        info.signingInfo?.apkContentsSigners?.map {
            hex(MessageDigest.getInstance("SHA-256").digest(it.toByteArray()))
        }?.toSet().orEmpty()

    private fun packageInfo(context: Context): PackageInfo = if (Build.VERSION.SDK_INT >= 33)
        context.packageManager.getPackageInfo(context.packageName,
            PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()))
    else {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
    }

    private fun getText(
        address: String, hosts: Set<String>, limit: Int, allowNotFound: Boolean = false,
    ): String? = open(address, hosts, userAgent = "DarkLinePhone").use { response ->
        val connection = response.connection
        when (connection.responseCode) {
            200 -> connection.inputStream.use { readTextBounded(it, limit) }
            404 -> if (allowNotFound) null else throw Failure(FailureKind.NETWORK)
            else -> throw httpFailure(connection)
        }
    }

    private fun httpFailure(connection: HttpsURLConnection): Failure {
        val status = connection.responseCode
        return Failure(if (status == 429 || (status == 403 &&
            connection.getHeaderField("X-RateLimit-Remaining") == "0")) FailureKind.RATE_LIMIT else FailureKind.NETWORK)
    }

    private class Response(val connection: HttpsURLConnection) : AutoCloseable {
        override fun close() = connection.disconnect()
    }

    private fun open(address: String, hosts: Set<String>, userAgent: String): Response {
        var uri = URI(address)
        repeat(6) {
            if (!UpdatePolicy.isSafeUri(uri, hosts)) throw Failure(FailureKind.NETWORK)
            val connection = (uri.toURL().openConnection() as HttpsURLConnection).apply {
                connectTimeout = 12_000; readTimeout = 20_000; instanceFollowRedirects = false
                setRequestProperty("User-Agent", userAgent)
                setRequestProperty("Accept-Encoding", "identity")
                if (uri.host == "api.github.com") setRequestProperty("Accept", "application/vnd.github+json")
            }
            try {
                if (connection.responseCode !in responseRedirects) return Response(connection)
                val location = connection.getHeaderField("Location") ?: throw Failure(FailureKind.NETWORK)
                uri = uri.resolve(location)
            } catch (failure: Exception) {
                connection.disconnect()
                throw failure
            }
            connection.disconnect()
        }
        throw Failure(FailureKind.NETWORK)
    }

    private fun readTextBounded(input: InputStream, limit: Int): String {
        val out = ByteArrayOutputStream()
        val chunk = ByteArray(8192)
        while (true) {
            val size = input.read(chunk)
            if (size < 0) break
            if (out.size() + size > limit) throw Failure(FailureKind.NETWORK)
            out.write(chunk, 0, size)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") {
        (it.toInt() and 0xff).toString(16).padStart(2, '0')
    }
}
