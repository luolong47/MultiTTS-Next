package com.multitts.next.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.multitts.next.ui.components.springPressEffect

import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.multitts.next.model.Speaker
import com.multitts.next.ui.components.ActionMenuItem
import com.multitts.next.ui.components.CircleSpeakerAvatar
import com.multitts.next.ui.components.EqualizerBars
import com.multitts.next.ui.components.FintechCheckbox
import com.multitts.next.ui.components.MiniSpecTag
import com.multitts.next.ui.components.RowActionMenu
import com.multitts.next.ui.components.SoftPill
import com.multitts.next.ui.components.springBounce
import com.multitts.next.ui.theme.LocalFintechColors
import com.multitts.next.ui.theme.FintechRadii
import com.multitts.next.ui.theme.FintechSpacing
import com.multitts.next.ui.theme.FintechTypography
import com.multitts.next.ui.theme.FintechMotion
import com.multitts.next.ui.theme.FintechStroke
import com.multitts.next.ui.theme.FintechDimensions
import com.multitts.next.engine.TtsRuntimeHub

private val PreviewVisual = 32.dp
private val VoiceListRowPadding = 10.dp
private val VoiceListRowOuterVertical = 2.dp
private val RowTagSpacing = 5.dp

@Composable
internal fun VoiceListRow(
    speaker: Speaker,
    driverStatus: TtsRuntimeHub.DriverStatus,
    isNarrator: Boolean,
    isDialogue: Boolean,
    dialogueSplitEnabled: Boolean,
    isPinned: Boolean,
    isSynthesizing: Boolean,
    isPlaying: Boolean,
    selectionMode: Boolean = false,
    selected: Boolean = false,
    modifier: Modifier = Modifier,
    onOpenTuning: () -> Unit,
    onSetNarrator: () -> Unit,
    onSetDialogue: () -> Unit,
    onTogglePinned: () -> Unit,
    onTogglePreview: () -> Unit,
    onToggleSelected: () -> Unit = {},
    onDelete: () -> Unit = {}
) {
    val colors = LocalFintechColors.current
    val isDialogueActive = isDialogue && dialogueSplitEnabled
    val menuVisibleState = remember { MutableTransitionState(false) }

    val rowShape = RoundedCornerShape(FintechRadii.Row)
    // 旁白与对话颜色互换并加重：旁白 = 深翠绿系，对话 = 深靛蓝系
    val narratorBg = colors.narratorHighlight.background
    val dialogueBg = colors.dialogueHighlight.background
    val rowBgModifier = when {
        selectionMode && selected -> Modifier
            .background(colors.brandTint, rowShape)
            .border(FintechStroke.Outline, colors.brandSolid, rowShape)
        selectionMode -> Modifier
        isNarrator && isDialogueActive -> Modifier
            .background(Brush.horizontalGradient(listOf(narratorBg, dialogueBg)), rowShape)
            .border(FintechStroke.Outline, colors.narratorHighlight.border, rowShape)
        isNarrator -> Modifier
            .background(narratorBg, rowShape)
            .border(FintechStroke.Outline, colors.narratorHighlight.border, rowShape)
        isDialogueActive -> Modifier
            .background(dialogueBg, rowShape)
            .border(FintechStroke.Outline, colors.dialogueHighlight.border, rowShape)
        else -> Modifier
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = VoiceListRowOuterVertical)
            .clip(rowShape)
            .then(rowBgModifier)
            .springBounce(
                pressedScale = FintechMotion.RowPressScale,
                shape = rowShape,
                onClick = if (selectionMode) onToggleSelected else onOpenTuning
            )
            .padding(VoiceListRowPadding),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (selectionMode) {
            FintechCheckbox(checked = selected, onCheckedChange = { onToggleSelected() })
            Spacer(Modifier.width(FintechSpacing.Xs))
        }
        CircleSpeakerAvatar(
            speaker = speaker,
            size = FintechDimensions.Avatar
        )
        Spacer(Modifier.width(FintechSpacing.Md))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(FintechSpacing.Xs)
        ) {
            // 第一行：人名 + 严格同高水平对齐的大标签（置顶 / 旁白 / 对话 / 多风格）
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(RowTagSpacing)
            ) {
                Text(
                    text = speaker.name,
                    style = FintechTypography.CardTitle.copy(
                        platformStyle = PlatformTextStyle(includeFontPadding = false)
                    ),
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (isPinned) {
                    SoftPill(
                        text = "置顶",
                        containerColor = colors.pinnedHighlight.background,
                        contentColor = colors.pinnedHighlight.foreground
                    )
                }
                if (isNarrator) {
                    SoftPill(
                        text = if (dialogueSplitEnabled) "旁白" else "主声线",
                        containerColor = colors.narratorHighlight.background,
                        contentColor = colors.narratorHighlight.foreground
                    )
                }
                if (isDialogueActive) {
                    SoftPill(
                        text = "对话",
                        containerColor = colors.dialogueHighlight.background,
                        contentColor = colors.dialogueHighlight.foreground
                    )
                }
                if (speaker.extendUI.isNotEmpty()) {
                    SoftPill(
                        text = "多风格",
                        containerColor = colors.surfaceSubtle,
                        contentColor = colors.textSecondary
                    )
                }
            }

            // 第二行：极简规格微标签（讯飞配音 / 24kHz），物理避开上方大标签
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(RowTagSpacing)
            ) {
                MiniSpecTag(text = speaker.groupName)
                if (!driverStatus.available) MiniSpecTag(text = "缺少插件")
            }

            // 第三行（原位纯文字）：完整展示声线介绍
            Text(
                text = speaker.desc.ifBlank { speaker.code },
                style = FintechTypography.Caption,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (!selectionMode) Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Xs)
        ) {
            VoicePreviewButton(speaker, isSynthesizing, isPlaying, driverStatus.unavailableReason == null, onTogglePreview)

            RowActionMenu(menuVisibleState, "${speaker.name}操作菜单") {
                ActionMenuItem(
                    icon = Icons.Rounded.RecordVoiceOver,
                    label = when {
                        isNarrator && !dialogueSplitEnabled -> "取消主声线"
                        isNarrator -> "取消旁白"
                        !dialogueSplitEnabled -> "设为主声线"
                        else -> "设为旁白"
                    },
                    selected = isNarrator,
                    accentColor = colors.narratorHighlight.foreground,
                    onClick = {
                        menuVisibleState.targetState = false
                        onSetNarrator()
                    }
                )
                HorizontalDivider(thickness = FintechStroke.Hairline, color = colors.hairline, modifier = Modifier.padding(horizontal = FintechSpacing.Sm))
                if (dialogueSplitEnabled) {
                    ActionMenuItem(
                        icon = Icons.Rounded.ChatBubbleOutline,
                        label = if (isDialogue) "取消对话" else "设为对话",
                        selected = isDialogue,
                        accentColor = colors.dialogueHighlight.foreground,
                        onClick = {
                            menuVisibleState.targetState = false
                            onSetDialogue()
                        }
                    )
                    HorizontalDivider(thickness = FintechStroke.Hairline, color = colors.hairline, modifier = Modifier.padding(horizontal = FintechSpacing.Sm))
                }
                ActionMenuItem(
                    icon = Icons.Rounded.PushPin,
                    label = if (isPinned) "取消置顶" else "置顶",
                    selected = isPinned,
                    accentColor = colors.pinnedHighlight.foreground,
                    onClick = {
                        menuVisibleState.targetState = false
                        onTogglePinned()
                    }
                )
                HorizontalDivider(thickness = FintechStroke.Hairline, color = colors.hairline, modifier = Modifier.padding(horizontal = FintechSpacing.Sm))
                ActionMenuItem(
                    icon = Icons.Rounded.DeleteOutline,
                    label = "删除声线",
                    onClick = {
                        menuVisibleState.targetState = false
                        onDelete()
                    }
                )
            }
        }
    }
}

@Composable
internal fun VoicePreviewButton(
    speaker: Speaker,
    isSynthesizing: Boolean,
    isPlaying: Boolean,
    available: Boolean,
    onTogglePreview: () -> Unit
) {
    val colors = LocalFintechColors.current
    val previewActive = isPlaying || isSynthesizing
    val previewDescription = when {
        isPlaying -> "停止播放 ${speaker.name}"
        isSynthesizing -> "停止合成 ${speaker.name}"
        else -> "试听 ${speaker.name}"
    }
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .size(FintechDimensions.CompactTouchTarget)
            .semantics { contentDescription = previewDescription }
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onTogglePreview),
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier.size(PreviewVisual)
                .springPressEffect(
                    interaction, true, FintechMotion.PressScale, CircleShape,
                    if (previewActive) colors.lightPressOverlay else colors.pressOverlay
                )
                .background(if (previewActive) colors.brandSolid else colors.surfaceSubtle),
            contentAlignment = Alignment.Center
        ) {
            when {
                isSynthesizing -> CircularProgressIndicator(
                    modifier = Modifier.size(FintechDimensions.IconSmall),
                    color = colors.onBrand,
                    strokeWidth = FintechStroke.Strong
                )
                isPlaying -> EqualizerBars(color = colors.onBrand)
                else -> Icon(
                    Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    tint = if (available) colors.textPrimary else colors.textTertiary,
                    modifier = Modifier.size(FintechDimensions.IconSmall)
                )
            }
        }
    }
}
