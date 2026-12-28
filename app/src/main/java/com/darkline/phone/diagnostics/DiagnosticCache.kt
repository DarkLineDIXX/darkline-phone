// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.diagnostics

import java.io.File
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.UUID

/**
 * Owns only the dedicated private cache directories. No arbitrary file traversal.
 * A single stage is outside the provider's share path; create/clean serialize in
 * this single app process. Hard-kill stages are removed at the next cleanup.
 */
internal object DiagnosticCache {
    const val TTL_MS = 24L * 60 * 60 * 1000
    const val MAX_REPORTS = 5
    const val MAX_ARCHIVE_BYTES = DiagnosticPrivacy.MAX_TEXT_BYTES + DiagnosticPrivacy.MAX_SCREENSHOT_BYTES + 128 * 1024
    private val reportName = Regex("""diag-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\.zip""")
    // 1.1 early builds used File.createTempFile("temp-", ".zip", share).
    private val legacyStage = Regex("""temp--?[0-9]{1,24}\.zip""")
    private const val STAGE_NAME = "pending.zip"

    private data class Folders(val share: File, val staging: File)

    private fun checkedDirectory(parent: File, name: String, create: Boolean): File {
        val file = File(parent, name)
        // Reject symlinked paths and unexpected non-directory entries; never traverse them.
        if (file.canonicalFile != file || (file.exists() && !file.isDirectory))
            throw IOException("Unsafe diagnostic directory")
        if (create && !file.isDirectory && !file.mkdir()) throw IOException("Cannot create diagnostic directory")
        return file
    }

    private fun folders(cacheDir: File, create: Boolean): Folders {
        val cache = cacheDir.canonicalFile
        require(cache.isDirectory)
        val root = checkedDirectory(cache, "darkline-diagnostics", create)
        return Folders(checkedDirectory(root, "share", create), checkedDirectory(root, "staging", create))
    }

    private fun listed(folder: File): List<File> {
        if (!folder.exists()) return emptyList()
        if (!folder.isDirectory || folder.canonicalFile != folder) throw IOException("Unsafe diagnostic directory")
        val entries = folder.listFiles() ?: throw IOException("Cannot list diagnostic directory")
        return entries.map { file ->
            if (file.canonicalFile != File(folder, file.name) || !file.isFile)
                throw IOException("Unexpected diagnostic cache entry")
            file
        }
    }

    private fun deleteChecked(file: File, delete: (File) -> Boolean) {
        // The result of delete() is advisory. Refuse if the entry remains, even if a
        // broken implementation returned true. Caller has already validated the path.
        delete(file)
        if (file.exists()) throw IOException("Cannot clear diagnostic cache")
    }

    /**
     * Remove all abandoned stages immediately, and enforce count/size before
     * admitting another ZIP. Any unexpected entry or failed required deletion
     * blocks creation rather than silently growing cache. With reserveOne, at
     * most four final ZIPs remain, leaving room for the one bounded stage.
     */
    @Synchronized
    fun clean(
        cacheDir: File,
        now: Long = System.currentTimeMillis(),
        reserveOne: Boolean = false,
        delete: (File) -> Boolean = { it.delete() },
    ) {
        val paths = folders(cacheDir, create = false)
        val shareEntries = listed(paths.share)
        val stagedEntries = listed(paths.staging)
        // Inspect all entries before deleting anything, protecting unexpected files.
        if (shareEntries.any { !reportName.matches(it.name) && !legacyStage.matches(it.name) } ||
            stagedEntries.any { it.name != STAGE_NAME }) throw IOException("Unexpected diagnostic cache name")
        stagedEntries.forEach { deleteChecked(it, delete) }
        shareEntries.filter { legacyStage.matches(it.name) }.forEach { deleteChecked(it, delete) }
        val finals = shareEntries.filter { reportName.matches(it.name) }
        val expiredOrOversize = finals.filter {
            it.lastModified() <= 0L || it.lastModified() > now || now - it.lastModified() > TTL_MS ||
                it.length() !in 1L..MAX_ARCHIVE_BYTES.toLong()
        }
        expiredOrOversize.forEach { deleteChecked(it, delete) }
        val limit = if (reserveOne) MAX_REPORTS - 1 else MAX_REPORTS
        finals.filterNot { it in expiredOrOversize }.sortedByDescending { it.lastModified() }
            .drop(limit).forEach { deleteChecked(it, delete) }

        val remaining = listed(paths.share)
        if (listed(paths.staging).isNotEmpty() || remaining.size > limit ||
            remaining.any { !reportName.matches(it.name) || it.length() !in 1L..MAX_ARCHIVE_BYTES.toLong() } ||
            remaining.sumOf { it.length() } > limit.toLong() * MAX_ARCHIVE_BYTES)
            throw IOException("Diagnostic cache cap not satisfied")
    }

    /** Stage output has a hard byte bound even if compression grows unexpectedly. */
    @Synchronized
    fun create(
        cacheDir: File,
        now: Long = System.currentTimeMillis(),
        delete: (File) -> Boolean = { it.delete() },
        write: (OutputStream) -> Unit,
    ): File {
        clean(cacheDir, now, reserveOne = true, delete = delete)
        val paths = folders(cacheDir, create = true)
        val stage = File(paths.staging, STAGE_NAME)
        if (stage.canonicalFile != stage || !stage.createNewFile())
            throw IOException("Cannot create private diagnostic stage")
        val result = File(paths.share, "diag-" + UUID.randomUUID().toString() + ".zip")
        try {
            LimitedOutput(stage.outputStream().buffered(), MAX_ARCHIVE_BYTES.toLong()).use(write)
            if (stage.length() !in 1L..MAX_ARCHIVE_BYTES.toLong()) throw IOException("Invalid diagnostic archive size")
            if (result.canonicalFile != result || result.exists() || !stage.renameTo(result))
                throw IOException("Cannot finalize report")
            return validateReport(cacheDir, result)
        } finally {
            if (stage.exists()) deleteChecked(stage, delete)
        }
    }

    /** Only finalized regular files below the dedicated share directory. */
    fun validateReport(cacheDir: File, file: File): File {
        val share = folders(cacheDir, create = false).share
        val direct = File(share, file.name)
        if (file.absoluteFile != direct || file.canonicalFile != direct ||
            !reportName.matches(file.name) || !file.isFile ||
            file.length() !in 1L..MAX_ARCHIVE_BYTES.toLong()) throw IOException("Invalid diagnostic report file")
        return file
    }

    private class LimitedOutput(output: OutputStream, private val max: Long) : FilterOutputStream(output) {
        private var count = 0L
        private fun reserve(bytes: Int) {
            if (bytes < 0 || max - count < bytes) throw IOException("Diagnostic archive too large")
        }
        override fun write(value: Int) {
            reserve(1)
            out.write(value)
            count++
        }
        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            require(offset >= 0 && length >= 0 && offset <= bytes.size - length)
            reserve(length)
            out.write(bytes, offset, length)
            count += length
        }
    }
}
