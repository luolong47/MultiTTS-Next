package com.multitts.next.data

import com.multitts.next.model.ReplaceRuleDraft
import com.multitts.next.data.storage.forPackStorage
import com.multitts.next.data.storage.matchPreviousPackRules
import com.multitts.next.engine.ReplaceProcessor
import com.multitts.next.model.ReplaceGroup
import com.multitts.next.model.ReplaceRule
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplaceRuleHardeningTest {
    private val group = ReplaceGroup("g", "默认", collapsed = true)
    private val draft = ReplaceRuleDraft("测试规则", "甲", "乙", groupName = group.name)
    private val rule = ReplaceRule("id", draft.name, draft.pattern, draft.replacement, groupId = group.id)

    @Test
    fun validatesFieldBoundariesAndRejectsOversizeBeforeDeduplication() {
        val limit = draft.copy(name = "名".repeat(200), pattern = "源".repeat(4000),
            replacement = "词".repeat(4000), groupName = "组".repeat(80))
        assertNull(limit.validationError())
        val oversized = listOf(limit.copy(name = limit.name + "名"), limit.copy(pattern = limit.pattern + "源"),
            limit.copy(replacement = limit.replacement + "词"), limit.copy(groupName = limit.groupName + "组"))
        val preview = ReplaceImportPreview.build(oversized + limit, emptyList(), emptyList())
        assertEquals(4, preview.rejectedCount)
        assertEquals(1, preview.addedCount)
        assertEquals(0, preview.skippedCount)
        for (invalid in oversized) {
            assertNotNull(invalid.validationError())
            val (safe, error) = invalid.forPackStorage()
            assertFalse(safe.enabled)
            assertNotNull(error)
            assertNull(safe.lengthError())
            assertNotNull(safe.validationError())
        }
    }

    @Test
    fun importDeduplicatesOnlyGlobalRulesAndAppliesOnAnotherPack() {
        val packRule = rule.copy(packId = "a")
        val preview = ReplaceImportPreview.build(listOf(draft, draft), listOf(packRule), listOf(group))
        assertEquals(listOf(false, true), preview.entries.map { it.duplicate })
        val global = rule.copy(id = "global", replacement = "丙")
        val conflict = ReplaceImportPreview.build(listOf(draft), listOf(packRule, global), listOf(group))
            .entries.single()
        assertEquals(global, conflict.currentRule)
        assertFalse(conflict.duplicate)
        assertEquals("丙", ReplaceProcessor.combinedText("甲",
            ReplaceProcessor.rulesForPack(listOf(packRule, global), "b", listOf(group))).text)
    }

    @Test
    fun identicalLocalMatchDoesNotHideOtherEntriesWithTheSameKey() {
        val conflicting = draft.copy(name = "冲突版本", replacement = "新词", enabled = false)
        val alternative = conflicting.copy(replacement = "其他版本")
        val drafts = listOf(draft, conflicting, conflicting, alternative)
        val preview = ReplaceImportPreview.build(drafts, listOf(rule), listOf(group))

        assertEquals(listOf(true, false, true, false), preview.entries.map { it.duplicate })
        assertEquals(listOf(null, rule, null, rule), preview.entries.map { it.currentRule })
        assertEquals(0, preview.addedCount)
        val selected = preview.planImport(preview, ReplaceImportSelection(emptySet(), mapOf(rule.id to 3)))
        assertEquals(alternative, selected.overwritten.single().rule)
        assertEquals(3, selected.skippedCount)

        val newRules = ReplaceImportPreview.build(drafts, emptyList(), emptyList())
        assertEquals(3, newRules.addedCount)
        assertEquals(1, newRules.skippedCount)
    }

    @Test
    fun importsOnlySelectedConflictsAndRechecksTargetsAgainstCurrentRules() {
        val unchanged = rule.copy(id = "unchanged", pattern = "不变", enabled = false)
        val anotherConflict = rule.copy(id = "another", pattern = "跳过", position = 8)
        val locals = listOf(rule.copy(position = 6), unchanged, anotherConflict)
        val drafts = listOf(
            draft.copy(name = "新名称", enabled = false),
            draft.copy(pattern = unchanged.pattern, enabled = unchanged.enabled),
            draft.copy(pattern = anotherConflict.pattern, replacement = "新文"),
            draft.copy(pattern = "新增"),
            draft.copy(isRegex = true),
            draft.copy(groupName = "另一组")
        )
        val preview = ReplaceImportPreview.build(drafts, locals, listOf(group))
        assertEquals(3, preview.addedCount)
        assertEquals(1, preview.skippedCount)
        assertEquals(listOf("id", "another"), preview.entries.mapNotNull { it.currentRule?.id })
        val initial = ReplaceImportSelection(ReplaceImportSections(preview).newEntries)
        val default = preview.planImport(preview, initial)
        assertEquals(3, default.added.size)
        assertTrue(default.overwritten.isEmpty())
        assertEquals(3, default.skippedCount)
        val selected = preview.planImport(preview, initial.toggleConflict(rule.id, 0))
        assertEquals(2, selected.skippedCount)
        assertEquals(locals.first().copy(name = "新名称", enabled = false),
            selected.overwritten.single().updatedRule())

        val fresh = ReplaceImportPreview.build(drafts, listOf(locals.first().copy(replacement = "后续本地编辑"),
            unchanged, rule.copy(id = "just-added", pattern = "新增")), listOf(group))
        val applied = preview.planImport(fresh, initial.toggleConflict(rule.id, 0).toggleConflict(anotherConflict.id, 2))
        assertEquals(2, applied.added.size)
        assertTrue(applied.overwritten.isEmpty())
        assertEquals(4, applied.skippedCount)
    }

    @Test
    fun importsOnlySelectedNewEntriesStillNewAtConfirmation() {
        val drafts = listOf(draft, draft.copy(pattern = "取消勾选"), draft.copy(pattern = "仍可新增"))
        val preview = ReplaceImportPreview.build(drafts, emptyList(), emptyList())
        val selection = ReplaceImportSelection(ReplaceImportSections(preview).newEntries).toggleNew(1)
        val fresh = ReplaceImportPreview.build(drafts, listOf(rule), listOf(group))
        val applied = preview.planImport(fresh, selection)
        assertEquals(listOf(drafts[2]), applied.added.map { it.rule })
        assertTrue(applied.overwritten.isEmpty())
        assertEquals(2, applied.skippedCount)
    }

    @Test
    fun sameContentWithDifferentEnabledStateIsAConflict() {
        val preview = ReplaceImportPreview.build(listOf(draft.copy(enabled = false)), listOf(rule), listOf(group))
        val entry = preview.entries.single()
        assertFalse(entry.duplicate)
        assertEquals(rule, entry.currentRule)
        assertTrue(entry.changesEnabled)
    }

    @Test
    fun sectionsOmitEmptyCategoriesForPureNewAndAllSkippedImports() {
        val pureNew = ReplaceImportPreview.build(listOf(draft, draft.copy(pattern = "另一个")), emptyList(), emptyList())
        val newSections = ReplaceImportSections(pureNew)
        assertTrue(newSections.skipped.isEmpty())
        assertTrue(newSections.conflicts.isEmpty())
        assertEquals(setOf(0, 1), newSections.newEntries)
        val newSelection = ReplaceImportSelection(newSections.newEntries)
        assertEquals(2, newSelection.count)
        assertFalse(newSelection.requiresConfirmation)
        assertEquals(0, newSelection.toggleAllNew(newSections.newEntries).count)

        val tooLong = draft.copy(pattern = "甲".repeat(4001))
        val skipped = ReplaceImportPreview.build(listOf(draft, tooLong), listOf(rule), listOf(group))
        val skippedSections = ReplaceImportSections(skipped)
        assertEquals(listOf(0, 1), skippedSections.skipped)
        assertTrue(skippedSections.newEntries.isEmpty())
        assertTrue(skippedSections.conflicts.isEmpty())
        val empty = ReplaceImportSelection(skippedSections.newEntries)
        assertEquals(0, empty.count)
        val plan = skipped.planImport(skipped, empty)
        assertTrue(plan.added.isEmpty())
        assertTrue(plan.overwritten.isEmpty())
        assertEquals(1, plan.skippedCount)
        assertEquals(1, plan.rejectedCount)
    }

    @Test
    fun matchesMovedPackRulesAndDisambiguatesGroupAndRegex() {
        val moved = rule.copy(packId = "a", enabled = false, groupId = "user-group")
        val samePattern = rule.copy(id = "same", packId = "a", groupId = "other")
        val regex = rule.copy(id = "regex", packId = "a", isRegex = true)
        val incoming = listOf(draft.copy(name = "新名称", replacement = "新词"),
            draft.copy(groupName = "另一组"), draft.copy(isRegex = true), draft.copy(pattern = "新增"))
        val matched = matchPreviousPackRules(incoming, listOf(moved, samePattern, regex),
            mapOf(group.id to group.name, "other" to "另一组", "user-group" to "手动分组"))
        assertEquals(mapOf(0 to moved, 1 to samePattern, 2 to regex), matched)
        assertFalse(matched.getValue(0).enabled)
        assertEquals("user-group", matched.getValue(0).groupId)
    }

    @Test
    fun validatesPackUpdatesBeforePreservingSwitchState() {
        val updated = draft.copy(name = "最新规则", replacement = "丙")
        val (off, error) = updated.forPackStorage(rule.copy(enabled = false))
        assertNull(error)
        assertFalse(off.enabled)
        assertEquals("最新规则", off.name)
        assertEquals("丙", off.replacement)
        assertTrue(updated.copy(enabled = false).forPackStorage(rule).first.enabled)
        assertTrue(updated.forPackStorage().first.enabled)
        val (invalid, invalidError) = updated.copy(pattern = "[", isRegex = true).forPackStorage(rule)
        assertFalse(invalid.enabled)
        assertNotNull(invalidError)
    }

    @Test
    fun temporarilyExpandsMatchingGroupsWithoutChangingStoredCollapseState() {
        assertFalse(visibleReplaceGroups(listOf(group), listOf(rule), "").single().expanded)
        val match = visibleReplaceGroups(listOf(group), listOf(rule), " 乙 ").single()
        assertTrue(match.expanded)
        assertTrue(match.group.collapsed)
        assertEquals(listOf(rule), match.rules)
        assertTrue(visibleReplaceGroups(listOf(group), listOf(rule), "无匹配").isEmpty())
        assertFalse(visibleReplaceGroups(listOf(group), listOf(rule), "  ").single().expanded)
    }

    @Test
    fun failedConfigurationLoadReleasesSplashAndCanRetry() = runBlocking {
        var attempts = 0
        val load: suspend () -> String = {
            if (++attempts == 1) error("数据库暂不可读")
            "loaded"
        }
        assertTrue(StartupStatus.Loading.showSplash)
        val failed = StartupStatus.Failed(loadStartupConfiguration(load).exceptionOrNull()!!.message!!)
        assertFalse(failed.showSplash)
        assertFalse(MultiTtsUiState(startupStatus = failed).isLoaded)
        assertFalse(failed.copy(retrying = true).showSplash)
        assertEquals("loaded", loadStartupConfiguration(load).getOrThrow())
        assertTrue(MultiTtsUiState(startupStatus = StartupStatus.Ready).isLoaded)
        assertFalse(StartupStatus.Ready.showSplash)
    }
}
