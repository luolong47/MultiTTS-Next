package com.multitts.next.engine.offline

import android.util.Base64
import com.multitts.next.model.EngineInfo
import com.multitts.next.model.Speaker
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom
import java.util.UUID
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import org.json.JSONObject

/**
 * Baidu online TTS (`bdotts`) protocol client.
 *
 * The endpoint is Baidu's SDK WebSocket channel (`wss://tts.baidu.com/ws/sdktts`),
 * which wraps JSON requests and MP3 audio in LVTV frames inside WebSocket binary
 * frames. The protocol was reconstructed from the legacy MultiTTS Baidu adapter
 * and the open-source multitts-md3 `BdoTtsClient` implementation.
 */
internal object BdoTtsClient {

    private const val HOST = "tts.baidu.com"
    private const val PORT = 443
    private const val PATH = "/ws/sdktts"
    private const val DEFAULT_PDT = 1337
    private const val DEFAULT_PER = 4100
    private const val DEFAULT_KEY = "com.baidu.tts.voicesearch"
    private const val SDK_VERSION = "6.1.4.1add0da"
    private const val CONNECT_TIMEOUT_MS = 4_000
    private const val READ_TIMEOUT_MS = 12_000
    private const val MAX_AUDIO_BYTES = 16 * 1024 * 1024
    private const val MAX_FRAME_BYTES = MAX_AUDIO_BYTES
    private val random = SecureRandom()

    internal data class VoiceParam(val per: Int = DEFAULT_PER, val pdt: Int = DEFAULT_PDT)

    internal fun parseParam(param: String): VoiceParam {
        val parts = param.split(',').map { it.trim() }
        val per = parts.getOrNull(0)?.toIntOrNull() ?: DEFAULT_PER
        val pdt = parts.getOrNull(1)?.toIntOrNull() ?: DEFAULT_PDT
        return VoiceParam(per, pdt)
    }

    internal fun defaultParam(): VoiceParam = VoiceParam()

    /**
     * Baidu online speed formula: rate = 0.5 + 0.1 * spd, valid spd range 0..25
     * (0.5x..3x). Server clamps/rejects larger values, so cap at 25.
     */
    internal fun nativeSpeed(speed: Float): Float =
        ((speed.coerceIn(0.5f, 3f) - 0.5f) * 10f).coerceIn(0f, 25f)

    internal fun synthesize(
        speaker: Speaker,
        text: String,
        cancelCheck: () -> Unit,
        registerCancel: (() -> Unit) -> AutoCloseable
    ): ByteArray {
        cancelCheck()
        if (text.isBlank()) throw IOException("没有可合成的文本")
        val voice = parseParam(speaker.param)
        val sn = UUID.randomUUID().toString()
        val cuid = UUID.randomUUID().toString().replace("-", "")
        val reqJson = buildRequestJson(
            sn = sn,
            cuid = cuid,
            voice = voice,
            text = text,
            speed = nativeSpeed(speaker.speed),
            pitch = (speaker.pitch.coerceIn(0.5f, 2f) * 5f),
            volume = (speaker.volume.coerceIn(0.1f, 2f) * 5f).coerceIn(0f, 15f)
        )
        var socket: SSLSocket? = null
        var cancelRegistration: AutoCloseable? = null
        try {
            socket = openSocket()
            cancelRegistration = registerCancel { runCatching { socket.close() } }
            cancelCheck()
            val out = socket.outputStream
            val input = BufferedInputStream(socket.inputStream, 16_384)

            val keyBytes = ByteArray(16).also(random::nextBytes)
            val wsKey = Base64.encodeToString(keyBytes, Base64.NO_WRAP)
            val handshake = buildString {
                append("GET ").append(PATH).append("?sn=").append(sn).append(" HTTP/1.1\r\n")
                append("Host: ").append(HOST).append("\r\n")
                append("Upgrade: websocket\r\n")
                append("Connection: Upgrade\r\n")
                append("Sec-WebSocket-Key: ").append(wsKey).append("\r\n")
                append("Sec-WebSocket-Version: 13\r\n")
                append("User-Agent: Dalvik/2.1.0 (Linux; U; Android 14)\r\n\r\n")
            }
            out.write(handshake.toByteArray(Charsets.US_ASCII))
            out.flush()
            val statusLine = firstLine(readHttpHeaders(input))
            if (!(statusLine.startsWith("HTTP/1.1 101") || statusLine.startsWith("HTTP/1.0 101") ||
                    statusLine.contains(" 101 "))
            ) {
                throw IOException("百度在线 WebSocket 握手失败：$statusLine")
            }
            cancelCheck()

            val requestBytes = reqJson.toByteArray(Charsets.UTF_8)
            writeWsFrame(out, 0x02, buildLvtvFrame(1, requestBytes, 1))

            val audio = ByteArrayOutputStream(16_384)
            val fragmentBuffer = ByteArrayOutputStream()
            var fragmentOpcode = -1
            while (true) {
                cancelCheck()
                val frame = readWsFrame(input) ?: break
                var opcode = frame.opcode
                if (opcode == 0x8) break
                if (opcode == 0x9) {
                    writeWsFrame(out, 0xA, frame.payload)
                    continue
                }
                if (opcode == 0xA) continue

                val payload: ByteArray
                if (!frame.fin) {
                    if (opcode != 0x0) {
                        fragmentOpcode = opcode
                        fragmentBuffer.reset()
                    }
                    fragmentBuffer.write(frame.payload)
                    continue
                } else if (opcode == 0x0 && fragmentOpcode != -1) {
                    fragmentBuffer.write(frame.payload)
                    payload = fragmentBuffer.toByteArray()
                    fragmentBuffer.reset()
                    opcode = fragmentOpcode
                    fragmentOpcode = -1
                } else {
                    payload = frame.payload
                }
                if (opcode != 0x2) continue

                val lvtv = parseLvtvFrame(payload)
                if (lvtv.msgType == 95) break
                if (lvtv.msgType != 80 || lvtv.body.size < 4) continue
                val jsonLen = leInt(lvtv.body, 0)
                if (jsonLen < 0 || lvtv.body.size < 4 + jsonLen) {
                    throw IOException("百度在线响应 JSON 长度异常")
                }
                val resp = JSONObject(String(lvtv.body, 4, jsonLen, Charsets.UTF_8))
                val respSn = resp.optString("sn", "")
                if (respSn.isNotEmpty() && respSn != sn) continue
                val errNo = resp.optInt("err_no", 0)
                if (errNo != 0) {
                    throw IOException("百度在线合成失败（$errNo）：${resp.optString("err_msg", "")}")
                }
                val audioLen = resp.optInt("audio_len", 0)
                if (audioLen > 0) {
                    if (4 + jsonLen + audioLen > lvtv.body.size) {
                        throw IOException("百度在线音频长度越界")
                    }
                    if (audio.size() + audioLen > MAX_AUDIO_BYTES) {
                        throw IOException("百度在线音频超过 16 MiB 上限")
                    }
                    audio.write(lvtv.body, 4 + jsonLen, audioLen)
                }
                if (resp.optInt("idx", 0) < 0) break
            }
            val result = audio.toByteArray()
            if (result.isEmpty()) throw IOException("百度在线未返回音频")
            return result
        } finally {
            cancelRegistration?.close()
            runCatching { socket?.close() }
        }
    }

    private fun buildRequestJson(
        sn: String, cuid: String, voice: VoiceParam, text: String,
        speed: Float, pitch: Float, volume: Float
    ): String = JSONObject().apply {
        put("pdt", voice.pdt)
        put("key", DEFAULT_KEY)
        put("sn", sn)
        put("ctp", 10)
        put("multiplex", 1)
        put("tex", text)
        put("cuid", cuid)
        put("lip", 0)
        put("spd", speed)
        put("pit", pitch.toInt().coerceIn(0, 15))
        put("vol", volume)
        put("per", voice.per)
        put("aue", 3) // MP3, decoded by the shared PCM pipeline
        put("ver", SDK_VERSION)
        put("rate", 64)
        put("lan", "ZH")
        put("xml", 0)
        put("mode", 0)
        put("platform", "Android")
        put("audio_ctrl", "{\"pack_size_type\":1}")
    }.toString()

    private fun openSocket(): SSLSocket {
        val raw = Socket()
        raw.tcpNoDelay = true
        raw.connect(InetSocketAddress(HOST, PORT), CONNECT_TIMEOUT_MS)
        raw.soTimeout = READ_TIMEOUT_MS
        val ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory)
            .createSocket(raw, HOST, PORT, true) as SSLSocket
        ssl.soTimeout = READ_TIMEOUT_MS
        ssl.startHandshake()
        return ssl
    }

    private fun firstLine(headers: String): String {
        val end = headers.indexOf('\r').takeIf { it >= 0 } ?: headers.indexOf('\n')
        return if (end > 0) headers.substring(0, end) else headers
    }

    private fun readHttpHeaders(input: InputStream): String {
        val bytes = ByteArrayOutputStream(512)
        var state = 0
        while (bytes.size() < 8192) {
            val b = input.read()
            if (b < 0) throw EOFException("WebSocket 握手意外断开")
            bytes.write(b)
            state = when {
                (state == 0 || state == 2) && b == '\r'.code -> state + 1
                (state == 1 || state == 3) && b == '\n'.code -> state + 1
                b == '\r'.code -> 1
                else -> 0
            }
            if (state == 4) break
        }
        return bytes.toString(Charsets.US_ASCII.name())
    }

    private fun writeWsFrame(out: OutputStream, opcode: Int, payload: ByteArray) {
        val length = payload.size
        val header = ByteArrayOutputStream(14)
        header.write(0x80 or (opcode and 0x0F))
        when {
            length <= 125 -> header.write(0x80 or length)
            length <= 65535 -> {
                header.write(0x80 or 126)
                header.write((length ushr 8) and 0xFF)
                header.write(length and 0xFF)
            }
            else -> {
                header.write(0x80 or 127)
                for (shift in 56 downTo 0 step 8) {
                    header.write(((length.toLong() ushr shift) and 0xFF).toInt())
                }
            }
        }
        val mask = ByteArray(4).also(random::nextBytes)
        header.write(mask)
        out.write(header.toByteArray())
        val masked = ByteArray(length)
        for (i in 0 until length) {
            masked[i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
        }
        out.write(masked)
        out.flush()
    }

    private data class WsFrame(val fin: Boolean, val opcode: Int, val payload: ByteArray)

    private fun readWsFrame(input: InputStream): WsFrame? {
        val first = input.read()
        if (first < 0) return null
        val second = input.read()
        if (second < 0) throw EOFException("WS 帧头截断")
        val fin = (first and 0x80) != 0
        val opcode = first and 0x0F
        val masked = (second and 0x80) != 0
        var length = (second and 0x7F).toLong()
        if (length == 126L) {
            length = ((readByte(input) shl 8) or readByte(input)).toLong()
        } else if (length == 127L) {
            length = 0
            repeat(8) { length = (length shl 8) or readByte(input).toLong() }
        }
        if (length < 0 || length > MAX_FRAME_BYTES) {
            throw IOException("WS 帧长度异常：$length")
        }
        val mask = if (masked) ByteArray(4).also { readFully(input, it) } else null
        val payload = ByteArray(length.toInt())
        if (payload.isNotEmpty()) {
            readFully(input, payload)
            if (mask != null) {
                for (i in payload.indices) {
                    payload[i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
                }
            }
        }
        return WsFrame(fin, opcode, payload)
    }

    private fun readByte(input: InputStream): Int {
        val value = input.read()
        if (value < 0) throw EOFException("WS 数据意外结束")
        return value
    }

    private fun readFully(input: InputStream, buffer: ByteArray) {
        var offset = 0
        while (offset < buffer.size) {
            val count = input.read(buffer, offset, buffer.size - offset)
            if (count < 0) throw EOFException("WS 帧体截断")
            offset += count
        }
    }

    internal data class LvtvFrame(val seq: Int, val msgType: Int, val body: ByteArray)

    internal fun buildLvtvFrame(msgType: Int, payload: ByteArray, seq: Int): ByteArray {
        val body = payload
        val lengthPlusFour = body.size + 4
        val frame = ByteArray(body.size + 8)
        frame[0] = (lengthPlusFour and 0xFF).toByte()
        frame[1] = ((lengthPlusFour ushr 8) and 0xFF).toByte()
        frame[2] = ((lengthPlusFour ushr 16) and 0xFF).toByte()
        frame[3] = ((lengthPlusFour ushr 24) and 0xFF).toByte()
        frame[4] = 1
        frame[5] = (seq and 0xFF).toByte()
        frame[6] = 0
        frame[7] = (msgType and 0xFF).toByte()
        body.copyInto(frame, 8)
        return frame
    }

    internal fun parseLvtvFrame(raw: ByteArray): LvtvFrame {
        if (raw.size < 8) throw IOException("BdoTTS LVTV 帧长度不足")
        val bodyLength = leInt(raw, 0) - 4
        if (bodyLength < 0 || raw.size < 8 + bodyLength) {
            throw IOException("BdoTTS LVTV 帧长度越界：$bodyLength/${raw.size}")
        }
        val body = ByteArray(bodyLength)
        if (bodyLength > 0) raw.copyInto(body, 0, 8, 8 + bodyLength)
        return LvtvFrame(raw[5].toInt() and 0xFF, raw[7].toInt() and 0xFF, body)
    }

    private fun leInt(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
}
