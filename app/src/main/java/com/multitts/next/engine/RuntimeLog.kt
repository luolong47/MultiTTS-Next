package com.multitts.next.engine

import android.util.Log
import com.multitts.next.model.LogEntry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.UnknownHostException
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.IdentityHashMap
import java.util.Locale

internal object RuntimeLog {
    private const val CAPACITY = 160
    private const val TEXT_PREVIEW_LENGTH = 50
    private const val REASON_LENGTH = 200
    private val whitespace = Regex("[\\p{Z}\\s\\p{Cc}]+")
    private val buffer = ArrayDeque<LogEntry>(CAPACITY)
    private val entries = MutableStateFlow<List<LogEntry>>(emptyList())
    val state = entries.asStateFlow()

    fun textPreview(text: String): String {
        val line = whitespace.replace(text, " ").trim()
        val preview = if (line.codePointCount(0, line.length) > TEXT_PREVIEW_LENGTH) {
            line.substring(0, line.offsetByCodePoints(0, TEXT_PREVIEW_LENGTH)) + "…"
        } else line
        return "文本「$preview」"
    }

    fun failure(
        tag: String,
        scenario: String,
        error: Throwable,
        context: String? = null,
        reason: String? = null,
        level: String = "ERR",
        upstreamStatus: Int? = null,
        includeErrorDetails: Boolean = true
    ) {
        val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
        val causes = generateSequence(error) { it.cause }.takeWhile { seen.add(it) }.toList()
        val diagnostic = causes.lastOrNull { !it.message.isNullOrBlank() } ?: causes.last()
        val type = diagnostic.javaClass.simpleName.ifBlank { diagnostic.javaClass.name }
        val detail = reason ?: diagnostic.message.takeIf { includeErrorDetails }.orEmpty()
        val cause = whitespace.replace(detail, " ").trim()
        val shortCause = when {
            cause.isEmpty() -> "异常未提供详细原因"
            cause.length > REASON_LENGTH -> cause.take(REASON_LENGTH) + "…"
            else -> cause
        }
        val status = upstreamStatus?.let { " HTTP $it" }.orEmpty()
        val message = "$scenario [$type]$status $shortCause" + (context?.let { "，$it" } ?: "")
        append(level, tag, message)
        try {
            if (includeErrorDetails) Log.e(tag, message, error) else Log.e(tag, message)
            // Android suppresses the throwable when the cause chain contains UnknownHostException.
            if (includeErrorDetails && causes.any { it is UnknownHostException }) {
                error.stackTraceToString().lineSequence().forEach { Log.e(tag, it) }
            }
        } catch (e: RuntimeException) {
            if (e.message?.contains("Method e in android.util.Log not mocked") != true) throw e
        }
    }

    @Synchronized
    fun append(level: String, tag: String, message: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        val safeMessage = if (message.length > 500) message.take(500) + "…(已截断)" else message
        if (buffer.size == CAPACITY) buffer.removeLast()
        buffer.addFirst(LogEntry(time, level, tag, safeMessage))
        entries.value = buffer.toList()
    }

    @Synchronized
    fun clear() {
        buffer.clear()
        entries.value = emptyList()
    }
}
