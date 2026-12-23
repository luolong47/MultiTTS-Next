package com.multitts.next.engine

import com.multitts.next.data.PreviewPlayer
import com.multitts.next.model.Speaker
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class PcmPipelineTest {
    private val cache = File("unused-cache-path")
    private val token = DriverCancelToken()
    private val speaker = Speaker(id = "test", code = "voice", name = "测试", group = "test", groupName = "测试", volume = 2f)

    @Test fun volcGainPreservesWaveformWhenRequestedGainWouldClip() {
        val pcm = audio(20_000, 10_000, -10_000)
        val tuned = VolcTranslatorDriver.tuneAudio(cache, pcm, speaker, token) as SynthesisAudio.Pcm16
        assertArrayEquals(shortArrayOf(32_767, 16_384, -16_383), samples(tuned))
    }

    @Test fun xunfeiAppliesVolumeAboveUnityLocally() {
        val pcm = audio(1_000, -1_000)
        assertArrayEquals(shortArrayOf(2_000, -2_000), samples(XfPeiyinDriver.tuneAudio(cache, pcm, speaker, token)))
        assertArrayEquals(samples(pcm), samples(XfPeiyinDriver.tuneAudio(cache, pcm, speaker.copy(volume = 0.5f), token)))
    }

    @Test fun rehearsalAppendsRolePauseWithOrWithoutSilenceTrim() {
        val pcm = audio(4_000, -4_000)
        val chunk = TtsRuntimeHub.SynthesisChunk(speaker, "对白", null, trailingPauseMs = 250)
        for (trim in listOf(false, true)) {
            val result = PreviewPlayer.rehearsalAudio(cache, pcm, chunk, trim, token) as SynthesisAudio.Pcm16
            assertArrayEquals(shortArrayOf(4_000, -4_000) + ShortArray(6_000), samples(result))
        }
    }

    private fun audio(vararg samples: Short): SynthesisAudio.Pcm16 {
        val buffer = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        buffer.asShortBuffer().put(samples)
        return SynthesisAudio.Pcm16(buffer.array(), 24_000, 1)
    }

    private fun samples(audio: SynthesisAudio.Pcm16): ShortArray =
        ShortArray(audio.bytes.size / 2).also {
            ByteBuffer.wrap(audio.bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it)
        }
}
