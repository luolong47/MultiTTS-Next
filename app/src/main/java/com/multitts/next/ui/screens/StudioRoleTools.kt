package com.multitts.next.ui.screens

import com.multitts.next.model.EngineKey
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.multitts.next.data.ExtractedCandidate
import com.multitts.next.data.RoleExtractMode
import com.multitts.next.data.RoleStudioController
import com.multitts.next.data.RoleStudioDialog
import com.multitts.next.data.StudioDialogState
import com.multitts.next.engine.RoleAiConfig
import com.multitts.next.model.EngineInfo
import com.multitts.next.model.RoleGender
import com.multitts.next.model.VoicePoolGroup
import com.multitts.next.ui.components.CircleIconButton
import com.multitts.next.ui.components.FintechButton
import com.multitts.next.ui.components.OptionsMenu
import com.multitts.next.ui.components.CloudApiKeyField
import com.multitts.next.ui.components.FintechButtonStyle
import com.multitts.next.ui.components.FintechCheckbox
import com.multitts.next.ui.components.FintechScrollList
import com.multitts.next.ui.components.FintechSectionSurface
import com.multitts.next.ui.components.FluidCardAction
import com.multitts.next.ui.components.FluidCardActions
import com.multitts.next.ui.components.IosSegmentedControl
import com.multitts.next.ui.components.SoftPill
import com.multitts.next.ui.theme.ControlSize
import com.multitts.next.ui.theme.FintechSpacing
import com.multitts.next.ui.theme.FintechTypography
import com.multitts.next.ui.theme.LocalFintechColors

@Composable
internal fun ColumnScope.StudioExtractDialog(
    editor: RoleStudioDialog.Extract, pools: List<VoicePoolGroup>, engines: Map<EngineKey, EngineInfo>, studio: RoleStudioController,
    form: StudioDialogState, onPickFile: () -> Unit
) {
    val candidates = editor.candidates.orEmpty()
    val selected = candidates.count { it.selected }
    val genders = listOf(RoleGender.MALE, RoleGender.FEMALE, RoleGender.UNKNOWN)
    val isAi = editor.mode == RoleExtractMode.AI
    val progress = form.aiProgress ?: editor.aiProgress.takeUnless { form.analyzing }
    val sample = progress?.let { "已采样 ${it.chars} 字（共 ${it.total} 片）" }
    FintechScrollList(rememberLazyListState(), Modifier.weight(1f), showScrollbar = false, contentPadding = PaddingValues(),
        verticalArrangement = Arrangement.spacedBy(FintechSpacing.Md)) {
        item("mode") {
            IosSegmentedControl(listOf("本地快提", "AI 分析"), editor.mode.ordinal, {
                if (!form.busy && it != editor.mode.ordinal) studio.setExtractMode(editor, RoleExtractMode.entries[it])
            })
        }
        if (isAi) item("config") { StudioRoleAiConfig(editor, engines, studio, form.busy) }
        item("input") {
            Column(verticalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)) {
                StudioCaption("导入档案 · ${editor.profile.name}")
                StudioField("粘贴小说片段", editor.text, { studio.editExtractText(editor, it) },
                    enabled = !form.busy, minLines = 3, maxLines = 5)
                if (editor.fullTextScanned) {
                    StudioCaption(if (editor.textTruncated) "已扫描整本 TXT · 此处仅预览开头 60,000 字" else "已扫描整本 TXT")
                } else if (editor.textTruncated || editor.truncated) {
                    StudioPill("已截取前 60,000 字以内的文本", warning = true)
                }
                if (isAi) {
                    StudioCaption("当前模型 · ${editor.aiConfig.model.ifBlank { "尚未配置" }}")
                    StudioCaption("将抽样最多 2.4 万字分析")
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)) {
                    FintechButton("选 TXT / EPUB", Modifier.weight(1f), FintechButtonStyle.Secondary, enabled = !form.busy,
                        onClick = onPickFile)
                    FintechButton(if (isAi) "开始 AI 分析" else "提取文本", Modifier.weight(1f),
                        enabled = !form.busy && !editor.fullTextScanned && editor.text.isNotBlank()) { studio.extractText(editor) }
                }
            }
        }
        if (isAi && (sample != null || (!form.analyzing && editor.candidates != null))) item("ai-summary") {
            Column(verticalArrangement = Arrangement.spacedBy(FintechSpacing.Xs)) {
                sample?.let { StudioCaption(it) }
                if (!form.analyzing) StudioCaption("已自动跳过 ${editor.aiSkipped} 个档案中已有角色")
            }
        }
        if (editor.candidates != null && candidates.isEmpty()) item("empty") {
            StudioCaption("没有找到可加入的新角色")
        }
        if (candidates.isNotEmpty()) item("selection") {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    StudioTitle("提取结果")
                    StudioCaption("已选 $selected / ${candidates.size}")
                }
                FintechButton("全选", style = FintechButtonStyle.Text, size = ControlSize.Compact,
                    enabled = !form.busy && selected < candidates.size) {
                    studio.open(editor.copy(candidates = candidates.map { it.copy(selected = true) }))
                }
                FintechButton("取消全选", style = FintechButtonStyle.Text, size = ControlSize.Compact,
                    enabled = !form.busy && selected > 0) {
                    studio.open(editor.copy(candidates = candidates.map { it.copy(selected = false) }))
                }
            }
        }
        itemsIndexed(candidates) { index, candidate ->
            fun edit(update: ExtractedCandidate) {
                studio.open(editor.copy(candidates = candidates.toMutableList().apply { set(index, update) }))
            }
            Column(verticalArrangement = Arrangement.spacedBy(FintechSpacing.Xs)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)) {
                    FintechCheckbox(candidate.selected, { edit(candidate.copy(selected = it)) }, enabled = !form.busy)
                    StudioField("角色名 · 出现 ${candidate.count} 次", candidate.name, { edit(candidate.copy(name = studioNameInput(it))) },
                        Modifier.weight(1f), enabled = !form.busy)
                }
                StudioField("别名（逗号分隔）", candidate.aliasesDraft ?: candidate.aliases.joinToString("，"), {
                    edit(candidate.copy(aliasesDraft = it))
                }, enabled = !form.busy)
                if (candidate.note.isNotEmpty()) StudioPill(candidate.note)
                IosSegmentedControl(genders.map { it.studioLabel() }, genders.indexOf(candidate.gender), {
                    if (!form.busy) edit(candidate.copy(gender = genders[it]))
                })
            }
        }
        if (candidates.isNotEmpty()) item("pools") {
            Column(verticalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)) {
                StudioTitle("按角色性别分配声线")
                for (gender in genders) {
                    StudioCaption(if (gender == RoleGender.UNKNOWN) "未知性别池（通用）" else "${gender.studioLabel()}声池")
                    val selectedId = editor.pools[gender]
                    val name = pools.firstOrNull { it.id == selectedId }?.name ?: "暂不绑定"
                    val options = listOf(null to "暂不绑定") + pools.map { it.id to it.name }
                    OptionsMenu(name, selectedId, options, enabled = !form.busy) { id ->
                        val assigned = if (id == null) editor.pools - gender else editor.pools + (gender to id)
                        studio.open(editor.copy(pools = assigned))
                    }
                }
            }
        }
    }
    if (form.analyzing) {
        StudioCaption(form.aiProgress?.let { "AI 分析中（${it.shard}/${it.total}）…" } ?: "准备 AI 分析…")
    } else if (form.busy && form.cancelFileAction) {
        StudioCaption("处理中…")
    }
    StudioFormError(form.error)
    if (candidates.isNotEmpty()) {
        FluidCardActions("一键加入", studio::dismiss, confirmEnabled = !form.busy && selected > 0 &&
            candidates.none { it.selected && it.name.isBlank() }, cancelEnabled = !form.busy || form.cancelFileAction) {
            studio.addExtracted(editor)
        }
    } else {
        FluidCardAction("取消", primary = false, onClick = studio::dismiss)
    }
}

@Composable
private fun StudioRoleAiConfig(
    editor: RoleStudioDialog.Extract, engines: Map<EngineKey, EngineInfo>, studio: RoleStudioController, busy: Boolean
) {
    val config = editor.aiConfig
    FintechSectionSurface {
        Column(Modifier.padding(FintechSpacing.Md), verticalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)) {
            if (editor.aiConfigExpanded) {
                StudioTitle("AI 模型配置")
                val sources = remember(engines) {
                    engines.mapNotNull { (id, engine) ->
                        RoleAiConfig.fromEngine(engine)?.let { Triple("${id.packId}:${id.engineCode}", engine.name, it) }
                    }.sortedBy { it.second }
                }
                OptionsMenu("从已有云端引擎填入", null, sources.map { it.first to it.second },
                    enabled = !busy && sources.isNotEmpty()) { selected ->
                    sources.firstOrNull { it.first == selected }?.let { studio.editRoleAiConfig(editor, it.third) }
                }
                StudioField("Base URL", config.baseUrl, { studio.editRoleAiConfig(editor, config.copy(baseUrl = it)) }, enabled = !busy)
                StudioField("模型 ID", config.model, { studio.editRoleAiConfig(editor, config.copy(model = it)) }, enabled = !busy)
                CloudApiKeyField(config.apiKeys, { studio.editRoleAiConfig(editor, config.copy(apiKeys = it)) },
                    visible = editor.aiKeyVisible, enabled = !busy, optional = true, trailingIcon = {
                        if (!busy) CircleIconButton(
                            if (editor.aiKeyVisible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                            if (editor.aiKeyVisible) "隐藏 API Key" else "显示 API Key", compact = true
                        ) { studio.open(editor.copy(aiKeyVisible = !editor.aiKeyVisible)) }
                    })
                FintechButton("保存配置", style = FintechButtonStyle.Secondary, enabled = !busy) { studio.saveRoleAiConfig(editor) }
            } else {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)) {
                    Column(Modifier.weight(1f)) {
                        StudioTitle("AI 模型配置")
                        StudioCaption("已配置 · ${config.model.trim()}")
                    }
                    FintechButton("修改", style = FintechButtonStyle.Text, size = ControlSize.Compact, enabled = !busy) {
                        studio.open(editor.copy(aiConfigExpanded = true, aiKeyVisible = false))
                    }
                }
            }
        }
    }
}

@Composable
internal fun ColumnScope.StudioRehearsalDialog(editor: RoleStudioDialog.Rehearsal, studio: RoleStudioController) {
    val preview by studio.rehearsal.collectAsState()
    val colors = LocalFintechColors.current
    val ready = preview.text == editor.text
    val lines = preview.lines.takeIf { ready }.orEmpty()
    FintechScrollList(rememberLazyListState(), Modifier.weight(1f), showScrollbar = false, contentPadding = PaddingValues(),
        verticalArrangement = Arrangement.spacedBy(FintechSpacing.Md)) {
        item("input") { StudioField("演练文本", editor.text, studio::editRehearsal, minLines = 2, maxLines = 4) }
        if (!ready && editor.text.isNotBlank()) item("pending") { StudioCaption("正在分轨…") }
        if ((ready || editor.text.isBlank()) && lines.isEmpty() && preview.error == null) item("empty") {
            StudioCaption(if (editor.text.isBlank()) "请输入演练文本" else "没有可朗读的内容")
        }
        itemsIndexed(lines) { _, line ->
            val chunk = line.chunk
            Column(Modifier.fillMaxWidth().padding(vertical = FintechSpacing.Xs),
                verticalArrangement = Arrangement.spacedBy(FintechSpacing.Xs)) {
                when {
                    !line.dialogue -> SoftPill("旁白", colors.narratorHighlight.background, colors.narratorHighlight.foreground)
                    line.roleName != null -> SoftPill(line.roleName, colors.dialogueHighlight.background, colors.dialogueHighlight.foreground)
                    else -> StudioPill("默认对话")
                }
                Text(line.text, style = FintechTypography.Body, color = colors.textPrimary)
                if (chunk == null) StudioPill("未配置可用声线", warning = true)
                else {
                    val voice = chunk.speaker
                    val pause = if (chunk.trailingPauseMs > 0) " · 停顿 +${chunk.trailingPauseMs}ms" else ""
                    StudioCaption("${voice.name} · 语速 ${roleMultiplier(voice.speed)} · 音量 ${roleMultiplier(voice.volume)}$pause")
                }
            }
        }
    }
    StudioFormError(preview.error)
    FluidCardActions(if (preview.playing) "停止试听" else "试听整段", studio::dismiss,
        confirmEnabled = preview.playing || (ready && lines.isNotEmpty() && lines.all { it.chunk != null }),
        cancelLabel = "关闭", onConfirm = studio::toggleRehearsalPlayback)
}
