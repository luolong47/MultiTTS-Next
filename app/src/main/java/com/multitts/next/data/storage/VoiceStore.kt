package com.multitts.next.data.storage

import com.multitts.next.model.EngineKey
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.datastore.preferences.core.Preferences
import androidx.room.Room
import androidx.room.withTransaction
import com.multitts.next.data.ReplaceImportPreview
import com.multitts.next.data.ReplaceImportSelection
import com.multitts.next.model.ReplaceRuleDraft
import com.multitts.next.engine.PackYamlParser
import com.multitts.next.engine.offline.OfflineEngineRegistry
import com.multitts.next.engine.containedFile
import com.multitts.next.engine.HttpEngineDraft
import com.multitts.next.engine.CloudEngineDraft
import com.multitts.next.engine.CloudAiDriver
import com.multitts.next.engine.CLOUD_PACK_SOURCE
import com.multitts.next.engine.RuntimeLog
import com.multitts.next.engine.TtsRuntimeHub
import com.multitts.next.model.EngineInfo
import com.multitts.next.model.EngineKind
import com.multitts.next.model.ReplaceGroup
import com.multitts.next.model.Speaker
import com.multitts.next.model.VoicePack
import com.multitts.next.model.VoicePoolGroup
import com.multitts.next.model.VoicePoolMember
import com.multitts.next.model.RoleProfile
import com.multitts.next.model.RoleRule
import com.multitts.next.model.RoleGender
import com.multitts.next.engine.RoleAiConfig
import com.multitts.next.engine.DiscoveredRole
import com.multitts.next.engine.RoleDiscoveryTracker
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class VoiceStore private constructor(private val context: Context) {

    data class ImportConflict(val id: String, val original: VoicePack, val incomingName: String)
    sealed interface ImportState {
        data class Idle(val notice: String? = null) : ImportState
        data object Importing : ImportState
        data class Conflict(val info: ImportConflict) : ImportState
    }

    private val database by lazy {
        Room.databaseBuilder(context, VoiceDatabase::class.java, "multitts.db")
            .fallbackToDestructiveMigration()
            .build()
    }
    private val dao get() = database.voiceDao()
    private val replacementStorage by lazy { ReplaceRepository(database) }
    private val installer by lazy { PackInstaller(context, database, replacementStorage) }
    var onPackChanged: (String) -> Unit = {}
    var onEngineChanged: (EngineKey) -> Unit = {}
    private val preferences by lazy { PreferenceStore(context) }
    private val mutex = Mutex()
    private val roleRoutingRevision = AtomicLong()
    private val snapshots = MutableStateFlow<PersistedSnapshot?>(null)
    val state = snapshots.asStateFlow()
    val roleDiscovery: RoleDiscoveryTracker =
        RoleDiscoveryTracker(CoroutineScope(SupervisorJob() + Dispatchers.Default), state, ::bindDiscoveredRoles)
    private val roles by lazy {
        RoleRepository(context, database, preferences, roleWrites, roleDiscovery, ::snapshot,
            { refreshCatalog(it) }, ::publish)
    }

    private suspend fun bindDiscoveredRoles(profileId: String, candidates: List<DiscoveredRole>) =
        roles.bindDiscoveredRoles(profileId, candidates)
    private val importScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val imports = MutableStateFlow<ImportState>(ImportState.Idle())
    val importState = imports.asStateFlow()
    private var pendingImport: Pair<PackInstaller.StagedPack, ImportConflict>? = null

    companion object {
        private const val TAG = "VoiceStore"
        @Volatile private var instance: VoiceStore? = null

        fun get(context: Context): VoiceStore = instance ?: synchronized(this) {
            instance ?: VoiceStore(context.applicationContext).also { instance = it }
        }
    }

    suspend fun snapshot(): PersistedSnapshot = state.value ?: serialized { loadLocked() }

    private suspend fun <T> serialized(block: suspend () -> T): T =
        withContext(Dispatchers.IO) {
            mutex.withLock { withContext(NonCancellable) { block() } }
        }

    private val roleWrites = object : RoleWrites {
        override suspend fun <T> run(block: suspend (PersistedSnapshot) -> T): T =
            serialized { block(loadLocked()) }
    }

    private suspend fun loadLocked(): PersistedSnapshot {
        snapshots.value?.let { return it }
        dao.saveRoleProfile(RoleProfileRow(RoleProfile.GLOBAL_ID, RoleProfile.GLOBAL.name))
        val settings = preferences.read()
        if (settings[Setting.keepUnpinnedOnTop] != true) dao.clearUnpinnedOrder()

        val snapshot = readCatalog().let { catalog ->
            catalog.withPreferences(preferences.clearMissingDefaults(catalog.speakerIds(), settings))
        }
        installer.recover(snapshot.packs)
        return snapshot.also { snapshots.value = it }
    }

    fun importZip(uri: Uri): Job? {
        val current = imports.value
        if (current !is ImportState.Idle || !imports.compareAndSet(current, ImportState.Importing)) return null
        return runImport { stageZip { openZip(uri) } }
    }

    fun resolveImport(id: String, replace: Boolean?) {
        val current = imports.value
        if (current !is ImportState.Conflict || current.info.id != id ||
            !imports.compareAndSet(current, ImportState.Importing)
        ) return
        runImport { installed(resolveStagedImport(id, replace)) }
    }

    fun consumeImportNotice(message: String) {
        imports.compareAndSet(ImportState.Idle(message), ImportState.Idle())
    }

    private fun runImport(action: suspend () -> ImportState): Job =
        importScope.launch {
            imports.value = try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = "导入失败：${e.message ?: "未知错误"}"
                RuntimeLog.failure("ZipImport", "语音包导入失败", e)
                ImportState.Idle(message)
            }
        }.also { job ->
            job.invokeOnCompletion { cause ->
                if (cause is CancellationException) imports.compareAndSet(ImportState.Importing, ImportState.Idle())
            }
        }

    private fun installed(pack: VoicePack?): ImportState.Idle {
        if (pack == null) return ImportState.Idle()
        val message = "已导入「${pack.name}」 · ${pack.speakerCount} 个发音人"
        RuntimeLog.append("INFO", "ZipImport", message)
        return ImportState.Idle(message)
    }

    private fun openZip(uri: Uri): Pair<String, java.io.InputStream> {
        val resolver = context.contentResolver
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
        val packName = cleanVoicePackName(name.orEmpty().substringBeforeLast('.')).take(120)
        return packName to (resolver.openInputStream(uri) ?: error("无法打开所选文件"))
    }

    internal suspend fun stageZip(open: () -> Pair<String, java.io.InputStream>): ImportState =
        withContext(Dispatchers.IO) {
            // Recover stale directories before creating this import's staging directory.
            snapshot()
            val job = currentCoroutineContext()
            installer.withStaging(open, use = { staged ->
                serialized {
                    val snapshot = loadLocked()
                    val original = installer.findConflict(snapshot, staged)
                    if (original == null) {
                        installed(installer.install(staged, staged.name, snapshot).also {
                            refreshCatalog(markVoicesAdded = true)
                        })
                    } else {
                        val conflict = ImportConflict(staged.id, original, staged.name)
                        pendingImport = staged to conflict
                        ImportState.Conflict(conflict)
                    }
                }
            }, retain = { staged ->
                if (!job.isActive && pendingImport?.first === staged) {
                    pendingImport = null
                    throw CancellationException("导包已取消")
                }
                pendingImport?.first === staged
            })
        }

    private suspend fun resolveStagedImport(id: String, replace: Boolean?): VoicePack? =
        withContext(Dispatchers.IO) {
            val (staged, conflict) = pendingImport?.takeIf { it.first.id == id } ?: return@withContext null
            pendingImport = null
            var committedReplacement: VoicePack? = null
            try {
                if (replace == null) return@withContext null
                serialized {
                    val snapshot = loadLocked()
                    val pack = if (replace) {
                        val original = snapshot.packs.firstOrNull { it.packId == conflict.original.packId }
                            ?: error("原语音包已卸载，请重新导入")
                        installer.install(staged, original.name, snapshot, original).also {
                            committedReplacement = it
                            onPackChanged(it.packId)
                        }
                    } else {
                        installer.install(staged, installer.coexistName(conflict.original, snapshot.packs), snapshot)
                    }
                    refreshCatalog(invalidateRouting = replace, markVoicesAdded = true)
                    pack
                }
            } finally {
                installer.deleteDirectory(staged.directory)
                committedReplacement?.let { installer.cleanupBackup(it.packId, staged.id) }
            }
        }

    suspend fun uninstall(packId: String): Unit = serialized {
        val snapshot = loadLocked()
        val pack = snapshot.packs.firstOrNull { it.packId == packId } ?: return@serialized
        database.withTransaction {
            dao.deletePack(packId)
            dao.deleteEmptyEngines()
        }
        onPackChanged(packId)
        if (pack.source == CLOUD_PACK_SOURCE) {
            snapshot.packEngines.keys.filter { it.packId == packId }.forEach(CloudAiDriver::forget)
        }
        val catalog = readCatalog()
        val ids = catalog.speakerIds()
        var updated = catalog.copy(settings = snapshot.settings)
        try {
            val settings = preferences.read()
            updated = catalog.withPreferences(settings)
            updated = catalog.withPreferences(preferences.clearMissingDefaults(ids, settings))
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            RuntimeLog.failure(TAG, "语音包已卸载，失效默认声线清理失败", error)
        } finally {
            try {
                if (pack.source != "asset" && catalog.packs.none { it.packDir == pack.packDir }) {
                    val path = containedFile(context.filesDir, pack.packDir)
                    check(path != null && installer.deleteDirectory(path)) { "语音包记录已删除，资源目录清理将在下次启动时重试" }
                }
            } finally {
                publish(updated.withoutMissingDefaults(ids), invalidateRouting = true)
            }
        }
    }

    /**
     * Removes the selected imported voices. Pack files stay on disk so the pack can still be
     * uninstalled or re-imported later; speaker rows, pin order and pool membership follow
     * the existing cascade rules, and narrator/dialogue defaults are cleared when missing.
     */
    suspend fun deleteSpeakers(ids: Collection<String>): Int = serialized {
        val snapshot = loadLocked()
        val targets = ids.filterTo(linkedSetOf()) { id -> snapshot.speakers.any { it.id == id } }
        if (targets.isEmpty()) return@serialized 0
        database.withTransaction {
            dao.deleteSpeakers(targets.toList())
        }
        refreshCatalog(invalidateRouting = true)
        targets.size
    }

    suspend fun renamePack(packId: String, requestedName: String): String? = serialized {
        val snapshot = loadLocked()
        val pack = snapshot.packs.firstOrNull { it.packId == packId }
            ?: return@serialized "语音包已卸载"
        val name = cleanVoicePackName(requestedName, fallback = "")
        if (name.isBlank()) return@serialized "请输入语音包名称"
        if (snapshot.packs.any { it.packId != packId && it.name.equals(name, ignoreCase = true) }) {
            return@serialized "已有同名语音包，请换个名称"
        }
        if (pack.name != name) {
            dao.renamePack(packId, name)
            snapshots.value = snapshot.copy(packs = snapshot.packs.map {
                if (it.packId == packId) it.copy(name = name) else it
            })
        }
        null
    }

    suspend fun reorderPacks(ids: List<String>) = serialized {
        val snapshot = loadLocked()
        val packsById = snapshot.packs.associateBy { it.packId }
        val ordered = ids.distinct().mapNotNull(packsById::get) + snapshot.packs.filter { it.packId !in ids }
        if (ordered == snapshot.packs) return@serialized
        val updated = ordered.mapIndexed { index, pack -> pack.copy(sortOrder = index) }
        database.withTransaction {
            updated.forEach { pack -> dao.updatePackOrder(pack.packId, pack.sortOrder) }
        }
        snapshots.value = snapshot.copy(packs = updated)
    }

    suspend fun togglePin(id: String): Unit = serialized {
        val snapshot = loadLocked()
        if (snapshot.speakers.none { it.id == id }) return@serialized
        val pinned = id !in snapshot.pinnedSpeakerIds
        val retain = !pinned && snapshot.keepUnpinnedOnTop
        if (pinned || retain) {
            dao.setSpeakerOrder(SpeakerOrderRow(id, pinned, dao.nextOrderPosition(pinned)))
        } else {
            dao.deleteSpeakerOrder(id)
        }
        val pinnedIds = snapshot.pinnedSpeakerIds - id
        val unpinnedIds = snapshot.unpinnedTopIds - id
        snapshots.value = snapshot.copy(
            pinnedSpeakerIds = if (pinned) pinnedIds + id else pinnedIds,
            unpinnedTopIds = if (retain) unpinnedIds + id else unpinnedIds
        )
    }

    suspend fun toggleDefault(key: Preferences.Key<String>, id: String): Boolean = serialized {
        val snapshot = loadLocked()
        val current = preferences.read()[key]
        if (id != current && !snapshot.canAssignVoice(id)) return@serialized false
        snapshots.value = snapshot.withPreferences(preferences.set(key, if (id == current) "" else id))
        true
    }

    suspend fun clearDefaults(): Boolean = serialized {
        val snapshot = loadLocked()
        if (snapshot.narratorSpeakerId.isEmpty() && (!snapshot.dialogueSplitEnabled || snapshot.dialogueSpeakerId.isEmpty())) return@serialized false
        snapshots.value = snapshot.withPreferences(preferences.clearDefaults(snapshot.dialogueSplitEnabled))
        true
    }

    suspend fun selectNarrator(id: String): Boolean = serialized {
        val snapshot = loadLocked()
        if (!snapshot.canAssignVoice(id)) return@serialized false
        snapshots.value = snapshot.withPreferences(preferences.chooseOnboardingNarrator(id))
        true
    }

    suspend fun updateTuning(id: String, speed: Float, pitch: Float, volume: Float) = serialized {
        val snapshot = loadLocked()
        val old = snapshot.speakers.firstOrNull { it.id == id } ?: return@serialized
        if (old.speed == speed && old.pitch == pitch && old.volume == volume) return@serialized
        dao.updateTuning(id, speed, pitch, volume)
        replaceSpeaker(snapshot, old.copy(speed = speed, pitch = pitch, volume = volume))
    }

    suspend fun updateStyle(id: String, value: String, optionCode: String? = null) = serialized {
        val snapshot = loadLocked()
        val old = snapshot.speakers.firstOrNull { it.id == id } ?: return@serialized
        val target = old.extendUI.firstOrNull { optionCode == null || it.code == optionCode } ?: return@serialized
        if (value !in target.candidates || value == target.value) return@serialized
        val styled = old.copy(extendUI = old.extendUI.map { if (it.code == target.code) it.copy(value = value) else it })
        val extra = styled.configWithStyle(target.code)
        dao.updateSpeakerExtra(id, extra)
        replaceSpeaker(snapshot, styled.copy(extraJson = extra))
    }

    private fun replaceSpeaker(snapshot: PersistedSnapshot, speaker: Speaker) {
        snapshots.value = snapshot.copy(speakers = snapshot.speakers.map { if (it.id == speaker.id) speaker else it })
    }

    suspend fun toggleEngine(code: String): Unit = serialized {
        val snapshot = loadLocked()
        if (snapshot.engines.none { it.code == code }) return@serialized
        dao.toggleEngine(code)
        publish(snapshot.copy(engines = snapshot.engines.map {
            if (it.code == code) it.copy(enabled = !it.enabled) else it
        }, packEngines = snapshot.packEngines.mapValues { (_, engine) ->
            if (engine.code == code) engine.copy(enabled = !engine.enabled) else engine
        }), invalidateRouting = true)
    }

    suspend fun saveHttpEngine(packId: String, code: String, draft: HttpEngineDraft) = serialized {
        val snapshot = loadLocked()
        val original = snapshot.packEngines[EngineKey(packId, code)]?.takeIf { it.kind == EngineKind.HTTP_PLUGIN }
            ?: error("引擎已移除，请重新选择")
        val updated = draft.applyTo(original)
        dao.updateHttpEngineConfig(packId, code, updated.configJson, updated.note)
        onEngineChanged(EngineKey(packId, code))
        refreshCatalog(invalidateRouting = true)
    }

    suspend fun saveCloudEngine(packId: String?, draft: CloudEngineDraft) = serialized {
        draft.validationError()?.let { throw IllegalArgumentException(it) }
        val snapshot = loadLocked()
        val original = packId?.let { id ->
            snapshot.packs.firstOrNull { it.packId == id && it.source == CLOUD_PACK_SOURCE }
                ?: throw IllegalArgumentException("云端引擎已移除，请重新选择")
        }
        val name = cleanVoicePackName(draft.name, fallback = "")
        require(name.isNotBlank()) { "请输入引擎名称" }
        require(snapshot.packs.none { it.packId != packId && it.name.equals(name, ignoreCase = true) }) {
            "已有同名语音包或引擎，请换个名称"
        }
        val id = original?.packId ?: UUID.randomUUID().toString()
        val code = "cloud_$id"
        val engine = draft.copy(name = name).toEngine(code, snapshot.packEngines[EngineKey(id, code)]?.enabled ?: true)
        val revision = JSONObject().put("lastImportId", UUID.randomUUID().toString()).toString()
        val pack = original?.copy(name = name, extraJson = revision) ?: VoicePack(
            id, name, CLOUD_PACK_SOURCE, CLOUD_PACK_SOURCE, "packs/$id", System.currentTimeMillis(),
            extraJson = revision, sortOrder = (snapshot.packs.lastOrNull()?.sortOrder ?: -1) + 1
        )
        database.withTransaction {
            val previous = if (original == null) emptyMap() else dao.speakers()
                .filter { it.packId == id }.associateBy { it.id }
            var next = dao.nextSpeakerPosition()
            val speakers = draft.voices.map { voice ->
                val speaker = voice.copy(code = voice.code.trim(), name = voice.name.trim()).toSpeaker(id, engine)
                val old = previous[speaker.id]
                val updated = if (old == null) speaker else installer.preserveTuning(speaker, old.toModel(pack.packDir))
                updated.toRow(id, old?.position ?: next++)
            }
            if (original == null) {
                installer.writePack(pack, listOf(engine), speakers, emptyList())
            } else {
                val removed = previous.keys - speakers.mapTo(hashSetOf()) { it.id }
                dao.updatePack(pack.toRow())
                dao.updatePackEngines(listOf(engine.toPackRow(id)))
                dao.updatePackSpeakers(speakers)
                for (speakerId in removed) {
                    dao.deleteSpeaker(speakerId)
                }
            }
        }
        onEngineChanged(EngineKey(id, code))
        refreshCatalog(invalidateRouting = true, markVoicesAdded = original == null)
    }

    suspend fun createReplaceGroup(name: String, enabled: Boolean, collapsed: Boolean) =
        changeReplacements { replacementStorage.createGroup(name, enabled, collapsed) }

    suspend fun updateReplaceGroup(id: String, name: String, enabled: Boolean, collapsed: Boolean) =
        changeReplacements { replacementStorage.updateGroup(id, name, enabled, collapsed) }

    suspend fun deleteReplaceGroup(id: String) = changeReplacements { replacementStorage.deleteGroup(id) }

    suspend fun toggleReplaceGroup(id: String) = changeReplacements { dao.toggleReplaceGroup(id) }

    suspend fun toggleReplaceGroupCollapsed(id: String) = changeReplacements { dao.toggleReplaceGroupCollapsed(id) }

    suspend fun toggleReplace(id: String) = changeReplacements { replacementStorage.toggleRule(id) }

    suspend fun saveReplace(id: String?, draft: ReplaceRuleDraft) =
        changeReplacements { replacementStorage.saveRule(id, draft) }

    suspend fun deleteReplace(id: String) = changeReplacements { dao.deleteReplace(id) }

    internal suspend fun importReplaces(preview: ReplaceImportPreview, selection: ReplaceImportSelection) =
        changeReplacements { replacementStorage.importRules(preview, selection) }

    private suspend fun <T> changeReplacements(change: suspend () -> T): T = serialized {
        val snapshot = loadLocked()
        val result = change()
        snapshots.value = snapshot.copy(
            replaces = dao.replaces().map { it.toModel() },
            replaceGroups = dao.replaceGroups().map { it.toModel() }
        )
        result
    }

    suspend fun <T> setSetting(key: Preferences.Key<T>, value: T) = setSettingIf(key, value) { true }

    suspend fun <T> setSettingIf(key: Preferences.Key<T>, value: T, shouldWrite: () -> Boolean) = serialized {
        val snapshot = loadLocked()
        val current = preferences.read()
        if (current[key] != value && shouldWrite()) {
            snapshots.value = snapshot.withPreferences(preferences.set(key, value))
        }
    }

    suspend fun toggleSetting(key: Preferences.Key<Boolean>, default: Boolean, invalidateRouting: Boolean = false): Boolean = serialized {
        val snapshot = loadLocked()
        val next = !(preferences.read()[key] ?: default)
        publish(snapshot.withPreferences(preferences.set(key, next)), invalidateRouting)
        next
    }

    suspend fun toggleKeepUnpinnedOnTop() = serialized {
        val snapshot = loadLocked()
        val enabled = !snapshot.keepUnpinnedOnTop
        if (!enabled) dao.clearUnpinnedOrder()
        val updated = snapshot.withPreferences(preferences.set(Setting.keepUnpinnedOnTop, enabled))
        snapshots.value = if (enabled) updated else updated.copy(unpinnedTopIds = emptyList())
    }

    suspend fun restartOnboarding() = serialized {
        val snapshot = loadLocked()
        snapshots.value = snapshot.withPreferences(preferences.restartOnboarding())
    }

    private suspend fun refreshCatalog(invalidateRouting: Boolean = false, markVoicesAdded: Boolean = false) {
        val catalog = readCatalog()
        val ids = catalog.speakerIds()
        var updated = catalog.copy(settings = checkNotNull(snapshots.value).settings)
        try {
            val settings = preferences.read()
            updated = catalog.withPreferences(settings)
            updated = catalog.withPreferences(preferences.clearMissingDefaults(ids, settings, markVoicesAdded))
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            RuntimeLog.failure(TAG, "语音目录已提交，失效默认声线清理失败", error)
        } finally {
            publish(updated.withoutMissingDefaults(ids), invalidateRouting)
        }
    }

    private fun PersistedSnapshot.withoutMissingDefaults(ids: Set<String>) = copy(settings = settings.copy(
        narratorSpeakerId = narratorSpeakerId.takeIf { it in ids }.orEmpty(),
        dialogueSpeakerId = dialogueSpeakerId.takeIf { it in ids }.orEmpty()
    ))

    private fun publish(snapshot: PersistedSnapshot, invalidateRouting: Boolean = false) {
        val revision = if (invalidateRouting) roleRoutingRevision.incrementAndGet() else roleRoutingRevision.get()
        snapshots.value = snapshot.copy(roleRoutingRevision = revision)
    }

    suspend fun saveRoleProfile(name: String, id: String? = null) = roles.saveRoleProfile(name, id)
    suspend fun selectRoleProfile(id: String) = roles.selectRoleProfile(id)
    suspend fun deleteRoleProfile(id: String) = roles.deleteRoleProfile(id)
    suspend fun saveRole(role: RoleRule, discoveredName: String? = null) = roles.saveRole(role, discoveredName)
    suspend fun deleteRole(id: String) = roles.deleteRole(id)
    suspend fun saveVoicePool(pool: VoicePoolGroup) = roles.saveVoicePool(pool)
    suspend fun deleteVoicePool(id: String) = roles.deleteVoicePool(id)
    suspend fun createDefaultVoicePools() = roles.createDefaultVoicePools()
    suspend fun drawVoice(poolId: String, profileId: String, replacingRoleId: String? = null) =
        roles.drawVoice(poolId, profileId, replacingRoleId)
    suspend fun redrawRoleVoice(roleId: String, poolId: String? = null) = roles.redrawRoleVoice(roleId, poolId)
    suspend fun addExtractedRoles(profileId: String, entries: List<RoleRepository.ExtractedRole>, pools: Map<RoleGender, String>) =
        roles.addExtractedRoles(profileId, entries, pools)
    suspend fun extractSpeakers(text: String, profileId: String) = roles.extractSpeakers(text, profileId)
    suspend fun importLegacyRoles(input: java.io.InputStream, profileId: String) = roles.importLegacyRoles(input, profileId)
    suspend fun importLegacyVoicePools(input: java.io.InputStream) = roles.importLegacyVoicePools(input)
    suspend fun exportLegacyRoles(output: java.io.OutputStream, profileId: String, zip: Boolean = true) =
        roles.exportLegacyRoles(output, profileId, zip)
    suspend fun exportLegacyVoicePools(output: java.io.OutputStream, zip: Boolean = true) =
        roles.exportLegacyVoicePools(output, zip)
    suspend fun saveRoleRehearsalText(text: String) = roles.saveRoleRehearsalText(text)
    suspend fun readRoleAiConfig() = roles.readRoleAiConfig()
    suspend fun saveRoleAiConfig(config: RoleAiConfig) = roles.saveRoleAiConfig(config)

    private suspend fun readCatalog(): PersistedSnapshot = database.withTransaction {
        val rows = dao.packs()
        val packsById = rows.associateBy { it.packId }
        val revisions = rows.associate { it.packId to JSONObject(it.extraJson).optString("lastImportId") }
        val speakers = dao.speakers().map {
            it.toModel(packsById.getValue(it.packId).packDir).copy(packRevision = revisions.getValue(it.packId))
        }
        val countsByPack = speakers.groupingBy { it.packId }.eachCount()
        val countsByEngine = speakers.groupingBy { it.group }.eachCount()
        val countsByPackEngine = speakers.groupingBy { EngineKey(it.packId, it.group) }.eachCount()
        val packDefinitions = dao.packEngines()
        val definitions = packDefinitions.groupBy { it.engineCode }
        val engineRows = dao.engines().associateBy { it.code }
        val usedDefinitions = speakers.groupBy { it.group }.mapValues { (_, voices) ->
            voices.mapTo(hashSetOf()) { it.packId }
        }
        val packRoots = rows.associate { it.packId to containedFile(context.filesDir, it.packDir) }
        val speakersByPackEngine = speakers.groupBy { EngineKey(it.packId, it.group) }
        fun normalizeOffline(engine: EngineInfo, packId: String): EngineInfo {
            if (engine.kind != EngineKind.OFFLINE_PLUGIN) return engine
            val dirs = OfflineEngineRegistry.engineDirs(
                packRoots[packId], speakersByPackEngine[EngineKey(packId, engine.code)].orEmpty()
            )
            return OfflineEngineRegistry.normalize(engine, dirs)
        }
        val engines = engineRows.values.mapNotNull { engine ->
            val variants = definitions[engine.code].orEmpty()
            val used = usedDefinitions[engine.code].orEmpty()
            val definition = variants.firstOrNull { it.packId in used } ?: variants.firstOrNull()
            val model = definition?.toModel(engine.enabled, countsByEngine[engine.code] ?: 0)
            model?.let { base ->
                if (base.kind != EngineKind.OFFLINE_PLUGIN) base
                else {
                    val statuses = variants.map { variant ->
                        normalizeOffline(
                            variant.toModel(engine.enabled, countsByPackEngine[EngineKey(variant.packId, variant.engineCode)] ?: 0),
                            variant.packId
                        ).offlineStatus
                    }
                    base.copy(offlineStatus = OfflineEngineRegistry.aggregate(base.code, base.kind, statuses))
                }
            }
        }
        val members = dao.poolMembers().groupBy { it.poolId }
        val order = dao.speakerOrder()
        PersistedSnapshot(
            speakers = speakers,
            engines = engines,
            roles = dao.roles().map { it.toModel() },
            roleProfiles = dao.roleProfiles().map { RoleProfile(it.id, it.name) },
            voicePools = dao.pools().map { pool ->
                val poolMembers = members[pool.id].orEmpty()
                VoicePoolGroup(pool.id, pool.name, pool.genderHint, poolMembers.map {
                    VoicePoolMember(it.speakerId, it.position, it.enabled, it.previewName)
                }, pool.position)
            },
            replaces = dao.replaces().map { it.toModel() },
            replaceGroups = dao.replaceGroups().map { it.toModel() },
            pinnedSpeakerIds = order.filter { it.pinned }.map { it.speakerId },
            unpinnedTopIds = order.filterNot { it.pinned }.map { it.speakerId },
            packs = rows.map { it.toModel(countsByPack[it.packId] ?: 0) },
            packEngines = packDefinitions.associate { definition ->
                val key = EngineKey(definition.packId, definition.engineCode)
                val model = definition.toModel(
                    engineRows.getValue(definition.engineCode).enabled,
                    countsByPackEngine[key] ?: 0
                )
                key to normalizeOffline(model, definition.packId)
            }
        )
    }

    private fun PersistedSnapshot.speakerIds(): Set<String> = speakers.mapTo(hashSetOf()) { it.id }

}
