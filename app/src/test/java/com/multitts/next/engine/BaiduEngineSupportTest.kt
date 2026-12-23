package com.multitts.next.engine

import android.app.Application
import com.multitts.next.engine.offline.BaiduOfflineEngine
import com.multitts.next.engine.offline.BaiduOfflineSpec
import com.multitts.next.engine.offline.BdoTtsClient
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
class BaiduEngineSupportTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun bdettsPack(withModel: Boolean): File {
        val root = temporary.newFolder()
        root.resolve("engines.yaml").writeText(
            """
            !!org.nobody.multitts.tts.engine.EngineConfig
            engines:
            - code: bdetts
              name: BDeTTS
              type: inner
            """.trimIndent(),
            Charsets.UTF_8
        )
        root.resolve("config.yaml").writeText(
            """
            bdetts:
            - !!org.nobody.multitts.tts.speaker.Speaker
              code: duxiaoxiao
              name: 度小小
              param: '90013,com.baidu.BaiduMap,'
              sampleRate: 24000
              speed: 1.0
              pitch: 1.0
              volume: 1.0
              type: 0
            """.trimIndent(),
            Charsets.UTF_8
        )
        if (withModel) {
            val dir = root.resolve("bdetts/90013")
            val acoustic = dir.resolve("acoustic").apply { mkdirs() }
            acoustic.resolve("duxiaoxiao.voc.dat").writeBytes(ByteArray(32))
            dir.resolve("text.dat").writeBytes(ByteArray(32))
            dir.resolve("licence.dat").writeBytes(ByteArray(32))
        }
        return root
    }

    @Test
    fun bdettsPackWithAcousticModelIsReady() {
        val parsed = PackYamlParser.parseExtractedPack(bdettsPack(withModel = true))
        val engine = parsed.engines.single { it.code == "bdetts" }
        assertEquals(EngineKind.OFFLINE_PLUGIN, engine.kind)
        assertEquals(OfflinePluginStatus.READY, engine.offlineStatus)
        assertFalse(parsed.speakers.single().isOnline)
        assertTrue(OfflineEngineDriver.supports(engine))
    }

    @Test
    fun bdettsPackWithoutAcousticModelReportsMissingResources() {
        val parsed = PackYamlParser.parseExtractedPack(bdettsPack(withModel = false))
        val engine = parsed.engines.single { it.code == "bdetts" }
        assertEquals(EngineKind.OFFLINE_PLUGIN, engine.kind)
        assertEquals(OfflinePluginStatus.RESOURCE_MISSING, engine.offlineStatus)
    }

    @Test
    fun bdettsParamDefaultsAndOverrides() {
        val mapped = BaiduOfflineSpec.parseParam("90013,com.baidu.BaiduMap,")
        assertEquals("90013", mapped.modelId)
        assertEquals("com.baidu.BaiduMap", mapped.packageName)
        assertNull(mapped.extName)
        assertNull(mapped.textName)

        val detailed = BaiduOfflineSpec.parseParam("6082724,com.baidu.searchbox.tts.plugin,ext,5,txt")
        assertEquals("6082724", detailed.modelId)
        assertEquals("com.baidu.searchbox.tts.plugin", detailed.packageName)
        assertEquals("ext", detailed.extName)
        assertEquals("5", detailed.style)
        assertEquals("txt", detailed.textName)

        val empty = BaiduOfflineSpec.parseParam("")
        assertEquals("90013", empty.modelId)
        assertEquals("com.baidu.BaiduMap", empty.packageName)
    }

    @Test
    fun bdettsPathsFollowOriginalLayoutAndSwapRule() {
        val root = temporary.newFolder()
        val modelDir = root.resolve("bdetts/6082724")
        val acoustic = modelDir.resolve("acoustic").apply { mkdirs() }
        acoustic.resolve("voice.voc.dat").writeBytes(ByteArray(8))
        acoustic.resolve("ext.ext.dat").writeBytes(ByteArray(8))
        modelDir.resolve("text.dat").writeBytes(ByteArray(8))
        modelDir.resolve("licence.dat").writeBytes(ByteArray(8))
        val speaker = Speaker(
            id = "pack:bdetts_voice", code = "voice", name = "声音",
            group = "bdetts", groupName = "BDeTTS", param = "6082724,com.baidu.searchbox.tts.plugin,ext",
            resourceDir = "bdetts"
        )
        val paths = BaiduOfflineEngine.resolvePaths(modelDir, speaker, BaiduOfflineSpec.parseParam(speaker.param))
        assertTrue(paths.speechPath.name.endsWith(".ext.dat"))
        assertEquals("voice.voc.dat", paths.extPath?.name)
        assertNotNull(paths.textPath.takeIf { it.isFile })
    }

    @Test
    fun bdottsDriverClaimsOnlineEngineAndParsesVoiceParam() {
        val engine = EngineInfo(
            code = "bdotts", name = "BDoTTS", kind = EngineKind.ONLINE_PROTOCOL, speakerCount = 2
        )
        assertTrue(BdoTtsDriver.supports(engine))
        assertTrue(BdoTtsDriver.capabilities.requiresNetwork)
        assertFalse(BdoTtsDriver.supports(engine.copy(code = "bdetts")))

        assertEquals(4100, BdoTtsClient.parseParam("").per)
        assertEquals(1337, BdoTtsClient.parseParam("").pdt)
        assertEquals(3, BdoTtsClient.parseParam("3").per)
        assertEquals(90013, BdoTtsClient.parseParam("3,90013").pdt)
    }

    @Test
    fun lvtvFrameRoundTrip() {
        val payload = "{\"tex\":\"你好\"}".toByteArray(Charsets.UTF_8)
        val frame = BdoTtsClient.buildLvtvFrame(1, payload, 7)
        val parsed = BdoTtsClient.parseLvtvFrame(frame)
        assertEquals(1, parsed.msgType)
        assertEquals(7, parsed.seq)
        assertTrue(payload.contentEquals(parsed.body))
    }

    @Test
    fun baiduEnginesExposeThreeTimesSpeed() {
        assertEquals(3f, BdoTtsDriver.capabilities.tuningSpeedRange.endInclusive, 0f)
        assertEquals(3f, BdoTtsDriver.capabilities.playbackSpeedRange.endInclusive, 0f)
        assertEquals(3f, OfflineEngineDriver.capabilities.tuningSpeedRange.endInclusive, 0f)
        assertEquals(3f, OfflineEngineDriver.capabilities.playbackSpeedRange.endInclusive, 0f)
        assertEquals(5f, BdoTtsClient.nativeSpeed(1f), 0.001f)
        assertEquals(15f, BdoTtsClient.nativeSpeed(2f), 0.001f)
        assertEquals(25f, BdoTtsClient.nativeSpeed(3f), 0.001f)
    }
}
