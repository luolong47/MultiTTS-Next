package com.multitts.next.engine

import com.multitts.next.model.EngineInfo
import com.multitts.next.model.EngineKind
import com.multitts.next.model.ExtendUiOption
import com.multitts.next.model.OfflinePluginStatus
import com.multitts.next.engine.offline.OfflineEngineRegistry
import com.multitts.next.model.ReplaceRuleDraft
import com.multitts.next.model.Speaker
import org.json.JSONArray
import org.json.JSONObject
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.inspector.TagInspector
import org.yaml.snakeyaml.nodes.MappingNode
import org.yaml.snakeyaml.nodes.Node
import org.yaml.snakeyaml.nodes.ScalarNode
import org.yaml.snakeyaml.nodes.SequenceNode
import org.yaml.snakeyaml.nodes.Tag
import java.io.FilterReader
import java.io.Reader
import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream

data class ParsedPackResult(
    val engines: List<EngineInfo>,
    val speakers: List<Speaker>,
    val replaces: List<ReplaceRuleDraft>
)

/**
 * 兼容原版 MultiTTS config.yaml / engines.yaml / replaces.yaml 与 .zip 语音包解析器
 */
object PackYamlParser {

    fun parseExtendUiJson(raw: String?, useInitialValueAsDefault: Boolean = false): List<ExtendUiOption> {
        if (raw.isNullOrBlank() || raw == "null") return emptyList()
        return try {
            val arr = JSONArray(raw.trim())
            val out = mutableListOf<ExtendUiOption>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val code = obj.optString("code", "style")
                val name = obj.optString("name", "风格")
                val value = obj.optString("value", "")
                val candObj = obj.optJSONObject("candidate")
                val map = linkedMapOf<String, String>()
                if (candObj != null) {
                    val keys = candObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        map[k] = candObj.optString(k, k)
                    }
                }
                val defaultValue = if (useInitialValueAsDefault) value else obj.optString("defaultValue", "")
                out.add(ExtendUiOption(code, name, value, map, defaultValue.takeIf { it in map }))
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun parseEnginesYaml(yamlText: String, checkCancelled: () -> Unit = {}): List<EngineInfo> {
        val root = compose(yamlText, checkCancelled)
        val entries = if (root is MappingNode) root.fields()["engines"] else root
        return entries.sequence().mapNotNull { entry ->
            checkCancelled()
            val fields = entry.fields()
            val code = fields["code"].scalar().trim().ifEmpty { return@mapNotNull null }
            val config = privateConfig(fields, setOf("code", "name", "note"))
            val kind = classifyEngine(code, config)
            EngineInfo(
                code = code,
                name = fields["name"].scalar().ifEmpty { code },
                kind = kind,
                speakerCount = 0,
                requiresLogin = configRequiresLogin(config),
                offlineStatus = offlineStatus(code, kind),
                note = fields["note"].scalar().ifEmpty { "来自导入的语音包" },
                configJson = config.toString()
            )
        }
    }

    internal fun configRequiresLogin(config: JSONObject): Boolean =
        config.optBoolean("requiresLogin") ||
            listOf("loginUrl", "login_url").any { config.nonBlankText(it) } ||
            config.objectField("param")?.objectField("webView")?.nonBlankText("loginUrl") == true

    private fun JSONObject.nonBlankText(key: String) = !isNull(key) && optString(key).isNotBlank()

    private fun classifyEngine(
        code: String,
        config: JSONObject,
        voiceTypes: Collection<Int> = emptyList(),
        previous: EngineKind? = null
    ): EngineKind {
        val type = config.optString("type").lowercase()
        return when {
            previous == EngineKind.CLOUD_AI -> EngineKind.CLOUD_AI
            previous == EngineKind.HTTP_PLUGIN || type == "http" || code.startsWith("http_") ||
                listOf("url", "synth", "sign").any(config::has) -> EngineKind.HTTP_PLUGIN
            type == "offline" -> EngineKind.OFFLINE_PLUGIN
            code in onlineCodes || 1 in voiceTypes -> EngineKind.ONLINE_PROTOCOL
            voiceTypes.isNotEmpty() && voiceTypes.all { it == 0 } -> EngineKind.OFFLINE_PLUGIN
            code in offlineCodes || type == "plugin" && voiceTypes.isEmpty() ||
                type.isEmpty() && previous == EngineKind.OFFLINE_PLUGIN && voiceTypes.isEmpty() ->
                EngineKind.OFFLINE_PLUGIN
            else -> EngineKind.ONLINE_PROTOCOL
        }
    }

    private val onlineCodes = setOf("xfpeiyin", "edgetts", "mstrans", "huoshan", "guagua", "clipchamp",
        "namiai", "peiyinya", "msctts", "bdotts", "vivo")
    private val offlineCodes = setOf("bdetts", "isstts")

    private fun offlineStatus(code: String, kind: EngineKind): OfflinePluginStatus = when {
        kind != EngineKind.OFFLINE_PLUGIN -> OfflinePluginStatus.NOT_APPLICABLE
        OfflineEngineRegistry.supports(code) -> OfflinePluginStatus.RESOURCE_MISSING
        else -> OfflinePluginStatus.PLUGIN_MISSING
    }

    fun parseConfigYaml(
        yamlText: String, engines: Map<String, EngineInfo> = emptyMap(), checkCancelled: () -> Unit = {}
    ): List<Speaker> {
        return compose(yamlText, checkCancelled).fields().flatMap { (group, entries) ->
            val engine = engines[group]
            val voices = entries.sequence().map { it.fields() }
            val types = voices.mapNotNull { it["type"].scalar().toIntOrNull() }
            val kind = classifyEngine(group, JSONObject(engine?.configJson ?: "{}"), types, engine?.kind)
            voices.mapNotNull { fields ->
                checkCancelled()
                fun field(name: String) = fields[name].scalar()
                val code = field("code").ifEmpty { return@mapNotNull null }
                val name = field("name").ifEmpty { return@mapNotNull null }
                val type = field("type").toIntOrNull() ?: if (kind == EngineKind.OFFLINE_PLUGIN) 0 else 1
                val config = privateConfig(fields, speakerPublicFields)
                Speaker(
                    id = if (type == 0) "${group}_$code" else "${group}_${code}_$type",
                    code = code,
                    name = name,
                    avatar = field("avatar"),
                    group = group,
                    groupName = engine?.name ?: group,
                    desc = field("desc"),
                    gender = field("gender").toIntOrNull() ?: 0,
                    locale = field("locale").ifEmpty { "zh-CN" },
                    sampleRate = field("sampleRate").toIntOrNull()?.takeIf { it > 0 } ?: 24000,
                    isOnline = type != 0,
                    speed = field("speed").toFloatOrNull() ?: 1f,
                    pitch = field("pitch").toFloatOrNull() ?: 1f,
                    volume = field("volume").toFloatOrNull() ?: 1f,
                    param = config.optString("param"),
                    extendUI = parseExtendUiJson(config.optString("extendUI"), useInitialValueAsDefault = true),
                    extraJson = config.toString()
                )
            }
        }
    }

    fun parseReplacesYaml(yamlText: String): List<ReplaceRuleDraft> =
        LegacyReplacementTranslator.parseYaml(yamlText)

    fun extractZip(input: InputStream, root: File, checkCancelled: () -> Unit = {}) {
        val entries = hashSetOf<String>()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        ZipInputStream(input.buffered(), Charsets.UTF_8).use { zip ->
            while (true) {
                checkCancelled()
                val entry = zip.nextEntry ?: break
                val path = entry.name.trimEnd('/', '\\')
                val target = containedFile(root, path)
                    ?: error("压缩包包含无效路径：${entry.name}")
                check(entries.add(target.canonicalPath)) { "压缩包包含重复路径：${entry.name}" }
                if (entry.isDirectory) {
                    check(target.mkdirs() || target.isDirectory) { "无法创建目录：$path" }
                } else {
                    val parent = checkNotNull(target.parentFile)
                    check(parent.mkdirs() || parent.isDirectory) { "无法创建目录：$parent" }
                    target.outputStream().buffered().use { output ->
                        while (true) {
                            checkCancelled()
                            val count = zip.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                        }
                    }
                }
                zip.closeEntry()
            }
        }
    }

    fun parseExtractedPack(directory: File, checkCancelled: () -> Unit = {}): ParsedPackResult {
        val root = directory.canonicalFile
        val manifests = root.walkTopDown().onEnter { checkCancelled(); true }.filter { it.isFile && it.name.equals("config.yaml", true) }
            .sortedWith(compareBy({ it.relativeTo(root).invariantSeparatorsPath.count { ch -> ch == '/' } }, { it.path }))
            .toList()
        val engines = linkedMapOf<String, EngineInfo>()
        val speakers = mutableListOf<Speaker>()
        val replaces = mutableListOf<ReplaceRuleDraft>()
        for (manifest in manifests) {
            checkCancelled()
            val dir = checkNotNull(manifest.parentFile)
            val siblings = dir.listFiles().orEmpty().associateBy { it.name.lowercase() }
            val localEngines = (siblings["engines.yaml"] ?: File(root, "engines.yaml"))
                .takeIf { it.isFile }?.readPackText(checkCancelled)?.let { parseEnginesYaml(it, checkCancelled) }.orEmpty()
            for (engine in localEngines) {
                val previous = engines[engine.code]
                if (previous == null || (engine.hasUsableHttpTemplate() && !previous.hasUsableHttpTemplate())) {
                    engines[engine.code] = engine
                }
            }
            val definitions = localEngines.associateBy { it.code }
            speakers += parseConfigYaml(manifest.readPackText(checkCancelled), definitions, checkCancelled).map { speaker ->
                checkCancelled()
                val engineDir = containedFile(dir, speaker.group)?.takeIf { it.isDirectory } ?: dir
                val avatarFile = avatarCandidates(engineDir, speaker).firstOrNull { it.isFile }
                    ?: avatarCandidates(dir, speaker).firstOrNull { it.isFile }
                speaker.copy(
                    resourceDir = engineDir.relativeTo(root).invariantSeparatorsPath,
                    avatarPath = avatarFile?.relativeTo(root)?.invariantSeparatorsPath.orEmpty()
                )
            }
            siblings["replaces.yaml"]?.takeIf { it.isFile }?.let {
                replaces += it.inputStream().use { input -> LegacyReplacementTranslator.readYaml(input, checkCancelled) }
            }
        }
        if (manifests.none { it.parentFile == root }) {
            File(root, "replaces.yaml").takeIf { it.isFile }?.let {
                replaces += it.inputStream().use { input -> LegacyReplacementTranslator.readYaml(input, checkCancelled) }
            }
        }
        val voices = speakers.groupBy { it.group }
        for ((code, group) in voices) {
            val engine = engines[code] ?: EngineInfo(code, group.first().groupName, EngineKind.ONLINE_PROTOCOL, 0,
                note = "来自导入的语音包")
            val types = group.map { voice ->
                JSONObject(voice.extraJson).optString("type").toIntOrNull() ?: if (voice.isOnline) 1 else 0
            }
            val kind = classifyEngine(code, JSONObject(engine.configJson), types, engine.kind)
            val engineDirs = OfflineEngineRegistry.engineDirs(root, group)
            engines[code] = engine.copy(
                kind = kind,
                offlineStatus = OfflineEngineRegistry.statusFor(code, kind, engineDirs)
            )
        }
        return ParsedPackResult(engines.values.toList(), speakers, replaces)
    }

    private fun EngineInfo.hasUsableHttpTemplate(): Boolean =
        kind == EngineKind.HTTP_PLUGIN && HttpTemplateDriver.unavailableReason(this) == null

    private val speakerPublicFields = setOf(
        "code", "name", "avatar", "desc", "gender", "locale", "sampleRate", "speed", "pitch", "volume"
    )

    private fun compose(text: String, checkCancelled: () -> Unit): Node? {
        val options = LoaderOptions().apply {
            tagInspector = TagInspector { it.className.startsWith("org.nobody.") }
            maxAliasesForCollections = 0
        }
        // Only compose YAML nodes. Legacy class tags never reach a constructor.
        return Yaml(options).compose(text.reader().checkingCancellation(checkCancelled))
    }

    private fun Node?.fields(): Map<String, Node> =
        (this as? MappingNode)?.value.orEmpty().associate { it.keyNode.scalar() to it.valueNode }

    private fun Node?.sequence(): List<Node> = (this as? SequenceNode)?.value.orEmpty()

    private fun Node?.scalar(): String = (this as? ScalarNode)?.takeUnless { it.tag == Tag.NULL }?.value.orEmpty()

    private fun Node.jsonValue(): Any = when (this) {
        is MappingNode -> privateConfig(fields(), emptySet())
        is SequenceNode -> JSONArray(value.map { it.jsonValue() })
        else -> scalar().let { value ->
            runCatching {
                when {
                    value.startsWith("{") -> JSONObject(value)
                    value.startsWith("[") -> JSONArray(value)
                    else -> value
                }
            }.getOrDefault(value)
        }
    }

    private fun privateConfig(values: Map<String, Node>, publicKeys: Set<String>): JSONObject =
        JSONObject().apply {
            for ((key, node) in values) {
                if (key !in publicKeys) put(key, node.jsonValue())
            }
        }
}

internal fun JSONObject.objectField(key: String): JSONObject? = when (val value = opt(key)) {
    is JSONObject -> value
    is String -> if (value.isBlank()) null else runCatching { JSONObject(value) }.getOrNull()
    else -> null
}

private fun File.readPackText(checkCancelled: () -> Unit): String =
    bufferedReader(Charsets.UTF_8).checkingCancellation(checkCancelled).use { it.readText() }

internal fun Reader.checkingCancellation(checkCancelled: () -> Unit): Reader = object : FilterReader(this) {
    override fun read(): Int {
        checkCancelled()
        return super.read()
    }

    override fun read(buffer: CharArray, offset: Int, length: Int): Int {
        checkCancelled()
        return super.read(buffer, offset, length)
    }
}
