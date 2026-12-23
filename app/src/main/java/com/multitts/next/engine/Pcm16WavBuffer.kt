package com.multitts.next.engine

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal class Pcm16WavBuffer(initialPcmBytes: Int = 8192) {
    private val output = Buffer(initialPcmBytes)

    fun append(pcm: ByteArray) = output.append(pcm)

    fun finish(sampleRate: Int, channels: Int): ByteArray {
        val pcmSize = output.size() - HEADER_SIZE
        val blockAlign = channels * 2
        require(sampleRate > 0 && channels in 1..(Short.MAX_VALUE / 2) && pcmSize % blockAlign == 0)
        val wav = output.bytes()
        ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(wav.size - 8)
            put("WAVEfmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1)
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(Math.multiplyExact(sampleRate, blockAlign))
            putShort(blockAlign.toShort())
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(pcmSize)
        }
        return wav
    }

    private class Buffer(initialPcmBytes: Int) : ByteArrayOutputStream(HEADER_SIZE + checkedSize(initialPcmBytes.toLong())) {
        init {
            count = HEADER_SIZE
        }

        fun append(pcm: ByteArray) {
            val required = HEADER_SIZE + checkedSize(size() - HEADER_SIZE + pcm.size.toLong())
            if (required > buf.size) {
                val capacity = maxOf(required, buf.size * 2).coerceAtMost(HEADER_SIZE + DecodeBudget.MAX_PCM_BYTES)
                buf = buf.copyOf(capacity)
            }
            write(pcm, 0, pcm.size)
        }

        fun bytes(): ByteArray = if (buf.size == count) buf else toByteArray()
    }

    private companion object {
        const val HEADER_SIZE = 44
        fun checkedSize(size: Long): Int {
            require(size in 0..DecodeBudget.MAX_PCM_BYTES.toLong()) { "合并音频超过 32 MiB 上限" }
            return size.toInt()
        }
    }
}
