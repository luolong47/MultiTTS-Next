package com.multitts.next.engine

import com.multitts.next.model.RoleRule
import kotlin.math.roundToInt

internal fun appendTrailingPausePcm16(
    pcmBytes: ByteArray, sampleRate: Int, channelCount: Int, pauseMs: Int
): ByteArray {
    if (pauseMs <= 0) return pcmBytes
    require(isSupportedPcm16Format(sampleRate, channelCount)) {
        "PCM 采样率须为 8000..96000 Hz，声道数须为 1..2"
    }
    val frameSize = channelCount * 2
    require(pcmBytes.size % frameSize == 0) { "PCM 音频帧不完整" }
    val frames = sampleRate.toLong() * pauseMs.coerceAtMost(RoleRule.MAX_TRAILING_PAUSE_MS) / 1000L
    val totalBytes = pcmBytes.size.toLong() + frames * frameSize
    require(totalBytes <= DecodeBudget.MAX_PCM_BYTES) { "追加停顿后 PCM 音频超过 32 MiB 上限" }
    return pcmBytes.copyOf(totalBytes.toInt())
}

internal object Pcm16Normalizer {
    fun mono(
        bytes: ByteArray, sourceRate: Int, channels: Int, targetRate: Int, token: DriverCancelToken? = null
    ): ByteArray {
        token?.throwIfCancelled()
        require(isSupportedPcm16Format(sourceRate, channels) && isSupportedPcm16Format(targetRate, 1)) {
            "PCM 采样率须为 8000..96000 Hz，声道数须为 1..2"
        }
        require(bytes.size % (channels * 2) == 0) { "PCM 音频帧不完整" }
        if (bytes.isEmpty()) return bytes
        val frames = bytes.size / (channels * 2)
        val outputFrames = ((frames.toLong() * targetRate + sourceRate / 2) / sourceRate).coerceAtLeast(1)
        require(outputFrames * 2 <= DecodeBudget.MAX_PCM_BYTES) { "重采样 PCM 音频超过 32 MiB 上限" }
        if (channels == 1 && sourceRate == targetRate) return bytes
        val result = ByteArray(outputFrames.toInt() * 2)

        fun sample(frame: Int): Double {
            var total = 0L
            for (channel in 0 until channels) {
                val offset = (frame * channels + channel) * 2
                total += (bytes[offset].toInt() and 0xff) or (bytes[offset + 1].toInt() shl 8)
            }
            return total.toDouble() / channels
        }

        for (frame in 0 until outputFrames.toInt()) {
            if ((frame and 1023) == 0) token?.throwIfCancelled()
            val numerator = frame.toLong() * sourceRate
            val left = (numerator / targetRate).coerceAtMost(frames.toLong() - 1).toInt()
            val fraction = (numerator % targetRate).toDouble() / targetRate
            val first = sample(left)
            val value = if (fraction == 0.0 || left == frames - 1) first
                else first + (sample(left + 1) - first) * fraction
            val rounded = value.roundToInt()
            result[frame * 2] = rounded.toByte()
            result[frame * 2 + 1] = (rounded shr 8).toByte()
        }
        token?.throwIfCancelled()
        return result
    }
}
