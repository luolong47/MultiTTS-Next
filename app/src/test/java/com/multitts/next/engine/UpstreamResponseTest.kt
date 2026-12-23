package com.multitts.next.engine

import com.multitts.next.model.EngineKey
import android.app.Application
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import javax.crypto.BadPaddingException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class UpstreamResponseTest {
    @Test fun xunfeiRejectsInvalidSignatureResponsesWithoutEchoingServerContent() {
        val outer = """{"body":"encoded"}"""
        assertEquals("123" to "signature", XfPeiyinClient.parseSignature(outer) {
            assertEquals("encoded", it)
            """{"time_stamp":123,"sign_text":"signature"}"""
        })
        val scenarios = listOf(
            """{"error":"private-response"}""" to "",
            """{"body":null}""" to "",
            "private-response" to "",
            outer to "private-response",
            outer to """{"time_stamp":123,"sign_text":null}""",
            outer to """{"sign_text":"signature"}"""
        )
        for ((response, decrypted) in scenarios) {
            val error = assertThrows(IOException::class.java) { XfPeiyinClient.parseSignature(response) { decrypted } }
            assertFalse(error.message.orEmpty().contains("private-response"))
        }
        assertThrows(IOException::class.java) {
            XfPeiyinClient.parseSignature(outer) { throw BadPaddingException("private-response") }
        }
        assertThrows(IOException::class.java) {
            XfPeiyinClient.parseSignature(outer) { throw IllegalArgumentException("private-response") }
        }
    }

    @Test fun edgeRejectsInvalidUpstreamFramesAndAccumulatesCooldown() {
        val invalidFrames = listOf(
            byteArrayOf(0xc1.toByte(), 0), // RSV bit
            byteArrayOf(0x81.toByte(), 0x80.toByte()), // server frame is masked
            byteArrayOf(0x89.toByte(), 126, 0, 126), // oversized control frame
            byteArrayOf(0x09, 0), // fragmented control frame
            byteArrayOf(0x83.toByte(), 0), // unknown opcode
            byteArrayOf(0x80.toByte(), 0), // unexpected continuation
            byteArrayOf(0x82.toByte(), 1, 0), // incomplete binary header
            byteArrayOf(0x82.toByte(), 2, 0, 3), // header length exceeds payload
            byteArrayOf(0x82.toByte(), 3, 0, 0), // truncated payload
            byteArrayOf(0x82.toByte(), 127, 0, 0, 0, 0, 0, -96, 0, 1) // above 10 MiB
        )
        for (frame in invalidFrames) {
            val tracker = EngineHealthTracker { 1 }
            val key = EngineKey("pack", "edge")
            repeat(3) {
                assertThrows(IOException::class.java) {
                    tracker.run(key, "Edge") {
                        EdgeV2Driver.receive(
                            DataInputStream(frame.inputStream()), DataOutputStream(ByteArrayOutputStream()),
                            OnlineDeadline(1_000, DriverCancelToken(), "timeout")
                        )
                    }
                }
            }
            assertEquals(15L, tracker.secondsLeft(key))
        }
    }
}
