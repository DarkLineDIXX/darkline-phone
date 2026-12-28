// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.data

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore

/** Compatibility cleanup only. No account loading, connection, export, or automatic deletion. */
internal object LegacySipCredentials {
    private const val alias = "darkline.sip.profile.v1"
    private fun base(context: Context) = File(context.noBackupFilesDir, "sip-profile.v1")
    private fun files(context: Context) = base(context).let { file ->
        listOf(file, File(file.path + ".new"), File(file.path + ".bak"))
    }
    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    /** Checks only presence of old ciphertext files/key alias, never credential contents. */
    fun hasSavedProfile(context: Context): Boolean =
        files(context).any(File::exists) || runCatching { store().containsAlias(alias) }.getOrDefault(false)

    /** Call only after explicit destructive user confirmation. Returns false on incomplete cleanup. */
    @Synchronized
    fun forget(context: Context): Boolean = runCatching {
        val keyStore = store()
        if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias)
        AtomicFile(base(context)).delete()
        files(context).forEach { if (it.exists()) it.delete() }
        !keyStore.containsAlias(alias) && files(context).none(File::exists)
    }.getOrDefault(false)
}
