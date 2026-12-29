// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.update

/** Treat persisted APK metadata as untrusted. It only identifies an app-private staging file. */
internal object UpdateCachePolicy {
    private val stageName = Regex("^stage-[A-Za-z0-9_-]{1,96}\\.apk$")
    fun validName(name: String): Boolean = stageName.matches(name)
    fun validDescriptor(name: String, hash: String, tag: String): Boolean =
        validName(name) && UpdatePolicy.sha256.matches(hash) && ReleaseVersion.parse(tag) != null
}
