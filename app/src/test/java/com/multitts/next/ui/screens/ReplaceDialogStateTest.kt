package com.multitts.next.ui.screens

import androidx.compose.runtime.saveable.SaverScope
import com.multitts.next.data.ReplaceImportEntry
import com.multitts.next.data.ReplaceImportSelection
import com.multitts.next.model.ReplaceRuleDraft
import com.multitts.next.model.ReplaceGroup
import com.multitts.next.model.ReplaceRule
import com.multitts.next.ui.DuplicatePackAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplaceDialogStateTest {
    private val scope = SaverScope { it is String || it is Boolean || it is Long }

    @Test
    fun editorSelectionAndUnsavedDraftCanBeRestored() {
        val initial = ReplaceRuleDraft("名称", "旧词", "替换")
        val dialog = ReplaceDialog.RuleEditor("rule", initial, "甲\n测试文本")
        val draft = initial.copy(pattern = "(a+)+b", isRegex = true, groupName = "分组", enabled = false)
        assertEquals(dialog, ReplaceDialogSaver.restore(with(ReplaceDialogSaver) { scope.save(dialog) }!!))
        assertEquals(draft, ReplaceRuleDraftSaver.restore(with(ReplaceRuleDraftSaver) { scope.save(draft) }!!))
    }

    @Test
    fun newAndExistingGroupEditorCanBeRestored() {
        for (dialog in listOf(ReplaceDialog.GroupEditor(), ReplaceDialog.GroupEditor(
            ReplaceGroup("g", "待编辑", enabled = false, collapsed = true, position = 8)
        ))) {
            assertEquals(dialog, ReplaceDialogSaver.restore(with(ReplaceDialogSaver) { scope.save(dialog) }!!))
        }
    }

    @Test
    fun savesBoundedEditorGroupAndCombinedTestText() {
        val oversized = "甲".repeat(500_000)
        val draft = ReplaceRuleDraft(oversized, oversized, oversized, true, oversized, false)
        val bounded = ReplaceRuleDraft("甲".repeat(200), "甲".repeat(4000), "甲".repeat(4000), true,
            "甲".repeat(80), false)
        val editor = ReplaceDialog.RuleEditor("rule", draft, oversized)
        val restored = ReplaceDialogSaver.restore(with(ReplaceDialogSaver) { scope.save(editor) }!!)
        assertEquals(editor.copy(draft = bounded, testText = "甲".repeat(4000)), restored)
        assertEquals(bounded, ReplaceRuleDraftSaver.restore(with(ReplaceRuleDraftSaver) { scope.save(draft) }!!))
        assertEquals("甲".repeat(4000), limitReplaceTestText(oversized))
        val savedTest = with(ReplaceTestTextSaver) { scope.save(oversized) }!!
        assertEquals("甲".repeat(4000), savedTest)
        assertEquals(savedTest, ReplaceTestTextSaver.restore(oversized))
        val group = ReplaceGroup("g", oversized)
        val dialog = ReplaceDialog.GroupEditor(group)
        assertEquals(dialog.copy(group = group.copy(name = "甲".repeat(80))),
            ReplaceDialogSaver.restore(with(ReplaceDialogSaver) { scope.save(dialog) }!!))
    }

    @Test
    fun bulkSelectionAndInversionAffectOnlyTheTargetSection() {
        val newEntries = setOf(3, 4, 5)
        val conflicts = mapOf("a" to listOf(0, 2), "b" to listOf(1))
        val initial = ReplaceImportSelection(newEntries)
        assertFalse(initial.requiresConfirmation)
        assertEquals("确认导入 3 条", initial.actionLabel)
        val withConflict = initial.toggleConflict("a", 2)
        assertTrue(withConflict.requiresConfirmation)
        assertEquals("确认导入 4 条", withConflict.actionLabel)
        val noNew = withConflict.toggleAllNew(newEntries)
        assertTrue(noNew.newEntries.isEmpty())
        assertEquals(withConflict.conflicts, noNew.conflicts)
        assertEquals(withConflict, noNew.toggleAllNew(newEntries))
        assertEquals(noNew.copy(newEntries = setOf(4)), withConflict.toggleNew(4).invertNew(newEntries))

        val someNew = withConflict.toggleNew(4)
        val allConflicts = someNew.toggleAllConflicts(conflicts)
        assertEquals(mapOf("a" to 2, "b" to 1), allConflicts.conflicts)
        assertEquals(someNew.newEntries, allConflicts.newEntries)
        assertEquals(someNew.copy(conflicts = emptyMap()), allConflicts.toggleAllConflicts(conflicts))
        assertEquals(someNew.copy(conflicts = mapOf("a" to 0)), allConflicts.invertConflicts(conflicts))
    }

    @Test
    fun conflictingVariantsOfTheSameLocalRuleStayMutuallyExclusive() {
        val options = mapOf("a" to listOf(0, 1, 2))
        val initial = ReplaceImportSelection(emptySet())
        assertEquals(0, initial.count)
        val first = initial.toggleConflict("a", 0)
        val alternate = first.toggleConflict("a", 1)
        assertEquals(1, alternate.count)
        assertEquals(mapOf("a" to 1), alternate.conflicts)
        assertEquals(initial, alternate.toggleConflict("a", 1))
        assertEquals(first, alternate.invertConflicts(options))
        assertEquals(first, initial.toggleAllConflicts(options))
        assertEquals(initial, first.toggleAllConflicts(options))
    }

    @Test
    fun conflictComparesCurrentStateWithEffectiveImportedState() {
        val draft = ReplaceRuleDraft("导入规则", "甲", "新词")
        val local = ReplaceRule("local", "本地规则", "甲", "旧词", enabled = false)
        val enabled = ReplaceImportEntry(draft, duplicate = false, error = null, currentRule = local)
        assertTrue(enabled.enabledOnImport)
        assertTrue(enabled.changesEnabled)

        val disabled = enabled.copy(error = "正则表达式语法有误")
        assertFalse(disabled.enabledOnImport)
        assertFalse(disabled.changesEnabled)
        assertTrue(disabled.copy(currentRule = local.copy(enabled = true)).changesEnabled)
    }

    @Test
    fun duplicatePackPromotesCoexistAndKeepsOverwriteSecondary() {
        val (coexist, overwrite) = DuplicatePackAction.entries
        assertEquals("作为新包共存（自动顺延编号）", coexist.label)
        assertTrue(coexist.primary)
        assertFalse(coexist.overwrite)
        assertEquals("覆盖更新原包", overwrite.label)
        assertFalse(overwrite.primary)
        assertTrue(overwrite.overwrite)
    }
}
