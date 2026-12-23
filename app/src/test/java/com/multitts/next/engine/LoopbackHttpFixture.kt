package com.multitts.next.engine

import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import org.json.JSONObject

internal data class LoopbackRequest(
    val path: String, val query: String?, val method: String, val authorization: String?, val googleKey: String?,
    val model: String?, val type: String?, val body: String
) {
    val json get() = JSONObject(body)
}

internal class LoopbackExchange(val call: LoopbackRequest, val port: Int, private val output: (Int, ByteArray, Map<String, String>) -> Unit) {
    fun respond(status: Int, bytes: ByteArray, headers: Map<String, String> = emptyMap()) = output(status, bytes, headers)
}

internal fun withLoopbackHttpServer(handler: (LoopbackExchange) -> Unit, test: (ServerSocket, String, List<LoopbackRequest>) -> Unit) {
    val calls = CopyOnWriteArrayList<LoopbackRequest>()
    ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).use { server ->
        val worker = thread(isDaemon = true) {
            while (!server.isClosed) {
                try {
                    server.accept().use { socket ->
                        socket.soTimeout = 2000
                        val input = socket.getInputStream().buffered()
                        val request = input.line().split(' ')
                        val uri = URI(request[1])
                        val headers = generateSequence { input.line().ifEmpty { null } }
                            .associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
                        val length = headers["content-length"]?.toIntOrNull() ?: 0
                        val call = LoopbackRequest(uri.path, uri.rawQuery, request[0], headers["authorization"],
                            headers["x-goog-api-key"], headers["model"], headers["content-type"],
                            input.readNBytes(length).decodeToString())
                        calls += call
                        handler(LoopbackExchange(call, server.localPort) { status, bytes, responseHeaders ->
                            val extra = responseHeaders.entries.joinToString("") { (name, value) -> "$name: $value\r\n" }
                            val head = "HTTP/1.1 $status Fixture\r\nContent-Length: ${bytes.size}\r\n${extra}Connection: close\r\n\r\n"
                            socket.getOutputStream().apply {
                                write(head.toByteArray(Charsets.UTF_8))
                                write(bytes)
                                flush()
                            }
                        })
                    }
                } catch (_: IOException) {
                    // Cancellation can close a fixture connection before the response is written.
                }
            }
        }
        try {
            test(server, "http://127.0.0.1:${server.localPort}", calls)
        } finally {
            server.close()
            worker.join(2000)
        }
    }
}

private fun InputStream.line(): String = buildString {
    while (true) {
        val value = read()
        if (value == -1 || value == '\n'.code) break
        if (value != '\r'.code) append(value.toChar())
    }
}
