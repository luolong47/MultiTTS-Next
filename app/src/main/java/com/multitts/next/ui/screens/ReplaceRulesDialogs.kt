package com.multitts.next.ui.screens

import com.multitts.next.ui.theme.FintechStroke

import androidx.compose.foundation.background
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.multitts.next.data.MainViewModel
import com.multitts.next.data.MultiTtsUiState
import com.multitts.next.data.ReplaceGroupView
import com.multitts.next.data.ReplaceImportEntry
import com.multitts.next.data.ReplaceImportPreview
import com.multitts.next.data.ReplaceImportSections
import com.multitts.next.data.ReplaceImportSelection
import com.multitts.next.model.ReplaceRuleDraft
import com.multitts.next.data.groupLengthError
import com.multitts.next.data.key
import com.multitts.next.data.lengthError
import com.multitts.next.data.validationError
import com.multitts.next.data.ReplaceTemplate
import com.multitts.next.data.ReplaceTemplates
import com.multitts.next.engine.ReplaceProcessor
import com.multitts.next.model.ReplaceGroup
import com.multitts.next.model.ReplaceRule
import com.multitts.next.ui.components.FintechScrollList
import com.multitts.next.ui.components.FluidCardAction
import com.multitts.next.ui.components.FluidCardActions
import com.multitts.next.ui.components.ActionMenu
import com.multitts.next.ui.components.ActionMenuItem
import com.multitts.next.ui.components.FintechCheckbox
import com.multitts.next.ui.components.FintechTextField
import com.multitts.next.ui.components.springBounce
import com.multitts.next.ui.components.FluidCardDialog
import com.multitts.next.ui.components.FluidCardMessage
import com.multitts.next.ui.components.IosSwitch
import com.multitts.next.ui.theme.LocalFintechColors
import com.multitts.next.ui.theme.FintechRadii
import com.multitts.next.ui.theme.FintechSpacing
import com.multitts.next.ui.theme.FintechTypography
import com.multitts.next.ui.theme.FintechDimensions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private val GroupMenuWidth = 180.dp
private val GroupMenuMaxHeight = 240.dp
private const val DialogHeightFraction = 0.85f

internal sealed interface ReplaceDialog {
    data class RuleEditor(
        val id: String? = null,
        val draft: ReplaceRuleDraft = ReplaceRuleDraft(),
        val testText: String,
        val fromTemplate: Boolean = false
    ) : ReplaceDialog
    data class GroupEditor(val group: ReplaceGroup? = null) : ReplaceDialog
    data class DeleteRule(val rule: ReplaceRule) : ReplaceDialog
    data class DeleteGroup(val section: ReplaceGroupView) : ReplaceDialog
    data class Import(val preview: ReplaceImportPreview) : ReplaceDialog
    data object Test : ReplaceDialog
    data object Templates : ReplaceDialog
}

private fun ReplaceRuleDraft.saveFields(): List<Any> =
    listOf(
        name.take(ReplaceRuleDraft.MAX_NAME_LENGTH),
        pattern.take(ReplaceProcessor.MAX_PATTERN_LENGTH),
        replacement.take(ReplaceProcessor.MAX_REPLACEMENT_LENGTH),
        isRegex,
        groupName.take(ReplaceRuleDraft.MAX_GROUP_LENGTH),
        enabled
    )

private const val MAX_REPLACE_TEST_LENGTH = 4000

internal fun limitReplaceTestText(text: String): String = text.take(MAX_REPLACE_TEST_LENGTH)

internal val ReplaceTestTextSaver = Saver<String, String>(
    save = { limitReplaceTestText(it) },
    restore = ::limitReplaceTestText
)

private val ReplaceGroupNameSaver = Saver<String, String>(
    save = { it.take(ReplaceRuleDraft.MAX_GROUP_LENGTH) },
    restore = { it.take(ReplaceRuleDraft.MAX_GROUP_LENGTH) }
)

private fun List<Any>.restoreDraft(offset: Int = 0) = ReplaceRuleDraft(
    this[offset] as String, this[offset + 1] as String, this[offset + 2] as String,
    this[offset + 3] as Boolean, this[offset + 4] as String, this[offset + 5] as Boolean
)

internal val ReplaceRuleDraftSaver = listSaver<ReplaceRuleDraft, Any>(
    save = { it.saveFields() }, restore = { it.restoreDraft() }
)

internal val ReplaceDialogSaver = listSaver<ReplaceDialog?, Any>(
    save = { dialog ->
        when (dialog) {
            is ReplaceDialog.RuleEditor ->
                listOf("rule", dialog.id.orEmpty(), limitReplaceTestText(dialog.testText)) + dialog.draft.saveFields() + dialog.fromTemplate
            is ReplaceDialog.GroupEditor -> dialog.group?.let {
                listOf("group", it.id, it.name.take(ReplaceRuleDraft.MAX_GROUP_LENGTH), it.enabled, it.collapsed, it.position)
            } ?: listOf("group")
            ReplaceDialog.Test -> listOf("test")
            ReplaceDialog.Templates -> listOf("templates")
            else -> emptyList()
        }
    },
    restore = {
        when (it.firstOrNull()) {
            "rule" -> ReplaceDialog.RuleEditor(
                (it[1] as String).ifEmpty { null }, it.restoreDraft(3), limitReplaceTestText(it[2] as String), it.getOrNull(9) == true
            )
            "group" -> ReplaceDialog.GroupEditor(if (it.size == 1) null else ReplaceGroup(
                it[1] as String, it[2] as String, it[3] as Boolean, it[4] as Boolean, it[5] as Long
            ))
            "test" -> ReplaceDialog.Test
            "templates" -> ReplaceDialog.Templates
            else -> null
        }
    }
)

@Composable
internal fun ReplaceRulesDialog(
    dialog: ReplaceDialog?,
    state: MultiTtsUiState,
    viewModel: MainViewModel,
    onSelectTemplate: (ReplaceTemplate) -> Unit,
    onDismiss: () -> Unit
) {
    // Keep the heading paired with the retained dialog during the exit animation.
    var lastDialog by remember { mutableStateOf<ReplaceDialog?>(null) }
    SideEffect { if (dialog != null) lastDialog = dialog }
    val displayedDialog = dialog ?: lastDialog ?: return
    val (title, icon) = when (val page = displayedDialog) {
        is ReplaceDialog.RuleEditor -> (if (page.id == null) "新增替换规则" else "编辑替换规则") to Icons.Rounded.Edit
        is ReplaceDialog.GroupEditor -> (if (page.group == null) "新建分组" else "编辑分组") to Icons.Rounded.FolderOpen
        is ReplaceDialog.DeleteRule -> "删除规则" to Icons.Rounded.DeleteOutline
        is ReplaceDialog.DeleteGroup -> "删除分组" to Icons.Rounded.DeleteOutline
        is ReplaceDialog.Import -> "导入预览确认" to Icons.Rounded.FolderOpen
        ReplaceDialog.Test -> "组合测试与试听" to Icons.Rounded.PlayArrow
        ReplaceDialog.Templates -> "预置模板库" to Icons.Rounded.AutoAwesome
    }
    val cardModifier = if (displayedDialog == ReplaceDialog.Templates || displayedDialog is ReplaceDialog.Import) {
        val screenHeight = LocalConfiguration.current.screenHeightDp.dp
        Modifier.heightIn(max = screenHeight * DialogHeightFraction)
    } else Modifier
    FluidCardDialog(dialog, title, icon, onDismiss, resizeForKeyboard = true, cardModifier = cardModifier) { page ->
        key(page) {
            when (page) {
                is ReplaceDialog.RuleEditor -> ReplaceRuleEditor(page, state.replaceGroups, viewModel, onDismiss)
                is ReplaceDialog.GroupEditor -> ReplaceGroupEditor(page.group, state.replaceGroups, viewModel, onDismiss)
                is ReplaceDialog.DeleteRule -> {
                    FluidCardMessage("确定删除规则「${page.rule.name}」吗？")
                    FluidCardActions("删除规则", onDismiss) { viewModel.deleteReplaceRule(page.rule.id); onDismiss() }
                }
                is ReplaceDialog.DeleteGroup -> {
                    val section = page.section
                    val detail = if (section.totalCount == 0) "当前分组有 0 条规则。"
                        else "组内 ${section.totalCount} 条规则将移入「未分组」。"
                    FluidCardMessage("确定删除分组「${section.group.name}」吗？$detail")
                    FluidCardActions("删除分组", onDismiss) { viewModel.deleteReplaceGroup(section.group.id); onDismiss() }
                }
                is ReplaceDialog.Import -> ReplaceImportConfirmation(page.preview, state.replaceImportBusy,
                    viewModel::confirmReplaceImport, onDismiss)
                ReplaceDialog.Test -> CombinedReplaceTest(state, viewModel)
                ReplaceDialog.Templates -> ReplaceTemplateList(onSelectTemplate, onDismiss)
            }
        }
    }
}

@Composable
private fun ColumnScope.ReplaceRuleEditor(
    editor: ReplaceDialog.RuleEditor,
    groups: List<ReplaceGroup>,
    viewModel: MainViewModel,
    onDismiss: () -> Unit
) {
    var draft by rememberSaveable(stateSaver = ReplaceRuleDraftSaver) { mutableStateOf(editor.draft) }
    var testText by rememberSaveable(stateSaver = ReplaceTestTextSaver) {
        mutableStateOf(limitReplaceTestText(editor.testText))
    }
    val lengthError = draft.lengthError()
    val pattern = draft.pattern
    val replacement = draft.replacement
    val isRegex = draft.isRegex
    var preview by remember(pattern, replacement, isRegex, testText, lengthError) {
        mutableStateOf<ReplaceProcessor.Preview?>(null)
    }
    LaunchedEffect(pattern, replacement, isRegex, testText, lengthError) {
        if (pattern.isBlank() || lengthError != null) return@LaunchedEffect
        delay(150)
        preview = withContext(Dispatchers.Default) {
            val context = currentCoroutineContext()
            ReplaceProcessor.preview(testText, pattern, replacement, isRegex, context::ensureActive)
        }
    }
    val result = preview
    val error = lengthError ?: result?.error

    ScrollableDialogContent {
        ReplaceField("规则名称（必填）", draft.name) { draft = draft.copy(name = it) }
        ReplaceField("原词 / 正则（必填）", pattern) { draft = draft.copy(pattern = it) }
        ReplaceField("替换为（可空）", replacement) { draft = draft.copy(replacement = it) }
        ReplaceField("测试文本", testText, multiline = true) { testText = limitReplaceTestText(it) }
        ConversionResult(text = result?.text.orEmpty(), error = error)
        GroupPicker(draft.groupName, groups) { draft = draft.copy(groupName = it) }
        ReplaceSwitchRow("启用正则表达式", isRegex) { draft = draft.copy(isRegex = it) }
    }
    FluidCardActions("保存", onDismiss, confirmEnabled = draft.name.isNotBlank() && result != null && error == null,
        cancelLabel = if (editor.fromTemplate) "返回模板库" else "取消") {
        viewModel.saveReplaceRule(editor.id, draft, testText)
        onDismiss()
    }
}

@Composable
private fun GroupPicker(name: String, groups: List<ReplaceGroup>, onChange: (String) -> Unit) {
    val menu = remember { MutableTransitionState(false) }
    val colors = LocalFintechColors.current
    ReplaceField("分组（留空归入未分组）", name, trailingIcon = {
        Box {
            Box(Modifier.size(FintechDimensions.TouchTarget).springBounce(role = Role.Button) { menu.targetState = true },
                contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.UnfoldMore, "选择已有分组", tint = colors.textSecondary)
            }
            ActionMenu(menu, width = GroupMenuWidth) {
                Column(Modifier.heightIn(max = GroupMenuMaxHeight).verticalScroll(rememberScrollState())) {
                    val groupNames = listOf(ReplaceGroup.UNGROUPED_NAME) + groups.filterNot { it.isUngrouped }.map { it.name }
                    for (groupName in groupNames) {
                        val selected = name.trim().ifEmpty { ReplaceGroup.UNGROUPED_NAME } == groupName
                        ActionMenuItem(Icons.Rounded.FolderOpen, groupName, selected, colors.brandAccent) {
                            menu.targetState = false
                            onChange(groupName)
                        }
                    }
                }
            }
        }
    }, onChange = onChange)
}

@Composable
private fun ColumnScope.ReplaceGroupEditor(
    group: ReplaceGroup?,
    groups: List<ReplaceGroup>,
    viewModel: MainViewModel,
    onDismiss: () -> Unit
) {
    var name by rememberSaveable(stateSaver = ReplaceGroupNameSaver) { mutableStateOf(group?.name.orEmpty()) }
    var enabled by rememberSaveable { mutableStateOf(group?.enabled ?: true) }
    var expanded by rememberSaveable { mutableStateOf(group?.collapsed != true) }
    val duplicate = groups.any { it.id != group?.id && it.name == name.trim() }
    val error = ReplaceRuleDraft.groupLengthError(name) ?: if (duplicate) "分组名称已存在" else null
    ScrollableDialogContent {
        ReplaceField("组名（必填）", name, readOnly = group?.isUngrouped == true, isError = error != null) { name = it }
        error?.let { ReplaceError(it) }
        FluidCardMessage("分组用于归类和整组开关，手写规则全局生效。")
        ReplaceSwitchRow(if (group == null) "默认启用整组" else "启用整组", enabled) { enabled = it }
        ReplaceSwitchRow(if (group == null) "默认展开" else "展开分组", expanded) { expanded = it }
    }
    FluidCardActions("保存", onDismiss, confirmEnabled = name.isNotBlank() && error == null) {
        if (group == null) viewModel.createReplaceGroup(name, enabled, collapsed = !expanded)
        else viewModel.updateReplaceGroup(group.id, name, enabled, collapsed = !expanded)
        onDismiss()
    }
}

@Composable
private fun ColumnScope.CombinedReplaceTest(state: MultiTtsUiState, viewModel: MainViewModel) {
    var input by rememberSaveable(stateSaver = ReplaceTestTextSaver) { mutableStateOf("") }
    val narrator = state.replaceTestNarrator()
    var preview by remember(input, state.replaces, state.replaceGroups, narrator?.packId) {
        mutableStateOf<ReplaceProcessor.Preview?>(null)
    }
    LaunchedEffect(input, state.replaces, state.replaceGroups, narrator?.packId) {
        if (input.isEmpty()) return@LaunchedEffect
        delay(150)
        preview = withContext(Dispatchers.Default) {
            val context = currentCoroutineContext()
            state.combinedReplaceText(input, context::ensureActive)
        }
    }
    val result = preview
    ScrollableDialogContent {
        ReplaceField("输入文本", input, multiline = true) { input = limitReplaceTestText(it) }
        ConversionResult(text = result?.text.orEmpty(), error = result?.error)
        FluidCardMessage("旁白音色 · ${narrator?.name ?: "未选择"}")
        state.replacePreviewMessage?.let { ReplaceError(it) }
    }
    FluidCardAction(if (state.replacePreviewActive) "停止试听" else "▷ 试听",
        enabled = state.replacePreviewActive || (result != null && result.error == null)) {
        viewModel.toggleCombinedReplacePreview(result?.text.orEmpty())
    }
}

@Composable
private fun ColumnScope.ReplaceTemplateList(onSelectTemplate: (ReplaceTemplate) -> Unit, onDismiss: () -> Unit) {
    val colors = LocalFintechColors.current
    val categories = remember { ReplaceTemplates.all.groupBy { it.draft.groupName } }
    val listState = rememberLazyListState()
    FintechScrollList(
        listState = listState,
        modifier = Modifier.weight(1f, fill = false),
        contentPadding = PaddingValues(horizontal = FintechSpacing.Md),
        verticalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)
    ) {
        categories.forEach { (name, templates) ->
            item(key = "category:$name") {
                Text(name, color = colors.onlineLabelFg, fontWeight = FontWeight.SemiBold, style = FintechTypography.Body)
            }
            items(templates, key = { it.draft.name }) { template ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Sm),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(FintechSpacing.Xs)) {
                        Text(template.draft.name, color = colors.textPrimary, style = FintechTypography.Body, fontWeight = FontWeight.SemiBold)
                        FluidCardMessage(template.testText)
                    }
                    Column(Modifier.weight(0.30f)) {
                        FluidCardAction("添加", primary = false) { onSelectTemplate(template) }
                    }
                }
                HorizontalDivider(Modifier.padding(top = FintechSpacing.Sm), FintechStroke.Hairline, colors.hairline)
            }
        }
    }
    FluidCardAction("关闭", primary = false, onClick = onDismiss)
}

@Composable
private fun ColumnScope.ReplaceImportConfirmation(
    preview: ReplaceImportPreview,
    busy: Boolean,
    onConfirm: (ReplaceImportSelection) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = LocalFintechColors.current
    val sections = remember(preview) { ReplaceImportSections(preview) }
    var selection by remember(preview) { mutableStateOf(ReplaceImportSelection(sections.newEntries)) }
    var showSkipped by remember(preview) { mutableStateOf(false) }
    var showConflicts by remember(preview) { mutableStateOf(true) }
    var showNew by remember(preview) { mutableStateOf(true) }
    var confirming by remember(preview) { mutableStateOf(false) }
    val listState = rememberLazyListState()
    if (confirming) {
        FluidCardMessage("将覆盖本地 ${selection.conflicts.size} 条已有规则，是否继续？")
        FluidCardActions(if (busy) "正在导入…" else "确认覆盖", onCancel = { confirming = false },
            confirmEnabled = !busy, cancelEnabled = !busy, cancelLabel = "返回预览") { onConfirm(selection) }
        return
    }

    val groups = remember(preview, selection) {
        (selection.newEntries + selection.conflicts.values).sorted()
            .map { preview.entries[it].rule.key.groupName }.distinct()
    }
    Column(verticalArrangement = Arrangement.spacedBy(FintechSpacing.Xs)) {
        FluidCardMessage("已选：新增 ${selection.newEntries.size} 条 · 覆盖 ${selection.conflicts.size} 条")
        if (groups.isNotEmpty()) {
            Text("涉及分组 · ${groups.joinToString("、")}", color = colors.textSecondary, style = FintechTypography.Caption,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }

    FintechScrollList(
        listState = listState,
        modifier = Modifier.weight(1f, fill = false),
        contentPadding = PaddingValues(horizontal = FintechSpacing.Md),
        verticalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)
    ) {
        if (sections.skipped.isNotEmpty()) {
            item(key = "skipped") {
                val title = listOfNotNull(
                    "已跳过 ${preview.skippedCount} 条".takeIf { preview.skippedCount > 0 },
                    "无法导入 ${preview.rejectedCount} 条".takeIf { preview.rejectedCount > 0 }
                ).joinToString(" · ")
                ImportSectionHeader(title, showSkipped, busy, { showSkipped = !showSkipped },
                    warning = preview.rejectedCount > 0)
            }
            if (showSkipped) items(sections.skipped, key = { it }) { index ->
                ImportPreviewRow(preview.entries[index], busy)
            }
        }
        if (sections.conflicts.isNotEmpty()) {
            item(key = "conflicts") {
                ImportSectionHeader(
                    "冲突项（已选 ${selection.conflicts.size}/${sections.conflicts.size}）",
                    showConflicts, busy, { showConflicts = !showConflicts },
                    allSelected = selection.conflicts.keys == sections.conflictOptions.keys,
                    onToggleAll = { selection = selection.toggleAllConflicts(sections.conflictOptions) },
                    onInvert = { selection = selection.invertConflicts(sections.conflictOptions) }
                )
            }
            if (showConflicts) items(sections.conflicts, key = { it }) { index ->
                val entry = preview.entries[index]
                val id = checkNotNull(entry.currentRule).id
                ImportPreviewRow(entry, busy, selection.conflicts[id] == index) {
                    selection = selection.toggleConflict(id, index)
                }
            }
        }
        if (sections.newEntries.isNotEmpty()) {
            item(key = "new") {
                ImportSectionHeader(
                    "新增项（已选 ${selection.newEntries.size}/${sections.newEntries.size}）",
                    showNew, busy, { showNew = !showNew },
                    allSelected = selection.newEntries == sections.newEntries,
                    onToggleAll = { selection = selection.toggleAllNew(sections.newEntries) },
                    onInvert = { selection = selection.invertNew(sections.newEntries) }
                )
            }
            if (showNew) items(sections.newIndices, key = { it }) { index ->
                ImportPreviewRow(preview.entries[index], busy, index in selection.newEntries) {
                    selection = selection.toggleNew(index)
                }
            }
        }
    }
    FluidCardActions(if (busy) "正在导入…" else selection.actionLabel, onDismiss,
        confirmEnabled = !busy && selection.count > 0, cancelEnabled = !busy) {
        if (selection.requiresConfirmation) confirming = true else onConfirm(selection)
    }
}

@Composable
private fun ImportSectionHeader(
    title: String,
    expanded: Boolean,
    busy: Boolean,
    onExpand: () -> Unit,
    warning: Boolean = false,
    allSelected: Boolean = false,
    onToggleAll: (() -> Unit)? = null,
    onInvert: (() -> Unit)? = null
) {
    val colors = LocalFintechColors.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(FintechRadii.Control)).background(colors.surfaceSubtle),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            Modifier.weight(1f).springBounce(enabled = !busy, role = Role.Button, onClick = onExpand)
                .heightIn(min = FintechDimensions.CompactTouchTarget).padding(horizontal = FintechSpacing.Xs),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                if (expanded) "收起" else "展开", Modifier.size(FintechDimensions.IconSmall), tint = colors.textSecondary)
            Text(title, color = if (warning) colors.warnFg else colors.textPrimary, style = FintechTypography.Body,
                fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (onToggleAll != null && onInvert != null) {
            ImportSectionAction(if (allSelected) "取消全选" else "全选", !busy, onToggleAll)
            ImportSectionAction("反选", !busy, onInvert)
        }
    }
}

@Composable
private fun ImportSectionAction(label: String, enabled: Boolean, onClick: () -> Unit) {
    val colors = LocalFintechColors.current
    Box(
        Modifier.springBounce(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = FintechDimensions.CompactTouchTarget).padding(horizontal = FintechSpacing.Sm),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = if (enabled) colors.onlineLabelFg else colors.textTertiary,
            style = FintechTypography.Caption, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
private fun ImportPreviewRow(
    entry: ReplaceImportEntry,
    busy: Boolean,
    checked: Boolean = false,
    onToggle: (() -> Unit)? = null
) {
    val colors = LocalFintechColors.current
    val draft = entry.rule
    val current = entry.currentRule
    val toggle = if (onToggle == null) Modifier else Modifier.toggleable(
        value = checked, enabled = !busy, role = Role.Checkbox,
        interactionSource = remember { MutableInteractionSource() }, indication = null,
        onValueChange = { onToggle() }
    )
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(FintechRadii.Control)).then(toggle)
            .padding(start = FintechSpacing.Sm, end = FintechSpacing.Sm, top = FintechSpacing.Sm, bottom = FintechSpacing.Sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(FintechSpacing.Xs)) {
            Text(
                if (current == null) "${draft.name.take(200)} · ${draft.key.groupName.take(80)}"
                else draft.key.groupName,
                color = colors.textPrimary, style = FintechTypography.Body, fontWeight = FontWeight.SemiBold,
                maxLines = 2, overflow = TextOverflow.Ellipsis
            )
            val field = if (draft.isRegex) "正则" else "原词"
            if (current != null) {
                FluidCardMessage("$field · ${draft.pattern}")
                val currentStatus = if (current.enabled) "已启用" else "已停用"
                val importStatus = if (entry.enabledOnImport) "已启用" else "已停用"
                FluidCardMessage("当前内容 · ${current.name}\n替换为 ${current.replacement.ifEmpty { "（空）" }}\n状态 · $currentStatus")
                FluidCardMessage("导入内容 · ${draft.name.trim()}\n替换为 ${draft.replacement.ifEmpty { "（空）" }}\n状态 · $importStatus")
                if (entry.changesEnabled) ReplaceError("覆盖时启用状态将从${currentStatus}变为${importStatus}")
            } else {
                Text(
                    "$field · ${draft.pattern.take(4000)} → ${draft.replacement.take(4000).ifEmpty { "（空）" }}",
                    color = colors.textSecondary, style = FintechTypography.Caption, maxLines = 2, overflow = TextOverflow.Ellipsis
                )
                if (entry.duplicate) FluidCardMessage("已存在，跳过")
            }
            entry.error?.let {
                ReplaceError(when {
                    entry.rejected -> "无法导入 · $it"
                    entry.duplicate -> it
                    else -> "导入后停用 · $it"
                })
            }
        }
        if (onToggle != null) FintechCheckbox(checked, onCheckedChange = null, enabled = !busy)
    }
    HorizontalDivider(thickness = FintechStroke.Hairline, color = colors.hairline)
}

@Composable
private fun ColumnScope.ScrollableDialogContent(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(FintechSpacing.Sm), content = content)
}

@Composable
private fun ReplaceField(
    label: String,
    value: String,
    multiline: Boolean = false,
    readOnly: Boolean = false,
    isError: Boolean = false,
    trailingIcon: (@Composable () -> Unit)? = null,
    onChange: (String) -> Unit
) {
    FintechTextField(value = value, onValueChange = onChange, label = { Text(label) },
        modifier = Modifier.fillMaxWidth(), singleLine = !multiline, minLines = if (multiline) 2 else 1,
        maxLines = if (multiline) 5 else 1,
        readOnly = readOnly, isError = isError, trailingIcon = trailingIcon)
}

@Composable
private fun ConversionResult(text: String, error: String? = null) {
    val colors = LocalFintechColors.current
    Text("转换结果", color = colors.textSecondary, style = FintechTypography.Caption, fontWeight = FontWeight.SemiBold)
    Column(Modifier.fillMaxWidth().background(if (error == null) colors.surfaceSubtle else colors.warnBg, RoundedCornerShape(FintechRadii.Control))
        .padding(FintechSpacing.Md)) {
        if (error != null) ReplaceError(error) else SelectionContainer {
            Text(text.ifEmpty { "（空）" }, color = colors.textPrimary, style = FintechTypography.Body)
        }
    }
}

@Composable
private fun ReplaceError(message: String) {
    Text(message, color = LocalFintechColors.current.warnFg, style = FintechTypography.Body)
}

@Composable
private fun ReplaceSwitchRow(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), color = LocalFintechColors.current.textPrimary, style = FintechTypography.Body)
        IosSwitch(value, onChange, contentDescription = label)
    }
}
