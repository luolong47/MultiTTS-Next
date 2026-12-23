package com.multitts.next.engine

import android.util.JsonReader
import android.util.JsonToken
import com.multitts.next.model.EngineInfo
import com.multitts.next.model.EngineKind
import com.multitts.next.model.Speaker
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.MathContext
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.CancellationException

internal object HttpTemplateDriver : TtsEngineDriver {
    override val capabilities = DriverCapabilities(requiresNetwork = true, supportsPitch = false)
    override fun supports(engine: EngineInfo) = engine.kind == EngineKind.HTTP_PLUGIN
    override fun unavailableReason(engine: EngineInfo): String? =
        runCatching { HttpEngineDraft.from(engine).validate().message }.getOrElse { "请求模板配置无效" }

    override fun synthesize(request: DriverRequest): SynthesisAudio = request.logOnline {
        val token = request.cancelToken
        val rendered = try {
            render(request.engine, request.speaker, request.text, token)
        } catch (e: CancellationException) {
            throw e
        } catch (e: TemplateLimitException) {
            throw e
        } catch (e: TemplateValidationException) {
            throw e
        } catch (_: Exception) {
            throw IllegalArgumentException("请求模板展开失败，请检查 URL、请求头和请求体")
        }
        if (rendered.url.startsWith("base64://", true)) {
            val bytes = runCatching { decodeOnlineBase64(rendered.url.substring(9)) }.getOrNull()
            bytes?.let(::detectOnlineAudio) ?: error("Base64 内容缺少有效的音频文件头")
        } else {
            try {
                onlineRequest(rendered.url, token, rendered.method, rendered.headers,
                    rendered.body, rendered.timeoutMs).requireAudio(discardUpstreamText = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: UpstreamException) {
                throw e
            } catch (error: Exception) {
                token.throwIfCancelled()
                val message = httpRequestFailureMessage(error) ?: "上游连接或响应异常，请检查网络及服务地址"
                RuntimeLog.failure("HttpTemplate", "上游请求失败", error, reason = message)
                if (error is SocketTimeoutException) throw SocketTimeoutException(message)
                throw IOException(message)
            }
        }
    }

    override fun needsNetwork(engine: EngineInfo, speaker: Speaker?): Boolean =
        !HttpEngineDraft.from(engine).url.trimStart().startsWith("base64://", true)

    internal fun render(
        engine: EngineInfo, speaker: Speaker, text: String, token: DriverCancelToken = DriverCancelToken()
    ): TemplateRequest {
        token.throwIfCancelled()
        val draft = HttpEngineDraft.from(engine)
        draft.validate().message?.let { throw TemplateValidationException(it) }
        val params = JSONObject(engine.configJson).objectField("param")
        val variables = mapOf(
            "voiceCode" to speaker.code,
            "speakText" to text.replace('\r', ' ').replace('\n', ' '),
            "speakSpeed" to templateTuning(speaker.speed),
            "speakVolume" to templateTuning(speaker.volume)
        )
        val resolved = speaker.resolvedParams()
        val template = draft.url.trim()
        val separator = optionSeparator.find(template)
        val urlTemplate = template.substring(0, separator?.range?.first ?: template.length)
        val urlContext = if (urlTemplate.startsWith("base64://", true)) Context.PLAIN else Context.COMPONENT
        fun expand(value: String, context: Context = Context.PLAIN) = evaluate(value, variables, resolved, context, token)
        val url = expand(urlTemplate, urlContext)
        if (url.startsWith("base64://", true)) return TemplateRequest(url)
        val endpoint = runCatching { URL(url) }.getOrNull()
        require(endpoint?.protocol in setOf("http", "https") && !endpoint?.host.isNullOrBlank()) {
            "请求模板必须生成有效的 HTTP 或 HTTPS 地址"
        }
        val optionTemplate = separator?.let { template.substring(it.range.last) }
        val options = optionTemplate?.let { strictJsonObject(expand(it, Context.JSON)) }
            ?: JSONObject()
        val method = options.optString("method", "GET").uppercase()
        require(method == "GET" || method == "POST") { "请求方法仅支持 GET 或 POST" }
        val headers = sortedMapOf<String, String>(String.CASE_INSENSITIVE_ORDER)
        var headerBytes = 0
        fun putHeader(name: String, value: String) {
            val previous = headers.put(name, value)
            headerBytes += if (previous == null) expandedUtf8Size(name) + expandedUtf8Size(value) + 4
                else expandedUtf8Size(value) - expandedUtf8Size(previous)
            if (headerBytes > HTTP_TEMPLATE_MAX_BYTES) throw TemplateLimitException()
        }
        if (draft.headers.isNotBlank()) {
            for ((name, value) in scalarHeaders(strictJsonObject(draft.headers))) {
                putHeader(expand(name), expand(value))
            }
        }
        if (options.has("headers")) {
            val optionHeaders = options.objectField("headers") ?: error("请求选项的 headers 必须是 JSON 对象")
            for ((name, value) in scalarHeaders(optionHeaders)) {
                token.throwIfCancelled()
                putHeader(name, value)
            }
        }
        val body = if (method == "POST") {
            val value = options.opt("body")
            if ("Content-Type" !in headers) putHeader("Content-Type", params?.optString("bodyType")?.takeIf { it.isNotBlank() }
                ?: if (value is JSONObject) "application/json; charset=utf-8" else "application/x-www-form-urlencoded")
            val type = headers.getValue("Content-Type").substringBefore(';').trim().lowercase()
            if (value is String && optionTemplate != null) {
                // Decode the outer JSON string before rendering its own JSON or form template.
                val bodyTemplate = strictJsonObject(expand(optionTemplate, Context.JSON_TEMPLATE))
                    .getString("body")
                val context = when {
                    type == "application/json" || type.endsWith("+json") -> Context.JSON
                    type == "application/x-www-form-urlencoded" -> Context.COMPONENT
                    else -> Context.PLAIN
                }
                expand(bodyTemplate, context)
            } else value?.takeUnless { it == JSONObject.NULL }?.toString().orEmpty()
        } else null
        if (body != null) expandedUtf8Size(body)
        require(headers.keys.all { headerName.matches(it) } &&
            headers.values.all { value -> value.none { it == '\r' || it == '\n' || it == '\u0000' } }) {
            "请求头名称或值包含非法字符"
        }
        val timeout = options.optString("timeout").toLongOrNull()?.takeIf { it > 0 }
            ?.coerceAtMost(ONLINE_TIMEOUT_MS.toLong())?.toInt() ?: ONLINE_TIMEOUT_MS
        return TemplateRequest(url, method, headers, body, timeout)
    }

    private fun templateTuning(value: Float): BigDecimal =
        ((value.takeIf { it.isFinite() } ?: 1f) * 50f).coerceIn(0f, 100f).toString().toBigDecimal()

    private val optionSeparator = Regex(",\\s*\\{(?!\\{)")
    private val headerName = Regex("[!#$%&'*+.^_\\x60|~0-9A-Za-z-]+")

    private enum class Context { PLAIN, COMPONENT, JSON, JSON_TEMPLATE }

    private fun evaluate(
        template: String, variables: Map<String, Any>, params: List<String>,
        context: Context, token: DriverCancelToken
    ): String =
        buildString {
            val json = context == Context.JSON || context == Context.JSON_TEMPLATE
            var inString = false
            var escaped = false
            var offset = 0
            var bytes = 0
            fun count(value: Int) {
                bytes += value
                if (bytes > HTTP_TEMPLATE_MAX_BYTES) throw TemplateLimitException()
            }
            while (offset < template.length) {
                token.throwIfCancelled()
                if (!escaped && template.startsWith("{{", offset)) {
                    val end = template.indexOf("}}", offset + 2)
                    require(end >= 0) { "请求模板表达式缺少结束符" }
                    require(end - offset <= 1026) { "请求模板表达式过长" }
                    val expression = template.substring(offset + 2, end)
                    if (context == Context.JSON_TEMPLATE && inString) {
                        count(expandedUtf8Size(template.substring(offset, end + 2)))
                        append(template, offset, end + 2)
                        offset = end + 2
                        continue
                    }
                    val decoded = if (inString && '\\' in expression) JSONArray("[\"$expression\"]").getString(0)
                        else expression
                    val value = if (context == Context.JSON_TEMPLATE) template.substring(offset, end + 2)
                        else TemplateExpression(decoded, variables, params, token).parse()
                    val rendered = value.render()
                    expandedUtf8Size(rendered)
                    val output = when {
                        context == Context.COMPONENT && value !is EncodedComponent -> encodeUriComponent(rendered, token)
                        !json -> rendered
                        inString -> JSONObject.quote(rendered).drop(1).dropLast(1)
                        value is BigDecimal -> rendered
                        else -> JSONObject.quote(rendered)
                    }
                    count(expandedUtf8Size(output))
                    append(output)
                    offset = end + 2
                } else {
                    val char = template[offset++]
                    count(when {
                        char.code < 0x80 -> 1
                        char.code < 0x800 -> 2
                        char.isHighSurrogate() && template.getOrNull(offset)?.isLowSurrogate() == true -> 4
                        char.isLowSurrogate() && template.getOrNull(offset - 2)?.isHighSurrogate() == true -> 0
                        char.isSurrogate() -> 1
                        else -> 3
                    })
                    append(char)
                    if (json && !escaped && char == '"') inString = !inString
                    escaped = json && inString && !escaped && char == '\\'
                }
            }
        }
}

internal data class TemplateRequest(
    val url: String,
    val method: String = "GET",
    val headers: Map<String, String> = emptyMap(),
    val body: String? = null,
    val timeoutMs: Int = ONLINE_TIMEOUT_MS
)

internal const val HTTP_ENGINE_CONFIG_MAX_BYTES = 256 * 1024
internal const val HTTP_TEMPLATE_MAX_BYTES = 64 * 1024
private class TemplateLimitException : IllegalArgumentException("展开后的请求 URL、请求头或请求体超过 64 KiB 上限")
private class TemplateValidationException(message: String) : IllegalArgumentException(message)

private fun expandedUtf8Size(value: String): Int {
    if (value.length > HTTP_TEMPLATE_MAX_BYTES) throw TemplateLimitException()
    val size = value.toByteArray(Charsets.UTF_8).size
    if (size > HTTP_TEMPLATE_MAX_BYTES) throw TemplateLimitException()
    return size
}
internal const val HTTP_ENGINE_CONFIG_LIMIT_MESSAGE = "网络引擎配置（请求模板、请求头和备注）超过 256 KiB 上限"

internal fun httpEngineConfigFits(vararg fields: String): Boolean {
    var remaining = HTTP_ENGINE_CONFIG_MAX_BYTES
    for (field in fields) {
        if (field.length > remaining) return false
        remaining -= field.toByteArray(Charsets.UTF_8).size
        if (remaining < 0) return false
    }
    return true
}

internal data class HttpEngineDraft(
    val url: String, val headers: String, val note: String, private val blockedReason: String? = null
) {
    companion object {
        fun from(engine: EngineInfo): HttpEngineDraft {
            if (!httpEngineConfigFits(engine.configJson, engine.note)) {
                return HttpEngineDraft("", "", engine.note, HTTP_ENGINE_CONFIG_LIMIT_MESSAGE)
            }
            val config = JSONObject(engine.configJson)
            val fields = listOf("synth", "sign").filter { config.has(it) }
            val reason = fields.takeIf { it.isNotEmpty() }?.let {
                "当前自定义网络引擎包含暂不支持的 " + it.joinToString(" / ") + " 脚本规则"
            }
            return HttpEngineDraft(config.optString("url"), config.optString("header"), engine.note, reason)
        }

        private val scripts = Regex("<\\s*/?\\s*js\\s*>|@js:", RegexOption.IGNORE_CASE)
    }

    data class Validation(val urlError: String?, val headersError: String?) {
        val message get() = urlError ?: headersError
    }

    fun validate(): Validation {
        val urlError = when {
            blockedReason != null -> blockedReason
            !httpEngineConfigFits(url, headers, note) -> HTTP_ENGINE_CONFIG_LIMIT_MESSAGE
            url.isBlank() -> "请输入请求模板"
            scripts.containsMatchIn(url) || scripts.containsMatchIn(headers) -> "当前自定义网络引擎包含暂不支持的 JS 脚本规则"
            !listOf("https://", "http://", "base64://").any { url.trimStart().startsWith(it, true) } ->
                "请求模板须使用 HTTP、HTTPS 或 base64://"
            else -> null
        }
        val headersError = if (urlError == null && headers.isNotBlank()) runCatching { scalarHeaders(strictJsonObject(headers)) }
            .exceptionOrNull()?.let { "请求头须为合法的 JSON 对象，值须为字符串或标量" } else null
        return Validation(urlError, headersError)
    }

    fun applyTo(engine: EngineInfo): EngineInfo {
        validate().message?.let { throw IllegalArgumentException(it) }
        val original = from(engine)
        original.blockedReason?.let { throw IllegalArgumentException(it) }
        val config = JSONObject(engine.configJson)
        if (url != original.url) config.put("url", url.trim())
        if (headers != original.headers) {
            if (headers.isBlank()) config.remove("header") else config.put("header", strictJsonObject(headers))
        }
        val updated = config.toString()
        val cleanedNote = note.trim()
        require(httpEngineConfigFits(updated, cleanedNote)) { HTTP_ENGINE_CONFIG_LIMIT_MESSAGE }
        return engine.copy(note = cleanedNote, configJson = updated)
    }
}

private fun strictJsonObject(text: String): JSONObject {
    JsonReader(text.reader()).use { reader ->
        require(reader.peek() == JsonToken.BEGIN_OBJECT) { "需要 JSON 对象" }
        reader.skipValue()
        require(reader.peek() == JsonToken.END_DOCUMENT) { "JSON 对象后包含多余内容" }
    }
    return JSONObject(text)
}

private fun scalarHeaders(headers: JSONObject): Map<String, String> =
    headers.keys().asSequence().associateWith { key ->
        val value = headers.get(key)
        require(value is String || value is Number || value is Boolean || value == JSONObject.NULL) { "请求头只能使用 JSON 标量" }
        value.toString()
    }

private data class EncodedComponent(val text: String)

private fun Any.render(): String = when (this) {
    is BigDecimal -> stripTrailingZeros().let {
        if (maxOf(it.precision().toLong() - minOf(0, it.scale()), it.scale().toLong()) > HTTP_TEMPLATE_MAX_BYTES) {
            throw TemplateLimitException()
        }
        it.toPlainString()
    }
    is EncodedComponent -> text
    else -> toString()
}

private class TemplateExpression(
    private val expression: String,
    private val variables: Map<String, Any>,
    private val params: List<String>,
    private val token: DriverCancelToken
) {
    private var offset = 0
    private var depth = 0

    fun parse(): Any {
        require(expression.length <= 1024) { "请求模板表达式过长" }
        val value = sum()
        whitespace()
        require(offset == expression.length) { "请求模板包含无法识别的表达式" }
        return value
    }

    private fun sum(): Any {
        var value = product()
        while (true) {
            value = when {
                take('+') -> number(value).add(number(product()), MathContext.DECIMAL64)
                take('-') -> number(value).subtract(number(product()), MathContext.DECIMAL64)
                else -> return value
            }
        }
    }

    private fun product(): Any {
        var value = operand()
        while (true) {
            value = when {
                take('*') -> number(value).multiply(number(operand()), MathContext.DECIMAL64)
                take('/') -> number(value).divide(number(operand()), MathContext.DECIMAL64)
                else -> return value
            }
        }
    }

    private fun operand(): Any {
        require(++depth <= 32) { "请求模板表达式嵌套过深" }
        try {
            if (take('+')) return number(operand())
            if (take('-')) return number(operand()).negate()
            if (take('(')) return sum().also { expect(')') }
            whitespace()
            val word = wordPattern.matchAt(expression, offset)?.value
            if (word != null) {
                offset += word.length
                return when (word) {
                    "java.encodeURI" -> {
                        expect('(')
                        val raw = sum().render()
                        expect(')')
                        EncodedComponent(encodeUriComponent(raw, token))
                    }
                    "params" -> {
                        expect('[')
                        whitespace()
                        val index = indexPattern.matchAt(expression, offset)?.value ?: error("params 索引须为整数")
                        offset += index.length
                        expect(']')
                        params.getOrNull(index.toIntOrNull() ?: -1).orEmpty()
                    }
                    else -> variables[word] ?: error("请求模板包含未知变量或函数")
                }
            }
            val literal = numberPattern.matchAt(expression, offset)?.value ?: error("请求模板表达式缺少数值或变量")
            offset += literal.length
            return literal.toBigDecimal(MathContext.DECIMAL64)
        } finally {
            depth--
        }
    }

    private fun number(value: Any): BigDecimal =
        value as? BigDecimal ?: value.render().toBigDecimalOrNull() ?: error("算术表达式需要数字")

    private fun expect(char: Char) = require(take(char)) { "请求模板表达式缺少 $char" }

    private fun take(char: Char): Boolean {
        whitespace()
        if (expression.getOrNull(offset) != char) return false
        offset++
        return true
    }

    private fun whitespace() {
        while (expression.getOrNull(offset)?.isWhitespace() == true) offset++
    }

    companion object {
        private val wordPattern = Regex("[A-Za-z_][A-Za-z0-9_.]*")
        private val numberPattern = Regex("(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)")
        private val indexPattern = Regex("[0-9]+")
    }
}

private fun encodeUriComponent(text: String, token: DriverCancelToken): String = buildString {
    expandedUtf8Size(text)
    val hex = "0123456789ABCDEF"
    for (byte in text.toByteArray(Charsets.UTF_8)) {
        token.throwIfCancelled()
        val value = byte.toInt() and 255
        val char = value.toChar()
        if (char in 'A'..'Z' || char in 'a'..'z' || char in '0'..'9' || char in "-_.!~*'()") {
            append(char)
        } else {
            append('%')
            append(hex[value ushr 4])
            append(hex[value and 15])
        }
        if (length > HTTP_TEMPLATE_MAX_BYTES) throw TemplateLimitException()
    }
}
