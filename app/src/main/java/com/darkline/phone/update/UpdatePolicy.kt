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
    const val publicApkName = "DarkLine-Phone.apk"

    // The only supported release asset is one exact universal APK. Never select
    // an alternate or ambiguous APK; fail closed on duplicates.
    fun selectUniversalApkName(candidateNames: Collection<String>): String? =
        candidateNames.filter { it.endsWith(".apk", ignoreCase = true) }
            .singleOrNull()?.takeIf { it == publicApkName }

    // A DEX-only APK is architecture-neutral. If JNI exists, require complete
    // identical library-name coverage for all four advertised ABIs and a device match.
    fun hasCompatibleUniversalNativeCode(apk: File, deviceAbis: List<String>): Boolean {
        if (deviceAbis.isEmpty()) return false
        return try {
            ZipFile(apk).use { zip ->
                val entriesSeen = mutableSetOf<String>()
                val native = mutableMapOf<String, MutableSet<String>>()
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (!entriesSeen.add(entry.name)) return false
                    if (entry.isDirectory) continue
                    if (!entry.name.startsWith("lib/")) {
                        if (entry.name.endsWith(".so", ignoreCase = true)) return false
                        continue
                    }
                    val parts = entry.name.split('/')
                    if (parts.size != 3 || parts[1] !in supportedApkAbis ||
                        !parts[2].matches(Regex("[A-Za-z0-9._-]+\\.so"))) return false
                    native.getOrPut(parts[1]) { mutableSetOf() }.add(parts[2])
                }
                native.isEmpty() || (native.keys == supportedApkAbis.toSet() &&
                    native.values.map { it.toSet() }.distinct().size == 1 &&
                    native.keys.any(deviceAbis::contains))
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
