package com.multitts.next.data.storage

import androidx.room.withTransaction
import com.multitts.next.data.ReplaceImportPreview
import com.multitts.next.data.ReplaceImportSelection
import com.multitts.next.model.ReplaceRuleDraft
import com.multitts.next.data.groupLengthError
import com.multitts.next.data.key
import com.multitts.next.data.lengthError
import com.multitts.next.data.validationError
import com.multitts.next.engine.ReplaceProcessor
import com.multitts.next.engine.RuntimeLog
import com.multitts.next.model.ReplaceGroup
import com.multitts.next.model.ReplaceRule
import java.util.UUID

internal class ReplaceRepository(private val database: VoiceDatabase) {
    private val dao get() = database.voiceDao()

    suspend fun createGroup(name: String, enabled: Boolean, collapsed: Boolean) = database.withTransaction {
        require(name.isNotBlank()) { "请输入分组名称" }
        ReplaceRuleDraft.groupLengthError(name)?.let { throw IllegalArgumentException(it) }
        val normalizedName = ReplaceGroup.normalizedName(name)
        require(dao.replaceGroupByName(normalizedName) == null) { "分组名称已存在" }
        insertGroup(normalizedName, enabled, collapsed)
    }

    suspend fun updateGroup(id: String, name: String, enabled: Boolean, collapsed: Boolean) = database.withTransaction {
        val group = dao.replaceGroup(id) ?: error("分组已删除")
        require(name.isNotBlank()) { "请输入分组名称" }
        ReplaceRuleDraft.groupLengthError(name)?.let { throw IllegalArgumentException(it) }
        val normalizedName = ReplaceGroup.normalizedName(name)
        require(id != ReplaceGroup.UNGROUPED_ID || normalizedName == group.name) { "「未分组」的名称固定" }
        val existing = dao.replaceGroupByName(normalizedName)
        require(existing == null || existing.id == id) { "分组名称已存在" }
        dao.updateReplaceGroup(id, normalizedName, enabled, collapsed)
    }

    suspend fun deleteGroup(id: String) = database.withTransaction {
        val count = dao.replaceGroupRuleCount(id)
        require(count == 0 || id != ReplaceGroup.UNGROUPED_ID) { "「未分组」仍包含规则，无法删除" }
        if (count > 0) dao.moveReplaceGroupRules(id, resolveGroup(ReplaceGroup.UNGROUPED_NAME))
        dao.deleteReplaceGroup(id)
    }

    suspend fun saveRule(id: String?, draft: ReplaceRuleDraft) = database.withTransaction {
        draft.validationError()?.let { throw IllegalArgumentException(it) }
        if (id == null) {
            appendRules(listOf(draft))
        } else {
            requireNotNull(dao.replaceRule(id)) { "规则已删除" }
            val groupId = resolveGroup(draft.key.groupName)
            dao.updateReplace(id, draft.name.trim(), draft.pattern, draft.replacement, draft.isRegex, groupId)
        }
    }

    suspend fun toggleRule(id: String) = database.withTransaction {
        val rule = dao.replaceRule(id) ?: return@withTransaction
        if (!rule.enabled) {
            val groupName = dao.replaceGroup(rule.groupId)?.name.orEmpty()
            ReplaceRuleDraft(rule.name, rule.pattern, rule.replacement, rule.isRegex, groupName).validationError()?.let {
                throw IllegalArgumentException(it)
            }
        }
        dao.toggleReplace(id)
    }

    suspend fun importRules(preview: ReplaceImportPreview, selection: ReplaceImportSelection) = database.withTransaction {
        val current = ReplaceImportPreview.build(preview.entries.map { it.rule }, dao.replaces().map { it.toModel() },
            dao.replaceGroups().map { it.toModel() })
        val plan = preview.planImport(current, selection)
        appendRules(plan.added.map { entry ->
            entry.rule.copy(enabled = entry.enabledOnImport)
        })
        for (entry in plan.overwritten) {
            val rule = entry.updatedRule()
            dao.overwriteImportedReplace(rule.id, rule.name, rule.replacement, rule.enabled)
        }
        plan
    }

    fun preparePackRules(drafts: List<ReplaceRuleDraft>, checkCancelled: () -> Unit): List<PreparedPackRule> =
        drafts.distinctBy { it.copy(name = it.name.trim(), groupName = it.key.groupName) }.map { draft ->
            checkCancelled()
            val (safe, error) = draft.forPackStorage()
            PreparedPackRule(draft, safe, error)
        }

    // Called within the voice-pack installation transaction, alongside the pack row and its speakers.
    suspend fun packRules(packId: String, rules: List<PreparedPackRule>): List<ReplaceRuleRow> {
        val position = dao.nextReplacePosition()
        val groupNames = dao.replaceGroups().associate { it.id to it.name }
        val incoming = rules.map { it.original }
        val previous = matchPreviousPackRules(incoming, dao.replacesForPack(packId).map { it.toModel() }, groupNames)
        return rules.mapIndexed { index, (draft, safe, error) ->
            val old = previous[index]
            if (error != null) {
                RuntimeLog.failure("Replace", "导入时停用替换规则", IllegalArgumentException(error),
                    "语音包 $packId 的规则「${draft.name.take(200)}」", level = "WARN")
            }
            safe.copy(enabled = error == null && (old?.enabled ?: draft.enabled)).toRule(
                old?.id ?: UUID.randomUUID().toString(),
                old?.groupId ?: resolveGroup(safe.key.groupName),
                old?.position ?: (position + index),
                packId
            ).toRow()
        }
    }

    suspend fun resolveGroup(name: String): String = dao.replaceGroupByName(name)?.id ?: insertGroup(name)

    private suspend fun insertGroup(name: String, enabled: Boolean = true, collapsed: Boolean = false): String {
        val id = if (name == ReplaceGroup.UNGROUPED_NAME) ReplaceGroup.UNGROUPED_ID else UUID.randomUUID().toString()
        dao.insertReplaceGroup(ReplaceGroup(id, name, enabled, collapsed, dao.nextReplaceGroupPosition()).toRow())
        return id
    }

    private suspend fun appendRules(drafts: List<ReplaceRuleDraft>) {
        if (drafts.isEmpty()) return
        val position = dao.nextReplacePosition()
        val groupIds = mutableMapOf<String, String>()
        dao.insertReplaces(drafts.mapIndexed { index, draft ->
            val name = draft.key.groupName
            val groupId = groupIds[name] ?: resolveGroup(name).also { groupIds[name] = it }
            draft.toRule(UUID.randomUUID().toString(), groupId, position + index).toRow()
        })
    }

    private fun ReplaceRuleDraft.toRule(id: String, groupId: String, position: Long, packId: String? = null) =
        ReplaceRule(id, name.trim(), pattern, replacement, isRegex, enabled, groupId, position, packId)
}

internal fun ReplaceRuleDraft.forPackStorage(previous: ReplaceRule? = null): Pair<ReplaceRuleDraft, String?> {
    val error = validationError()
    val safe = if (lengthError() == null) this else copy(
        name = name.take(ReplaceRuleDraft.MAX_NAME_LENGTH),
        // A draft with truncated content must be repaired before it can be enabled.
        pattern = "",
        replacement = replacement.take(ReplaceProcessor.MAX_REPLACEMENT_LENGTH),
        groupName = groupName.takeIf { ReplaceRuleDraft.groupLengthError(it) == null }.orEmpty()
    )
    return safe.copy(enabled = error == null && (previous?.enabled ?: enabled)) to error
}

internal fun matchPreviousPackRules(
    incoming: List<ReplaceRuleDraft>,
    previous: List<ReplaceRule>,
    groupNames: Map<String, String>
): Map<Int, ReplaceRule> {
    val remaining = previous.sortedWith(compareBy(ReplaceRule::position, ReplaceRule::id))
        .groupBy { it.pattern to it.isRegex }
        .mapValues { (_, rules) -> rules.toMutableList() }
    val matches = mutableMapOf<Int, ReplaceRule>()
    incoming.forEachIndexed { index, draft ->
        val candidates = remaining[draft.pattern to draft.isRegex] ?: return@forEachIndexed
        val exact = candidates.indexOfFirst {
            groupNames[it.groupId] == draft.key.groupName &&
                it.name == draft.name.trim() && it.replacement == draft.replacement
        }
        if (exact >= 0) matches[index] = candidates.removeAt(exact)
    }
    incoming.forEachIndexed { index, draft ->
        if (index in matches) return@forEachIndexed
        val candidates = remaining[draft.pattern to draft.isRegex] ?: return@forEachIndexed
        val exact = candidates.indexOfFirst { groupNames[it.groupId] == draft.key.groupName }
        if (exact >= 0) matches[index] = candidates.removeAt(exact)
    }
    incoming.forEachIndexed { index, draft ->
        if (index in matches) return@forEachIndexed
        remaining[draft.pattern to draft.isRegex]?.removeFirstOrNull()?.let { matches[index] = it }
    }
    return matches
}

internal data class PreparedPackRule(val original: ReplaceRuleDraft, val safe: ReplaceRuleDraft, val error: String?)
