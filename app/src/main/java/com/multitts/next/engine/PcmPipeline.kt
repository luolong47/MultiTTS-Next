package com.multitts.next.engine

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import kotlinx.coroutines.CancellationException
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

private class AudioCacheException(cause: IOException) : IllegalStateException("无法写入音频解码缓存", cause)

internal class DecodeBudget(
    private val token: DriverCancelToken?,
    private val nowNanos: () -> Long = System::nanoTime
) {
    private val deadline = nowNanos() + TimeUnit.SECONDS.toNanos(18)
    private var emptyAfterEos = 0

    fun checkActive() {
        token?.throwIfCancelled()
        check(nowNanos() - deadline < 0) { "音频解码超时" }
    }

    fun onOutput(inputEnded: Boolean, madeProgress: Boolean) {
        emptyAfterEos = if (inputEnded && !madeProgress) emptyAfterEos + 1 else 0
        check(emptyAfterEos < 100) { "音频解码器未完成输出" }
    }

    companion object {
        const val MAX_PCM_BYTES = 32 * 1024 * 1024

        fun validateChunk(size: Int, offset: Int, limit: Int, accumulated: Int) {
            check(size >= 0 && offset >= 0 && offset <= limit && size <= limit - offset) {
                "无效的 PCM 解码缓冲区"
            }
            check(size <= MAX_PCM_BYTES - accumulated) { "PCM 音频超过字节上限" }
        }
    }
}

internal object PcmPipeline {
    data class PcmData(
        val pcmBytes: ByteArray,
        val sampleRate: Int,
        val channelCount: Int
    )

    private const val SILENCE_THRESHOLD = 512

    internal fun processPcm16(pcm: PcmData, trimSilence: Boolean, token: DriverCancelToken? = null): PcmData {
        val bytes = pcm.pcmBytes
        check(isSupportedPcm16Format(pcm.sampleRate, pcm.channelCount)) { "无效的 PCM 音频格式" }
        check(bytes.size <= DecodeBudget.MAX_PCM_BYTES) { "PCM 音频超过 32 MiB 上限" }
        val frameSize = pcm.channelCount * 2
        val frameCount = bytes.size / frameSize
        if (frameCount == 0) return pcm.copy(pcmBytes = ByteArray(frameSize))

        val alignedSize = frameCount * frameSize
        if (!trimSilence) {
            return if (alignedSize == bytes.size) pcm else pcm.copy(pcmBytes = bytes.copyOf(alignedSize))
        }

        fun framesFor(ms: Int) = (pcm.sampleRate.toLong() * ms / 1000).toInt().coerceAtLeast(1)
        val edgePadding = framesFor(40)
        val minGap = framesFor(160)
        val minPause = framesFor(60)
        val output = ByteArrayOutputStream()
        var copyFrom = 0
        var frame = 0
        while (frame < frameCount) {
            if (frame % 4096 == 0) token?.throwIfCancelled()
            if (!isSilentFrame(bytes, frame * frameSize, frameSize)) {
                frame++
                continue
            }
            val start = frame
            do {
                frame++
                if (frame % 4096 == 0) token?.throwIfCancelled()
            } while (frame < frameCount && isSilentFrame(bytes, frame * frameSize, frameSize))

            val length = frame - start
            if (length == frameCount) {
                val silentFrames = minOf(frameCount, (pcm.sampleRate / 100).coerceAtLeast(1))
                return pcm.copy(pcmBytes = ByteArray(silentFrames * frameSize))
            }
            val keep = when {
                start == 0 || frame == frameCount -> minOf(edgePadding, length)
                length >= minGap -> minOf(length, maxOf(length / 4, minPause))
                else -> length
            }
            if (keep == length) continue

            output.write(bytes, copyFrom * frameSize, (start - copyFrom) * frameSize)
            // 保留静音段贴近语音的部分，拼接点始终落在完整帧上。
            val keepHead = when {
                start == 0 -> 0
                frame == frameCount -> keep
                else -> keep / 2
            }
            val keepTail = keep - keepHead
            output.write(bytes, start * frameSize, keepHead * frameSize)
            output.write(bytes, (frame - keepTail) * frameSize, keepTail * frameSize)
            copyFrom = frame
        }
        if (copyFrom == 0 && alignedSize == bytes.size) return pcm
        output.write(bytes, copyFrom * frameSize, alignedSize - copyFrom * frameSize)
        return pcm.copy(pcmBytes = output.toByteArray())
    }

    private fun isSilentFrame(bytes: ByteArray, offset: Int, frameSize: Int): Boolean {
        for (sample in offset until offset + frameSize step 2) {
            val value = (bytes[sample].toInt() and 0xff) or (bytes[sample + 1].toInt() shl 8)
            if (value !in -SILENCE_THRESHOLD..SILENCE_THRESHOLD) return false
        }
        return true
    }

    fun tuneUpstream(
        cacheDir: File, audio: SynthesisAudio, speed: Float, gain: Float, token: DriverCancelToken
    ): SynthesisAudio.Pcm16 {
        val pcm = decodeUpstream(cacheDir, audio, token)
        val tuned = PcmTempo.change(pcm, speed, token)
        return if (gain == 1f) tuned else tuned.copy(
            bytes = scalePcm16(tuned.bytes, gain, token, preventClipping = true)
        )
    }

    fun forPlayback(
        cacheDir: File, audio: SynthesisAudio, trimSilence: Boolean, token: DriverCancelToken,
        targetRate: Int = 0, mono: Boolean = false, trailingPauseMs: Int = 0
    ): SynthesisAudio.Pcm16 {
        val pcm = toPcm16(cacheDir, audio, trimSilence, token)
        val rate = if (targetRate == 0) pcm.sampleRate else targetRate
        val channels = if (mono) 1 else pcm.channelCount
        val bytes = if (mono) {
            Pcm16Normalizer.mono(pcm.pcmBytes, pcm.sampleRate, pcm.channelCount, rate, token)
        } else {
            require(rate == pcm.sampleRate)
            pcm.pcmBytes
        }
        token.throwIfCancelled()
        return SynthesisAudio.Pcm16(appendTrailingPausePcm16(bytes, rate, channels, trailingPauseMs), rate, channels)
    }

    fun toPcm16(
        cacheDir: File,
        audio: SynthesisAudio,
        trimSilence: Boolean,
        token: DriverCancelToken? = null
    ): PcmData {
        token?.throwIfCancelled()
        val pcm = decodeAudio(cacheDir, audio, token)
        token?.throwIfCancelled()
        return processPcm16(pcm, trimSilence, token).also { token?.throwIfCancelled() }
    }

    internal fun decodeUpstream(cacheDir: File, audio: SynthesisAudio, token: DriverCancelToken): PcmData {
        token.throwIfCancelled()
        return try {
            if (audio is SynthesisAudio.Encoded && audio.format == SynthesisAudio.Encoding.WAV &&
                !hasCompleteWaveContainer(audio.bytes, token)
            ) throw IOException("上游 WAV 音频不完整")
            decodeAudio(cacheDir, audio, token).also { pcm ->
                token.throwIfCancelled()
                check(pcm.pcmBytes.isNotEmpty() && pcm.pcmBytes.size % (pcm.channelCount * 2) == 0) {
                    "音频缺少完整 PCM 帧"
                }
            }
        } catch (error: AudioCacheException) {
            token.throwIfCancelled()
            throw error
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            token.throwIfCancelled()
            throw IOException("上游音频解码失败或数据不完整")
        }
    }

    private fun decodeAudio(cacheDir: File, audio: SynthesisAudio, token: DriverCancelToken?): PcmData =
        when (audio) {
            is SynthesisAudio.Pcm16 -> PcmData(audio.bytes, audio.sampleRate, audio.channelCount)
            is SynthesisAudio.Encoded -> {
                val wave = if (audio.format == SynthesisAudio.Encoding.WAV) {
                    readPcm16Wave(audio.bytes, DecodeBudget.MAX_PCM_BYTES, token)
                } else null
                wave ?: decodeToPcm16(cacheDir, audio, token)
            }
        }
    private fun decodeToPcm16(cacheDir: File, audio: SynthesisAudio.Encoded, token: DriverCancelToken?): PcmData {
        val budget = DecodeBudget(token)
        val tempFile = try {
            File.createTempFile("tts_dec_", ".${audio.format.extension}", cacheDir)
        } catch (error: IOException) {
            throw AudioCacheException(error)
        }
        var extractorToRelease: MediaExtractor? = null
        return try {
            try {
                tempFile.writeBytes(audio.bytes)
            } catch (error: IOException) {
                throw AudioCacheException(error)
            }
            val extractor = MediaExtractor().also { extractorToRelease = it }
            budget.checkActive()
            extractor.setDataSource(tempFile.absolutePath)

            var audioTrackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                budget.checkActive()
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    format = f
                    break
                }
            }
            if (audioTrackIndex < 0 || format == null) {
                error("音频流无有效音轨")
            }
            extractor.selectTrack(audioTrackIndex)
            val mime = checkNotNull(format.getString(MediaFormat.KEY_MIME)) { "音频格式缺少 MIME 类型" }
            var sampleRate = format.intOrZero(MediaFormat.KEY_SAMPLE_RATE)
            var channelCount = format.intOrZero(MediaFormat.KEY_CHANNEL_COUNT)

            val codec = MediaCodec.createDecoderByType(mime)

            val pcmOut = ByteArrayOutputStream()
            val bufferInfo = MediaCodec.BufferInfo()
            var sawInputEos = false
            var sawOutputEos = false
            var codecStarted = false

            try {
                codec.configure(format, null, null, 0)
                codec.start()
                codecStarted = true
                while (!sawOutputEos) {
                    budget.checkActive()
                    if (!sawInputEos) {
                        val inIdx = codec.dequeueInputBuffer(10_000)
                        if (inIdx >= 0) {
                            val buf = checkNotNull(codec.getInputBuffer(inIdx)) { "解码器缺少输入缓冲区" }
                            val sampleSize = extractor.readSampleData(buf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                sawInputEos = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000)
                    var madeProgress = false
                    if (outIdx >= 0) {
                        try {
                            check(bufferInfo.size >= 0) { "无效的 PCM 解码缓冲区" }
                            if (bufferInfo.size > 0) {
                                val outBuf = checkNotNull(codec.getOutputBuffer(outIdx)) { "解码器缺少输出缓冲区" }
                                DecodeBudget.validateChunk(bufferInfo.size, bufferInfo.offset, outBuf.limit(), pcmOut.size())
                                val chunk = ByteArray(bufferInfo.size)
                                outBuf.position(bufferInfo.offset)
                                outBuf.get(chunk)
                                pcmOut.write(chunk)
                                madeProgress = true
                            }
                        } finally {
                            codec.releaseOutputBuffer(outIdx, false)
                        }
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            sawOutputEos = true
                        }
                    } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val newFmt = codec.outputFormat
                        check(!newFmt.containsKey(MediaFormat.KEY_PCM_ENCODING) ||
                            newFmt.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_16BIT
                        ) { "解码器未输出 16 位 PCM" }
                        sampleRate = newFmt.intOrZero(MediaFormat.KEY_SAMPLE_RATE).takeIf { it > 0 } ?: sampleRate
                        channelCount = newFmt.intOrZero(MediaFormat.KEY_CHANNEL_COUNT).takeIf { it > 0 } ?: channelCount
                    }
                    budget.onOutput(sawInputEos, madeProgress || sawOutputEos)
                }
            } finally {
                if (codecStarted) runCatching { codec.stop() }
                runCatching { codec.release() }
            }
            budget.checkActive()
            check(isSupportedPcm16Format(sampleRate, channelCount) && pcmOut.size() > 0) { "无效的 PCM 音频格式" }
            PcmData(pcmOut.toByteArray(), sampleRate, channelCount)
        } finally {
            runCatching { extractorToRelease?.release() }
            tempFile.delete()
        }
    }

    private fun MediaFormat.intOrZero(key: String): Int = if (containsKey(key)) getInteger(key) else 0
}

internal fun scalePcm16(
    bytes: ByteArray, volume: Float, token: DriverCancelToken, preventClipping: Boolean = false
): ByteArray {
    require(bytes.size % 2 == 0)
    fun sampleAt(index: Int) = (bytes[index].toInt() and 255) or (bytes[index + 1].toInt() shl 8)
    var factor = finiteTuning(volume, 0f..2f)
    if (preventClipping && factor > 1f) {
        var minimum = 0
        var maximum = 0
        for (index in bytes.indices step 2) {
            if (index % 8192 == 0) token.throwIfCancelled()
            val sample = sampleAt(index)
            minimum = minOf(minimum, sample)
            maximum = maxOf(maximum, sample)
        }
        if (minimum < 0) factor = minOf(factor, Short.MIN_VALUE.toFloat() / minimum)
        if (maximum > 0) factor = minOf(factor, Short.MAX_VALUE.toFloat() / maximum)
    }
    val output = ByteArray(bytes.size)
    for (index in bytes.indices step 2) {
        if (index % 8192 == 0) token.throwIfCancelled()
        val sample = sampleAt(index)
        val scaled = (sample * factor).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
        output[index] = scaled.toByte()
        output[index + 1] = (scaled shr 8).toByte()
    }
    return output
}
