package com.multitts.next.engine

import com.multitts.next.model.RoleGender
import com.multitts.next.model.RoleRule
import com.multitts.next.model.Speaker
import com.multitts.next.model.VoicePoolGroup
import com.multitts.next.model.VoicePoolMember
import org.yaml.snakeyaml.DumperOptions
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.events.AliasEvent
import org.yaml.snakeyaml.events.NodeEvent
import org.yaml.snakeyaml.events.ScalarEvent
import org.yaml.snakeyaml.nodes.MappingNode
import org.yaml.snakeyaml.nodes.Node
import org.yaml.snakeyaml.nodes.ScalarNode
import org.yaml.snakeyaml.nodes.SequenceNode
import org.yaml.snakeyaml.nodes.Tag
import org.yaml.snakeyaml.representer.Represent
import org.yaml.snakeyaml.representer.Representer
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.FilterReader
import java.nio.ByteBuffer
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal object LegacyRoleAndPoolTranslator {
    private const val LIMIT = 16L * 1024 * 1024
    internal const val MAX_FIELD_BYTES = 32 * 1024
    internal const val MAX_LINE_BYTES = 64 * 1024
    internal const val MAX_RECORDS = 10_000
    private const val ROLES = "roles.yaml"
    private const val POOLS = "voice_pool.yaml"
    private const val PREFIX = "tag:yaml.org,2002:org.nobody.multitts.tts.role."
    private val regexSymbols = """\.^$|?*+()[]{}"""

    data class Summary(
        val added: Int,
        val addedMembers: Int = 0,
        val skipped: Map<String, Int> = emptyMap(),
        val unmatched: Map<String, Int> = emptyMap()
    ) {
        val skippedCount: Int get() = skipped.values.sum()
        val unmatchedVoices: Int get() = unmatched.values.sum()
    }

    data class Imported<T>(val items: List<T>, val summary: Summary)

    fun readRoles(
        input: InputStream, profileId: String, speakers: List<Speaker>, pools: List<VoicePoolGroup>,
        existing: List<RoleRule> = emptyList(), cacheDir: File? = null, checkCancelled: () -> Unit = {}
    ): Imported<RoleRule> {
        val root = read(input, ROLES, cacheDir, checkCancelled)
        val entries = if (root is MappingNode) root.fields().getValue("roles").sequence() else root.sequence()
        val records = RecordLimit().apply { add(entries.size) }
        val matcher = SpeakerMatcher(speakers)
        val byPool = pools.flatMap { listOf(it.name to it.id, it.id to it.id) }.toMap()
        val poolsById = pools.associateBy(VoicePoolGroup::id)
        val poolsByName = pools.associateBy(VoicePoolGroup::name)
        val used = existing.flatMap { listOf(it.name) + it.aliases }.toMutableSet()
        val skipped = linkedMapOf<String, Int>()
        val unmatched = linkedMapOf<String, Int>()
        var expandedBytes = 0L
        var position = (existing.maxOfOrNull { it.position } ?: -1) + 1
        val result = buildList {
            for (node in entries) {
                checkCancelled()
                val row = node.fields()
                when (row.scalar("mode") ?: "2") {
                    "0" -> { skipped.count("文本模式"); continue }
                    "1" -> { skipped.count("语种模式"); continue }
                    "2" -> Unit
                    else -> { skipped.count("未知模式"); continue }
                }
                val pattern = row.scalar("regex").orEmpty()
                val literalNames = pattern.takeIf(String::isNotBlank)?.let { parseEnumeration(it, checkCancelled) }
                if (pattern.isNotBlank() && literalNames == null) {
                    skipped.count("不支持的复杂正则规则")
                    continue
                }
                val abstract = row.flag("isAbstract", false)
                val nextPoolId = row.extension("nextPoolId")?.takeIf(String::isNotBlank)
                val nextPoolName = row.extension("nextPoolName")?.takeIf(String::isNotBlank)
                val hasPoolExtension = nextPoolId != null || nextPoolName != null
                // Original abstract rules use their display name as the voice pool key.
                val poolId = (poolsById[nextPoolId] ?: poolsByName[nextPoolName])?.id ?: if (abstract) {
                    sequenceOf(row.scalar("name"), row.scalar("speakerId"), row.scalar("group"))
                        .mapNotNull(byPool::get).firstOrNull()
                } else null
                val binding = row.scalar("speakerId")?.takeIf(String::isNotBlank)
                val match = if (abstract) null else matcher.find(row.scalar("nextSpeakerId"), binding)
                val speaker = match?.speaker
                if ((abstract || hasPoolExtension) && poolId == null) unmatched.count("声音池缺失")
                match?.reason?.let { unmatched.count(it) }
                val fallbackName = row.scalar("name")?.trim().orEmpty()
                val names = literalNames ?: listOf(fallbackName)
                val nextGender = row.extension("nextGender")?.trim()
                val gender = RoleGender.entries.firstOrNull { it.name.equals(nextGender, ignoreCase = true) }
                    ?: RoleGender.UNKNOWN
                val speedMultiplier = row.roleMultiplier("nextSpeedMultiplier")
                val volumeMultiplier = row.roleMultiplier("nextVolumeMultiplier")
                val trailingPauseMs = row.extension("nextTrailingPauseMs")?.trim()?.toIntOrNull()
                    ?.coerceIn(0, RoleRule.MAX_TRAILING_PAUSE_MS) ?: 0
                val expandLegacyPool = abstract && !hasPoolExtension
                if (expandLegacyPool) records.add(names.size - 1)
                val definitions = if (expandLegacyPool) names.asSequence().map(::listOf) else sequenceOf(names)
                for (definition in definitions) {
                    checkCancelled()
                    val name = RoleValidator.nameOrNull(definition.firstOrNull().orEmpty())
                    if (name == null) {
                        skipped.count("角色名无效")
                        continue
                    }
                    if (!used.add(name)) {
                        skipped.count("角色名或别名重复")
                        continue
                    }
                    val aliases = definition.drop(1).asSequence().mapNotNull(RoleValidator::nameOrNull)
                        .distinct().filter { it !in used }.take(RoleValidator.MAX_ALIASES).toList()
                    val speakerLabel = speaker?.name ?: row.scalar("speakerName").orEmpty()
                    // Each expanded role persists its own copy of the shared text fields.
                    expandedBytes += checkField(name) + aliases.sumOf(::checkField) + checkField(speakerLabel) +
                        (speaker?.id?.let(::checkField) ?: 0) + (poolId?.let(::checkField) ?: 0)
                    require(expandedBytes <= LIMIT) { "YAML 展开文本总量超过 16 MiB（UTF-8）" }
                    used.addAll(aliases)
                    add(RoleRule(uuid(), name, profileId, aliases, gender = gender, speakerId = speaker?.id, poolId = poolId,
                        enabled = row.flag("activate", true), speedMultiplier = speedMultiplier,
                        volumeMultiplier = volumeMultiplier, position = position++, speakerLabel = speakerLabel,
                        trailingPauseMs = trailingPauseMs))
                }
            }
        }
        return Imported(result, Summary(result.size, skipped = skipped, unmatched = unmatched))
    }

    fun readPools(
        input: InputStream, speakers: List<Speaker>, existing: List<VoicePoolGroup> = emptyList(), cacheDir: File? = null,
        checkCancelled: () -> Unit = {}
    ): Imported<VoicePoolGroup> {
        val root = read(input, POOLS, cacheDir, checkCancelled)
        val entriesByPool = root.fields()
        val records = RecordLimit().apply { add(entriesByPool.size) }
        val matcher = SpeakerMatcher(speakers)
        val byName = existing.associateBy(VoicePoolGroup::name)
        val skipped = linkedMapOf<String, Int>()
        val unmatched = linkedMapOf<String, Int>()
        var addedMembers = 0
        var position = (existing.maxOfOrNull { it.position } ?: -1) + 1
        val pools = buildList {
            val poolNames = hashSetOf<String>()
            for ((key, entries) in entriesByPool) {
                checkCancelled()
                val recordsInPool = entries.sequence()
                records.add(recordsInPool.size)
                val name = key.trim()
                if (name.isBlank() || name.codePointCount(0, name.length) > 80 || !poolNames.add(name)) {
                    skipped.count("声音池名称无效或重复")
                    continue
                }
                val old = byName[name]
                val members = old?.members.orEmpty().toMutableList()
                val used = members.mapTo(hashSetOf()) { it.speakerId }
                var memberPosition = (members.maxOfOrNull { it.position } ?: -1) + 1
                for (entry in recordsInPool) {
                    checkCancelled()
                    val row = entry.fields()
                    val value = row.scalar("value")
                    val group = row.scalar("group")?.takeIf(String::isNotBlank)
                    val match = matcher.find(row.scalar("nextSpeakerId"), row.scalar("id"),
                        if (group == null || value == null) value else "${group}_$value"
                    )
                    val voice = match.speaker
                    when {
                        voice == null -> {
                            val reason = match.reason ?: "声线标识缺失"
                            unmatched.count(reason)
                            skipped.count(reason)
                        }
                        !used.add(voice.id) -> skipped.count("池成员重复")
                        else -> {
                            checkField(voice.id)
                            checkField(voice.name)
                            members += VoicePoolMember(voice.id, memberPosition++, row.flag("activate", true), voice.name)
                            addedMembers++
                        }
                    }
                }
                add(old?.copy(members = members) ?: VoicePoolGroup(uuid(), name, "", members, position++))
            }
        }
        return Imported(pools, Summary(pools.count { it.name !in byName }, addedMembers, skipped, unmatched))
    }

    fun writeRoles(output: OutputStream, roles: List<RoleRule>, pools: List<VoicePoolGroup>, speakers: List<Speaker>,
        zip: Boolean = true, checkCancelled: () -> Unit = {}) {
        val byPool = pools.associateBy(VoicePoolGroup::id)
        val byVoice = speakers.associateBy(Speaker::id)
        val rows = roles.sortedBy(RoleRule::position).map { role ->
            checkCancelled()
            val pool = byPool[role.poolId]
            val abstractPool = pool.takeIf { role.speakerId == null }
            val voice = byVoice[role.speakerId]
            val literals = (listOf(role.name) + role.aliases).joinToString("|") { name ->
                buildString { name.forEach { ch -> if (ch in regexSymbols) append('\\'); append(ch) } }
            }
            linkedMapOf(
                "name" to (abstractPool?.name ?: role.name), "regex" to literals, "mode" to 2,
                "activate" to role.enabled, "isAbstract" to (abstractPool != null), "matchBefore" to true, "matchAfter" to true,
                "speakerId" to (voice?.legacyId() ?: role.speakerId), "speakerName" to (voice?.name ?: role.speakerLabel),
                "nextSpeakerId" to role.speakerId
            ).apply {
                role.poolId?.let { put("nextPoolId", it) }
                pool?.let { put("nextPoolName", it.name) }
                if (role.gender != RoleGender.UNKNOWN) put("nextGender", role.gender.name)
                if (role.speedMultiplier != 1f) put("nextSpeedMultiplier", role.speedMultiplier)
                if (role.volumeMultiplier != 1f) put("nextVolumeMultiplier", role.volumeMultiplier)
                if (role.trailingPauseMs > 0) {
                    put("nextTrailingPauseMs", role.trailingPauseMs.coerceAtMost(RoleRule.MAX_TRAILING_PAUSE_MS))
                }
            }
        }
        val yaml = dumper().dumpAs(mapOf("roles" to rows), Tag("${PREFIX}RoleConfig"), DumperOptions.FlowStyle.BLOCK)
        write(output, ROLES, yaml, zip, checkCancelled)
    }

    fun writePools(output: OutputStream, pools: List<VoicePoolGroup>, speakers: List<Speaker>, zip: Boolean = true,
        checkCancelled: () -> Unit = {}) {
        val byVoice = speakers.associateBy(Speaker::id)
        val options = dumpOptions()
        val yaml = Yaml(VoiceRepresenter(options), options)
        val groups = pools.sortedBy(VoicePoolGroup::position).associate { pool ->
            checkCancelled()
            pool.name to pool.members.sortedBy(VoicePoolMember::position).map { member ->
                checkCancelled()
                val voice = byVoice[member.speakerId]
                LegacyVoice(voice?.legacyId() ?: member.speakerId, voice?.name ?: member.previewName,
                    voice?.group.orEmpty(), voice?.code.orEmpty(), member.enabled, member.speakerId)
            }
        }
        write(output, POOLS, yaml.dump(groups), zip, checkCancelled)
    }

    private class LegacyVoice(val id: String, val name: String, val group: String, val value: String,
        val activate: Boolean, val nextSpeakerId: String)

    private class VoiceRepresenter(options: DumperOptions) : Representer(options) {
        init {
            representers[LegacyVoice::class.java] = Represent { data ->
                val voice = data as LegacyVoice
                representMapping(Tag("${PREFIX}VoiceItem"), linkedMapOf("id" to voice.id, "name" to voice.name,
                    "group" to voice.group, "value" to voice.value, "activate" to voice.activate,
                    "nextSpeakerId" to voice.nextSpeakerId), DumperOptions.FlowStyle.BLOCK)
            }
        }
    }

    private fun dumper() = Yaml(dumpOptions())

    private fun dumpOptions() = DumperOptions().apply {
        defaultFlowStyle = DumperOptions.FlowStyle.BLOCK
        splitLines = false
    }

    private fun Speaker.legacyId() = "${group}_$code"

    private class SpeakerMatcher(speakers: List<Speaker>) {
        private val ids = speakers.associateBy(Speaker::id)
        private val qualified = speakers.groupBy { it.legacyId() }
        private val codes = speakers.groupBy(Speaker::code)

        fun find(exact: String?, vararg legacy: String?): VoiceMatch {
            val exactId = exact?.takeIf(String::isNotBlank)
            exactId?.let(ids::get)?.let { return VoiceMatch(it) }
            val keys = legacy.mapNotNull { it?.trim()?.takeIf(String::isNotEmpty) }
            if (keys.isEmpty() && exactId == null) return VoiceMatch()
            keys.firstNotNullOfOrNull(ids::get)?.let { return VoiceMatch(it) }
            var ambiguous: List<Speaker>? = null
            for (key in keys) {
                val matches = qualified[key] ?: codes[key]
                    ?: qualified[key.removeSuffix("_1")].takeIf { key.endsWith("_1") }
                    ?: continue
                val common = ambiguous?.intersect(matches.toSet())?.toList() ?: matches
                if (common.size == 1) return VoiceMatch(common.single())
                if (common.isNotEmpty()) ambiguous = common
            }
            return VoiceMatch(reason = if (ambiguous == null) "声线缺失" else "同代号声线有歧义")
        }
    }

    private data class VoiceMatch(val speaker: Speaker? = null, val reason: String? = null)

    private class RecordLimit {
        private var records = 0
        fun add(count: Int) {
            records += count
            require(records <= MAX_RECORDS) { "YAML 记录或展开条数超过 $MAX_RECORDS 条" }
        }
    }

    private fun checkField(value: String): Int {
        val size = value.toByteArray(Charsets.UTF_8).size
        require(size <= MAX_FIELD_BYTES) { "YAML 单字段超过 32 KiB（UTF-8）" }
        return size
    }

    private fun parseEnumeration(pattern: String, checkCancelled: () -> Unit): List<String>? {
        val names = mutableListOf<String>()
        val current = StringBuilder()
        var escaped = false
        for ((index, ch) in pattern.withIndex()) {
            if (index % 1024 == 0) checkCancelled()
            when {
                escaped -> {
                    if (ch !in regexSymbols) return null
                    current.append(ch)
                    escaped = false
                }
                ch == '\\' -> escaped = true
                ch == '|' -> { names.add(current.toString().trim()); current.clear() }
                ch in regexSymbols -> return null
                else -> current.append(ch)
            }
        }
        if (escaped) return null
        names.add(current.toString().trim())
        return names.takeIf { list -> list.all { it.isNotBlank() && it.codePointCount(0, it.length) <= 80 } }
    }

    private fun read(input: InputStream, filename: String, cacheDir: File?, checkCancelled: () -> Unit): Node = input.buffered().use { stream ->
        checkCancelled()
        val bytes = if (ZipEntryUtils.hasZipHeader(stream)) {
            ZipEntryUtils.readYamlEntries(stream, cacheDir, filename, LIMIT, checkCancelled = checkCancelled)
                .values.single()
        } else ByteArrayOutputStream().also {
            ZipEntryUtils.copyBounded(stream, it, LIMIT, "YAML 文件超过 16 MiB", checkCancelled)
        }.toByteArray()
        var lineBytes = 0
        for ((index, byte) in bytes.withIndex()) {
            if (index % 8192 == 0) checkCancelled()
            if (byte == 10.toByte() || byte == 13.toByte()) lineBytes = 0
            else require(++lineBytes <= MAX_LINE_BYTES) { "YAML 单行超过 64 KiB（UTF-8）" }
        }
        val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
        val options = LoaderOptions().apply {
            codePointLimit = LIMIT.toInt()
            nestingDepthLimit = 32
            maxAliasesForCollections = 0
            tagInspector = org.yaml.snakeyaml.inspector.TagInspector { it.value.startsWith("tag:yaml.org,2002:org.nobody.") }
        }
        fun reader() = object : FilterReader(text.reader()) {
            override fun read(buffer: CharArray, offset: Int, length: Int): Int {
                checkCancelled()
                return super.read(buffer, offset, length)
            }
        }
        val yaml = Yaml(options)
        var nodes = 0
        for (event in yaml.parse(reader())) {
            checkCancelled()
            require(event !is AliasEvent) { "YAML 不支持别名引用" }
            if (event is NodeEvent) require(++nodes <= MAX_RECORDS * 32) { "YAML 节点数超限" }
            if (event is ScalarEvent) checkField(event.value)
        }
        // Compose only: global tags never instantiate Java objects.
        requireNotNull(yaml.compose(reader())) { "YAML 内容为空" }
    }

    private fun write(output: OutputStream, filename: String, yaml: String, zip: Boolean, checkCancelled: () -> Unit) {
        val bytes = yaml.toByteArray(Charsets.UTF_8)
        fun OutputStream.writeChunks() {
            for (offset in bytes.indices step 8192) {
                checkCancelled()
                write(bytes, offset, minOf(8192, bytes.size - offset))
            }
        }
        if (zip) ZipOutputStream(output, Charsets.UTF_8).use {
            it.putNextEntry(ZipEntry(filename))
            it.writeChunks()
        } else output.use { it.writeChunks() }
    }

    private fun Node.fields(): Map<String, Node> = buildMap {
        val mapping = requireNotNull(this@fields as? MappingNode) { "YAML 需要键值映射" }
        for (entry in mapping.value) {
            val key = (entry.keyNode as? ScalarNode)?.value ?: error("YAML 字段名必须为文本")
            require(put(key, entry.valueNode) == null) { "YAML 字段重复：$key" }
        }
    }

    private fun Node.sequence(): List<Node> = if (tag == Tag.NULL) emptyList() else
        requireNotNull(this as? SequenceNode) { "YAML 需要列表" }.value

    private fun Map<String, Node>.scalar(key: String): String? = get(key)?.takeUnless { it.tag == Tag.NULL }?.let {
        requireNotNull(it as? ScalarNode) { "YAML 字段必须为文本：$key" }.value
    }

    private fun Map<String, Node>.extension(key: String): String? =
        (get(key) as? ScalarNode)?.takeUnless { it.tag == Tag.NULL }?.value

    private fun Map<String, Node>.roleMultiplier(key: String): Float = extension(key)?.trim()?.toFloatOrNull()
        ?.takeIf(Float::isFinite)?.coerceIn(RoleRule.TUNING_MULTIPLIER_RANGE) ?: 1f

    private fun Map<String, Node>.flag(key: String, default: Boolean): Boolean = when (scalar(key)?.lowercase()) {
        null -> default
        "true", "yes", "on" -> true
        "false", "no", "off" -> false
        else -> error("YAML 字段必须为布尔值：$key")
    }

    private fun MutableMap<String, Int>.count(reason: String) { this[reason] = (this[reason] ?: 0) + 1 }
    private fun uuid() = UUID.randomUUID().toString()
}
