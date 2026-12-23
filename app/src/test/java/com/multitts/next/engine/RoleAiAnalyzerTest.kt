package com.multitts.next.engine

import android.app.Application
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.multitts.next.model.RoleGender
import com.multitts.next.ui.components.CloudKeyClipboard
import com.multitts.next.ui.components.cloudKeyVisualTransformation
import com.multitts.next.ui.components.isCloudKeyCopyOrCut
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class RoleAiAnalyzerTest {
    private val keys = "fixture-first-key, fixture-second-key\nfixture-third-key"

    @Test fun postsOpenAiMessagesAndPreservesZhipuPathWithoutDuplicatingSuffix() = server { base, calls ->
        val analyzer = RoleAiAnalyzer { true }
        for (suffix in listOf("/api/paas/v4/", "/api/paas/v4/chat/completions///")) {
            val result = analyzer.analyze(RoleAiConfig(base + suffix, "glm-4-flash", keys), "林动说道：走吧。",
                emptySet(), DriverCancelToken())
            assertEquals("林动", result.characters.single().name)
        }
        assertEquals(listOf("Bearer fixture-first-key", "Bearer fixture-second-key"), calls.map { it.authorization })
        for (call in calls) {
            assertEquals("POST", call.method)
            assertEquals("/api/paas/v4/chat/completions", call.path)
            assertEquals("application/json; charset=utf-8", call.type)
            assertEquals("glm-4-flash", call.json.getString("model"))
            val messages = call.json.getJSONArray("messages")
            assertEquals("system", messages.getJSONObject(0).getString("role"))
            assertTrue(messages.getJSONObject(0).getString("content").contains("明确出场"))
            assertEquals("user", messages.getJSONObject(1).getString("role"))
            assertEquals("林动说道：走吧。", messages.getJSONObject(1).getString("content"))
        }
    }

    @Test fun removesOnlyATerminalSpeechPathWhenCopyingAndCallingTheEngine() = server { base, calls ->
        val analyzer = RoleAiAnalyzer { true }
        val paths = listOf(
            Triple("$base/v1/audio/speech", "$base/v1", "/v1/chat/completions"),
            Triple("$base/v1/audio/speech/", "$base/v1", "/v1/chat/completions"),
            Triple(" \t$base/v1/AuDiO/SPEECH/// \n", "$base/v1", "/v1/chat/completions"),
            Triple("$base/v1", "$base/v1", "/v1/chat/completions"),
            Triple("$base/v1/", "$base/v1/", "/v1/chat/completions"),
            Triple("$base/audio/speech", "$base/", "/chat/completions"),
            Triple("$base/audio/speech/proxy", "$base/audio/speech/proxy", "/audio/speech/proxy/chat/completions")
        )
        for ((input, copiedBase, _) in paths) {
            val engine = CloudPreset.OPENAI.draft().copy(baseUrl = input, apiKeys = keys).toEngine("fixture")
            val imported = checkNotNull(RoleAiConfig.fromEngine(engine))
            assertEquals(input, copiedBase, imported.baseUrl)
            for (config in listOf(imported, imported.copy(baseUrl = input))) {
                assertEquals("林动", analyzer.analyze(config, "正文", emptySet(), DriverCancelToken()).characters.single().name)
            }
        }
        assertEquals(paths.flatMap { listOf(it.third, it.third) }, calls.map { it.path })
    }

    @Test fun retries401And429WithinOneShardAndLeavesOptionalAuthorizationOff() = server({ exchange, index ->
        when (index) {
            0 -> exchange.reply(401, "expired")
            1 -> exchange.reply(429, "rate limited")
            else -> exchange.reply(200, envelope(goodContent))
        }
    }) { base, calls ->
        val analyzer = RoleAiAnalyzer { true }
        val config = RoleAiConfig(base, "demo", keys)
        analyzer.analyze(config, "正文", emptySet(), DriverCancelToken())
        analyzer.analyze(config.copy(apiKeys = ""), "正文", emptySet(), DriverCancelToken())
        assertEquals(listOf("Bearer fixture-first-key", "Bearer fixture-second-key", "Bearer fixture-third-key", null),
            calls.map { it.authorization })
    }

    @Test fun doesNotRotateOn400Or404OrFollowRedirectsAndDiscardsCredentialBearingErrors() {
        val secrets = listOf("fixture-first-key", "opaque-upstream-secret", "Authorization:", "?signature=")
        for (status in listOf(400, 404, 307)) server({ exchange, _ ->
            exchange.reply(status, secrets.joinToString(" "), mapOf("Location" to "/redirected?signature=opaque-upstream-secret"))
        }) { base, calls ->
            RuntimeLog.clear()
            ShadowLog.clear()
            val config = RoleAiConfig(base, "model", keys)
            val failure = assertThrows(RoleAiException::class.java) {
                RoleAiAnalyzer { true }.analyze(config, "正文", emptySet(), DriverCancelToken())
            }
            val diagnostic = failure.stackTraceToString() + RuntimeLog.state.value + ShadowLog.getLogs()
            for (secret in secrets) assertFalse(diagnostic.contains(secret))
            assertNull(failure.cause)
            assertFalse(config.toString().contains("fixture-first-key"))
            assertEquals(1, calls.size)
        }
    }

    @Test fun dropsSuccessfulResponseRowsEchoingAnyConfiguredKey() = server({ exchange, _ ->
        val aliases = JSONArray((1..20).map { "别名$it" }).put("含 fixture-third-key 的别名")
        val rows = JSONArray()
            .put(JSONObject().put("name", "含 fixture-first-key 的名字"))
            .put(JSONObject().put("name", "林动").put("aliases", aliases))
            .put(JSONObject().put("name", "青檀").put("note", "前".repeat(25) + "fixture-second-key"))
            .put(JSONObject().put("name", "岩师").put("gender", "fixture-third-key"))
            .put(JSONObject().put("name", "绫清竹").put("note", "fixture-\u0001second-key"))
            .put(JSONObject().put("name", "小貂").put("note", "同行者"))
        exchange.reply(200, envelope(JSONObject().put("characters", rows).toString()))
    }) { base, calls ->
        val result = RoleAiAnalyzer { true }.analyze(RoleAiConfig(base, "demo", keys), "正文", emptySet(), DriverCancelToken())
        assertEquals(listOf(RoleAiAnalyzer.Character("小貂", emptyList(), RoleGender.UNKNOWN, "同行者")), result.characters)
        assertEquals("Bearer fixture-first-key", calls.single().authorization)
    }

    @Test fun validatesHttpsPrivateAddressesQueriesAndUtf8FieldSizes() {
        val config = RoleAiConfig("http://api.example.test/v1", "model", keys)
        assertTrue(config.validationError()!!.contains("必须使用 HTTPS"))
        for (host in listOf("localhost", "127.8.0.3", "[::1]", "10.20.30.40", "172.31.0.7", "192.168.2.5", "[fdff::5]")) {
            assertNull(config.copy(baseUrl = "http://$host/v1").validationError())
        }
        for (host in listOf("127.0.0.1.example", "172.32.0.1", "169.254.169.254", "[fe80::1]")) {
            assertTrue(config.copy(baseUrl = "http://$host/v1").validationError()!!.contains("必须使用 HTTPS"))
        }
        assertNull(config.copy(apiKeys = "").validationError())
        assertTrue(config.copy(baseUrl = "https://example.test/v1?secret=do-not-echo").validationError()!!.let {
            it.contains("查询参数") && !it.contains("do-not-echo")
        })
        val safe = config.copy(baseUrl = "https://example.test/v1")
        assertNull(safe.copy(model = "𠀀".repeat(16_384)).validationError())
        assertTrue(safe.copy(model = "𠀀".repeat(16_385)).validationError()!!.contains("64 KiB"))
    }

    @Test fun importsOnlyCompatibleSpeechEngineConnectionsWithTextModelDefaults() {
        val originals = listOf(CloudPreset.OPENAI, CloudPreset.GLM, CloudPreset.COMPAT, CloudPreset.GEMINI).map {
            it.draft().copy(baseUrl = "https://example.test/${it.name}", apiKeys = keys).toEngine(it.name)
        }
        val before = originals.map { it.configJson }
        val imports = originals.map(RoleAiConfig::fromEngine)
        assertEquals(listOf("gpt-4o-mini", "glm-4-flash", "", null), imports.map { it?.model })
        assertEquals(listOf("https://example.test/OPENAI", "https://example.test/GLM", "https://example.test/COMPAT"),
            imports.filterNotNull().map { it.baseUrl })
        assertEquals(parseCloudKeys(keys), parseCloudKeys(imports.first()!!.apiKeys))
        assertEquals(before, originals.map { it.configJson })
    }

    @Test fun extractsFirstValidJsonFromFencesAndCleansCharacters() {
        val note = "明".repeat(40)
        val aliases = JSONArray().put("她").put("林动").put(" 长达${"文".repeat(80)} ").put(3)
        repeat(RoleValidator.MAX_ALIASES + 4) { aliases.put("别名$it") }
        val role = JSONObject().put("name", " 林动 ").put("gender", " male ").put("note", note).put("aliases", aliases)
        val json = JSONArray().put(JSONObject().put("name", "众人")).put(JSONObject().put("name", "字".repeat(81))).put(role)
        val parsed = RoleAiAnalyzer.parseCharacters("说明 {bad json}。{\"other\":[]}\n```json\n$json\n```\n另一个 []").single()
        assertEquals("林动", parsed.name)
        assertEquals(RoleGender.MALE, parsed.gender)
        assertEquals("明".repeat(24), parsed.note)
        assertEquals(List(RoleValidator.MAX_ALIASES) { "别名$it" }, parsed.aliases)
        assertEquals("AI 返回内容不是有效 JSON，请更换模型或重试", assertThrows(RoleAiException::class.java) {
            RoleAiAnalyzer.parseCharacters("```json\n{characters:[{'name':'林动'}]}\n```")
        }.message)
    }

    @Test fun samplesLongInputAndMergesTransitiveAliasesAcrossThreeShards() = server({ exchange, shard ->
        val text = when (shard) {
            0 -> """{"characters":[{"name":"林动","aliases":["动儿"],"gender":"unknown"},{"name":"林公子"},{"name":"旧角色"}]}"""
            1 -> """[{"name":"动儿","aliases":["林公子"],"gender":"male","note":"主角"},{"name":"青檀","gender":"female"}]"""
            else -> """[{"name":"林公子","aliases":["小林"]},{"name":"青檀"}]"""
        }
        exchange.reply(200, envelope(text))
    }) { base, calls ->
        assertEquals(listOf(10_000), RoleAiAnalyzer.sample("甲".repeat(10_000)).map { it.length })
        assertEquals(listOf(8_000, 2_001), RoleAiAnalyzer.sample("甲".repeat(10_001)).map { it.length })
        val text = "章".repeat(16_000) + ('a'..'h').joinToString("") { it.toString().repeat(5_500) }
        val progress = mutableListOf<RoleAiAnalyzer.Progress>()
        val result = RoleAiAnalyzer { true }.analyze(RoleAiConfig(base, "demo"), text, setOf("旧角色"), DriverCancelToken(), progress::add)
        val inputs = calls.map { it.json.getJSONArray("messages").getJSONObject(1).getString("content") }
        assertEquals(listOf(8_000, 8_000, 8_000), inputs.map { it.length })
        assertEquals("章".repeat(8_000), inputs.first())
        assertEquals(('a'..'h').toList(), inputs.last().lines().map { it.first() })
        assertEquals((1..3).map { RoleAiAnalyzer.Progress(24_000, it, 3) }, progress)
        assertEquals(1, result.skipped)
        val first = result.characters.first()
        assertEquals("林动", first.name)
        assertEquals(setOf("动儿", "林公子", "小林"), first.aliases.toSet())
        assertEquals(RoleGender.MALE, first.gender)
        assertEquals("主角", first.note)
        assertEquals(4, first.count)
        assertEquals(2, result.characters.last().count)
    }

    @Test fun limitsFinalCandidatesAndRejectsOfflineBeforeConnecting() {
        val more = JSONArray().apply { repeat(111) { put(JSONObject().put("name", "角色 $it")) } }
        server({ exchange, _ -> exchange.reply(200, envelope(more.toString())) }) { base, calls ->
            val config = RoleAiConfig(base, "demo")
            val offline = assertThrows(RoleAiException::class.java) {
                RoleAiAnalyzer { false }.analyze(config, "正文", emptySet(), DriverCancelToken())
            }
            assertTrue(offline.message!!.contains("无网络连接"))
            assertTrue(calls.isEmpty())
            assertEquals(100, RoleAiAnalyzer { true }.analyze(config, "正文", emptySet(), DriverCancelToken()).characters.size)
        }
    }

    @Test fun cancellationAbortsAnInFlightRequest() {
        val accepted = CountDownLatch(1)
        val release = CountDownLatch(1)
        server({ _, _ -> accepted.countDown(); release.await(5, TimeUnit.SECONDS) }) { base, _ ->
            val token = DriverCancelToken()
            val worker = FutureTask {
                assertThrows(CancellationException::class.java) {
                    RoleAiAnalyzer { true }.analyze(RoleAiConfig(base, "demo"), "正文", emptySet(), token)
                }
            }
            thread(isDaemon = true) { worker.run() }
            try {
                assertTrue(accepted.await(5, TimeUnit.SECONDS))
                token.cancel()
                worker.get(2, TimeUnit.SECONDS)
            } finally {
                release.countDown()
            }
        }
    }

    @Test fun commonHiddenKeyFieldMaintainsPasswordSemanticsBlocksWritesAndAllowsPaste() {
        val hidden = cloudKeyVisualTransformation(false)
        assertTrue(hidden is PasswordVisualTransformation)
        val credential = AnnotatedString(keys)
        assertEquals("•".repeat(keys.length), hidden.filter(credential).text.text)
        assertEquals(credential, cloudKeyVisualTransformation(true).filter(credential).text)
        val original = AnnotatedString("clipboard fixture")
        var clip = original
        val protected = CloudKeyClipboard(object : ClipboardManager {
            override fun getText() = clip
            override fun setText(annotatedString: AnnotatedString) { clip = annotatedString }
        })
        protected.setText(credential)
        protected.setClip(null)
        assertEquals(original, protected.getText())
        assertTrue(listOf(Key.C, Key.X, Key.Insert).all { isCloudKeyCopyOrCut(it, true, false) })
        assertTrue(listOf(Key.Copy, Key.Cut).all { isCloudKeyCopyOrCut(it, false, false) })
        assertTrue(isCloudKeyCopyOrCut(Key.Delete, false, true))
        assertFalse(isCloudKeyCopyOrCut(Key.V, true, false))
    }

    private fun server(reply: (LoopbackExchange, Int) -> Unit = { exchange, _ -> exchange.reply(200, envelope(goodContent)) },
        check: (String, List<LoopbackRequest>) -> Unit) {
        var index = 0
        withLoopbackHttpServer({ reply(it, index++) }) { _, base, calls -> check(base, calls) }
    }

    private fun LoopbackExchange.reply(status: Int, text: String, headers: Map<String, String> = emptyMap()) =
        respond(status, text.toByteArray(Charsets.UTF_8), headers)

    private fun envelope(content: String): String = JSONObject().put("choices", JSONArray()
        .put(JSONObject().put("message", JSONObject().put("content", content)))).toString()

    private companion object {
        const val goodContent = """{"characters":[{"name":"林动","gender":"male"}]}"""
    }
}
