package com.multitts.next.engine

import android.util.Base64
import com.multitts.next.model.EngineInfo
import com.multitts.next.model.EngineKind
import com.multitts.next.model.Speaker
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

internal object EdgeV2Driver : TtsEngineDriver {
    private const val HOST = "speech.platform.bing.com"
    private const val PATH = "/consumer/speech/synthesize/readaloud/edge/v1"
    private const val OUTPUT_FORMAT = "audio-24khz-48kbitrate-mono-mp3"
    private const val WEBSOCKET_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
    private val random = SecureRandom()
    private val clockOffset = AtomicLong()
    private val resolver = Executors.newFixedThreadPool(2) { task ->
        Thread(task, "edge-dns").apply { isDaemon = true }
    }

    override val capabilities = DriverCapabilities(requiresNetwork = true, tuningPitchRange = 0.5f..1.5f)
    override fun supports(engine: EngineInfo) = engine.code == "edgetts" && engine.kind != EngineKind.OFFLINE_PLUGIN

    override fun synthesize(request: DriverRequest): SynthesisAudio = request.logOnline {
        val token = request.cancelToken
        val deadline = OnlineDeadline(ONLINE_TIMEOUT_MS, token, "Edge 合成超时")
        val lookup = CompletableFuture.supplyAsync({ InetAddress.getByName(HOST) }, resolver)
        val address = try {
            token.onCancel { lookup.cancel(false) }.use { deadline.await(lookup) }
        } finally {
            lookup.cancel(false)
        }
        try {
            speak(request, address, deadline)
        } catch (e: EdgeUpgradeException) {
            if (e.status != 403) throw UpstreamException(e.status, "Edge WebSocket 握手失败")
            val date = e.serverDate?.let(::parseHttpDate)
            if (date != null) clockOffset.set(date - System.currentTimeMillis())
            try {
                speak(request, address, deadline)
            } catch (retry: EdgeUpgradeException) {
                throw UpstreamException(retry.status, "Edge WebSocket 握手重试失败")
            }
        }
    }

    internal fun ssml(speaker: Speaker, text: String): String {
        val voice = speaker.resolvedParams().firstOrNull().orEmpty().ifBlank { speaker.code }
        return "<speak version=\"1.0\" xmlns=\"http://www.w3.org/2001/10/synthesis\" " +
            "xml:lang=\"${xmlEscape(speaker.locale.ifBlank { "en-US" })}\">" +
            "<voice name=\"${xmlEscape(voice)}\"><prosody " +
            "rate=\"${relativePercent(speaker.speed, 0.4f..2.5f)}\" " +
            "pitch=\"${relativePercent(speaker.pitch, capabilities.tuningPitchRange)}\" " +
            "volume=\"${relativePercent(speaker.volume, 0f..2f)}\">" +
            "${xmlEscape(text)}</prosody></voice></speak>"
    }

    private fun speak(request: DriverRequest, address: InetAddress, deadline: OnlineDeadline): SynthesisAudio.Encoded {
        val now = System.currentTimeMillis() + clockOffset.get()
        val requestId = UUID.randomUUID().toString().replace("-", "")
        val gec = EdgeGec.generate(now / 1000)
        val target = "$PATH?TrustedClientToken=${EdgeGec.CLIENT_TOKEN}&ConnectionId=$requestId" +
            "&Sec-MS-GEC=$gec&Sec-MS-GEC-Version=${EdgeGec.VERSION}"
        return Socket().use { raw ->
            deadline.closeOnStop(raw::close) {
                raw.connect(InetSocketAddress(address, 443), deadline.remainingMillis())
                val sslFactory = SSLSocketFactory.getDefault() as SSLSocketFactory
                (sslFactory.createSocket(raw, HOST, 443, true) as SSLSocket).use { tls ->
                    tls.sslParameters = tls.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                    tls.soTimeout = deadline.remainingMillis()
                    tls.startHandshake()
                    val input = DataInputStream(BufferedInputStream(deadline.inputOf(tls)))
                    val output = DataOutputStream(tls.outputStream)
                    upgrade(target, input, output)
                    val stamp = dateFormatter("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").format(Date(now))
                    send(output, 1, ("X-Timestamp:$stamp\r\nContent-Type:application/json; charset=utf-8\r\n" +
                        "Path:speech.config\r\n\r\n" +
                        "{\"context\":{\"synthesis\":{\"audio\":{\"metadataoptions\":{\"sentenceBoundaryEnabled\":false," +
                        "\"wordBoundaryEnabled\":false},\"outputFormat\":\"$OUTPUT_FORMAT\"}}}}").toByteArray(Charsets.UTF_8))
                    val message = "X-RequestId:$requestId\r\nContent-Type:application/ssml+xml\r\n" +
                        "X-Timestamp:$stamp\r\nPath:ssml\r\n\r\n${ssml(request.speaker, request.text)}"
                    send(output, 1, message.toByteArray(Charsets.UTF_8))
                    val bytes = receive(input, output, deadline)
                    detectOnlineAudio(bytes)?.takeIf { it.format == SynthesisAudio.Encoding.MP3 }
                        ?: throw IOException("Edge 未返回有效的 MP3 音频")
                }
            }
        }
    }

    private fun upgrade(target: String, input: DataInputStream, output: DataOutputStream) {
        val key = Base64.encodeToString(randomBytes(16), Base64.NO_WRAP)
        val request = "GET $target HTTP/1.1\r\nHost: $HOST\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
            "Sec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\n" +
            "Origin: chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold\r\nCookie: muid=${upperHex(randomBytes(16))};\r\n" +
            "Cache-Control: no-cache\r\nPragma: no-cache\r\nAccept-Language: en-US,en;q=0.9\r\n" +
            "User-Agent: Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36 Edg/143.0.0.0\r\n\r\n"
        output.write(request.toByteArray(Charsets.US_ASCII))
        output.flush()
        val status = readLine(input).split(' ').getOrNull(1)?.toIntOrNull()
            ?: throw IOException("Edge 返回无效的 WebSocket 握手")
        val headers = sortedMapOf<String, String>(String.CASE_INSENSITIVE_ORDER)
        repeat(64) {
            val line = readLine(input)
            if (line.isEmpty()) {
                if (status != 101) throw EdgeUpgradeException(status, headers["Date"])
                val accept = MessageDigest.getInstance("SHA-1").digest((key + WEBSOCKET_GUID).toByteArray(Charsets.US_ASCII))
                if (headers["Sec-WebSocket-Accept"] != Base64.encodeToString(accept, Base64.NO_WRAP) ||
                    !headers["Upgrade"].equals("websocket", true) ||
                    headers["Connection"].orEmpty().split(',').none { it.trim().equals("Upgrade", true) }) {
                    throw IOException("Edge 返回无效的 WebSocket 升级确认")
                }
                return
            }
            headers[line.substringBefore(':')] = line.substringAfter(':', "").trim()
        }
        throw IOException("Edge 握手响应头过多")
    }

    private fun readLine(input: DataInputStream): String {
        val text = StringBuilder()
        while (text.length < 4096) {
            val char = input.readUnsignedByte().toChar()
            if (char == '\n') return text.toString().trimEnd('\r')
            text.append(char)
        }
        throw IOException("Edge 握手响应头过长")
    }

    private fun send(output: DataOutputStream, opcode: Int, payload: ByteArray) {
        output.writeByte(0x80 or opcode)
        when {
            payload.size < 126 -> output.writeByte(0x80 or payload.size)
            payload.size <= 65535 -> {
                output.writeByte(0x80 or 126)
                output.writeShort(payload.size)
            }
            else -> {
                output.writeByte(0x80 or 127)
                output.writeLong(payload.size.toLong())
            }
        }
        val mask = randomBytes(4)
        output.write(mask)
        output.write(ByteArray(payload.size) { (payload[it].toInt() xor mask[it % 4].toInt()).toByte() })
        output.flush()
    }

    internal fun receive(
        input: DataInputStream,
        output: DataOutputStream,
        deadline: OnlineDeadline
    ): ByteArray {
        var total = 0
        var pendingOpcode = 0
        val message = ByteArrayOutputStream()
        val audio = ByteArrayOutputStream()
        while (true) {
            deadline.remainingMillis()
            val flag = input.readUnsignedByte()
            val descriptor = input.readUnsignedByte()
            val opcode = flag and 15
            val finalFrame = flag and 0x80 != 0
            if (flag and 0x70 != 0 || descriptor and 0x80 != 0) throw IOException("Edge WebSocket 帧标记无效")
            val size = when (val length = descriptor and 127) {
                126 -> input.readUnsignedShort().toLong()
                127 -> input.readLong()
                else -> length.toLong()
            }
            if (size !in 0..(ONLINE_AUDIO_LIMIT - total).toLong()) throw IOException("Edge WebSocket 帧长度无效或响应超过 10 MiB 上限")
            if (opcode >= 8 && (!finalFrame || size > 125)) throw IOException("Edge WebSocket 控制帧无效")
            val bytes = ByteArray(size.toInt())
            var offset = 0
            while (offset < bytes.size) {
                val read = input.read(bytes, offset, minOf(bytes.size - offset, 8192))
                if (read < 0) throw IOException("Edge WebSocket 音频帧未接收完整")
                offset += read
            }
            total += bytes.size
            when (opcode) {
                8 -> throw IOException("Edge 在合成完成前关闭了 WebSocket")
                9 -> send(output, 10, bytes)
                10 -> Unit
                0, 1, 2 -> {
                    if ((opcode == 0) != (pendingOpcode != 0)) throw IOException("Edge WebSocket 分片顺序无效")
                    if (opcode != 0) pendingOpcode = opcode
                    message.write(bytes)
                    if (finalFrame) {
                        val payload = message.toByteArray()
                        if (pendingOpcode == 1 && payload.decodeToString().contains("Path:turn.end", ignoreCase = true)) {
                            runCatching { send(output, 8, byteArrayOf(3, -24)) }
                            return audio.toByteArray()
                        }
                        if (pendingOpcode == 2) {
                            if (payload.size < 2) throw IOException("Edge 音频帧头无效")
                            val headerEnd = 2 + ((payload[0].toInt() and 255) shl 8) + (payload[1].toInt() and 255)
                            if (headerEnd > payload.size) throw IOException("Edge 音频帧头无效")
                            val headers = payload.decodeToString(2, headerEnd)
                            if (headers.contains("Path:audio", ignoreCase = true)) {
                                audio.write(payload, headerEnd, payload.size - headerEnd)
                            }
                        }
                        message.reset()
                        pendingOpcode = 0
                    }
                }
                else -> throw IOException("Edge WebSocket 帧类型无效")
            }
        }
    }

    private fun randomBytes(count: Int) = ByteArray(count).also(random::nextBytes)

    private fun dateFormatter(pattern: String) = SimpleDateFormat(pattern, Locale.US).apply {
        timeZone = TimeZone.getTimeZone("GMT")
    }

    private fun parseHttpDate(value: String): Long? =
        runCatching { dateFormatter("EEE, dd MMM yyyy HH:mm:ss z").parse(value)?.time }.getOrNull()

    private class EdgeUpgradeException(val status: Int, val serverDate: String?) : IOException()
}
