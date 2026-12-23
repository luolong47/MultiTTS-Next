package com.multitts.next.ui.screens

import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ListAlt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.PersonOutline
import androidx.compose.material.icons.rounded.PersonSearch
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import com.multitts.next.data.BindingPicker
import com.multitts.next.data.MultiTtsUiState
import com.multitts.next.data.RoleStudioController
import com.multitts.next.data.RoleStudioDialog
import com.multitts.next.data.StudioDialogState
import com.multitts.next.engine.TtsRuntimeHub
import com.multitts.next.model.RoleGender
import com.multitts.next.model.RoleProfile
import com.multitts.next.model.RoleRule
import com.multitts.next.model.VoicePoolMember
import com.multitts.next.ui.components.ActionMenu
import com.multitts.next.ui.components.FintechButton
import com.multitts.next.ui.components.FintechButtonStyle
import com.multitts.next.ui.components.FintechCheckbox
import com.multitts.next.ui.components.FintechScrollList
import com.multitts.next.ui.components.FintechSectionSurface
import com.multitts.next.ui.components.FintechSlider
import com.multitts.next.ui.components.FintechTextField
import com.multitts.next.ui.components.FluidCardAction
import com.multitts.next.ui.components.FluidCardActions
import com.multitts.next.ui.components.FluidCardDialog
import com.multitts.next.ui.components.FluidCardMessage
import com.multitts.next.ui.components.IosSegmentedControl
import com.multitts.next.ui.components.IosSwitch
import com.multitts.next.ui.components.OptionsMenu
import com.multitts.next.ui.components.SearchField
import com.multitts.next.ui.theme.ControlSize
import com.multitts.next.ui.theme.FintechDimensions
import com.multitts.next.ui.theme.FintechRadii
import com.multitts.next.ui.theme.FintechSpacing
import com.multitts.next.ui.theme.FintechTypography
import com.multitts.next.ui.theme.LocalFintechColors
import java.util.Locale
import kotlin.math.roundToInt

@Composable
internal fun RoleStudioDialogHost(
    state: MultiTtsUiState, studio: RoleStudioController, form: StudioDialogState, onExtractFile: () -> Unit
) {
    var retained by remember { mutableStateOf(form.dialog) }
    SideEffect { if (form.dialog != null) retained = form.dialog }
    val displayed = form.dialog ?: retained ?: return
    val (title, icon) = when (displayed) {
        RoleStudioDialog.Profiles -> "作品档案" to Icons.Rounded.FolderOpen
        is RoleStudioDialog.ProfileName -> (if (displayed.id == null) "新建作品档案" else "重命名作品档案") to Icons.Rounded.Edit
        is RoleStudioDialog.PoolName -> "重命名声音池" to Icons.Rounded.Edit
        is RoleStudioDialog.PoolEditor -> (if (displayed.pool.id.isBlank()) "新建声音池" else "编辑声音池") to Icons.Rounded.Shuffle
        is RoleStudioDialog.RoleEditor -> when (displayed.picker) {
            BindingPicker.VOICE -> "选择声线" to Icons.Rounded.Headphones
            BindingPicker.POOL -> "从声音池抽一条" to Icons.Rounded.Shuffle
            null -> (if (displayed.rule.id.isBlank()) "新建角色" else "编辑角色") to Icons.Rounded.PersonOutline
        }
        is RoleStudioDialog.Delete -> when (displayed.kind) {
            RoleStudioDialog.Delete.Kind.PROFILE -> "删除作品档案"
            RoleStudioDialog.Delete.Kind.ROLE -> "删除角色"
            RoleStudioDialog.Delete.Kind.POOL -> "删除声音池"
        } to Icons.Rounded.DeleteOutline
        is RoleStudioDialog.Extract -> "提取与 AI 分析角色" to Icons.Rounded.PersonSearch
        is RoleStudioDialog.Rehearsal -> "多角色演练台" to Icons.Rounded.Headphones
        is RoleStudioDialog.FileProgress -> displayed.title to Icons.Rounded.FolderOpen
        is RoleStudioDialog.Summary -> displayed.title to Icons.AutoMirrored.Rounded.ListAlt
    }
    val longForm = displayed is RoleStudioDialog.RoleEditor || displayed is RoleStudioDialog.PoolEditor ||
        displayed is RoleStudioDialog.Profiles || displayed is RoleStudioDialog.Extract || displayed is RoleStudioDialog.Rehearsal
    val dismiss = if (displayed is RoleStudioDialog.RoleEditor && displayed.picker != null) studio::dismissEditor else studio::dismiss
    FluidCardDialog(form.dialog, title, icon, dismiss, resizeForKeyboard = true, editorHeight = longForm) { page ->
        key(page::class) {
            when (page) {
                RoleStudioDialog.Profiles -> StudioProfiles(state, studio, form)
                is RoleStudioDialog.ProfileName -> StudioNameForm(page.name, "档案名称", form,
                    { studio.open(page.copy(name = it)) }, { studio.open(RoleStudioDialog.Profiles) }) { studio.saveProfile(page) }
                is RoleStudioDialog.PoolName -> StudioNameForm(page.name, "声音池名称", form,
                    { studio.open(page.copy(name = it)) }, studio::dismiss) { studio.renamePool(page.id, page.name) }
                is RoleStudioDialog.PoolEditor -> StudioPoolEditor(page, state, studio, form)
                is RoleStudioDialog.RoleEditor -> StudioRoleEditor(page, state, studio, form)
                is RoleStudioDialog.Delete -> {
                    val consequence = when (page.kind) {
                        RoleStudioDialog.Delete.Kind.PROFILE -> "档案中的角色也会删除。若正在使用此档案，朗读将切回「全局通用」。"
                        RoleStudioDialog.Delete.Kind.ROLE -> "此角色及其别名将从当前档案移除。"
                        RoleStudioDialog.Delete.Kind.POOL -> "已绑定的角色和声线会保留，角色的声音池关联将清空。"
                    }
                    FluidCardMessage("删除「${page.name}」？$consequence")
                    StudioFormActions(form, studio::dismiss, "删除") { studio.confirmDelete(page) }
                }
                is RoleStudioDialog.Extract -> StudioExtractDialog(page, state.voicePools, state.packEngines, studio, form, onExtractFile)
                is RoleStudioDialog.Rehearsal -> StudioRehearsalDialog(page, studio)
                is RoleStudioDialog.FileProgress -> {
                    FluidCardMessage("处理中…")
                    FluidCardAction("取消", primary = false, onClick = studio::dismiss)
                }
                is RoleStudioDialog.Summary -> {
                    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(FintechSpacing.Md)) {
                        page.lines.forEach { FluidCardMessage(it) }
                    }
                    FluidCardAction("完成", onClick = studio::dismiss)
                }
            }
        }
    }
}

@Composable
internal fun StudioFormError(error: String?) {
    if (error != null) Text(error, style = FintechTypography.Caption, color = LocalFintechColors.current.warnFg)
}

@Composable
private fun StudioFormActions(form: StudioDialogState, cancel: () -> Unit, label: String = "保存",
    valid: Boolean = true, onConfirm: () -> Unit) {
    StudioFormError(form.error)
    FluidCardActions(if (form.busy) "处理中…" else label, cancel,
        confirmEnabled = !form.busy && valid, cancelEnabled = !form.busy, onConfirm = onConfirm)
}

@Composable
internal fun StudioField(
    label: String, value: String, onChange: (String) -> Unit,
    modifier: Modifier = Modifier.fillMaxWidth(), enabled: Boolean = true, minLines: Int = 1, maxLines: Int = 1
) {
    FintechTextField(value, onChange, modifier, label = { Text(label) }, enabled = enabled,
        singleLine = maxLines == 1, minLines = minLines, maxLines = maxLines)
}

internal fun studioNameInput(text: String): String =
    text.substring(0, text.offsetByCodePoints(0, text.codePointCount(0, text.length).coerceAtMost(80)))

@Composable
private fun StudioNameForm(
    name: String, label: String, form: StudioDialogState, onChange: (String) -> Unit,
    onCancel: () -> Unit, onSave: () -> Unit
) {
    StudioField(label, name, { onChange(studioNameInput(it)) }, enabled = !form.busy)
    StudioFormActions(form, onCancel, valid = name.isNotBlank(), onConfirm = onSave)
}

@Composable
private fun ColumnScope.StudioProfiles(state: MultiTtsUiState, studio: RoleStudioController, form: StudioDialogState) {
    FintechScrollList(rememberLazyListState(), Modifier.weight(1f), showScrollbar = false, contentPadding = PaddingValues(),
        verticalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)) {
        items(state.roleProfiles, key = { it.id }) { profile ->
            val active = profile.id == state.currentRoleProfileId
            FintechSectionSurface {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).studioRowClick(RoundedCornerShape(FintechRadii.Card)) {
                        if (!form.busy) studio.selectProfile(profile.id)
                    }.padding(FintechSpacing.Md), verticalArrangement = Arrangement.spacedBy(FintechSpacing.Xs)) {
                        StudioTitle(profile.name)
                        if (active) StudioPill("当前档案")
                    }
                    if (profile.id != RoleProfile.GLOBAL_ID) StudioActions("${profile.name}的操作") { close ->
                        StudioAction(Icons.Rounded.Edit, "重命名", close, enabled = !form.busy) {
                            studio.open(RoleStudioDialog.ProfileName(profile.id, profile.name))
                        }
                        StudioAction(Icons.Rounded.DeleteOutline, "删除档案", close, enabled = !form.busy, destructive = true) {
                            studio.open(RoleStudioDialog.Delete(RoleStudioDialog.Delete.Kind.PROFILE, profile.id, profile.name))
                        }
                    }
                }
            }
        }
    }
    StudioFormError(form.error)
    FluidCardAction("新建作品档案", enabled = !form.busy) { studio.open(RoleStudioDialog.ProfileName()) }
}

@Composable
private fun ColumnScope.StudioPoolEditor(
    editor: RoleStudioDialog.PoolEditor, state: MultiTtsUiState, studio: RoleStudioController, form: StudioDialogState
) {
    val pool = editor.pool
    val hints = listOf("", "male", "female")
    var search by rememberSaveable(pool.id) { mutableStateOf("") }
    var gender by rememberSaveable(pool.id) { mutableStateOf(0) }
    var selectedPack by rememberSaveable(pool.id) { mutableStateOf<String?>(null) }
    val memberById = remember(pool.members) { pool.members.associateBy { it.speakerId } }
    val available = remember(state.speakers, state.engines, state.packEngines) { state.availableSpeakers().map { it.id }.toSet() }
    val choices = remember(state.speakers, available, memberById, search, gender, selectedPack) {
        state.speakers.filter {
            (it.id in available || it.id in memberById) && it.matchesStudioSearch(search.trim()) &&
                (gender == 0 || it.gender == if (gender == 1) 1 else 0) &&
                (selectedPack == null || it.packId == selectedPack)
        }
    }
    val packNames = remember(state.packs) { state.packs.associate { it.packId to it.name } }
    FintechScrollList(rememberLazyListState(), Modifier.weight(1f), showScrollbar = false, contentPadding = PaddingValues(),
        verticalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)) {
        item("form") {
            Column(verticalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)) {
                StudioField("声音池名称", pool.name, { studio.open(editor.copy(pool = pool.copy(name = studioNameInput(it)))) },
                    enabled = !form.busy)
                IosSegmentedControl(listOf("通用", "男声", "女声"), hints.indexOfFirst {
                    it.poolGenderLabel() == pool.genderHint.poolGenderLabel()
                }, onSelected = { if (!form.busy) studio.open(editor.copy(pool = pool.copy(genderHint = hints[it]))) })
                SearchField(search, { search = it }, "搜索声线", onClear = { search = "" })
                IosSegmentedControl(listOf("全部", "男声", "女声"), gender, { gender = it })
                OptionsMenu(packNames[selectedPack] ?: "全部语音包", selectedPack,
                    listOf(null to "全部语音包") + packNames.toList()) { selectedPack = it }
                StudioCaption("已选 ${pool.members.size} 条声线")
            }
        }
        if (choices.isEmpty()) item("empty") { StudioCaption("没有匹配的可用声线") }
        items(choices, key = { it.id }) { voice ->
            val member = memberById[voice.id]
            Row(Modifier.fillMaxWidth().padding(vertical = FintechSpacing.Xs), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)) {
                FintechCheckbox(member != null, { checked ->
                    val members = if (checked) pool.members + VoicePoolMember(voice.id, previewName = voice.name)
                        else pool.members.filterNot { it.speakerId == voice.id }
                    studio.open(editor.copy(pool = pool.copy(members = members)))
                }, enabled = !form.busy)
                Column(Modifier.weight(1f)) {
                    StudioTitle(voice.name)
                    StudioCaption(packNames[voice.packId] ?: voice.groupName, maxLines = 1)
                    if (voice.id !in available) StudioPill("声线不可用", warning = true)
                }
                if (member != null) IosSwitch(member.enabled, { enabled ->
                    studio.open(editor.copy(pool = pool.copy(members = pool.members.map {
                        if (it.speakerId == voice.id) it.copy(enabled = enabled) else it
                    })))
                }, contentDescription = "池内${if (member.enabled) "停用" else "启用"} ${voice.name}",
                    enabled = !form.busy, size = ControlSize.Compact)
            }
        }
    }
    StudioFormActions(form, studio::dismiss, valid = pool.name.isNotBlank()) { studio.savePool(pool) }
}

@Composable
private fun ColumnScope.StudioRoleEditor(
    editor: RoleStudioDialog.RoleEditor, state: MultiTtsUiState, studio: RoleStudioController, form: StudioDialogState
) {
    val rule = editor.rule
    val update = { draft: RoleStudioDialog.RoleEditor -> studio.open(draft) }
    if (editor.picker != null) {
        StudioBindingPicker(editor, state, studio, form)
        return
    }
    val speaker = state.speakers.firstOrNull { it.id == rule.speakerId }
    val pool = state.voicePools.firstOrNull { it.id == rule.poolId }
    val available = state.bindingStatus(rule, speaker) == TtsRuntimeHub.RoleBindingStatus.AVAILABLE
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(FintechSpacing.Md)) {
        StudioField("角色主名", rule.name, { update(editor.copy(rule = rule.copy(name = studioNameInput(it)))) },
            enabled = !form.busy)
        StudioField("别名（逗号或换行分隔）", editor.aliases, { update(editor.copy(aliases = it.take(5000))) },
            enabled = !form.busy, maxLines = 3)
        StudioTitle("性别")
        IosSegmentedControl(RoleGender.entries.map { it.studioLabel() }, rule.gender.ordinal, {
            if (!form.busy) update(editor.copy(rule = rule.copy(gender = RoleGender.entries[it])))
        })
        StudioTitle("绑定声线")
        StudioCaption(speaker?.name ?: rule.speakerLabel.ifBlank { "未绑定声线" })
        if (rule.speakerId != null && !available) StudioPill("声线不可用", warning = true)
        if (pool != null) StudioCaption("声音池 · ${pool.name}")
        FluidCardAction("选择声线", primary = false, enabled = !form.busy) { update(editor.copy(picker = BindingPicker.VOICE)) }
        FluidCardAction("从声音池抽一条", primary = false, enabled = !form.busy && state.voicePools.isNotEmpty()) {
            update(editor.copy(picker = BindingPicker.POOL))
        }
        FintechButton(if (editor.tuningExpanded) "收起独立调音" else "独立调音", style = FintechButtonStyle.Text) {
            update(editor.copy(tuningExpanded = !editor.tuningExpanded))
        }
        if (editor.tuningExpanded) {
            FintechSlider("语速", roleMultiplier(rule.speedMultiplier), rule.speedMultiplier, 0.5f..2f) {
                update(editor.copy(rule = rule.copy(speedMultiplier = it)))
            }
            FintechSlider("音量", roleMultiplier(rule.volumeMultiplier), rule.volumeMultiplier, 0.5f..2f) {
                update(editor.copy(rule = rule.copy(volumeMultiplier = it)))
            }
            FintechSlider(
                "句尾停顿", "${rule.trailingPauseMs} ms", rule.trailingPauseMs.toFloat(),
                0f..RoleRule.MAX_TRAILING_PAUSE_MS.toFloat(), steps = RoleRule.MAX_TRAILING_PAUSE_MS / 50 - 1
            ) {
                update(editor.copy(rule = rule.copy(trailingPauseMs = it.roundToInt())))
            }
            FintechButton("重置默认", style = FintechButtonStyle.Secondary) {
                update(editor.copy(rule = rule.copy(speedMultiplier = 1f, volumeMultiplier = 1f, trailingPauseMs = 0)))
            }
        }
    }
    StudioFormActions(form, studio::dismiss, valid = rule.name.isNotBlank()) { studio.saveRole(editor) }
}

internal fun roleMultiplier(value: Float): String = String.format(Locale.ROOT, "%.2fx", value)

@Composable
private fun ColumnScope.StudioBindingPicker(
    editor: RoleStudioDialog.RoleEditor, state: MultiTtsUiState, studio: RoleStudioController, form: StudioDialogState
) {
    val rule = editor.rule
    var search by rememberSaveable(editor.picker) { mutableStateOf("") }
    SearchField(search, { search = it }, if (editor.picker == BindingPicker.VOICE) "搜索可用声线" else "搜索声音池", onClear = { search = "" })
    val voices = remember(state.speakers, state.engines, state.packEngines, search) {
        state.availableSpeakers().filter { it.matchesStudioSearch(search.trim()) }
    }
    val pools = state.voicePools.filter { it.name.contains(search.trim(), true) }
    val availableIds = remember(state.speakers, state.engines, state.packEngines) { state.availableSpeakers().map { it.id }.toSet() }
    FintechScrollList(rememberLazyListState(), Modifier.weight(1f), showScrollbar = false, contentPadding = PaddingValues(),
        verticalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)) {
        if (editor.picker == BindingPicker.VOICE) {
            if (rule.speakerId != null || rule.poolId != null) item("clear") {
                FluidCardAction("解除绑定", primary = false, enabled = !form.busy) {
                    studio.open(editor.copy(rule = rule.copy(speakerId = null, speakerLabel = "", poolId = null), picker = null))
                }
            }
            if (voices.isEmpty()) item("empty") { StudioCaption("没有匹配的可用声线") }
            items(voices, key = { it.id }) { voice ->
                StudioPickerRow(voice.name, voice.groupName, rule.speakerId == voice.id, enabled = !form.busy) {
                    studio.open(editor.copy(rule = rule.copy(speakerId = voice.id, speakerLabel = voice.name, poolId = null), picker = null))
                }
            }
        } else {
            if (pools.isEmpty()) item("empty") { StudioCaption("没有匹配的声音池") }
            items(pools, key = { it.id }) { pool ->
                val count = pool.members.count { it.enabled && it.speakerId in availableIds }
                StudioPickerRow(pool.name, "$count 条可用声线", rule.poolId == pool.id, enabled = !form.busy && count > 0) {
                    studio.drawRoleVoice(editor, pool)
                }
            }
        }
    }
    StudioFormError(form.error)
    FluidCardAction("返回角色表单", primary = false, enabled = !form.busy, onClick = studio::dismissEditor)
}

@Composable
private fun StudioPickerRow(title: String, subtitle: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    FintechSectionSurface {
        val shape = RoundedCornerShape(FintechRadii.Card)
        val modifier = if (enabled) Modifier.studioRowClick(shape, onClick) else Modifier
        Row(Modifier.fillMaxWidth().then(modifier).padding(FintechSpacing.Md),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)) {
            Column(Modifier.weight(1f)) {
                StudioTitle(title)
                StudioCaption(subtitle)
            }
            if (selected) StudioPill("已选")
        }
    }
}
