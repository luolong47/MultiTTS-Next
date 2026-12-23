package com.multitts.next.engine

import android.app.Application
import java.io.File
import java.io.IOException
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.Base64
import java.util.concurrent.CancellationException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class CloudAiDriverTest {
    private val pcm = byteArrayOf(1, 2, 3, 4)
    private val wave = TtsRuntimeHub.encodePcm16ToWav(pcm, 24_000, 1)
    private val first = "private-alpha-key"
    private val second = "private-beta-key"

    @Test fun geminiDefaultOnlyAppliesToNewDrafts() {
        assertEquals("gemini-3.8-flash-tts", CloudPreset.GEMINI.draft().model)
        val old = CloudPreset.GEMINI.draft().copy(model = "gemini-2.5-flash-preview-tts")
        assertEquals(old.model, CloudEngineDraft.from(old.toEngine("gemini"), emptyList()).model)
        assertTrue(CloudPreset.OPENAI.supportsInstructions)
        assertTrue(CloudPreset.COMPAT.supportsInstructions)
        assertTrue(CloudPreset.GEMINI.supportsInstructions)
        assertFalse(CloudPreset.GLM.supportsInstructions)
    }

    @Test fun discoveryReportsMalformedEmptyAndFilteredLists() {
        for ((payload, reason) in listOf(
            "<html>" to "接口格式解析失败",
            """{"voices":[]}""" to "远端音色列表为空",
            """{"voices":["$first"]}""" to "过滤后无有效音色"
        )) loopback({ it.respond(200, payload.toByteArray(Charsets.UTF_8)) }) { _, base, _ ->
            val error = assertThrows(IOException::class.java) {
                CloudDriver().discover(draft(CloudPreset.COMPAT, "$base/v1"), DriverCancelToken())
            }
            assertEquals(reason, error.message)
            assertFalse(error.stackTraceToString().contains(first))
        }
    }

    @Test fun rejectsSuccessfulAudioThatEchoesTheKey() =
        loopback({ it.respond(200, wave + first.toByteArray(Charsets.UTF_8)) }) { _, base, _ ->
            val error = assertThrows(UpstreamException::class.java) {
                synthesize(draft(CloudPreset.OPENAI, "$base/v1"))
            }
            assertEquals(200, error.status)
            assertFalse(error.stackTraceToString().contains(first))
        }

    @Test fun cloudKeysRequireHttpsOutsideLoopbackAndPrivateHosts() {
        val draft = draft(CloudPreset.COMPAT, "http://example.test/v1")
        for (host in listOf("localhost", "127.0.0.1", "127.0.0.2", "127.255.255.254", "[::1]",
            "[fc00::1]", "[fd00::1]", "[fdff::1]", "10.0.0.1", "172.16.0.1", "172.31.255.254", "192.168.1.2")) {
            assertNull(host, draft.copy(baseUrl = "http://$host:8080/v1").connectionError())
        }
        for (host in listOf("localhost.example", "126.255.255.254", "128.0.0.1", "127.0.0.1.example", "172.15.0.1",
            "172.32.0.1", "192.169.1.2", "169.254.169.254", "[fbff::1]", "[fe00::1]", "example.test")) {
            val unacceptable = draft.copy(baseUrl = "http://$host/v1")
            assertTrue(host, unacceptable.baseUrlError().orEmpty().contains("必须使用 HTTPS"))
            assertEquals(unacceptable.baseUrlError(), unacceptable.validationError())
            assertNull(host, unacceptable.copy(apiKeys = "").connectionError())
            assertNull(host, unacceptable.copy(baseUrl = "https://$host/v1").connectionError())
        }
    }

    @Test fun glmOmitsInstructionsAndCanReadOlderConfigs() {
        val draft = CloudPreset.GLM.draft().copy(apiKeys = first)
        val engine = draft.copy(instructions = "unsupported style").toEngine("glm")
        val saved = JSONObject(engine.configJson)
        assertFalse(saved.has("instructions"))
        assertEquals(draft.instructions, CloudEngineDraft.from(engine, emptyList()).instructions)
        val legacy = engine.copy(configJson = saved.put("instructions", "").toString())
        assertEquals(draft.instructions, CloudEngineDraft.from(legacy, emptyList()).instructions)
        val supported = CloudPreset.OPENAI.draft().copy(instructions = " 平静 ")
        assertEquals("平静", JSONObject(supported.configJson()).getString("instructions"))
    }

    @Test fun remoteVoiceListEnforcesTheSameUtf8LimitsAsDrafts() {
        val accepted = CloudVoice("𠀀".repeat(40), "中".repeat(40))
        val json = org.json.JSONArray().apply {
            put(JSONObject().put("id", accepted.code).put("name", accepted.name))
            put(JSONObject().put("id", accepted.code + "a").put("name", "long ID"))
            put(JSONObject().put("id", "long-name").put("name", accepted.name + "a"))
            repeat(CLOUD_VOICE_MAX_COUNT) { put(JSONObject().put("id", "voice-$it").put("name", "名".repeat(38))) }
        }
        val discovered = parseVoiceList(json.toString(), emptyList())
        assertEquals(accepted, discovered.first())
        assertEquals(CLOUD_VOICE_MAX_COUNT, discovered.size)
        assertFalse(discovered.any { it.code == "long-name" || it.code == accepted.code + "a" })
        assertNull(cloudVoicesError(discovered, false, emptyList()))
        assertTrue(cloudVoicesError(discovered + CloudVoice("extra", "Extra"), false, emptyList()).orEmpty()
            .contains("最多"))
        val large = List(300) { accepted.copy(code = "${it.toString().padStart(4, '0')}${"𠀀".repeat(39)}") }
        assertTrue(cloudVoicesError(large, false, emptyList()).orEmpty().contains("64 KiB"))
    }

    @Test fun openAiPathBodyAndOptionalAuthorization() = loopback { _, base, calls ->
        val draft = draft(CloudPreset.COMPAT, "$base/v1/audio/speech///", "").copy(instructions = "平静")
        val audio = synthesize(draft, speed = 1.5f) as SynthesisAudio.Pcm16
        assertArrayEquals(pcm, audio.bytes)
        val request = calls.single()
        assertEquals("/v1/audio/speech", request.path)
        assertEquals("POST", request.method)
        assertEquals("application/json; charset=utf-8", request.type)
        assertNull(request.authorization)
        assertEquals("demo", request.json.getString("model"))
        assertEquals("测试文本", request.json.getString("input"))
        assertEquals("voice", request.json.getString("voice"))
        assertEquals("mp3", request.json.getString("response_format"))
        assertEquals(1.5, request.json.getDouble("speed"), 0.0)
        assertEquals("平静", request.json.getString("instructions"))
    }

    @Test fun openAiCanOmitSpeedOnProvidersThatRejectTheField() = loopback({ exchange ->
        if (exchange.call.json.has("speed")) exchange.respond(400, "unsupported field: speed".toByteArray())
        else exchange.respond(200, wave)
    }) { _, base, calls ->
        assertArrayEquals(pcm, (synthesize(draft(CloudPreset.COMPAT, base, "")) as SynthesisAudio.Pcm16).bytes)
        assertTrue(calls.first().json.has("speed"))
        assertFalse(calls.last().json.has("speed"))
    }

    @Test fun defaultTuningValidatesEncodedAudioBeforeReturning() = loopback({ exchange ->
        exchange.respond(200, wave.copyOf(wave.size - 2))
    }) { _, base, calls ->
        assertThrows(IOException::class.java) {
            synthesize(draft(CloudPreset.COMPAT, base, ""))
        }
        assertEquals(1, calls.size)
    }

    @Test fun defaultTuningDecodeSharesTheRequestDeadline() {
        var reachedDecode = false
        val driver = CloudDriver(timeoutMs = 2_000, cacheDir = {
            reachedDecode = true
            Thread.sleep(1_650)
            RuntimeEnvironment.getApplication().cacheDir
        })
        loopback({ exchange ->
            Thread.sleep(500)
            exchange.respond(200, wave)
        }) { _, base, calls ->
            val error = assertThrows(SocketTimeoutException::class.java) {
                synthesize(draft(CloudPreset.COMPAT, base, ""), driver)
            }
            assertEquals("云端请求超时", error.message)
            assertTrue(reachedDecode)
            assertEquals(1, calls.size)
        }
    }

    @Test fun glmUsesWaveAndAppliesTempoOutsideItsRemoteRangeLocally() {
        val samples = ByteArray(24_000 * 2)
        val glmWave = TtsRuntimeHub.encodePcm16ToWav(samples, 24_000, 1)
        loopback({ it.respond(200, glmWave) }) { _, base, calls ->
            val draft = draft(CloudPreset.GLM, "$base/api/paas/v4")
            val driver = CloudDriver(cacheDir = { File("unused-cache-path") })
            val legacy = draft.copy(instructions = "旧版指令").toEngine("cloud_test")
            val legacyConfig = JSONObject(legacy.configJson).put("instructions", "旧版指令")
            val speaker = draft.voices.first().toSpeaker("pack", legacy).copy(speed = 1.5f)
            val normal = driver.synthesize(DriverRequest(speaker, legacy.copy(configJson = legacyConfig.toString()),
                null, "测试文本")) as SynthesisAudio.Pcm16
            val fast = synthesize(draft, driver, speed = 4f) as SynthesisAudio.Pcm16
            val slow = synthesize(draft, driver, speed = 0.4f) as SynthesisAudio.Pcm16
            assertArrayEquals(samples, normal.bytes)
            assertEquals(listOf(1.5, 2.0, 0.5), calls.map { it.json.getDouble("speed") })
            assertTrue(calls.all { it.path == "/api/paas/v4/audio/speech" && it.json.getString("response_format") == "wav" })
            assertTrue(calls.none { it.json.has("instructions") })
            assertEquals(samples.size / 2, fast.bytes.size)
            assertTrue(slow.bytes.size in 59_990..60_010)
        }
    }

    @Test fun baseUrlRejectsAnyQueryBeforeSynthesisOrVoiceDiscovery() = loopback { _, base, calls ->
        val driver = CloudDriver()
        for (query in listOf("?", "?key=old-secret", "?mode=default")) {
            val draft = draft(CloudPreset.COMPAT, "$base/v1$query")
            val error = checkNotNull(draft.connectionError())
            assertTrue(error.contains("不能包含查询参数"))
            assertFalse(error.contains("old-secret"))
            assertEquals(error, draft.validationError())
            assertEquals(error, driver.unavailableReason(draft.toEngine("cloud_demo")))
            assertThrows(IllegalArgumentException::class.java) { synthesize(draft, driver) }
            assertThrows(IllegalStateException::class.java) { driver.discover(draft, DriverCancelToken()) }
        }
        assertTrue(calls.isEmpty())
    }

    @Test fun dashScopeHandlesInlineAndUnauthenticatedDownload() {
        for (data in listOf(base64(wave), null, JSONObject.NULL, "")) loopback({ exchange ->
            if (exchange.call.path == "/audio") exchange.respond(200, wave)
            else {
                val url = "http://127.0.0.1:${exchange.port}/audio?signature=download-token"
                val audio = JSONObject().put("url", url)
                if (data != null) audio.put("data", data)
                exchange.respond(200, """{"output":{"audio":$audio}}""".toByteArray())
            }
        }) { _, base, calls ->
            val audio = synthesize(draft(CloudPreset.DASHSCOPE, "$base/generation")) as SynthesisAudio.Pcm16
            assertArrayEquals(pcm, audio.bytes)
            val request = calls.first()
            assertEquals("/generation", request.path)
            assertEquals("Bearer $first", request.authorization)
            assertEquals("demo", request.json.getString("model"))
            assertEquals("测试文本", request.json.getJSONObject("input").getString("text"))
            assertEquals("voice", request.json.getJSONObject("input").getString("voice"))
            val inline = data == base64(wave)
            assertEquals(if (inline) 1 else 2, calls.size)
            if (!inline) {
                assertEquals("/audio", calls.last().path)
                assertEquals("signature=download-token", calls.last().query)
                assertNull(calls.last().authorization)
            }
        }
    }

    @Test fun gemini38UsesSpeechMetadataAndReturnsValidatedRawPcm() = loopback(::respondWithGeminiPcm) { _, base, calls ->
        val draft = draft(CloudPreset.GEMINI, "$base/v1beta")
            .copy(model = "gemini-3.8-flash-tts", instructions = "小声")
        val audio = synthesize(draft) as SynthesisAudio.Pcm16
        assertEquals(22_050, audio.sampleRate)
        assertEquals(1, audio.channelCount)
        assertArrayEquals(pcm, audio.bytes)
        val request = calls.single()
        assertEquals("/v1beta/models/gemini-3.8-flash-tts:generateContent", request.path)
        assertNull(request.query)
        assertEquals(first, request.googleKey)
        val part = request.geminiPart()
        assertEquals("测试文本", part.getString("text"))
        assertEquals("小声", part.getJSONObject("speechMetadata").getString("style"))
        val generation = request.json.getJSONObject("generationConfig")
        assertEquals("AUDIO", generation.getJSONArray("responseModalities").getString(0))
        assertEquals("voice", generation.getJSONObject("speechConfig").getJSONObject("voiceConfig")
            .getJSONObject("prebuiltVoiceConfig").getString("voiceName"))
    }

    @Test fun gemini38OmitsSpeechMetadataWithoutInstructions() = loopback(::respondWithGeminiPcm) { _, base, calls ->
        synthesize(draft(CloudPreset.GEMINI, "$base/v1beta").copy(model = "gemini-3.8-flash-tts"))
        val part = calls.single().geminiPart()
        assertEquals("测试文本", part.getString("text"))
        assertFalse(part.has("speechMetadata"))
    }

    @Test fun geminiRawPcmAcceptsStereoAndRejectsInvalidChannelsOrIncompleteFrames() {
        for (mime in listOf("audio/pcm; channels=2", "audio/L16; rate=22050; CHANNELS=2")) {
            loopback({ respondWithGeminiPcm(it, mime, pcm) }) { _, base, _ ->
                val audio = synthesize(draft(CloudPreset.GEMINI, base)) as SynthesisAudio.Pcm16
                assertEquals(2, audio.channelCount)
                assertEquals(if (mime.contains("rate=")) 22_050 else 24_000, audio.sampleRate)
                assertArrayEquals(pcm, audio.bytes)
            }
        }
        for ((channels, bytes) in listOf("0" to pcm, "3" to pcm, "abc" to pcm, "2" to pcm.copyOf(2))) {
            loopback({ respondWithGeminiPcm(it, "audio/pcm; channels=$channels", bytes) }) { _, base, _ ->
                assertThrows(IOException::class.java) { synthesize(draft(CloudPreset.GEMINI, base)) }
            }
        }
    }

    @Test fun gemini25KeepsTheInstructionsPrefix() = loopback(::respondWithGeminiPcm) { _, base, calls ->
        synthesize(draft(CloudPreset.GEMINI, "$base/v1beta")
            .copy(model = "models/gemini-2.5-flash-preview-tts", instructions = "小声"))
        val request = calls.single()
        assertEquals("/v1beta/models/gemini-2.5-flash-preview-tts:generateContent", request.path)
        val part = request.geminiPart()
        assertEquals("小声\n\n测试文本", part.getString("text"))
        assertFalse(part.has("speechMetadata"))
    }

    @Test fun otherGeminiModelsAlsoUseSpeechMetadata() = loopback(::respondWithGeminiPcm) { _, base, calls ->
        synthesize(draft(CloudPreset.GEMINI, "$base/v1beta").copy(instructions = "小声"))
        val part = calls.single().geminiPart()
        assertEquals("测试文本", part.getString("text"))
        assertEquals("小声", part.getJSONObject("speechMetadata").getString("style"))
    }

    @Test fun fishUsesModelHeaderAndCanOmitReferenceId() = loopback { _, base, calls ->
        val draft = draft(CloudPreset.FISH, "$base/v1")
        assertArrayEquals(pcm, (synthesize(draft) as SynthesisAudio.Pcm16).bytes)
        synthesize(draft.copy(voices = listOf(CloudVoice("", "默认"))))
        assertEquals("/v1/tts", calls[0].path)
        assertEquals("Bearer $first", calls[0].authorization)
        assertEquals("demo", calls[0].model)
        assertEquals("voice", calls[0].json.getString("reference_id"))
        assertFalse(calls[1].json.has("reference_id"))
    }

    @Test fun rotatesAcrossRequestsAndRetriesOnlySwitchableStatusesWithoutLoggingKeys() {
        for (status in listOf(401, 403, 429, 500, 400, 404)) {
            RuntimeLog.clear()
            loopback({ exchange ->
                if (exchange.call.authorization == "Bearer $first") {
                    exchange.respond(status, "$first $second".toByteArray())
                } else exchange.respond(200, wave)
            }) { _, base, calls ->
                val driver = CloudDriver(cacheDir = { RuntimeEnvironment.getApplication().cacheDir })
                val draft = draft(CloudPreset.OPENAI, "$base/v1", "$first, $second\n# ignored\n$first")
                if (status in listOf(400, 404)) {
                    val error = assertThrows(UpstreamException::class.java) { synthesize(draft, driver) }
                    assertEquals(status, error.status)
                    assertFalse(error.stackTraceToString().contains(first))
                    assertFalse(error.stackTraceToString().contains(second))
                    assertEquals(1, calls.size)
                } else {
                    synthesize(draft, driver)
                    assertEquals(listOf("Bearer $first", "Bearer $second"), calls.map { it.authorization })
                }
                synthesize(draft, driver)
                assertEquals("Bearer $second", calls.last().authorization)
                val log = formatRuntimeLogExport(RuntimeLog.state.value, java.util.Date(0), "test", "15", "JVM").text
                assertTrue(log.contains("Key #1/2"))
                assertFalse(log.contains(first))
                assertFalse(log.contains(second))
            }
        }
    }

    @Test fun retriesShareDeadlineAndCancellationStopsKeySwitch() {
        loopback({ exchange ->
            Thread.sleep(if (exchange.call.authorization == "Bearer $first") 250 else 800)
            exchange.respond(429, byteArrayOf())
        }) { _, base, calls ->
            val driver = CloudDriver(timeoutMs = 950)
            assertThrows(SocketTimeoutException::class.java) {
                synthesize(draft(CloudPreset.OPENAI, base, "$first,$second"), driver)
            }
            assertEquals(listOf("Bearer $first", "Bearer $second"), calls.map { it.authorization })
        }
        val token = DriverCancelToken()
        loopback({ exchange -> token.cancel(); exchange.respond(401, byteArrayOf()) }) { _, base, calls ->
            assertThrows(CancellationException::class.java) {
                synthesize(draft(CloudPreset.OPENAI, base, "$first,$second"), token = token)
            }
            assertEquals(1, calls.size)
        }
    }

    @Test fun discoversCommonVoiceListsAndFiltersEchoedSecrets() {
        for ((payload, expected) in listOf(
            """{"voices":["a",{"id":"b","name":"Beta","gender":"male"},"$first"]}""" to listOf("a", "b"),
            """{"data":[{"voice_id":"x"},{"name":"y"}]}""" to listOf("x", "y"),
            """["z"]""" to listOf("z")
        )) loopback({ exchange ->
            val hit = exchange.call.path == "/api/voices"
            exchange.respond(if (hit) 200 else 404, if (hit) payload.toByteArray() else "$first".toByteArray())
        }) { _, base, calls ->
            val found = CloudDriver().discover(draft(CloudPreset.COMPAT, "$base/v1/audio/speech"), DriverCancelToken())
            assertEquals(expected, found.map { it.code })
            if (expected.last() == "b") assertEquals(CloudVoice("b", "Beta", 1), found.last())
            assertEquals(listOf("/v1/voices", "/v1/audio/voices", "/api/voices"), calls.map { it.path })
        }
        val draft = draft(CloudPreset.GEMINI, "https://example.test/?key=$first")
        assertNotNull(draft.connectionError())
        assertFalse(draft.toString().contains(first))
    }

    @Test fun discoveryStopsAtDiagnosableErrorsInsteadOfProbingPathsThatReturn404() {
        for (status in listOf(400, 401, 403, 429, 503)) {
            loopback({ exchange ->
                val response = if (exchange.call.path == "/v1/voices") status else 404
                exchange.respond(response, first.toByteArray(Charsets.UTF_8))
            }) { _, base, calls ->
                val error = assertThrows(UpstreamException::class.java) {
                    CloudDriver().discover(draft(CloudPreset.COMPAT, "$base/v1"), DriverCancelToken())
                }
                assertEquals(status, error.status)
                assertFalse(error.message.orEmpty().contains(first))
                assertEquals(listOf("/v1/voices"), calls.map { it.path })
            }
        }
    }

    @Test fun discoveryKeepsEarlierKeyRejectionWhenAnotherKeyGets404AtTheSamePath() {
        for (status in listOf(401, 429)) {
            loopback({ exchange ->
                val response = if (exchange.call.authorization == "Bearer $first") status else 404
                exchange.respond(response, ByteArray(0))
            }) { _, base, calls ->
                val error = assertThrows(UpstreamException::class.java) {
                    CloudDriver().discover(draft(CloudPreset.COMPAT, "$base/v1", "$first\n$second"), DriverCancelToken())
                }
                assertEquals(status, error.status)
                assertEquals(listOf("/v1/voices", "/v1/voices"), calls.map { it.path })
            }
        }
    }

    @Test fun discoveryFallsBackWhenSuccessfulResponseHasNoVoiceList() = loopback({ exchange ->
        val body = if (exchange.call.path == "/v1/audio/voices") """{"voices":["found"]}""" else "<html>"
        exchange.respond(200, body.toByteArray(Charsets.UTF_8))
    }) { _, base, calls ->
        val voices = CloudDriver().discover(draft(CloudPreset.COMPAT, "$base/v1"), DriverCancelToken())
        assertEquals(listOf("found"), voices.map { it.code })
        assertEquals(listOf("/v1/voices", "/v1/audio/voices"), calls.map { it.path })
    }

    private fun draft(preset: CloudPreset, base: String, keys: String = first) =
        preset.draft().copy(baseUrl = base, model = "demo", apiKeys = keys, voices = listOf(CloudVoice("voice", "Voice")))

    private fun synthesize(
        draft: CloudEngineDraft, driver: CloudDriver = CloudDriver(cacheDir = { RuntimeEnvironment.getApplication().cacheDir }),
        speed: Float = 1f,
        token: DriverCancelToken = DriverCancelToken()
    ): SynthesisAudio {
        val engine = draft.toEngine("cloud_test")
        val voice = draft.voices.first().toSpeaker("pack", engine).copy(speed = speed)
        return driver.synthesize(DriverRequest(voice, engine, null, "测试文本", cancelToken = token))
    }

    private fun LoopbackRequest.geminiPart(): JSONObject =
        json.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0)

    private fun loopback(
        handler: (LoopbackExchange) -> Unit = { it.respond(200, wave) },
        test: (ServerSocket, String, List<LoopbackRequest>) -> Unit
    ) = withLoopbackHttpServer(handler, test)

    private fun respondWithGeminiPcm(exchange: LoopbackExchange) = respondWithGeminiPcm(exchange, "audio/L16; rate=22050", pcm)

    private fun respondWithGeminiPcm(exchange: LoopbackExchange, mime: String, bytes: ByteArray) {
        exchange.respond(200, """{"candidates":[{"content":{"parts":[{"text":"metadata"},
            {"inlineData":{"mimeType":"$mime","data":"${base64(bytes)}"}}]}}]}""".toByteArray(Charsets.UTF_8))
    }

    private fun base64(bytes: ByteArray) = Base64.getEncoder().encodeToString(bytes)
}
