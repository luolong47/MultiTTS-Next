
package com.multitts.next.data

import com.multitts.next.engine.ReplaceProcessor
import com.multitts.next.model.ReplaceGroup
import com.multitts.next.model.ReplaceRule
import com.multitts.next.model.ReplaceRuleDraft

internal fun ReplaceRuleDraft.lengthError(): String? = when {
    name.length > ReplaceRuleDraft.MAX_NAME_LENGTH -> "规则名称最多 ${ReplaceRuleDraft.MAX_NAME_LENGTH} 个字符"
    else -> ReplaceProcessor.fieldLengthError(pattern, replacement) ?: ReplaceRuleDraft.groupLengthError(groupName)
}

fun ReplaceRuleDraft.validationError(): String? = lengthError() ?: when {
    name.isBlank() -> "请输入规则名称"
    else -> ReplaceProcessor.validate(pattern, replacement, isRegex)
}

internal val ReplaceRuleDraft.key: ReplaceRuleKey
    get() = ReplaceRuleKey(ReplaceGroup.normalizedName(groupName), pattern, isRegex)

internal fun ReplaceRuleDraft.Companion.groupLengthError(name: String): String? =
    if (name.length > ReplaceRuleDraft.MAX_GROUP_LENGTH) "分组名称最多 ${ReplaceRuleDraft.MAX_GROUP_LENGTH} 个字符" else null

internal data class ReplaceRuleKey(val groupName: String, val pattern: String, val isRegex: Boolean)

data class ReplaceImportEntry(
    val rule: ReplaceRuleDraft,
    val duplicate: Boolean,
    val error: String?,
    val rejected: Boolean = false,
    val currentRule: ReplaceRule? = null
) {
    internal val isNew: Boolean get() = !duplicate && !rejected && currentRule == null
    internal val enabledOnImport: Boolean get() = rule.enabled && error == null
    internal val changesEnabled: Boolean get() = currentRule?.let { it.enabled != enabledOnImport } ?: false

    internal fun updatedRule(): ReplaceRule = checkNotNull(currentRule).copy(
        name = rule.name.trim(),
        replacement = rule.replacement,
        enabled = enabledOnImport
    )
}

data class ReplaceImportPreview(val entries: List<ReplaceImportEntry>) {
    val addedCount: Int get() = entries.count { it.isNew }
    val skippedCount: Int get() = entries.count { it.duplicate }
    val rejectedCount: Int get() = entries.count { it.rejected }
    val groupNames: List<String> get() = entries.filterNot { it.rejected }.map { it.rule.key.groupName }.distinct()

    internal fun planImport(
        current: ReplaceImportPreview,
        selection: ReplaceImportSelection
    ): ReplaceImportPlan {
        val added = mutableListOf<ReplaceImportEntry>()
        val overwritten = mutableListOf<ReplaceImportEntry>()
        for ((index, reviewed) in entries.withIndex()) {
            val fresh = current.entries[index]
            val target = reviewed.currentRule
            if (index in selection.newEntries && reviewed.isNew && fresh.isNew) {
                added.add(fresh)
            } else if (target != null && selection.conflicts[target.id] == index && target == fresh.currentRule) {
                overwritten.add(fresh)
            }
        }
        val rejected = rejectedCount
        return ReplaceImportPlan(added, overwritten, entries.size - rejected - added.size - overwritten.size, rejected)
    }

    companion object {
        internal fun build(
            drafts: List<ReplaceRuleDraft>,
            rules: List<ReplaceRule>,
            groups: List<ReplaceGroup>
        ): ReplaceImportPreview {
            val groupNames = groups.associate { it.id to it.name }
            val globalByKey = rules.filter { it.packId == null }
                .sortedWith(compareBy(ReplaceRule::position, ReplaceRule::id))
                .groupBy {
                    ReplaceRuleKey(ReplaceGroup.normalizedName(groupNames.getValue(it.groupId)), it.pattern, it.isRegex)
                }
            val seen = hashSetOf<ReplaceRuleDraft>()
            return ReplaceImportPreview(drafts.map { draft ->
                val lengthError = draft.lengthError()
                if (lengthError != null) {
                    ReplaceImportEntry(draft, false, lengthError, rejected = true)
                } else {
                    val key = draft.key
                    val candidates = globalByKey[key].orEmpty()
                    val name = draft.name.trim()
                    val error = draft.validationError()
                    val duplicateInPackage = !seen.add(draft.copy(name = name, groupName = key.groupName))
                    val matchesLocal = candidates.any {
                        it.name == name && it.replacement == draft.replacement && it.enabled == (draft.enabled && error == null)
                    }
                    val duplicate = duplicateInPackage || matchesLocal
                    ReplaceImportEntry(
                        draft, duplicate, error,
                        currentRule = if (duplicate) null else candidates.firstOrNull()
                    )
                }
            })
        }
    }
}

internal class ReplaceImportSections(preview: ReplaceImportPreview) {
    val skipped = preview.entries.indices.filter { preview.entries[it].duplicate || preview.entries[it].rejected }
    val conflicts = preview.entries.indices.filter { preview.entries[it].currentRule != null }
    val conflictOptions = conflicts.groupBy { checkNotNull(preview.entries[it].currentRule).id }
    val newIndices = preview.entries.indices.filter { preview.entries[it].isNew }
    val newEntries = newIndices.toSet()
}

internal data class ReplaceImportSelection(
    val newEntries: Set<Int>,
    val conflicts: Map<String, Int> = emptyMap()
) {
    val count: Int get() = newEntries.size + conflicts.size
    val requiresConfirmation: Boolean get() = conflicts.isNotEmpty()
    val actionLabel: String get() = "确认导入 $count 条"

    fun toggleNew(index: Int) = copy(newEntries = if (index in newEntries) newEntries - index else newEntries + index)

    fun toggleAllNew(options: Set<Int>) = copy(newEntries = if (newEntries == options) emptySet() else options)

    fun invertNew(options: Set<Int>) = copy(newEntries = options - newEntries)

    fun toggleConflict(id: String, index: Int) =
        copy(conflicts = if (conflicts[id] == index) conflicts - id else conflicts + (id to index))

    // Select at most one variant per local rule. Keep the user's existing choice when selecting all.
    fun toggleAllConflicts(options: Map<String, List<Int>>) = copy(
        conflicts = if (conflicts.keys == options.keys) emptyMap()
            else options.mapValues { (id, indices) -> conflicts[id] ?: indices.first() }
    )

    fun invertConflicts(options: Map<String, List<Int>>) = copy(
        conflicts = buildMap {
            for ((id, indices) in options) {
                indices.firstOrNull { it != conflicts[id] }?.let { put(id, it) }
            }
        }
    )
}

internal data class ReplaceImportPlan(
    val added: List<ReplaceImportEntry>,
    val overwritten: List<ReplaceImportEntry>,
    val skippedCount: Int,
    val rejectedCount: Int
)

data class ReplaceGroupView(
    val group: ReplaceGroup,
    val rules: List<ReplaceRule>,
    val totalCount: Int,
    val enabledCount: Int,
    val searchExpanded: Boolean = false
) {
    val canDelete: Boolean get() = !group.isUngrouped || totalCount == 0
    val expanded: Boolean get() = searchExpanded || !group.collapsed
}

internal fun visibleReplaceGroups(
    groups: List<ReplaceGroup>,
    rules: List<ReplaceRule>,
    search: String
): List<ReplaceGroupView> {
    val byGroup = rules.groupBy { it.groupId }
    val byPosition = compareBy(ReplaceRule::position, ReplaceRule::id)
    val query = search.trim()
    return groups.sortedWith(compareBy(ReplaceGroup::position, ReplaceGroup::id)).mapNotNull { group ->
        val members = byGroup[group.id].orEmpty()
        val matching = if (query.isEmpty()) members else members.filter {
            it.name.contains(query, ignoreCase = true) ||
                it.pattern.contains(query, ignoreCase = true) ||
                it.replacement.contains(query, ignoreCase = true)
        }
        if (query.isNotEmpty() && matching.isEmpty()) return@mapNotNull null
        ReplaceGroupView(group, matching.sortedWith(byPosition), members.size, members.count { it.enabled },
            searchExpanded = query.isNotEmpty())
    }
}

data class ReplaceTemplate(val draft: ReplaceRuleDraft, val testText: String)

object ReplaceTemplates {
    val all = listOf(
        template("多音字", "银行的行", "银行", "银杭", "他去了银行。"),
        template("多音字", "重量的重", "重量", "众量", "货物的重量超标了。"),
        template("英文缩写转中文", "AI 转中文", "AI", "人工智能", "这家公司用 AI 改善阅读体验。"),
        template("英文缩写转中文", "CPU 转中文", "CPU", "中央处理器", "这台电脑更换了 CPU。"),
        template("数字与正则", "百分比转中文", "([0-9]+(?:\\.[0-9]+)?)%", "百分之$1", "完成度达到 99.5%。", true),
        template("数字与正则", "数字区间横杠读到", "([0-9]+)-([0-9]+)", "$1到$2", "请选择 3-5 人加入。", true),
        template("数字与正则", "去掉括号内注释", "（[^）]*）|\\([^)]*\\)", "", "他走进了房间（此处删减）。", true),
        template("符号清理", "去掉书名号", "[《》]", "", "她读完了《红楼梦》。", true),
        template("符号清理", "去掉装饰分割线", "[-—=*_~·]{3,}", "", "前情回顾———新的故事。", true)
    )

    private fun template(group: String, name: String, pattern: String, replacement: String, text: String, regex: Boolean = false) =
        ReplaceTemplate(ReplaceRuleDraft(name, pattern, replacement, regex, group), text)
}
