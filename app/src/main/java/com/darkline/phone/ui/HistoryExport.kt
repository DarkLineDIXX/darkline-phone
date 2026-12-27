// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import android.content.Context
import android.net.Uri
import org.json.JSONObject

internal enum class ExportFormat { CSV, JSON }

private val columns = listOf("id", "number", "timestamp_ms", "direction", "duration_seconds", "sim", "call_region")

internal fun Context.writeHistory(
    file: Uri,
    format: ExportFormat,
    events: List<HistoryEvent>,
    accountLabels: Map<String, String>,
): Boolean = runCatching {
    val stream = contentResolver.openOutputStream(file, "wt") ?: return false
    stream.bufferedWriter(Charsets.UTF_8).use { writer ->
        when (format) {
            ExportFormat.CSV -> {
                writer.appendLine(columns.joinToString(","))
                for (row in events) {
                    val fields = listOf(
                        row.id.toString(),
                        row.number.orEmpty(),
                        row.timestamp.toString(),
                        row.kind.name.lowercase(java.util.Locale.ROOT),
                        row.durationSeconds.toString(),
                        row.accountId?.let(accountLabels::get).orEmpty(),
                        row.regionIso.orEmpty(),
                    )
                    writer.appendLine(fields.joinToString(",", transform = ::csvField))
                }
            }
            ExportFormat.JSON -> {
                writer.append("[\n")
                events.forEachIndexed { i, row ->
                    if (i != 0) writer.append(",\n")
                    writer.append(
                        JSONObject()
                            .put("id", row.id)
                            .put("number", row.number ?: JSONObject.NULL)
                            .put("timestamp_ms", row.timestamp)
                            .put("direction", row.kind.name.lowercase(java.util.Locale.ROOT))
                            .put("duration_seconds", row.durationSeconds)
                            .put("sim", row.accountId?.let(accountLabels::get) ?: JSONObject.NULL)
                            .put("call_region", row.regionIso ?: JSONObject.NULL)
                            .toString(),
                    )
                }
                writer.append("\n]\n")
            }
        }
    }
    true
}.getOrDefault(false)

internal fun csvField(value: String): String {
    // A text cell must not turn untrusted provider text into a spreadsheet formula.
    val safe = if (value.dropWhile(Char::isWhitespace).firstOrNull() in setOf('=', '+', '-', '@')) "'$value" else value
    return "\"" + safe.replace("\"", "\"\"") + "\""
}
