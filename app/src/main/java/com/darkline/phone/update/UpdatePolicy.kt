// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.update

import java.net.URI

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
    internal val sha256 = Regex("^[0-9a-fA-F]{64}$")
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
