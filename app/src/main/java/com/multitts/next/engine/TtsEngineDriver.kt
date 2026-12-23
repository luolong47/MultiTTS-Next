package com.multitts.next.engine

import com.multitts.next.model.EngineInfo
import com.multitts.next.model.Speaker
import java.io.File

interface TtsEngineDriver {
    val capabilities: DriverCapabilities
    fun supports(engine: EngineInfo): Boolean
    fun unavailableReason(engine: EngineInfo): String? = null
    fun needsNetwork(engine: EngineInfo, speaker: Speaker? = null): Boolean =
        capabilities.requiresNetwork || speaker?.isOnline == true

    fun readiness(engine: EngineInfo, speaker: Speaker? = null, allowDisabled: Boolean = false): DriverReadiness {
        val login = capabilities.requiresLogin || engine.requiresLogin
        val reason = when {
            !engine.enabled && !allowDisabled -> "请先在引擎页启用此引擎"
            login && !engine.isLoggedIn -> "请先登录此引擎"
            else -> unavailableReason(engine)
        }
        return DriverReadiness(reason, reason == null && needsNetwork(engine, speaker), login)
    }
    fun synthesize(request: DriverRequest): SynthesisAudio
}

data class DriverReadiness(val reason: String?, val needsNetwork: Boolean, val requiresLogin: Boolean)

data class DriverCapabilities(
    val requiresNetwork: Boolean,
    val requiresLogin: Boolean = false,
    val supportsPitch: Boolean = true,
    val tuningSpeedRange: ClosedFloatingPointRange<Float> = 0.5f..2.5f,
    val playbackSpeedRange: ClosedFloatingPointRange<Float> = 0.4f..2.5f,
    val tuningPitchRange: ClosedFloatingPointRange<Float> = 0.5f..2f
)

data class DriverRequest(
    val speaker: Speaker,
    val engine: EngineInfo,
    val packRootDir: File?,
    val text: String,
    val cancelToken: DriverCancelToken = DriverCancelToken(),
    val logSource: String = "合成",
    val roleName: String? = null
) {
    fun voiceLogLabel(): String = roleName?.let { "角色「$it」→ ${speaker.name}" } ?: speaker.name
}

sealed interface SynthesisAudio {
    enum class Encoding(val extension: String) {
        MP3("mp3"), WAV("wav"), OGG("ogg")
    }

    data class Encoded(val bytes: ByteArray, val format: Encoding) : SynthesisAudio

    data class Pcm16(
        val bytes: ByteArray,
        val sampleRate: Int,
        val channelCount: Int
    ) : SynthesisAudio {
        init {
            require(isSupportedPcm16Format(sampleRate, channelCount)) { "无效的 PCM 音频格式" }
            require(bytes.size % (channelCount * 2) == 0)
            require(bytes.size <= DecodeBudget.MAX_PCM_BYTES) { "PCM 音频超过 32 MiB 上限" }
        }
    }
}

class DriverRegistry(private vararg val drivers: TtsEngineDriver) {
    fun find(engine: EngineInfo): TtsEngineDriver? = drivers.firstOrNull { it.supports(engine) }
}
