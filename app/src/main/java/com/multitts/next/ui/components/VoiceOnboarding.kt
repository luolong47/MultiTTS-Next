package com.multitts.next.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.multitts.next.model.Speaker
import com.multitts.next.model.VoicePack
import com.multitts.next.ui.screens.VoicePreviewButton
import com.multitts.next.ui.theme.LocalFintechColors
import com.multitts.next.ui.theme.FintechRadii
import com.multitts.next.ui.theme.FintechSpacing
import com.multitts.next.ui.theme.FintechTypography
import com.multitts.next.ui.theme.FintechDimensions

private val CompactAvatar = 32.dp
private val VoicePickerMaxHeight = 250.dp

@Composable
internal fun VoiceOnboarding(
    hasVoices: Boolean,
    packs: List<VoicePack>,
    voicesAdded: Boolean,
    narratorChosen: Boolean,
    readingOpened: Boolean,
    onUseExistingVoices: () -> Unit,
    onReadingGuideOpened: () -> Unit,
    eligibleSpeakers: List<Speaker>,
    narrator: Speaker?,
    dialogueSplitEnabled: Boolean,
    onPickZip: () -> Unit,
    onAddCloudEngine: () -> Unit,
    onTogglePreview: (Speaker) -> Unit,
    synthesizingSpeakerId: String?,
    playingSpeakerId: String?,
    onSetNarrator: (Speaker) -> Unit,
    onConnectReading: () -> Unit,
    onOpenSystemTts: () -> Unit,
    onDismiss: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalFintechColors.current
    val voiceLabel = if (dialogueSplitEnabled) "旁白声线" else "主声线"
    val narratorAvailable = narrator != null && eligibleSpeakers.any { it.id == narrator.id }
    val importComplete = voicesAdded && hasVoices
    val narratorReady = narratorChosen && narratorAvailable
    val complete = importComplete && narratorReady && readingOpened
    var adding by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var connecting by remember { mutableStateOf(false) }

    Surface(
        modifier = modifier.fillMaxWidth().padding(horizontal = FintechSpacing.Page, vertical = FintechSpacing.Sm),
        shape = RoundedCornerShape(FintechRadii.Card),
        color = colors.surfaceWhite
    ) {
        Column(
            modifier = Modifier
                .then(if (!hasVoices) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                .padding(horizontal = FintechSpacing.Md, vertical = FintechSpacing.Sm),
            verticalArrangement = Arrangement.spacedBy(FintechSpacing.Xs)
        ) {
            Text(
                if (complete) "已完成引导" else "开始使用",
                color = colors.textPrimary,
                fontWeight = FontWeight.Bold,
                style = FintechTypography.CardTitle,
                modifier = Modifier.padding(vertical = FintechSpacing.Sm)
            )
            GuideStep(
                1, if (importComplete) "已添加 ${packs.size} 个语音包" else "添加声线",
                completed = importComplete,
                onClick = { adding = true }
            )
            GuideStep(
                2, if (narratorReady) "已选${voiceLabel} · ${narrator?.name}" else "选择默认声线",
                enabled = importComplete,
                completed = narratorReady,
                speaker = narrator?.takeIf { narratorReady },
                hint = when {
                    !importComplete -> "先添加声线"
                    eligibleSpeakers.isEmpty() -> "暂无可用声线"
                    else -> null
                },
                onClick = { picking = true }
            )
            GuideStep(
                3, "一键接入阅读",
                enabled = importComplete && narratorReady,
                completed = readingOpened,
                hint = if (!importComplete || !narratorReady) "先选择默认声线" else null,
                onClick = {
                    connecting = true
                    onReadingGuideOpened()
                }
            )
            FluidCardAction(if (complete) "完成并收起" else "跳过并忽略", primary = complete) {
                onDismiss(complete)
            }
        }
    }

    FluidCardDialog(
        value = Unit.takeIf { adding },
        title = "添加声线",
        icon = null,
        onDismiss = { adding = false }
    ) {
        if (hasVoices) {
            FluidCardAction("使用已有语音包") {
                adding = false
                onUseExistingVoices()
            }
        }
        FluidCardAction("导入语音包", primary = !hasVoices) {
            adding = false
            onPickZip()
        }
        FluidCardAction("添加云端引擎", primary = false) {
            adding = false
            onAddCloudEngine()
        }
    }

    FluidCardDialog(
        value = Unit.takeIf { picking && hasVoices },
        title = "选择${voiceLabel}",
        icon = Icons.Rounded.RecordVoiceOver,
        onDismiss = { picking = false },
        resizeForKeyboard = true
    ) {
        var query by remember { mutableStateOf("") }
        var selectedPackId by remember { mutableStateOf<String?>(null) }
        val sourcePackId = selectedPackId?.takeIf { id -> packs.any { it.packId == id } }
        val listState = rememberLazyListState()
        val search = query.trim()
        val speakers = eligibleSpeakers.filter {
            (sourcePackId == null || it.packId == sourcePackId) &&
                (it.name.contains(search, true) || it.groupName.contains(search, true))
        }
        LaunchedEffect(sourcePackId, search) { listState.scrollToItem(0) }
        if (packs.size > 1) {
            VoiceSourceFilters(
                packs, sourcePackId, unselectedBackground = colors.surfaceSubtle,
                onSelect = { selectedPackId = it }
            )
        }
        if (eligibleSpeakers.isEmpty()) {
            FluidCardMessage("当前没有可用声线。")
        }
        if (eligibleSpeakers.isNotEmpty()) FintechTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text("搜索声线") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        if (eligibleSpeakers.isNotEmpty() && speakers.isEmpty()) Text("没有匹配的声线", color = colors.textSecondary)
        if (speakers.isNotEmpty()) {
            FintechScrollList(
                listState = listState,
                modifier = Modifier.weight(1f, fill = false).heightIn(max = VoicePickerMaxHeight),
                showScrollbar = false,
                contentPadding = PaddingValues(horizontal = FintechSpacing.Sm)
            ) {
                items(speakers, key = { it.id }) { speaker ->
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            picking = false
                            onSetNarrator(speaker)
                        }.padding(horizontal = FintechSpacing.Sm, vertical = FintechSpacing.Sm),
                        horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Sm),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircleSpeakerAvatar(speaker, size = CompactAvatar)
                        Column(Modifier.weight(1f)) {
                            Text(speaker.name, color = colors.textPrimary, fontWeight = FontWeight.SemiBold)
                            Text(speaker.groupName, color = colors.textSecondary, style = FintechTypography.Caption)
                        }
                        VoicePreviewButton(speaker, speaker.id == synthesizingSpeakerId,
                            speaker.id == playingSpeakerId, available = true, onTogglePreview = { onTogglePreview(speaker) })
                    }
                }
            }
        }
    }
    FluidCardDialog(
        value = Unit.takeIf { connecting && narratorReady },
        title = "一键接入阅读",
        icon = Icons.Rounded.MenuBook,
        showClose = false,
        onDismiss = { connecting = false }
    ) {
        FluidCardMessage("可以导入阅读的 HTTP 朗读源，也可以在 Android 设置中将 MultiTTS Next 设为系统语音引擎。")
        FluidCardAction("接入阅读 (Legado) HTTP 源") {
            connecting = false
            onConnectReading()
        }
        FluidCardAction("设为系统 TTS 引擎", primary = false) {
            connecting = false
            onOpenSystemTts()
        }
        FluidCardAction("取消", primary = false) { connecting = false }
    }
}

@Composable
private fun GuideStep(
    number: Int,
    label: String,
    enabled: Boolean = true,
    completed: Boolean = false,
    hint: String? = null,
    speaker: Speaker? = null,
    onClick: () -> Unit
) {
    FintechButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
        style = if (completed) FintechButtonStyle.Completed else FintechButtonStyle.Primary
    ) {
        Text(
            "第 ${number} 步 · $label",
            modifier = Modifier.weight(1f),
            style = FintechTypography.Body,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        speaker?.let { CircleSpeakerAvatar(it, size = FintechDimensions.SmallAvatar, modifier = Modifier.padding(horizontal = FintechSpacing.Sm)) }
        if (completed) {
            Icon(Icons.Rounded.Check, "已完成", modifier = Modifier.size(FintechDimensions.IconSmall))
        } else if (hint != null) {
            Text(hint, Modifier.padding(start = FintechSpacing.Sm), style = FintechTypography.Caption)
        }
    }
}
