package com.multitts.next.engine

import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class OnlineDeadlineTest {
    @Test
    fun microsoftAuthorizationRetryAndDecodeConsumeOneDeadline() {
        var now = 0L
        val deadline = OnlineDeadline(100, DriverCancelToken(), "微软翻译请求超时") { now }
        val stages = mutableListOf<String>()
        fun consume(label: String, budget: OnlineDeadline, millis: Long) {
            assertSame(deadline, budget)
            stages += label
            now += TimeUnit.MILLISECONDS.toNanos(millis)
        }
        val wave = TtsRuntimeHub.encodePcm16ToWav(byteArrayOf(1, 2), 24_000, 1)
        assertThrows(SocketTimeoutException::class.java) {
            synthesizeMicrosoftSentence(
                deadline,
                authorize = { rejected: String?, budget ->
                    consume("auth-${rejected ?: "initial"}", budget, 20)
                    if (rejected == null) "first" else "refreshed"
                },
                speech = { auth, budget ->
                    consume(auth, budget, 20)
                    if (auth == "first") OnlineResponse(403, null, byteArrayOf())
                    else OnlineResponse(200, null, wave)
                },
                decode = { _, budget ->
                    assertEquals(20, budget.remainingMillis())
                    consume("decode", budget, 20)
                }
            )
        }
        assertEquals(listOf("auth-initial", "first", "auth-first", "refreshed", "decode"), stages)
    }

    @Test
    fun httpDeadlineBoundsTrickledHeadersAndBodies() {
        val headers = "HTTP/1.1 200 OK\r\nContent-Length: 100\r\nConnection: close\r\n\r\n"
        for (trickleHeaders in listOf(true, false)) {
            withPeer({ socket ->
                readRequestHeaders(socket)
                val output = socket.getOutputStream()
                val slow = if (trickleHeaders) headers else "a".repeat(100)
                if (!trickleHeaders) output.write(headers.toByteArray())
                for (char in slow) {
                    output.write(char.code)
                    output.flush()
                    Thread.sleep(40)
                }
            }) { port ->
                val start = System.nanoTime()
                assertThrows(java.io.InterruptedIOException::class.java) {
                    onlineRequest("http://127.0.0.1:$port/tts", DriverCancelToken(), timeoutMs = 400)
                }
                assertTrue(elapsedMillis(start) < 1_500)
            }
        }
    }

    @Test
    fun httpDeadlineBoundsBlockedRequestWrites() {
        val payload = "x".repeat(16 * 1024 * 1024)
        val connected = CountDownLatch(1)
        withPeer({ socket ->
            socket.receiveBufferSize = 1024
            connected.countDown()
            Thread.sleep(5_000)
        }) { port ->
            val start = System.nanoTime()
            assertThrows(java.io.InterruptedIOException::class.java) {
                onlineRequest("http://127.0.0.1:$port/tts", DriverCancelToken(), "POST", body = payload, timeoutMs = 600)
            }
            assertTrue(connected.await(1, TimeUnit.SECONDS))
            assertTrue(elapsedMillis(start) < 1_600)
        }
    }

    @Test
    fun httpCancellationClosesAnActiveConnectionAndWakesCaller() {
        val ready = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val token = DriverCancelToken()
        withPeer({ socket ->
            readRequestHeaders(socket)
            socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\na".toByteArray())
            ready.countDown()
            if (socket.getInputStream().read() == -1) closed.countDown()
        }) { port ->
            val call = FutureTask {
                assertThrows(CancellationException::class.java) {
                    onlineRequest("http://127.0.0.1:$port/tts", token)
                }
            }
            Thread(call).apply { isDaemon = true; start() }
            assertTrue(ready.await(3, TimeUnit.SECONDS))
            token.cancel()
            call.get(1, TimeUnit.SECONDS)
            assertTrue(closed.await(1, TimeUnit.SECONDS))
        }
    }

    @Test
    fun edgeSocketReadUsesOneBudgetAcrossReadsAndAttempts() {
        var now = 0L
        val deadline = OnlineDeadline(500, DriverCancelToken(), "Edge 合成超时") { now }
        assertEquals(500, deadline.remainingMillis())
        now += TimeUnit.MILLISECONDS.toNanos(400)
        assertEquals(100, deadline.remainingMillis())
        now += TimeUnit.MILLISECONDS.toNanos(100)
        assertThrows(SocketTimeoutException::class.java) { deadline.remainingMillis() }

        val token = DriverCancelToken()
        val waiting = CountDownLatch(1)
        val closed = CountDownLatch(1)
        withPeer({ socket ->
            socket.getOutputStream().write(42)
            if (socket.getInputStream().read() == -1) closed.countDown()
        }) { port ->
            val call = FutureTask {
                Socket("127.0.0.1", port).use { socket ->
                    val socketDeadline = OnlineDeadline(5_000, token, "Edge 合成超时")
                    assertThrows(CancellationException::class.java) {
                        socketDeadline.closeOnStop(socket::close) {
                            val input = socketDeadline.inputOf(socket)
                            assertEquals(42, input.read())
                            waiting.countDown()
                            input.read()
                        }
                    }
                }
            }
            Thread(call).apply { isDaemon = true; start() }
            assertTrue(waiting.await(2, TimeUnit.SECONDS))
            token.cancel()
            assertTrue(closed.await(1, TimeUnit.SECONDS))
            call.get(1, TimeUnit.SECONDS)
        }
    }

    @Test
    fun edgeDeadlineClosesTheSocketEvenDuringABlockedWrite() {
        val payload = ByteArray(8 * 1024 * 1024)
        withPeer({ socket ->
            socket.receiveBufferSize = 1024
            Thread.sleep(4_000)
        }) { port ->
            Socket("127.0.0.1", port).use { socket ->
                socket.sendBufferSize = 1024
                val start = System.nanoTime()
                val deadline = OnlineDeadline(400, DriverCancelToken(), "Edge 合成超时")
                assertThrows(SocketTimeoutException::class.java) {
                    deadline.closeOnStop(socket::close) {
                        socket.getOutputStream().write(payload)
                    }
                }
                assertTrue(socket.isClosed)
                assertTrue(elapsedMillis(start) < 1_500)
            }
        }
    }

    private fun readRequestHeaders(socket: Socket) {
        val input = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
        while (!input.readLine().isNullOrEmpty()) Unit
    }

    private fun elapsedMillis(start: Long) = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)

    private fun withPeer(serve: (Socket) -> Unit, test: (Int) -> Unit) {
        ServerSocket(0).use { server ->
            val peer = Thread {
                try {
                    server.accept().use { socket ->
                        socket.soTimeout = 3_000
                        serve(socket)
                    }
                } catch (_: java.io.IOException) {
                    // Deadline tests close the client while the peer is still serving.
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }.apply { isDaemon = true; start() }
            try {
                test(server.localPort)
            } finally {
                peer.interrupt()
            }
        }
    }
}
