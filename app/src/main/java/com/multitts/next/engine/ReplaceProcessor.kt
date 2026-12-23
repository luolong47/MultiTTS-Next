package com.multitts.next.engine

import com.florianingerl.util.regex.Matcher
import com.florianingerl.util.regex.Pattern
import com.florianingerl.util.regex.PatternSyntaxException
import com.multitts.next.model.ReplaceGroup
import com.multitts.next.model.ReplaceRule
import kotlinx.coroutines.CancellationException

/**
 * 文本前处理管线：应用已启用的多音字/正则替换规则与基础切句
 */
object ReplaceProcessor {

    const val DEFAULT_SENTENCE_LENGTH = 60
    internal const val MAX_PATTERN_LENGTH = 4000
    internal const val MAX_REPLACEMENT_LENGTH = 4000
    val sentenceLengthRange = 32..256

    private val unspokenText = Regex("[\\s\\p{C}\\p{P}\\p{Z}\\p{S}]*")
    private val sentenceEnds = "。！？.!?…"
    private val pauseEnds = "，、；：,;:—"
    private val closingPunctuation = "”’」』》）】〕)]}\"'"

    fun hasSpeakableText(text: String): Boolean = !unspokenText.matches(text)

    data class Preview(val text: String, val error: String? = null)

    fun rulesForPack(rules: List<ReplaceRule>, packId: String?, groups: List<ReplaceGroup>): List<ReplaceRule> {
        val disabledGroups = groups.filterNot { it.enabled }.mapTo(hashSetOf()) { it.id }
        val active = rules.filter { it.enabled && it.groupId !in disabledGroups }
        val globalKeys = active.filter { it.packId == null }.mapTo(hashSetOf()) { it.pattern to it.isRegex }
        return active.filter {
            it.packId == null || (it.packId == packId && (it.pattern to it.isRegex) !in globalKeys)
        }.sortedWith(ruleOrder)
    }

    internal fun fieldLengthError(pattern: String, replacement: String): String? = when {
        pattern.length > MAX_PATTERN_LENGTH -> "原词 / 正则最多 $MAX_PATTERN_LENGTH 个字符"
        replacement.length > MAX_REPLACEMENT_LENGTH -> "替换内容最多 $MAX_REPLACEMENT_LENGTH 个字符"
        else -> null
    }

    fun validate(pattern: String, replacement: String, isRegex: Boolean): String? =
        guarded("") { compile(pattern, replacement, isRegex); "" }.error

    fun preview(
        text: String,
        pattern: String,
        replacement: String,
        isRegex: Boolean,
        checkCancelled: () -> Unit = {}
    ): Preview = guarded(text) {
        checkCancelled()
        compile(pattern, replacement, isRegex).replace(text, outputLimit(text), checkCancelled)
    }

    fun prepareSentences(
        text: String,
        rules: List<ReplaceRule>,
        maxLen: Int,
        checkCancelled: () -> Unit = {}
    ): List<String> =
        splitSentences(convert(text, rules, checkCancelled, onError = { rule, reason, error ->
            RuntimeLog.failure("Replace", "跳过替换规则", error, "规则「${rule.name.take(200)}」",
                reason = reason, level = "WARN")
        }).text, maxLen)

    fun combinedText(
        text: String,
        rules: List<ReplaceRule>,
        checkCancelled: () -> Unit = {}
    ): Preview = convert(text, rules, checkCancelled)

    private val ruleOrder = compareBy(ReplaceRule::position, ReplaceRule::id)

    private fun convert(
        text: String,
        rules: List<ReplaceRule>,
        checkCancelled: () -> Unit = {},
        onError: ((ReplaceRule, String, Throwable) -> Unit)? = null
    ): Preview {
        checkCancelled()
        val limit = outputLimit(text)
        var current = text
        for (rule in rules.asSequence().filter { it.enabled }.sortedWith(ruleOrder)) {
            checkCancelled()
            val result = guarded(current, onError = { reason, error -> onError?.invoke(rule, reason, error) }) {
                compile(rule.pattern, rule.replacement, rule.isRegex).replace(current, limit, checkCancelled)
            }
            result.error?.let { error ->
                if (onError == null) return Preview(current, "规则「${rule.name.take(200)}」：$error")
            }
            current = result.text
        }
        return Preview(current)
    }

    private fun outputLimit(text: String): Int =
        maxOf(8192L, text.length * 4L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

    private class ReplacementFailure(message: String) : RuntimeException(message)

    private inline fun guarded(
        text: String,
        onError: (String, Throwable) -> Unit = { _, _ -> },
        replace: () -> String
    ): Preview = try {
        Preview(replace())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        val reason = when (e) {
            is ReplacementFailure -> checkNotNull(e.message)
            is PatternSyntaxException -> "正则表达式语法有误：${e.description}"
            is UnsupportedOperationException -> "暂不支持该正则语法"
            is StackOverflowError -> "正则处理过于复杂，已熔断"
            is LinkageError -> "正则引擎加载失败（${e.javaClass.simpleName}）"
            else -> "替换处理失败（${e.javaClass.simpleName}）"
        }
        onError(reason, e)
        Preview(text, reason)
    }

    private fun interface Transformation {
        fun replace(text: String, limit: Int, checkCancelled: () -> Unit): String
    }

    private fun compile(pattern: String, replacement: String, isRegex: Boolean): Transformation {
        fieldLengthError(pattern, replacement)?.let { throw ReplacementFailure(it) }
        if (pattern.isBlank()) throw ReplacementFailure("请输入要替换的文字或正则表达式")
        if (!isRegex) return Transformation { text, limit, checkCancelled ->
            val output = StringBuilder()
            var start = 0
            while (true) {
                checkCancelled()
                val match = text.indexOf(pattern, start)
                if (match < 0) break
                output.appendWithinLimit(text, start, match, limit)
                output.appendWithinLimit(replacement, 0, replacement.length, limit)
                start = match + pattern.length
            }
            if (start == 0) text else output.appendWithinLimit(text, start, text.length, limit).toString()
        }
        // Android's platform Matcher flattens its input into a String for ICU.
        // This engine reads the CharSequence directly, so the budget also applies on devices.
        val regex = compileRegex(pattern)
        val parts = replacementParts(pattern, regex, replacement)
        return Transformation { text, limit, checkCancelled ->
            val input = RegexInput(text, RegexBudget(checkCancelled))
            val matcher = regex.matcher(input)
            val output = StringBuilder()
            var start = 0
            var matched = false
            while (matcher.find()) {
                checkCancelled()
                matched = true
                output.appendWithinLimit(text, start, matcher.start(), limit)
                parts.forEach { it.append(output, text, matcher, limit) }
                start = matcher.end()
            }
            checkCancelled()
            if (!matched) text else output.appendWithinLimit(text, start, text.length, limit).toString()
        }
    }

    private fun compileRegex(pattern: String): Pattern = try {
        Pattern.compile(pattern)
    } catch (e: PatternSyntaxException) {
        // Grapheme escapes previously rejected by the app should still give an unsupported-syntax message.
        if (e.description.contains("unsupported escape sequence") || "\\b{g}" in pattern) {
            throw UnsupportedOperationException(e)
        }
        throw e
    }

    private fun interface ReplacementPart {
        fun append(output: StringBuilder, text: String, matcher: Matcher, limit: Int)
    }

    // Read Java-style references without building an unbounded expanded match or evaluating expressions.
    private fun replacementParts(pattern: String, regex: Pattern, replacement: String): List<ReplacementPart> {
        val parts = mutableListOf<ReplacementPart>()
        val literal = StringBuilder()
        fun flushLiteral() {
            if (literal.isEmpty()) return
            val value = literal.toString()
            parts.add(ReplacementPart { output, _, _, limit -> output.appendWithinLimit(value, 0, value.length, limit) })
            literal.clear()
        }
        fun invalid(reason: String): Nothing = throw ReplacementFailure("正则替换内容无效：$reason")

        val groupCount = regex.matcher("").groupCount()
        val probe by lazy { compileRegex("|$pattern").matcher("").apply { find() } }
        var index = 0
        while (index < replacement.length) {
            when (val char = replacement[index++]) {
                '\\' -> {
                    if (index == replacement.length) invalid("反斜杠后缺少字符")
                    literal.append(replacement[index++])
                }
                '$' -> {
                    flushLiteral()
                    if (index == replacement.length) invalid("缺少捕获组引用")
                    if (replacement[index] == '{') {
                        val end = replacement.indexOf('}', index + 1)
                        if (end < 0) invalid("捕获组引用缺少右花括号")
                        val name = replacement.substring(index + 1, end)
                        try {
                            probe.start(name)
                        } catch (_: IllegalArgumentException) {
                            invalid("找不到捕获组 $name")
                        }
                        parts.add(ReplacementPart { output, text, matcher, limit ->
                            val start = matcher.start(name)
                            if (start >= 0) output.appendWithinLimit(text, start, matcher.end(name), limit)
                        })
                        index = end + 1
                    } else {
                        var number = replacement[index++] - '0'
                        if (number !in 0..minOf(9, groupCount)) invalid("找不到捕获组引用")
                        while (index < replacement.length && replacement[index] in '0'..'9') {
                            val next = number * 10 + (replacement[index] - '0')
                            if (next > groupCount) break
                            number = next
                            index++
                        }
                        val group = number
                        parts.add(ReplacementPart { output, text, matcher, limit ->
                            val start = matcher.start(group)
                            if (start >= 0) output.appendWithinLimit(text, start, matcher.end(group), limit)
                        })
                    }
                }
                else -> literal.append(char)
            }
        }
        flushLiteral()
        return parts
    }

    private fun StringBuilder.appendWithinLimit(text: String, start: Int, end: Int, limit: Int): StringBuilder {
        if (end - start > limit - length) throw ReplacementFailure("替换结果超过 $limit 个字符，已停止扩展")
        return append(text, start, end)
    }

    private class RegexBudget(private val checkCancelled: () -> Unit) {
        private val start = System.nanoTime()
        private var steps = 0

        fun step() {
            if (++steps % 256 != 0) return
            checkCancelled()
            if (steps >= 500_000 || System.nanoTime() - start >= 150_000_000L) {
                throw ReplacementFailure("正则匹配超时或超过步数限制，已熔断")
            }
        }
    }

    private class RegexInput(
        private val text: String,
        private val budget: RegexBudget,
        private val start: Int = 0,
        private val end: Int = text.length
    ) : CharSequence {
        override val length: Int get() = end - start
        override fun get(index: Int): Char {
            budget.step()
            if (index !in 0 until length) throw IndexOutOfBoundsException(index.toString())
            return text[start + index]
        }
        override fun subSequence(startIndex: Int, endIndex: Int): CharSequence {
            if (startIndex < 0 || endIndex > length || startIndex > endIndex) throw IndexOutOfBoundsException()
            budget.step()
            return RegexInput(text, budget, start + startIndex, start + endIndex)
        }

        override fun toString(): String = text.substring(start, end)
    }

    fun splitSentences(text: String, maxLen: Int = DEFAULT_SENTENCE_LENGTH): List<String> {
        val limit = maxLen.coerceIn(sentenceLengthRange)
        val out = mutableListOf<String>()
        for (line in text.lineSequence()) {
            if (!hasSpeakableText(line)) continue
            var start = 0
            while (start < line.length) {
                if (line[start].isWhitespace()) {
                    start++
                    continue
                }
                var end = start
                var sentenceEnd = start
                var pauseEnd = start
                var wordEnd = start
                var length = 0
                while (end < line.length && length < limit) {
                    val previous = end
                    end += Character.charCount(line.codePointAt(end))
                    length++
                    when (val ch = line[previous]) {
                        in sentenceEnds -> sentenceEnd = end
                        in pauseEnds -> pauseEnd = end
                        in closingPunctuation -> {
                            if (sentenceEnd == previous && previous > start) sentenceEnd = end
                            if (pauseEnd == previous && previous > start) pauseEnd = end
                        }
                        else -> if (ch.isWhitespace()) wordEnd = end
                    }
                }
                val split = when {
                    end == line.length -> end
                    sentenceEnd > start -> sentenceEnd
                    pauseEnd > start -> pauseEnd
                    line[end].isWhitespace() -> end
                    wordEnd > start -> wordEnd
                    else -> end
                }
                val segment = line.substring(start, split).trim()
                if (hasSpeakableText(segment)) out.add(segment)
                start = split
            }
        }
        return out
    }
}
