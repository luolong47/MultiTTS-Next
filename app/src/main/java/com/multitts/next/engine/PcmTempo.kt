package com.multitts.next.engine

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
internal object PcmTempo {
    private const val BUFFER_BYTES = 16 * 1024

    fun change(pcm: PcmPipeline.PcmData, speed: Float, token: DriverCancelToken): SynthesisAudio.Pcm16 {
        val processor = SonicAudioProcessor().apply {
            setSpeed(speed)
            configure(AudioFormat(pcm.sampleRate, pcm.channelCount, C.ENCODING_PCM_16BIT))
            flush()
        }
        val frameBytes = pcm.channelCount * 2
        if (!processor.isActive) return SynthesisAudio.Pcm16(pcm.pcmBytes, pcm.sampleRate, pcm.channelCount)
        val bufferSize = (BUFFER_BYTES / frameBytes).coerceAtLeast(1) * frameBytes
        val input = ByteBuffer.allocateDirect(bufferSize).order(ByteOrder.nativeOrder())
        val transfer = ByteArray(bufferSize)
        val output = ByteArrayOutputStream()

        fun drain() {
            val available = processor.output
            while (available.hasRemaining()) {
                token.throwIfCancelled()
                val size = minOf(available.remaining(), transfer.size)
                DecodeBudget.validateChunk(size, 0, available.remaining(), output.size())
                available.get(transfer, 0, size)
                output.write(transfer, 0, size)
            }
        }

        var offset = 0
        while (offset < pcm.pcmBytes.size) {
            token.throwIfCancelled()
            val size = minOf(pcm.pcmBytes.size - offset, input.capacity())
            input.clear()
            input.put(pcm.pcmBytes, offset, size)
            input.flip()
            processor.queueInput(input)
            drain()
            offset += size
        }
        processor.queueEndOfStream()
        drain()
        token.throwIfCancelled()
        val bytes = if (output.size() > 0) output.toByteArray() else ByteArray(frameBytes)
        return SynthesisAudio.Pcm16(bytes, pcm.sampleRate, pcm.channelCount)
    }
}
