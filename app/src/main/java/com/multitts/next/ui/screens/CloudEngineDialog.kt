package com.multitts.next.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.multitts.next.engine.CloudEngineDraft
import com.multitts.next.engine.CloudPreset
import com.multitts.next.engine.CloudProtocol
import com.multitts.next.engine.CloudVoice
import com.multitts.next.engine.cloudVoiceIdError
import com.multitts.next.engine.cloudVoiceNameError
import com.multitts.next.engine.redactCloudText
import com.multitts.next.data.EngineEditor
import com.multitts.next.model.VoicePack
import com.multitts.next.ui.components.FintechButton
import com.multitts.next.ui.components.CloudApiKeyField
import com.multitts.next.ui.components.FintechButtonStyle
import com.multitts.next.ui.components.FintechCheckbox
import com.multitts.next.ui.components.FintechTextField
import com.multitts.next.ui.components.FluidCardActions
import com.multitts.next.ui.components.FluidCardDialog
import com.multitts.next.ui.components.FluidCardMessage
import com.multitts.next.ui.theme.ControlSize
import com.multitts.next.ui.theme.FintechSpacing
import com.multitts.next.ui.theme.FintechTypography
import com.multitts.next.ui.theme.LocalFintechColors
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal fun cloudVoiceDiscoveryError(error: Throwable, keys: List<String>): String =
    "拉取失败 · ${redactCloudText(error.message ?: "请求异常", keys)}"

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CloudEngineDialog(
    target: EngineEditor.Cloud?,
    targetPack: VoicePack?,
    onEdit: (EngineEditor.Cloud) -> Unit,
    onDismiss: () -> Unit,
    packNameError: (String) -> String?,
    onSave: suspend (String?, CloudEngineDraft) -> String?,
    onTest: suspend (String?, CloudEngineDraft) -> Result<Long>,
    onDiscover: suspend (CloudEngineDraft) -> Result<List<CloudVoice>>,
    onDelete: (VoicePack) -> Unit,
    moveEarlier: (() -> Unit)?,
    moveLater: (() -> Unit)?,
    onSaved: () -> Unit
) {
    val colors = LocalFintechColors.current
    val scope = rememberCoroutineScope()
    var work by remember { mutableStateOf<Job?>(null) }
    val saving = target?.saving == true
    var deleting by remember { mutableStateOf<VoicePack?>(null) }
    val dismiss = {
        if (!saving) {
            work?.cancel()
            onDismiss()
        }
    }
    FluidCardDialog(target, if (target?.packId == null) "新建云端引擎" else "编辑云端引擎",
        Icons.Rounded.Edit, dismiss, resizeForKeyboard = true) { editor ->
        val pack = targetPack
        val packId = editor.packId
        val draft = editor.draft
        val voiceInput = editor.voiceInput
        val remote = editor.remote
        val selected = editor.selected
        var keyVisible by remember(packId) { mutableStateOf(false) }
        var busy by remember(packId) { mutableStateOf<String?>(null) }
        var status by remember(packId) { mutableStateOf<String?>(null) }
        var success by remember(packId) { mutableStateOf(false) }
        var showSubmitErrors by remember(packId) { mutableStateOf(false) }
        var submitError by remember(packId) { mutableStateOf<String?>(null) }
        var voiceIdError by remember(packId) { mutableStateOf<String?>(null) }
        var voiceNameError by remember(packId) { mutableStateOf<String?>(null) }
        val editable = !saving && busy == null
        val nameError = if (showSubmitErrors) draft.nameError() ?: packNameError(draft.name) else null
        val baseUrlError = if (showSubmitErrors) draft.baseUrlError() else null
        val modelError = if (showSubmitErrors) draft.modelError() else null
        val keyError = if (showSubmitErrors) draft.keyError() else null

        fun update(value: EngineEditor.Cloud) {
            val updated = value.draft
            val sizeError = updated.sizeError()
            if (sizeError == null) {
                val connectionChanged = updated.baseUrl != draft.baseUrl || updated.apiKeys != draft.apiKeys ||
                    updated.preset != draft.preset
                onEdit(if (connectionChanged) value.copy(remote = emptyList(), selected = emptySet()) else value)
                status = null
                submitError = null
            } else {
                submitError = sizeError
            }
        }

        fun updateDraft(value: CloudEngineDraft) = update(editor.copy(draft = value))

        fun updatedVoices(voices: List<CloudVoice>): CloudEngineDraft? {
            val error = draft.voiceError(voices)
            submitError = error
            return if (error == null) draft.copy(voices = voices) else null
        }

        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)) {
            if (packId == null) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)) {
                    CloudPreset.entries.forEach { preset ->
                        FintechButton(preset.label, style = if (draft.preset == preset) FintechButtonStyle.Primary
                            else FintechButtonStyle.Pill, size = ControlSize.Compact, enabled = editable) {
                            if (draft.preset != preset) {
                                keyVisible = false
                                voiceIdError = null
                                voiceNameError = null
                                update(editor.copy(draft = preset.draft(), voiceInput = EngineEditor.VoiceInput()))
                            }
                        }
                    }
                }
            }
            FintechTextField(draft.name, { updateDraft(draft.copy(name = it)) }, Modifier.fillMaxWidth(),
                enabled = editable, label = { Text("引擎名称") }, singleLine = true, isError = nameError != null,
                    supportingText = nameError?.let { message -> { Text(message) } })
            FintechTextField(draft.baseUrl, { updateDraft(draft.copy(baseUrl = it)) }, Modifier.fillMaxWidth(),
                enabled = editable, label = { Text("Base URL") }, singleLine = true, isError = baseUrlError != null,
                    supportingText = baseUrlError?.let { message -> { Text(message) } })
            FintechTextField(draft.model, { updateDraft(draft.copy(model = it)) }, Modifier.fillMaxWidth(),
                enabled = editable, label = { Text("模型 ID") }, singleLine = true, isError = modelError != null,
                    supportingText = modelError?.let { message -> { Text(message) } })
            CloudApiKeyField(draft.apiKeys, { updateDraft(draft.copy(apiKeys = it)) }, keyVisible,
                enabled = editable, optional = draft.preset.keyOptional, error = keyError)
            FintechButton(if (keyVisible) "隐藏 API Key" else "显示 API Key",
                style = FintechButtonStyle.Text, size = ControlSize.Compact, enabled = !saving) { keyVisible = !keyVisible }
            if (draft.preset.supportsInstructions) {
                FintechTextField(draft.instructions, { updateDraft(draft.copy(instructions = it)) }, Modifier.fillMaxWidth(),
                    enabled = editable, label = { Text("导演指令（可选）") }, maxLines = 3)
            }

            Text("已配置音色 · ${draft.voices.size}", color = colors.textPrimary, style = FintechTypography.CardTitle)
            if (draft.preset == CloudPreset.FISH) {
                Text("可填写 32 位 reference_id，留空使用默认音色", color = colors.textSecondary,
                    style = FintechTypography.Caption)
            }
            draft.voices.forEach { voice ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(voice.name, color = colors.textPrimary, style = FintechTypography.BodySemiBold)
                        Text("${voice.code.ifEmpty { "默认" }} · ${if (voice.gender == 1) "男声" else "女声"}",
                            color = colors.textSecondary, style = FintechTypography.Caption)
                    }
                    FintechButton("删除", style = FintechButtonStyle.Text, size = ControlSize.Compact,
                        enabled = editable) { updateDraft(draft.copy(voices = draft.voices - voice)) }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)) {
                FintechButton(if (voiceInput.expanded) "收起添加" else "+ 添加音色", style = FintechButtonStyle.Secondary,
                    size = ControlSize.Compact, enabled = editable) {
                    update(editor.copy(voiceInput = voiceInput.copy(expanded = !voiceInput.expanded)))
                }
                if (draft.preset.protocol == CloudProtocol.OPENAI_COMPAT) {
                    FintechButton(if (busy == "拉取") "拉取中…" else "拉取远端音色", style = FintechButtonStyle.Secondary,
                        size = ControlSize.Compact, enabled = editable) {
                        busy = "拉取"
                        status = null
                        submitError = null
                        val captured = draft
                        work = scope.launch {
                            try {
                                onDiscover(captured).fold({ found ->
                                    val available = found.filter { voice -> captured.voices.none { it.code == voice.code } }
                                    onEdit(editor.copy(remote = available, selected = available.mapTo(hashSetOf()) { it.code }))
                                    success = true
                                    status = if (available.isEmpty()) "远端音色已全部添加" else "找到 ${available.size} 条可添加音色"
                                }, {
                                    submitError = cloudVoiceDiscoveryError(it, captured.keys)
                                })
                            } finally {
                                busy = null
                            }
                        }
                    }
                }
            }
            if (voiceInput.expanded) {
                FintechTextField(voiceInput.code, {
                    voiceIdError = cloudVoiceIdError(it, true)
                    if (voiceIdError == null) update(editor.copy(voiceInput = voiceInput.copy(code = it)))
                    else submitError = voiceIdError
                }, Modifier.fillMaxWidth(), label = { Text("音色 ID") }, singleLine = true,
                    enabled = editable, isError = voiceIdError != null,
                    supportingText = voiceIdError?.let { message -> { Text(message) } })
                FintechTextField(voiceInput.name, {
                    voiceNameError = if (it.isEmpty()) null else cloudVoiceNameError(it)
                    if (voiceNameError == null) update(editor.copy(voiceInput = voiceInput.copy(name = it)))
                    else submitError = voiceNameError
                }, Modifier.fillMaxWidth(), label = { Text("音色显示名") }, singleLine = true,
                    enabled = editable, isError = voiceNameError != null,
                    supportingText = voiceNameError?.let { message -> { Text(message) } })
                Row(horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Sm), verticalAlignment = Alignment.CenterVertically) {
                    FintechButton(if (voiceInput.male) "男声" else "女声", style = FintechButtonStyle.Pill,
                        size = ControlSize.Compact, enabled = editable) {
                        update(editor.copy(voiceInput = voiceInput.copy(male = !voiceInput.male)))
                    }
                    FintechButton("加入音色", size = ControlSize.Compact,
                        enabled = editable && voiceIdError == null && voiceNameError == null) {
                        voiceIdError = cloudVoiceIdError(voiceInput.code, draft.preset == CloudPreset.FISH)
                        voiceNameError = cloudVoiceNameError(voiceInput.name)
                        submitError = voiceIdError ?: voiceNameError
                        if (submitError != null) return@FintechButton
                        val voice = CloudVoice(voiceInput.code.trim(), voiceInput.name.trim(), if (voiceInput.male) 1 else 0)
                        updatedVoices(draft.voices + voice)?.let {
                            update(editor.copy(draft = it, voiceInput = EngineEditor.VoiceInput()))
                        }
                    }
                }
            }
            if (remote.isNotEmpty()) {
                remote.forEach { voice ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("${voice.name} · ${voice.code}", Modifier.weight(1f), colors.textPrimary,
                            style = FintechTypography.Caption)
                        FintechCheckbox(voice.code in selected, {
                            onEdit(editor.copy(selected = if (it) selected + voice.code else selected - voice.code))
                        }, enabled = editable)
                    }
                }
                FintechButton("合并选中音色", size = ControlSize.Compact, enabled = selected.isNotEmpty() && editable) {
                    updatedVoices(draft.voices + remote.filter { it.code in selected })?.let {
                        update(editor.copy(draft = it, selected = emptySet(), remote = emptyList()))
                    }
                }
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)) {
                FintechButton(if (busy == "测试") "测试中…" else "测试", style = FintechButtonStyle.Secondary,
                    size = ControlSize.Compact, enabled = editable) {
                    val captured = draft
                    val validation = captured.validationError() ?: packNameError(captured.name)
                    if (validation != null) {
                        showSubmitErrors = true
                        submitError = validation
                    } else {
                        busy = "测试"
                        status = null
                        work = scope.launch {
                            try {
                                val result = onTest(packId, captured)
                                success = result.isSuccess
                                status = result.fold({ "试听成功 · $it ms" },
                                    { "试听失败 · ${redactCloudText(it.message ?: "合成异常", captured.keys)}" })
                            } finally {
                                busy = null
                            }
                        }
                    }
                }
                busy?.let { action ->
                    FintechButton("取消$action", style = FintechButtonStyle.Text, size = ControlSize.Compact) { work?.cancel() }
                }
                if (pack != null) {
                    FintechButton("删除引擎", style = FintechButtonStyle.Text, size = ControlSize.Compact,
                        enabled = editable) { deleting = pack }
                }
                moveEarlier?.let {
                    FintechButton("上移", style = FintechButtonStyle.Text, size = ControlSize.Compact, enabled = editable, onClick = it)
                }
                moveLater?.let {
                    FintechButton("下移", style = FintechButtonStyle.Text, size = ControlSize.Compact, enabled = editable, onClick = it)
                }
            }
            status?.let {
                Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = if (success) colors.readyFg else colors.warnFg, style = FintechTypography.Caption)
            }
        }
        submitError?.let {
            Text(it, Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
                color = colors.warnFg, style = FintechTypography.CaptionSemiBold)
        }
        FluidCardActions("保存", dismiss, confirmEnabled = editable, cancelEnabled = !saving) {
            val captured = draft
            showSubmitErrors = true
            submitError = captured.validationError() ?: packNameError(captured.name)
            if (submitError == null) {
                scope.launch {
                    submitError = onSave(packId, captured)
                    if (submitError == null) onSaved()
                }
            }
        }
    }
    FluidCardDialog(deleting, "删除云端引擎？", Icons.Rounded.DeleteOutline, { deleting = null }) { pack ->
        FluidCardMessage("「${pack.name}」及其 ${pack.speakerCount} 条声线将被移除。")
        FluidCardActions("删除", { deleting = null }) {
            deleting = null
            onDismiss()
            onDelete(pack)
        }
    }
}
