package com.multitts.next.data

import android.content.Context
import com.multitts.next.data.storage.PersistedSnapshot
import com.multitts.next.data.storage.VoiceStore
import com.multitts.next.engine.AudioPreviewPlayer
import com.multitts.next.engine.CloudAiDriver
import com.multitts.next.engine.CloudEngineDraft
import com.multitts.next.engine.CloudPreset
import com.multitts.next.engine.CloudVoice
import com.multitts.next.engine.DriverCancelToken
import com.multitts.next.engine.HttpEngineDraft
import com.multitts.next.engine.RuntimeLog
import com.multitts.next.engine.TtsRuntimeHub
import com.multitts.next.model.EngineKey
import com.multitts.next.model.EngineKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal class EngineEditorController(
    private val context: Context,
    private val store: VoiceStore,
    private val scope: CoroutineScope,
    private val preview: PreviewPlayer,
    private val notify: (String) -> Unit
) {
    private val _engineEditor = MutableStateFlow<EngineEditor?>(null)
    val state = _engineEditor.asStateFlow()

    fun retainIfInstalled(snapshot: PersistedSnapshot) {
        _engineEditor.update { it?.retainIfInstalled(snapshot.packs, snapshot.packEngines) }
    }

    internal fun openHttpEditor(packId: String, code: String) {
        val engine = store.state.value?.packEngines.orEmpty()[EngineKey(packId, code)]?.takeIf { it.kind == EngineKind.HTTP_PLUGIN } ?: return
        val draft = runCatching { HttpEngineDraft.from(engine) }.getOrElse {
            notify("请求模板配置无效")
            return
        }
        _engineEditor.value = EngineEditor.Http(packId, code, draft)
    }

    internal fun openCloudEditor(packId: String?) {
        val state = store.state.value
        val draft = if (packId == null) CloudPreset.OPENAI.draft() else {
            val loaded = state ?: return
            val engine = loaded.packEngines[EngineKey(packId, "cloud_$packId")] ?: return
            runCatching { CloudEngineDraft.from(engine, loaded.speakers.filter { it.packId == packId }) }.getOrElse {
                notify("云端引擎配置无效")
                return
            }
        }
        _engineEditor.value = EngineEditor.Cloud(packId, draft)
    }

    internal fun editEngine(editor: EngineEditor) {
        _engineEditor.update { current -> if (current?.session === editor.session && !current.saving) editor else current }
    }

    internal fun dismissEngineEditor() {
        _engineEditor.update { it?.takeIf(EngineEditor::saving) }
    }

    internal suspend fun saveHttpEngine(packId: String, code: String, draft: HttpEngineDraft): String? {
        val editor = (_engineEditor.value as? EngineEditor.Http)
            ?.takeIf { it.packId == packId && it.code == code && !it.saving } ?: return "编辑器已关闭"
        return saveEngineEditor(editor.copy(saving = true)) {
            store.saveHttpEngine(packId, code, draft)
            preview.invalidateEngine(packId, code)
        }
    }

    internal suspend fun testHttpEngine(packId: String, code: String, draft: HttpEngineDraft): Result<Long> {
        draft.validate().message?.let { return Result.failure(IllegalArgumentException(it)) }
        return testEngine(code) {
            val snapshot = store.snapshot()
            val speaker = snapshot.speakers.firstOrNull { it.packId == packId && it.group == code }
                ?: error("该语音包没有可试听的声线")
            val engine = snapshot.packEngines[EngineKey(packId, code)]
                ?: error("引擎已移除，请重新选择")
            TtsRuntimeHub.SynthesisChunk(speaker, DEFAULT_PREVIEW_TEXT, draft.applyTo(engine).copy(enabled = true))
        }
    }

    internal suspend fun saveCloudEngine(packId: String?, draft: CloudEngineDraft): String? {
        val editor = (_engineEditor.value as? EngineEditor.Cloud)
            ?.takeIf { it.packId == packId && !it.saving } ?: return "编辑器已关闭"
        return saveEngineEditor(editor.copy(saving = true)) { store.saveCloudEngine(packId, draft) }
    }

    private suspend fun saveEngineEditor(editor: EngineEditor, save: suspend () -> Unit): String? {
        _engineEditor.value = editor
        return scope.async {
            val error = try {
                save()
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: IllegalArgumentException) {
                if (editor is EngineEditor.Cloud) {
                    com.multitts.next.engine.redactCloudText(e.message ?: "云端引擎配置无效", editor.draft.keys)
                } else "保存请求模板失败，请检查配置"
            } catch (_: Exception) {
                "保存引擎失败，请重试"
            }
            _engineEditor.update { current ->
                when {
                    current !== editor -> current
                    error == null -> null
                    editor is EngineEditor.Http -> editor.copy(saving = false)
                    editor is EngineEditor.Cloud -> editor.copy(saving = false)
                    else -> current
                }
            }
            error
        }.await()
    }

    internal suspend fun testCloudEngine(packId: String?, draft: CloudEngineDraft): Result<Long> {
        draft.validationError()?.let { return Result.failure(IllegalArgumentException(it)) }
        val code = if (packId == null) "cloud_draft" else "cloud_$packId"
        return testEngine(code, sensitive = true) {
            val engine = draft.toEngine(code)
            val speaker = draft.voices.first().toSpeaker(packId.orEmpty(), engine)
            TtsRuntimeHub.SynthesisChunk(speaker, DEFAULT_PREVIEW_TEXT, engine)
        }
    }

    internal suspend fun discoverCloudVoices(draft: CloudEngineDraft): Result<List<CloudVoice>> = try {
        draft.connectionError()?.let { throw IllegalArgumentException(it) }
        Result.success(runEngineRequest { token -> CloudAiDriver.discover(draft, token) })
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    private suspend fun testEngine(
        code: String,
        sensitive: Boolean = false,
        makeChunk: suspend () -> TtsRuntimeHub.SynthesisChunk
    ): Result<Long> {
        preview.stopPreview()
        val playback = AudioPreviewPlayer(context)
        suspend fun playVerifiedAudio(): Long {
            val (audio, elapsed) = runEngineRequest { token ->
                val chunk = makeChunk()
                val start = System.nanoTime()
                val result = TtsRuntimeHub.synthesizeChunk(chunk, token, "配置测试", test = true)
                result to (System.nanoTime() - start) / 1_000_000
            }
            val completed = CompletableDeferred<Unit>()
            playback.playAudio(audio, { completed.complete(Unit) }, {
                val error = if (sensitive) IllegalStateException("云端试听音频播放失败")
                    else IllegalStateException("无法播放上游音频，请检查返回格式", it)
                completed.completeExceptionally(error)
            })
            completed.await()
            return elapsed
        }
        return try {
            Result.success(playVerifiedAudio())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!sensitive) RuntimeLog.failure("Engine", "配置试听失败", e, code, reason = e.message)
            Result.failure(e)
        } finally {
            playback.stop()
        }
    }

    private suspend fun <T> runEngineRequest(block: suspend (DriverCancelToken) -> T): T = coroutineScope {
        suspendCancellableCoroutine { continuation ->
            val token = DriverCancelToken()
            continuation.invokeOnCancellation {
                token.cancel { disconnect -> Dispatchers.IO.dispatch(EmptyCoroutineContext, Runnable(disconnect)) }
            }
            launch(Dispatchers.IO) {
                try {
                    continuation.resume(block(token))
                } catch (e: Exception) {
                    continuation.resumeWithException(e)
                }
            }
        }
    }

}
