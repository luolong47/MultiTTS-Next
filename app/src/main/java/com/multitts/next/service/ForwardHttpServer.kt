package com.multitts.next.service

import android.content.Context
import android.util.Log
import com.multitts.next.data.storage.VoiceStore
import com.multitts.next.engine.DriverCancelToken
import com.multitts.next.engine.RuntimeLog
import com.multitts.next.engine.TtsRuntimeHub
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CancellationException
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.coroutines.EmptyCoroutineContext

internal fun forwardSpeedFactor(speed: String?, legadoSpeed: String?, useOriginalPercentScale: Boolean): Float? {
    if (!useOriginalPercentScale) {
        legadoSpeed?.toFloatOrNull()?.takeIf { it.isFinite() && it > 0f }?.let { return it / 10f }
    }
    return parseForwardScale(speed, useOriginalPercentScale)
}

private fun parseForwardScale(raw: String?, useOriginalPercentScale: Boolean): Float? {
    val num = raw?.toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
    return if (useOriginalPercentScale) num.coerceIn(0f, 100f) / 50f else num
}

data class ForwardServerState(
    val running: Boolean = false,
    val port: Int = 8774,
    val handledCount: Int = 0,
    val lastError: String? = null,
    val generation: Long = 0,
    val starting: Boolean = false
)

/**
 * 轻量 HTTP 转发服务（默认绑定 127.0.0.1:8774，兼容原版 GET /forward, /voices, /legado）
 */
internal val ForwardHttpServer = ForwardHttpServerImpl()

internal class ForwardHttpServerImpl(
    private val queueTimeoutMillis: Long = 30_000,
    private val headerTimeoutMillis: Long = 3_000,
    private val writeTimeoutMillis: Long = 30_000,
    private val synthesisOverride: ((DriverCancelToken) -> ByteArray)? = null
) {

    private companion object {
        const val MAX_SYNTHESIS = 3
        const val MAX_WAITING = 10
        val QUEUE_TIMEOUT_BODY = """{"success":false,"error":{"message":"等待合成超时，请稍后重试"}}"""
            .toByteArray(StandardCharsets.UTF_8)
    }

    private val lifecycleLock = Any()
    private var current: Run? = null
    private val _stateFlow = MutableStateFlow(ForwardServerState())
    val stateFlow: StateFlow<ForwardServerState> = _stateFlow.asStateFlow()

    fun beginStart(port: Int): Long = synchronized(lifecycleLock) {
        current?.let { return@synchronized it.generation }
        val generation = _stateFlow.value.generation + 1
        current = Run(generation)
        _stateFlow.update { it.copy(port = port, lastError = null, generation = generation, starting = true) }
        generation
    }

    fun start(context: Context? = null, port: Int = 8774, token: Long = beginStart(port)): Long {
        synchronized(lifecycleLock) {
            val run = current?.takeIf { it.generation == token && !it.submitted } ?: return token
            run.submitted = true
            run.start(context, port)
        }
        return token
    }

    fun reportStartupFailure(generation: Long, scenario: String, error: Exception): Boolean {
        val message = "$scenario：${error.message ?: error.javaClass.simpleName}"
        if (!stop(generation, message)) return false
        RuntimeLog.failure("ForwardSvc", scenario, error)
        return true
    }

    fun stop(generation: Long? = null, error: String? = null): Boolean {
        synchronized(lifecycleLock) {
            val run = current?.takeIf { generation == null || it.generation == generation } ?: return false
            current = null
            run.stop()
            _stateFlow.update { it.copy(running = false, starting = false, lastError = error ?: it.lastError) }
        }
        if (error == null) RuntimeLog.append("INFO", "ForwardSvc", "HTTP 转发服务已停止")
        return true
    }

    fun releaseWakeLock() = synchronized(lifecycleLock) { current?.wakeLock?.release() }

    private fun dispatchCleanup(action: () -> Unit) {
        Dispatchers.IO.dispatch(EmptyCoroutineContext, Runnable(action))
    }

    private data class ForwardSynthesis(val wav: ByteArray, val commitMemory: () -> Unit = {})

    private inner class Run(val generation: Long) {
        var submitted = false
        private var appContext: Context? = null
        var wakeLock: SynthesisWakeLock? = null
            private set
        private var listener: ServerSocket? = null
        private val roleSessions = com.multitts.next.engine.RoleRouter.Sessions<String>()
        private val activeRequests = mutableSetOf<ForwardRequest>()
        private val activeClients = mutableSetOf<Socket>()
        private var disconnectPoll: ScheduledFuture<*>? = null

        // One worker listens while up to four read headers under their independent deadlines.
        private val acceptor = pool(5, 16, "forward-acceptor")
        private val synthesis = pool(MAX_SYNTHESIS, MAX_SYNTHESIS, "forward-synthesis")
        private val waiting = mutableListOf<ForwardRequest>()
        private val running = mutableSetOf<ForwardRequest>()
        private val runningSessions = mutableSetOf<String>()
        private val scheduler = ScheduledThreadPoolExecutor(1) { Thread(it, "forward-scheduler").apply { isDaemon = true } }
            .apply { removeOnCancelPolicy = true }
        private val writeDeadlines = ScheduledThreadPoolExecutor(1) { Thread(it, "forward-write-deadline").apply { isDaemon = true } }
            .apply { removeOnCancelPolicy = true }

        private fun pool(threads: Int, capacity: Int, name: String) =
            ThreadPoolExecutor(threads, threads, 10, TimeUnit.SECONDS, ArrayBlockingQueue(capacity)) {
                Thread(it, name).apply { isDaemon = true }
            }

        fun start(context: Context?, port: Int) {
            appContext = context?.applicationContext
            if (context != null) {
                TtsRuntimeHub.init(context)
                wakeLock = SynthesisWakeLock("ForwardSvc", lifecycleLock)
            }
            acceptor.execute { listen(port) }
        }

        private fun listen(port: Int) {
            try {
                ServerSocket().use { bound ->
                    synchronized(lifecycleLock) {
                        if (current !== this) return
                        listener = bound
                    }
                    bound.reuseAddress = true
                    bound.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 32)
                    val boundPort = bound.localPort
                    synchronized(lifecycleLock) {
                        if (current !== this) return
                        _stateFlow.update { it.copy(running = true, port = boundPort, starting = false) }
                    }
                    RuntimeLog.append("INFO", "ForwardSvc", "HTTP 转发已监听 127.0.0.1:$boundPort")
                    while (!bound.isClosed) {
                        val client = bound.accept()
                        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(headerTimeoutMillis)
                        val adopted = synchronized(lifecycleLock) { current === this && activeClients.add(client) }
                        if (!adopted) {
                            closeClient(client)
                            break
                        }
                        try {
                            acceptor.execute { handleClient(client, boundPort, deadline) }
                        } catch (_: RejectedExecutionException) {
                            closeClient(client)
                        }
                    }
                }
            } catch (error: Exception) {
                reportStartupFailure(generation, "HTTP 转发启动或监听失败", error)
            } finally {
                this@ForwardHttpServerImpl.stop(generation)
            }
        }

        fun stop() {
            // Closing the listener releases the port before another run can bind.
            runCatching { listener?.close() }
            wakeLock?.release()
            val clients = activeClients.toList()
            val pending = activeRequests.toList()
            activeClients.clear()
            activeRequests.clear()
            waiting.clear()
            running.clear()
            runningSessions.clear()
            scheduler.shutdownNow()
            writeDeadlines.shutdownNow()
            acceptor.shutdownNow()
            synthesis.shutdown()
            dispatchCleanup {
                val callbacks = mutableListOf<() -> Unit>()
                pending.forEach { it.cancel(callbacks::add) }
                clients.forEach { runCatching { it.close() } }
                callbacks.forEach(::dispatchCleanup)
            }
        }

        private fun closeClient(socket: Socket) {
            runCatching { socket.close() }
            synchronized(lifecycleLock) { activeClients.remove(socket) }
        }

        private fun handleClient(socket: Socket, port: Int, deadline: Long) {
            var handedOff = false
            try {
                val input = BufferedInputStream(socket.getInputStream())
                val requestLine = readLine(socket, input, 16_384, deadline)
                val parts = requestLine.split(" ")
                if (parts.size != 3 || parts[0] != "GET") {
                    writeErrorJson(socket, 400, "Expected an HTTP GET request")
                    return
                }
                val fullTarget = parts[1]
                val qIdx = fullTarget.indexOf('?')
                val path = if (qIdx >= 0) fullTarget.substring(0, qIdx) else fullTarget
                val query = if (qIdx >= 0) parseQuery(fullTarget.substring(qIdx + 1)) else emptyMap()

                var remainingHeaders = 16_384
                while (true) {
                    val h = readLine(socket, input, remainingHeaders, deadline)
                    if (h.isEmpty()) break
                    remainingHeaders -= h.length + 1
                    val key = h.substringBefore(':').trim()
                    if (key.equals("Transfer-Encoding", true) ||
                        key.equals("Content-Length", true) && h.substringAfter(':').trim() != "0"
                    ) {
                        writeErrorJson(socket, 400, "GET request bodies are unsupported")
                        return
                    }
                }

                when (path) {
                    "/voices" -> handleVoices(socket)
                    "/legado" -> handleLegado(socket, port)
                    "/forward", "/v2/forward" ->
                        handedOff = submitForward(socket, input, query, path == "/forward")
                    else -> writeResponse(socket, 404, "text/plain; charset=utf-8", "Not Found".toByteArray(Charsets.UTF_8))
                }
            } catch (_: IOException) {
                // Malformed, timed out or disconnected client.
            } catch (_: IllegalArgumentException) {
                runCatching { writeErrorJson(socket, 400, "Invalid request URI") }
            } finally {
                if (!handedOff) closeClient(socket)
            }
        }

        private fun readLine(socket: Socket, input: BufferedInputStream, limit: Int, deadline: Long): String {
            val bytes = ByteArrayOutputStream()
            while (bytes.size() < limit) {
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0) throw SocketTimeoutException("HTTP header deadline exceeded")
                if (input.available() == 0) {
                    socket.soTimeout = ((remaining - 1) / 1_000_000 + 1).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                }
                val byte = input.read()
                if (byte == -1) throw IOException("Incomplete HTTP headers")
                if (byte == '\n'.code) return bytes.toString("UTF-8").removeSuffix("\r")
                bytes.write(byte)
            }
            throw IOException("HTTP header exceeds limit")
        }

        private fun submitForward(
            socket: Socket, input: InputStream, query: Map<String, String>,
            useOriginalPercentScale: Boolean
        ): Boolean {
            socket.soTimeout = 1
            val request = ForwardRequest(socket, input, query, useOriginalPercentScale)
            val accepted = synchronized(lifecycleLock) {
                if (current !== this) return false
                if (waiting.size >= MAX_WAITING && !canStart(request)) return@synchronized false
                activeRequests.add(request)
                if (disconnectPoll == null) {
                    disconnectPoll = scheduler.scheduleWithFixedDelay({
                        val requests = synchronized(lifecycleLock) { activeRequests.toList() }
                        requests.forEach(ForwardRequest::checkDisconnect)
                    }, 25, 25, TimeUnit.MILLISECONDS)
                }
                waiting.add(request)
                request.expiry = scheduler.schedule(request::expire, queueTimeoutMillis, TimeUnit.MILLISECONDS)
                startWaiting()
                appContext?.let { context ->
                    if (VoiceStore.get(context).state.value?.wakeLockEnabled != false) wakeLock?.renew(context)
                }
                if (appContext != null) Log.d("ForwardSvc", "合成请求入队，等待数 ${waiting.size}")
                true
            }
            if (!accepted) {
                writeErrorJson(socket, 503, "合成请求过多，请稍后重试")
            }
            return accepted
        }

        private fun canStart(request: ForwardRequest): Boolean =
            running.size < MAX_SYNTHESIS && request.sessionId !in runningSessions

        // Called under lifecycleLock. Waiting requests do not occupy synthesis threads.
        private fun startWaiting() {
            while (running.size < MAX_SYNTHESIS) {
                val index = waiting.indexOfFirst(::canStart)
                if (index < 0) return
                val request = waiting.removeAt(index)
                running.add(request)
                request.sessionId?.let(runningSessions::add)
                request.expiry?.cancel(false)
                synthesis.execute(request)
            }
        }

        private inner class ForwardRequest(
            private val socket: Socket,
            private val input: InputStream,
            private val query: Map<String, String>,
            private val useOriginalPercentScale: Boolean
        ) : Runnable {
            private val cancel = DriverCancelToken()
            private val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(queueTimeoutMillis)
            val sessionId = query["session"].takeUnless { useOriginalPercentScale || "voice" in query }
                ?.takeIf { it.length in 1..128 && it.all { ch -> ch.isLetterOrDigit() || ch in "-_." } }
            var expiry: ScheduledFuture<*>? = null
            private var peerHalfClosed = false

            fun cancel(dispatch: (() -> Unit) -> Unit) = cancel.cancel(dispatch)

            fun finishLocked() {
                expiry?.cancel(false)
                if (activeRequests.remove(this) && activeRequests.isEmpty()) {
                    disconnectPoll?.cancel(false)
                    disconnectPoll = null
                    wakeLock?.releaseWhenIdle()
                }
            }

            fun expire() {
                synchronized(lifecycleLock) {
                    if (current !== this@Run || !waiting.remove(this)) return
                    finishLocked()
                }
                dispatchCleanup(::rejectTimeout)
            }

            private fun rejectTimeout() {
                try {
                    if (!cancel.isCancelled) {
                        writeResponse(socket, 503, "application/json; charset=utf-8", QUEUE_TIMEOUT_BODY)
                    }
                } catch (_: IOException) {
                } finally {
                    finish()
                }
            }

            fun checkDisconnect() {
                if (peerHalfClosed || socket.isClosed) return
                try {
                    // FIN only closes the peer's write side. Only a socket error cancels synthesis.
                    peerHalfClosed = input.read() == -1
                    return
                } catch (_: SocketTimeoutException) {
                    return
                } catch (_: IOException) {
                    if (socket.isClosed) return
                }
                cancel.cancel(::dispatchCleanup)
                closeClient(socket)
                synchronized(lifecycleLock) {
                    if (waiting.remove(this)) finishLocked()
                }
            }

            private fun finish() {
                closeClient(socket)
                synchronized(lifecycleLock) {
                    finishLocked()
                    if (running.remove(this)) {
                        sessionId?.let(runningSessions::remove)
                        startWaiting()
                    }
                }
            }

            override fun run() {
                try {
                    synchronized(lifecycleLock) {
                        expiry?.cancel(false)
                        if (current !== this@Run || this !in activeRequests || cancel.isCancelled || socket.isClosed) return
                    }
                    if (System.nanoTime() - deadline >= 0) {
                        rejectTimeout()
                        return
                    }
                    handleForward(socket, query, useOriginalPercentScale, cancel, sessionId)
                } catch (_: IOException) {
                    cancel.cancel()
                } finally {
                    finish()
                }
            }
        }

        private fun handleVoices(socket: Socket) {
            val runtime = TtsRuntimeHub.resolveRuntimeSnapshot()
            val visibleSpeakers = TtsRuntimeHub.availableSpeakers(runtime)

            val catalogObj = JSONObject()
            val grouped = visibleSpeakers.groupBy { it.group.ifBlank { it.groupName } }
            var count = 0
            for ((groupKey, list) in grouped) {
                val arr = JSONArray()
                for (sp in list) {
                    arr.put(JSONObject().apply {
                        put("id", sp.id)
                        put("name", sp.name)
                        put("gender", if (sp.gender == 1) "male" else "female")
                        put("locale", sp.locale)
                        put("desc", sp.desc)
                        put("type", if (sp.isOnline) "online" else "offline")
                    })
                    count++
                }
                catalogObj.put(groupKey, arr)
            }

            val dataObj = JSONObject().apply {
                put("count", count)
                put("catalog", catalogObj)
            }
            val respObj = JSONObject().apply {
                put("success", true)
                put("data", dataObj)
            }
            writeResponse(socket, 200, "application/json; charset=utf-8", respObj.toString().toByteArray(StandardCharsets.UTF_8))
        }

        private fun handleLegado(socket: Socket, port: Int) {
            val legadoObj = JSONObject().apply {
                put("concurrentRate", "250")
                put("contentType", "audio/x-wav")
                put("header", "")
                put("id", "MultiTTS Forwarder".hashCode())
                put("lastUpdateTime", System.currentTimeMillis())
                put("name", "MultiTTS Forwarder")
                put("url", "http://127.0.0.1:$port/v2/forward?legadoSpeed={{speakSpeed}}&text={{java.encodeURI(speakText)}}")
            }
            writeResponse(socket, 200, "application/json; charset=utf-8", legadoObj.toString().toByteArray(StandardCharsets.UTF_8))
        }

        private fun handleForward(
            socket: Socket,
            query: Map<String, String>,
            useOriginalPercentScale: Boolean,
            cancel: DriverCancelToken,
            sessionId: String?
        ) {
            val text = query["text"]
            if (text == null) {
                writeErrorJson(socket, 400, "Missing text")
                return
            }
            val speedOverride = forwardSpeedFactor(query["speed"], query["legadoSpeed"], useOriginalPercentScale)
            val volumeOverride = parseForwardScale(query["volume"], useOriginalPercentScale)
            val pitchOverride = parseForwardScale(query["pitch"], useOriginalPercentScale)
            val voiceParam = query["voice"]
            val textLength = "字数=${text.length}"

            val synthesis = try {
                cancel.throwIfCancelled()
                synthesisOverride?.let { ForwardSynthesis(it(cancel)) } ?: synthesizeForward(
                    text, voiceParam, speedOverride, pitchOverride, volumeOverride, cancel,
                    strictExplicitVoice = !useOriginalPercentScale,
                    sessionId = sessionId
                )
            } catch (_: CancellationException) {
                return
            } catch (e: TtsRuntimeHub.NetworkUnavailableException) {
                writeErrorJson(socket, 503, e.message.orEmpty())
                return
            } catch (e: TtsRuntimeHub.NoVoiceException) {
                RuntimeLog.failure("ForwardSvc", "HTTP 转发合成失败", e, textLength)
                writeErrorJson(socket, 409, e.message.orEmpty())
                return
            } catch (e: TtsRuntimeHub.ExplicitVoiceNotFoundException) {
                writeErrorJson(socket, 404, e.message.orEmpty())
                return
            } catch (e: TtsRuntimeHub.DriverUnavailableException) {
                RuntimeLog.failure("ForwardSvc", "HTTP 转发合成失败", e, textLength)
                writeErrorJson(socket, 422, e.message.orEmpty())
                return
            } catch (e: Exception) {
                RuntimeLog.failure("ForwardSvc", "HTTP 转发合成失败", e, textLength)
                writeErrorJson(socket, 500, e.message ?: "合成失败")
                return
            }

            if (!cancel.isCancelled) {
                writeResponse(socket, 200, "audio/x-wav", synthesis.wav)
                synchronized(lifecycleLock) {
                    if (current === this) {
                        cancel.commitIfActive(synthesis.commitMemory)
                        _stateFlow.update { it.copy(handledCount = it.handledCount + 1) }
                    }
                }
            }
        }

        private fun synthesizeForward(
            text: String, voiceParam: String?, speedOverride: Float?,
            pitchOverride: Float?, volumeOverride: Float?, cancel: DriverCancelToken, strictExplicitVoice: Boolean,
            sessionId: String?
        ): ForwardSynthesis {
            val context = appContext
            val runtime = TtsRuntimeHub.resolveRuntimeSnapshot()
            val session = synchronized(lifecycleLock) {
                if (current === this && context != null && !cancel.isCancelled) {
                    if (VoiceStore.get(context).state.value?.wakeLockEnabled ?: runtime.wakeLockEnabled) {
                        wakeLock?.renew(context)
                    }
                }
                cancel.throwIfCancelled()
                if (current !== this) throw java.util.concurrent.CancellationException()
                roleSessions.forChannel(sessionId)
            }
            val requestLog = "本地优先=${runtime.localConfigPriority}，外部倍率=${speedOverride ?: "未传入"}，字数=${text.length}"
            Log.i("ForwardSvc", requestLog)
            RuntimeLog.append("INFO", "ForwardSvc", requestLog)
            val routed = TtsRuntimeHub.buildRoutedPlaybackPlan(
                runtime = runtime,
                rawText = text,
                explicitVoice = voiceParam,
                speedOverride = speedOverride,
                pitchOverride = pitchOverride,
                volumeOverride = volumeOverride,
                checkCancelled = cancel::throwIfCancelled,
                strictExplicitVoice = strictExplicitVoice,
                session = session,
                onRoleDiscovery = context?.takeIf { strictExplicitVoice }?.let { VoiceStore.get(it).roleDiscovery::offer }
            )
            return ForwardSynthesis(TtsRuntimeHub.synthesizePlanToWav(context, routed.plan, cancel, "HTTP 转发"),
                routed.commitMemory)
        }

        private fun writeErrorJson(socket: Socket, status: Int, message: String) {
            writeResponse(socket, status, "application/json; charset=utf-8", errorJson(message))
        }

        private fun errorJson(message: String): ByteArray =
            JSONObject().apply {
                put("success", false)
                put("error", JSONObject().apply { put("message", message) })
            }.toString().toByteArray(StandardCharsets.UTF_8)

        private fun parseQuery(q: String): Map<String, String> {
            val map = mutableMapOf<String, String>()
            for (pair in q.split("&")) {
                val eq = pair.indexOf('=')
                if (eq > 0) {
                    val k = URLDecoder.decode(pair.substring(0, eq), "UTF-8")
                    val v = URLDecoder.decode(pair.substring(eq + 1), "UTF-8")
                    map[k] = v
                } else if (eq == -1 && URLDecoder.decode(pair, "UTF-8") == "voice") {
                    map.putIfAbsent("voice", "")
                }
            }
            return map
        }

        private fun writeResponse(socket: Socket, status: Int, contentType: String, body: ByteArray) {
            val reason = when (status) {
                200 -> "OK"
                400 -> "Bad Request"
                404 -> "Not Found"
                409 -> "Conflict"
                422 -> "Unprocessable Content"
                503 -> "Service Unavailable"
                else -> "Internal Server Error"
            }
            val headers = "HTTP/1.1 $status $reason\r\nContent-Type: $contentType\r\nContent-Length: ${body.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
            val expiry = try {
                writeDeadlines.schedule({ runCatching { socket.close() } }, writeTimeoutMillis, TimeUnit.MILLISECONDS)
            } catch (error: RejectedExecutionException) {
                throw IOException("HTTP 转发服务已停止", error)
            }
            try {
                val out = socket.getOutputStream()
                out.write(headers.toByteArray(StandardCharsets.US_ASCII))
                out.write(body)
                out.flush()
            } finally {
                expiry.cancel(false)
            }
        }
    }
}
