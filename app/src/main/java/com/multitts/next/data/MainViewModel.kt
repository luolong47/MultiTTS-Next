package com.multitts.next.data

import com.multitts.next.model.EngineKey
import com.multitts.next.model.ReplaceRuleDraft
import com.multitts.next.model.AppSettings
import android.app.Application
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.multitts.next.engine.EngineHealthTracker
import com.multitts.next.engine.DriverCancelToken
import com.multitts.next.engine.HttpEngineDraft
import com.multitts.next.engine.CloudAiDriver
import com.multitts.next.engine.CloudEngineDraft
import com.multitts.next.engine.CloudPreset
import com.multitts.next.engine.CloudVoice
import com.multitts.next.data.storage.PersistedSnapshot
import com.multitts.next.data.storage.Setting
import com.multitts.next.data.storage.VoiceStore
import com.multitts.next.engine.LegacyReplacementTranslator
import com.multitts.next.engine.ReplaceProcessor
import com.multitts.next.engine.RuntimeLog
import com.multitts.next.engine.SynthesisAudio
import com.multitts.next.engine.TtsRuntimeHub
import com.multitts.next.model.EngineInfo
import com.multitts.next.model.EngineKind
import com.multitts.next.model.LogEntry
import com.multitts.next.model.ReplaceGroup
import com.multitts.next.model.ReplaceRule
import com.multitts.next.model.RoleProfile
import com.multitts.next.model.RoleRule
import com.multitts.next.model.Speaker
import com.multitts.next.model.VoicePack
import com.multitts.next.model.VoicePoolGroup
import com.multitts.next.service.ForwardForegroundService
import com.multitts.next.service.ForwardHttpServer
import com.multitts.next.service.ForwardServerState
import com.multitts.next.service.MultiTtsService
import com.multitts.next.service.canShowTtsNotifications
import com.multitts.next.model.ThemeMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.SocketTimeoutException
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class VoiceFilter {
    ALL, MALE, FEMALE, MULTI_STYLE
}

enum class StudioTab {
    ROLES, POOLS, REPLACES
}

sealed interface StartupStatus {
    data object Loading : StartupStatus
    data object Ready : StartupStatus
    data class Failed(val message: String, val retrying: Boolean = false) : StartupStatus

    val showSplash: Boolean get() = this == Loading
}

internal suspend fun <T> loadStartupConfiguration(load: suspend () -> T): Result<T> = try {
    Result.success(load())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(e)
}

data class MultiTtsUiState(
    val settings: AppSettings = AppSettings(),
    val speakers: List<Speaker> = emptyList(),
    val engines: List<EngineInfo> = emptyList(),
    val packs: List<VoicePack> = emptyList(),
    val roles: List<RoleRule> = emptyList(),
    val roleProfiles: List<RoleProfile> = listOf(RoleProfile.GLOBAL),
    val voicePools: List<VoicePoolGroup> = emptyList(),
    val replaces: List<ReplaceRule> = emptyList(),
    val replaceGroups: List<ReplaceGroup> = emptyList(),
    val replaceSearch: String = "",
    val replaceImportBusy: Boolean = false,
    val replaceImportPreview: ReplaceImportPreview? = null,
    val replacePreviewActive: Boolean = false,
    val replacePreviewMessage: String? = null,
    val logs: List<LogEntry> = emptyList(),
    val pinnedSpeakerIds: List<String> = emptyList(),
    val unpinnedTopIds: List<String> = emptyList(),
    val synthesizingSpeakerId: String? = null,
    val playingSpeakerId: String? = null,
    val searchQuery: String = "",
    val voiceFilter: VoiceFilter = VoiceFilter.ALL,
    val selectedPackId: String? = null,
    val studioTab: StudioTab = StudioTab.ROLES,
    val forwardRunning: Boolean = false,
    val forwardStarting: Boolean = false,
    val forwardCount: Int = 0,
    val toastEvent: String? = null,
    val startupStatus: StartupStatus = StartupStatus.Loading,
    val packEngines: Map<EngineKey, EngineInfo> = emptyMap(),
    val importBusy: Boolean = false,
    val importConflict: PackImportConflict? = null,
    val importNotice: String? = null
) {
    val currentRoleProfileId get() = settings.currentRoleProfileId
    val replaceEditorTestText get() = settings.replaceEditorTestText
    val narratorSpeakerId get() = settings.narratorSpeakerId
    val dialogueSpeakerId get() = settings.dialogueSpeakerId
    val dialogueSplitEnabled get() = settings.dialogueSplitEnabled
    val filterMonologueAndEmphasis get() = settings.filterMonologueAndEmphasis
    val dialogueMemoryEnabled get() = settings.dialogueMemoryEnabled
    val autoDiscoverRolesEnabled get() = settings.autoDiscoverRolesEnabled
    val autoDiscoverAutoBind get() = settings.autoDiscoverAutoBind
    val autoDiscoverPoolId get() = settings.autoDiscoverPoolId
    val wakeLockEnabled get() = settings.wakeLockEnabled
    val localConfigPriority get() = settings.localConfigPriority
    val notifyKeepAlive get() = settings.notifyKeepAlive
    val maxSentenceLength get() = settings.maxSentenceLength
    val silenceTrimEnabled get() = settings.silenceTrimEnabled
    val themeMode get() = settings.themeMode
    val onboardingHidden get() = settings.onboardingHidden
    val keepUnpinnedOnTop get() = settings.keepUnpinnedOnTop

    val isLoaded: Boolean get() = startupStatus == StartupStatus.Ready

    fun enabledSpeakers(): List<Speaker> {
        val enabledEngines = TtsRuntimeHub.enabledEngineCodes(engines)
        return speakers.filter { it.group in enabledEngines }
    }

    fun driverStatus(speaker: Speaker): TtsRuntimeHub.DriverStatus = TtsRuntimeHub.inspectDriver(
        TtsRuntimeHub.engineFor(speaker, engines, packEngines)
    )

    fun displayedReplaceGroups(): List<ReplaceGroupView> =
        visibleReplaceGroups(replaceGroups, replaces, replaceSearch)

    fun replaceTestNarrator(): Speaker? = speakers.firstOrNull { it.id == narratorSpeakerId }

    fun combinedReplaceText(text: String, checkCancelled: () -> Unit): ReplaceProcessor.Preview {
        val rules = ReplaceProcessor.rulesForPack(replaces, replaceTestNarrator()?.packId, replaceGroups)
        return ReplaceProcessor.combinedText(text, rules, checkCancelled)
    }

    fun replaceDraft(rule: ReplaceRule): ReplaceRuleDraft = ReplaceRuleDraft(
        rule.name, rule.pattern, rule.replacement, rule.isRegex,
        replaceGroups.firstOrNull { it.id == rule.groupId }?.name.orEmpty(), rule.enabled
    )

    fun availableSpeakers(): List<Speaker> = speakers.filter {
        TtsRuntimeHub.isVoiceAvailable(TtsRuntimeHub.engineFor(it, engines, packEngines))
    }
}

data class PackImportConflict(val id: String, val original: VoicePack, val incomingName: String)

internal suspend fun ensureForwardRunning(
    states: StateFlow<ForwardServerState>,
    start: () -> Long,
    persist: suspend (Long) -> Unit,
    onTimeout: (Long) -> Unit
): Boolean = withContext(NonCancellable) {
    val current = states.value
    val generation = if (current.running || current.starting) current.generation else start()
    val ready = withTimeoutOrNull(5_000) {
        states.first { it.generation != generation || !it.starting }
    }
    if (ready == null) onTimeout(generation)
    if (ready?.generation != generation || !ready.running) return@withContext false
    persist(generation)
    states.value.let { it.generation == generation && it.running }
}

class MainViewModel(application: Application, private val savedState: SavedStateHandle) : AndroidViewModel(application) {

    private val store = VoiceStore.get(application)
    private val _uiState = MutableStateFlow(MultiTtsUiState(studioTab = savedState["studioTab"] ?: StudioTab.ROLES))
    val uiState: StateFlow<MultiTtsUiState> = _uiState.asStateFlow()
    private val preview = PreviewPlayer.create(application, viewModelScope, ::showStudioMessage)
    internal val roleStudio = RoleStudioController(application, store, viewModelScope, ::showStudioMessage, preview)
    private val replaceImports = ReplaceImportController(application, store, viewModelScope, ::showStudioMessage)
    internal val engineEditors = EngineEditorController(application, store, viewModelScope, preview, ::showStudioMessage)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    internal val engineCooldowns = TtsRuntimeHub.engineHealth.state.transformLatest { health ->
        do {
            val remaining = health.mapNotNull { (key, value) ->
                val seconds = TtsRuntimeHub.engineHealth.secondsLeft(value)
                if (seconds > 0) key to EngineHealthTracker.Cooldown(seconds, value.reason) else null
            }.toMap()
            emit(remaining)
            if (remaining.isNotEmpty()) delay(1000)
        } while (remaining.isNotEmpty())
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(), emptyMap())

    internal fun resetEngineCooldown(key: EngineKey) = TtsRuntimeHub.engineHealth.reset(key)

    private var startupJob: Job? = null
    init {
        viewModelScope.launch {
            replaceImports.state.collect { importing ->
                _uiState.update { it.copy(replaceImportBusy = importing.busy, replaceImportPreview = importing.preview) }
            }
        }
        viewModelScope.launch {
            preview.state.collect { playback ->
                _uiState.update {
                    it.copy(
                        playingSpeakerId = playback.playingSpeakerId,
                        synthesizingSpeakerId = playback.synthesizingSpeakerId,
                        replacePreviewActive = playback.combinationActive,
                        replacePreviewMessage = playback.combinationMessage
                    )
                }
            }
        }
        viewModelScope.launch {
            RuntimeLog.state.collect { logs -> _uiState.update { it.copy(logs = logs) } }
        }
        viewModelScope.launch {
            store.importState.collect { status ->
                val conflict = (status as? VoiceStore.ImportState.Conflict)?.info
                _uiState.update {
                    it.copy(
                        importBusy = status == VoiceStore.ImportState.Importing,
                        importConflict = conflict?.let { PackImportConflict(it.id, it.original, it.incomingName) },
                        importNotice = (status as? VoiceStore.ImportState.Idle)?.notice
                    )
                }
            }
        }
        loadConfiguration()
        viewModelScope.launch {
            var lastErrorGeneration = 0L
            ForwardHttpServer.stateFlow.collect { srv ->
                val newError = srv.lastError?.takeIf { srv.generation != lastErrorGeneration }
                if (newError != null) lastErrorGeneration = srv.generation
                _uiState.update {
                    it.copy(
                        forwardRunning = srv.running,
                        forwardStarting = srv.starting,
                        forwardCount = srv.handledCount,
                        toastEvent = if (newError != null) "HTTP 转发启动失败：$newError" else it.toastEvent
                    )
                }
            }
        }
    }

    fun retryStartup() {
        val failure = _uiState.value.startupStatus as? StartupStatus.Failed ?: return
        if (startupJob?.isActive == true) return
        _uiState.update { it.copy(startupStatus = failure.copy(retrying = true)) }
        loadConfiguration()
    }

    private fun loadConfiguration() {
        startupJob = viewModelScope.launch {
            val initial = loadStartupConfiguration(store::snapshot).getOrElse { error ->
                val message = "读取本地配置失败：${error.message ?: "未知错误"}"
                RuntimeLog.failure("VoiceStore", "读取本地配置失败", error)
                _uiState.update { it.copy(startupStatus = StartupStatus.Failed(message)) }
                return@launch
            }
            applySnapshot(initial)
            appendLog("INFO", "PackLoader", "已加载声库：${initial.speakers.size} 个发音人")
            appendLog("INFO", "Engine", "已启用 ${initial.engines.count { it.enabled }} 个引擎")
            if (initial.settings.autoStartForward && !ForwardHttpServer.stateFlow.value.running) {
                mutate("启动 HTTP 转发") { ForwardForegroundService.start(getApplication<Application>()) }
            }
            store.state.filterNotNull().collect(::applySnapshot)
        }
    }

    private fun applySnapshot(snap: PersistedSnapshot) {
        engineEditors.retainIfInstalled(snap)
        val current = _uiState.value
        if (!current.isLoaded || current.packs != snap.packs) {
            preview.retainCurrentPacks(snap.speakers, current.speakers)
        }
        _uiState.update {
            it.copy(
                settings = snap.settings,
                speakers = snap.speakers,
                engines = snap.engines,
                packEngines = snap.packEngines,
                packs = snap.packs,
                roles = snap.roles,
                roleProfiles = snap.roleProfiles,
                voicePools = snap.voicePools,
                replaces = snap.replaces,
                replaceGroups = snap.replaceGroups,
                pinnedSpeakerIds = snap.pinnedSpeakerIds,
                unpinnedTopIds = snap.unpinnedTopIds,
                selectedPackId = it.selectedPackId?.takeIf { id ->
                    snap.packs.size > 1 && snap.packs.any { pack -> pack.packId == id }
                },
                startupStatus = StartupStatus.Ready
            )
        }
    }

    override fun onCleared() {
        stopPreview()
        super.onCleared()
    }

    private fun mutate(action: String = "保存配置", block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                reportFailure("VoiceStore", action, e)
            }
        }
    }

    private fun reportFailure(tag: String, action: String, error: Exception) {
        val message = "$action" + "失败：${error.message ?: "未知错误"}"
        RuntimeLog.failure(tag, "${action}失败", error)
        _uiState.update { it.copy(toastEvent = message) }
    }

    private fun appendLog(level: String, tag: String, msg: String) = RuntimeLog.append(level, tag, msg)

    fun consumeToast() {
        _uiState.update { it.copy(toastEvent = null) }
    }

    fun updateSearch(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun updateVoiceFilter(filter: VoiceFilter) {
        _uiState.update { it.copy(voiceFilter = filter) }
    }

    fun resetVoiceFilters() {
        _uiState.update { it.copy(searchQuery = "", voiceFilter = VoiceFilter.ALL, selectedPackId = null) }
    }

    fun selectPackFilter(packId: String?) {
        _uiState.update { state ->
            val next = packId?.takeIf { id ->
                id != state.selectedPackId && state.packs.size > 1 && state.packs.any { it.packId == id }
            }
            state.copy(selectedPackId = next)
        }
    }

    fun setNarrator(speaker: Speaker) = mutate {
        if (!store.toggleDefault(Setting.narrator, speaker.id)) return@mutate showUnavailableAssignment()
        val assigned = store.state.value?.narratorSpeakerId == speaker.id
        appendLog("INFO", "VoiceAssign", if (assigned) "旁白已切换为：${speaker.name}" else "已取消旁白：${speaker.name}")
        _uiState.update {
            val label = if (it.dialogueSplitEnabled) "旁白" else "主声线"
            it.copy(toastEvent = if (assigned) "已设「${speaker.name}」为$label" else "已取消$label")
        }
    }

    fun chooseNarrator(speaker: Speaker) = mutate {
        if (!store.selectNarrator(speaker.id)) showUnavailableAssignment()
    }

    fun setDialogue(speaker: Speaker) = mutate {
        if (!store.toggleDefault(Setting.dialogue, speaker.id)) return@mutate showUnavailableAssignment()
        val assigned = store.state.value?.dialogueSpeakerId == speaker.id
        appendLog("INFO", "VoiceAssign", if (assigned) "对话已切换为：${speaker.name}" else "已取消对话：${speaker.name}")
        _uiState.update {
            it.copy(toastEvent = when {
                !assigned -> "已取消对话声线"
                it.dialogueSplitEnabled -> "已设「${speaker.name}」为对话"
                else -> "已记录对话声线「${speaker.name}」（当前为单声线模式）"
            })
        }
    }

    private fun showUnavailableAssignment() {
        _uiState.update { it.copy(toastEvent = "请先安装对应驱动或插件后再设为旁白/对话") }
    }

    fun clearSelectedVoices() = mutate("清空选中声线") {
        val message = if (store.clearDefaults()) "已清空当前选中的声线" else "当前未选中声线"
        _uiState.update { it.copy(toastEvent = message) }
    }

    fun togglePinned(speaker: Speaker) = mutate {
        store.togglePin(speaker.id)
        val snapshot = store.state.value ?: return@mutate
        val message = when (speaker.id) {
            in snapshot.pinnedSpeakerIds -> "已置顶「${speaker.name}」"
            in snapshot.unpinnedTopIds -> "已取消置顶「${speaker.name}」（暂留置顶区下方）"
            else -> "已取消置顶「${speaker.name}」"
        }
        _uiState.update { it.copy(toastEvent = message) }
        appendLog("INFO", "Pin", message)
    }

    fun deleteSpeakers(ids: List<String>) = mutate("删除声线") {
        val targets = ids.toSet()
        if (targets.isEmpty()) return@mutate
        val active = preview.state.value
        if (active.playingSpeakerId in targets || active.synthesizingSpeakerId in targets) {
            preview.stopPreview()
        }
        val removed = store.deleteSpeakers(targets)
        if (removed == 0) return@mutate
        val message = if (removed == 1) "已删除 1 个声线" else "已删除 $removed 个声线"
        _uiState.update { it.copy(toastEvent = message) }
        appendLog("INFO", "VoiceManage", message)
    }

    fun togglePreview(speaker: Speaker, customText: String = DEFAULT_PREVIEW_TEXT) =
        preview.togglePreview(speaker, customText)

    fun toggleCombinedReplacePreview(convertedText: String) =
        preview.toggleCombinedReplacePreview(_uiState.value.replaceTestNarrator(), convertedText)

    fun closeCombinedReplacePreview() = preview.closeCombinedReplacePreview()
    fun stopPreview() = preview.stopPreview()

    private fun showStudioMessage(message: String) {
        _uiState.update { it.copy(toastEvent = message) }
    }

    fun updateSpeakerTuning(speakerId: String, speed: Float, pitch: Float, volume: Float) = mutate {
        store.updateTuning(speakerId, speed, pitch, volume)
    }

    fun updateSpeakerStyle(speakerId: String, optionCode: String, value: String) = mutate {
        store.updateStyle(speakerId, value, optionCode)
    }

    fun dismissOnboarding() = mutate { store.setSetting(Setting.onboardingHidden, true) }

    fun restartOnboarding() = mutate { store.restartOnboarding() }

    fun useExistingOnboardingVoices() = mutate {
        store.setSettingIf(Setting.onboardingVoicesAdded, true) { store.state.value?.speakers?.isNotEmpty() == true }
    }

    fun markOnboardingReadingOpened() = mutate {
        store.setSettingIf(Setting.onboardingReadingOpened, true) { store.state.value?.speakers?.isNotEmpty() == true }
    }

    fun importZipUri(uri: Uri) {
        store.importZip(uri)
    }

    fun resolveImport(id: String, replace: Boolean?) = store.resolveImport(id, replace)

    fun consumeImportNotice(message: String) = store.consumeImportNotice(message)

    fun uninstallPack(pack: VoicePack) = mutate("卸载语音包") {
        store.uninstall(pack.packId)
        _uiState.update { it.copy(toastEvent = "已卸载「${pack.name}」") }
        appendLog("INFO", "PackLoader", "已卸载「${pack.name}」")
    }

    fun reorderPacks(ids: List<String>) = mutate("排序语音包") {
        store.reorderPacks(ids)
    }

    suspend fun renamePack(packId: String, name: String): String? {
        return try {
            store.renamePack(packId, name)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            RuntimeLog.failure("VoiceStore", "重命名语音包失败", e)
            "重命名失败：${e.message ?: "未知错误"}"
        }
    }

    fun setStudioTab(tab: StudioTab) {
        if (tab != _uiState.value.studioTab) roleStudio.leave()
        savedState["studioTab"] = tab
        _uiState.update { it.copy(studioTab = tab) }
    }

    fun toggleReplaceRule(ruleId: String) = mutate { store.toggleReplace(ruleId) }

    fun deleteReplaceRule(ruleId: String) = mutate { store.deleteReplace(ruleId) }

    fun createReplaceGroup(name: String, enabled: Boolean = true, collapsed: Boolean = false) =
        mutate("新增分组") { store.createReplaceGroup(name, enabled, collapsed) }

    fun updateReplaceGroup(id: String, name: String, enabled: Boolean, collapsed: Boolean) =
        mutate("编辑分组") { store.updateReplaceGroup(id, name, enabled, collapsed) }

    fun deleteReplaceGroup(id: String) = mutate("删除分组") { store.deleteReplaceGroup(id) }

    fun toggleReplaceGroup(id: String) = mutate { store.toggleReplaceGroup(id) }

    fun toggleReplaceGroupCollapsed(id: String) = mutate { store.toggleReplaceGroupCollapsed(id) }

    fun saveReplaceRule(id: String?, draft: ReplaceRuleDraft, testText: String) {
        mutate(if (id == null) "新增替换规则" else "编辑替换规则") {
            store.saveReplace(id, draft)
            store.setSetting(Setting.replaceEditorTestText, testText)
        }
    }

    fun setReplaceSearch(query: String) {
        _uiState.update { it.copy(replaceSearch = query) }
    }

    fun previewReplaceImport(uri: Uri) = replaceImports.previewReplaceImport(uri)
    internal fun confirmReplaceImport(selection: ReplaceImportSelection) = replaceImports.confirmReplaceImport(selection)
    fun dismissReplaceImport() = replaceImports.dismissReplaceImport()
    fun exportReplaces(uri: Uri) = replaceImports.exportReplaces(uri)

    fun toggleEngineEnabled(engineCode: String) = mutate { store.toggleEngine(engineCode) }

    fun toggleForwardService() = mutate {
        val current = ForwardHttpServer.stateFlow.value
        if (current.starting) return@mutate
        if (current.running) {
            withContext(NonCancellable) {
                ForwardForegroundService.stop(getApplication())
                store.setSetting(Setting.autoStartForward, false)
            }
        } else {
            startForwardForReading()
        }
    }

    suspend fun startForwardForReading(): Boolean {
        return try {
            ensureForwardRunning(
                states = ForwardHttpServer.stateFlow,
                start = { ForwardForegroundService.start(getApplication()) },
                persist = { generation ->
                    store.setSettingIf(Setting.autoStartForward, true) {
                        ForwardHttpServer.stateFlow.value.let { it.generation == generation && it.running }
                    }
                },
                onTimeout = { generation ->
                    if (ForwardHttpServer.reportStartupFailure(
                            generation, "HTTP 转发启动失败", SocketTimeoutException("等待 HTTP 转发就绪超时")
                        )
                    ) {
                        ForwardForegroundService.stop(getApplication())
                    }
                }
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            reportFailure("ForwardSvc", "启动 HTTP 转发", e)
            false
        }
    }

    fun toggleDialogueSplit() = mutate {
        val next = store.toggleSetting(Setting.split, true, invalidateRouting = true)
        appendLog("INFO", "Pipeline", if (next) "已开启对话与旁白分轨（多声线模式）" else "已关闭分轨（单声线模式）")
    }

    fun toggleMonologueFilter() = mutate {
        store.toggleSetting(Setting.filterMonologueAndEmphasis, true, invalidateRouting = true)
    }

    fun toggleDialogueMemory() = mutate {
        store.toggleSetting(Setting.dialogueMemoryEnabled, true, invalidateRouting = true)
    }

    fun toggleAutoDiscoverRoles() = mutate { store.toggleSetting(Setting.autoDiscoverRolesEnabled, false) }

    fun toggleAutoDiscoverAutoBind() = mutate { store.toggleSetting(Setting.autoDiscoverAutoBind, false) }

    fun selectAutoDiscoverPool(id: String) = mutate { store.setSetting(Setting.autoDiscoverPoolId, id) }

    fun toggleKeepUnpinnedOnTop() = mutate { store.toggleKeepUnpinnedOnTop() }

    fun updateMaxSentenceLength(length: Int) = mutate {
        store.setSetting(Setting.sentenceLength, length.coerceIn(ReplaceProcessor.sentenceLengthRange))
    }

    fun toggleSilenceTrim() = mutate { store.toggleSetting(Setting.silence, false) }

    fun toggleWakeLock() = mutate {
        if (!store.toggleSetting(Setting.wakeLock, true)) {
            MultiTtsService.releaseWakeLock()
            ForwardHttpServer.releaseWakeLock()
        }
    }

    fun toggleLocalConfigPriority() = mutate { store.toggleSetting(Setting.localPriority, false) }

    fun setNotifyKeepAlive(enabled: Boolean) = mutate {
        val allowed = enabled && canShowTtsNotifications(getApplication())
        store.setSetting(Setting.notify, allowed)
        if (!allowed) MultiTtsService.stopKeepAliveNotification()
    }

    fun setThemeMode(mode: ThemeMode) = mutate { store.setSetting(Setting.theme, mode.name) }

    fun clearLogs() = RuntimeLog.clear()

    fun filteredSpeakers(state: MultiTtsUiState, enabledSpeakers: List<Speaker>): List<Speaker> {
        // 三段式顺序：活跃置顶区 -> 取消置顶暂留区 -> 普通声线区
        val combinedTop = state.pinnedSpeakerIds + state.unpinnedTopIds
        val topOrder = combinedTop.withIndex().associate { it.value to it.index }
        return enabledSpeakers.filter { sp ->
            val matchQuery = state.searchQuery.isBlank() ||
                sp.name.contains(state.searchQuery, ignoreCase = true) ||
                sp.desc.contains(state.searchQuery, ignoreCase = true) ||
                sp.groupName.contains(state.searchQuery, ignoreCase = true)
            val matchFilter = when (state.voiceFilter) {
                VoiceFilter.ALL -> true
                VoiceFilter.MALE -> sp.gender == 1
                VoiceFilter.FEMALE -> sp.gender == 0
                VoiceFilter.MULTI_STYLE -> sp.extendUI.isNotEmpty()
            }
            val matchPack = state.selectedPackId == null || sp.packId == state.selectedPackId
            matchQuery && matchFilter && matchPack
        }.sortedBy { sp -> topOrder[sp.id] ?: Int.MAX_VALUE }
    }
}
