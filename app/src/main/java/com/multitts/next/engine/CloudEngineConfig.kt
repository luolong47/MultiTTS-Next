package com.multitts.next.engine

import com.multitts.next.model.EngineInfo
import com.multitts.next.model.EngineKind
import com.multitts.next.model.Speaker
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject

internal enum class CloudProtocol {
    OPENAI_COMPAT, DASHSCOPE, GEMINI, FISH_AUDIO
}

internal data class CloudVoice(val code: String, val name: String, val gender: Int = 0) {
    fun toSpeaker(packId: String, engine: EngineInfo) = Speaker(
        id = "$packId:$code", code = code, name = name, group = engine.code,
        groupName = engine.name, gender = gender, packId = packId, packDir = "packs/$packId"
    )
}

internal enum class CloudPreset(
    val label: String,
    val protocol: CloudProtocol,
    val baseUrl: String,
    val model: String,
    private val recommended: List<CloudVoice>,
    val keyOptional: Boolean = false,
    val supportsInstructions: Boolean = false
) {
    OPENAI("OpenAI Speech", CloudProtocol.OPENAI_COMPAT, "https://api.openai.com/v1", "gpt-4o-mini-tts",
        voices("alloy ash coral echo fable nova onyx sage shimmer", "ash echo fable onyx"), supportsInstructions = true),
    GLM("智谱 GLM-TTS", CloudProtocol.OPENAI_COMPAT, "https://open.bigmodel.cn/api/paas/v4", "glm-tts",
        voices("tongtong chuichui xiaochen jam kazi douji luodo", "chuichui xiaochen jam")),
    DASHSCOPE("阿里百炼", CloudProtocol.DASHSCOPE,
        "https://dashscope.aliyuncs.com/api/v1/services/aigc/multimodal-generation/generation", "qwen3-tts-flash",
        voices("Cherry Ethan Chelsie Serena", "Ethan")),
    GEMINI("Gemini", CloudProtocol.GEMINI, "https://generativelanguage.googleapis.com/v1beta",
        "gemini-3.8-flash-tts", voices("Kore Puck Zephyr Aoede Fenrir Charon Leda Orus", "Puck Fenrir Charon Orus"),
        supportsInstructions = true),
    FISH("Fish Audio", CloudProtocol.FISH_AUDIO, "https://api.fish.audio/v1", "s1",
        listOf(CloudVoice("", "默认音色"))),
    COMPAT("OpenAI 兼容", CloudProtocol.OPENAI_COMPAT, "", "", emptyList(), keyOptional = true, supportsInstructions = true);

    fun draft() = CloudEngineDraft(this, label, baseUrl, model, voices = recommended)
}

private fun voices(codes: String, male: String) =
    codes.split(' ').map { CloudVoice(it, it, if (it in male.split(' ')) 1 else 0) }

internal data class CloudEngineDraft(
    val preset: CloudPreset,
    val name: String,
    val baseUrl: String,
    val model: String,
    val apiKeys: String = "",
    val instructions: String = "",
    val voices: List<CloudVoice> = emptyList()
) {
    val keys get() = parseCloudKeys(apiKeys)

    fun baseUrlError(): String? {
        if ('?' in baseUrl) return "Base URL 不能包含查询参数（?），请将凭据填入 API Key"
        val url = parseCloudBaseUrl(baseUrl) ?: return "请输入有效的 HTTP 或 HTTPS Base URL，凭据请填入 API Key"
        if (!url.isHttps && keys.isNotEmpty() && !isLocalCloudHost(url.host)) {
            return "填写 API Key 时，公网 Base URL 必须使用 HTTPS"
        }
        return null
    }

    fun keyError(): String? {
        val configured = keys
        return when {
            configured.any { key -> key.any { it.code !in 33..126 } } -> "API Key 包含空白或非法字符"
            configured.isEmpty() && !preset.keyOptional -> "请至少填写一个 API Key"
            else -> null
        }
    }

    fun sizeError(): String? = CLOUD_CONFIG_LIMIT_MESSAGE.takeUnless {
        cloudConfigFits(apiKeys, name, baseUrl, model, instructions) && cloudConfigFits(configJson())
    }

    fun connectionError(): String? = sizeError() ?: baseUrlError() ?: keyError() ?: modelError()

    fun voiceError(voices: List<CloudVoice>) = cloudVoicesError(voices, preset == CloudPreset.FISH, keys)

    fun nameError(): String? = when {
        name.isBlank() -> "请输入引擎名称"
        containsKey(name, keys) -> "引擎名称不能包含 API Key"
        else -> null
    }

    fun modelError(): String? = when {
        model.isBlank() -> "请输入模型 ID"
        model.any { it.isISOControl() } -> "模型 ID 包含非法字符"
        else -> null
    }

    fun validationError(): String? = connectionError() ?: nameError() ?: voiceError(voices)

    fun configJson() = JSONObject().put("preset", preset.name).put("baseUrl", baseUrl.trim())
        .put("model", model.trim()).put("apiKeys", JSONArray(keys))
        .apply { if (preset != CloudPreset.GLM) put("instructions", if (preset.supportsInstructions) instructions.trim() else "") }
        .toString()

    fun toEngine(code: String, enabled: Boolean = true) = EngineInfo(
        code, name.trim(), EngineKind.CLOUD_AI, voices.size, enabled, note = preset.label, configJson = configJson()
    )

    override fun toString(): String = "CloudEngineDraft(${preset.name})"

    companion object {
        fun from(engine: EngineInfo, speakers: List<Speaker>): CloudEngineDraft {
            val config = JSONObject(engine.configJson)
            val keys = config.optJSONArray("apiKeys")
            return CloudEngineDraft(
                CloudPreset.valueOf(config.getString("preset")), engine.name, config.getString("baseUrl"),
                config.getString("model"),
                if (keys == null) "" else List(keys.length()) { keys.getString(it) }.joinToString("\n"),
                config.optString("instructions"), speakers.map { CloudVoice(it.code, it.name, it.gender) }
            )
        }
    }
}

internal const val CLOUD_PACK_SOURCE = "cloud_ai"
internal const val CLOUD_CONFIG_LIMIT_MESSAGE = "云端引擎配置不能超过 256 KiB"
internal const val CLOUD_VOICE_ID_MAX_BYTES = 160
internal const val CLOUD_VOICE_NAME_MAX_BYTES = 120
internal const val CLOUD_VOICE_MAX_COUNT = 512
internal const val CLOUD_VOICE_MAX_BYTES = 64 * 1024

internal fun cloudVoiceIdError(code: String, allowEmpty: Boolean): String? = when {
    !allowEmpty && code.isBlank() -> "请输入音色 ID"
    !fitsUtf8(code, CLOUD_VOICE_ID_MAX_BYTES) -> "音色 ID 不能超过 $CLOUD_VOICE_ID_MAX_BYTES 字节"
    else -> null
}

internal fun cloudVoiceNameError(name: String): String? = when {
    name.isBlank() -> "请输入音色显示名"
    !fitsUtf8(name, CLOUD_VOICE_NAME_MAX_BYTES) -> "音色显示名不能超过 $CLOUD_VOICE_NAME_MAX_BYTES 字节"
    else -> null
}

internal class CloudVoiceBudget {
    private var total = 0
    fun add(voice: CloudVoice): Boolean {
        val bytes = cloudVoiceBytes(voice.code, voice.name)
        if (total + bytes > CLOUD_VOICE_MAX_BYTES) return false
        total += bytes
        return true
    }
}

internal fun cloudVoicesError(voices: List<CloudVoice>, allowEmptyId: Boolean, keys: List<String>): String? {
    if (voices.isEmpty()) return "请至少保留一个音色"
    if (voices.size > CLOUD_VOICE_MAX_COUNT) return "最多可添加 $CLOUD_VOICE_MAX_COUNT 个音色"
    val codes = hashSetOf<String>()
    val budget = CloudVoiceBudget()
    for (voice in voices) {
        val (code, name) = voice
        cloudVoiceIdError(code, allowEmptyId)?.let { return it }
        cloudVoiceNameError(name)?.let { return it }
        if (!codes.add(code.trim())) return "音色 ID 已存在"
        if (containsKey(code, keys) || containsKey(name, keys)) return "音色资料不能包含 API Key"
        if (!budget.add(voice)) return "音色 ID 和显示名合计不能超过 64 KiB"
    }
    return null
}

private fun cloudVoiceBytes(code: String, name: String): Int =
    code.toByteArray(Charsets.UTF_8).size + name.toByteArray(Charsets.UTF_8).size

private fun fitsUtf8(value: String, maxBytes: Int) =
    value.length <= maxBytes && value.toByteArray(Charsets.UTF_8).size <= maxBytes

internal fun cloudConfigFits(vararg values: String) =
    values.sumOf { it.toByteArray(Charsets.UTF_8).size.toLong() } <= 256 * 1024

internal fun parseCloudKeys(input: String): List<String> = input.lineSequence().map(String::trim)
    .filterNot { it.startsWith('#') }
    .flatMap { it.splitToSequence(',') }.map(String::trim)
    .filter { it.isNotEmpty() && !it.startsWith('#') }.distinct().toList()

internal fun containsKey(value: String, keys: List<String>) = keys.any { it in value }

internal fun parseCloudBaseUrl(value: String): HttpUrl? =
    parseCloudHttpUrl(value.trim())?.takeIf { it.encodedQuery == null }

private fun isLocalCloudHost(host: String): Boolean {
    if (host == "localhost" || host == "::1") return true
    if (':' in host) {
        val prefix = host.substringBefore(':').toIntOrNull(16) ?: return false
        return prefix in 0xfc00..0xfdff
    }
    val parts = host.split('.')
    if (parts.size != 4 || parts.any { part ->
        part.isEmpty() || part.any { it !in '0'..'9' } || part.toIntOrNull() !in 0..255
    }) return false
    val first = parts[0].toInt()
    val second = parts[1].toInt()
    return first == 127 || first == 10 || (first == 172 && second in 16..31) || (first == 192 && second == 168)
}

internal fun parseCloudAudioUrl(value: String, keys: List<String>): HttpUrl? = parseCloudHttpUrl(value)?.takeIf { url ->
    !containsKey(url.encodedQuery.orEmpty(), keys) && !containsKey(url.query.orEmpty(), keys)
}

private fun parseCloudHttpUrl(value: String): HttpUrl? = value.toHttpUrlOrNull()?.takeIf {
    it.username.isEmpty() && it.password.isEmpty() && it.fragment == null
}
