
package com.multitts.next.engine

import com.multitts.next.model.ReplaceRuleDraft
import com.multitts.next.model.ReplaceGroup
import com.multitts.next.model.ReplaceRule
import org.yaml.snakeyaml.DumperOptions
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.inspector.TagInspector
import org.yaml.snakeyaml.nodes.MappingNode
import org.yaml.snakeyaml.nodes.Node
import org.yaml.snakeyaml.nodes.ScalarNode
import org.yaml.snakeyaml.nodes.SequenceNode
import org.yaml.snakeyaml.nodes.Tag
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal object LegacyReplacementTranslator {
    private const val YAML_NAME = "replaces.yaml"
    private const val MAX_YAML_SIZE = 8 * 1024 * 1024
    private val configTag = Tag("tag:yaml.org,2002:org.nobody.multitts.tts.replace.ReplaceConfig")
    private val ruleTag = Tag("tag:yaml.org,2002:org.nobody.multitts.tts.replace.ReplaceRule")

    fun parseYaml(text: String, checkCancelled: () -> Unit = {}): List<ReplaceRuleDraft> {
        val options = LoaderOptions().apply {
            codePointLimit = MAX_YAML_SIZE
            tagInspector = TagInspector { it == configTag || it == ruleTag }
        }
        // Compose nodes only, so the legacy tag never causes Java object construction.
        val root = Yaml(options).compose(text.reader().checkingCancellation(checkCancelled)) ?: return emptyList()
        val entries = when (root) {
            is SequenceNode -> root
            is MappingNode -> {
                val fields = root.fields()
                require("replaces" in fields) { "YAML 中找不到 replaces 列表" }
                val replaces = fields.getValue("replaces")
                if (replaces.tag == Tag.NULL) return emptyList()
                requireNotNull(replaces as? SequenceNode) { "replaces 必须是规则列表" }
            }
            else -> error("无法识别替换规则 YAML")
        }
        return entries.value.mapIndexed { index, entry ->
            checkCancelled()
            val fields = requireNotNull(entry as? MappingNode) { "第 ${index + 1} 条规则格式错误" }.fields()
            val legacyNameValue = "source" !in fields && "target" !in fields && "value" in fields
            val pattern = fields.scalar(if (legacyNameValue) "name" else "source")
                ?: error("第 ${index + 1} 条规则缺少原词或正则表达式")
            ReplaceRuleDraft(
                name = fields.scalar("name")?.takeIf { it.isNotBlank() }
                    ?.take(ReplaceRuleDraft.MAX_NAME_LENGTH)
                    ?: pattern.trim().take(ReplaceRuleDraft.MAX_NAME_LENGTH).ifEmpty { "替换规则 ${index + 1}" },
                pattern = pattern,
                replacement = fields.scalar(if (legacyNameValue) "value" else "target").orEmpty(),
                isRegex = fields.scalar("regex").isYamlTrue(),
                groupName = fields.scalar("group").orEmpty().ifEmpty { ReplaceGroup.UNGROUPED_NAME },
                enabled = when {
                    "activate" !in fields -> true
                    fields.scalar("activate").isYamlTrue() -> true
                    fields.scalar("activate").isYamlFalse() -> false
                    else -> error("第 ${index + 1} 条规则的 activate 必须是布尔值")
                }
            )
        }
    }

    fun read(input: InputStream, cacheDir: File? = null): List<ReplaceRuleDraft> = input.buffered().use { stream ->
        if (ZipEntryUtils.hasZipHeader(stream)) readZip(stream, cacheDir) else readYaml(stream)
    }

    fun readYaml(input: InputStream, checkCancelled: () -> Unit = {}): List<ReplaceRuleDraft> {
        val bytes = ByteArrayOutputStream()
        ZipEntryUtils.copyBounded(input, bytes, MAX_YAML_SIZE.toLong(), "替换规则 YAML 超出大小限制", checkCancelled = checkCancelled)
        return parseYaml(decodeUtf8(bytes.toByteArray()), checkCancelled)
    }

    private fun readZip(input: InputStream, cacheDir: File?): List<ReplaceRuleDraft> =
        ZipEntryUtils.readYamlEntries(input, cacheDir, YAML_NAME, MAX_YAML_SIZE.toLong(), multiple = true)
            .entries.sortedWith(compareBy({ it.key.count { ch -> ch == '/' } }, { it.key }))
            .flatMap { parseYaml(decodeUtf8(it.value)) }

    fun writeZip(output: OutputStream, rules: List<ReplaceRule>, groups: List<ReplaceGroup>) {
        val byId = groups.associateBy { it.id }
        val replaces = rules.filter { it.packId == null }
            .sortedWith(compareBy(ReplaceRule::position, ReplaceRule::id))
            .map { rule ->
                val group = byId.getValue(rule.groupId)
                linkedMapOf(
                    "activate" to (rule.enabled && group.enabled),
                    "group" to group.name,
                    "name" to rule.name,
                    "regex" to rule.isRegex,
                    "source" to rule.pattern,
                    "target" to rule.replacement
                )
            }
        require(replaces.isNotEmpty()) { "没有可导出的全局替换规则" }
        val options = DumperOptions().apply { splitLines = false }
        val yaml = Yaml(options).dumpAs(mapOf("replaces" to replaces), configTag, DumperOptions.FlowStyle.BLOCK)
        ZipOutputStream(output, Charsets.UTF_8).use { zip ->
            zip.putNextEntry(ZipEntry(YAML_NAME))
            zip.write(yaml.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
    }

    private fun decodeUtf8(bytes: ByteArray): String = try {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    } catch (e: CharacterCodingException) {
        throw IllegalArgumentException("替换规则文件编码异常，请使用 UTF-8", e)
    }

    private fun MappingNode.fields(): Map<String, Node> = value.associate {
        requireNotNull(it.keyNode as? ScalarNode) { "替换规则字段名必须是文本" }.value to it.valueNode
    }

    private fun Map<String, Node>.scalar(key: String): String? {
        val node = get(key) ?: return null
        if (node.tag == Tag.NULL) return null
        return requireNotNull(node as? ScalarNode) { "替换规则字段格式错误：$key" }.value
    }

    private fun String?.isYamlTrue(): Boolean = equals("true", true) || equals("yes", true) || equals("on", true)
    private fun String?.isYamlFalse(): Boolean = equals("false", true) || equals("no", true) || equals("off", true)
}
