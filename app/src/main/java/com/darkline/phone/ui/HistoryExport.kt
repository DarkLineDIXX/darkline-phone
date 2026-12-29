// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import android.Manifest
import android.content.Context
import android.net.Uri
import org.json.JSONObject
import java.util.Locale

internal enum class ExportFormat { CSV, JSON }

internal enum class HistoryExportField(val column: String) {
    ID("id"), NUMBER("number"), TIMESTAMP("timestamp_ms"), DIRECTION("direction"),
    DURATION("duration_seconds"), LINE("sim"), REGION("call_region");

    fun value(row: HistoryEvent, accountLabels: Map<String, String>): Any? = when (this) {
        ID -> row.id
        NUMBER -> row.number
        TIMESTAMP -> row.timestamp
        DIRECTION -> row.kind.name.lowercase(Locale.ROOT)
        DURATION -> row.durationSeconds
        LINE -> row.accountId?.let(accountLabels::get) // Never export an opaque SIM account ID.
        REGION -> row.regionIso.takeIf { row.number != null }
    }
}

internal data class HistoryExportPreview(val rowCount: Int, val fields: List<HistoryExportField>)

internal fun historyExportPreview(events: List<HistoryEvent>, fields: Set<HistoryExportField>): HistoryExportPreview =
    HistoryExportPreview(events.size, HistoryExportField.entries.filter { it in fields })

/** Export the explicitly selected immutable snapshot and columns. The caller chooses a
 * destination in the system file picker; no automatic sharing or network is performed here.
 * A revoked call-log permission prevents any further private rows from being written. */
internal fun Context.writeHistory(
    file: Uri,
    format: ExportFormat,
    events: List<HistoryEvent>,
    accountLabels: Map<String, String>,
    fields: Set<HistoryExportField> = HistoryExportField.entries.toSet(),
): Boolean = runCatching {
    val columns = HistoryExportField.entries.filter { it in fields }
    if (columns.isEmpty() || !hasGrant(Manifest.permission.READ_CALL_LOG)) return false
    val stream = contentResolver.openOutputStream(file, "wt") ?: return false
    stream.bufferedWriter(Charsets.UTF_8).use { writer ->
        when (format) {
            ExportFormat.CSV -> {
                writer.appendLine(columns.joinToString(",") { it.column })
                for (row in events) {
                    check(hasGrant(Manifest.permission.READ_CALL_LOG)) { "Call log access revoked" }
                    val values = columns.map { it.value(row, accountLabels)?.toString().orEmpty() }
                    writer.appendLine(values.joinToString(",", transform = ::csvField))
                }
            }
            ExportFormat.JSON -> {
                writer.append("[\n")
                events.forEachIndexed { i, row ->
                    check(hasGrant(Manifest.permission.READ_CALL_LOG)) { "Call log access revoked" }
                    if (i != 0) writer.append(",\n")
                    val obj = JSONObject()
                    columns.forEach { obj.put(it.column, it.value(row, accountLabels) ?: JSONObject.NULL) }
                    writer.append(obj.toString())
                }
                writer.append("\n]\n")
            }
        }
        check(hasGrant(Manifest.permission.READ_CALL_LOG)) { "Call log access revoked" }
    }
    true
}.getOrDefault(false)
