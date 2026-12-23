package com.multitts.next.data

import android.content.Context
import android.util.Log
import com.multitts.next.engine.AudioPreviewPlayer
import com.multitts.next.engine.PcmPipeline
import com.multitts.next.engine.DriverCancelToken
import com.multitts.next.engine.RuntimeLog
import com.multitts.next.engine.SynthesisAudio
import com.multitts.next.engine.TtsRuntimeHub
import com.multitts.next.model.Speaker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.EmptyCoroutineContext

internal const val DEFAULT_PREVIEW_TEXT = "你好，这是 MultiTTS Next 的语音试听。"

internal class PreviewPlayer(
    private val scope: CoroutineScope,
    private val currentSnapshot: () -> TtsRuntimeHub.RuntimeSnapshot?,
    private val loadSnapshot: () -> TtsRuntimeHub.RuntimeSnapshot,
    private val notify: (String) -> Unit,
    private val playAudio: suspend (SynthesisAudio, onComplete: () -> Unit, onError: (Exception) -> Unit) -> Unit,
    private val stopAudio: () -> Unit,
    private val synthesizePreview: (TtsRuntimeHub.PlaybackPlan, DriverCancelToken) -> SynthesisAudio,
    private val synthesizeRehearsal: (TtsRuntimeHub.SynthesisChunk, Boolean, DriverCancelToken) -> SynthesisAudio
) {
    data class State(
        val synthesizingSpeakerId: String? = null,
        val playingSpeakerId: String? = null,
        val combinationActive: Boolean = false,
        val combinationMessage: String? = null
    )

    data class RehearsalPlayback(val playing: Boolean = false, val error: String? = null)

    private val _uiState = MutableStateFlow(State())
    val state = _uiState.asStateFlow()
    private val rehearsalPlayback = MutableStateFlow(RehearsalPlayback())
    val rehearsal = rehearsalPlayback.asStateFlow()
    private val previewCache = PreviewCache()
    private var previewJob: Job? = null
    private var previewToken: DriverCancelToken? = null
    private var rehearsalToken: DriverCancelToken? = null

    fun retainCurrentPacks(speakers: List<Speaker>, previous: List<Speaker>) {
        val activeId = state.value.playingSpeakerId ?: state.value.synthesizingSpeakerId
        if (activeId != null &&
            speakers.firstOrNull { it.id == activeId }?.packRevision != previous.firstOrNull { it.id == activeId }?.packRevision
        ) stopPreview()
        previewCache.retainCurrentPacks(speakers.associate { it.packId to it.packRevision })
    }

    fun invalidateEngine(packId: String, code: String) = previewCache.invalidateEngine(packId, code)

    fun togglePreview(speaker: Speaker, customText: String = DEFAULT_PREVIEW_TEXT) {
        val state = _uiState.value
        val alreadyPlaying = !state.combinationActive &&
            (state.playingSpeakerId == speaker.id || state.synthesizingSpeakerId == speaker.id)
        stopPreview()
        if (alreadyPlaying) return
        playPreview(speaker, customText, combination = false) { runtime, token ->
            TtsRuntimeHub.previewSentences(runtime, speaker, customText, token::throwIfCancelled)
        }
    }

    fun toggleCombinedReplacePreview(speaker: Speaker?, convertedText: String) {
        val state = _uiState.value
        if (state.combinationActive) {
            stopPreview()
            return
        }
        if (speaker == null) {
            _uiState.update { it.copy(combinationMessage = "请选择旁白音色，再试听") }
            return
        }
        stopPreview()
        playPreview(speaker, convertedText, combination = true) { runtime, _ ->
            TtsRuntimeHub.convertedTextSentences(convertedText, runtime.maxSentenceLength)
        }
    }

    fun closeCombinedReplacePreview() {
        if (_uiState.value.combinationActive) stopPreview()
        _uiState.update { it.copy(combinationMessage = null) }
    }

    private fun playPreview(
        speaker: Speaker,
        customText: String,
        combination: Boolean,
        prepare: (TtsRuntimeHub.RuntimeSnapshot, DriverCancelToken) -> List<String>
    ) {
        currentSnapshot()?.let { TtsRuntimeHub.inspectDriver(it.chunk(speaker, "").engine).unavailableReason }?.let { reason ->
            reportPreviewFailure(reason, combination)
            return
        }
        val token = DriverCancelToken()
        previewToken = token
        _uiState.update {
            it.copy(synthesizingSpeakerId = speaker.id, playingSpeakerId = null,
                combinationActive = combination, combinationMessage = null)
        }
        previewJob = scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val runtime = loadSnapshot()
                    val sentences = prepare(runtime, token)
                    if (sentences.isEmpty()) return@withContext null
                    val current = runtime.speakers.firstOrNull { it.id == speaker.id }
                    check(current?.packRevision == speaker.packRevision) { "语音包已变更，请重新选择声线" }
                    val chunks = sentences.map { runtime.chunk(speaker, it) }
                    val engine = chunks.first().engine
                    TtsRuntimeHub.inspectDriver(engine).unavailableReason?.let { error(it) }
                    val key = PreviewCache.Key.from(speaker, engine, sentences, runtime.silenceTrimEnabled)
                    val cached = previewCache[key]
                    if (cached != null) {
                        Log.d("PreviewCache", "Hit ${speaker.id}")
                        val length = sentences.sumOf { it.length }
                        RuntimeLog.append("INFO", "Synthesize", "试听缓存 ${speaker.name}，语速 ${speaker.speed}x，字数=$length")
                        return@withContext Triple(key, cached, true)
                    }
                    Log.d("PreviewCache", "Miss ${speaker.id}")
                    val audio = synthesizePreview(TtsRuntimeHub.PlaybackPlan(chunks, runtime.silenceTrimEnabled), token)
                    Triple(key, audio, false)
                }
                if (previewToken !== token) return@launch
                if (result == null) {
                    val message = "没有可朗读的内容"
                    RuntimeLog.append("INFO", "Synthesize", "${speaker.name}: $message")
                    reportPreviewFailure(message, combination)
                    return@launch
                }
                val (key, audio, fromCache) = result
                _uiState.update { it.copy(synthesizingSpeakerId = null, playingSpeakerId = speaker.id) }
                playAudio(
                    audio,
                    {
                        if (previewToken === token) {
                            val snapshot = currentSnapshot()
                            val current = snapshot?.speakers?.firstOrNull { it.id == speaker.id }
                            val currentConfig = snapshot?.let {
                                TtsRuntimeHub.engineFor(speaker, it.engines, it.packEngines)?.configJson
                            }
                            if (!fromCache && current?.packRevision == speaker.packRevision &&
                                key.matchesEngineConfig(currentConfig)) previewCache.put(key, audio)
                            previewToken = null
                            _uiState.update { it.copy(playingSpeakerId = null, combinationActive = false) }
                        }
                    },
                    { error ->
                        if (previewToken === token) {
                            if (fromCache) previewCache.remove(key)
                            RuntimeLog.failure("Player", "试听播放失败", error, includeErrorDetails = false)
                            reportPreviewFailure("播放失败：${error.message ?: "播放异常"}", combination)
                        }
                    }
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (previewToken !== token) return@launch
                val msg = e.message ?: "合成失败"
                if (e !is TtsRuntimeHub.NetworkUnavailableException) {
                    RuntimeLog.failure("Synthesize", "试听合成失败", e,
                        "${speaker.name}，字数=${customText.length}", includeErrorDetails = false)
                }
                reportPreviewFailure("试听失败：$msg", combination)
            }
        }
    }

    private fun reportPreviewFailure(message: String, combination: Boolean) {
        previewToken = null
        _uiState.update {
            it.copy(
                synthesizingSpeakerId = null,
                playingSpeakerId = null,
                combinationActive = false,
                combinationMessage = if (combination) message else it.combinationMessage
            )
        }
        if (!combination) notify(message)
    }

    fun stopPreview() {
        val token = previewToken
        previewToken = null
        if (rehearsalToken != null) {
            rehearsalToken = null
            rehearsalPlayback.value = RehearsalPlayback()
        }
        previewJob?.cancel()
        // Closing a network connection can interact with its active I/O.
        token?.cancel { disconnect -> Dispatchers.IO.dispatch(EmptyCoroutineContext, Runnable(disconnect)) }
        stopAudio()
        _uiState.update { it.copy(playingSpeakerId = null, synthesizingSpeakerId = null, combinationActive = false) }
    }

    fun stopRehearsal() {
        if (rehearsalToken != null) stopPreview()
    }

    fun playRehearsal(plan: TtsRuntimeHub.PlaybackPlan) {
        stopPreview()
        val token = DriverCancelToken()
        previewToken = token
        rehearsalToken = token
        rehearsalPlayback.value = RehearsalPlayback(playing = true)
        previewJob = scope.launch {
            try {
                for (chunk in plan.chunks) {
                    val audio = withContext(Dispatchers.IO) {
                        val current = loadSnapshot()
                        val voice = current.speakers.firstOrNull { it.id == chunk.speaker.id }
                        check(voice != null && voice.packRevision == chunk.speaker.packRevision &&
                            TtsRuntimeHub.engineFor(voice, current.engines, current.packEngines) == chunk.engine) {
                            "声线配置已变更，请重新试听"
                        }
                        synthesizeRehearsal(chunk, plan.silenceTrimEnabled, token)
                    }
                    val finished = CompletableDeferred<Unit>()
                    playAudio(audio, { finished.complete(Unit) }, { finished.completeExceptionally(it) })
                    finished.await()
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                RuntimeLog.failure("Player", "演练台试听失败", error, includeErrorDetails = false)
                if (rehearsalToken === token) {
                    rehearsalPlayback.value = RehearsalPlayback(error = "试听失败：${error.message ?: "播放异常"}")
                }
            } finally {
                if (rehearsalToken === token) {
                    rehearsalToken = null
                    previewToken = null
                    rehearsalPlayback.update { it.copy(playing = false) }
                }
            }
        }
    }

    companion object {
        internal fun rehearsalAudio(
            cacheDir: java.io.File, audio: SynthesisAudio, chunk: TtsRuntimeHub.SynthesisChunk,
            trim: Boolean, token: DriverCancelToken
        ): SynthesisAudio = if (!trim && chunk.trailingPauseMs == 0) audio else PcmPipeline.forPlayback(
            cacheDir, audio, trim, token, trailingPauseMs = chunk.trailingPauseMs
        )

        fun create(context: Context, scope: CoroutineScope, notify: (String) -> Unit): PreviewPlayer {
            val audio = AudioPreviewPlayer(context)
            return PreviewPlayer(
                scope, TtsRuntimeHub::currentRuntimeSnapshot, TtsRuntimeHub::resolveRuntimeSnapshot, notify,
                { value, onComplete, onError -> audio.playAudio(value, onComplete, onError) }, audio::stop,
                synthesizePreview = { plan, token ->
                    if (plan.chunks.size == 1 && !plan.silenceTrimEnabled && plan.chunks.single().trailingPauseMs == 0) {
                        TtsRuntimeHub.synthesizeChunk(plan.chunks.single(), token, "试听")
                    } else {
                        SynthesisAudio.Encoded(
                            TtsRuntimeHub.synthesizePlanToWav(context, plan, token, "试听"), SynthesisAudio.Encoding.WAV
                        )
                    }
                },
                synthesizeRehearsal = { chunk, trim, token ->
                    val output = TtsRuntimeHub.synthesizeChunk(chunk, token, "演练台试听")
                    rehearsalAudio(context.cacheDir, output, chunk, trim, token)
                }
            )
        }
    }
}
