package com.multitts.next.engine.offline

import android.media.AudioFormat
import android.media.AudioTrack
import com.iflytek.speech.ITtsListener
import com.iflytek.speech.NativeHandle
import com.iflytek.speech.libisstts
import com.iflytek.speech.libxsstts
import com.multitts.next.engine.DriverCancelToken
import com.multitts.next.engine.DriverRequest
import com.multitts.next.engine.PcmPipeline
import com.multitts.next.engine.SynthesisAudio
import com.multitts.next.engine.TtsRuntimeHub
import com.multitts.next.engine.containedFile
import com.multitts.next.engine.finiteTuning
import com.multitts.next.model.Speaker
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure-offline IssTTS synthesizer.
 *
 * Mirrors the original MultiTTS adapter (`e4.b`/`e4.c`/`e4.d`): initialise the
 * resource directory through the vendor JNI bridge, bind the voice id from the
 * speaker's `param`, pull PCM16 chunks through `getAudioData` until the engine
 * reports completion, then hand the bytes to Next's common PCM pipeline.
 *
 * All native calls are serialised because the vendor runtime keeps a singleton
 * session per process.
 */
internal object IssTtsEngine {

    private const val SAMPLE_RATE = 24_000
    private const val PARAM_ROLE = 1280
    private const val PARAM_STYLE = 1289
    private const val ERR_OK = 0
    private const val ERR_BUSY = 10_000
    private const val ERR_BUFFER_TOO_SMALL_OR_RETRY = 10_003
    private const val ERR_RETRY = 10_023
    private const val ERR_FINISHED = 10_004
    private const val MAX_EMPTY_READS = 4_000
    private const val SYNTHESIS_TIMEOUT_MS = 30_000L

    private val lock = Any()
    private var active: Session? = null

    fun synthesize(request: DriverRequest): SynthesisAudio.Pcm16 {
        val speaker = request.speaker
        val param = IssTtsSpec.parseParam(speaker.param)
            ?: throw IllegalArgumentException("发音人「${speaker.name}」的引擎参数无效：${speaker.param.ifBlank { "空" }}")
        val packRoot = request.packRootDir
            ?: throw IllegalStateException("语音包目录不可用，请重新导入该语音包")
        val engineDir = engineDir(packRoot, speaker)
        val resourceDir = IssTtsSpec.findResourceDir(engineDir, param.variant)
            ?: throw IllegalStateException(IssTtsSpec.resourceHint())
        val cacheDir = File(
            TtsRuntimeHub.resolveFilesDir(),
            "offline/isstts/${IssTtsSpec.variantFolder(param.variant)}/iflyrobot"
        )
        val raw = synchronized(lock) {
            val session = sessionFor(resourceDir, cacheDir, param.variant)
            try {
                session.speak(param, request.text, request.cancelToken)
            } catch (error: Throwable) {
                // A failed or interrupted native utterance can leave the session in an
                // unknown state; drop it so the next attempt initialises a fresh one.
                runCatching { session.destroy() }
                if (active === session) active = null
                throw error
            }
        }
        val token = DriverCancelToken()
        val close = request.cancelToken.onCancel { token.cancel() }
        try {
            val speed = finiteTuning(speaker.speed, SPEED_RANGE)
            val gain = finiteTuning(speaker.volume, 0f..2f)
            val rawAudio = SynthesisAudio.Pcm16(raw, SAMPLE_RATE, 1)
            return PcmPipeline.tuneUpstream(TtsRuntimeHub.resolveCacheDir(), rawAudio, speed, gain, token)
        } finally {
            close.close()
        }
    }

    fun release() {
        synchronized(lock) {
            active?.let { runCatching { it.destroy() } }
            active = null
        }
    }

    internal fun engineDir(packRoot: File, speaker: Speaker): File {
        val relative = speaker.resourceDir.ifBlank { return packRoot }
        return containedFile(packRoot, relative) ?: packRoot
    }

    private fun sessionFor(resourceDir: File, cacheDir: File, variant: Int): Session {
        val current = active
        if (current != null && current.resourceDir.canonicalPath == resourceDir.canonicalPath &&
            current.variant == variant && current.alive
        ) return current
        runCatching { current?.destroy() }
        active = null
        val session = Session(resourceDir, cacheDir, variant).also { it.init() }
        active = session
        return session
    }

    private class Session(
        val resourceDir: File,
        val cacheDir: File,
        val variant: Int
    ) : ITtsListener {
        val handle = NativeHandle()
        @Volatile var alive = false
            private set
        private var boundVoice: Pair<Int, Int>? = null
        private var bufferSize = 0

        fun init() {
            val error = IssTtsNativeLibrary.load(variant)
            if (error != null) throw IllegalStateException(error)
            if (!cacheDir.exists() && !cacheDir.mkdirs() && !cacheDir.isDirectory) {
                throw IOException("无法创建离线引擎缓存目录")
            }
            val machine = JSONObject().apply {
                put("key", JSONArray().put("imei_info"))
                put("imei_info", "0")
                put("path", cacheDir.absolutePath + if (variant == IssTtsSpec.VARIANT_40) "/lesl_tts" else "/lesl")
            }.toString()
            val machineRet = setMachineCode(machine)
            if (machineRet != 0) throw IllegalStateException("离线引擎机器码初始化失败（$machineRet）")
            val resource = resourceDir.absolutePath + File.separator
            val initRet = initRes(resource)
            if (initRet != 0) {
                throw IllegalStateException("离线资源初始化失败（$initRet），请确认语音包的 xTTSRes 资源完整")
            }
            val createError = create()
            if (createError != null) {
                runCatching { unInitRes() }
                throw IllegalStateException(createError)
            }
            val min = runCatching {
                AudioTrack.getMinBufferSize(
                    SAMPLE_RATE, AudioFormat.ENCODING_PCM_16BIT, AudioFormat.CHANNEL_OUT_MONO
                )
            }.getOrDefault(0)
            bufferSize = (if (min > 0) min else SAMPLE_RATE / 2) * 3
            alive = true
        }

        fun speak(param: IssTtsVoiceParam, text: String, token: DriverCancelToken): ByteArray {
            if (!alive) throw IllegalStateException("离线引擎尚未就绪")
            token.throwIfCancelled()
            val voice = param.voiceId to param.style
            if (boundVoice != voice) {
                setParam(PARAM_STYLE, voice.second)
                val ret = setParam(PARAM_ROLE, voice.first)
                if (ret != 0) throw IllegalStateException("离线引擎不支持该发音人（$ret）：${param.voiceId}")
                boundVoice = voice
            }
            boundVoice = voice
            val startError = start(text)
            if (startError != null) throw IOException(startError)

            val close = token.onCancel {
                runCatching { stop() }
            }
            val buffer = ByteArray(bufferSize.coerceAtLeast(4096))
            val outLength = IntArray(1)
            val output = ByteArrayOutputStream()
            val deadline = System.nanoTime() + SYNTHESIS_TIMEOUT_MS * 1_000_000L
            var emptyReads = 0
            var finished = false
            try {
                while (!finished) {
                    if (token.isCancelled) throw CancellationException("离线合成已取消")
                    if (System.nanoTime() > deadline) throw IOException("离线合成超时，请检查语音包资源")
                    outLength[0] = 0
                    if (variant == IssTtsSpec.VARIANT_40) {
                        val ret = read40(buffer, outLength)
                        if (ret == ERR_BUFFER_TOO_SMALL_OR_RETRY) {
                            // The native layer asks to restart the current utterance.
                            val restart = start(text)
                            if (restart != null) throw IOException(restart)
                            continue
                        }
                    } else {
                        read30(buffer, outLength)
                    }
                    val err = handle.err_ret
                    when (err) {
                        ERR_RETRY -> {
                            handle.err_ret = ERR_OK
                            continue
                        }
                        ERR_FINISHED -> {
                            handle.err_ret = ERR_OK
                            finished = true
                            continue
                        }
                    }
                    val count = outLength[0]
                    if (count > 0) {
                        output.write(buffer, 0, minOf(count, buffer.size))
                        emptyReads = 0
                    } else {
                        emptyReads++
                        if (emptyReads > MAX_EMPTY_READS) {
                            throw IOException("离线引擎未返回音频（错误码 $err）")
                        }
                        Thread.sleep(2)
                    }
                }
            } finally {
                close.close()
            }
            token.throwIfCancelled()
            val pcm = output.toByteArray()
            if (pcm.isEmpty()) throw IOException("离线引擎没有返回音频，请确认语音包资源与设备匹配")
            return pcm
        }

        fun destroy() {
            alive = false
            runCatching { stop() }
            runCatching { destroyNative() }
            runCatching { unInitRes() }
            handle.reSet()
        }

        private fun create(): String? = when (variant) {
            IssTtsSpec.VARIANT_40 -> {
                val ret = libisstts.create(handle, this)
                val err = handle.err_ret
                if (ret != 0 || err != 0) "离线引擎初始化失败（${if (ret != 0) ret else err}）" else null
            }
            else -> {
                libxsstts.create(handle, this)
                val err = handle.err_ret
                if (err != 0) "离线引擎初始化失败（$err）" else null
            }
        }

        private fun destroyNative() = when (variant) {
            IssTtsSpec.VARIANT_40 -> libisstts.destroy(handle)
            else -> libxsstts.destroy(handle)
        }

        private fun initRes(path: String): Int = when (variant) {
            IssTtsSpec.VARIANT_40 -> libisstts.initRes(path, 0)
            else -> libxsstts.initRes(path, 0)
        }

        private fun unInitRes(): Int = when (variant) {
            IssTtsSpec.VARIANT_40 -> libisstts.unInitRes()
            else -> libxsstts.unInitRes()
        }

        private fun setMachineCode(code: String): Int = when (variant) {
            IssTtsSpec.VARIANT_40 -> libisstts.setMachineCode(code)
            else -> libxsstts.setMachineCode(code)
        }

        private fun setParam(id: Int, value: Int): Int {
            handle.err_ret = ERR_OK
            return when (variant) {
                IssTtsSpec.VARIANT_40 -> {
                    val ret = libisstts.setParam(handle, id, value)
                    if (handle.err_ret != ERR_OK) handle.err_ret else ret
                }
                else -> {
                    libxsstts.setParam(handle, id, value)
                    handle.err_ret
                }
            }
        }

        private fun start(text: String): String? {
            val err = when (variant) {
                IssTtsSpec.VARIANT_40 -> {
                    val ret = libisstts.start(handle, text)
                    if (ret != 0) ret else handle.err_ret
                }
                else -> {
                    libxsstts.start(handle, text)
                    handle.err_ret
                }
            }
            // 10000 means the native session rejected a concurrent request; all
            // other codes are observed through getAudioData() like the original.
            return if (err == ERR_BUSY) "离线引擎正忙，请稍后重试" else null
        }

        private fun stop() {
            if (handle.native_point == 0L) return
            when (variant) {
                IssTtsSpec.VARIANT_40 -> libisstts.stop(handle)
                else -> libxsstts.stop(handle)
            }
        }

        private fun read30(buffer: ByteArray, outLength: IntArray) =
            libxsstts.getAudioData(handle, buffer, buffer.size, outLength)

        private fun read40(buffer: ByteArray, outLength: IntArray): Int =
            libisstts.getAudioData(handle, buffer, buffer.size, outLength)

        override fun onProgress(progress: Int, extra: Int) = Unit

        override fun onTtsMsgProc(msg: Int, wParam: Int, lParam: String?) = Unit
    }

    private val SPEED_RANGE = 0.4f..3f

    internal object IssTtsNativeLibrary {
        private val loaded = mutableMapOf<Int, String?>()

        @Synchronized
        fun load(variant: Int): String? = loaded.getOrPut(variant) {
            val className = if (variant == IssTtsSpec.VARIANT_40) "com.iflytek.speech.libisstts"
            else "com.iflytek.speech.libxsstts"
            try {
                Class.forName(className)
                null
            } catch (error: Throwable) {
                "当前设备无法加载 IssTTS 离线引擎（${error.javaClass.simpleName}）"
            }
        }

        fun isAvailable(variant: Int? = null): Boolean {
            if (variant != null) return load(variant) == null
            return load(IssTtsSpec.VARIANT_30) == null || load(IssTtsSpec.VARIANT_40) == null
        }
    }
}
