package com.multitts.next.engine

import com.multitts.next.model.LogEntry
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal data class RuntimeLogExport(val fileName: String, val text: String)

internal fun LogEntry.toExportLine(): String = "$time $level [$tag] $message"

internal fun formatRuntimeLogExport(
    logs: List<LogEntry>,
    exportedAt: Date,
    appVersion: String,
    androidVersion: String,
    model: String
): RuntimeLogExport {
    val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(exportedAt)
    val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.ROOT).format(exportedAt)
    val text = buildString {
        appendLine("MultiTTS $appVersion · 导出时间 $time")
        appendLine("Android $androidVersion · $model")
        appendLine("日志条数 ${logs.size}")
        appendLine()
        logs.forEach { appendLine(it.toExportLine()) }
    }
    return RuntimeLogExport("multitts-log-$stamp.txt", text)
}
