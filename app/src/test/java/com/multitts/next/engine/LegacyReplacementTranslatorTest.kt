package com.multitts.next.engine

import com.multitts.next.data.ReplaceImportPreview
import com.multitts.next.data.storage.forPackStorage
import com.multitts.next.model.ReplaceGroup
import com.multitts.next.model.ReplaceRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.nodes.MappingNode
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class LegacyReplacementTranslatorTest {
    @Test
    fun readsLegacyAndBareYamlWithOriginalFieldsTakingPriority() {
        val text = """
            !!org.nobody.multitts.tts.replace.ReplaceConfig
            replaces:
            - name: 原版名称
              source: '[0-9]+'
              target: ''
              value: 不使用旧字段
              regex: true
              activate: false
              group: 数字
            - !!org.nobody.multitts.tts.replace.ReplaceRule
              name: 旧词
              value: 新词
        """.trimIndent()
        val drafts = PackYamlParser.parseReplacesYaml(text)
        assertEquals("原版名称", drafts[0].name)
        assertEquals("[0-9]+", drafts[0].pattern)
        assertEquals("", drafts[0].replacement)
        assertEquals("数字", drafts[0].groupName)
        assertTrue(drafts[0].isRegex)
        assertFalse(drafts[0].enabled)
        assertEquals("旧词", drafts[1].pattern)
        assertEquals("新词", drafts[1].replacement)
        assertEquals(ReplaceGroup.UNGROUPED_NAME, drafts[1].groupName)
        assertTrue(drafts[1].enabled)
        assertEquals(drafts[1], LegacyReplacementTranslator.parseYaml("- name: 旧词\n  value: 新词").single())
        assertEquals(drafts[1], LegacyReplacementTranslator.parseYaml("replaces:\n- name: 旧词\n  value: 新词").single())
    }

    @Test
    fun writesOnlyGlobalRulesWithLegacyTagAndLosslessYamlScalars() {
        val group = ReplaceGroup("g", "测试: '组'", enabled = false)
        val other = ReplaceGroup("on", "其他")
        val empty = ReplaceGroup("empty", "空组")
        val special = ReplaceRule("custom", "[名称]：'引号'", "a: [b] \\ \"引号\"\n换行", "\n\\n'",
            groupId = group.id, position = 1)
        val packed = special.copy(id = "pack", packId = "p", name = "随包")
        val second = ReplaceRule("custom2", "NULL", "true", "", groupId = other.id, position = 2)
        val bytes = ByteArrayOutputStream().also {
            LegacyReplacementTranslator.writeZip(it, listOf(second, packed, special), listOf(group, other, empty))
        }.toByteArray()
        ZipInputStream(bytes.inputStream(), Charsets.UTF_8).use { zip ->
            assertEquals("replaces.yaml", zip.nextEntry.name)
            val yaml = zip.readBytes().toString(Charsets.UTF_8)
            assertTrue(yaml.startsWith("!!org.nobody.multitts.tts.replace.ReplaceConfig\n"))
            val standard = Yaml().load<Map<String, List<Map<String, Any>>>>(yaml.substringAfter('\n'))
            assertEquals(setOf("activate", "group", "name", "regex", "source", "target"), standard.getValue("replaces")[0].keys)
            assertEquals(special.pattern, standard.getValue("replaces")[0]["source"])
            assertEquals(second.pattern, standard.getValue("replaces")[1]["source"])
            assertEquals(null, zip.nextEntry)
        }
        val parsed = LegacyReplacementTranslator.read(bytes.inputStream())
        assertEquals(listOf(special.name, second.name), parsed.map { it.name })
        assertEquals(special.replacement, parsed[0].replacement)
        assertEquals("", parsed[1].replacement)
        assertFalse(parsed[0].enabled)
        assertTrue(parsed[1].enabled)
    }

    @Test
    fun previewsNestedZipDuplicatesAndInvalidRulesWithoutChangingExistingRules() {
        val input = ByteArrayOutputStream()
        ZipOutputStream(input, Charsets.UTF_8).use { zip ->
            zip.putNextEntry(ZipEntry("voice/replaces.yaml"))
            zip.write("""
                replaces:
                - {name: 重复, group: 示例, source: A, target: 新}
                - {name: 新正则, group: 示例, source: A, target: 正则, regex: true}
                - {name: 新正则, group: 示例, source: A, target: 正则, regex: true}
                - {name: 坏规则, source: '[', target: 无效, regex: true}
            """.trimIndent().toByteArray(Charsets.UTF_8))
        }
        val existing = ReplaceRule("old", "原有", "A", "旧", groupId = "g")
        val preview = ReplaceImportPreview.build(LegacyReplacementTranslator.read(input.toByteArray().inputStream()),
            listOf(existing), listOf(ReplaceGroup("g", "示例")))
        assertEquals(listOf(false, false, true, false), preview.entries.map { it.duplicate })
        assertEquals(existing, preview.entries.first().currentRule)
        assertEquals(2, preview.addedCount)
        assertEquals(1, preview.skippedCount)
        assertEquals(listOf("示例", "未分组"), preview.groupNames)
        assertNotNull(preview.entries.last().error)
        assertEquals("旧", existing.replacement)
    }

    @Test
    fun longRegexStaysValidInBothYamlFormatsForStandaloneZipAndVoicePacks() {
        for (length in listOf(201, 251, 4000)) {
            val pattern = "甲".repeat(length)
            val formats = listOf(
                "- {source: '$pattern', target: 乙, regex: true}",
                "- {name: '$pattern', value: 乙, regex: true}"
            )
            for (yaml in formats) {
                val archive = zipOf("replaces.yaml" to yaml.toByteArray(Charsets.UTF_8))
                val draft = LegacyReplacementTranslator.read(archive.inputStream()).single()
                val actual = ReplaceImportPreview.build(listOf(draft), emptyList(), emptyList()).entries.single()
                assertEquals("甲".repeat(200), draft.name)
                assertEquals(pattern, draft.pattern)
                assertTrue(actual.isNew)
                assertTrue(actual.enabledOnImport)
                assertEquals("乙", ReplaceProcessor.preview(pattern, draft.pattern, draft.replacement, true).text)
                assertEquals(draft to null, PackYamlParser.parseReplacesYaml(yaml).single().forPackStorage())
            }
        }
    }

    @Test
    fun rejectsInvalidUtf8InYamlAndZip() {
        val malformed = byteArrayOf(0xC3.toByte(), 0x28)
        for (input in listOf(malformed, zipOf("voice/replaces.yaml" to malformed))) {
            val error = assertThrows(IllegalArgumentException::class.java) {
                LegacyReplacementTranslator.read(input.inputStream())
            }
            assertTrue(error.message.orEmpty().contains("UTF-8"))
        }
    }

    @Test
    fun rejectsTruncatedZipAndExcessEntriesButSkipsUnrelatedData() {
        val rules = "replaces: [{source: 甲, target: 乙}]".toByteArray(Charsets.UTF_8)
        val valid = zipOf("replaces.yaml" to rules)
        val truncated = valid.copyOf(valid.size - 22)
        val excessEntries = zipOf("replaces.yaml" to rules,
            *(0 until 256).map { "ignored/$it" to byteArrayOf() }.toTypedArray())
        val excessBytes = zipOf("replaces.yaml" to rules, "ignored.dat" to ByteArray(16 * 1024 * 1024 + 1))
        for ((input, message) in listOf(truncated to "ZIP", excessEntries to "条目")) {
            val error = assertThrows(IllegalArgumentException::class.java) {
                LegacyReplacementTranslator.read(input.inputStream())
            }
            assertTrue(error.message.orEmpty(), error.message.orEmpty().contains(message))
        }
        assertEquals("甲", LegacyReplacementTranslator.read(excessBytes.inputStream()).single().pattern)
    }

    @Test
    fun rejectsInvalidActivateAndKeepsKnownBooleanValues() {
        for (value in listOf("unknown", "1", "null", "''")) {
            val error = assertThrows(IllegalStateException::class.java) {
                LegacyReplacementTranslator.parseYaml("replaces: [{source: 甲, activate: $value}]")
            }
            assertTrue(error.message.orEmpty().contains("activate"))
        }
        assertFalse(LegacyReplacementTranslator.parseYaml("- {source: 甲, activate: OFF}").single().enabled)
        assertTrue(LegacyReplacementTranslator.parseYaml("- {source: 甲, activate: yes}").single().enabled)
    }

    private fun zipOf(vararg entries: Pair<String, ByteArray>): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes, Charsets.UTF_8).use { zip ->
            entries.forEach { (name, content) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(content)
                zip.closeEntry()
            }
        }
        return bytes.toByteArray()
    }
}
