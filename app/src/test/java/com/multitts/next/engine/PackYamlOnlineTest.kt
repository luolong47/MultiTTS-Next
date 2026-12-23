package com.multitts.next.engine

import android.app.Application
import com.multitts.next.model.EngineKind
import com.multitts.next.model.OfflinePluginStatus
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class PackYamlOnlineTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun aispeechAndSogouTemplatesKeepWrappedScalars() {
        val yaml = """
            !!org.nobody.multitts.tts.engine.EngineConfig
            engines:
            - code: http_aispeech
              type: http
              url: https://dds.dui.ai/runtime/v1/synthesize?speed={{2-speakSpeed*0.015}}&volume={{speakVolume*4}}
              note: >-
                first
                second
            - code: http_sougou
              type: http
              url: 'http://example.org/tts,{"method":"POST","body":"text={{java.encodeURI(java.encodeURI(speakText))}}&speed={{(speakSpeed
                *0.02)}}"}'
        """.trimIndent()
        val (aispeech, sogou) = PackYamlParser.parseEnginesYaml(yaml)
        assertEquals("first second", aispeech.note)
        assertTrue(JSONObject(aispeech.configJson).getString("url").endsWith("{{speakVolume*4}}"))
        assertEquals(EngineKind.HTTP_PLUGIN, sogou.kind)
        val url = JSONObject(sogou.configJson).getString("url")
        assertTrue(url.contains("{{(speakSpeed *0.02)}}"))
        assertTrue(url.contains("{{java.encodeURI(java.encodeURI(speakText))}}"))
    }

    @Test fun microsoftAndClipchampStylesDecodeLegacyQuoting() {
        val yaml = """
            mstrans:
            - !!org.nobody.multitts.tts.speaker.Speaker
              code: voice1
              name: Voice One
              extendUI: '[{''code'': ''langSkill'', ''name'': ''语言技能'', ''value'': '''',
                ''candidate'': {'''': ''默认'', ''en-US'': ''English (United
                States)''}}]'
            clipchamp:
            - code: voice2
              name: Voice Two
              extendUI: "[{\n  \"code\": \"style\",\n  \"name\": \"风\
                格\",\n  \"value\": \"Default\",\n  \"candidate\": {\"Default\": \"默认\"}\n}]"
        """.trimIndent()
        val (microsoft, clipchamp) = PackYamlParser.parseConfigYaml(yaml)
        assertEquals("English (United States)", microsoft.extendUI.single().candidates["en-US"])
        assertEquals("langSkill", microsoft.extendUI.single().code)
        assertEquals("风格", clipchamp.extendUI.single().name)
        assertEquals("Default", clipchamp.extendUI.single().value)
    }

    @Test fun classifiesInnerPerEngineAtImport() {
        val directory = temporary.newFolder()
        directory.resolve("engines.yaml").writeText("""
            - code: unknown-online
              type: inner
            - code: unknown-offline
              type: inner
            - code: edgetts
              type: inner
            - code: explicit-offline
              type: offline
            - code: template
              type: inner
              sign: token
        """.trimIndent(), Charsets.UTF_8)
        directory.resolve("config.yaml").writeText("""
            unknown-online:
            - {code: online, name: Online, type: 1}
            - {code: local, name: Local, type: 0}
            unknown-offline:
            - {code: local, name: Local, type: 0}
            - {code: unspecified, name: Unspecified}
            edgetts:
            - {code: edge, name: Edge}
            explicit-offline:
            - {code: missing, name: Missing}
        """.trimIndent(), Charsets.UTF_8)
        val parsed = PackYamlParser.parseExtractedPack(directory)
        assertEquals(listOf(EngineKind.ONLINE_PROTOCOL, EngineKind.OFFLINE_PLUGIN, EngineKind.ONLINE_PROTOCOL,
            EngineKind.OFFLINE_PLUGIN, EngineKind.HTTP_PLUGIN), parsed.engines.map { it.kind })
        assertFalse(parsed.speakers.single { it.code == "unspecified" }.isOnline)
        assertTrue(parsed.speakers.single { it.code == "edge" }.isOnline)
        assertEquals(OfflinePluginStatus.PLUGIN_MISSING, parsed.engines.single { it.code == "unknown-offline" }.offlineStatus)
        assertEquals(OfflinePluginStatus.NOT_APPLICABLE, parsed.engines.single { it.code == "unknown-online" }.offlineStatus)
    }

    @Test fun duplicateHttpEngineKeepsTheFirstUsableDefinitionAcrossManifests() {
        val manifests = listOf(
            "" to "- {code: http_test, type: http, url: '', header: {X-Placeholder: unused}}",
            "a/" to """
                - code: http_test
                  type: http
                  url: 'https://example.org/tts'
                  header: {X-Variant: usable}
                  note: 可用模板
                  param: {webView: {loginUrl: 'https://example.org/login'}}
            """.trimIndent(),
            "b/" to "- {code: http_test, url: 'https://example.org/other'}"
        )
        val archive = ByteArrayOutputStream().also { bytes ->
            ZipOutputStream(bytes, Charsets.UTF_8).use { zip ->
                for ((index, manifest) in manifests.withIndex()) {
                    val (prefix, engines) = manifest
                    for ((name, yaml) in mapOf(
                        "config.yaml" to "http_test: [{code: voice$index, name: Voice $index}]",
                        "engines.yaml" to engines
                    )) {
                        zip.putNextEntry(ZipEntry(prefix + name))
                        zip.write(yaml.toByteArray(Charsets.UTF_8))
                        zip.closeEntry()
                    }
                }
            }
        }
        val directory = temporary.newFolder()
        archive.toByteArray().inputStream().use { PackYamlParser.extractZip(it, directory) }
        val parsed = PackYamlParser.parseExtractedPack(directory)
        val engine = parsed.engines.single()
        val draft = HttpEngineDraft.from(engine)
        assertEquals(EngineKind.HTTP_PLUGIN, engine.kind)
        assertEquals("可用模板", draft.note)
        assertEquals("https://example.org/tts", draft.url)
        assertEquals("usable", JSONObject(draft.headers).getString("X-Variant"))
        assertNull(draft.validate().message)
        assertTrue(engine.requiresLogin)
        assertEquals(listOf("voice0", "voice1", "voice2"), parsed.speakers.map { it.code })
    }

    @Test fun detectsWebViewLoginInYamlMappingAndJsonScalar() {
        val engines = PackYamlParser.parseEnginesYaml("""
            - code: clipchamp
              type: inner
              param: |-
                {"webView":{"loginUrl":"https://example.org/login"}}
            - code: guagua
              type: inner
              param:
                webView:
                  loginUrl: https://example.org/login
            - code: public
              param: '{"webView":{"loginUrl":null}}'
        """.trimIndent())
        assertEquals(listOf(true, true, false), engines.map { it.requiresLogin })
        val wrapped = JSONObject().put("param", """{"webView":{"loginUrl":"https://example.org/"}}""")
        assertTrue(PackYamlParser.configRequiresLogin(wrapped))
    }
}
