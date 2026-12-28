// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.update

import java.net.URI
import java.io.File
import java.util.zip.ZipFile

internal data class ReleaseVersion(val major: Int, val minor: Int, val patch: Int) : Comparable<ReleaseVersion> {
    override fun compareTo(other: ReleaseVersion) =
        compareValuesBy(this, other, { it.major }, { it.minor }, { it.patch })

    companion object {
        private val stable = Regex("^[vV]?([0-9]{1,6})\\.([0-9]{1,6})(?:\\.([0-9]{1,6}))?$")
        fun parse(text: String): ReleaseVersion? = stable.matchEntire(text.trim())?.let {
            ReleaseVersion(it.groupValues[1].toInt(), it.groupValues[2].toInt(),
                it.groupValues[3].toIntOrNull() ?: 0)
        }
    }
}

internal object UpdatePolicy {
    const val repository = "DarkLineDIXX/darkline-phone"
    val supportedApkAbis = listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
    const val maxApkBytes = 220L * 1024 * 1024
    internal val sha256 = Regex("^[0-9a-fA-F]{64}$")
    fun apkName(abi: String): String? =
        abi.takeIf { it in supportedApkAbis }?.let { "DarkLine-Phone-$it.apk" }

    fun abiForApkName(name: String): String? =
        supportedApkAbis.firstOrNull { apkName(it) == name }

    // Device order is authoritative. A duplicate exact filename is ambiguous, not a
    // reason to try an incompatible or lower-preference artifact.
    fun selectApkName(supportedAbis: List<String>, candidateNames: Collection<String>): String? {
        for (abi in supportedAbis) {
            val name = apkName(abi) ?: continue
            when (candidateNames.count { it == name }) {
                0 -> continue
                1 -> return name
                else -> return null
            }
        }
        return null
    }

    // Check actual packaged native code independently of the release asset's name.
    // All public APKs are complete standalone APKs for exactly one supported ABI.
    fun hasExactlyNativeAbi(apk: File, expectedAbi: String): Boolean {
        if (expectedAbi !in supportedApkAbis) return false
        return try {
            ZipFile(apk).use { zip ->
                val nativeAbis = mutableSetOf<String>()
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.isDirectory || !entry.name.startsWith("lib/") || !entry.name.endsWith(".so"))
                        continue
                    val parts = entry.name.split('/')
                    if (parts.size != 3 || parts[1].isBlank() || parts[2].isBlank()) return false
                    nativeAbis += parts[1]
                }
                nativeAbis == setOf(expectedAbi)
            }
        } catch (_: Exception) { false }
    }

    fun isReleaseAsset(url: String, tag: String, name: String): Boolean {
        if (name.isEmpty() || name.length > 120 || '/' in name || '\\' in name) return false
        return try {
            val uri = URI(url)
            val base = "/$repository"
            isSafeUri(uri, setOf("github.com")) && uri.query == null &&
                uri.path.startsWith(base, ignoreCase = true) &&
                uri.path.substring(base.length) == "/releases/download/$tag/$name"
        } catch (_: Exception) { false }
    }

    fun isSafeUri(uri: URI, hosts: Set<String>): Boolean =
        uri.scheme.equals("https", ignoreCase = true) && uri.host?.lowercase() in hosts &&
            uri.userInfo == null && uri.fragment == null && (uri.port == -1 || uri.port == 443)

    fun parseChecksum(contents: String, target: String, sourceName: String): String? {
        val lines = contents.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (sourceName == "$target.sha256" && lines.size == 1 && sha256.matches(lines[0]))
            return lines[0].lowercase()
        return lines.mapNotNull { line ->
            val split = line.split(Regex("\\s+"), limit = 2)
            if (split.size == 2 && sha256.matches(split[0]) &&
                split[1].removePrefix("*").removePrefix("./") == target) split[0].lowercase() else null
        }.distinct().singleOrNull()
    }

}
