package com.multitts.next.engine

import android.util.Base64
import com.multitts.next.model.EngineInfo
import com.multitts.next.model.EngineKind
import com.multitts.next.model.Speaker
import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.roundToInt

internal object MsTranslatorDriver : TtsEngineDriver {
    private const val TOKEN_URL = "https://dev.microsofttranslator.com/apps/endpoint?api-version=1.0"
    private const val APP_ID = "MSTranslatorAndroidApp"
    private const val OUTPUT_FORMAT = "audio-24khz-48kbitrate-mono-mp3"
    private const val SIGNING_KEY = "oik6PdDdMnOXemTbwvMn9de/h9lFnfBaCWbGMMZqqoSaQaqUOqjVGm5NqsmjcBI1x+sS9ugjB55HEJWRiFXYFw=="
    private val regionPattern = Regex("[a-zA-Z0-9-]+")
    private val tokenLock = ReentrantLock()
    private val anonymousClientId = UUID.randomUUID().toString().replace("-", "").take(16)
    private var cachedToken: Authorization? = null

    private data class Authorization(val token: String, val region: String, val expiresAt: Long)

    override val capabilities = DriverCapabilities(requiresNetwork = true, tuningPitchRange = 0.5f..1.5f)
    override fun supports(engine: EngineInfo) = engine.code == "mstrans" && engine.kind != EngineKind.OFFLINE_PLUGIN

    override fun synthesize(request: DriverRequest): SynthesisAudio = request.logOnline {
        val token = request.cancelToken
        val deadline = OnlineDeadline(ONLINE_TIMEOUT_MS, token, "微软翻译请求超时")
        val ssml = ssml(request.speaker, request.text)
        synthesizeMicrosoftSentence(
            deadline,
            authorize = { rejected: Authorization?, budget -> authorization(token, budget, rejected) },
            speech = { auth, budget -> speech(auth, ssml, token, budget) },
            decode = { audio, budget ->
                val decoding = DriverCancelToken()
                token.onCancel(decoding::cancel).use {
                    budget.closeOnStop(decoding::cancel) {
                        val gain = finiteTuning(request.speaker.volume, 0f..2f).coerceAtLeast(1f)
                        PcmPipeline.tuneUpstream(TtsRuntimeHub.resolveCacheDir(), audio, 1f, gain, decoding)
                    }
                }
            }
        )
    }

    private fun speech(auth: Authorization, ssml: String, cancel: DriverCancelToken, deadline: OnlineDeadline): OnlineResponse =
        onlineRequest("https://${auth.region}.tts.speech.microsoft.com/cognitiveservices/v1", cancel, "POST",
            mapOf("Authorization" to auth.token, "X-Microsoft-OutputFormat" to OUTPUT_FORMAT,
                "Content-Type" to "application/ssml+xml", "User-Agent" to APP_ID), ssml, deadline = deadline)

    private fun authorization(cancel: DriverCancelToken, deadline: OnlineDeadline, rejected: Authorization?): Authorization {
        while (!tokenLock.tryLock(minOf(100, deadline.remainingMillis()).toLong(), TimeUnit.MILLISECONDS)) {
            // Wait in short intervals so cancellation is observed while another request holds the lock.
        }
        try {
            deadline.remainingMillis()
            if (rejected != null && cachedToken === rejected) cachedToken = null
            cachedToken?.takeIf { it.expiresAt > System.currentTimeMillis() }?.let { return it }
            val locale = Locale.getDefault()
            val traceId = UUID.randomUUID().toString()
            val response = onlineRequest(TOKEN_URL, cancel, "POST", mapOf(
                "Accept-Language" to locale.language,
                "X-ClientVersion" to "4.0.542a 2b44aba79",
                "X-UserId" to anonymousClientId,
                "X-HomeGeographicRegion" to locale.toLanguageTag(),
                "X-ClientTraceId" to traceId,
                "X-MT-Signature" to signature(Date(), UUID.randomUUID().toString().replace("-", "")),
                "User-Agent" to "okhttp/4.5.0", "Content-Type" to "application/json; charset=utf-8"
            ), "", limit = 64 * 1024, deadline = deadline).requireSuccess()
            val json = runCatching { JSONObject(response.bytes.decodeToString()) }.getOrNull()
            val token = json?.optString("t").orEmpty()
            val region = json?.optString("r").orEmpty()
            if (token.isBlank() || !regionPattern.matches(region)) {
                throw UpstreamException(response.status, "微软翻译未返回有效令牌和区域")
            }
            val now = System.currentTimeMillis()
            val expiresAt = runCatching {
                val claims = JSONObject(Base64.decode(token.removePrefix("Bearer ").split('.')[1],
                    Base64.URL_SAFE or Base64.NO_WRAP).decodeToString())
                claims.getLong("exp") * 1000L - 60_000
            }.getOrDefault(now + 8 * 60_000L)
            val header = if (token.startsWith("Bearer ", true)) token else "Bearer $token"
            return Authorization(header, region, expiresAt).also { cachedToken = it }
        } finally {
            tokenLock.unlock()
        }
    }

    internal fun signature(time: Date, random: String): String {
        val formatter = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss", Locale.US)
        formatter.timeZone = TimeZone.getTimeZone("GMT")
        val timestamp = formatter.format(time).lowercase(Locale.US) + "GMT"
        val endpoint = URLEncoder.encode(TOKEN_URL.substringAfter("://"), "UTF-8")
        val data = "$APP_ID$endpoint$timestamp$random".lowercase(Locale.US)
        val mac = Mac.getInstance("HmacSHA256").apply {
            init(SecretKeySpec(Base64.decode(SIGNING_KEY, Base64.NO_WRAP), "HmacSHA256"))
        }
        val signature = Base64.encodeToString(mac.doFinal(data.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        return "$APP_ID::$signature::$timestamp::$random"
    }

    internal fun ssml(speaker: Speaker, text: String): String {
        val params = speaker.resolvedParams()
        val voice = params.firstOrNull().orEmpty().ifBlank { speaker.code }
        val role = params.getOrNull(1).orEmpty().takeUnless { it.equals("default", true) }.orEmpty()
        val style = params.getOrNull(2).orEmpty().takeUnless { it.equals("default", true) }.orEmpty()
        val degree = params.getOrNull(3)?.toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(0.01f, 2f)
        val language = params.getOrNull(4).orEmpty().takeUnless { it.equals("default", true) }.orEmpty()
        val content = if (language.isBlank()) xmlEscape(text)
            else "<lang xml:lang=\"${xmlEscape(language)}\">${xmlEscape(text)}</lang>"
        val prosody = "<prosody rate=\"${relativePercent(speaker.speed, 0.4f..2.5f)}\" " +
            "pitch=\"${relativePercent(speaker.pitch, capabilities.tuningPitchRange)}\" " +
            "volume=\"${(finiteTuning(speaker.volume, 0f..1f) * 100).roundToInt()}\">$content</prosody>"
        val expressed = if (style.isEmpty() && role.isEmpty()) prosody else {
            val roleAttribute = if (role.isEmpty()) "" else " role=\"${xmlEscape(role)}\""
            val degreeAttribute = if (degree == null) "" else " styledegree=\"$degree\""
            "<mstts:express-as style=\"${xmlEscape(style.ifEmpty { "general" })}\"$roleAttribute$degreeAttribute>" +
                "$prosody</mstts:express-as>"
        }
        return "<speak version=\"1.0\" xmlns=\"http://www.w3.org/2001/10/synthesis\" " +
            "xmlns:mstts=\"https://www.w3.org/2001/mstts\" xml:lang=\"${xmlEscape(speaker.locale.ifBlank { "en-US" })}\">" +
            "<voice name=\"${xmlEscape(voice)}\">$expressed</voice></speak>"
    }
}

internal fun <A, T> synthesizeMicrosoftSentence(
    deadline: OnlineDeadline,
    authorize: (A?, OnlineDeadline) -> A,
    speech: (A, OnlineDeadline) -> OnlineResponse,
    decode: (SynthesisAudio.Encoded, OnlineDeadline) -> T
): T {
    val credentials = authorize(null, deadline)
    val first = speech(credentials, deadline)
    val response = if (first.status == 401 || first.status == 403) {
        deadline.remainingMillis()
        speech(authorize(credentials, deadline), deadline)
    } else first
    deadline.remainingMillis()
    return decode(response.requireAudio(discardUpstreamText = true), deadline).also { deadline.remainingMillis() }
}

internal object VolcTranslatorDriver : TtsEngineDriver {
    override val capabilities = DriverCapabilities(
        requiresNetwork = true, supportsPitch = false,
        tuningSpeedRange = 0.5f..3f, playbackSpeedRange = 0.4f..5f
    )
    override fun supports(engine: EngineInfo) = engine.code == "huoshan" && engine.kind != EngineKind.OFFLINE_PLUGIN

    override fun synthesize(request: DriverRequest): SynthesisAudio = request.logOnline {
        val (speaker, _, _, text) = request
        val token = request.cancelToken
        val mode = if (speaker.param.contains("web", ignoreCase = true)) "web" else "crx"
        val body = JSONObject().put("speaker", speaker.code).put("text", text)
            .put("language", speaker.locale.substringBefore('-').ifBlank { "zh" })
        val response = onlineRequest("https://translate.volcengine.com/$mode/tts/v1/", token, "POST",
            mapOf("Content-Type" to "application/json", "Accept" to "application/json",
                "Origin" to "chrome-extension://klgfhbiooeogdfodpopgppeadghjjemk",
                "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/133.0.0.0 Safari/537.36"),
            body.toString()).requireSuccess()
        val data = runCatching {
            JSONObject(response.bytes.decodeToString()).getJSONObject("audio").getString("data")
        }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: throw UpstreamException(response.status, "火山翻译未返回音频 · ${response.summary()}")
        val decoded = runCatching { decodeOnlineBase64(data) }.getOrNull()
        val audio = decoded?.let(::detectOnlineAudio)
            ?: throw UpstreamException(response.status, "火山翻译未返回有效的音频")
        tuneAudio(TtsRuntimeHub.resolveCacheDir(), audio, speaker, token)
    }

    internal fun tuneAudio(cacheDir: java.io.File, audio: SynthesisAudio, speaker: Speaker, token: DriverCancelToken): SynthesisAudio {
        val speed = finiteTuning(speaker.speed, capabilities.playbackSpeedRange)
        val volume = finiteTuning(speaker.volume, 0f..2f)
        if (speed == 1f && volume == 1f) return audio
        return PcmPipeline.tuneUpstream(cacheDir, audio, speed, volume, token)
    }
}

internal fun finiteTuning(value: Float, range: ClosedFloatingPointRange<Float>): Float =
    (value.takeIf { it.isFinite() } ?: 1f).coerceIn(range)

internal fun relativePercent(value: Float, range: ClosedFloatingPointRange<Float>): String {
    val percentage = ((finiteTuning(value, range) - 1f) * 100).roundToInt()
    return (if (percentage >= 0) "+" else "") + "$percentage%"
}

internal fun xmlEscape(value: String): String = buildString {
    var offset = 0
    while (offset < value.length) {
        val code = value.codePointAt(offset)
        offset += Character.charCount(code)
        when (code) {
            38 -> append("&amp;")
            60 -> append("&lt;")
            62 -> append("&gt;")
            34 -> append("&quot;")
            39 -> append("&apos;")
            9, 10, 13, in 0x20..0xD7FF, in 0xE000..0xFFFD, in 0x10000..0x10FFFF -> appendCodePoint(code)
        }
    }
}
