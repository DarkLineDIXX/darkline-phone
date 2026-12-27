package com.darkline.phone.screening

/**
 * SharedPreferences commits publish their new in-memory map even if the disk write returns false.
 * A failed mutation must never activate an imported screening rule. Preserve exact ciphertexts
 * (including absent keys) and restore them under the ScreeningStore lock. If physical rollback
 * fails, the overlay makes future reads in this process use the pre-transaction state.
 *
 * All access is serialized by the caller; this class deliberately has no Android dependencies.
 */
internal class RawPreferenceRollback {
    private val previousValues = mutableMapOf<String, String?>()

    fun read(key: String, rawRead: (String) -> String?): String? =
        if (previousValues.containsKey(key)) previousValues[key] else rawRead(key)

    fun replace(
        replacements: Map<String, String?>,
        rawRead: (String) -> String?,
        rawCommit: (Map<String, String?>) -> Boolean,
    ): Boolean {
        // SharedPreferences writes its whole memory map to disk. Include any unresolved
        // rollback values in a later edit so unrelated writes cannot persist a failed import.
        val desired = previousValues + replacements
        // A failed snapshot read propagates without changing any preferences.
        val before = desired.keys.associateWith { read(it, rawRead) }
        if (tryCommit(desired, rawRead, rawCommit)) {
            desired.keys.forEach(previousValues::remove)
            return true
        }

        // Overlay before attempting rollback: it also covers an implementation that throws
        // before restoring the in-memory map, or a second disk write that cannot succeed.
        previousValues.putAll(before)
        if (tryCommit(before, rawRead, rawCommit)) {
            before.keys.forEach(previousValues::remove)
        }
        return false
    }

    private fun tryCommit(
        values: Map<String, String?>,
        rawRead: (String) -> String?,
        rawCommit: (Map<String, String?>) -> Boolean,
    ): Boolean = try {
        rawCommit(values) && values.all { (key, value) -> rawRead(key) == value }
    } catch (_: RuntimeException) {
        false
    }
}
