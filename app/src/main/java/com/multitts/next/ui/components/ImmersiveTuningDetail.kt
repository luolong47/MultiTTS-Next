package com.multitts.next.ui.components

import androidx.compose.foundation.BorderStroke

import com.multitts.next.data.DEFAULT_PREVIEW_TEXT

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import java.util.Locale
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Velocity
import androidx.compose.animation.core.animate
import kotlinx.coroutines.Job
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import com.multitts.next.model.Speaker
import com.multitts.next.engine.TtsRuntimeHub
import com.multitts.next.ui.theme.LocalFintechColors
import com.multitts.next.ui.theme.RoleHighlightColors
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import com.multitts.next.ui.theme.FintechRadii
import com.multitts.next.ui.theme.FintechSpacing
import com.multitts.next.ui.theme.FintechTypography
import com.multitts.next.ui.theme.FintechMotion
import com.multitts.next.ui.theme.FintechStroke
import com.multitts.next.ui.theme.FintechDimensions
import com.multitts.next.ui.theme.ControlSize
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private val TuningAvatar = 50.dp
private val TuningWaveHeight = 38.dp
private val TuningWaveMinBar = 10.dp
private val TuningWaveMaxBar = 36.dp
private val TuningActionHeight = 42.dp

private fun waveBarHeight(base: Int, tuning: Float, range: Int) =
    (base + tuning * range).dp

/**
 * 沉浸式深墨蓝声学调音台详情页（作为常驻主界面的平滑浮层，返回零白屏零延迟）
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ImmersiveTuningDetail(
    speaker: Speaker,
    driverStatus: TtsRuntimeHub.DriverStatus,
    isNarrator: Boolean,
    isDialogue: Boolean,
    dialogueSplitEnabled: Boolean = true,
    isSynthesizing: Boolean,
    isPlaying: Boolean,
    onBack: () -> Unit,
    onTuningChanged: (speed: Float, pitch: Float, volume: Float) -> Unit,
    onStyleChanged: (option: String, value: String) -> Unit,
    onSetNarrator: () -> Unit,
    onSetDialogue: () -> Unit,
    onTogglePreview: (Speaker, String) -> Unit
) {
    val colors = LocalFintechColors.current
    val speedRange = driverStatus.tuningSpeedRange
    var speed by remember(speaker.id, speedRange) { mutableStateOf(speaker.speed.coerceIn(speedRange)) }
    val pitchRange = driverStatus.tuningPitchRange
    var pitch by remember(speaker.id, pitchRange) { mutableStateOf(speaker.pitch.coerceIn(pitchRange)) }
    var volume by remember(speaker.id) { mutableStateOf(speaker.volume) }
    var selectedStyles by remember(speaker.id) { mutableStateOf(speaker.extendUI.associate { it.code to it.value }) }
    var previewText by remember { mutableStateOf(DEFAULT_PREVIEW_TEXT) }

    // 支持阻尼下拉手势关闭详情页
    var dragOffsetY by remember { mutableFloatStateOf(0f) }
    var springBack by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    val close by rememberUpdatedState(onBack)
    val threshold = with(LocalDensity.current) { 100.dp.toPx() }
    fun drag(amount: Float) {
        springBack?.cancel()
        dragOffsetY = (dragOffsetY + amount * 0.65f).coerceAtLeast(0f)
    }
    fun finishDrag(cancelled: Boolean = false) {
        if (!cancelled && dragOffsetY >= threshold) close()
        else if (dragOffsetY > 0f) {
            springBack?.cancel()
            springBack = scope.launch {
                animate(dragOffsetY, 0f, animationSpec = FintechMotion.Gentle()) { value, _ -> dragOffsetY = value }
            }
        }
    }
    val dismissDrag = Modifier.pointerInput(threshold) {
        detectVerticalDragGestures(
            onDragEnd = { finishDrag() },
            onDragCancel = { finishDrag(cancelled = true) },
            onVerticalDrag = { _, amount -> drag(amount) }
        )
    }
    val panelDrag = remember(threshold) {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput || available.y <= 0f) return Offset.Zero
                drag(available.y)
                return Offset(0f, available.y)
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                finishDrag()
                return Velocity.Zero
            }
        }
    }

    val barHeights = listOf(
        waveBarHeight(16, pitch, 8),
        waveBarHeight(22, speed, 7),
        waveBarHeight(18, volume, 9),
        waveBarHeight(26, speed, 8),
        waveBarHeight(14, pitch, 11),
        waveBarHeight(20, volume, 10),
        waveBarHeight(30, speed, 7)
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clipToBounds()
            .pointerInput(Unit) {}
            .offset { IntOffset(0, dragOffsetY.roundToInt()) }
            .background(
                Brush.verticalGradient(
                    colors = listOf(colors.tuningGradientStart, colors.tuningGradientEnd, colors.surfaceWhite)
                )
            )
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // 深墨蓝顶部沉浸声学区 (可下拉关闭，带橡皮筋阻尼)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .then(dismissDrag)
                    .padding(horizontal = FintechSpacing.Page, vertical = FintechSpacing.Sm),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(ControlSize.Standard.iconButton)
                            .clip(CircleShape)
                            .background(colors.onBrand.copy(alpha = 0.14f))
                            .springBounce(
                                shape = CircleShape,
                                pressOverlayColor = colors.lightPressOverlay
                            ) { onBack() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "返回",
                            tint = colors.onBrand,
                            modifier = Modifier.size(FintechDimensions.Icon)
                        )
                    }
                    Text(
                        text = speaker.groupName,
                        color = colors.onBrand.copy(alpha = 0.82f),
                        style = FintechTypography.Body,
                        fontWeight = FontWeight.SemiBold
                    )
                    Box(modifier = Modifier.size(ControlSize.Standard.iconButton))
                }

                Spacer(Modifier.height(FintechSpacing.Sm))

                CircleSpeakerAvatar(speaker, size = TuningAvatar)

                Spacer(Modifier.height(FintechSpacing.Sm))

                Text(
                    text = speaker.name,
                    color = colors.onBrand,
                    style = FintechTypography.PageTitle,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "${voiceLanguageLabel(speaker.locale)} · ${if (speaker.isOnline) "在线" else "离线"}",
                    color = colors.onBrand.copy(alpha = 0.68f),
                    style = FintechTypography.Caption
                )

                Spacer(Modifier.height(FintechSpacing.Sm))

                // 声学柱状动态图
                Row(
                    modifier = Modifier.height(TuningWaveHeight),
                    horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Sm),
                    verticalAlignment = Alignment.Bottom
                ) {
                    barHeights.forEachIndexed { idx, targetH ->
                        val animH by animateDpAsState(
                            targetValue = (targetH * 0.8f).coerceIn(TuningWaveMinBar, TuningWaveMaxBar),
                            animationSpec = FintechMotion.Gentle(),
                            label = "bar_$idx"
                        )
                        val isPeak = idx == barHeights.lastIndex || (isPlaying && idx % 2 == 0)
                        Box(
                            modifier = Modifier
                                .width(FintechDimensions.IconSmall)
                                .height(animH)
                                .clip(RoundedCornerShape(topStart = FintechRadii.Tag, topEnd = FintechRadii.Tag, bottomStart = FintechRadii.Tag, bottomEnd = FintechRadii.Tag))
                                .background(if (isPeak) colors.onBrand else colors.onBrand.copy(alpha = 0.22f))
                        )
                    }
                }
                Spacer(Modifier.height(FintechSpacing.Sm))
            }

            // 纯白大圆角操控面板
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .nestedScroll(panelDrag),
                color = colors.surfaceWhite,
                shape = RoundedCornerShape(topStart = FintechRadii.Sheet, topEnd = FintechRadii.Sheet),
                border = BorderStroke(FintechStroke.Hairline, colors.cardBorder)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .navigationBarsPadding()
                        .padding(horizontal = FintechSpacing.Page, vertical = FintechSpacing.Md),
                    verticalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)
                ) {
                    Box(Modifier.fillMaxWidth().then(dismissDrag).padding(vertical = FintechSpacing.Sm),
                        contentAlignment = Alignment.Center) { DragHandle() }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)
                    ) {
                        RoleAssignButton(
                            label = when {
                                isNarrator && !dialogueSplitEnabled -> "✓ 当前主声线"
                                isNarrator -> "✓ 当前旁白"
                                !dialogueSplitEnabled -> "设为主声线"
                                else -> "设为旁白"
                            },
                            selected = isNarrator,
                            highlight = colors.narratorHighlight,
                            onClick = onSetNarrator,
                            modifier = Modifier.weight(1f)
                        )
                        if (dialogueSplitEnabled) RoleAssignButton(
                            label = if (isDialogue) "取消对话" else "设为对话",
                            selected = isDialogue,
                            highlight = colors.dialogueHighlight,
                            onClick = onSetDialogue,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    for (opt in speaker.extendUI) {
                        Column(verticalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)) {
                            Text(
                                text = "${opt.name}选择",
                                style = FintechTypography.Caption,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.textSecondary
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Sm),
                                verticalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)
                            ) {
                                opt.candidates.forEach { (code, label) ->
                                    val selected = (selectedStyles[opt.code] ?: opt.value) == code
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(FintechRadii.Pill))
                                            .background(if (selected) colors.brandSolid else colors.surfaceSubtle)
                                            .semantics { this.selected = selected }
                                            .springBounce(
                                                shape = RoundedCornerShape(FintechRadii.Pill),
                                                pressOverlayColor = if (selected) colors.lightPressOverlay else colors.pressOverlay
                                            ) {
                                                selectedStyles = selectedStyles + (opt.code to code)
                                                onStyleChanged(opt.code, code)
                                            }
                                            .padding(horizontal = FintechSpacing.Lg, vertical = FintechSpacing.Sm)
                                    ) {
                                        Text(
                                            text = label,
                                            style = FintechTypography.Body,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (selected) colors.onBrand else colors.textPrimary
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 极简参数组
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(FintechRadii.Row))
                            .border(FintechStroke.Hairline, colors.hairline, RoundedCornerShape(FintechRadii.Row))
                            .background(colors.surfaceWhite)
                            .padding(horizontal = FintechSpacing.Lg, vertical = FintechSpacing.Sm),
                        verticalArrangement = Arrangement.spacedBy(FintechSpacing.None)
                    ) {
                        FintechSlider(
                            label = "语速",
                            valueLabel = "${String.format(Locale.ROOT, "%.2f", speed)}x",
                            value = speed,
                            valueRange = speedRange,
                            onValueChangeFinished = { onTuningChanged(speed, pitch, volume) }
                        ) {
                            speed = (it * 20).roundToInt() / 20f
                        }
                        HorizontalDivider(thickness = FintechStroke.Hairline, color = colors.hairline)
                        FintechSlider(
                            label = "音调",
                            valueLabel = "${String.format(Locale.ROOT, "%.2f", pitch)}x",
                            value = pitch,
                            valueRange = pitchRange,
                            enabled = driverStatus.supportsPitch,
                            onValueChangeFinished = { onTuningChanged(speed, pitch, volume) }
                        ) {
                            pitch = (it * 20).roundToInt() / 20f
                        }
                        if (!driverStatus.supportsPitch) {
                            Text("当前引擎不支持音调调节", style = FintechTypography.Caption, color = colors.textSecondary)
                        }
                        HorizontalDivider(thickness = FintechStroke.Hairline, color = colors.hairline)
                        FintechSlider(
                            label = "音量",
                            valueLabel = "${(volume * 100).roundToInt()}%",
                            value = volume,
                            valueRange = 0.2f..2.0f,
                            onValueChangeFinished = { onTuningChanged(speed, pitch, volume) }
                        ) {
                            volume = (it * 20).roundToInt() / 20f
                        }
                    }

                    val defaultStyle = speaker.extendUI.firstOrNull { it.code == "style" }?.defaultValue
                    FintechButton(if (defaultStyle == null) "重置倍率" else "重置默认", style = FintechButtonStyle.Secondary) {
                        speed = 1f.coerceIn(speedRange)
                        pitch = 1f.coerceIn(pitchRange)
                        volume = 1f
                        onTuningChanged(speed, pitch, volume)
                        if (defaultStyle != null) {
                            selectedStyles = selectedStyles + ("style" to defaultStyle)
                            onStyleChanged("style", defaultStyle)
                        }
                    }

                    FintechTextField(
                        value = previewText,
                        onValueChange = { previewText = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        placeholder = { Text("输入试听文本…") }
                    )

                    val canPreview = driverStatus.unavailableReason == null || isPlaying || isSynthesizing
                    val previewTint = if (canPreview) colors.onBrand else colors.textSecondary
                    FintechButton(
                        modifier = Modifier.fillMaxWidth(),
                        enabled = canPreview,
                        onClick = {
                            val options = speaker.extendUI.map { it.copy(value = selectedStyles[it.code] ?: it.value) }
                            onTogglePreview(speaker.copy(speed = speed, pitch = pitch, volume = volume, extendUI = options), previewText)
                        }
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)
                        ) {
                            when {
                                isSynthesizing -> {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(FintechDimensions.IconSmall),
                                        color = colors.onBrand,
                                        strokeWidth = FintechStroke.Strong
                                    )
                                    Text("正在合成试听 · 点击停止", color = colors.onBrand, fontWeight = FontWeight.SemiBold, style = FintechTypography.Body)
                                }
                                isPlaying -> {
                                    EqualizerBars(color = colors.onBrand)
                                    Text("正在播放试听 · 点击停止", color = colors.onBrand, fontWeight = FontWeight.SemiBold, style = FintechTypography.Body)
                                }
                                else -> {
                                    Icon(Icons.Rounded.GraphicEq, contentDescription = null, tint = previewTint, modifier = Modifier.size(FintechDimensions.Icon))
                                    Text(
                                        if (canPreview) "立即试听此声线" else "试听不可用",
                                        color = previewTint,
                                        style = FintechTypography.BodySemiBold
                                    )
                                }
                            }
                        }
                    }
                    driverStatus.unavailableReason?.let {
                        Text(it, color = colors.textSecondary, style = FintechTypography.Caption)
                    }
                }
            }
        }
    }
}
@Composable
private fun RoleAssignButton(
    label: String,
    selected: Boolean,
    highlight: RoleHighlightColors,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalFintechColors.current
    Box(
        modifier = modifier
            .height(TuningActionHeight)
            .clip(RoundedCornerShape(FintechRadii.Row))
            .background(if (selected) highlight.background else colors.surfaceSubtle)
            .semantics { this.selected = selected }
            .springBounce(
                shape = RoundedCornerShape(FintechRadii.Row),
                role = Role.Button
            ) { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = FintechTypography.Body,
            fontWeight = FontWeight.SemiBold,
            color = if (selected) highlight.foreground else colors.textPrimary
        )
    }
}
