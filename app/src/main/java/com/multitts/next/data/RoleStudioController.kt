package com.multitts.next.data

import com.multitts.next.data.storage.RoleRepository
import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import com.multitts.next.data.storage.VoiceStore
import com.multitts.next.data.storage.toRehearsalRuntimeSnapshot
import com.multitts.next.data.storage.toRuntimeSnapshot
import com.multitts.next.engine.BookTextException
import com.multitts.next.engine.DriverCancelToken
import com.multitts.next.engine.LegacyRoleAndPoolTranslator
import com.multitts.next.engine.RoleAiAnalyzer
import com.multitts.next.engine.RoleAiConfig
import com.multitts.next.engine.RoleAiException
import com.multitts.next.engine.RuntimeLog
import com.multitts.next.engine.SpeakerExtractor
import com.multitts.next.engine.TtsRuntimeHub
import com.multitts.next.engine.hasOnlineNetwork
import com.multitts.next.model.RoleGender
import com.multitts.next.model.RoleProfile
import com.multitts.next.model.RoleRule
import com.multitts.next.model.VoicePoolGroup
import com.multitts.next.data.StudioFileJobs.Kind
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.CharacterCodingException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

internal sealed interface RoleStudioDialog {
    data object Profiles : RoleStudioDialog
    data class ProfileName(val id: String? = null, val name: String = "") : RoleStudioDialog
    data class PoolName(val id: String, val name: String) : RoleStudioDialog
    data class PoolEditor(val pool: VoicePoolGroup) : RoleStudioDialog
    data class RoleEditor(
        val rule: RoleRule,
        val aliases: String = rule.aliases.joinToString("\n"),
        val picker: BindingPicker? = null,
        val tuningExpanded: Boolean = false,
        val discoveredName: String? = null
    ) : RoleStudioDialog
    data class Delete(val kind: Kind, val id: String, val name: String) : RoleStudioDialog {
        enum class Kind { PROFILE, ROLE, POOL }
    }
    data class Extract(
        val profile: RoleProfile,
        val text: String = "",
        val textTruncated: Boolean = false,
        val fullTextScanned: Boolean = false,
        val candidates: List<ExtractedCandidate>? = null,
        val truncated: Boolean = false,
        val pools: Map<RoleGender, String> = emptyMap(),
        val mode: RoleExtractMode = RoleExtractMode.LOCAL,
        val aiConfig: RoleAiConfig = RoleAiConfig(),
        val aiConfigExpanded: Boolean = true,
        val aiKeyVisible: Boolean = false,
        val aiProgress: RoleAiAnalyzer.Progress? = null,
        val aiSkipped: Int = 0
    ) : RoleStudioDialog
    data class Rehearsal(val text: String) : RoleStudioDialog
    data class FileProgress(val title: String) : RoleStudioDialog
    data class Summary(val title: String, val lines: List<String>) : RoleStudioDialog
}

internal enum class BindingPicker { VOICE, POOL }
internal enum class RoleExtractMode { LOCAL, AI }

internal data class ExtractedCandidate(
    val name: String,
    val count: Int,
    val gender: RoleGender = RoleGender.UNKNOWN,
    val selected: Boolean = true,
    val aliases: List<String> = emptyList(),
    val aliasesDraft: String? = null,
    val note: String = ""
) {
    fun editedAliases() = aliasesDraft?.split(',', '，') ?: aliases
}

internal data class StudioDialogState(
    val dialog: RoleStudioDialog? = null,
    val busy: Boolean = false,
    val error: String? = null,
    val cancelFileAction: Boolean = false,
    val analyzing: Boolean = false,
    val aiProgress: RoleAiAnalyzer.Progress? = null
)

internal data class StudioRehearsalState(
    val text: String? = null,
    val runtime: TtsRuntimeHub.RuntimeSnapshot? = null,
    val lines: List<TtsRuntimeHub.RehearsalLine> = emptyList(),
    val error: String? = null,
    val playing: Boolean = false
)

internal class RoleStudioController(
    private val context: Context,
    private val store: VoiceStore,
    private val scope: CoroutineScope,
    private val notify: (String) -> Unit,
    private val previewPlayer: PreviewPlayer
) {
    private val form = MutableStateFlow(StudioDialogState())
    val state = form.asStateFlow()
    val discoveredRoles = store.roleDiscovery.pending
    private val rehearsalState = MutableStateFlow(StudioRehearsalState())
    val rehearsal = rehearsalState.asStateFlow()
    private var saveTextJob: Job? = null
    private var textToSave: String? = null
    private var importProfileId: String? = null
    private var exportProfileId: String? = null
    private var pickingPoolImport = false
    private var pickingPoolExport = false
    private var rolePreviewJob: Job? = null
    private val fileJobs = StudioFileJobs(scope)
    private val roleAiAnalyzer = RoleAiAnalyzer { hasOnlineNetwork(context) }

    init {
        scope.launch {
            previewPlayer.rehearsal.collect { playback ->
                if (playback.error != null && form.value.dialog !is RoleStudioDialog.Rehearsal) notify(playback.error)
                rehearsalState.update {
                    it.copy(playing = playback.playing, error = if (playback.playing) null else playback.error ?: it.error)
                }
            }
        }
        val rehearsalText = form.map { (it.dialog as? RoleStudioDialog.Rehearsal)?.text }.distinctUntilChanged()
        val runtime = store.state.map { it?.toRehearsalRuntimeSnapshot() }.distinctUntilChanged()
        scope.launch {
            combine(rehearsalText, runtime, ::Pair).collectLatest { (text, snapshot) ->
                if (text == null || snapshot == null) {
                    rehearsalState.value = StudioRehearsalState()
                    return@collectLatest
                }
                rehearsalState.update { it.copy(text = null, runtime = null, error = null) }
                delay(150)
                try {
                    val lines = withContext(Dispatchers.Default) {
                        val coroutine = currentCoroutineContext()
                        TtsRuntimeHub.previewRehearsal(snapshot, text, coroutine::ensureActive)
                    }
                    rehearsalState.update { it.copy(text = text, runtime = snapshot, lines = lines, error = null) }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    rehearsalState.update { it.copy(text = text, runtime = snapshot, lines = emptyList(),
                        error = error.message ?: "分轨失败") }
                }
            }
        }
    }

    fun open(dialog: RoleStudioDialog) {
        if (!form.value.busy) form.value = StudioDialogState(dialog)
    }

    fun dismiss() {
        if (form.value.cancelFileAction) {
            fileJobs.cancelAll()
            form.value = StudioDialogState()
            return
        }
        if (form.value.busy) return
        if (form.value.dialog is RoleStudioDialog.Rehearsal) {
            previewPlayer.stopRehearsal()
            persistRehearsalText(flush = true)
        }
        form.value = StudioDialogState()
    }

    fun leave() {
        fileJobs.cancelAll()
        rolePreviewJob?.cancel()
        previewPlayer.stopRehearsal()
        persistRehearsalText(flush = true)
        importProfileId = null
        exportProfileId = null
        pickingPoolImport = false
        pickingPoolExport = false
        form.value = StudioDialogState()
    }

    fun dismissEditor() {
        val editor = form.value.dialog as? RoleStudioDialog.RoleEditor
        if (editor?.picker != null) open(editor.copy(picker = null)) else dismiss()
    }

    fun createRole(profileId: String) = open(RoleStudioDialog.RoleEditor(RoleRule("", "", profileId)))

    fun confirmDiscoveredRole(profileId: String, name: String) =
        open(RoleStudioDialog.RoleEditor(RoleRule("", name, profileId), discoveredName = name))

    fun ignoreDiscoveredRoles(profileId: String, names: List<String>) = store.roleDiscovery.ignore(profileId, names)

    fun saveRole(editor: RoleStudioDialog.RoleEditor) = dialogAction("保存角色") {
        store.saveRole(editor.rule.copy(aliases = editor.aliases.split(',', '，', '\r', '\n')), editor.discoveredName)
        null
    }

    fun drawRoleVoice(editor: RoleStudioDialog.RoleEditor, pool: VoicePoolGroup) = dialogAction("抽取声线") {
        val rule = editor.rule
        val voice = store.drawVoice(pool.id, rule.profileId, rule.id.ifBlank { null })
        checkNotNull(voice) { "该声音池没有已启用且可用的声线" }
        editor.copy(rule = rule.copy(speakerId = voice.id, speakerLabel = voice.name, poolId = pool.id), picker = null)
    }

    fun setRoleEnabled(id: String, enabled: Boolean) = action("调整角色状态") {
        val current = store.snapshot().roles.firstOrNull { it.id == id } ?: error("角色已移除")
        store.saveRole(current.copy(enabled = enabled))
    }

    fun redrawRoleVoice(id: String) = action("更换声线") {
        val role = store.redrawRoleVoice(id) ?: error("声音池没有已启用且可用的声线")
        notify("「${role.name}」已绑定 ${role.speakerLabel}")
    }

    fun savePool(pool: VoicePoolGroup) = dialogAction("保存声音池") {
        store.saveVoicePool(pool)
        null
    }

    fun renamePool(id: String, name: String) = dialogAction("重命名声音池") {
        val pool = store.snapshot().voicePools.firstOrNull { it.id == id } ?: error("声音池已移除")
        store.saveVoicePool(pool.copy(name = name))
        null
    }

    fun createDefaultPools() = action("创建默认声音池") {
        val pools = store.createDefaultVoicePools()
        notify(if (pools.isEmpty()) "默认男女声池已存在" else pools.joinToString("，", prefix = "已创建：") {
            "${it.name}（${it.members.size} 条声线）"
        })
    }

    fun saveProfile(editor: RoleStudioDialog.ProfileName) = dialogAction("保存作品档案") {
        val profile = store.saveRoleProfile(editor.name, editor.id)
        if (editor.id == null) store.selectRoleProfile(profile.id)
        RoleStudioDialog.Profiles
    }

    fun selectProfile(id: String) = dialogAction("切换作品档案") {
        store.selectRoleProfile(id)
        null
    }

    fun confirmDelete(dialog: RoleStudioDialog.Delete) = dialogAction("删除") {
        when (dialog.kind) {
            RoleStudioDialog.Delete.Kind.PROFILE -> store.deleteRoleProfile(dialog.id)
            RoleStudioDialog.Delete.Kind.ROLE -> store.deleteRole(dialog.id)
            RoleStudioDialog.Delete.Kind.POOL -> store.deleteVoicePool(dialog.id)
        }
        if (dialog.kind == RoleStudioDialog.Delete.Kind.PROFILE) RoleStudioDialog.Profiles else null
    }

    fun openExtract(profile: RoleProfile) {
        val editor = RoleStudioDialog.Extract(profile)
        fileAction(Kind.EXTRACT, "读取 AI 模型配置", editor) {
            val config = store.readRoleAiConfig()
            editor.copy(aiConfig = config, aiConfigExpanded = config.validationError() != null)
        }
    }

    fun setExtractMode(editor: RoleStudioDialog.Extract, mode: RoleExtractMode) = open(
        editor.copy(mode = mode, candidates = null, truncated = false, fullTextScanned = false,
            aiProgress = null, aiSkipped = 0, aiKeyVisible = false)
    )

    fun editExtractText(editor: RoleStudioDialog.Extract, text: String) = open(editor.copy(
        text = text.take(SpeakerExtractor.MAX_CHARS).trimEnd(Char::isHighSurrogate),
        textTruncated = text.length > SpeakerExtractor.MAX_CHARS, candidates = null, truncated = false,
        fullTextScanned = false, aiProgress = null, aiSkipped = 0
    ))

    fun editRoleAiConfig(editor: RoleStudioDialog.Extract, config: RoleAiConfig) {
        if (form.value.busy) return
        val error = config.sizeError()
        if (error != null) form.update { it.copy(error = error) }
        else open(editor.copy(aiConfig = config))
    }

    fun saveRoleAiConfig(editor: RoleStudioDialog.Extract) = fileAction(Kind.EXTRACT, "保存 AI 模型配置", editor) {
        editor.aiConfig.validationError()?.let { throw RoleAiException(it) }
        store.saveRoleAiConfig(editor.aiConfig)
        editor.copy(aiConfigExpanded = false, aiKeyVisible = false)
    }

    fun extractText(editor: RoleStudioDialog.Extract) {
        if (editor.mode == RoleExtractMode.LOCAL) {
            fileAction(Kind.EXTRACT, "提取角色", editor) { extractLocally(editor) }
            return
        }
        fileAction(Kind.EXTRACT, "AI 分析", editor, analyzing = true) {
            val names = store.snapshot().roles.asSequence().filter { it.profileId == editor.profile.id }
                .flatMap { (listOf(it.name) + it.aliases).asSequence() }.toSet()
            val result = analyze(editor, names)
            editor.copy(candidates = result.characters.map {
                ExtractedCandidate(it.name, it.count, it.gender, aliases = it.aliases, note = it.note)
            }, truncated = editor.textTruncated, aiProgress = result.progress, aiSkipped = result.skipped)
        }
    }

    fun extractFile(uri: Uri) {
        val editor = form.value.dialog as? RoleStudioDialog.Extract ?: return
        val isLocal = editor.mode == RoleExtractMode.LOCAL
        fileAction(Kind.EXTRACT, if (isLocal) "扫描 TXT / EPUB" else "读取 TXT / EPUB", editor) {
            if (isLocal) {
                val existing = store.snapshot().roles.filter { it.profileId == editor.profile.id }
                suspend fun scan(useGb18030: Boolean) = readFile(uri) {
                    val job = currentCoroutineContext()
                    SpeakerExtractor.extractFile(it, existing, context.cacheDir, useGb18030, job::ensureActive)
                }
                val scanned = try {
                    scan(useGb18030 = false)
                } catch (_: CharacterCodingException) {
                    scan(useGb18030 = true)
                }
                return@fileAction editor.copy(
                    text = scanned.preview.text,
                    textTruncated = scanned.preview.truncated,
                    fullTextScanned = scanned.fullTextScanned,
                    candidates = scanned.result.candidates.map { ExtractedCandidate(it.name, it.count) },
                    truncated = scanned.result.truncated,
                    aiProgress = null,
                    aiSkipped = 0
                )
            }
            val book = readFile(uri) {
                val coroutine = currentCoroutineContext()
                SpeakerExtractor.readBook(it, context.cacheDir, coroutine::ensureActive)
            }
            editor.copy(text = book.text, textTruncated = book.truncated, candidates = null,
                truncated = false, fullTextScanned = false, aiProgress = null, aiSkipped = 0)
        }
    }

    private suspend fun extractLocally(editor: RoleStudioDialog.Extract): RoleStudioDialog.Extract {
        val result = store.extractSpeakers(editor.text, editor.profile.id)
        return editor.copy(candidates = result.candidates.map { ExtractedCandidate(it.name, it.count) },
            truncated = editor.textTruncated || result.truncated)
    }

    private suspend fun analyze(editor: RoleStudioDialog.Extract, names: Set<String>): RoleAiAnalyzer.Result =
        suspendCancellableCoroutine { continuation ->
            val token = DriverCancelToken()
            val worker = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
                val result = runCatching {
                    roleAiAnalyzer.analyze(editor.aiConfig, editor.text, names, token) { progress ->
                        form.update { current ->
                            if (current.dialog === editor && current.analyzing && !token.isCancelled) {
                                current.copy(aiProgress = progress)
                            } else current
                        }
                    }
                }
                continuation.resumeWith(result)
            }
            continuation.invokeOnCancellation {
                token.cancel()
                worker.cancel()
            }
            worker.start()
        }

    fun addExtracted(editor: RoleStudioDialog.Extract) = dialogAction("加入角色", privateInput = true) {
        val added = store.addExtractedRoles(editor.profile.id, editor.candidates.orEmpty()
            .filter { it.selected }.map { RoleRepository.ExtractedRole(it.name, it.gender, it.editedAliases()) }, editor.pools)
        notify("已新增 ${added.added.size} 个角色，绑定声线 ${added.added.count { it.speakerId != null }} 个，跳过 ${added.skipped} 个")
        null
    }

    fun openRehearsal() {
        val text = textToSave ?: store.state.value?.settings?.roleRehearsalText ?: return
        previewPlayer.stopRehearsal()
        open(RoleStudioDialog.Rehearsal(text))
    }

    fun editRehearsal(text: String) {
        val value = text.take(4000)
        previewPlayer.stopRehearsal()
        form.value = StudioDialogState(RoleStudioDialog.Rehearsal(value))
        textToSave = value
        persistRehearsalText(flush = false)
    }

    private fun persistRehearsalText(flush: Boolean) {
        val text = textToSave ?: return
        saveTextJob?.cancel()
        saveTextJob = scope.launch {
            if (!flush) delay(150)
            try {
                store.saveRoleRehearsalText(text)
                if (textToSave == text) textToSave = null
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                notify("保存演练文本失败：${error.message ?: "未知错误"}")
            }
        }
    }

    fun toggleRehearsalPlayback() {
        if (previewPlayer.rehearsal.value.playing) {
            previewPlayer.stopRehearsal()
            return
        }
        val dialog = form.value.dialog as? RoleStudioDialog.Rehearsal ?: return
        val preview = rehearsalState.value
        val current = store.state.value?.toRehearsalRuntimeSnapshot() ?: return
        if (preview.text != dialog.text || preview.runtime != current || preview.lines.isEmpty()) return
        if (preview.lines.any { it.chunk == null }) return
        previewPlayer.playRehearsal(TtsRuntimeHub.rehearsalPlaybackPlan(current, preview.lines))
    }

    fun previewRole(role: RoleRule) {
        rolePreviewJob?.cancel()
        rolePreviewJob = action("试听角色") {
            val runtime = store.snapshot().toRuntimeSnapshot()
            check(TtsRuntimeHub.roleBindingStatus(runtime, role) == TtsRuntimeHub.RoleBindingStatus.AVAILABLE) { "请先绑定可用声线" }
            val testRole = role.copy(name = "试听角色", enabled = true)
            val plan = withContext(Dispatchers.Default) {
                TtsRuntimeHub.buildRehearsalPlan(runtime.copy(roles = listOf(testRole),
                    settings = runtime.settings.copy(currentRoleProfileId = role.profileId)), "“<<试听角色>>${DEFAULT_PREVIEW_TEXT}”")
            }
            check(plan.chunks.isNotEmpty()) { "没有可朗读的内容" }
            previewPlayer.playRehearsal(plan.copy(chunks = plan.chunks.map { it.copy(roleName = role.name) }))
        }
    }

    fun targetRoleImport(profileId: String): Boolean {
        if (form.value.busy || importProfileId != null) return false
        importProfileId = profileId
        return true
    }

    fun targetRoleExport(profileId: String): Boolean {
        if (form.value.busy || exportProfileId != null) return false
        exportProfileId = profileId
        return true
    }

    fun targetPoolImport(): Boolean {
        if (form.value.busy || pickingPoolImport) return false
        pickingPoolImport = true
        return true
    }

    fun targetPoolExport(): Boolean {
        if (form.value.busy || pickingPoolExport) return false
        pickingPoolExport = true
        return true
    }

    fun importRoles(uri: Uri?) {
        val profileId = importProfileId.also { importProfileId = null } ?: return
        if (uri == null) return
        importFile(uri, "角色", false) { store.importLegacyRoles(it, profileId) }
    }

    fun importPools(uri: Uri?) {
        if (!pickingPoolImport) return
        pickingPoolImport = false
        if (uri != null) importFile(uri, "声音池", true, store::importLegacyVoicePools)
    }

    private fun importFile(uri: Uri, label: String, pools: Boolean,
        load: suspend (InputStream) -> LegacyRoleAndPoolTranslator.Summary) = fileAction(Kind.IMPORT, "导入$label") {
        val result = readFile(uri, load)
        RoleStudioDialog.Summary("${label}导入结果", importSummaryLines(label, pools, result))
    }

    fun exportRoles(uri: Uri?) {
        val profileId = exportProfileId.also { exportProfileId = null } ?: return
        if (uri == null) return
        exportFile(uri, "角色") { store.exportLegacyRoles(it, profileId) }
    }

    fun exportPools(uri: Uri?) {
        if (!pickingPoolExport) return
        pickingPoolExport = false
        if (uri != null) exportFile(uri, "声音池") { store.exportLegacyVoicePools(it) }
    }

    private fun exportFile(uri: Uri, label: String, write: suspend (OutputStream) -> Unit) = fileAction(Kind.EXPORT, "导出$label") {
        val signal = CancellationSignal()
        useStudioFile(signal::cancel, {
            checkNotNull(context.contentResolver.openAssetFileDescriptor(uri, "wt", signal)) { "无法写入文件" }
                .createOutputStream()
        }, write)
        currentCoroutineContext().ensureActive()
        notify("已导出$label")
        null
    }

    private suspend fun <T> readFile(uri: Uri, read: suspend (InputStream) -> T): T {
        val signal = CancellationSignal()
        return useStudioFile(signal::cancel, {
            checkNotNull(context.contentResolver.openAssetFileDescriptor(uri, "r", signal)) { "无法打开文件" }
                .createInputStream()
        }, read)
    }

    private fun fileAction(kind: Kind, label: String, editor: RoleStudioDialog.Extract? = null, analyzing: Boolean = false,
        block: suspend () -> RoleStudioDialog?) {
        if (form.value.busy) return
        form.value = StudioDialogState(editor ?: RoleStudioDialog.FileProgress(label), busy = true,
            cancelFileAction = true, analyzing = analyzing)
        fileJobs.start(kind, finished = {
            if (form.value.cancelFileAction) form.value = StudioDialogState(editor)
        }) {
            try {
                val result = block()
                currentCoroutineContext().ensureActive()
                form.value = StudioDialogState(result)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                val message = if (editor == null) failure(label, error) else when (error) {
                    is BookTextException, is RoleAiException -> error.message
                    else -> "${label}失败，请重试"
                }
                if (editor == null && message != null) notify(message)
                form.value = StudioDialogState(editor, error = message)
            }
        }
    }

    private fun dialogAction(label: String, privateInput: Boolean = false, block: suspend () -> RoleStudioDialog?) {
        if (form.value.busy) return
        val pending = form.value.copy(busy = true, error = null)
        form.value = pending
        scope.launch {
            try {
                val result = block()
                if (form.value === pending) form.value = StudioDialogState(result)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val message = if (!privateInput) failure(label, error) else when (error) {
                    is RoleRepository.InvalidExtractedRoles -> error.message ?: "角色资料无效"
                    else -> "${label}失败，请重试"
                }
                if (form.value === pending) {
                    if (pending.dialog == null) notify(message)
                    form.value = pending.copy(busy = false, error = message)
                }
            }
        }
    }

    private fun action(label: String, block: suspend () -> Unit): Job =
        scope.launch {
            try {
                block()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                notify(failure(label, error))
            }
        }

    private fun failure(label: String, error: Exception): String {
        RuntimeLog.failure("RoleStudio", "${label}失败", error)
        return "${label}失败：${error.message ?: "未知错误"}"
    }
}

internal fun importSummaryLines(label: String, pools: Boolean, result: LegacyRoleAndPoolTranslator.Summary): List<String> = buildList {
    add("新增$label ${result.added} 项")
    if (pools) add("新增成员 ${result.addedMembers} 条")
    add("跳过 ${result.skippedCount} 项，未匹配绑定 ${result.unmatchedVoices} 条")
    val reasons = result.skipped + result.unmatched
    for ((reason, count) in reasons) add("$reason · $count")
}
