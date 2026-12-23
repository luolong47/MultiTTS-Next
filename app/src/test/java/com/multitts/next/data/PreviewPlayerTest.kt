package com.multitts.next.data

import android.app.Application
import com.multitts.next.engine.DriverCancelToken
import com.multitts.next.engine.RuntimeLog
import com.multitts.next.engine.SynthesisAudio
import com.multitts.next.engine.TtsRuntimeHub
import com.multitts.next.model.AppSettings
import com.multitts.next.model.EngineInfo
import com.multitts.next.model.EngineKind
import com.multitts.next.model.ReplaceRule
import com.multitts.next.model.Speaker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class PreviewPlayerTest {
    private val speaker = Speaker("voice", "a", "示例", group = "xfpeiyin", groupName = "讯飞",
        packId = "pack", packRevision = "original")
    private val engine = EngineInfo("xfpeiyin", "讯飞", EngineKind.ONLINE_PROTOCOL, 1)
    private val runtime = TtsRuntimeHub.RuntimeSnapshot(
        speakers = listOf(speaker), engines = listOf(engine),
        replaces = listOf(ReplaceRule("rule", "替换", "甲", "乙")),
        settings = AppSettings(narratorSpeakerId = speaker.id, silenceTrimEnabled = true)
    )

    @Test
    fun singleVoiceAppliesRulesAndCachesOnlyAfterCompletePlayback() = runBlocking {
        val fixture = Fixture(this)
        withTimeout(5_000) {
            fixture.player.togglePreview(speaker, "甲。")
            val firstPlayback = fixture.completions.receive()
            assertEquals(listOf("乙。"), fixture.plans.receive().chunks.map { it.text })
            assertEquals(speaker.id, fixture.player.state.value.playingSpeakerId)
            fixture.player.stopPreview()
            firstPlayback()
            assertNull(fixture.player.state.value.playingSpeakerId)

            fixture.player.togglePreview(speaker, "甲。")
            val secondPlayback = fixture.completions.receive()
            assertEquals(listOf("乙。"), fixture.plans.receive().chunks.map { it.text })
            secondPlayback()
            fixture.player.togglePreview(speaker, "甲。")
            fixture.completions.receive().invoke()
            assertTrue(fixture.plans.tryReceive().isFailure)
            assertTrue(fixture.messages.isEmpty())
        }
    }

    @Test
    fun rehearsalPreemptsCombinedPreviewAndStopsRemainingChunks() = runBlocking {
        val fixture = Fixture(this)
        withTimeout(5_000) {
            fixture.player.toggleCombinedReplacePreview(null, "甲。")
            assertEquals("请选择旁白音色，再试听", fixture.player.state.value.combinationMessage)
            fixture.player.toggleCombinedReplacePreview(speaker, "甲。")
            val combined = fixture.completions.receive()
            assertEquals(listOf("甲。"), fixture.plans.receive().chunks.map { it.text })
            assertTrue(fixture.player.state.value.combinationActive)

            fixture.player.playRehearsal(TtsRuntimeHub.PlaybackPlan(
                listOf(runtime.chunk(speaker, "第一句。"), runtime.chunk(speaker, "第二句。")), true
            ))
            combined()
            val first = fixture.completions.receive()
            assertFalse(fixture.player.state.value.combinationActive)
            assertTrue(fixture.player.rehearsal.value.playing)
            assertEquals("第一句。", fixture.rehearsalChunks.receive().first)
            first()
            val second = fixture.completions.receive()
            val (text, token) = fixture.rehearsalChunks.receive()
            assertEquals("第二句。", text)
            fixture.player.stopRehearsal()
            second()
            assertFalse(fixture.player.rehearsal.first { !it.playing }.playing)
            assertTrue(token.isCancelled)
            assertNull(fixture.player.state.value.playingSpeakerId)
        }
    }

    @Test
    fun previewCacheAndSynthesisFailureLogOnlyTextLength() = runBlocking {
        val key = "private-preview-fixture-key"
        val text = "甲试听原文 $key。"
        val fixture = Fixture(this, fail = { IOException("上游回显 $text") })
        RuntimeLog.clear()
        ShadowLog.clear()
        try {
            withTimeout(5_000) {
                fixture.player.togglePreview(speaker, text)
                val complete = fixture.completions.receive()
                val chunks = fixture.plans.receive().chunks
                assertEquals(text.replace('甲', '乙'), chunks.single().text)
                complete()
                fixture.player.togglePreview(speaker, text)
                fixture.completions.receive().invoke()
                assertTrue(fixture.plans.tryReceive().isFailure)

                fixture.player.togglePreview(speaker, "另一次$text")
                fixture.player.state.first { it.synthesizingSpeakerId == null }
            }
            val entries = RuntimeLog.state.value.filter { it.tag == "Synthesize" }
            assertEquals(2, entries.size)
            assertTrue(entries[0].message.startsWith("试听合成失败"))
            assertTrue(entries[0].message.endsWith("字数=${"另一次$text".length}"))
            assertTrue(entries[1].message.startsWith("试听缓存"))
            assertTrue(entries[1].message.endsWith("字数=${text.length}"))
            val logcat = ShadowLog.getLogsForTag("Synthesize").single()
            assertEquals(entries[0].message, logcat.msg)
            assertNull(logcat.throwable)
            for (secret in listOf("试听原文", key)) {
                assertFalse(entries.any { it.message.contains(secret) })
                assertFalse(logcat.msg.contains(secret))
            }
        } finally {
            fixture.player.stopPreview()
            RuntimeLog.clear()
            ShadowLog.clear()
        }
    }

    private inner class Fixture(scope: CoroutineScope, fail: (() -> Exception)? = null) {
        val completions = Channel<() -> Unit>(Channel.UNLIMITED)
        val plans = Channel<TtsRuntimeHub.PlaybackPlan>(Channel.UNLIMITED)
        val rehearsalChunks = Channel<Pair<String, DriverCancelToken>>(Channel.UNLIMITED)
        val messages = mutableListOf<String>()
        private val audio = SynthesisAudio.Pcm16(ByteArray(2), 24_000, 1)
        val player = PreviewPlayer(
            scope, { runtime }, { runtime }, { messages.add(it) },
            { _, complete, _ -> completions.send(complete) }, {},
            { plan, _ ->
                if (fail != null && plan.chunks.first().text.startsWith("另一次")) throw fail()
                plans.trySend(plan).getOrThrow()
                audio
            },
            { chunk, _, token -> rehearsalChunks.trySend(chunk.text to token).getOrThrow(); audio }
        ).apply { retainCurrentPacks(runtime.speakers, emptyList()) }
    }
}
