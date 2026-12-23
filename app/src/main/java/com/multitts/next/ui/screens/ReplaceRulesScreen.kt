package com.multitts.next.ui.screens

import androidx.compose.foundation.BorderStroke
import com.multitts.next.ui.theme.FintechStroke

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.unit.dp
import com.multitts.next.data.MainViewModel
import com.multitts.next.data.MultiTtsUiState
import com.multitts.next.data.ReplaceGroupView
import com.multitts.next.model.ReplaceRule
import com.multitts.next.ui.components.ActionMenu
import com.multitts.next.ui.components.ActionMenuItem
import com.multitts.next.ui.components.CircleIconButton
import com.multitts.next.ui.components.FintechScrollList
import com.multitts.next.ui.components.IosSwitch
import com.multitts.next.ui.components.RowActionMenu
import com.multitts.next.ui.components.SearchField
import com.multitts.next.ui.components.FintechButton
import com.multitts.next.ui.components.FintechButtonStyle
import com.multitts.next.ui.theme.ControlSize
import com.multitts.next.ui.components.SoftPill
import com.multitts.next.ui.components.springBounce
import com.multitts.next.ui.theme.LocalFintechColors
import com.multitts.next.ui.theme.FintechRadii
import com.multitts.next.ui.theme.FintechSpacing
import com.multitts.next.ui.theme.FintechTypography
import com.multitts.next.ui.theme.FintechMotion
import com.multitts.next.ui.theme.FintechDimensions

private val ReplaceRuleIconSize = 24.dp

private val searchListGap = FintechSpacing.Md

@Composable
internal fun ReplaceRulesActions(
    state: MultiTtsUiState,
    viewModel: MainViewModel,
    onShowMessage: (String) -> Unit,
    onDialogChange: (ReplaceDialog) -> Unit
) {
    val menu = remember { MutableTransitionState(false) }
    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(viewModel::previewReplaceImport)
    }
    val exportPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        uri?.let(viewModel::exportReplaces)
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)
    ) {
        CircleIconButton(Icons.Rounded.Add, "新增规则") {
            onDialogChange(ReplaceDialog.RuleEditor(testText = state.replaceEditorTestText))
        }
        Box {
            CircleIconButton(Icons.Rounded.MoreVert, "替换规则更多操作") {
                menu.targetState = !menu.targetState
            }
            ActionMenu(menu, width = FintechDimensions.WideMenuWidth) {
                ActionMenuItem(Icons.Rounded.PlayArrow, "组合测试与试听") {
                    menu.targetState = false
                    onDialogChange(ReplaceDialog.Test)
                }
                ActionMenuItem(Icons.Rounded.AutoAwesome, "预置模板库") {
                    menu.targetState = false
                    onDialogChange(ReplaceDialog.Templates)
                }
                ActionMenuItem(Icons.Rounded.FileUpload, "导出规则") {
                    menu.targetState = false
                    if (state.replaces.any { it.packId == null }) exportPicker.launch("replacement.zip")
                    else onShowMessage("没有可导出的全局替换规则")
                }
                ActionMenuItem(Icons.Rounded.FileDownload, "导入规则", enabled = !state.replaceImportBusy) {
                    menu.targetState = false
                    // Providers use different MIME types for YAML and renamed ZIP files.
                    importPicker.launch(arrayOf("*/*"))
                }
            }
        }
    }
}

@Composable
internal fun ReplaceRulesContent(
    state: MultiTtsUiState,
    viewModel: MainViewModel,
    listState: LazyListState,
    dialog: ReplaceDialog?,
    onDialogChange: (ReplaceDialog?) -> Unit,
    modifier: Modifier
) {
    val colors = LocalFintechColors.current
    DisposableEffect(viewModel) {
        onDispose { viewModel.closeCombinedReplacePreview() }
    }
    val groups = remember(state.replaceGroups, state.replaces, state.replaceSearch) {
        state.displayedReplaceGroups()
    }
    val packNames = remember(state.packs) { state.packs.associate { it.packId to it.name } }

    Column(modifier.fillMaxWidth()) {
        ReplaceListToolbar(state, viewModel, onAddGroup = { onDialogChange(ReplaceDialog.GroupEditor()) })
        Spacer(Modifier.height(searchListGap))

        FintechScrollList(
            listState = listState,
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(
                start = FintechSpacing.Page,
                end = FintechSpacing.Page,
                bottom = FintechDimensions.ListBottomPadding
            )
        ) {
            if (groups.isEmpty()) {
                item {
                    ReplaceEmptyText(if (state.replaceSearch.isBlank()) "还没有规则，点右上角＋添加" else "没有匹配的规则")
                }
            }
            groups.forEach { section ->
                val group = section.group
                val expanded = section.expanded
                item(key = "group:${group.id}") {
                    ReplaceGroupHeader(
                        section = section,
                        onCollapse = { viewModel.toggleReplaceGroupCollapsed(group.id) },
                        onToggle = { viewModel.toggleReplaceGroup(group.id) },
                        onEdit = { onDialogChange(ReplaceDialog.GroupEditor(group)) },
                        onDelete = { onDialogChange(ReplaceDialog.DeleteGroup(section)) }
                    )
                }
                if (expanded && section.rules.isEmpty()) {
                    item(key = "empty:${group.id}") {
                        Surface(color = colors.surfaceWhite, shape = cardBottom) { ReplaceEmptyText("暂无规则") }
                    }
                }
                if (expanded) {
                    itemsIndexed(section.rules, key = { _, rule -> "rule:${rule.id}" }) { index, rule ->
                        val edit = {
                            onDialogChange(ReplaceDialog.RuleEditor(rule.id, state.replaceDraft(rule), state.replaceEditorTestText))
                        }
                        ReplaceRuleRow(
                            rule = rule,
                            groupEnabled = group.enabled,
                            packName = rule.packId?.let { packNames[it] ?: it },
                            isLast = index == section.rules.lastIndex,
                            onEdit = edit,
                            onToggle = { viewModel.toggleReplaceRule(rule.id) },
                            onDelete = { onDialogChange(ReplaceDialog.DeleteRule(rule)) }
                        )
                    }
                }
                item(key = "space:${group.id}") { Spacer(Modifier.height(FintechSpacing.Sm)) }
            }
        }
    }

    ReplaceRulesDialog(
        dialog = dialog ?: state.replaceImportPreview?.let { ReplaceDialog.Import(it) },
        state = state,
        viewModel = viewModel,
        onSelectTemplate = { template ->
            onDialogChange(ReplaceDialog.RuleEditor(draft = template.draft, testText = template.testText, fromTemplate = true))
        },
        onDismiss = {
            if (dialog == ReplaceDialog.Test) viewModel.closeCombinedReplacePreview()
            if (dialog == null) viewModel.dismissReplaceImport()
            onDialogChange(if ((dialog as? ReplaceDialog.RuleEditor)?.fromTemplate == true) ReplaceDialog.Templates else null)
        }
    )
}

@Composable
private fun ReplaceListToolbar(state: MultiTtsUiState, viewModel: MainViewModel, onAddGroup: () -> Unit) {
    val colors = LocalFintechColors.current
    Column(
        Modifier.padding(horizontal = FintechSpacing.Page),
        verticalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)
        ) {
            Text("文本与发音替换规则", Modifier.weight(1f), color = colors.textPrimary,
                style = FintechTypography.CardTitle, fontWeight = FontWeight.SemiBold)
            FintechButton("＋ 分组", style = FintechButtonStyle.Pill, size = ControlSize.Compact, onClick = onAddGroup)
            Text("${state.replaces.size} 条 · ${state.replaceGroups.size} 组", color = colors.textSecondary, style = FintechTypography.Caption)
        }
        SearchField(
            value = state.replaceSearch,
            onValueChange = viewModel::setReplaceSearch,
            placeholder = "搜索名称 / 原词 / 替换为",
            modifier = Modifier.fillMaxWidth(),
            onClear = if (state.replaceSearch.isEmpty()) null else { { viewModel.setReplaceSearch("") } }
        )
    }
}

private val cardTop = RoundedCornerShape(topStart = FintechRadii.Row, topEnd = FintechRadii.Row)
private val cardBottom = RoundedCornerShape(bottomStart = FintechRadii.Row, bottomEnd = FintechRadii.Row)

@Composable
private fun ReplaceGroupHeader(
    section: ReplaceGroupView,
    onCollapse: () -> Unit,
    onToggle: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val colors = LocalFintechColors.current
    val group = section.group
    val menu = remember { MutableTransitionState(false) }
    val arrow by animateFloatAsState(if (section.expanded) 90f else 0f, FintechMotion.Smooth(), label = "groupArrow")
    Surface(
        color = colors.surfaceWhite,
        shape = if (section.expanded) cardTop else RoundedCornerShape(FintechRadii.Row),
        border = if (section.expanded) null else BorderStroke(FintechStroke.Hairline, colors.cardBorder)
    ) {
        Row(Modifier.fillMaxWidth().padding(start = FintechSpacing.Sm, end = FintechSpacing.Xs), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).springBounce(enabled = !section.searchExpanded, pressedScale = FintechMotion.RowPressScale, onClick = onCollapse)
                .padding(vertical = FintechSpacing.Sm), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Xs)) {
                Icon(Icons.Rounded.ChevronRight, if (section.searchExpanded) null else if (section.expanded) "折叠分组" else "展开分组",
                    Modifier.size(ReplaceRuleIconSize).rotate(arrow), tint = colors.textSecondary)
                Text(group.name, Modifier.weight(1f, fill = false), style = FintechTypography.Body,
                    fontWeight = FontWeight.SemiBold, color = if (group.enabled) colors.textPrimary else colors.textSecondary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${section.enabledCount}/${section.totalCount}", color = colors.textSecondary,
                    style = FintechTypography.Caption)
            }
            IosSwitch(
                group.enabled, { onToggle() },
                contentDescription = "${group.name}整组开关", size = ControlSize.Compact
            )
            RowActionMenu(menu, "${group.name}分组操作") {
                ActionMenuItem(Icons.Rounded.Edit, "编辑分组") {
                    menu.targetState = false
                    onEdit()
                }
                ActionMenuItem(Icons.Rounded.DeleteOutline, "删除分组", enabled = section.canDelete) {
                    menu.targetState = false
                    onDelete()
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReplaceRuleRow(
    rule: ReplaceRule,
    groupEnabled: Boolean,
    packName: String?,
    isLast: Boolean,
    onEdit: () -> Unit,
    onToggle: () -> Unit,
    onDelete: () -> Unit
) {
    val colors = LocalFintechColors.current
    val effective = groupEnabled && rule.enabled
    val menu = remember { MutableTransitionState(false) }
    Surface(color = colors.surfaceWhite, shape = if (isLast) cardBottom else RectangleShape) {
        Column {
            HorizontalDivider(Modifier.padding(horizontal = FintechSpacing.Md), FintechStroke.Hairline, colors.hairline)
            Row(Modifier.fillMaxWidth().padding(end = FintechSpacing.Xs), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).springBounce(pressedScale = FintechMotion.RowPressScale, onClick = onEdit)
                    .padding(start = FintechSpacing.Md, end = FintechSpacing.Sm, top = FintechSpacing.Sm, bottom = FintechSpacing.Sm),
                    verticalArrangement = Arrangement.spacedBy(FintechSpacing.Xs)) {
                    Text(
                        buildAnnotatedString {
                            withStyle(SpanStyle(fontFamily = if (rule.isRegex) FontFamily.Monospace else null)) { append(rule.pattern) }
                            withStyle(SpanStyle(color = colors.textSecondary)) { append(" → ") }
                            withStyle(SpanStyle(color = colors.onlineLabelFg.copy(alpha = if (effective) 1f else 0.72f))) {
                                append(rule.replacement.ifEmpty { "（空）" })
                            }
                        },
                        color = if (effective) colors.textPrimary else colors.textSecondary,
                        style = FintechTypography.Body, fontWeight = FontWeight.SemiBold,
                        maxLines = 2, overflow = TextOverflow.Ellipsis
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Xs), verticalArrangement = Arrangement.spacedBy(FintechSpacing.Xs)) {
                        Text(rule.name, Modifier.align(Alignment.CenterVertically), color = colors.textSecondary,
                            style = FintechTypography.Caption, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (rule.isRegex) {
                            SoftPill("正则", colors.surfaceSubtle, colors.textSecondary, Modifier.align(Alignment.CenterVertically))
                        }
                        if (packName != null) {
                            Text("· 仅「$packName」", Modifier.align(Alignment.CenterVertically), color = colors.textSecondary,
                                style = FintechTypography.Caption, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                IosSwitch(
                    rule.enabled, { onToggle() },
                    contentDescription = "${rule.name}规则开关", size = ControlSize.Compact
                )
                RowActionMenu(menu, "${rule.name}规则操作") {
                    ActionMenuItem(Icons.Rounded.Edit, "编辑规则") {
                        menu.targetState = false
                        onEdit()
                    }
                    ActionMenuItem(Icons.Rounded.DeleteOutline, "删除规则") {
                        menu.targetState = false
                        onDelete()
                    }
                }
            }
        }
    }
}

@Composable
private fun ReplaceEmptyText(message: String) {
    Text(message, Modifier.fillMaxWidth().padding(horizontal = FintechSpacing.Md, vertical = FintechSpacing.Sm),
        color = LocalFintechColors.current.textSecondary, style = FintechTypography.Body)
}
