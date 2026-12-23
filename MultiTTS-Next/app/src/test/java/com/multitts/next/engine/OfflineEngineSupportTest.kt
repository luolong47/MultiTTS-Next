package com.multitts.next.engine

import android.app.Application
import com.multitts.next.engine.offline.IssTtsSpec
import com.multitts.next.engine.offline.OfflineEngineRegistry
import com.multitts.next.model.EngineInfo
import com.multitts.next.model.EngineKind
import com.multitts.next.model.OfflinePluginStatus
import com.multitts.next.model.Speaker
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class OfflineEngineSupportTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun packDir(withResources: Boolean, nestedVariant: String = "30"): File {
        val root = temporary.newFolder()
        root.resolve("engines.yaml").writeText(
            """
            !!org.nobody.multitts.tts.engine.EngineConfig
            engines:
            - code: isstts
              name: IssTTS
              note: ''
              type: inner
            """.trimIndent(),
            Charsets.UTF_8
        )
        root.resolve("config.yaml").writeText(
            """
            isstts:
            - !!org.nobody.multitts.tts.speaker.Speaker
              code: huidi_assist
              name: 慧迪
              avatar: huidi.png
              desc: 助理
              gender: 0
              locale: zh-CN
              param: '62915'
              sampleRate: 24000
              speed: 1.0
              pitch: 1.0
              volume: 1.0
              type: 0
            """.trimIndent(),
            Charsets.UTF_8
        )
        if (withResources) {
            val resources = root.resolve("isstts/$nestedVariant/xTTSRes")
            resources.mkdirs()
            resources.resolve("common.irf").writeBytes(ByteArray(16))
            resources.resolve("huidi.dat").writeBytes(ByteArray(16))
        }
        return root
    }

    @Test
    fun issttsPackWithModelResourcesIsReady() {
        val parsed = PackYamlParser.parseExtractedPack(packDir(withResources = true))
        val engine = parsed.engines.single { it.code == "isstts" }
        assertEquals(EngineKind.OFFLINE_PLUGIN, engine.kind)
        assertEquals(OfflinePluginStatus.READY, engine.offlineStatus)
        assertFalse(parsed.speakers.single().isOnline)
        assertTrue(OfflineEngineRegistry.isBuiltin(engine))
    }

    @Test
    fun issttsPackWithoutModelResourcesReportsMissingResources() {
        val parsed = PackYamlParser.parseExtractedPack(packDir(withResources = false))
        val engine = parsed.engines.single { it.code == "isstts" }
        assertEquals(EngineKind.OFFLINE_PLUGIN, engine.kind)
        assertEquals(OfflinePluginStatus.RESOURCE_MISSING, engine.offlineStatus)
    }

    @Test
    fun unsupportedOfflineEngineRemainsPluginMissing() {
        val root = temporary.newFolder()
        root.resolve("engines.yaml").writeText(
            """
            engines:
            - code: unknown_offline
              name: 未知离线引擎
              type: inner
            """.trimIndent(),
            Charsets.UTF_8
        )
        root.resolve("config.yaml").writeText(
            """
            unknown_offline:
            - !!org.nobody.multitts.tts.speaker.Speaker
              code: voice
              name: 声音
              param: '1'
              type: 0
            """.trimIndent(),
            Charsets.UTF_8
        )
        val parsed = PackYamlParser.parseExtractedPack(root)
        val engine = parsed.engines.single()
        assertEquals(EngineKind.OFFLINE_PLUGIN, engine.kind)
        assertEquals(OfflinePluginStatus.PLUGIN_MISSING, engine.offlineStatus)
        assertFalse(OfflineEngineRegistry.isBuiltin(engine))
    }

    @Test
    fun paramSelectsIssTtsVariantAndVoiceId() {
        val standard = IssTtsSpec.parseParam("62915")
        assertNotNull(standard)
        assertEquals(62915, standard!!.voiceId)
        assertEquals(IssTtsSpec.VARIANT_30, standard.variant)

        val next = IssTtsSpec.parseParam(" 62915 , new ")
        assertNotNull(next)
        assertEquals(62915, next!!.voiceId)
        assertEquals(IssTtsSpec.VARIANT_40, next.variant)

        assertNull(IssTtsSpec.parseParam(""))
        assertNull(IssTtsSpec.parseParam("not-a-voice"))
        assertNull(IssTtsSpec.parseParam("0"))
    }

    @Test
    fun resourceLookupPrefersVariantFolderAndFallsBack() {
        val root = temporary.newFolder()
        val v30 = root.resolve("30/xTTSRes").apply { mkdirs() }
        v30.resolve("common.irf").writeBytes(ByteArray(8))
        val v40 = root.resolve("40/xTTSRes").apply { mkdirs() }
        v40.resolve("common.irf").writeBytes(ByteArray(8))

        assertEquals(
            v40.canonicalPath,
            IssTtsSpec.findResourceDir(root, IssTtsSpec.VARIANT_40)?.canonicalPath
        )
        assertEquals(
            v30.canonicalPath,
            IssTtsSpec.findResourceDir(root, IssTtsSpec.VARIANT_30)?.canonicalPath
        )
        // Asking for a variant that is absent falls back to the other usable layout.
        v40.deleteRecursively()
        assertEquals(
            v30.canonicalPath,
            IssTtsSpec.findResourceDir(root, IssTtsSpec.VARIANT_40)?.canonicalPath
        )
    }

    @Test
    fun normalizeRefreshesStaleStoredOfflineStatus() {
        val packRoot = temporary.newFolder()
        val engineDir = packRoot.resolve("isstts").apply { mkdirs() }
        val resources = engineDir.resolve("xTTSRes").apply { mkdirs() }
        resources.resolve("common.irf").writeBytes(ByteArray(8))
        val speaker = Speaker(
            id = "pack:isstts_huidi",
            code = "huidi_assist",
            name = "慧迪",
            group = "isstts",
            groupName = "IssTTS",
            resourceDir = "isstts"
        )
        val dirs = OfflineEngineRegistry.engineDirs(packRoot, listOf(speaker))
        val stored = EngineInfo(
            code = "isstts", name = "IssTTS", kind = EngineKind.OFFLINE_PLUGIN,
            speakerCount = 1, offlineStatus = OfflinePluginStatus.PLUGIN_MISSING
        )
        assertEquals(OfflinePluginStatus.READY, OfflineEngineRegistry.normalize(stored, dirs).offlineStatus)

        resources.resolve("common.irf").delete()
        assertEquals(
            OfflinePluginStatus.RESOURCE_MISSING,
            OfflineEngineRegistry.normalize(stored, dirs).offlineStatus
        )
    }

    @Test
    fun offlineDriverOnlyAcceptsBuiltinOfflineEngines() {
        val builtin = EngineInfo(
            code = "isstts", name = "IssTTS", kind = EngineKind.OFFLINE_PLUGIN,
            speakerCount = 1, offlineStatus = OfflinePluginStatus.RESOURCE_MISSING
        )
        assertTrue(OfflineEngineDriver.supports(builtin))
        assertTrue(OfflineEngineDriver.capabilities.requiresNetwork.not())
        assertFalse(OfflineEngineDriver.capabilities.supportsPitch)
        assertNotNull(OfflineEngineDriver.unavailableReason(builtin))

        val online = builtin.copy(kind = EngineKind.ONLINE_PROTOCOL)
        assertFalse(OfflineEngineDriver.supports(online))

        val unknown = builtin.copy(code = "other_offline")
        assertFalse(OfflineEngineDriver.supports(unknown))
    }
}
