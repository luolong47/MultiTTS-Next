package com.multitts.next.service

import com.multitts.next.engine.RuntimeLog
import com.multitts.next.engine.TtsRuntimeHub
import com.multitts.next.engine.formatRuntimeLogExport
import com.multitts.next.model.EngineInfo
import com.multitts.next.model.EngineKind
import com.multitts.next.model.Speaker
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.InetSocketAddress
import java.net.URLEncoder
import java.util.Date
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit.MILLISECONDS
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [35], application = android.app.Application::class, manifest = org.robolectric.annotation.Config.NONE)
class ForwardHttpServerTest {
    private val loopback = InetAddress.getByName("127.0.0.1")

    @Test
    fun legadoRawStepsAndExistingForwardClientsUseTheirOwnScales() {
        assertEquals(1f, forwardSpeedFactor(null, "10", false))
        assertEquals(1.5f, forwardSpeedFactor("1", "15", false))
        assertEquals(5f, forwardSpeedFactor(null, "50", false))
        assertEquals(2.5f, forwardSpeedFactor("2.5", null, false))
        assertEquals(1f, forwardSpeedFactor("50", "15", true))
        assertEquals(1.25f, forwardSpeedFactor("1.25", "NaN", false))
        assertNull(forwardSpeedFactor(null, "0", false))
    }

    @Test
    fun legadoConfigUsesBoundPortWithoutSharingDialogueAcrossBooks() {
        val server = ForwardHttpServerImpl()
        try {
            server.start(port = 0)
            val port = await(server) { it.running }.port
            client(port, "/legado").use { socket ->
                val response = socket.response()
                assertTrue(response.startsWith("HTTP/1.1 200 "))
                val config = org.json.JSONObject(response.substringAfter("\r\n\r\n"))
                assertEquals("250", config.getString("concurrentRate"))
                assertEquals("http://127.0.0.1:$port/v2/forward?legadoSpeed={{speakSpeed}}&text={{java.encodeURI(speakText)}}",
                    config.getString("url"))
                assertTrue(port > 0)
                assertTrue(RuntimeLog.state.value.any {
                    it.tag == "ForwardSvc" && it.message == "HTTP 转发已监听 127.0.0.1:$port"
                })
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun bindFailureIsClearedSynchronouslyAndCannotStopTheNextGeneration() {
        val server = ForwardHttpServerImpl()
        try {
            var failedGeneration = 0L
            val port = ServerSocket(0, 1, loopback).use { occupied ->
                failedGeneration = server.start(port = occupied.localPort)
                val failure = await(server) { it.lastError != null }
                assertEquals(failedGeneration, failure.generation)
                assertTrue(failure.lastError.orEmpty().startsWith("HTTP 转发启动或监听失败："))
                assertTrue(failure.lastError.orEmpty().substringAfter('：').isNotBlank())
                occupied.localPort
            }
            val generation = server.beginStart(port)
            assertTrue(generation > failedGeneration)
            assertNull(server.stateFlow.value.lastError)
            assertFalse(server.reportStartupFailure(failedGeneration, "stale failure", IllegalStateException()))
            server.start(port = port, token = generation)
            assertEquals(generation, await(server) { it.running }.generation)
            client(port, "/unknown").use { assertTrue(it.response().startsWith("HTTP/1.1 404 ")) }
        } finally {
            server.stop()
        }
    }

    @Test
    fun exportedLogsOmitTheRawTextAndTestKeyFromForwardingRequests() {
        val snapshot = TtsRuntimeHub.RuntimeSnapshot(emptyList(), emptyList(), emptyList())
        TtsRuntimeHub.bindSnapshots(current = { snapshot }, load = { snapshot })
        val key = "private-forward-fixture-key"
        val text = "听书原文 $key"
        val server = ForwardHttpServerImpl()
        RuntimeLog.clear()
        try {
            server.start(port = 0)
            val port = await(server) { it.running }.port
            val encoded = URLEncoder.encode(text, Charsets.UTF_8.name())
            client(port, "/v2/forward?text=$encoded").use {
                assertTrue(it.response().startsWith("HTTP/1.1 409 "))
            }
            val entries = RuntimeLog.state.value
            assertTrue(entries.any { it.message.startsWith("本地优先=") && it.message.endsWith("字数=${text.length}") })
            assertTrue(entries.any { it.message.startsWith("HTTP 转发合成失败") && it.message.endsWith("字数=${text.length}") })
            val export = formatRuntimeLogExport(entries, Date(0), "test", "15", "JVM").text
            assertFalse(export.contains("听书原文"))
            assertFalse(export.contains(key))
        } finally {
            server.stop()
            RuntimeLog.clear()
        }
    }

    @Test
    fun headerDeadlineAppliesAcrossMultipleReads() {
        val server = ForwardHttpServerImpl(headerTimeoutMillis = 650)
        try {
            server.start(port = 0)
            val port = await(server) { it.running }.port
            client(port).use { socket ->
                socket.getOutputStream().write("GET /unknown HTTP/1.1\r\nX-Test: ".toByteArray())
                repeat(4) {
                    Thread.sleep(100)
                    socket.getOutputStream().write('a'.code)
                }
                socket.soTimeout = 450
                socket.assertClosed()
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun stopCancelsActiveSynthesisAndClosesTheHeaderReader() {
        val started = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val releaseCancellation = CountDownLatch(1)
        val server = ForwardHttpServerImpl(headerTimeoutMillis = 10_000, synthesisOverride = { token ->
            token.onCancel {
                cancelled.countDown()
                check(releaseCancellation.await(5, SECONDS))
            }.use {
                started.countDown()
                check(cancelled.await(5, SECONDS))
            }
            token.throwIfCancelled()
            byteArrayOf()
        })
        try {
            server.start(port = 0)
            val port = await(server) { it.running }.port
            client(port).use { headerReader ->
                headerReader.getOutputStream().write("GET /unknown HTTP/1.1\r\n".toByteArray())
                client(port, "/v2/forward?text=test").use { active ->
                    assertTrue(started.await(3, SECONDS))
                    val stop = FutureTask { server.stop() }
                    Thread(stop, "test-stop-caller").start()
                    assertTrue(cancelled.await(1, SECONDS))
                    assertTrue(stop.get(1, SECONDS))
                    assertFalse(server.stateFlow.value.running)
                    active.assertClosed()
                    headerReader.assertClosed()
                }
            }
        } finally {
            releaseCancellation.countDown()
            server.stop()
        }
    }

    @Test
    fun halfClosedClientReceivesTheCompleteWave() {
        val wave = TtsRuntimeHub.encodePcm16ToWav(ByteArray(480), 24_000, 1)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val server = ForwardHttpServerImpl(synthesisOverride = { token ->
            token.onCancel { cancelled.countDown() }.use {
                started.countDown()
                check(release.await(3, SECONDS))
                token.throwIfCancelled()
            }
            wave
        })
        try {
            server.start(port = 0)
            val port = await(server) { it.running }.port
            client(port, "/v2/forward?text=test").use { socket ->
                socket.shutdownOutput()
                assertTrue(started.await(1, SECONDS))
                assertFalse(cancelled.await(200, MILLISECONDS))
                release.countDown()
                val response = socket.getInputStream().readBytes()
                val header = response.toString(Charsets.ISO_8859_1).substringBefore("\r\n\r\n")
                assertTrue(header.startsWith("HTTP/1.1 200 "))
                assertTrue(header.contains("Content-Length: ${wave.size}"))
                assertArrayEquals(wave, response.copyOfRange(header.length + 4, response.size))
            }
        } finally {
            release.countDown()
            server.stop()
        }
    }

    @Test
    fun resetClientCancelsActiveSynthesis() {
        val started = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val server = ForwardHttpServerImpl(synthesisOverride = { token ->
            token.onCancel { cancelled.countDown() }.use {
                started.countDown()
                check(cancelled.await(3, SECONDS))
                token.throwIfCancelled()
                byteArrayOf()
            }
        })
        try {
            server.start(port = 0)
            val port = await(server) { it.running }.port
            client(port, "/v2/forward?text=test").use { socket ->
                assertTrue(started.await(1, SECONDS))
                socket.setSoLinger(true, 0)
            }
            assertTrue(cancelled.await(1, SECONDS))
        } finally {
            server.stop()
        }
    }

    @Test
    fun waitingRequestsReceive503WithoutStartingSynthesis() {
        val started = CountDownLatch(3)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val server = ForwardHttpServerImpl(queueTimeoutMillis = 600, synthesisOverride = {
            calls.incrementAndGet()
            started.countDown()
            check(release.await(5, SECONDS))
            byteArrayOf(1, 2)
        })
        val connections = mutableListOf<Socket>()
        try {
            server.start(port = 0)
            val port = await(server) { it.running }.port
            repeat(3) { connections += client(port, "/v2/forward?text=active") }
            assertTrue(started.await(3, SECONDS))
            val queued = List(4) { client(port, "/v2/forward?text=queued").also(connections::add) }
            for (socket in queued) {
                val response = socket.response()
                assertTrue(response.startsWith("HTTP/1.1 503 "))
                assertTrue(response.contains("等待合成超时"))
            }
            assertEquals(3, calls.get())
            release.countDown()
            for (socket in connections.take(3)) assertTrue(socket.response().startsWith("HTTP/1.1 200 "))
        } finally {
            release.countDown()
            connections.forEach(Socket::close)
            server.stop()
        }
    }

    @Test
    fun requestsSharingDialogueMemoryWaitWithoutBlockingOtherSessions() {
        val firstStarted = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val calls = AtomicInteger()
        val server = ForwardHttpServerImpl(synthesisOverride = {
            val call = calls.incrementAndGet()
            if (call == 1) {
                firstStarted.countDown()
                check(releaseFirst.await(5, SECONDS))
            }
            byteArrayOf(call.toByte())
        })
        try {
            server.start(port = 0)
            val port = await(server) { it.running }.port
            client(port, "/v2/forward?text=first&session=book").use { first ->
                assertTrue(firstStarted.await(3, SECONDS))
                client(port, "/v2/forward?text=second&session=book").use { second ->
                    client(port, "/v2/forward?text=other&session=other").use { other ->
                        assertTrue(other.response().startsWith("HTTP/1.1 200 "))
                    }
                    assertEquals(2, calls.get())
                    releaseFirst.countDown()
                    assertTrue(first.response().startsWith("HTTP/1.1 200 "))
                    assertEquals(3.toChar(), second.response().last())
                }
            }
        } finally {
            releaseFirst.countDown()
            server.stop()
        }
    }

    @Test
    fun writeDeadlineReleasesSynthesisWorkersWhenClientsStopReading() {
        val largeBody = ByteArray(8 * 1024 * 1024)
        val calls = AtomicInteger()
        val server = ForwardHttpServerImpl(writeTimeoutMillis = 1_500, synthesisOverride = {
            if (calls.incrementAndGet() <= 3) largeBody else byteArrayOf(1, 2)
        })
        val slowClients = mutableListOf<Socket>()
        try {
            server.start(port = 0)
            val port = await(server) { it.running }.port
            repeat(3) {
                val socket = Socket()
                slowClients += socket
                socket.receiveBufferSize = 1_024
                socket.soTimeout = 3_000
                socket.connect(InetSocketAddress(loopback, port))
                socket.getOutputStream().write("GET /v2/forward?text=slow HTTP/1.1\r\nHost: localhost\r\n\r\n".toByteArray(Charsets.UTF_8))
            }
            for (socket in slowClients) {
                assertEquals('H'.code, socket.getInputStream().read())
            }
            assertEquals(3, calls.get())
            assertEquals(0, server.stateFlow.value.handledCount)
            client(port, "/v2/forward?text=next").use {
                assertTrue(it.response().startsWith("HTTP/1.1 200 "))
            }
            assertEquals(4, calls.get())
            assertEquals(1, server.stateFlow.value.handledCount)
        } finally {
            slowClients.forEach(Socket::close)
            server.stop()
        }
    }

    @Test
    fun writeDeadlineReleasesAcceptorWorkerWhenVoicesClientStopsReading() {
        val speaker = Speaker("voice", "voice", "Voice", group = "xfpeiyin", groupName = "讯飞",
            desc = "x".repeat(8 * 1024 * 1024))
        val engine = EngineInfo("xfpeiyin", "讯飞", EngineKind.ONLINE_PROTOCOL, 1)
        val snapshot = TtsRuntimeHub.RuntimeSnapshot(listOf(speaker), listOf(engine), emptyList())
        TtsRuntimeHub.bindSnapshots(current = { snapshot }, load = { snapshot })
        val server = ForwardHttpServerImpl(headerTimeoutMillis = 10_000, writeTimeoutMillis = 1_000)
        val headerReaders = mutableListOf<Socket>()
        try {
            server.start(port = 0)
            val port = await(server) { it.running }.port
            Socket().use { slowClient ->
                slowClient.receiveBufferSize = 1_024
                slowClient.soTimeout = 3_000
                slowClient.connect(InetSocketAddress(loopback, port))
                slowClient.getOutputStream().write("GET /voices HTTP/1.1\r\nHost: localhost\r\n\r\n".toByteArray(Charsets.UTF_8))
                assertEquals('H'.code, slowClient.getInputStream().read())

                // Occupy the other three request workers until the /voices write releases its worker.
                repeat(3) {
                    val reader = client(port).also(headerReaders::add)
                    reader.getOutputStream().write("GET /legado HTTP/1.1\r\n".toByteArray(Charsets.UTF_8))
                }
                client(port, "/legado").use {
                    assertTrue(it.response().startsWith("HTTP/1.1 200 "))
                }
            }
        } finally {
            headerReaders.forEach(Socket::close)
            server.stop()
        }
    }

    private fun await(server: ForwardHttpServerImpl, predicate: (ForwardServerState) -> Boolean) =
        runBlocking { withTimeout(3_000) { server.stateFlow.first(predicate) } }

    private fun client(port: Int, path: String? = null): Socket = Socket(loopback, port).apply {
        soTimeout = 3_000
        if (path != null) getOutputStream().write("GET $path HTTP/1.1\r\nHost: localhost\r\n\r\n".toByteArray())
    }

    private fun Socket.response() = getInputStream().readBytes().toString(Charsets.UTF_8)

    private fun Socket.assertClosed() {
        try {
            assertEquals(-1, getInputStream().read())
        } catch (_: SocketException) {
            // A pending write may turn the server's close into a reset.
        }
    }
}
