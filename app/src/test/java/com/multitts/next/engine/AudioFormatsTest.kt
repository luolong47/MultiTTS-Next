package com.multitts.next.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class AudioFormatsTest {
    private val id3 = byteArrayOf(73, 68, 51, 4, 0, 0, 0, 0, 0, 0)
    private val frame = byteArrayOf(0xff.toByte(), 0xfb.toByte(), 0x90.toByte(), 0x64)

    private fun read(bytes: ByteArray) = XfPeiyinClient.requireXfAudio(bytes)

    @Test
    fun mp3AcceptsId3AndMpegLayerThreeHeaders() {
        val id3Response = id3.copyOf(256)
        val frameResponse = frame.copyOf(256)
        assertArrayEquals(id3Response, read(id3Response).bytes)
        val audio = read(frameResponse)
        assertEquals(SynthesisAudio.Encoding.MP3, audio.format)
        assertArrayEquals(frameResponse, audio.bytes)
    }

    @Test
    fun riffWaveIsDetectedFromTheResponseBody() {
        val wave = TtsRuntimeHub.encodePcm16ToWav(ByteArray(256), 24_000, 1)
        val audio = read(wave)
        assertEquals(SynthesisAudio.Encoding.WAV, audio.format)
        assertArrayEquals(wave, audio.bytes)
    }

    @Test
    fun waveRequires44BytesAndAcceptsShortPcm() {
        val header = TtsRuntimeHub.encodePcm16ToWav(byteArrayOf(), 24_000, 1)
        for (size in listOf(12, 43)) {
            assertThrows(IOException::class.java) { read(header.copyOf(size)) }
        }
        val shortWave = TtsRuntimeHub.encodePcm16ToWav(ByteArray(160), 4_000, 1)
        assertArrayEquals(header, read(header).bytes)
        assertArrayEquals(shortWave, read(shortWave).bytes)
    }

    @Test
    fun mp3RejectsHtmlAndInvalidMpegHeader() {
        val html = "<html>error</html>".toByteArray(Charsets.UTF_8)
        listOf(html, """{"error":"busy"}""".toByteArray(), byteArrayOf(-1, -1, -1, -1)).forEach { bytes ->
            assertTrue(assertThrows(IOException::class.java) { read(bytes) }
                .message.orEmpty().contains("MP3"))
        }
    }

    @Test
    fun mp3RejectsResponsesShorterThan256Bytes() {
        for (shortResponse in listOf(frame, id3.copyOf(255))) {
            assertThrows(IOException::class.java) { read(shortResponse) }
        }
        assertEquals(256, read(id3.copyOf(256)).bytes.size)
    }

    @Test
    fun standardWaveDecodesDirectlyWithPaddedAncillaryChunk() {
        val samples = byteArrayOf(1, 2, 3, 4)
        val wave = TtsRuntimeHub.encodePcm16ToWav(samples, 24_000, 1)
        val junk = byteArrayOf(74, 85, 78, 75, 1, 0, 0, 0, 9, 0)
        val padded = wave.copyOfRange(0, 12) + junk + wave.copyOfRange(12, wave.size)
        ByteBuffer.wrap(padded).order(ByteOrder.LITTLE_ENDIAN).putInt(4, padded.size - 8)
        val pcm = PcmPipeline.toPcm16(
            File("unused-cache-path"), SynthesisAudio.Encoded(padded, SynthesisAudio.Encoding.WAV), false
        )
        assertArrayEquals(samples, pcm.pcmBytes)
        assertEquals(24_000, pcm.sampleRate)
        assertEquals(1, pcm.channelCount)
    }

    @Test
    fun malformedWaveFallsBackAndPcmLimitIsChecked() {
        val wave = TtsRuntimeHub.encodePcm16ToWav(ByteArray(8), 24_000, 1)
        assertNull(readPcm16Wave(wave.copyOf(wave.size - 1), 100, null))
        val nonPcm = wave.clone().apply { this[20] = 3 }
        assertNull(readPcm16Wave(nonPcm, 100, null))
        assertThrows(IllegalStateException::class.java) { readPcm16Wave(wave, 4, null) }
        assertThrows(IllegalStateException::class.java) { DecodeBudget.validateChunk(3, 4, 6, 0) }
        assertThrows(IllegalStateException::class.java) {
            DecodeBudget.validateChunk(3, 0, 3, DecodeBudget.MAX_PCM_BYTES - 2)
        }
    }

    @Test
    fun invalidPcmFormatsAreRejectedBeforeDecodingOrResampling() {
        val wave = TtsRuntimeHub.encodePcm16ToWav(ByteArray(12), 24_000, 1)
        for ((rate, channels) in listOf(1_000_000 to 1, 7_999 to 1, 24_000 to 3, 24_000 to 0)) {
            val malformed = wave.clone()
            ByteBuffer.wrap(malformed).order(ByteOrder.LITTLE_ENDIAN)
                .putShort(22, channels.toShort()).putInt(24, rate)
                .putInt(28, rate * channels * 2).putShort(32, (channels * 2).toShort())
            assertThrows(IllegalArgumentException::class.java) { readPcm16Wave(malformed, 100, null) }
            assertThrows(IllegalArgumentException::class.java) { SynthesisAudio.Pcm16(ByteArray(12), rate, channels) }
            assertThrows(IllegalArgumentException::class.java) { Pcm16Normalizer.mono(ByteArray(12), rate, channels, 24_000) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            Pcm16Normalizer.mono(ByteArray(12), 24_000, 1, Int.MAX_VALUE)
        }
    }

    @Test
    fun trailingPauseClampsAndChecksFormatAndBudget() {
        val stereoFrame = byteArrayOf(1, 2, 3, 4)
        assertSame(stereoFrame, appendTrailingPausePcm16(stereoFrame, 0, 0, 0))
        val extraBytes = 44_101 * 400 / 1000 * 4
        assertArrayEquals(stereoFrame + ByteArray(extraBytes), appendTrailingPausePcm16(stereoFrame, 44_101, 2, 900))
        assertThrows(IllegalArgumentException::class.java) { appendTrailingPausePcm16(stereoFrame, 7_999, 2, 50) }
        assertThrows(IllegalArgumentException::class.java) { appendTrailingPausePcm16(stereoFrame, 8_000, 3, 50) }
        assertThrows(IllegalArgumentException::class.java) { appendTrailingPausePcm16(ByteArray(2), 8_000, 2, 50) }
        val full = ByteArray(DecodeBudget.MAX_PCM_BYTES)
        assertThrows(IllegalArgumentException::class.java) { appendTrailingPausePcm16(full, 8_000, 2, 50) }
    }

    @Test
    fun normalizerChecksOutputBytesBeforeUpsampling() {
        val samples = ByteArray(3 * 1024 * 1024)
        val error = assertThrows(IllegalArgumentException::class.java) {
            Pcm16Normalizer.mono(samples, 8_000, 1, 96_000)
        }
        assertTrue(error.message.orEmpty().contains("32 MiB"))
        assertEquals(24, Pcm16Normalizer.mono(ByteArray(8), 8_000, 1, 24_000).size)
    }

    @Test
    fun normalizerInterruptsAnActiveResampleWhenCancelled() {
        val token = DriverCancelToken()
        val samples = ByteArray(2 * 1024 * 1024)
        val result = FutureTask { Pcm16Normalizer.mono(samples, 8_000, 1, 96_000, token) }
        val worker = thread(isDaemon = true) { result.run() }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        fun isSampling() = worker.stackTrace.any {
            it.className == Pcm16Normalizer::class.java.name && it.methodName.startsWith("mono\$sample")
        }
        try {
            var sampling = isSampling()
            while (!sampling && !result.isDone && System.nanoTime() < deadline) {
                Thread.yield()
                sampling = isSampling()
            }
            assertTrue("resampling loop did not start", sampling)
            token.cancel()
            val failure = assertThrows(ExecutionException::class.java) { result.get(5, TimeUnit.SECONDS) }
            assertTrue(failure.cause is CancellationException)
        } finally {
            token.cancel()
            worker.join(5_000)
        }
    }

    @Test
    fun decoderChecksCancellationDeadlineAndEosIdleLimit() {
        val token = DriverCancelToken()
        var now = 0L
        val budget = DecodeBudget(token) { now }
        budget.checkActive()
        token.cancel()
        assertThrows(CancellationException::class.java) { budget.checkActive() }
        assertThrows(CancellationException::class.java) {
            PcmPipeline.toPcm16(
                File("unused-cache-path"), SynthesisAudio.Encoded(id3, SynthesisAudio.Encoding.MP3), false, token
            )
        }
        val timeout = DecodeBudget(null) { now }
        now += TimeUnit.SECONDS.toNanos(18)
        assertThrows(IllegalStateException::class.java) { timeout.checkActive() }
        val stalled = DecodeBudget(null)
        repeat(99) { stalled.onOutput(inputEnded = true, madeProgress = false) }
        stalled.onOutput(inputEnded = true, madeProgress = true)
        repeat(99) { stalled.onOutput(inputEnded = true, madeProgress = false) }
        assertThrows(IllegalStateException::class.java) { stalled.onOutput(inputEnded = true, madeProgress = false) }
    }

    @Test
    fun wavWritesLittleEndianHeaderAndPcm() {
        val wav = Pcm16WavBuffer(0).apply {
            append(byteArrayOf(1, 2, 3, 4))
            append(byteArrayOf(5, 6, 7, 8))
        }.finish(24_000, 2)
        assertEquals(52, wav.size)
        val header = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        fun marker(offset: Int, size: Int) = String(wav, offset, size, Charsets.US_ASCII)
        assertEquals("RIFF", marker(0, 4))
        assertEquals(44, header.getInt(4))
        assertEquals("WAVEfmt ", marker(8, 8))
        assertEquals(16, header.getInt(16))
        assertEquals(1, header.getShort(20).toInt())
        assertEquals(2, header.getShort(22).toInt())
        assertEquals(24_000, header.getInt(24))
        assertEquals(96_000, header.getInt(28))
        assertEquals(4, header.getShort(32).toInt())
        assertEquals(16, header.getShort(34).toInt())
        assertEquals("data", marker(36, 4))
        assertEquals(8, header.getInt(40))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8), wav.copyOfRange(44, 52))
    }
}
