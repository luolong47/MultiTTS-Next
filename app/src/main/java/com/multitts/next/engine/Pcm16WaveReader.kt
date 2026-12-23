package com.multitts.next.engine

import java.nio.ByteBuffer
import java.nio.ByteOrder

internal fun isSupportedPcm16Format(sampleRate: Int, channels: Int): Boolean =
    sampleRate in 8_000..96_000 && channels in 1..2

internal fun hasWaveHeader(bytes: ByteArray): Boolean =
    bytes.size >= 12 && fourCc(bytes, 0, "RIFF") && fourCc(bytes, 8, "WAVE")

private fun fourCc(bytes: ByteArray, offset: Int, marker: String): Boolean =
    marker.indices.all { bytes[offset + it] == marker[it].code.toByte() }

private fun ByteBuffer.waveEnd() = Integer.toUnsignedLong(getInt(4)) + 8

internal fun hasCompleteWaveContainer(bytes: ByteArray, token: DriverCancelToken): Boolean {
    if (!hasWaveHeader(bytes)) return false
    val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    val end = header.waveEnd()
    if (end !in 12L..bytes.size.toLong()) return false
    var offset = 12
    while (offset + 8L <= end) {
        token.throwIfCancelled()
        val length = Integer.toUnsignedLong(header.getInt(offset + 4))
        val next = offset + 8L + length + (length and 1)
        if (next > end) return false
        offset = next.toInt()
    }
    return offset.toLong() == end
}

internal fun readPcm16Wave(
    bytes: ByteArray,
    maxPcmBytes: Int,
    token: DriverCancelToken?
): PcmPipeline.PcmData? {
    if (!hasWaveHeader(bytes)) return null
    val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    val end = header.waveEnd()
    if (end !in 12L..bytes.size.toLong()) return null

    var channels = 0
    var sampleRate = 0
    var dataOffset = -1
    var dataSize = 0
    var offset = 12
    while (offset + 8L <= end) {
        token?.throwIfCancelled()
        val size = Integer.toUnsignedLong(header.getInt(offset + 4))
        val payload = offset + 8
        val next = payload + size + (size and 1)
        if (next > end) return null
        when {
            fourCc(bytes, offset, "fmt ") -> {
                if (size < 16 || header.getShort(payload).toInt() != 1) return null
                channels = header.getShort(payload + 2).toInt() and 0xffff
                sampleRate = header.getInt(payload + 4)
                val byteRate = Integer.toUnsignedLong(header.getInt(payload + 8))
                val frameSize = header.getShort(payload + 12).toInt() and 0xffff
                val bits = header.getShort(payload + 14).toInt()
                require(isSupportedPcm16Format(sampleRate, channels)) { "PCM 采样率须为 8000..96000 Hz，声道数须为 1..2" }
                if (bits != 16 || frameSize != channels * 2 ||
                    byteRate != sampleRate.toLong() * frameSize
                ) return null
            }
            dataOffset < 0 && fourCc(bytes, offset, "data") -> {
                dataOffset = payload
                dataSize = size.toInt()
            }
        }
        if (channels > 0 && dataOffset >= 0) break
        offset = next.toInt()
    }
    if (channels <= 0 || dataOffset < 0 || dataSize == 0 || dataSize % (channels * 2) != 0) return null
    check(dataSize <= maxPcmBytes) { "PCM 音频超过 $maxPcmBytes 字节上限" }
    return PcmPipeline.PcmData(bytes.copyOfRange(dataOffset, dataOffset + dataSize), sampleRate, channels)
}
