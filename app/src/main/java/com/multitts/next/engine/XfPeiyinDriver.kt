package com.multitts.next.engine

import com.multitts.next.model.EngineInfo
import com.multitts.next.model.EngineKind

internal object XfPeiyinDriver : TtsEngineDriver {
    override val capabilities = DriverCapabilities(
        requiresNetwork = true,
        supportsPitch = false,
        tuningSpeedRange = 0.5f..3f,
        playbackSpeedRange = 0.4f..5f
    )

    override fun supports(engine: EngineInfo): Boolean =
        engine.code == "xfpeiyin" && engine.kind == EngineKind.ONLINE_PROTOCOL

    override fun synthesize(request: DriverRequest): SynthesisAudio = request.logOnline {
        val token = request.cancelToken
        val deadline = OnlineDeadline(ONLINE_TIMEOUT_MS, token, "讯飞请求超时")
        val speaker = request.speaker
        val audio = XfPeiyinClient.synthesize(speaker, request.text, token, deadline)
        val tuningToken = DriverCancelToken()
        deadline.closeOnStop(tuningToken::cancel) {
            tuneAudio(TtsRuntimeHub.resolveCacheDir(), audio, speaker, tuningToken)
        }
    }

    internal fun tuneAudio(cacheDir: java.io.File, audio: SynthesisAudio, speaker: com.multitts.next.model.Speaker,
        token: DriverCancelToken): SynthesisAudio.Pcm16 {
        val speed = finiteTuning(speaker.speed, capabilities.playbackSpeedRange)
        val gain = finiteTuning(speaker.volume, 0f..2f).coerceAtLeast(1f)
        return PcmPipeline.tuneUpstream(cacheDir, audio, speed, gain, token)
    }
}
