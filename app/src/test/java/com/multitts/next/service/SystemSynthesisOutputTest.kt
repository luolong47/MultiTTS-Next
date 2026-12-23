package com.multitts.next.service

import android.speech.tts.SynthesisCallback
import android.speech.tts.TextToSpeech
import com.multitts.next.engine.DriverCancelToken
import com.multitts.next.engine.RoleRouter
import com.multitts.next.model.RoleProfile
import com.multitts.next.model.RoleRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemSynthesisOutputTest {
    @Test
    fun successStartsOnceAndCompletesOnce() {
        val callback = RecordingCallback()
        val output = SystemSynthesisOutput(callback) { true }
        assertTrue(output.start(24_000))
        assertFalse(output.start(24_000))
        output.finish()
        output.finish()
        output.fail(TextToSpeech.ERROR_SYNTHESIS)
        assertEquals(listOf("start", "done"), callback.calls)
    }

    @Test
    fun errorBeforeAudioStartsCallbackAndReportsOnlyError() {
        val callback = RecordingCallback()
        val output = SystemSynthesisOutput(callback) { true }
        output.fail(TextToSpeech.ERROR_NOT_INSTALLED_YET)
        output.finish()
        assertEquals(listOf("start", "error ${TextToSpeech.ERROR_NOT_INSTALLED_YET}"), callback.calls)
    }

    @Test
    fun unsuccessfulStartDoesNotSendTerminalCallback() {
        val callback = RecordingCallback(TextToSpeech.ERROR)
        val output = SystemSynthesisOutput(callback) { true }
        assertFalse(output.start(24_000))
        output.fail(TextToSpeech.ERROR_OUTPUT)
        output.finish()
        assertEquals(listOf("start"), callback.calls)
    }

    @Test
    fun stopDuringPlatformStartSuppressesFurtherCallbacks() {
        var active = true
        val callback = RecordingCallback(onStart = { active = false })
        val output = SystemSynthesisOutput(callback) { active }
        assertFalse(output.start(24_000))
        output.finish()
        output.fail(TextToSpeech.ERROR_OUTPUT)
        assertEquals(listOf("start"), callback.calls)
    }

    @Test
    fun stopClearsOnlyTheActiveCallerAndInvalidatesItsPendingPreview() {
        val state = SystemSynthesisState()
        val otherToken = DriverCancelToken()
        val other = state.begin(200, otherToken) { it() }
        assertTrue(other.commit(preview(other, "李四说道：“另一段。”").update))
        assertTrue(state.finish(otherToken))

        val token = DriverCancelToken()
        val session = state.begin(100, token) { it() }
        assertTrue(session.commit(preview(session, "李四说道：“我说完了。”张三说道：“我还没说完").update))
        val pending = preview(session, "这句仍归张三。")
        assertEquals("张三", pending.segments.single().role?.name)
        var cancelled = false
        var dispatch: (() -> Unit)? = null
        token.onCancel { cancelled = true }
        state.stop { dispatch = it }
        assertTrue(token.isCancelled)
        assertFalse(cancelled)
        dispatch?.invoke()
        assertTrue(cancelled)
        assertFalse(session.commit(pending.update))
        assertTrue(state.finish(token))

        val restarted = state.begin(100, DriverCancelToken()) { it() }
        assertFalse(preview(restarted, "这是新章节的旁白。").segments.single().dialogue)
        assertNull(preview(restarted, "“这是新书里的对白。”").segments.single().role)
        assertEquals("李四", preview(other, "“接着读。”").segments.single().role?.name)
    }

    @Test
    fun orderedRequestsKeepMemoryUntilStopEvenAfterSynthesisFinishes() {
        val state = SystemSynthesisState()
        val first = DriverCancelToken()
        val session = state.begin(100, first) { it() }
        assertTrue(session.commit(preview(session, "张三说道：“第一句。”李四说道：“第二句。”").update))
        assertTrue(state.finish(first))
        val next = DriverCancelToken()
        val sameCaller = state.begin(100, next) { it() }
        val alternating = preview(sameCaller, "“第三句。”")
        assertEquals("张三", alternating.segments.single().role?.name)
        assertTrue(sameCaller.commit(alternating.update))
        assertTrue(state.finish(next))

        state.stop { it() }
        assertNull(preview(state.begin(100, DriverCancelToken()) { it() }, "“另一本书。”").segments.single().role)
    }

    private fun preview(session: RoleRouter.Session, text: String) = RoleRouter.preview(
        text, listOf(RoleRule("a", "张三"), RoleRule("b", "李四")), RoleProfile.GLOBAL_ID,
        filter = false, remember = true, session = session, nowMillis = 1
    ) { true }

    private class RecordingCallback(
        private val startResult: Int = TextToSpeech.SUCCESS,
        private val onStart: () -> Unit = {}
    ) : SynthesisCallback {
        val calls = mutableListOf<String>()

        override fun start(sampleRate: Int, audioFormat: Int, channelCount: Int): Int {
            calls += "start"
            onStart()
            return startResult
        }

        override fun error(errorCode: Int) {
            calls += "error $errorCode"
        }

        override fun done(): Int {
            calls += "done"
            return TextToSpeech.SUCCESS
        }

        override fun getMaxBufferSize() = 4096
        override fun audioAvailable(buffer: ByteArray, offset: Int, length: Int) = TextToSpeech.SUCCESS
        override fun error() = error(TextToSpeech.ERROR_SYNTHESIS)
        override fun hasStarted() = "start" in calls
        override fun hasFinished() = "done" in calls
    }
}
