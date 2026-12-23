package com.multitts.next.data.storage

import com.multitts.next.engine.RoleValidator

import android.content.Context
import androidx.room.withTransaction
import com.multitts.next.engine.DiscoveredRole
import com.multitts.next.engine.LegacyRoleAndPoolTranslator
import com.multitts.next.engine.RoleDiscoveryTracker
import com.multitts.next.engine.RuntimeLog
import com.multitts.next.engine.RoleAiConfig
import com.multitts.next.engine.SpeakerExtractor
import com.multitts.next.engine.VoicePoolDraw
import com.multitts.next.engine.discoveryRoleNames
import com.multitts.next.model.RoleGender
import com.multitts.next.model.RoleProfile
import com.multitts.next.model.RoleRule
import com.multitts.next.model.Speaker
import com.multitts.next.model.VoicePoolGroup
import com.multitts.next.model.VoicePoolMember
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal interface RoleWrites {
    suspend fun <T> run(block: suspend (PersistedSnapshot) -> T): T
}

internal class RoleRepository(
    private val context: Context,
    private val database: VoiceDatabase,
    private val preferences: PreferenceStore,
    private val writes: RoleWrites,
    private val roleDiscovery: RoleDiscoveryTracker,
    private val snapshot: suspend () -> PersistedSnapshot,
    private val refreshCatalog: suspend (Boolean) -> Unit,
    private val publish: (PersistedSnapshot, Boolean) -> Unit
) {
    private val dao get() = database.voiceDao()

    private suspend fun <T> serialized(block: suspend (PersistedSnapshot) -> T): T = writes.run(block)

    suspend fun saveRoleProfile(name: String, id: String? = null): RoleProfile = serialized { current ->
        val trimmed = studioName(name)
        require(id == null || current.roleProfiles.any { it.id == id && it.id != RoleProfile.GLOBAL_ID }) {
            "作品档案不存在或为内置档案"
        }
        require(current.roleProfiles.none { it.id != id && it.name == trimmed }) { "已有同名作品档案" }
        val profile = RoleProfile(id ?: UUID.randomUUID().toString(), trimmed)
        dao.saveRoleProfile(RoleProfileRow(profile.id, profile.name))
        val profiles = dao.roleProfiles().map { RoleProfile(it.id, it.name) }
        publish(current.copy(roleProfiles = profiles), false)
        profile
    }

    suspend fun selectRoleProfile(id: String) = serialized { current ->
        require(current.roleProfiles.any { it.id == id }) { "作品档案不存在" }
        if (current.currentRoleProfileId != id) {
            val updated = current.withPreferences(preferences.set(Setting.currentRoleProfileId, id))
            publish(updated, true)
        }
    }

    suspend fun deleteRoleProfile(id: String) = serialized { current ->
        require(id != RoleProfile.GLOBAL_ID) { "全局通用档案不可删除" }
        if (id == current.currentRoleProfileId) preferences.set(Setting.currentRoleProfileId, RoleProfile.GLOBAL_ID)
        dao.deleteRoleProfile(id)
        refreshCatalog(true)
    }

    suspend fun saveRole(role: RoleRule, discoveredName: String? = null): RoleRule = serialized { current ->
        require(current.roleProfiles.any { it.id == role.profileId }) { "作品档案不存在" }
        val previous = current.roles.firstOrNull { it.id == role.id }
        require(previous == null || previous.profileId == role.profileId) { "角色属于其他档案" }
        require(role.poolId == null || current.voicePools.any { it.id == role.poolId } || role.poolId == previous?.poolId) {
            "声音池不存在"
        }
        val speaker = current.speakers.firstOrNull { it.id == role.speakerId }
        require(role.speakerId == null || speaker != null || role.speakerId == previous?.speakerId) { "声线不存在" }
        val name = requireNotNull(RoleValidator.nameOrNull(role.name)) { RoleValidator.NAME_ERROR }
        val aliases = requireNotNull(RoleValidator.aliasesOrNull(name, role.aliases)) { RoleValidator.ALIAS_ERROR }
        val clean = role.copy(
            id = role.id.ifBlank { UUID.randomUUID().toString() },
            name = name,
            aliases = aliases,
            speakerLabel = speaker?.name ?: role.speakerLabel.takeIf { role.speakerId != null }.orEmpty(),
            position = previous?.position ?: nextRolePosition(current, role.profileId),
            trailingPauseMs = role.trailingPauseMs.coerceIn(0, RoleRule.MAX_TRAILING_PAUSE_MS)
        )
        require(discoveredName == null || clean.name !in current.discoveryRoleNames(clean.profileId)) { "该角色或别名已存在" }
        require(clean.speedMultiplier in RoleRule.TUNING_MULTIPLIER_RANGE &&
            clean.volumeMultiplier in RoleRule.TUNING_MULTIPLIER_RANGE) { "调音倍率必须在 0.5 到 2 之间" }
        dao.saveRole(clean.toRow())
        if (discoveredName != null) roleDiscovery.ignore(clean.profileId, listOf(discoveredName))
        refreshCatalog(previous != clean)
        clean
    }

    suspend fun deleteRole(id: String) = serialized { current ->
        if (current.roles.none { it.id == id }) return@serialized
        dao.deleteRole(id)
        refreshCatalog(true)
    }

    suspend fun saveVoicePool(pool: VoicePoolGroup): VoicePoolGroup = serialized { current ->
        val name = studioName(pool.name)
        require(current.voicePools.none { it.id != pool.id && it.name == name }) { "已有同名声音池" }
        val previous = current.voicePools.firstOrNull { it.id == pool.id }
        val speakers = current.speakers.associateBy { it.id }
        require(pool.members.all { it.speakerId in speakers }) { "池成员声线不存在" }
        val clean = pool.copy(id = pool.id.ifBlank { UUID.randomUUID().toString() }, name = name,
            position = previous?.position ?: ((current.voicePools.maxOfOrNull { it.position } ?: -1) + 1),
            members = pool.members.distinctBy { it.speakerId }.mapIndexed { index, member ->
                member.copy(position = index, previewName = speakers.getValue(member.speakerId).name)
            })
        database.withTransaction { savePoolRows(clean) }
        refreshCatalog(false)
        clean
    }

    suspend fun deleteVoicePool(id: String) = serialized { current ->
        database.withTransaction {
            dao.clearRolePool(id)
            dao.deletePool(id)
        }
        refreshCatalog(current.roles.any { it.poolId == id })
    }

    suspend fun createDefaultVoicePools(): List<VoicePoolGroup> = serialized { current ->
        val available = current.speakers.filter(current::canAssignVoice)
        var position = (current.voicePools.maxOfOrNull { it.position } ?: -1) + 1
        val defaults = listOf(Triple("男声池", "male", 1), Triple("女声池", "female", 0))
            .filterNot { (name) -> current.voicePools.any { it.name == name } }
            .map { (name, hint, gender) ->
                val members = available.filter { it.gender == gender }.mapIndexed { index, voice ->
                    VoicePoolMember(voice.id, index, previewName = voice.name)
                }
                VoicePoolGroup(UUID.randomUUID().toString(), name, hint, members, position++)
            }
        database.withTransaction { defaults.forEach { savePoolRows(it) } }
        refreshCatalog(false)
        defaults
    }

    suspend fun drawVoice(poolId: String, profileId: String, replacingRoleId: String? = null): Speaker? = serialized { current ->
        val pool = current.voicePools.firstOrNull { it.id == poolId } ?: return@serialized null
        val voices = current.availableVoicesById()
        val roles = current.roles.filter { it.profileId == profileId }
        val previous = roles.firstOrNull { it.id == replacingRoleId }?.speakerId
        VoicePoolDraw.pick(pool, voices.keys, roleUsage(roles.filterNot { it.id == replacingRoleId }), previous)?.let(voices::get)
    }

    suspend fun redrawRoleVoice(roleId: String, poolId: String? = null): RoleRule? = serialized { current ->
        val role = current.roles.firstOrNull { it.id == roleId } ?: return@serialized null
        val pool = current.voicePools.firstOrNull { it.id == (poolId ?: role.poolId) } ?: return@serialized null
        val voices = current.availableVoicesById()
        val usage = roleUsage(current.roles.filter { it.profileId == role.profileId && it.id != role.id })
        val voice = VoicePoolDraw.pick(pool, voices.keys, usage, role.speakerId)?.let(voices::get) ?: return@serialized null
        val updated = role.copy(poolId = pool.id, speakerId = voice.id, speakerLabel = voice.name)
        dao.saveRole(updated.toRow())
        refreshCatalog(updated != role)
        updated
    }

    suspend fun bindDiscoveredRoles(profileId: String, candidates: List<DiscoveredRole>) = serialized { current ->
        if (!current.autoDiscoverRolesEnabled || !current.autoDiscoverAutoBind || !current.dialogueSplitEnabled ||
            current.currentRoleProfileId != profileId) return@serialized
        val known = current.discoveryRoleNames(profileId)
        val hidden = roleDiscovery.ignoredNames(profileId)
        val names = candidates.mapNotNull { RoleValidator.nameOrNull(it.name) }.filterNot { it in known || it in hidden }
        if (names.isEmpty()) return@serialized

        val voices = current.availableVoicesById()
        val pool = current.voicePools.firstOrNull { it.id == current.autoDiscoverPoolId }
            ?: current.voicePools.firstOrNull { pool -> pool.members.any { it.enabled && it.speakerId in voices } }
            ?: return@serialized
        val remaining = voices.keys.toMutableSet()
        val usage = roleUsage(current.roles.filter { it.profileId == profileId })
        val position = nextRolePosition(current, profileId)
        val added = buildList {
            for (name in names) {
                val voiceId = VoicePoolDraw.pick(pool, remaining, usage) ?: break
                remaining.remove(voiceId)
                add(RoleRule(UUID.randomUUID().toString(), name, profileId, speakerId = voiceId, poolId = pool.id,
                    position = position + size, speakerLabel = voices.getValue(voiceId).name))
            }
        }
        if (added.isEmpty()) return@serialized

        database.withTransaction { dao.insertRoles(added.map { it.toRow() }) }
        publish(current.copy(roles = current.roles + added), true)
        RuntimeLog.append("INFO", "RoleDiscovery", "已从「${pool.name}」自动加入 ${added.size} 个角色")
    }

    data class ExtractedRole(val name: String, val gender: RoleGender = RoleGender.UNKNOWN, val aliases: List<String> = emptyList())
    data class BatchRoleResult(val added: List<RoleRule>, val skipped: Int)
    class InvalidExtractedRoles(message: String) : IllegalArgumentException(message)

    suspend fun addExtractedRoles(profileId: String, entries: List<ExtractedRole>, pools: Map<RoleGender, String>): BatchRoleResult =
        serialized { current ->
            if (current.roleProfiles.none { it.id == profileId }) throw InvalidExtractedRoles("作品档案不存在")
            val voices = current.availableVoicesById()
            val currentRoles = current.roles.filter { it.profileId == profileId }
            val used = currentRoles.flatMap { listOf(it.name) + it.aliases }.toMutableSet()
            val usage = roleUsage(currentRoles).toMutableMap()
            val byPool = current.voicePools.associateBy { it.id }
            if (!pools.values.all(byPool::containsKey)) throw InvalidExtractedRoles("声音池不存在")
            val drawnByPool = mutableMapOf<String, MutableSet<String>>()
            var position = nextRolePosition(current, profileId)
            val added = entries.mapNotNull { entry ->
                val name = RoleValidator.nameOrNull(entry.name) ?: throw InvalidExtractedRoles(RoleValidator.NAME_ERROR)
                val aliases = RoleValidator.aliasesOrNull(name, entry.aliases)
                    ?: throw InvalidExtractedRoles(RoleValidator.ALIAS_ERROR)
                if (!used.add(name)) return@mapNotNull null
                val pool = byPool[pools[entry.gender]]
                val voice = pool?.let {
                    val drawn = drawnByPool.getOrPut(it.id) { hashSetOf() }
                    val id = VoicePoolDraw.pick(it, voices.keys - drawn, usage) ?: run {
                        drawn.clear()
                        VoicePoolDraw.pick(it, voices.keys, usage)
                    }
                    id?.also(drawn::add)?.let(voices::get)
                }
                if (voice != null) usage[voice.id] = (usage[voice.id] ?: 0) + 1
                RoleRule(UUID.randomUUID().toString(), name, profileId, aliases = aliases, gender = entry.gender, poolId = pool?.id,
                    speakerId = voice?.id, position = position++, speakerLabel = voice?.name.orEmpty())
            }
            database.withTransaction { dao.insertRoles(added.map { it.toRow() }) }
            if (added.isNotEmpty()) refreshCatalog(true)
            BatchRoleResult(added, entries.size - added.size)
        }

    suspend fun extractSpeakers(text: String, profileId: String): SpeakerExtractor.Result {
        val existing = snapshot().roles.filter { it.profileId == profileId }
        return withContext(Dispatchers.Default) {
            val job = currentCoroutineContext()
            SpeakerExtractor.extract(text, existing, job::ensureActive)
        }
    }

    suspend fun importLegacyRoles(input: java.io.InputStream, profileId: String): LegacyRoleAndPoolTranslator.Summary = withContext(Dispatchers.IO) {
        val current = snapshot()
        require(current.roleProfiles.any { it.id == profileId }) { "作品档案不存在" }
        val job = currentCoroutineContext()
        val imported = LegacyRoleAndPoolTranslator.readRoles(input, profileId, current.speakers, current.voicePools,
            current.roles.filter { it.profileId == profileId }, context.cacheDir, job::ensureActive)
        val rows = imported.items.map {
            job.ensureActive()
            it.toRow()
        }
        val roles = (current.roles + imported.items).sortedWith(compareBy({ it.position }, { it.id }))
        commitStudioImport(current, checkRoles = true) { latest ->
            if (rows.isNotEmpty()) database.withTransaction { dao.insertRoles(rows) }
            latest.copy(roles = roles)
        }
        imported.summary
    }

    suspend fun importLegacyVoicePools(input: java.io.InputStream): LegacyRoleAndPoolTranslator.Summary = withContext(Dispatchers.IO) {
        val current = snapshot()
        val job = currentCoroutineContext()
        val imported = LegacyRoleAndPoolTranslator.readPools(input, current.speakers, current.voicePools, context.cacheDir,
            job::ensureActive)
        val priorPools = current.voicePools.associateBy { it.id }
        val changed = imported.items.filter { priorPools[it.id] != it }
        val pools = (priorPools + changed.associateBy { it.id }).values.sortedWith(compareBy({ it.position }, { it.id }))
        commitStudioImport(current, checkRoles = false) { latest ->
            if (changed.isNotEmpty()) database.withTransaction { changed.forEach { savePoolRows(it) } }
            latest.copy(voicePools = pools)
        }
        imported.summary
    }

    private suspend fun commitStudioImport(base: PersistedSnapshot, checkRoles: Boolean,
        write: suspend (PersistedSnapshot) -> PersistedSnapshot) = serialized { latest ->
        check(latest.speakers == base.speakers && latest.voicePools == base.voicePools &&
            (!checkRoles || (latest.roles == base.roles && latest.roleProfiles == base.roleProfiles))) {
            "工坊或声线资料已变更，请重新导入"
        }
        val updated = write(latest)
        publish(updated, updated.roles != latest.roles)
    }

    suspend fun exportLegacyRoles(output: java.io.OutputStream, profileId: String, zip: Boolean = true) {
        val current = snapshot()
        require(current.roleProfiles.any { it.id == profileId }) { "作品档案不存在" }
        withContext(Dispatchers.IO) {
            val job = currentCoroutineContext()
            LegacyRoleAndPoolTranslator.writeRoles(output, current.roles.filter { it.profileId == profileId },
                current.voicePools, current.speakers, zip, job::ensureActive)
        }
    }

    suspend fun saveRoleRehearsalText(text: String) = serialized { current ->
        val updated = current.withPreferences(preferences.set(Setting.roleRehearsalText, text.take(4000)))
        publish(updated, false)
    }

    suspend fun readRoleAiConfig() = preferences.readRoleAiConfig()

    suspend fun saveRoleAiConfig(config: RoleAiConfig) = serialized { current ->
        preferences.saveRoleAiConfig(config)
        publish(current.withPreferences(preferences.read()), false)
    }
    suspend fun exportLegacyVoicePools(output: java.io.OutputStream, zip: Boolean = true) {
        val current = snapshot()
        withContext(Dispatchers.IO) {
            val job = currentCoroutineContext()
            LegacyRoleAndPoolTranslator.writePools(output, current.voicePools, current.speakers, zip, job::ensureActive)
        }
    }

    private suspend fun savePoolRows(pool: VoicePoolGroup) {
        dao.savePool(VoicePoolRow(pool.id, pool.name, pool.genderHint, pool.position))
        dao.clearPoolMembers(pool.id)
        dao.insertPoolMembers(pool.members.map {
            VoicePoolMemberRow(pool.id, it.position, it.speakerId, it.previewName, it.enabled)
        })
    }

    private fun PersistedSnapshot.availableVoicesById() = speakers.asSequence()
        .filter(::canAssignVoice).associateBy(Speaker::id)

    private fun studioName(value: String): String = value.trim().also {
        require(it.isNotEmpty() && it.codePointCount(0, it.length) <= 80) { "名称须为 1 到 80 字" }
    }

    private fun nextRolePosition(current: PersistedSnapshot, profileId: String): Int =
        (current.roles.filter { it.profileId == profileId }.maxOfOrNull { it.position } ?: -1) + 1

    private fun roleUsage(roles: List<RoleRule>): Map<String, Int> =
        roles.mapNotNull { it.speakerId }.groupingBy { it }.eachCount()

}
