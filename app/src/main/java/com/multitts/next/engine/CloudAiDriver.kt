package com.multitts.next.engine

import com.multitts.next.model.EngineKey
import com.multitts.next.model.EngineInfo
import com.multitts.next.model.EngineKind
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap
import okhttp3.HttpUrl
import org.json.JSONArray
import org.json.JSONObject

private val cloudDriver = CloudDriver()

internal object CloudAiDriver : TtsEngineDriver by cloudDriver {
    fun discover(draft: CloudEngineDraft, token: DriverCancelToken) = cloudDriver.discover(draft, token)

    fun forget(key: EngineKey) = cloudDriver.forget(key)
}

internal class CloudDriver(
    private val timeoutMs: Int = ONLINE_TIMEOUT_MS,
    private val cacheDir: () -> File = { TtsRuntimeHub.resolveCacheDir() }
) : TtsEngineDriver {
    private val rings = ConcurrentHashMap<EngineKey, CloudKeyRing>()

    override val capabilities = DriverCapabilities(
        requiresNetwork = true, supportsPitch = false,
        tuningSpeedRange = 0.5f..3f, playbackSpeedRange = 0.4f..5f
    )

    override fun supports(engine: EngineInfo) = engine.kind == EngineKind.CLOUD_AI

    override fun unavailableReason(engine: EngineInfo): String? =
        runCatching { CloudEngineDraft.from(engine, emptyList()).connectionError() }
            .getOrElse { "云端引擎配置无效" }

    fun forget(key: EngineKey) {
        rings.remove(key)
    }

    override fun synthesize(request: DriverRequest): SynthesisAudio {
        val draft = CloudEngineDraft.from(request.engine, emptyList())
        val keys = draft.keys
        draft.connectionError()?.let { throw IllegalArgumentException(it) }
        return request.logOnline(redact = { redactCloudText(it, keys) }) {
            val token = request.cancelToken
            val deadline = OnlineDeadline(timeoutMs, token, "云端请求超时")
            val (audio, localSpeed) = safeCloudRequest(token) {
                val base = checkNotNull(parseCloudBaseUrl(draft.baseUrl))
                val ring = rings.getOrPut(EngineKey(request.speaker.packId, request.engine.code), ::CloudKeyRing)
                ring.run(keys, deadline) { key, index ->
                    if (key != null) RuntimeLog.append("INFO", "CloudAI", "请求使用 Key #$index/${keys.size}")
                    synthesizeWithKey(base, draft, keys, key, request, deadline)
                }
            }
            val gain = finiteTuning(request.speaker.volume, 0f..2f)
            val tuningToken = DriverCancelToken()
            deadline.closeOnStop(tuningToken::cancel) {
                PcmPipeline.tuneUpstream(cacheDir(), audio, localSpeed, gain, tuningToken)
            }
        }
    }

    private fun synthesizeWithKey(
        base: HttpUrl,
        draft: CloudEngineDraft,
        keys: List<String>,
        key: String?,
        request: DriverRequest,
        deadline: OnlineDeadline
    ): Pair<SynthesisAudio, Float> {
        val protocol = draft.preset.protocol
        val headers = authHeaders(protocol, key).toMutableMap().apply {
            put("Content-Type", "application/json; charset=utf-8")
        }
        val token = request.cancelToken
        val voice = request.speaker.code
        val text = request.text
        val speed = finiteTuning(request.speaker.speed, capabilities.playbackSpeedRange)
        var localSpeed = speed
        val response = when (protocol) {
            CloudProtocol.OPENAI_COMPAT -> {
                val endpoint = base.withSuffix("audio", "speech")
                val isGlm = draft.preset == CloudPreset.GLM
                val remoteSpeed = if (isGlm) speed.coerceIn(0.5f, 2f) else speed.coerceIn(0.25f, 4f)
                val body = JSONObject().put("model", draft.model).put("input", text).put("voice", voice)
                    .put("response_format", if (isGlm) "wav" else "mp3").put("speed", remoteSpeed.toDouble())
                if (draft.preset.supportsInstructions && draft.instructions.isNotBlank()) {
                    body.put("instructions", draft.instructions)
                }
                val first = post(endpoint, body, headers, token, deadline)
                if (first.status in setOf(400, 422) && first.summary().contains("speed", true)) {
                    post(endpoint, body.apply { remove("speed") }, headers, token, deadline)
                } else {
                    localSpeed = speed / remoteSpeed
                    first
                }
            }
            CloudProtocol.DASHSCOPE -> post(
                base, JSONObject().put("model", draft.model)
                    .put("input", JSONObject().put("text", text).put("voice", voice)), headers, token, deadline
            )
            CloudProtocol.GEMINI -> {
                val model = draft.model.removePrefix("models/")
                val part = JSONObject().put("text", text)
                if (draft.instructions.isNotBlank()) {
                    if (model.startsWith("gemini-2.5-")) {
                        part.put("text", "${draft.instructions}\n\n$text")
                    } else {
                        part.put("speechMetadata", JSONObject().put("style", draft.instructions))
                    }
                }
                val speech = JSONObject().put("voiceConfig", JSONObject().put("prebuiltVoiceConfig",
                    JSONObject().put("voiceName", voice)))
                val body = JSONObject().put("contents", JSONArray().put(JSONObject()
                    .put("parts", JSONArray().put(part))))
                    .put("generationConfig", JSONObject().put("responseModalities", JSONArray().put("AUDIO"))
                        .put("speechConfig", speech))
                post(base.withSuffix("models", "$model:generateContent"), body, headers, token, deadline)
            }
            CloudProtocol.FISH_AUDIO -> {
                headers["model"] = draft.model
                val body = JSONObject().put("text", text).put("format", "mp3")
                if (voice.isNotBlank()) body.put("reference_id", voice)
                post(base.withSuffix("tts"), body, headers, token, deadline)
            }
        }
        response.checkCloudStatus()
        response.rejectEchoedKeys(keys)
        val audio = when (protocol) {
            CloudProtocol.DASHSCOPE -> {
                val audio = JSONObject(response.bytes.decodeToString()).getJSONObject("output").getJSONObject("audio")
                val data = if (!audio.isNull("data")) audio.optString("data") else ""
                if (data.isNotBlank()) decodeOnlineBase64(data).excludesCloudKeys(keys, response.status).cloudAudio()
                else {
                    val url = parseCloudAudioUrl(audio.getString("url"), keys)
                        ?: throw IOException("上游返回无效的音频地址")
                    onlineRequest(url.toString(), token, deadline = deadline)
                        .also {
                            it.checkCloudStatus()
                            it.rejectEchoedKeys(keys)
                        }.bytes.cloudAudio()
                }
            }
            CloudProtocol.GEMINI -> geminiAudio(response.bytes, keys, response.status)
            else -> response.bytes.cloudAudio()
        }
        deadline.remainingMillis()
        return audio to localSpeed
    }

    fun discover(draft: CloudEngineDraft, token: DriverCancelToken): List<CloudVoice> {
        require(draft.preset.protocol == CloudProtocol.OPENAI_COMPAT) { "此协议不支持拉取远端音色" }
        draft.connectionError()?.let { throw IllegalStateException(it) }
        return safeCloudRequest(token) { discoverValidated(draft, token) }
    }

    private fun discoverValidated(draft: CloudEngineDraft, token: DriverCancelToken): List<CloudVoice> {
        val keys = draft.keys
        val base = checkNotNull(parseCloudBaseUrl(draft.baseUrl)).withoutSuffix("audio", "speech")
        val urls = listOf(base.withSuffix("voices"), base.withSuffix("audio", "voices"),
            base.withoutSuffix("v1").withSuffix("api", "voices")).distinct()
        val deadline = OnlineDeadline(timeoutMs, token, "拉取远端音色超时")
        var notFound: UpstreamException? = null
        var invalidResponse: CloudResponseException? = null
        for (url in urls) {
            var rejected: UpstreamException? = null
            try {
                val response = CloudKeyRing().run(keys, deadline) { key, _ ->
                    try {
                        onlineRequest(url.toString(), token, headers = authHeaders(draft.preset.protocol, key),
                            limit = 256 * 1024, deadline = deadline).also { it.checkCloudStatus() }
                    } catch (error: UpstreamException) {
                        if (error.status != 404 && rejected == null) rejected = error
                        throw error
                    }
                }
                try {
                    return parseVoiceList(response.bytes.decodeToString(), keys)
                } catch (error: CloudResponseException) {
                    rejected?.let { throw it }
                    invalidResponse = invalidResponse ?: error
                }
            } catch (error: UpstreamException) {
                if (error.status != 404) throw error
                rejected?.let { throw it }
                notFound = error
            }
        }
        throw invalidResponse ?: notFound ?: CloudResponseException("未找到可用的远端音色接口")
    }

    private fun post(
        endpoint: HttpUrl, body: JSONObject, headers: Map<String, String>, token: DriverCancelToken,
        deadline: OnlineDeadline
    ) = onlineRequest(endpoint.toString(), token, "POST", headers, body.toString(), deadline = deadline)

    private fun geminiAudio(bytes: ByteArray, keys: List<String>, status: Int): SynthesisAudio {
        val parts = JSONObject(bytes.decodeToString()).getJSONArray("candidates").getJSONObject(0)
            .getJSONObject("content").getJSONArray("parts")
        val inline = (0 until parts.length()).firstNotNullOfOrNull { index ->
            parts.optJSONObject(index)?.let { it.optJSONObject("inlineData") ?: it.optJSONObject("inline_data") }
        } ?: throw IOException("上游未返回音频")
        val audio = decodeOnlineBase64(inline.getString("data")).excludesCloudKeys(keys, status)
        val mime = inline.optString("mimeType", inline.optString("mime_type"))
        return when (mime.substringBefore(';').trim().lowercase()) {
            "audio/l16", "audio/pcm" -> {
                val parameters = mime.split(';').drop(1)
                fun parameter(name: String, default: Int): Int? {
                    val value = parameters.firstOrNull { it.substringBefore('=').trim().equals(name, ignoreCase = true) }
                        ?: return default
                    return value.substringAfter('=', "").trim().trim('"').toIntOrNull()
                }
                val rate = parameter("rate", 24_000)
                val channels = parameter("channels", 1)
                if (rate == null || channels == null || !isSupportedPcm16Format(rate, channels) ||
                    audio.isEmpty() || audio.size % (channels * 2) != 0) {
                    throw IOException("上游返回无效的 PCM16 音频")
                }
                SynthesisAudio.Pcm16(audio, rate, channels)
            }
            else -> audio.cloudAudio()
        }
    }
}

internal fun redactCloudText(value: String, keys: List<String>): String =
    keys.sortedByDescending { it.length }.fold(value) { result, key -> result.replace(key, "••••") }

private fun authHeaders(protocol: CloudProtocol, key: String?): Map<String, String> = when {
    key == null -> emptyMap()
    protocol == CloudProtocol.GEMINI -> mapOf("x-goog-api-key" to key)
    else -> mapOf("Authorization" to "Bearer $key")
}

private fun HttpUrl.withSuffix(vararg suffix: String): HttpUrl {
    val base = pathSegments.dropLastWhile(String::isEmpty)
    val path = if (base.takeLast(suffix.size) == suffix.toList()) base else base + suffix
    return newBuilder().encodedPath("/").apply { path.forEach { addPathSegment(it) } }.build()
}

private fun HttpUrl.withoutSuffix(vararg suffix: String): HttpUrl {
    val base = pathSegments.dropLastWhile(String::isEmpty)
    if (base.takeLast(suffix.size) != suffix.toList()) return this
    return newBuilder().encodedPath("/").apply { base.dropLast(suffix.size).forEach { addPathSegment(it) } }.build()
}

private fun OnlineResponse.checkCloudStatus() {
    if (status in 200..299) return
    val summary = when (status) {
        400, 422 -> "上游拒绝请求，请检查模型、音色和请求参数"
        401, 403 -> "上游鉴权失败，请检查 API Key 和权限"
        404 -> "上游接口或模型不存在"
        429 -> "上游限流或配额不足"
        in 500..599 -> "上游服务暂时不可用"
        else -> "上游请求失败"
    }
    throw UpstreamException(status, summary)
}

private class CloudResponseException(message: String) : IOException(message)

private fun OnlineResponse.rejectEchoedKeys(keys: List<String>) {
    // ISO-8859-1 preserves each byte, including ASCII keys embedded in an audio container.
    bytes.excludesCloudKeys(keys, status)
}

private fun ByteArray.excludesCloudKeys(keys: List<String>, status: Int): ByteArray {
    if (keys.isNotEmpty() && containsKey(toString(Charsets.ISO_8859_1), keys)) {
        throw UpstreamException(status, "上游成功响应包含 API Key，已丢弃")
    }
    return this
}

private fun ByteArray.cloudAudio() =
    detectOnlineAudio(this) ?: throw IOException("上游响应缺少有效的 WAV、MP3 或 OGG 音频")

private inline fun <T> safeCloudRequest(token: DriverCancelToken, block: () -> T): T = try {
    block()
} catch (error: CancellationException) {
    throw error
} catch (error: UpstreamException) {
    throw error
} catch (_: InterruptedIOException) {
    token.throwIfCancelled()
    throw SocketTimeoutException("云端请求超时")
} catch (error: CloudResponseException) {
    throw error
} catch (error: Exception) {
    token.throwIfCancelled()
    val message = httpRequestFailureMessage(error) ?: when (error) {
        is org.json.JSONException -> "云端响应格式解析失败"
        else -> "云端连接失败或上游响应无效，请检查服务地址和返回格式"
    }
    throw IOException(message)
}

internal fun parseVoiceList(text: String, keys: List<String>): List<CloudVoice> {
    val value = runCatching {
        if (text.trimStart().startsWith('[')) JSONArray(text) else JSONObject(text).let {
            it.optJSONArray("voices") ?: it.optJSONArray("data")
        }
    }.getOrNull() ?: throw CloudResponseException("接口格式解析失败")
    if (value.length() == 0) throw CloudResponseException("远端音色列表为空")
    val voices = linkedMapOf<String, CloudVoice>()
    val budget = CloudVoiceBudget()
    for (index in 0 until value.length()) {
        if (voices.size == CLOUD_VOICE_MAX_COUNT) break
        val voice = when (val item = value.opt(index)) {
            is String -> CloudVoice(item.trim(), item.trim())
            is JSONObject -> {
                val name = item.optString("name").trim()
                val code = item.optString("id").trim().ifBlank { item.optString("voice_id").trim() }.ifBlank { name }
                val gender = item.optString("gender").lowercase() in setOf("1", "male", "m", "男", "男声")
                CloudVoice(code, name.ifBlank { code }, if (gender) 1 else 0)
            }
            else -> continue
        }
        if (voice.code in voices || cloudVoiceIdError(voice.code, false) != null ||
            cloudVoiceNameError(voice.name) != null || containsKey(voice.code, keys) ||
            containsKey(voice.name, keys)) continue
        if (!budget.add(voice)) continue
        voices[voice.code] = voice
    }
    if (voices.isEmpty()) throw CloudResponseException("过滤后无有效音色")
    return voices.values.toList()
}
