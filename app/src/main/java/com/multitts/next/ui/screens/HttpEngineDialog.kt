package com.multitts.next.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.multitts.next.engine.HttpEngineDraft
import com.multitts.next.engine.HTTP_ENGINE_CONFIG_LIMIT_MESSAGE
import com.multitts.next.engine.httpEngineConfigFits
import com.multitts.next.engine.httpRequestFailureMessage
import com.multitts.next.ui.components.FintechButton
import com.multitts.next.ui.components.FintechButtonStyle
import com.multitts.next.ui.components.FintechTextField
import com.multitts.next.data.EngineEditor
import com.multitts.next.ui.components.FluidCardActions
import com.multitts.next.ui.components.FluidCardDialog
import com.multitts.next.ui.theme.ControlSize
import com.multitts.next.ui.theme.FintechRadii
import com.multitts.next.ui.theme.FintechSpacing
import com.multitts.next.ui.theme.FintechTypography
import com.multitts.next.ui.theme.LocalFintechColors
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
internal fun HttpEngineDialog(
    editor: EngineEditor.Http?,
    target: EngineEntry?,
    onEdit: (EngineEditor.Http) -> Unit,
    onDismiss: () -> Unit,
    onSave: suspend (String, String, HttpEngineDraft) -> String?,
    onTest: suspend (String, String, HttpEngineDraft) -> Result<Long>,
    onSaved: () -> Unit
) {
    val colors = LocalFintechColors.current
    val scope = rememberCoroutineScope()
    var testJob by remember { mutableStateOf<Job?>(null) }
    val saving = editor?.saving == true
    val dismiss = {
        if (!saving) {
            testJob?.cancel()
            onDismiss()
        }
    }
    val value = if (editor == null || target == null) null else target to editor
    FluidCardDialog(value, "编辑网络引擎", Icons.Rounded.Edit, dismiss, resizeForKeyboard = true) { (entry, current) ->
        val (item, pack) = entry
        val voicePack = checkNotNull(pack)
        val key = voicePack.packId to item.code
        val draft = current.draft
        var validateFields by rememberSaveable(key) { mutableStateOf(false) }
        var testing by remember(key) { mutableStateOf(false) }
        var status by remember(key) { mutableStateOf<String?>(null) }
        var success by remember(key) { mutableStateOf(false) }
        val validation = if (validateFields) remember(draft) { draft.validate() } else null

        fun edit(updated: HttpEngineDraft) {
            if (httpEngineConfigFits(updated.url, updated.headers, updated.note)) {
                onEdit(current.copy(draft = updated))
                status = null
            } else {
                success = false
                status = HTTP_ENGINE_CONFIG_LIMIT_MESSAGE
            }
        }

        Column(
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(FintechSpacing.Md)
        ) {
            Text("${item.name} · ${item.code}", style = FintechTypography.Caption, color = colors.textSecondary)
            Text("配置仅应用于「${voicePack.name}」", style = FintechTypography.Caption, color = colors.textSecondary)
            FintechTextField(
                draft.url, { edit(draft.copy(url = it)) }, Modifier.fillMaxWidth(),
                enabled = !saving && !testing, label = { Text("请求模板（URL）") }, minLines = 2, maxLines = 4,
                isError = validation?.urlError != null,
                supportingText = validation?.urlError?.let { message -> { Text(message) } }
            )
            FintechTextField(
                draft.headers, { edit(draft.copy(headers = it)) }, Modifier.fillMaxWidth(),
                enabled = !saving && !testing, label = { Text("请求头（Headers JSON）") }, maxLines = 3,
                isError = validation?.headersError != null,
                supportingText = validation?.headersError?.let { message -> { Text(message) } }
            )
            FintechTextField(
                draft.note, { edit(draft.copy(note = it)) }, Modifier.fillMaxWidth(),
                enabled = !saving && !testing, label = { Text("备注") }, singleLine = true
            )
            Row(horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)) {
                FintechButton(if (testing) "测试中…" else "测试", style = FintechButtonStyle.Secondary,
                    size = ControlSize.Compact, enabled = !testing && !saving) {
                    validateFields = true
                    if (draft.validate().message == null) {
                        testing = true
                        status = null
                        testJob = scope.launch {
                            try {
                                val result = onTest(voicePack.packId, item.code, draft)
                                success = result.isSuccess
                                status = result.fold({ "试听成功 · $it ms" },
                                    { "试听失败 · ${httpRequestFailureMessage(it) ?: it.message ?: "合成异常"}" })
                            } finally {
                                testing = false
                            }
                        }
                    }
                }
                if (testing) {
                    FintechButton("取消测试", style = FintechButtonStyle.Text, size = ControlSize.Compact) {
                        testJob?.cancel()
                    }
                }
            }
            status?.let { message ->
                Text(message, Modifier.fillMaxWidth()
                    .background(if (success) colors.readyBg else colors.warnBg, RoundedCornerShape(FintechRadii.Control))
                    .padding(FintechSpacing.Sm).semantics { liveRegion = LiveRegionMode.Polite },
                    style = FintechTypography.Caption, color = if (success) colors.readyFg else colors.warnFg)
            }
        }
        FluidCardActions("保存", dismiss, confirmEnabled = !saving && !testing, cancelEnabled = !saving) {
            validateFields = true
            if (draft.validate().message == null) {
                scope.launch {
                    val error = onSave(voicePack.packId, item.code, draft)
                    if (error == null) {
                        onSaved()
                    } else {
                        success = false
                        status = error
                    }
                }
            }
        }
    }
}
