package com.multitts.next.engine

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import com.multitts.next.model.Speaker
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.ProtocolException
import java.net.URL
import java.net.UnknownHostException
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

internal const val ONLINE_AUDIO_LIMIT = 10 * 1024 * 1024
internal const val ONLINE_TIMEOUT_MS = 20_000

private val onlineClient = OkHttpClient.Builder()
    .followRedirects(false)
    .followSslRedirects(false)
    .retryOnConnectionFailure(false)
    .connectTimeout(ONLINE_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
    .readTimeout(ONLINE_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
    .writeTimeout(ONLINE_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
    .addInterceptor { chain ->
        val request = chain.request()
        val deadline = request.tag(OnlineDeadline::class.java)
        if (deadline == null) chain.proceed(request)
        else chain.withReadTimeout(deadline.remainingMillis(), TimeUnit.MILLISECONDS).proceed(request)
    }
    .build()

internal fun hasOnlineNetwork(context: Context?): Boolean {
    val manager = context?.getSystemService(ConnectivityManager::class.java) ?: return false
    val network = manager.activeNetwork ?: return false
    return manager.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
}

internal class UpstreamException(val status: Int, val summary: String) :
    IOException("HTTP $status · $summary")

internal fun httpRequestFailureMessage(error: Throwable): String? = when (error) {
    is UnknownHostException -> "无法解析服务域名，请检查地址和 DNS"
    is ConnectException -> "无法连接服务，请检查地址和端口"
    is NoRouteToHostException -> "无法访问服务，请检查网络连接"
    is SSLException -> "TLS 连接失败，请检查服务证书"
    is InterruptedIOException -> "上游请求超时"
    is ProtocolException -> "上游 HTTP 响应格式无效"
    else -> null
}

internal data class OnlineResponse(val status: Int, val contentType: String?, val bytes: ByteArray) {
    fun requireSuccess(): OnlineResponse {
        if (status !in 200..299) throw UpstreamException(status, summary())
        return this
    }

    fun summary(): String = if (status == 401 || status == 403) credentialSafeSummary()
    else bytes.decodeToString(endIndex = minOf(bytes.size, 800))
        .replace(Regex("[\\p{Cc}\\s]+"), " ").trim().take(200).ifBlank { "上游响应为空" }

    fun credentialSafeSummary(): String = when (status) {
        in 200..299 -> "上游响应缺少有效的 WAV、MP3 或 OGG 音频"
        400, 422 -> "上游拒绝请求，请检查请求模板和参数"
        401, 403 -> "上游鉴权失败，请检查凭据和权限"
        404 -> "上游接口不存在"
        429 -> "上游限流或配额不足"
        in 500..599 -> "上游服务暂时不可用"
        else -> "上游请求失败"
    }
}

internal fun onlineRequest(
    url: String,
    token: DriverCancelToken,
    method: String = "GET",
    headers: Map<String, String> = emptyMap(),
    body: String? = null,
    timeoutMs: Int = ONLINE_TIMEOUT_MS,
    limit: Int = ONLINE_AUDIO_LIMIT,
    deadline: OnlineDeadline = OnlineDeadline(timeoutMs, token, "上游请求超时"),
    discardErrorBody: Boolean = false
): OnlineResponse {
    val endpoint = URL(url)
    require(endpoint.protocol in setOf("http", "https") && endpoint.host.isNotBlank()) { "仅支持 HTTP 或 HTTPS 请求地址" }
    val requestHeaders = Headers.Builder().apply {
        headers.forEach { (name, value) -> addUnsafeNonAscii(name, value) }
    }.build()
    val requestBody = (body ?: "".takeIf { method == "POST" })?.toByteArray(Charsets.UTF_8)?.toRequestBody()
    val request = Request.Builder().url(endpoint).headers(requestHeaders).method(method, requestBody)
        .tag(OnlineDeadline::class.java, deadline.takeIf { timeoutMs > ONLINE_TIMEOUT_MS }).build()
    val call = onlineClient.newCall(request)
    val result = CompletableFuture<OnlineResponse>()
    token.onCancel {
        call.cancel()
        result.completeExceptionally(CancellationException("合成已取消"))
    }.use {
        call.timeout().timeout(deadline.remainingMillis().toLong(), TimeUnit.MILLISECONDS)
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                result.completeExceptionally(e)
            }
            override fun onResponse(call: Call, response: Response) {
                try {
                    result.complete(response.use {
                        if (discardErrorBody && !it.isSuccessful) OnlineResponse(it.code, null, ByteArray(0))
                        else readOnlineResponse(it, deadline, limit)
                    })
                } catch (e: Exception) {
                    result.completeExceptionally(e)
                }
            }
        })
        try {
            return deadline.await(result)
        } catch (e: Exception) {
            call.cancel()
            token.throwIfCancelled()
            throw e
        }
    }
}

private fun readOnlineResponse(response: Response, deadline: OnlineDeadline, limit: Int): OnlineResponse {
    val status = response.code
    val body = response.body
    val maximum = when {
        response.isSuccessful -> limit
        status == 401 || status == 403 -> 0
        else -> minOf(limit, 800)
    }
    if (response.isSuccessful && (body?.contentLength() ?: -1) > limit) {
        throw UpstreamException(status, "上游响应超过 $limit 字节")
    }
    val output = ByteArrayOutputStream()
    body?.source()?.let { source ->
        val buffer = ByteArray(8192)
        while (response.isSuccessful || output.size() < maximum) {
            source.timeout().timeout(deadline.remainingMillis().toLong(), TimeUnit.MILLISECONDS)
            val wanted = minOf(buffer.size, maximum - output.size() + if (response.isSuccessful) 1 else 0)
            val count = source.read(buffer, 0, wanted)
            if (count < 0) break
            if (output.size() + count > maximum) throw UpstreamException(status, "上游响应超过 $limit 字节")
            output.write(buffer, 0, count)
        }
    }
    return OnlineResponse(status, response.header("Content-Type"), output.toByteArray())
}

internal fun decodeOnlineBase64(data: String): ByteArray {
    require(data.length.toLong() <= (ONLINE_AUDIO_LIMIT.toLong() + 2) / 3 * 4) { "Base64 音频超过 10 MiB 上限" }
    return android.util.Base64.decode(data, android.util.Base64.NO_WRAP).also {
        require(it.size <= ONLINE_AUDIO_LIMIT) { "音频超过 10 MiB 上限" }
    }
}

internal fun detectOnlineAudio(bytes: ByteArray): SynthesisAudio.Encoded? {
    fun startsAt(offset: Int, value: String): Boolean = bytes.size >= offset + value.length &&
        value.indices.all { bytes[offset + it] == value[it].code.toByte() }
    val format = when {
        bytes.size >= 44 && startsAt(0, "RIFF") && startsAt(8, "WAVE") -> SynthesisAudio.Encoding.WAV
        bytes.size >= 27 && startsAt(0, "OggS") && bytes[4] == 0.toByte() -> SynthesisAudio.Encoding.OGG
        bytes.size >= 4 && hasMp3Header(bytes) -> SynthesisAudio.Encoding.MP3
        else -> return null
    }
    return SynthesisAudio.Encoded(bytes, format)
}

private fun hasMp3Header(bytes: ByteArray): Boolean {
    if (bytes[0] == 'I'.code.toByte() && bytes[1] == 'D'.code.toByte() && bytes[2] == '3'.code.toByte()) {
        return bytes[3].toInt() in 2..4
    }
    val syncAndVersion = bytes[1].toInt() and 0xff
    val bitrateAndRate = bytes[2].toInt() and 0xff
    val bitrateIndex = bitrateAndRate shr 4
    return bytes[0] == 0xff.toByte() && (syncAndVersion and 0xe0) == 0xe0 &&
        (syncAndVersion and 0x18) != 0x08 && (syncAndVersion and 0x06) == 0x02 &&
        bitrateIndex != 15 && (bitrateAndRate and 0x0c) != 0x0c && (bytes[3].toInt() and 3) != 2
}

internal fun OnlineResponse.requireAudio(discardUpstreamText: Boolean = false): SynthesisAudio.Encoded {
    if (discardUpstreamText) {
        // A custom template may send credentials under arbitrary names or in its body.
        if (status in 200..299) detectOnlineAudio(bytes)?.let { return it }
        throw UpstreamException(status, credentialSafeSummary())
    }
    requireSuccess()
    return detectOnlineAudio(bytes) ?: throw UpstreamException(status,
        if (contentType.orEmpty().substringBefore(';').trim().lowercase().let {
                it.startsWith("text/") || it == "application/json" || it.endsWith("+json")
            } || bytes.firstOrNull()?.toInt()?.toChar() in listOf('{', '<', '[')) summary()
        else "响应缺少有效的 WAV、MP3 或 OGG 文件头")
}

internal inline fun DriverRequest.logOnline(
    redact: (String) -> String = { it },
    block: () -> SynthesisAudio
): SynthesisAudio {
    val startNs = System.nanoTime()
    val details = "${redact(engine.name)} (${engine.code}) · ${redact(voiceLogLabel())} · 字数=${text.length}"
    val tag = engine.code.take(23)
    try {
        cancelToken.throwIfCancelled()
        val audio = block()
        cancelToken.throwIfCancelled()
        val millis = (System.nanoTime() - startNs) / 1_000_000
        val message = "${logSource}合成成功 · $millis ms · $details"
        RuntimeLog.append("INFO", tag, message)
        Log.i(tag, message)
        return audio
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        cancelToken.throwIfCancelled()
        val upstream = e as? UpstreamException
        RuntimeLog.failure(tag, "${logSource}合成失败", e, details,
            reason = httpRequestFailureMessage(e) ?: "请检查引擎配置和上游响应",
            upstreamStatus = upstream?.status, includeErrorDetails = false)
        throw e
    }
}

internal fun Speaker.resolvedParams(): List<String> = param.split(',').map { parameter ->
    val value = parameter.trim()
    if (value.startsWith('@')) extendUI.firstOrNull { it.code == value.substring(1) }?.value.orEmpty()
    else value
}
