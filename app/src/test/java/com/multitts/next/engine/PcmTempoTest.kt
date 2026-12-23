package com.multitts.next.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class PcmTempoTest {
    @Test
    fun xunfeiReferenceUsesLocalTempoAtEveryAudibleRate() {
        val sampleRate = 24000
        val inputFrames = sampleRate * 4
        val input = ByteBuffer.allocate(inputFrames * 2).order(ByteOrder.LITTLE_ENDIAN)
        repeat(inputFrames) { frame ->
            input.putShort((sin(2 * PI * 220 * frame / sampleRate) * 20000).toInt().toShort())
        }
        val pcm = PcmPipeline.PcmData(input.array(), sampleRate, 1)

        assertEquals(0, XfPeiyinClient.REFERENCE_SPEED)
        for (speed in listOf(0.4f, 0.5f, 1f, 1.01f, 1.5f, 2f, 2.5f, 3f, 5f)) {
            val output = PcmTempo.change(pcm, speed, DriverCancelToken())
            val frames = output.bytes.size / 2
            assertEquals(sampleRate, output.sampleRate)
            assertEquals(1, output.channelCount)
            assertTrue("$speed: $frames frames", abs(frames - inputFrames / speed) < sampleRate / 20)
        }
    }

    @Test
    fun synthesisSummaryUsesOneLineAndPreservesUnicodeCodePoints() {
        assertEquals("文本「第一句 第二句」", RuntimeLog.textPreview("\n第一句\t 第二句\u3000"))
        val text = "测".repeat(49) + "\uD840\uDC00末尾"
        assertEquals("文本「${"测".repeat(49)}\uD840\uDC00…」", RuntimeLog.textPreview(text))
    }
}
