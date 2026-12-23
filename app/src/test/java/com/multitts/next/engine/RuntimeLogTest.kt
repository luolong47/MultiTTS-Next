package com.multitts.next.engine

import com.multitts.next.model.LogEntry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.util.Date
import java.util.concurrent.ExecutionException

class RuntimeLogTest {
    @After
    fun clear() = RuntimeLog.clear()

    @Test
    fun wrappedFailureKeepsCauseBeforeLongContextOnJvm() {
        val error = ExecutionException(IllegalStateException(IOException("连接\n  超时")))
        RuntimeLog.failure("ForwardSvc", "HTTP 转发合成失败", error, "文".repeat(600))

        val entry = RuntimeLog.state.value.first()
        assertEquals("ERR", entry.level)
        assertTrue(entry.message.startsWith("HTTP 转发合成失败 [IOException] 连接 超时，"))
        assertTrue(entry.message.endsWith("…(已截断)"))
        assertEquals(500, entry.message.substringBefore("…(已截断)").length)
        assertFalse(entry.message.contains("ExecutionException"))
    }

    @Test
    fun failureWithoutMessagesUsesTheCauseTypeAndAFallback() {
        RuntimeLog.failure("Network", "网络不可用", IllegalStateException().apply { initCause(ConnectException()) })
        assertEquals("网络不可用 [ConnectException] 异常未提供详细原因", RuntimeLog.state.value.first().message)
    }

    @Test
    fun keepsOnlyTheLatest160EntriesInDisplayOrder() {
        repeat(161) { RuntimeLog.append("INFO", "test", "$it") }
        val logs = RuntimeLog.state.value
        assertEquals((160 downTo 1).map(Int::toString), logs.map { it.message })
    }

    @Test
    fun exportAndClipboardLineIncludeTheSameFieldsInDisplayOrder() {
        val recent = LogEntry("08:04:12", "ERR", "Network", "网络不可用")
        val older = LogEntry("08:04:10", "INFO", "PackLoader", "已加载声库")
        val logs = mutableListOf(recent, older)
        val export = formatRuntimeLogExport(logs, Date(0), "0.2.0-alpha", "15", "MuMu")
        logs.clear()

        assertTrue(export.fileName.matches(Regex("multitts-log-\\d{8}-\\d{6}\\.txt")))
        val lines = export.text.lineSequence().toList()
        assertTrue(lines[0].startsWith("MultiTTS 0.2.0-alpha · 导出时间 "))
        assertEquals("Android 15 · MuMu", lines[1])
        assertEquals("日志条数 2", lines[2])
        assertEquals("08:04:12 ERR [Network] 网络不可用", recent.toExportLine())
        assertEquals(listOf(recent.toExportLine(), older.toExportLine()), lines.subList(4, 6))
        assertTrue(formatRuntimeLogExport(emptyList(), Date(0), "0.2.0-alpha", "15", "MuMu").text.contains("日志条数 0"))
    }
}
