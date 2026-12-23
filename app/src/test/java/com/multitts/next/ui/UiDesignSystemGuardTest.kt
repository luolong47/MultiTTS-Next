package com.multitts.next.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UiDesignSystemGuardTest {
    private data class Rule(val pattern: Regex, val suggestion: String)

    private val rules = listOf(
        Rule(Regex("""\bColor\s*\.\s*White\b"""), "从 LocalFintechColors.current 读取语义色 Token"),
        Rule(Regex("""\.\s*isDark\b"""), "从 LocalFintechColors.current 读取语义色 Token"),
        Rule(Regex("""\bColor\s*\(\s*0[xX][0-9a-fA-F]"""), "从 LocalFintechColors.current 读取语义色 Token"),
        Rule(
            Regex("""\b(?:scale[XY]?|pressedScale)\s*=(?!=)\s*(?!\+?\s*1(?:\.0+)?[fF]\b)[+-]?\s*(?:[0-9][0-9_]*(?:\.[0-9_]+)?|\.[0-9_]+)(?:[eE][+-]?[0-9_]+)?[fF]\b|\bscale\s*\(\s*(?!\+?\s*1(?:\.0+)?[fF]\b)[+-]?\s*(?:[0-9]+(?:\.[0-9]+)?|\.[0-9]+)[fF]\b"""),
            "尺寸使用 ControlSize 离散档位，按压动效使用 FintechMotion"
        )
    )
    private val controlRules = listOf(
        Rule(call("OutlinedTextField"), "使用 FintechTextField"),
        Rule(call("DropdownMenu"), "使用 ActionMenu"),
        Rule(call("Slider"), "使用 FintechSlider"),
        Rule(call("Checkbox"), "使用 FintechCheckbox"),
        Rule(call("Button|TextButton"), "使用 FintechButton 并选择相应样式")
    )
    private val wrapperFiles = setOf(
        "components/FintechControls.kt", // FintechTextField、FintechSlider、FintechCheckbox、FintechButton
        "components/FintechTextField.kt", "components/FintechSlider.kt",
        "components/FintechCheckbox.kt", "components/FintechButton.kt"
    )
    private val trivia = Regex("""(?m)^[ \t]*import[ \t]+[\w.`*]+|//[^\r\n]*|/\*[\s\S]*?\*/|"{3}[\s\S]*?"{3}|"(?:\\.|[^"\\\r\n])*"|'(?:\\.|[^'\\\r\n])'""")
    private val colorRead = Regex("""\bLocalFintechColors\s*\.\s*current\b""")

    @Test
    fun uiSourcesFollowDesignSystem() {
        val ui = findUiSource()
        val violations = ui.walkTopDown().onEnter { it != ui.resolve("theme") }
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.relativeTo(ui).invariantSeparatorsPath }
            .flatMap { file ->
                sourceViolations(file.relativeTo(ui).invariantSeparatorsPath, file.readText(Charsets.UTF_8))
            }
            .toList()
        assertTrue(violations.joinToString("\n", prefix = "UI 设计系统违规：\n"), violations.isEmpty())
    }

    @Test
    fun allowsLocalUnitsAndAnimationButRequiresColorControlAndScaleTokens() {
        val source = """
            val caption = 16.sp
            val gutter = 12.dp
            val snap = spring()
            val fade = tween<Float>(100)
            val color = Color(0xff112233)
            val white = Color.White
            val tone = if (palette?.isDark == true) dark else light
            Button(onClick = {})
            Modifier.scale(0.92f)
        """.trimIndent()

        assertEquals(5, sourceViolations("screens/Probe.kt", source).size)
        assertEquals(4, sourceViolations("components/FintechControls.kt", source).size)
        assertEquals(0, sourceViolations("theme/Probe.kt", source).size)
    }

    private fun sourceViolations(path: String, source: String): List<String> {
        if (path.startsWith("theme/")) return emptyList()
        val violations = mutableListOf<String>()
        val code = trivia.replace(source) { match ->
            match.value.map { if (it == '\n' || it == '\r') it else ' ' }.joinToString("")
        }
        fun report(offset: Int, suggestion: String) {
            val line = lineAt(code, offset)
            violations += "app/src/main/java/com/multitts/next/ui/$path:$line：$suggestion"
        }

        val applicableRules = if (path in wrapperFiles) rules else rules + controlRules
        for (rule in applicableRules) {
            rule.pattern.findAll(code).forEach { report(it.range.first, rule.suggestion) }
        }
        if (path == "MultiTtsApp.kt") checkRootThemeScope(code, ::report)
        return violations
    }

    private fun findUiSource(): File {
        val relative = "src/main/java/com/multitts/next/ui"
        val workingDirectory = File(System.getProperty("user.dir") ?: ".").absoluteFile
        return generateSequence(workingDirectory) { it.parentFile }
            .flatMap { root -> sequenceOf(root.resolve(relative), root.resolve("app/$relative"), root.resolve("MultiTTS-Next/app/$relative")) }
            .firstOrNull { it.resolve("MultiTtsApp.kt").isFile }
            ?: error("找不到 app/$relative，请从 MultiTTS 工作区运行 JVM 单测")
    }

    private fun checkRootThemeScope(code: String, report: (Int, String) -> Unit) {
        val signature = Regex("""\bfun\s+MultiTtsApp\s*\(""").find(code)
            ?: error("找不到 MultiTtsApp 根入口，请更新主题作用域门禁")
        val parameters = delimited(code, signature.range.last)
        val body = delimited(code, code.indexOf('{', parameters.last + 1))
        val themeScopes = call("MultiTtsTheme").findAll(code, body.first + 1)
            .takeWhile { it.range.first < body.last }
            .mapNotNull { call ->
                val args = delimited(code, call.range.last)
                val lambda = (args.last + 1 until body.last).firstOrNull { !code[it].isWhitespace() }
                lambda?.takeIf { code[it] == '{' }?.let { delimited(code, it) }
            }.toList()

        colorRead.findAll(code, parameters.first).takeWhile { it.range.first < body.last }.forEach { read ->
            if (themeScopes.none { read.range.first in it }) {
                report(read.range.first, "将 LocalFintechColors.current 移入 MultiTtsTheme 内容作用域")
            }
        }
    }

    private fun delimited(code: String, start: Int): IntRange {
        val open = code.getOrNull(start) ?: error("找不到 MultiTtsApp 的主题作用域边界")
        val close = if (open == '(') ')' else '}'
        var depth = 0
        for (index in start until code.length) {
            when (code[index]) {
                open -> depth++
                close -> if (--depth == 0) return start..index
            }
        }
        error("找不到 MultiTtsApp 的主题作用域边界")
    }

    private fun lineAt(code: String, offset: Int): Int = 1 + (0 until offset).count { code[it] == '\n' }

    private fun call(name: String) = Regex("""\b(?:$name)\s*\(""")
}
