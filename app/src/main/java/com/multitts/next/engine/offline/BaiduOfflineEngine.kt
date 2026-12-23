package com.multitts.next.engine.offline

import com.baidu.tts.jni.EmbeddedSynthesizerEngine
import com.baidu.tts.jni.EmbeddedSynthesizerEnginf
import com.baidu.tts.jni.EmbeddedSynthesizerEnginm
import com.baidu.tts.jni.ETtsError
import com.baidu.tts.jni.LicenseInfo
import com.baidu.tts.jni.OnNewDataListener
import com.multitts.next.engine.DriverCancelToken
import com.multitts.next.engine.DriverRequest
import com.multitts.next.engine.PcmPipeline
import com.multitts.next.engine.SynthesisAudio
import com.multitts.next.engine.TtsRuntimeHub
import com.multitts.next.engine.finiteTuning
import com.multitts.next.model.Speaker
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID
import org.json.JSONObject

/**
 * Baidu offline TTS synthesizer (BDeTTS, `bdetts`).
 *
 * The pack carries Baidu SDK model files (`bdetts/<modelId>/`): a text model,
 * one or more speaker models under `acoustic/` and a `licence.dat`. The vendor
 * native libraries expose a C-style session API which is wrapped here in the
 * same order the original MultiTTS adapter used:
 * `bdTTSEngineInit` -> per-utterance params -> `bdTTSSynthesis` (PCM via
 * `newAudioDataCallback`) -> `bdTTSEngineUninit` when switching models.
 */
internal object BaiduOfflineEngine {
    private const val MIN_SAMPLE_RATE = 8_000
    private const val MAX_SAMPLE_RATE = 48_000
    private val SPEED_RANGE = 0.5f..2f

    private val lock = Any()
    private var active: Session? = null

    fun synthesize(request: DriverRequest): SynthesisAudio.Pcm16 {
        val speaker = request.speaker
        val packRoot = request.packRootDir
            ?: throw IllegalStateException("语音包目录不可用，请重新导入该语音包")
        val param = BaiduOfflineSpec.parseParam(speaker.param)
        val modelDir = BaiduOfflineSpec.resolveModelDir(packRoot, speaker.resourceDir, param.modelId)
            ?: throw IllegalStateException("语音包缺少 bdetts/${param.modelId} 资源目录")
        val paths = resolvePaths(modelDir, speaker, param)

        val result = synchronized(lock) {
            request.cancelToken.throwIfCancelled()
            val session = sessionFor(paths)
            try {
                session.synthesize(speaker, request.text, request.cancelToken) to session.sampleRate
            } catch (error: Throwable) {
                runCatching { session.destroy() }
                if (active === session) active = null
                throw error
            }
        }
        val (raw, reportedRate) = result
        if (raw.isEmpty()) throw IOException("BDeTTS 未返回音频数据")

        val sampleRate = reportedRate.takeIf { it in MIN_SAMPLE_RATE..MAX_SAMPLE_RATE }
            ?: speaker.sampleRate.takeIf { it in MIN_SAMPLE_RATE..MAX_SAMPLE_RATE } ?: 24_000
        val token = DriverCancelToken()
        val close = request.cancelToken.onCancel { token.cancel() }
        try {
            val speed = finiteTuning(speaker.speed, SPEED_RANGE)
            val gain = finiteTuning(speaker.volume, 0f..2f)
            return PcmPipeline.tuneUpstream(
                TtsRuntimeHub.resolveCacheDir(),
                SynthesisAudio.Pcm16(raw, sampleRate, 1),
                speed, gain, token
            )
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

    internal data class ModelPaths(
        val modelId: String,
        val packageName: String,
        val textPath: File,
        val speechPath: File,
        val extPath: File?,
        val licencePath: File,
        val domainPath: File?,
        val speakerId: String? = null
    ) {
        fun key(): String = listOf(
            modelId, packageName, textPath.absolutePath, speechPath.absolutePath,
            extPath?.absolutePath.orEmpty(), licencePath.absolutePath, domainPath?.absolutePath.orEmpty()
        ).joinToString("|")
    }

    internal fun resolvePaths(
        modelDir: File, speaker: Speaker, param: BaiduOfflineVoiceParam
    ): ModelPaths {
        val acoustic = File(modelDir, "acoustic")
        val textPath = if (param.textName != null) {
            File(modelDir, "${param.textName}.dat")
        } else {
            File(modelDir, "text.dat")
        }
        if (!textPath.isFile) {
            throw IllegalStateException("语音包缺少离线文本模型：${textPath.relativeTo(modelDir.parentFile ?: modelDir).path}")
        }
        val licencePath = File(modelDir, "licence.dat")
        if (!licencePath.isFile) {
            throw IllegalStateException("语音包缺少 BDeTTS 授权文件 licence.dat")
        }
        var speechPath = File(acoustic, "${speaker.code}.voc.dat")
        if (!speechPath.isFile) {
            throw IllegalStateException("语音包缺少发音人模型：acoustic/${speaker.code}.voc.dat")
        }
        var extPath = param.extName?.let { File(acoustic, "$it.ext.dat") }?.takeIf { it.isFile }
        var speakerId = param.style
        if (param.modelId == "6082724" && extPath != null) {
            // Baidu App packs store the acoustic model under the .ext.dat slot.
            val previousSpeech = speechPath
            speechPath = extPath
            extPath = previousSpeech.takeIf { it.isFile && it != speechPath }
            if (speakerId == null) speakerId = "5"
        }
        val domainPath = File(acoustic, "${speaker.code}.res.dat").takeIf { it.isFile }
        return ModelPaths(param.modelId, param.packageName, textPath, speechPath, extPath, licencePath, domainPath, speakerId)
    }

    private fun sessionFor(paths: ModelPaths): Session {
        val current = active
        if (current != null && current.key == paths.key() && current.alive) return current
        runCatching { current?.destroy() }
        active = null
        val session = Session(paths).also { it.init() }
        active = session
        return session
    }

    private class Session(private val paths: ModelPaths) : OnNewDataListener {
        val key: String = paths.key()
        @Volatile var alive = false
            private set
        private var native: NativeAdapter? = null
        private var handle = 0L
        private var domainReady = false
        var sampleRate: Int = 0
            private set
        @Volatile private var output: ByteArrayOutputStream = ByteArrayOutputStream()
        @Volatile private var cancelled = false

        fun init() {
            val adapter = NativeAdapter.create(paths.modelId)
            adapter.setListener(this)
            val deviceId = UUID.randomUUID().toString()
            val licence = adapter.verifyLicense(
                paths.packageName, 1, paths.modelId, deviceId, "", paths.licencePath.absolutePath, ByteArray(32)
            )
            if (licence == null || licence.ret < 0) {
                throw IllegalStateException("BDeTTS 授权校验失败（ret=${licence?.ret ?: "null"}）")
            }
            val authorize = runCatching {
                adapter.getDatParam(paths.speechPath.absolutePath)
            }.getOrNull()?.let { raw ->
                runCatching { JSONObject(raw).optString("authorize", "") }.getOrDefault("")
            }.orEmpty()
            val speechBytes = cString(paths.speechPath)
            val handleOut = LongArray(1)
            val error = adapter.engineInit(
                paths.packageName,
                cString(paths.textPath),
                speechBytes,
                paths.extPath?.let(::cString),
                byteArrayOf(0),
                authorize,
                handleOut
            )
            if (error == null || error.ret != 0) {
                throw IllegalStateException(describeInitError(error))
            }
            handle = handleOut[0]
            if (handle == 0L) throw IllegalStateException("BDeTTS 引擎初始化未返回会话句柄")
            paths.speakerId?.toLongOrNull()?.let { id ->
                adapter.setParam(handle, 9, id)
                adapter.setParam(handle, 10, id)
            }
            paths.domainPath?.let { domain ->
                runCatching { adapter.domainDataInit(cString(domain), handle) }
                    .onSuccess { domainReady = it == 0 }
            }
            sampleRate = runCatching { adapter.speechSampleRate(speechBytes).toInt() }.getOrDefault(0)
            native = adapter
            alive = true
        }

        fun synthesize(speaker: Speaker, text: String, token: DriverCancelToken): ByteArray {
            val adapter = native ?: throw IllegalStateException("BDeTTS 引擎尚未初始化")
            token.throwIfCancelled()
            cancelled = false
            val buffer = ByteArrayOutputStream(16_384)
            output = buffer

            // Neutral native tuning; Next applies speed/volume through its PCM pipeline.
            adapter.setParam(handle, 0, 0L)
            adapter.setParamFloat(handle, 1, 5f)
            adapter.setParamFloat(handle, 2, 5f)
            adapter.setParamFloat(handle, 3, 5f)

            token.throwIfCancelled()
            val gbk = text.toByteArray(charset("GBK"))
            val error = adapter.synthesize(handle, gbk, gbk.size, 0)
            token.throwIfCancelled()
            val ret = error?.ret ?: 0
            if (ret != 0 && ret != 530 && ret != 531) {
                throw IOException("BDeTTS 合成失败（$ret）：${error?.message.orEmpty()}")
            }
            return buffer.toByteArray()
        }

        @Suppress("UNUSED_PARAMETER")
        override fun onNewData(data: ByteArray, length: Int): Int {
            if (cancelled || !alive) return -1
            // The vendor JNI fills the array with the exact PCM chunk and passes a
            // status value as the second argument; never use it as a byte count.
            if (data.isNotEmpty()) output.write(data, 0, data.size)
            return 0
        }

        fun destroy() {
            alive = false
            val adapter = native
            if (adapter != null) {
                if (handle != 0L) {
                    if (domainReady) runCatching { adapter.domainDataUninit(handle) }
                    runCatching { adapter.engineUninit(handle) }
                }
                runCatching { adapter.setListener(null) }
            }
            handle = 0L
            native = null
        }

        private fun describeInitError(error: ETtsError?): String {
            if (error == null) return "BDeTTS 引擎初始化失败（空错误）"
            val message = error.message?.takeIf { it.isNotBlank() }.orEmpty()
            val suffix = if (message.isEmpty()) "" else "：$message"
            return "BDeTTS 引擎初始化失败（${error.ret}）$suffix"
        }

        private fun cString(file: File): ByteArray =
            file.absolutePath.toByteArray(Charsets.UTF_8) + byteArrayOf(0)
    }

    private interface NativeAdapter {
        fun setListener(listener: OnNewDataListener?)
        fun getDatParam(path: String): String?
        fun verifyLicense(
            appId: String, type: Int, packageName: String, sn: String,
            extra1: String, extra2: String, value: ByteArray
        ): LicenseInfo?
        fun speechSampleRate(path: ByteArray): Long
        fun engineInit(
            packageName: String, textPath: ByteArray, speechPath: ByteArray,
            extPath: ByteArray?, licencePath: ByteArray, authorize: String, handleOut: LongArray
        ): ETtsError?
        fun engineUninit(handle: Long)
        fun domainDataInit(path: ByteArray, handle: Long): Int
        fun domainDataUninit(handle: Long)
        fun setParam(handle: Long, id: Int, value: Long)
        fun setParamFloat(handle: Long, id: Int, value: Float)
        fun setParamString(handle: Long, key: String, value: String)
        fun synthesize(handle: Long, text: ByteArray, length: Int, flag: Int): ETtsError?

        companion object {
            fun create(modelId: String): NativeAdapter = when (modelId) {
                "90013" -> EngineAdapter(EmbeddedSynthesizerEnginm("bdetts"))
                "9294715" -> EngineAdapter(EmbeddedSynthesizerEnginf("bdetts"))
                else -> EngineAdapter(EmbeddedSynthesizerEngine("bdetts"))
            }
        }
    }

    /** Bridges the three generated Java JNI bindings behind one Kotlin surface. */
    private class EngineAdapter(private val impl: Any) : NativeAdapter {
        override fun setListener(listener: OnNewDataListener?) {
            when (impl) {
                is EmbeddedSynthesizerEngine -> impl.setOnNewDataListener(listener)
                is EmbeddedSynthesizerEnginm -> impl.setOnNewDataListener(listener)
                is EmbeddedSynthesizerEnginf -> impl.setOnNewDataListener(listener)
            }
        }

        override fun getDatParam(path: String): String? = when (impl) {
            is EmbeddedSynthesizerEngine -> impl._bdTTSGetDatParam(path)
            is EmbeddedSynthesizerEnginm -> impl._bdTTSGetDatParam(path)
            is EmbeddedSynthesizerEnginf -> impl._bdTTSGetDatParam(path)
            else -> null
        }

        override fun verifyLicense(
            appId: String, type: Int, packageName: String, sn: String,
            extra1: String, extra2: String, value: ByteArray
        ): LicenseInfo? = when (impl) {
            is EmbeddedSynthesizerEngine -> EmbeddedSynthesizerEngine.bdTTSVerifyLicense(appId, type, packageName, sn, extra1, extra2, value)
            is EmbeddedSynthesizerEnginm -> EmbeddedSynthesizerEnginm.bdTTSVerifyLicense(appId, type, packageName, sn, extra1, extra2, value)
            is EmbeddedSynthesizerEnginf -> EmbeddedSynthesizerEnginf.bdTTSVerifyLicense(appId, type, packageName, sn, extra1, extra2, value)
            else -> null
        }

        override fun speechSampleRate(path: ByteArray): Long = when (impl) {
            is EmbeddedSynthesizerEngine -> EmbeddedSynthesizerEngine.bdTTSGetSpeechSampleRate(path)
            is EmbeddedSynthesizerEnginm -> EmbeddedSynthesizerEnginm.bdTTSGetSpeechSampleRate(path)
            is EmbeddedSynthesizerEnginf -> EmbeddedSynthesizerEnginf.bdTTSGetSpeechSampleRate(path)
            else -> 0L
        }

        override fun engineInit(
            packageName: String, textPath: ByteArray, speechPath: ByteArray,
            extPath: ByteArray?, licencePath: ByteArray, authorize: String, handleOut: LongArray
        ): ETtsError? = when (impl) {
            is EmbeddedSynthesizerEngine -> impl.bdTTSEngineInit(packageName, textPath, speechPath, extPath, licencePath, authorize, handleOut)
            is EmbeddedSynthesizerEnginm -> impl.bdTTSEngineInit(packageName, textPath, speechPath, extPath, licencePath, authorize, handleOut)
            is EmbeddedSynthesizerEnginf -> impl.bdTTSEngineInit(packageName, textPath, speechPath, extPath, licencePath, authorize, handleOut)
            else -> null
        }

        override fun engineUninit(handle: Long) {
            when (impl) {
                is EmbeddedSynthesizerEngine -> impl.bdTTSEngineUninit(handle)
                is EmbeddedSynthesizerEnginm -> impl.bdTTSEngineUninit(handle)
                is EmbeddedSynthesizerEnginf -> impl.bdTTSEngineUninit(handle)
            }
        }

        override fun domainDataInit(path: ByteArray, handle: Long): Int = when (impl) {
            is EmbeddedSynthesizerEngine -> impl.bdTTSDomainDataInit(path, handle)
            is EmbeddedSynthesizerEnginm -> impl.bdTTSDomainDataInit(path, handle)
            is EmbeddedSynthesizerEnginf -> impl.bdTTSDomainDataInit(path, handle)
            else -> -1
        }

        override fun domainDataUninit(handle: Long) {
            when (impl) {
                is EmbeddedSynthesizerEngine -> impl.bdTTSDomainDataUninit(handle)
                is EmbeddedSynthesizerEnginm -> impl.bdTTSDomainDataUninit(handle)
                is EmbeddedSynthesizerEnginf -> impl.bdTTSDomainDataUninit(handle)
            }
        }

        override fun setParam(handle: Long, id: Int, value: Long) {
            when (impl) {
                is EmbeddedSynthesizerEngine -> impl.bdTTSSetParam(handle, id, value)
                is EmbeddedSynthesizerEnginm -> impl.bdTTSSetParam(handle, id, value)
                is EmbeddedSynthesizerEnginf -> impl.bdTTSSetParam(handle, id, value)
            }
        }

        override fun setParamFloat(handle: Long, id: Int, value: Float) {
            when (impl) {
                is EmbeddedSynthesizerEngine -> impl.bdTTSSetParamFloat(handle, id, value)
                is EmbeddedSynthesizerEnginm -> impl.bdTTSSetParamFloat(handle, id, value)
                is EmbeddedSynthesizerEnginf -> impl.bdTTSSetParamFloat(handle, id, value)
            }
        }

        override fun setParamString(handle: Long, key: String, value: String) {
            when (impl) {
                is EmbeddedSynthesizerEngine -> impl.bdTTSSetParamString(handle, key, value)
                is EmbeddedSynthesizerEnginm -> impl.bdTTSSetParamString(handle, key, value)
                is EmbeddedSynthesizerEnginf -> impl.bdTTSSetParamString(handle, key, value)
            }
        }

        override fun synthesize(handle: Long, text: ByteArray, length: Int, flag: Int): ETtsError? = when (impl) {
            is EmbeddedSynthesizerEngine -> impl.bdTTSSynthesis(handle, text, length, flag)
            is EmbeddedSynthesizerEnginm -> impl.bdTTSSynthesis(handle, text, length, flag)
            is EmbeddedSynthesizerEnginf -> impl.bdTTSSynthesis(handle, text, length, flag)
            else -> null
        }
    }
}
