package com.multitts.next.data

import com.multitts.next.engine.ReplaceProcessor
import com.multitts.next.engine.RuntimeLog
import com.multitts.next.model.ReplaceRule
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplacePatternTest {
    @Test(timeout = 2_000)
    fun stopsCatastrophicBacktrackingAndChecksCancellationInsideMatcher() {
        val input = "a".repeat(3000)
        val result = ReplaceProcessor.preview(input, "(a+)+b", "", true)
        assertEquals(input, result.text)
        assertEquals("正则匹配超时或超过步数限制，已熔断", result.error)

        var checks = 0
        assertThrows(CancellationException::class.java) {
            ReplaceProcessor.preview(input, "(a+)+b", "", true) {
                if (++checks >= 3) throw CancellationException()
            }
        }
    }

    @Test(timeout = 2_000)
    fun stopsWhenTheTimeBudgetExpiresBeforeTheStepLimit() {
        val input = "a".repeat(500)
        var checks = 0
        val result = ReplaceProcessor.preview(input, "a+", "b", true) {
            if (++checks == 2) Thread.sleep(175)
        }
        assertEquals(input, result.text)
        assertEquals("正则匹配超时或超过步数限制，已熔断", result.error)
    }

    @Test
    fun boundsCumulativeAndSingleMatchExpansionBeforeAppending() {
        val rules = listOf(
            ReplaceRule("first", "扩展一", "a", "b".repeat(3000), position = 1),
            ReplaceRule("second", "扩展二", "b", "ccccc", position = 2)
        )
        val combined = ReplaceProcessor.combinedText("a", rules)
        assertEquals(3000, combined.text.length)
        assertTrue(combined.error.orEmpty().contains("8192"))
        val input = "a".repeat(2000)
        val captures = ReplaceProcessor.preview(input, "(a+)", "$1".repeat(1000), true)
        assertEquals(input, captures.text)
        assertTrue(captures.error.orEmpty().contains("8192"))
        val largeInput = "中".repeat(3000)
        assertEquals(12000, ReplaceProcessor.preview(largeInput, "中", "国".repeat(4), false).text.length)
        assertTrue(ReplaceProcessor.preview(largeInput, "中", "国".repeat(5), false).error.orEmpty().contains("12000"))
    }

    @Test
    fun preservesJavaCaptureReplacementSemantics() {
        assertEquals("x2", ReplaceProcessor.preview("x", "(x)", "$12", true).text)
        assertEquals("x", ReplaceProcessor.preview("x", "(?<optional>z)?(x)", "${'$'}{optional}$2", true).text)
        assertEquals("a|b|c", ReplaceProcessor.preview("abc", "(?=b|c)", "|", true).text)
    }

    @Test
    fun runtimeLogsInvalidRulesAndKeepsReading() {
        RuntimeLog.clear()
        try {
            val rules = listOf(
                ReplaceRule("bad", "错误的正则", "[", "X", isRegex = true),
                ReplaceRule("good", "有效规则", "甲", "乙", position = 1)
            )
            assertEquals(listOf("乙"), ReplaceProcessor.prepareSentences("甲", rules, 60))
            assertTrue(RuntimeLog.state.value.any { it.message.contains("错误的正则") && it.message.contains("语法") })
        } finally {
            RuntimeLog.clear()
        }
    }

    @Test
    fun unsupportedSyntaxReportsErrorsAndSkipsRulesWhileReading() {
        RuntimeLog.clear()
        try {
            val patterns = listOf("\\X", "\\b{g}")
            val rules = patterns.mapIndexed { index, pattern ->
                assertEquals("暂不支持该正则语法", ReplaceProcessor.validate(pattern, "", true))
                val preview = ReplaceProcessor.preview("甲", pattern, "", true)
                assertEquals("甲", preview.text)
                assertEquals("暂不支持该正则语法", preview.error)
                ReplaceRule("unsupported-$index", pattern, pattern, "", isRegex = true, position = index.toLong())
            } + ReplaceRule("good", "有效规则", "甲", "乙", position = 2)
            assertTrue(ReplaceProcessor.combinedText("甲", rules).error.orEmpty().contains("暂不支持"))
            assertEquals(listOf("乙"), ReplaceProcessor.prepareSentences("甲", rules, 60))
            assertEquals(2, RuntimeLog.state.value.count { it.message.contains("暂不支持该正则语法") })
        } finally {
            RuntimeLog.clear()
        }
    }

    @Test
    fun unexpectedRuntimeFailureIsContainedWhileCancellationEscapes() {
        val result = ReplaceProcessor.preview("甲", "甲", "乙", true) { error("matcher failure") }
        assertEquals("甲", result.text)
        assertEquals("替换处理失败（IllegalStateException）", result.error)
        assertThrows(CancellationException::class.java) {
            ReplaceProcessor.preview("甲", "甲", "乙", true) { throw CancellationException() }
        }
    }

    @Test
    fun containsLinkageAndOtherErrorsInPreview() {
        val linkage = ReplaceProcessor.preview("甲", "甲", "乙", true) { throw ExceptionInInitializerError() }
        assertEquals("甲", linkage.text)
        assertTrue(linkage.error.orEmpty().contains("正则引擎加载失败"))

        val other = ReplaceProcessor.preview("甲", "甲", "乙", true) { throw AssertionError("matcher failure") }
        assertEquals("甲", other.text)
        assertEquals("替换处理失败（AssertionError）", other.error)
    }

    @Test
    fun rejectsInvalidRegex() {
        assertTrue(ReplaceProcessor.validate("[abc", "", true)!!.startsWith("正则表达式语法有误："))
    }

    @Test
    fun acceptsValidRegexAndLiteralPattern() {
        assertNull(ReplaceProcessor.validate("[abc]+", "", true))
        assertNull(ReplaceProcessor.validate("[abc", "$", false))
    }

    @Test
    fun rejectsInvalidReplacementsEvenWhenTestTextDoesNotMatch() {
        for (replacement in listOf("$9", "$", "\\", "\${missing}")) {
            val preview = ReplaceProcessor.preview("没有匹配", "([A-Z]+)", replacement, true)
            assertTrue(replacement, preview.error!!.startsWith("正则替换内容无效："))
        }
        assertEquals("<A>", ReplaceProcessor.preview("A", "(?<letter>A)", "<\${letter}>", true).text)
        assertEquals("$", ReplaceProcessor.preview("A", "A", "\\$", true).text)
    }

    @Test
    fun everyTemplateChangesItsExample() {
        ReplaceTemplates.all.forEach { (draft, sample) ->
            val preview = ReplaceProcessor.preview(sample, draft.pattern, draft.replacement, draft.isRegex)
            assertNull(draft.name, preview.error)
            assertTrue(draft.name, preview.text != sample)
        }
    }
}
