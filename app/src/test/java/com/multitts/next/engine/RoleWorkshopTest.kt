package com.multitts.next.engine

import com.multitts.next.model.RoleGender
import com.multitts.next.model.RoleRule
import com.multitts.next.model.Speaker
import com.multitts.next.model.VoicePoolGroup
import com.multitts.next.model.VoicePoolMember
import com.multitts.next.data.importSummaryLines
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.random.Random

class RoleWorkshopTest {
    @get:Rule val cache = TemporaryFolder()

    private val a = Speaker("next-a", "alpha", "甲", group = "engine", groupName = "引擎")
    private val b = Speaker("next-b", "beta_1", "乙", group = "engine", groupName = "引擎")
    private val speakers = listOf(a, b)

    @Test
    fun poolFillsAWholeRoundAndBalancesReuseWithoutDisabledOrUnavailableMembers() {
        val pool = VoicePoolGroup("p", "声音池", "", listOf(
            VoicePoolMember(a.id), VoicePoolMember(b.id), VoicePoolMember("disabled", enabled = false),
            VoicePoolMember("missing")))
        val usage = mutableMapOf<String, Int>()
        val random = Random(33)
        val drawn = List(10) {
            val id = checkNotNull(VoicePoolDraw.pick(pool, setOf(a.id, b.id, "disabled"), usage, random = random))
            usage[id] = (usage[id] ?: 0) + 1
            id
        }
        assertEquals(setOf(a.id, b.id), drawn.take(2).toSet())
        assertEquals(mapOf(a.id to 5, b.id to 5), usage)
        assertEquals(b.id, VoicePoolDraw.pick(pool, setOf(a.id, b.id), emptyMap(), previous = a.id))
        assertNull(VoicePoolDraw.pick(pool, setOf("disabled"), emptyMap()))
    }

    @Test
    fun extractionFiltersAndRanksAcrossSupportedEncodings() {
        val text = "他问道：“走？”众人说道：“好。”韩立淡淡说道：“走。”忽然韩立问道：“在哪？”南宫婉答道：“那边。”韩老魔笑道：“嗯。”张三说道：“好。”"
        val existing = listOf(RoleRule("a", "故人", aliases = listOf("韩老魔")), RoleRule("b", "张三"))
        val expected = listOf(SpeakerExtractor.Candidate("韩立", 2), SpeakerExtractor.Candidate("南宫婉", 1))
        assertEquals(expected, SpeakerExtractor.extract(text, existing).candidates)
        for (charset in listOf(Charsets.UTF_8, Charsets.UTF_16, Charsets.UTF_16LE, Charsets.UTF_16BE, Charset.forName("GB18030"))) {
            assertEquals(expected, SpeakerExtractor.extractFile(text.toByteArray(charset).inputStream(), existing, cache.root).result.candidates)
        }
        assertTrue(SpeakerExtractor.extract(text + " ".repeat(60_000), existing).truncated)
    }

    @Test
    fun txtFileExtractionCountsSpeakersPastBothOldLimitsAndAcrossDecoderReads() {
        val first = "程野说：“出发。”"
        val text = first + "。".repeat(SpeakerExtractor.MAX_BYTES / 3 + 1) +
            "程野说：　「到了。」顾言冷声道：“别动。”"
        val input = object : java.io.FilterInputStream(text.byteInputStream()) {
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int =
                super.read(bytes, offset, minOf(1021, length))
        }

        val scanned = SpeakerExtractor.extractFile(input, emptyList(), cache.root)

        assertTrue(scanned.fullTextScanned)
        assertTrue(scanned.preview.truncated)
        assertEquals(SpeakerExtractor.MAX_CHARS, scanned.preview.text.length)
        assertFalse(scanned.result.truncated)
        assertEquals(listOf(SpeakerExtractor.Candidate("程野", 2), SpeakerExtractor.Candidate("顾言", 1)),
            scanned.result.candidates)
    }

    @Test
    fun txtFileExtractionCanRetryGb18030AfterAnAsciiPrefix() {
        val ascii = " ".repeat(9000)
        val bytes = (ascii + "程野说道：“到了。”").toByteArray(Charset.forName("GB18030"))
        assertThrows(java.nio.charset.CharacterCodingException::class.java) {
            SpeakerExtractor.extractFile(bytes.inputStream(), emptyList(), cache.root)
        }
        val scanned = SpeakerExtractor.extractFile(bytes.inputStream(), emptyList(), cache.root, useGb18030 = true)
        assertEquals(listOf(SpeakerExtractor.Candidate("程野", 1)), scanned.result.candidates)
    }

    @Test
    fun extractionRejectsAdverbsAfterStrippingQualifiers() {
        val text = "大家纷纷说道，众人缓缓说道，忽然慢慢说道，悄悄问道，急忙答道，连忙笑道，立刻喊道，忽然说道。韩立急忙低声道：“走。”"
        assertEquals(listOf(SpeakerExtractor.Candidate("韩立", 1)), SpeakerExtractor.extract(text, emptyList()).candidates)
    }

    @Test
    fun extractionRecognizesShortVerbsWithQuotedDialogue() {
        val text = "程野说：“走吧。”顾言问 : 「去哪？」程野答：『沿这条路。』林岚说还有人没到。阿澈说：还有人没到。"
        assertEquals(
            listOf(SpeakerExtractor.Candidate("程野", 2), SpeakerExtractor.Candidate("顾言", 1)),
            SpeakerExtractor.extract(text, emptyList()).candidates
        )
    }

    @Test
    fun importsOriginalYamlAndRoundTripsZipAndPlainYaml() {
        val poolsYaml = """
            男声池:
            - !!org.nobody.multitts.tts.role.VoiceItem
              group: engine
              value: alpha
              id: engine_alpha_1
              activate: false
            - {id: engine_beta_1, value: beta_1, group: engine}
            - {id: absent, value: absent, group: engine}
            空池: []
        """.trimIndent()
        val pools = LegacyRoleAndPoolTranslator.readPools(poolsYaml.byteInputStream(Charsets.UTF_8), speakers)
        assertEquals(2, pools.summary.added)
        assertEquals(2, pools.summary.addedMembers)
        assertEquals(1, pools.summary.unmatchedVoices)
        assertEquals(1, pools.summary.skippedCount)
        assertFalse(pools.items.first().members.first().enabled)
        val rolesYaml = """
            !!org.nobody.multitts.tts.role.RoleConfig
            roles:
            - {name: 韩立, regex: 韩立|韩老魔, mode: 2, speakerId: engine_alpha_1, activate: false}
            - {name: 男声池, regex: 张三|李四, mode: 2, isAbstract: true}
            - {name: C++, regex: 'C\+\+|\(小王\)', speakerId: engine_beta_1}
            - {name: 文本, regex: test, mode: 0}
            - {name: 语种, regex: lang:en, mode: 1}
            - {name: 失效, regex: 失效, speakerId: missing}
        """.trimIndent()
        val roles = LegacyRoleAndPoolTranslator.readRoles(rolesYaml.byteInputStream(Charsets.UTF_8), "book", speakers, pools.items)
        assertEquals(5, roles.summary.added)
        assertEquals(mapOf("文本模式" to 1, "语种模式" to 1), roles.summary.skipped)
        assertEquals(1, roles.summary.unmatchedVoices)
        assertEquals(listOf("韩立", "张三", "李四", "C++", "失效"), roles.items.map { it.name })
        assertEquals(listOf("韩老魔"), roles.items.first().aliases)
        assertEquals(RoleGender.UNKNOWN, roles.items.first().gender)
        assertEquals(1f, roles.items.first().speedMultiplier, 0f)
        assertEquals(1f, roles.items.first().volumeMultiplier, 0f)
        assertEquals(a.id, roles.items.first().speakerId)
        assertNull(roles.items.first().poolId)
        assertEquals(listOf("(小王)"), roles.items[3].aliases)
        assertEquals(pools.items.first().id, roles.items[1].poolId)
        for (zip in listOf(true, false)) {
            val poolOut = ByteArrayOutputStream()
            LegacyRoleAndPoolTranslator.writePools(poolOut, pools.items, speakers, zip)
            val importedPools = LegacyRoleAndPoolTranslator.readPools(poolOut.toByteArray().inputStream(), speakers).items
            assertEquals(pools.items.map { it.members }, importedPools.map { it.members })
            val roleOut = ByteArrayOutputStream()
            LegacyRoleAndPoolTranslator.writeRoles(roleOut, roles.items, pools.items, speakers, zip)
            val importedRoles = LegacyRoleAndPoolTranslator.readRoles(roleOut.toByteArray().inputStream(),
                "book", speakers, importedPools).items
            assertEquals(roles.items.map { Triple(it.name, it.aliases, it.speakerId) },
                importedRoles.map { Triple(it.name, it.aliases, it.speakerId) })
            assertEquals(importedPools.first().id, importedRoles[1].poolId)
            assertFalse(importedRoles.first().enabled)
        }
    }

    @Test
    fun roleBackupRoundTripsPoolProvenanceGenderTuningAndAliases() {
        val pool = VoicePoolGroup("pool-id", "原声音池", "")
        val original = listOf(
            RoleRule("bound", "林岚", "book", listOf("阿岚"), RoleGender.FEMALE, speakerId = a.id,
                poolId = pool.id, speedMultiplier = 1.37f, volumeMultiplier = 0.76f,
                speakerLabel = a.name, trailingPauseMs = 175, enabled = false),
            RoleRule("pool-only", "顾言", "book", listOf("小顾"), RoleGender.MALE, poolId = pool.id,
                speedMultiplier = 0.5f, volumeMultiplier = 2f, position = 1)
        )
        for (zip in listOf(true, false)) {
            val out = ByteArrayOutputStream()
            LegacyRoleAndPoolTranslator.writeRoles(out, original, listOf(pool), speakers, zip)
            fun read(pools: List<VoicePoolGroup>) = LegacyRoleAndPoolTranslator.readRoles(
                out.toByteArray().inputStream(), "book", speakers, pools
            )
            val renamed = pool.copy(name = "新名称")
            val reimported = pool.copy(id = "new-id")
            for ((expected, available) in listOf(renamed to listOf(reimported, renamed), reimported to listOf(reimported))) {
                val result = read(available)
                assertTrue(result.summary.unmatched.isEmpty())
                assertEquals(original, result.items.mapIndexed { index, role ->
                    assertEquals(expected.id, role.poolId)
                    role.copy(id = original[index].id, poolId = pool.id)
                })
            }
            val missing = read(emptyList())
            assertEquals(mapOf("声音池缺失" to 2), missing.summary.unmatched)
            assertEquals(a.id, missing.items.first().speakerId)
        }
    }

    @Test
    fun roleTuningClampsFiniteValuesAndUsesDefaultsForInvalidExtensions() {
        val roles = LegacyRoleAndPoolTranslator.readRoles("""
            - {name: 甲, nextGender: ' female ', nextSpeedMultiplier: -5, nextVolumeMultiplier: 80}
            - {name: 乙, nextGender: invalid, nextSpeedMultiplier: 80, nextVolumeMultiplier: 0}
            - {name: 丙, nextGender: [male], nextSpeedMultiplier: NaN, nextVolumeMultiplier: Infinity}
            - {name: 丁, nextSpeedMultiplier: [1.5], nextVolumeMultiplier: bad}
        """.trimIndent().byteInputStream(Charsets.UTF_8), "book", speakers, emptyList()).items
        assertEquals(listOf(RoleGender.FEMALE, RoleGender.UNKNOWN, RoleGender.UNKNOWN, RoleGender.UNKNOWN), roles.map { it.gender })
        assertEquals(listOf(0.5f, 2f, 1f, 1f), roles.map { it.speedMultiplier })
        assertEquals(listOf(2f, 0.5f, 1f, 1f), roles.map { it.volumeMultiplier })
    }

    @Test
    fun rejectsEntryCountAndOversizedInputButSkipsUnrelatedInflation() {
        fun reject(bytes: ByteArray) {
            assertThrows(IllegalArgumentException::class.java) {
                LegacyRoleAndPoolTranslator.readRoles(bytes.inputStream(), "book", speakers, emptyList())
            }
        }
        reject(zip { out ->
            repeat(257) { out.putNextEntry(ZipEntry("$it.txt")); out.closeEntry() }
        })
        val withUnrelatedAsset = zip { out ->
            out.putNextEntry(ZipEntry("roles.yaml"))
            out.write("roles: []".toByteArray(Charsets.UTF_8))
            out.closeEntry()
            out.putNextEntry(ZipEntry("ignored.bin"))
            val block = ByteArray(1024 * 1024)
            repeat(17) { out.write(block) }
        }
        assertTrue(LegacyRoleAndPoolTranslator.readRoles(
            withUnrelatedAsset.inputStream(), "book", speakers, emptyList()
        ).items.isEmpty())
        reject(ByteArray(16 * 1024 * 1024 + 1).apply { this[0] = 80; this[1] = 75 })
    }

    @Test
    fun rejectsOversizedUtf8FieldsLinesRawRecordsAndExpandedRecords() {
        val oversized = "声".repeat(LegacyRoleAndPoolTranslator.MAX_FIELD_BYTES / 3 + 1)
        fun roles(yaml: String) = LegacyRoleAndPoolTranslator.readRoles(yaml.byteInputStream(), "book", speakers, emptyList())
        fun pools(yaml: String) = LegacyRoleAndPoolTranslator.readPools(yaml.byteInputStream(), speakers)
        for (yaml in listOf(
            "- {name: 甲, speakerId: missing, speakerName: $oversized}",
            "- {name: 甲, regex: '[$oversized]'}",
            "- {name: $oversized, mode: 0}",
            "- {name: 甲, regex: '甲|$oversized'}"
        )) assertTrue(assertThrows(IllegalArgumentException::class.java) { roles(yaml) }.message.orEmpty().contains("单字段"))
        assertThrows(IllegalArgumentException::class.java) { pools("? $oversized\n: []") }
        val longLine = "x".repeat(LegacyRoleAndPoolTranslator.MAX_LINE_BYTES)
        assertTrue(assertThrows(IllegalArgumentException::class.java) { roles("#$longLine\nroles: []") }
            .message.orEmpty().contains("单行"))
        val count = LegacyRoleAndPoolTranslator.MAX_RECORDS
        assertThrows(IllegalArgumentException::class.java) { roles("- {mode: 0}\n".repeat(count + 1)) }
        assertThrows(IllegalArgumentException::class.java) { pools("池:\n" + "- {id: missing}\n".repeat(count)) }
        val pattern = List(501) { "甲$it" }.joinToString("|")
        assertThrows(IllegalArgumentException::class.java) { roles("- {isAbstract: true, regex: '$pattern'}\n".repeat(20)) }
        assertEquals(1, roles("- {name: 甲, speakerName: ${"x".repeat(LegacyRoleAndPoolTranslator.MAX_FIELD_BYTES)}}").items.size)
    }

    @Test
    fun roundTripKeepsCoexistingVoicesAndReportsAmbiguousOrMissingBindings() {
        val second = a.copy(id = "next-copy", packId = "copy")
        val voices = listOf(a, second)
        val originalPools = listOf(VoicePoolGroup("p", "池", "", voices.mapIndexed { i, voice -> VoicePoolMember(voice.id, i) }))
        val originalRoles = voices.mapIndexed { i, voice -> RoleRule("$i", "角色$i", speakerId = voice.id, position = i) }
        val poolFile = ByteArrayOutputStream()
        val roleFile = ByteArrayOutputStream()
        LegacyRoleAndPoolTranslator.writePools(poolFile, originalPools, voices)
        LegacyRoleAndPoolTranslator.writeRoles(roleFile, originalRoles, originalPools, voices)
        fun pools(catalog: List<Speaker>) = LegacyRoleAndPoolTranslator.readPools(poolFile.toByteArray().inputStream(), catalog)
        fun roles(catalog: List<Speaker>) = LegacyRoleAndPoolTranslator.readRoles(roleFile.toByteArray().inputStream(),
            "book", catalog, emptyList())
        assertEquals(voices.map { it.id }, pools(voices).items.single().speakerIds)
        assertEquals(voices.map { it.id }, roles(voices).items.map { it.speakerId })
        val reinstalled = a.copy(id = "next-reinstalled", packId = "reinstalled")
        val recoveredRoles = roles(listOf(reinstalled))
        assertEquals(listOf(reinstalled.id, reinstalled.id), recoveredRoles.items.map { it.speakerId })
        assertTrue(recoveredRoles.summary.unmatched.isEmpty())
        assertEquals(listOf(reinstalled.id), pools(listOf(reinstalled)).items.single().speakerIds)
        val ambiguous = listOf(reinstalled, second.copy(id = "next-reinstalled-copy", packId = "reinstalled-copy"))
        assertEquals(mapOf("同代号声线有歧义" to 2), roles(ambiguous).summary.unmatched)
        assertTrue(roles(ambiguous).items.all { it.speakerId == null })
        assertEquals(mapOf("同代号声线有歧义" to 2), pools(ambiguous).summary.unmatched)
        assertEquals(mapOf("声线缺失" to 2), roles(emptyList()).summary.unmatched)
        val old = "- {name: 韩立, speakerId: engine_alpha}\n- {name: 张三, speakerId: unknown}"
        val result = LegacyRoleAndPoolTranslator.readRoles(old.byteInputStream(), "book", voices, emptyList())
        assertEquals(mapOf("同代号声线有歧义" to 1, "声线缺失" to 1), result.summary.unmatched)
        assertTrue(result.items.all { it.speakerId == null })
        val oldPool = "池:\n- {id: alpha, group: other, value: alpha}"
        val otherEngine = a.copy(id = "other", group = "other")
        assertEquals(listOf(otherEngine.id), LegacyRoleAndPoolTranslator.readPools(oldPool.byteInputStream(),
            voices + otherEngine).items.single().speakerIds)
    }

    @Test
    fun rejectsCumulativeUtf8BytesAfterAbstractRolesExpand() {
        val label = "声".repeat(10_000)
        fun read(count: Int): LegacyRoleAndPoolTranslator.Imported<RoleRule> {
            val names = (1..count).joinToString("|") { "角色$it" }
            val yaml = "- {isAbstract: true, regex: '$names', speakerName: '$label'}"
            return LegacyRoleAndPoolTranslator.readRoles(yaml.byteInputStream(Charsets.UTF_8), "book", speakers, emptyList())
        }
        assertEquals(550, read(550).items.size)
        val error = assertThrows(IllegalArgumentException::class.java) { read(560) }
        assertEquals("YAML 展开文本总量超过 16 MiB（UTF-8）", error.message)
    }

    @Test
    fun rolePauseRoundTripsAndOlderOrInvalidYamlDefaultsToZero() {
        val yaml = """
            - {name: 旧版}
            - {name: 微调, nextTrailingPauseMs: 275}
            - {name: 过长, nextTrailingPauseMs: 900}
            - {name: 负数, nextTrailingPauseMs: -50}
            - {name: 小数, nextTrailingPauseMs: 12.5}
            - {name: 列表, nextTrailingPauseMs: [50]}
        """.trimIndent()
        fun read(bytes: ByteArray) = LegacyRoleAndPoolTranslator.readRoles(bytes.inputStream(), "book", speakers, emptyList()).items
        val roles = read(yaml.toByteArray(Charsets.UTF_8))
        val expected = listOf(0, 275, 400, 0, 0, 0)
        assertEquals(expected, roles.map { it.trailingPauseMs })
        for (zip in listOf(false, true)) {
            val out = ByteArrayOutputStream()
            LegacyRoleAndPoolTranslator.writeRoles(out, roles, emptyList(), speakers, zip)
            assertEquals(expected, read(out.toByteArray()).map { it.trailingPauseMs })
            if (!zip) assertEquals(2, out.toString(Charsets.UTF_8.name()).lineSequence()
                .count { it.startsWith("  nextTrailingPauseMs:") })
        }
    }

    @Test
    fun complexRoleRegexesAreSkippedBeforeResolvingBindings() {
        val rows = """
            - {name: 韩立, regex: '韩立|韩老魔'}
            - {name: 韩立, regex: '韩.*', speakerId: missing}
            - {name: 男声池, regex: '张[三四]', isAbstract: true}
            - {name: 小王}
        """.trimIndent()
        val result = LegacyRoleAndPoolTranslator.readRoles(
            rows.byteInputStream(Charsets.UTF_8), "book", speakers, emptyList()
        )
        assertEquals(listOf("韩立", "小王"), result.items.map { it.name })
        assertEquals(listOf("韩老魔"), result.items.first().aliases)
        assertEquals(mapOf("不支持的复杂正则规则" to 2), result.summary.skipped)
        assertEquals(listOf("新增角色 2 项", "跳过 2 项，未匹配绑定 0 条", "不支持的复杂正则规则 · 2"),
            importSummaryLines("角色", false, result.summary))
    }

    @Test
    fun importSummaryAggregatesUnknownModesAndBindingReasons() {
        val rows = (3..100).joinToString("\n") { "- {mode: $it}" } + "\n- {mode: 0}\n- {name: 韩立, speakerId: missing}"
        val result = LegacyRoleAndPoolTranslator.readRoles(rows.byteInputStream(), "book", speakers, emptyList())
        assertEquals(listOf("新增角色 1 项", "跳过 99 项，未匹配绑定 1 条", "未知模式 · 98", "文本模式 · 1", "声线缺失 · 1"),
            importSummaryLines("角色", false, result.summary))
    }

    private fun zip(write: (ZipOutputStream) -> Unit): ByteArray = ByteArrayOutputStream().use { bytes ->
        ZipOutputStream(bytes, Charsets.UTF_8).use(write)
        bytes.toByteArray()
    }
}
