package com.multitts.next.data.storage

import android.content.Context
import android.util.Log
import androidx.room.withTransaction
import com.multitts.next.engine.PackYamlParser
import com.multitts.next.engine.RuntimeLog
import com.multitts.next.engine.containedFile
import com.multitts.next.model.EngineInfo
import com.multitts.next.model.EngineKind
import com.multitts.next.model.Speaker
import com.multitts.next.model.VoicePack
import java.io.File
import java.io.InputStream
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import org.json.JSONArray
import org.json.JSONObject

internal class PackInstaller(
    private val context: Context,
    private val database: VoiceDatabase,
    private val replacements: ReplaceRepository
) {
    data class StagedPack(
        val id: String, val name: String, val directory: File,
        val speakers: List<Speaker>, val speakerIds: Set<String>,
        val engines: List<EngineRow>, val packEngines: List<PackEngineRow>, val rules: List<PreparedPackRule>
    )

    private val dao get() = database.voiceDao()
    private val packsDir get() = File(context.filesDir, "packs")

    suspend fun <T> withStaging(
        open: () -> Pair<String, InputStream>,
        use: suspend (StagedPack) -> T,
        retain: (StagedPack) -> Boolean
    ): T {
        val id = UUID.randomUUID().toString()
        val parent = packsDir
        check(parent.mkdirs() || parent.isDirectory) { "无法创建语音包目录" }
        val directory = File(parent, ".staging-$id")
        check(directory.mkdir()) { "无法创建语音包临时目录" }
        var staged: StagedPack? = null
        try {
            val job = currentCoroutineContext()
            val prepared = runInterruptible {
                val (name, input) = open()
                input.use { PackYamlParser.extractZip(it, directory, job::ensureActive) }
                val parsed = PackYamlParser.parseExtractedPack(directory, job::ensureActive)
                job.ensureActive()
                val voices = parsed.speakers.distinctBy { it.id }
                check(voices.isNotEmpty()) { "压缩包中没有可导入的声线" }
                val definitions = parsed.engines.associateBy { it.code }
                val engines = voices.distinctBy { it.group }.map {
                    definitions[it.group] ?: fallbackEngine(it.group, it.groupName)
                }
                val packEngines = engines.map { engine ->
                    job.ensureActive()
                    engine.toPackRow(id)
                }
                StagedPack(id, name, directory, voices, voices.mapTo(hashSetOf(), Speaker::id),
                    engines.map { EngineRow(it.code, it.enabled) }, packEngines,
                    replacements.preparePackRules(parsed.replaces, job::ensureActive))
            }
            staged = prepared
            return use(prepared)
        } finally {
            var retained = false
            try {
                retained = staged?.let(retain) == true
            } finally {
                if (!retained) deleteDirectory(directory)
            }
        }
    }

    fun coexistName(original: VoicePack, installed: List<VoicePack>): String {
        val base = original.name.replace(numberedNameSuffix, "")
        return generateSequence(2) { it + 1 }.map { "$base $it" }
            .first { candidate -> installed.none { it.name.equals(candidate, ignoreCase = true) } }
    }

    fun cleanupBackup(packId: String, operationId: String) {
        deleteDirectory(File(packsDir, ".backup-$packId-$operationId"))
    }

    fun findConflict(snapshot: PersistedSnapshot, staged: StagedPack): VoicePack? {
        val imports = snapshot.packs.filter { it.source == "import" }
        val incoming = staged.speakerIds
        val existing = snapshot.speakers.groupBy { it.packId }
        val family = staged.name.replace(numberedNameSuffix, "")
        return imports.firstOrNull { it.name.equals(staged.name, true) }
            ?: imports.mapNotNull { pack ->
                val voices = existing[pack.packId].orEmpty()
                val overlap = voices.count { it.id.removePrefix("${pack.packId}:") in incoming }
                val smallest = minOf(voices.size, incoming.size)
                val largest = maxOf(voices.size, incoming.size)
                val sameFamily = pack.name.replace(numberedNameSuffix, "").equals(family, true)
                if (overlap > 0 && (overlap * 2L >= largest || sameFamily && overlap * 2L >= smallest)) {
                    pack to overlap
                } else null
            }.maxByOrNull { it.second }?.first
    }

    suspend fun install(staged: StagedPack, name: String, snapshot: PersistedSnapshot, original: VoicePack? = null): VoicePack {
        val id = original?.packId ?: staged.id
        val pack = VoicePack(
            id, name, "import", "yaml_zip", "packs/$id", original?.importedAt ?: System.currentTimeMillis(),
            version = original?.version.orEmpty(), note = original?.note.orEmpty(),
            extraJson = JSONObject(original?.extraJson ?: "{}").put("lastImportId", staged.id).toString(),
            speakerCount = staged.speakers.size,
            sortOrder = original?.sortOrder ?: ((snapshot.packs.lastOrNull()?.sortOrder ?: -1) + 1)
        )
        val installed = checkNotNull(containedFile(context.filesDir, pack.packDir))
        val backup = File(packsDir, ".backup-$id-${staged.id}")
        if (original != null) {
            for (file in packsDir.listFiles().orEmpty().filter { it.name.startsWith(".backup-$id-") }) {
                recoverBackup(file, original)
                check(!file.exists()) { "尚有未清理的语音包备份，请重试" }
            }
        }
        if (original != null && installed.exists()) {
            check(installed.renameTo(backup)) { "无法备份原语音包目录" }
        }
        var moved = false
        try {
            database.withTransaction {
                val oldRows = if (original == null) emptyMap() else dao.speakersForPack(id).associateBy { it.id }
                var nextPosition = dao.nextSpeakerPosition()
                val speakers = staged.speakers.map { speaker ->
                    val key = "$id:${speaker.id}"
                    val previous = oldRows[key]
                    val updated = if (previous == null) speaker.copy(id = key)
                    else preserveTuning(speaker.copy(id = key), previous.toModel(pack.packDir))
                    updated.toRow(id, previous?.position ?: nextPosition++)
                }
                val rules = replacements.packRules(id, staged.rules)
                dao.insertEngines(staged.engines)
                if (original == null) {
                    dao.insertPack(pack.toRow())
                    dao.insertPackEngines(staged.packEngines)
                    dao.insertSpeakers(speakers)
                    dao.insertReplaces(rules)
                } else {
                    val removed = oldRows.keys - speakers.mapTo(hashSetOf()) { it.id }
                    dao.updatePack(pack.toRow())
                    dao.updatePackEngines(staged.packEngines.map { it.copy(packId = id) })
                    dao.updatePackSpeakers(speakers)
                    for (speakerId in removed) {
                        dao.deleteSpeaker(speakerId)
                    }
                    dao.deleteUnusedPackEngines(id)
                    dao.deleteUnreferencedEngines()
                    dao.deletePackReplaces(id)
                    dao.insertReplaces(rules)
                }
                check(!installed.exists() && staged.directory.renameTo(installed)) { "无法保存语音包目录" }
                moved = true
            }
        } catch (ex: Exception) {
            if (moved) deleteDirectory(installed)
            if (backup.exists() && !backup.renameTo(installed)) {
                RuntimeLog.failure(TAG, "恢复语音包目录失败", ex, reason = "无法移回备份目录，将在冷启动时重试")
            }
            throw ex
        }
        return pack
    }

    fun preserveTuning(speaker: Speaker, previous: Speaker): Speaker {
        if (previous.extendUI.isEmpty()) {
            return speaker.copy(speed = previous.speed, pitch = previous.pitch, volume = previous.volume)
        }
        val extra = JSONObject(speaker.extraJson)
        val configured = extra.optJSONArray("extendUI")
        val previousOptions = previous.extendUI.associateBy { it.code }
        val options = speaker.extendUI.mapIndexed { index, option ->
            val prior = previousOptions[option.code]
            val selected = prior?.value ?: option.value
            val candidates = if (selected.isNotEmpty() && selected !in option.candidates && prior != null) {
                option.candidates + (selected to prior.candidates.getOrDefault(selected, selected))
            } else option.candidates
            val fields = configured?.optJSONObject(index) ?: JSONObject()
            fields.put("code", option.code).put("name", option.name).put("value", selected)
                .put("candidate", JSONObject(candidates))
                .put("defaultValue", option.defaultValue)
        }.toMutableList()
        val originalStyle = previous.extendUI.first()
        val styleIndex = options.indexOfFirst { it.optString("code") == originalStyle.code }
        val retainedStyle = if (styleIndex >= 0) {
            options.removeAt(styleIndex)
        } else {
            val selected = originalStyle.value
            val candidates = JSONObject()
            if (selected.isNotEmpty()) candidates.put(selected, originalStyle.candidates.getOrDefault(selected, selected))
            JSONObject().put("code", originalStyle.code).put("name", originalStyle.name)
                .put("value", selected).put("candidate", candidates)
        }
        options.add(0, retainedStyle)
        val config = JSONArray(options)
        extra.put("extendUI", config)
        return speaker.copy(
            speed = previous.speed, pitch = previous.pitch, volume = previous.volume,
            extendUI = PackYamlParser.parseExtendUiJson(config.toString()), extraJson = extra.toString()
        )
    }

    suspend fun writePack(
        pack: VoicePack, engines: List<EngineInfo>, speakers: List<SpeakerRow>, replaces: List<ReplaceRuleRow>
    ) {
        dao.insertPack(pack.toRow())
        dao.insertEngines(engines.map { EngineRow(it.code, it.enabled) })
        dao.insertPackEngines(engines.map { it.toPackRow(pack.packId) })
        dao.insertSpeakers(speakers)
        dao.insertReplaces(replaces)
    }

    fun recover(packs: List<VoicePack>) {
        val keep = packs.mapTo(hashSetOf()) { it.packDir }
        val byId = packs.associateBy { it.packId }
        val backupPattern = Regex("^\\.backup-([0-9a-f-]{36})-[0-9a-f-]{36}$")
        for (file in packsDir.listFiles().orEmpty()) {
            val backup = backupPattern.matchEntire(file.name)
            if (backup != null) {
                recoverBackup(file, byId[backup.groupValues[1]])
                continue
            }
            val id = file.name.removePrefix(".staging-")
            if (runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false) &&
                "packs/${file.name}" !in keep) deleteDirectory(file)
        }
    }

    private fun recoverBackup(backup: File, pack: VoicePack?) {
        val operation = backup.name.takeLast(36)
        if (pack == null || JSONObject(pack.extraJson).optString("lastImportId") == operation) {
            deleteDirectory(backup)
        } else {
            val installed = checkNotNull(containedFile(context.filesDir, pack.packDir))
            check(deleteDirectory(installed) && backup.renameTo(installed)) { "无法恢复语音包资源目录" }
        }
    }

    fun deleteDirectory(path: File): Boolean {
        if (!path.exists()) return true
        return runCatching {
            check(path.canonicalFile == File(checkNotNull(path.parentFile).canonicalFile, path.name))
            path.deleteRecursively()
        }.onFailure { Log.w(TAG, "语音包目录清理失败", it) }.getOrDefault(false)
    }

    private fun fallbackEngine(code: String, name: String) =
        EngineInfo(code, name, EngineKind.ONLINE_PROTOCOL, 0, note = "来自导入的语音包")

    private val numberedNameSuffix = Regex(" (?:[2-9]|[1-9][0-9]+)$")

    private companion object {
        const val TAG = "PackInstaller"
    }
}
