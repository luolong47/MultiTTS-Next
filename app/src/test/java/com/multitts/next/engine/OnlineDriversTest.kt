package com.multitts.next.engine

import android.app.Application
import android.util.Base64
import com.multitts.next.model.EngineInfo
import com.multitts.next.model.EngineKind
import com.multitts.next.model.ExtendUiOption
import com.multitts.next.model.Speaker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.IOException
import java.util.Date
import java.net.ConnectException
import java.net.InetAddress
import java.net.NoRouteToHostException
import java.net.ProtocolException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.CancellationException
import javax.net.ssl.SSLHandshakeException
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class OnlineDriversTest {

    @Test fun onlineSynthesisLogsOnlyTextLengthForSuccessAndFailure() {
        val key = "private-online-fixture-key"
        val text = "听书原文 $key"
        val engine = engine("https://example.org")
        val request = DriverRequest(speaker, engine, null, text)
        val audio = SynthesisAudio.Encoded(ByteArray(0), SynthesisAudio.Encoding.WAV)
        RuntimeLog.clear()
        ShadowLog.clear()
        try {
            assertEquals(audio, request.logOnline { audio })
            val error = UpstreamException(502, "上游回显 $text")
            assertEquals(error, assertThrows(UpstreamException::class.java) { request.logOnline { throw error } })

            val entries = RuntimeLog.state.value
            val logcat = ShadowLog.getLogsForTag(engine.code.take(23))
            assertEquals(listOf("ERR", "INFO"), entries.map { it.level })
            assertEquals(listOf(android.util.Log.INFO, android.util.Log.ERROR), logcat.map { it.type })
            assertTrue(logcat.last().msg.contains("HTTP 502"))
            assertTrue(logcat.all { it.throwable == null })
            assertTrue(entries.all { it.message.endsWith("字数=${text.length}") })
            assertTrue(logcat.all { it.msg.endsWith("字数=${text.length}") })

            val export = formatRuntimeLogExport(entries, Date(0), "test", "15", "JVM").text
            for (secret in listOf("听书原文", key)) {
                assertFalse(export.contains(secret))
                assertFalse(logcat.any { it.msg.contains(secret) })
            }
        } finally {
            RuntimeLog.clear()
            ShadowLog.clear()
        }
    }

    @Test fun httpTestErrorsUseShortChineseMessages() {
        val detail = "raw upstream detail"
        for ((error, expected) in listOf(
            UnknownHostException(detail) to "无法解析服务域名，请检查地址和 DNS",
            ConnectException(detail) to "无法连接服务，请检查地址和端口",
            NoRouteToHostException(detail) to "无法访问服务，请检查网络连接",
            SSLHandshakeException(detail) to "TLS 连接失败，请检查服务证书",
            SocketTimeoutException(detail) to "上游请求超时",
            ProtocolException(detail) to "上游 HTTP 响应格式无效"
        )) {
            assertEquals(expected, httpRequestFailureMessage(error))
        }
        assertNull(httpRequestFailureMessage(UpstreamException(403, "上游鉴权失败")))
    }

    @Test fun httpDriverKeepsConnectionDiagnosticInLogcatAndReturnsReadableMessage() {
        val port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val config = engine("http://127.0.0.1:$port/")
        val failure = assertThrows(IOException::class.java) {
            HttpTemplateDriver.synthesize(DriverRequest(speaker, config, null, "正常朗读"))
        }
        assertEquals("无法连接服务，请检查地址和端口", failure.message)
        assertTrue(ShadowLog.getLogsForTag("HttpTemplate").any {
            it.throwable is ConnectException && it.throwable.stackTrace.isNotEmpty()
        })
    }

    private val speaker = Speaker(
        id = "voice", code = "voice", name = "Voice", group = "http_test", groupName = "Test",
        speed = 1.3f, volume = 2f, param = "alpha,@style",
        extendUI = listOf(ExtendUiOption("style", "风格", "warm", mapOf("warm" to "温和")))
    )

    @Test fun templateExpansionBoundsUtf8ForUrlHeadersAndBodyAndHonorsCancellation() {
        val endpoint = "https://example.org"
        val url = "$endpoint/{{speakText}}"
        val prefixLength = endpoint.length + 1
        val maximum = "x".repeat(HTTP_TEMPLATE_MAX_BYTES - prefixLength)
        assertEquals(HTTP_TEMPLATE_MAX_BYTES, HttpTemplateDriver.render(engine(url), speaker, maximum).url.length)
        val headers = """{"X-A":"{{speakText}}","X-B":"{{speakText}}"}"""
        val body = """$endpoint,{"method":"POST","body":"{{speakText}}{{speakText}}"}"""
        val large = "界".repeat(11_000)
        for ((template, header) in listOf(url to "", endpoint to headers, body to "")) {
            val error = assertThrows(IllegalArgumentException::class.java) {
                HttpTemplateDriver.render(engine(template, header), speaker, large)
            }
            assertTrue(error.message.orEmpty().contains("64 KiB"))
        }
        val token = DriverCancelToken().also { it.cancel() }
        assertThrows(CancellationException::class.java) {
            HttpTemplateDriver.render(engine(url), speaker, "short", token)
        }
    }

    @Test fun templateUpstreamErrorsNeverCarryEchoedCredentials() {
        val credentials = listOf("secret-auth", "secret-token", "secret-key", "secret-signature", "secret-custom")
        val echo = """{"Authorization":"Bearer ${credentials[0]}","token":"${credentials[1]}",
            "key":"${credentials[2]}","signature":"${credentials[3]}","X-Arbitrary":"${credentials[4]}"}"""
        for (status in listOf(200, 400, 401, 403, 429, 500)) {
            RuntimeLog.clear()
            ServerSocket(0).use { peer ->
                val server = thread(isDaemon = true) {
                    peer.accept().use { socket ->
                        val input = socket.getInputStream().bufferedReader()
                        while (!input.readLine().isNullOrEmpty()) Unit
                        val bytes = echo.toByteArray()
                        val headers = "HTTP/1.1 $status Upstream\r\nContent-Type: application/json\r\n" +
                            "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                        socket.getOutputStream().apply { write(headers.toByteArray()); write(bytes); flush() }
                    }
                }
                val config = engine("http://127.0.0.1:${peer.localPort}/?signature=${credentials[3]}", echo)
                val error = assertThrows(UpstreamException::class.java) {
                    HttpTemplateDriver.synthesize(DriverRequest(speaker, config, null, "正常朗读"))
                }
                assertEquals(status, error.status)
                if (status in listOf(401, 403)) assertTrue(error.summary.contains("鉴权失败"))
                for (secret in credentials) {
                    assertFalse(error.stackTraceToString().contains(secret))
                    assertFalse(RuntimeLog.state.value.toString().contains(secret))
                    assertFalse(org.robolectric.shadows.ShadowLog.getLogs().any { it.msg.contains(secret) })
                }
                server.join(1_000)
            }
        }
        RuntimeLog.clear()
    }

    @Test fun templateArithmeticParamsAndNestedUriEncoding() {
        val template = "https://example.org/?q={{java.encodeURI(java.encodeURI(speakText))}}" +
            "&s={{2-speakSpeed*0.015}}&v={{speakVolume*4}}&x={{(speakSpeed*0.02+1)/2}}&p={{params[1]}}"
        val request = HttpTemplateDriver.render(engine(template), speaker, "中\n&?")
        assertEquals("https://example.org/?q=%25E4%25B8%25AD%2520%2526%253F&s=1.025&v=400&x=1.15&p=warm", request.url)
        assertEquals("GET", request.method)
    }

    @Test fun postOptionsInterpolateJsonAndOverrideHeaderCase() {
        val template = """https://example.org/tts, {"method":"POST","headers":{"content-type":"application/json",
            "x-voice":"{{voiceCode}}"},"body":{"text":"{{speakText}}","rate":{{speakSpeed/50}}},"timeout":5000}"""
        val headers = """{"Content-Type":"ignored","X-Voice":"ignored","X-Stable":true}"""
        val request = HttpTemplateDriver.render(engine(template, headers), speaker, "中文\"\\试")
        assertEquals("POST", request.method)
        assertEquals("application/json", request.headers["CONTENT-TYPE"])
        assertEquals("voice", request.headers["X-Voice"])
        assertEquals("true", request.headers["X-Stable"])
        assertEquals(3, request.headers.size)
        assertEquals("中文\"\\试", JSONObject(checkNotNull(request.body)).getString("text"))
        assertEquals(1.3, JSONObject(request.body).getDouble("rate"), 0.001)
        assertEquals(5000, request.timeoutMs)

        val defaults = HttpTemplateDriver.render(
            engine("""https://example.org/,{"method":"POST","body":"x","timeout":800000}"""), speaker, "x")
        assertEquals("application/x-www-form-urlencoded", defaults.headers["Content-Type"])
        assertEquals(ONLINE_TIMEOUT_MS, defaults.timeoutMs)

        val objectBody = HttpTemplateDriver.render(
            engine("""https://example.org/,{"method":"POST","body":{"text":"{{speakText}}"}}"""), speaker, "x")
        assertEquals("application/json; charset=utf-8", objectBody.headers["content-type"])
        assertEquals("x", JSONObject(objectBody.body!!).getString("text"))
    }

    @Test fun offlineBase64DetectsAudioAndRejectsScripts() {
        val wav = ByteArray(44)
        "RIFF".toByteArray().copyInto(wav)
        "WAVE".toByteArray().copyInto(wav, 8)
        val encoded = engine("base64://" + Base64.encodeToString(wav, Base64.NO_WRAP))
        assertFalse(HttpTemplateDriver.needsNetwork(encoded))
        val audio = HttpTemplateDriver.synthesize(DriverRequest(speaker, encoded, null, "hello")) as SynthesisAudio.Encoded
        assertEquals(SynthesisAudio.Encoding.WAV, audio.format)
        assertArrayEquals(wav, audio.bytes)
        for (script in listOf("<js>x</js>", "@JS:x", "</js>")) {
            val input = engine("https://example.org/$script")
            assertTrue(HttpTemplateDriver.unavailableReason(input).orEmpty().contains("JS"))
            assertThrows(IllegalArgumentException::class.java) { HttpTemplateDriver.render(input, speaker, "hello") }
        }
        assertNull(HttpEngineDraft("https://example.org", """{"X":3}""", "").validate().message)
        assertNotNull(HttpEngineDraft("https://example.org", """{"X":[]}""", "").validate().headersError)
        assertNotNull(HttpEngineDraft("https://example.org", """{'X':3}""", "").validate().headersError)
        assertNotNull(HttpEngineDraft("https://example.org", """{"X":3}{}""", "").validate().headersError)
    }

    @Test fun microsoftSsmlResolvesIndependentStyleRoleDegreeAndLanguage() {
        val voice = speaker.copy(
            locale = "zh-CN", pitch = 1.2f,
            param = "Voice&name,@role,@style,@styleDegree,@langSkill",
            extendUI = listOf("role" to "Girl", "style" to "chat", "styleDegree" to "1.5", "langSkill" to "en-GB")
                .map { (code, value) -> ExtendUiOption(code, code, value, emptyMap()) }
        )
        val xml = MsTranslatorDriver.ssml(voice, "A<&>\"'\u0001𠀀")
        assertTrue(xml.contains("""name="Voice&amp;name""""))
        assertTrue(xml.contains("""style="chat" role="Girl" styledegree="1.5""""))
        assertTrue(xml.contains("""rate="+30%" pitch="+20%" volume="100""""))
        assertTrue(MsTranslatorDriver.ssml(voice.copy(volume = 0.75f), "x").contains("""volume="75""""))
        assertTrue(MsTranslatorDriver.ssml(voice.copy(volume = -1f), "x").contains("""volume="0""""))
        assertTrue(xml.contains("""<lang xml:lang="en-GB">A&lt;&amp;&gt;&quot;&apos;𠀀</lang>"""))
        assertFalse(xml.contains('\u0001'))
        assertFalse(MsTranslatorDriver.ssml(voice.copy(param = "Voice,default,default,1,Default"), "x").contains("<lang "))
    }

    @Test fun volcPcmVolumeSaturatesBothSigns() {
        val values = shortArrayOf(20_000, -20_000, 100, -100, 0)
        val data = ByteBuffer.allocate(values.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        values.forEach { data.putShort(it) }
        val scaled = ByteBuffer.wrap(scalePcm16(data.array(), 2f, DriverCancelToken())).order(ByteOrder.LITTLE_ENDIAN)
        val actual = ShortArray(values.size) { scaled.short }
        assertArrayEquals(shortArrayOf(32767, -32768, 200, -200, 0), actual)
        val headroom = ByteBuffer.wrap(scalePcm16(data.array(), 2f, DriverCancelToken(), preventClipping = true))
            .order(ByteOrder.LITTLE_ENDIAN)
        assertArrayEquals(shortArrayOf(32767, -32767, 164, -164, 0), ShortArray(values.size) { headroom.short })
    }

    @Test fun stringJsonBodyEscapesAndFormAndQueryEncodeOnlyImplicitComponents() {
        val text = "中\"\\ &+=%{{voiceCode}}"
        val jsonText = """{"text":"{{speakText}}","literal":"\\","rate":{{speakSpeed/50}}}"""
        val jsonOptions = JSONObject().put("method", "POST").put("body", jsonText)
        val jsonEngine = engine("https://example.org/tts,$jsonOptions",
            """{"Content-Type":"application/json; charset=utf-8"}""")
        val parsed = JSONObject(HttpTemplateDriver.render(jsonEngine, speaker, text).body!!)
        assertEquals(text, parsed.getString("text"))
        assertEquals("\\", parsed.getString("literal"))
        assertEquals(1.3, parsed.getDouble("rate"), 0.001)

        val formOptions = JSONObject().put("method", "POST")
            .put("body", "text={{speakText}}&explicit={{(java.encodeURI(speakText))}}&literal=%26")
        val formEngine = engine("https://example.org/tts?q={{speakText}}&explicit={{java.encodeURI(speakText)}},$formOptions")
        val rendered = HttpTemplateDriver.render(formEngine, speaker, text)
        val component = "%E4%B8%AD%22%5C%20%26%2B%3D%25%7B%7BvoiceCode%7D%7D"
        assertEquals("https://example.org/tts?q=$component&explicit=$component", rendered.url)
        assertEquals("text=$component&explicit=$component&literal=%26", rendered.body)
    }

    @Test fun synthAndSignRulesBlockAvailabilityDraftSaveAndSynthesis() {
        for (field in listOf("synth", "sign")) {
            val original = engine("http://127.0.0.1:1/tts")
            val scripted = original.copy(configJson = JSONObject(original.configJson).put(field, "custom").toString())
            val request = DriverRequest(speaker, scripted, null, "hello")
            val reason = "当前自定义网络引擎包含暂不支持的 $field 脚本规则"
            assertEquals(reason, TtsRuntimeHub.inspectDriver(scripted).unavailableReason)
            assertEquals(reason, HttpEngineDraft.from(scripted).validate().message)
            assertEquals(reason, assertThrows(IllegalArgumentException::class.java) {
                HttpEngineDraft.from(original).applyTo(scripted)
            }.message)
            assertEquals(reason, assertThrows(IllegalArgumentException::class.java) {
                HttpTemplateDriver.synthesize(request)
            }.message)
        }
    }

    @Test fun wavKeepsTheExactRolePauseAfterSilenceTrimmingAndResampling() = runBlocking(Dispatchers.Default) {
        val targetRate = 24_000
        val sourceRate = 16_000
        val speechFrames = 160
        val samples = ByteArray(sourceRate / 2 * 2)
        for (frame in 0 until speechFrames) samples[frame * 2 + 1] = 8
        val firstAudio = TtsRuntimeHub.encodePcm16ToWav(byteArrayOf(0, 8), targetRate, 1)
        val roleAudio = TtsRuntimeHub.encodePcm16ToWav(samples, sourceRate, 1)
        fun chunk(text: String, wav: ByteArray): TtsRuntimeHub.SynthesisChunk {
            val definition = engine("base64://" + Base64.encodeToString(wav, Base64.NO_WRAP))
            return TtsRuntimeHub.SynthesisChunk(speaker, text, definition)
        }
        val first = chunk("旁白", firstAudio)
        val role = chunk("角色对话", roleAudio)
        val context = RuntimeEnvironment.getApplication()
        fun synthesize(pauseMs: Int): PcmPipeline.PcmData {
            val plan = TtsRuntimeHub.PlaybackPlan(listOf(first, role.copy(trailingPauseMs = pauseMs)), silenceTrimEnabled = true)
            val wave = TtsRuntimeHub.synthesizePlanToWav(context, plan, DriverCancelToken())
            return checkNotNull(readPcm16Wave(wave, DecodeBudget.MAX_PCM_BYTES, null))
        }

        val trimmed = synthesize(0)
        val paused = synthesize(300)
        assertEquals(targetRate, paused.sampleRate)
        assertEquals(1, paused.channelCount)
        assertEquals((1 + speechFrames * targetRate / sourceRate + targetRate * 40 / 1000) * 2, trimmed.pcmBytes.size)
        val addedBytes = targetRate * 300 / 1000 * 2
        assertEquals(trimmed.pcmBytes.size + addedBytes, paused.pcmBytes.size)
        assertArrayEquals(trimmed.pcmBytes, paused.pcmBytes.copyOf(trimmed.pcmBytes.size))
        assertArrayEquals(ByteArray(addedBytes), paused.pcmBytes.copyOfRange(trimmed.pcmBytes.size, paused.pcmBytes.size))
    }

    @Test fun configBudgetUsesUtf8AndChecksFinalSerializedJson() {
        assertTrue(httpEngineConfigFits("中".repeat(87_381), "a"))
        assertFalse(httpEngineConfigFits("中".repeat(87_381), "ab"))
        val url = "base64://" + "A".repeat(HTTP_ENGINE_CONFIG_MAX_BYTES)
        assertEquals(HTTP_ENGINE_CONFIG_LIMIT_MESSAGE, HttpEngineDraft(url, "", "").validate().message)
        val original = engine("https://example.org")
        val padded = original.copy(configJson = JSONObject(original.configJson)
            .put("metadata", "x".repeat(HTTP_ENGINE_CONFIG_MAX_BYTES - 100)).toString())
        val draft = HttpEngineDraft.from(padded).copy(url = "https://example.org/" + "x".repeat(100))
        assertNull(draft.validate().message)
        assertEquals(HTTP_ENGINE_CONFIG_LIMIT_MESSAGE,
            assertThrows(IllegalArgumentException::class.java) { draft.applyTo(padded) }.message)
    }

    @Test fun edgeV2MatchesReferenceTokenAndEscapesSsml() {
        val seconds = 1_760_000_000L
        val expected = "6D50DDDB91812C33-DD68EFB01898B0750C9797D51A5FF93471DFDAE6888A1039D532CBDCCE54545D"
        assertEquals(expected, EdgeGec.generate(seconds))
        assertEquals(expected, EdgeGec.generate(seconds + 50))
        assertFalse(expected == EdgeGec.generate(seconds + 300))
        val xml = EdgeV2Driver.ssml(speaker.copy(code = "v&", param = "", pitch = 100f), "<&>\"'\u0000")
        assertTrue(xml.contains("""name="v&amp;""""))
        assertTrue(xml.contains("""rate="+30%" pitch="+50%" volume="+100%""""))
        assertTrue(xml.contains("&lt;&amp;&gt;&quot;&apos;"))
        assertFalse(xml.contains('\u0000'))
    }

    private fun engine(url: String, headers: String = "") = EngineInfo(
        "http_test", "Test", EngineKind.HTTP_PLUGIN, 1,
        configJson = JSONObject().put("url", url).put("header", headers).toString()
    )
}
