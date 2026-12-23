package com.multitts.next.service

import android.app.Application
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.Socket

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class LegadoConfigTest {
    @Test
    fun endpointExportsTheDefaultSessionAndKeepsTheImportIdentityAndInterval() = runBlocking {
        val server = ForwardHttpServerImpl()
        try {
            server.start(port = 0)
            val port = withTimeout(3000) { server.stateFlow.first { it.running }.port }
            val response = Socket("127.0.0.1", port).use { socket ->
                socket.soTimeout = 3000
                socket.getOutputStream().write("GET /legado HTTP/1.1\r\nHost: localhost\r\n\r\n".toByteArray(Charsets.UTF_8))
                socket.getInputStream().bufferedReader(Charsets.UTF_8).readText()
            }

            assertTrue(response.startsWith("HTTP/1.1 200 "))
            val config = JSONObject(response.substringAfter("\r\n\r\n"))
            assertEquals("250", config.get("concurrentRate"))
            assertEquals("MultiTTS Forwarder".hashCode(), config.getInt("id"))
            assertEquals("MultiTTS Forwarder", config.getString("name"))
            assertEquals("audio/x-wav", config.getString("contentType"))
            assertEquals("", config.getString("header"))
            assertTrue(config.getLong("lastUpdateTime") > 0)
            assertEquals(
                "http://127.0.0.1:$port/v2/forward?legadoSpeed={{speakSpeed}}&text={{java.encodeURI(speakText)}}",
                config.getString("url")
            )
        } finally {
            server.stop()
        }
    }
}
