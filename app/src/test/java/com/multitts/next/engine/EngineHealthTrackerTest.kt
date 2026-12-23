package com.multitts.next.engine

import com.multitts.next.model.EngineKey
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class EngineHealthTrackerTest {
    @Test fun twoFailuresCoolOnlyTheAffectedInstanceAndRecoverOnMonotonicClock() {
        var now = 500L
        val tracker = EngineHealthTracker { now }
        val key = EngineKey("pack-a", "engine")
        val another = EngineKey("pack-b", "engine")
        repeat(2) {
            assertThrows(UpstreamException::class.java) { tracker.run(key, "Demo") { throw UpstreamException(429, "上游限流") } }
        }
        assertEquals("HTTP 429 · 上游限流", tracker.state.value[key]?.reason)
        assertEquals(60L, tracker.secondsLeft(key))
        assertEquals("ok", tracker.run(another, "Other") { "ok" })
        var requested = false
        val blocked = assertThrows(EngineHealthTracker.CoolingException::class.java) {
            tracker.run(key, "Demo") { requested = true }
        }
        assertFalse(requested)
        assertTrue(blocked.message.orEmpty().contains("立即恢复"))
        now += 59_001
        assertEquals(1L, tracker.secondsLeft(key))
        now += 999
        assertEquals(0L, tracker.secondsLeft(key))
        assertThrows(SocketTimeoutException::class.java) { tracker.run(key, "Demo") { throw SocketTimeoutException() } }
        assertEquals(1, tracker.state.value[key]?.failures)
        tracker.reset(key)
        assertFalse(key in tracker.state.value)
    }

    @Test fun ignoresCancellationNoNetworkAndLocalValidationAndSuccessfulSynthesisResets() {
        val tracker = EngineHealthTracker { 1 }
        val key = EngineKey("pack", "engine")
        for (failure in listOf(CancellationException(), TtsRuntimeHub.NetworkUnavailableException(), IllegalArgumentException())) {
            assertThrows(failure.javaClass) { tracker.run(key, "Demo") { throw failure } }
        }
        assertTrue(tracker.state.value.isEmpty())
        assertThrows(IOException::class.java) { tracker.run(key, "Demo") { throw IOException() } }
        tracker.run(key, "Demo") { Unit }
        assertTrue(tracker.state.value.isEmpty())
    }

    @Test fun incompleteUpstreamAudioTriggersCooldownBeforeSynthesisCanSucceed() {
        val tracker = EngineHealthTracker { 1 }
        val key = EngineKey("pack", "engine")
        val wave = TtsRuntimeHub.encodePcm16ToWav(ByteArray(8), 24_000, 1)
        val audio = SynthesisAudio.Encoded(wave.copyOf(wave.size - 1), SynthesisAudio.Encoding.WAV)
        repeat(3) {
            assertThrows(IOException::class.java) {
                tracker.run(key, "Demo") {
                    PcmPipeline.decodeUpstream(File("unused-cache-path"), audio, DriverCancelToken())
                }
            }
            assertEquals(it + 1, tracker.state.value[key]?.failures)
        }
        assertEquals(15L, tracker.secondsLeft(key))
    }

    @Test fun clientErrorsExceptRateLimitingPreserveTheOriginalErrorAndDoNotCount() {
        val tracker = EngineHealthTracker { 1 }
        val key = EngineKey("pack", "engine")
        for (status in listOf(400, 401, 403, 404, 499)) {
            val failure = UpstreamException(status, "上游拒绝请求")
            repeat(3) {
                val thrown = assertThrows(UpstreamException::class.java) { tracker.run(key, "Demo") { throw failure } }
                assertSame(failure, thrown)
            }
        }
        assertTrue(tracker.state.value.isEmpty())
        assertThrows(SocketTimeoutException::class.java) { tracker.run(key, "Demo") { throw SocketTimeoutException() } }
        val existing = tracker.state.value
        assertThrows(UpstreamException::class.java) { tracker.run(key, "Demo") { throw UpstreamException(403, "无权访问") } }
        assertEquals(existing, tracker.state.value)
        assertEquals(0L, tracker.secondsLeft(key))
    }

    @Test fun resetPackInvalidatesInflightFailuresForRemovedEngines() {
        val tracker = EngineHealthTracker { 1 }
        val key = EngineKey("pack", "removed")
        assertThrows(IOException::class.java) {
            tracker.run(key, "Test") {
                tracker.resetPack(key.packId)
                throw IOException()
            }
        }
        assertTrue(tracker.state.value.isEmpty())
    }

    @Test fun timeoutUsesThreeConsecutiveFailuresAndFifteenSecondCooldown() {
        var now = 100L
        val tracker = EngineHealthTracker { now }
        val key = EngineKey("pack", "engine")
        repeat(3) { index ->
            assertThrows(SocketTimeoutException::class.java) {
                tracker.run(key, "Demo") { throw SocketTimeoutException() }
            }
            assertEquals(if (index == 2) 15L else 0L, tracker.secondsLeft(key))
        }
        assertEquals("上游请求超时", tracker.state.value[key]?.reason)
        now += 15_000
        assertEquals(0L, tracker.secondsLeft(key))
    }

    @Test fun acceptsExactly32MiBAndRejectsTheNextFrameBeforeWriting() {
        val max = 32 * 1024 * 1024
        val wav = Pcm16WavBuffer()
        val chunk = ByteArray(max / 4)
        repeat(4) { wav.append(chunk) }
        val error = assertThrows(IllegalArgumentException::class.java) { wav.append(ByteArray(2)) }
        assertTrue(error.message.orEmpty().contains("32 MiB"))
        assertEquals(max + 44, wav.finish(24_000, 1).size)
        assertThrows(IllegalArgumentException::class.java) { Pcm16WavBuffer(max + 1) }
    }
}
