package com.multitts.next.engine

import com.multitts.next.engine.offline.BdoTtsClient
import com.multitts.next.model.EngineInfo
import com.multitts.next.model.EngineKind

/**
 * Baidu online TTS (`bdotts`, 百度在线语音合成).
 *
 * Talks to the Baidu SDK WebSocket gateway directly and returns MP3, which the
 * shared online audio pipeline decodes and normalises.
 */
internal object BdoTtsDriver : TtsEngineDriver {

    override val capabilities = DriverCapabilities(
        requiresNetwork = true,
        supportsPitch = true,
        tuningSpeedRange = 0.5f..2f,
        playbackSpeedRange = 0.5f..2f,
        tuningPitchRange = 0.5f..2f
    )

    override fun supports(engine: EngineInfo): Boolean =
        engine.code.equals("bdotts", ignoreCase = true) && engine.kind != EngineKind.OFFLINE_PLUGIN

    override fun synthesize(request: DriverRequest): SynthesisAudio {
        val token = request.cancelToken
        token.throwIfCancelled()
        val mp3 = BdoTtsClient.synthesize(
            speaker = request.speaker,
            text = request.text,
            cancelCheck = token::throwIfCancelled,
            registerCancel = { callback -> token.onCancel(callback) }
        )
        token.throwIfCancelled()
        return SynthesisAudio.Encoded(mp3, SynthesisAudio.Encoding.MP3)
    }
}
