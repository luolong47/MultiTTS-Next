package com.multitts.next.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.semantics.Role

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.multitts.next.engine.RuntimeLogExport
import com.multitts.next.engine.toExportLine
import com.multitts.next.model.LogEntry
import com.multitts.next.ui.theme.LocalFintechColors
import com.multitts.next.ui.theme.FintechMotion
import com.multitts.next.ui.theme.FintechRadii
import com.multitts.next.ui.theme.FintechTypography
import com.multitts.next.ui.theme.FintechSpacing
import com.multitts.next.ui.theme.FintechStroke
import com.multitts.next.ui.theme.FintechDimensions
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private val DragHandleArea = 24.dp
private val SheetExpandThreshold = 24.dp
private val SheetDismissThreshold = 56.dp
private val EmptyLogsHeight = 150.dp

/**
 * 动效 3：支持阻尼橡皮筋回弹和速度吸附的运行日志抽屉
 */
@Composable
internal fun DampedLogsSheet(
    visible: Boolean,
    logs: List<LogEntry>,
    onSave: (RuntimeLogExport) -> Unit,
    onShowMessage: (String) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = LocalFintechColors.current
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        AnimatedVisibility(visible, Modifier.matchParentSize(), enter = fadeIn(), exit = fadeOut()) {
            Box(
                Modifier.fillMaxSize().background(colors.scrim)
                    .springBounce(enabled = visible, pressedScale = 1f, pressOverlayColor = Color.Transparent, onClick = onDismiss)
            )
        }
        AnimatedVisibility(
            visible = visible,
            enter = slideInVertically(FintechMotion.Smooth()) { it },
            exit = slideOutVertically(FintechMotion.Smooth()) { it }
        ) {
            DampedLogsContent(logs, onSave, onShowMessage, onClear, onDismiss)
        }
    }
}

@Composable
private fun DampedLogsContent(
    logs: List<LogEntry>,
    onSave: (RuntimeLogExport) -> Unit,
    onShowMessage: (String) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = LocalFintechColors.current
    val scope = rememberCoroutineScope()
    val offsetY = remember { Animatable(0f) }
    val density = LocalDensity.current
    val context = LocalContext.current
    var expanded by remember { mutableStateOf(false) }
    var confirmingClear by remember { mutableStateOf(false) }
    var sharing by remember { mutableStateOf(false) }
    val exportMenu = remember { MutableTransitionState(false) }

    BoxWithConstraints(
        modifier = Modifier.fillMaxWidth().statusBarsPadding(),
        contentAlignment = Alignment.BottomCenter
    ) {
        val availableHeight = maxHeight
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (expanded) Modifier.fillMaxHeight() else Modifier)
                .offset { IntOffset(0, offsetY.value.roundToInt()) },
            color = colors.surfaceWhite,
            border = BorderStroke(FintechStroke.Hairline, colors.cardBorder),
            shape = RoundedCornerShape(topStart = FintechRadii.Sheet, topEnd = FintechRadii.Sheet)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = FintechSpacing.Page)
                        .height(DragHandleArea)
                        .pointerInput(expanded, density) {
                            var drag = 0f
                            detectVerticalDragGestures(
                                onDragStart = { drag = 0f },
                                onDragEnd = {
                                    scope.launch {
                                        when {
                                            drag < -SheetExpandThreshold.toPx() && !expanded -> expanded = true
                                            drag > SheetDismissThreshold.toPx() && expanded -> expanded = false
                                            drag > SheetDismissThreshold.toPx() -> {
                                                onDismiss()
                                                return@launch
                                            }
                                        }
                                        offsetY.animateTo(0f, FintechMotion.Gentle())
                                    }
                                },
                                onDragCancel = { scope.launch { offsetY.animateTo(0f, FintechMotion.Gentle()) } },
                                onVerticalDrag = { _, amount ->
                                    drag += amount
                                    val offset = (drag * 0.55f).coerceAtLeast(-FintechSpacing.Lg.toPx())
                                    scope.launch { offsetY.snapTo(offset) }
                                }
                            )
                        },
                    contentAlignment = Alignment.Center
                ) {
                    DragHandle()
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = FintechSpacing.Page),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("运行日志", style = FintechTypography.DialogTitle, color = colors.textPrimary)
                    Row(horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Sm), verticalAlignment = Alignment.CenterVertically) {
                        Box {
                            LogSheetAction("导出", Icons.Rounded.FileDownload, logs.isNotEmpty() && !sharing) {
                                exportMenu.targetState = !exportMenu.targetState
                            }
                            ActionMenu(exportMenu, width = FintechDimensions.WideMenuWidth) {
                                ActionMenuItem(Icons.Rounded.Share, "分享日志文件", enabled = logs.isNotEmpty() && !sharing) {
                                    exportMenu.targetState = false
                                    val snapshot = snapshotRuntimeLogs(context, logs)
                                    sharing = true
                                    scope.launch {
                                        try {
                                            shareRuntimeLogs(context, snapshot, onShowMessage)
                                        } finally {
                                            sharing = false
                                        }
                                    }
                                }
                                ActionMenuItem(Icons.Rounded.Save, "保存到本地", enabled = logs.isNotEmpty()) {
                                    exportMenu.targetState = false
                                    onSave(snapshotRuntimeLogs(context, logs))
                                }
                            }
                        }
                        LogSheetAction("清空", Icons.Rounded.DeleteSweep, logs.isNotEmpty()) {
                            confirmingClear = true
                        }
                    }
                }
                HorizontalDivider(Modifier.padding(horizontal = FintechSpacing.Page), thickness = FintechStroke.Hairline, color = colors.hairline)

                val listHeight = when {
                    expanded -> Modifier.weight(1f)
                    logs.isEmpty() -> Modifier.height(minOf(EmptyLogsHeight, availableHeight * 0.42f))
                    else -> Modifier.height(availableHeight * 0.44f)
                }

                if (logs.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxWidth().then(listHeight),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("暂无日志记录", color = colors.textSecondary, style = FintechTypography.Body)
                    }
                } else {
                    val listState = rememberLazyListState()
                    FintechScrollList(
                        listState = listState,
                        modifier = listHeight,
                        contentPadding = PaddingValues(horizontal = FintechSpacing.Page)
                    ) {
                        items(logs) { log ->
                            RuntimeLogRow(log, onShowMessage)
                            HorizontalDivider(thickness = FintechStroke.Hairline, color = colors.hairline)
                        }
                    }
                }
                Spacer(Modifier.height(FintechSpacing.Md))
            }
        }
    }
    FluidCardDialog(
        value = logs.size.takeIf { confirmingClear && it > 0 },
        title = "清空运行日志？",
        icon = Icons.Rounded.DeleteSweep,
        onDismiss = { confirmingClear = false }
    ) { count ->
        FluidCardMessage("将清空当前 $count 条本地运行日志。")
        FluidCardActions("清空日志", onCancel = { confirmingClear = false }) {
            confirmingClear = false
            onClear()
        }
    }
}

@Composable
private fun LogSheetAction(label: String, icon: ImageVector, enabled: Boolean, onClick: () -> Unit) {
    val colors = LocalFintechColors.current
    val shape = RoundedCornerShape(FintechRadii.Control)
    val tint = if (enabled) colors.textPrimary else colors.textDisabled
    Row(
        modifier = Modifier.clip(shape).background(colors.surfaceSubtle)
            .springBounce(enabled = enabled, shape = shape, role = Role.Button, onClick = onClick)
            .heightIn(min = FintechDimensions.CompactTouchTarget)
            .padding(horizontal = FintechSpacing.Sm, vertical = FintechSpacing.Sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Xs)
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(FintechDimensions.IconSmall), tint = tint)
        Text(label, style = FintechTypography.Caption, fontWeight = FontWeight.SemiBold, color = tint)
    }
}

@Composable
private fun RuntimeLogRow(log: LogEntry, onShowMessage: (String) -> Unit) {
    val colors = LocalFintechColors.current
    val context = LocalContext.current
    var pressed by remember { mutableStateOf(false) }
    val copyLog by rememberUpdatedState {
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText("运行日志", log.toExportLine()))
        onShowMessage("已复制到剪贴板")
    }
    val levelColor = when (log.level) {
        "WARN", "ERR" -> colors.warnFg
        else -> colors.brandAccent
    }
    Column(
        Modifier.fillMaxWidth()
            .background(if (pressed) colors.pressOverlay else Color.Transparent)
            .pointerInput(log) {
                detectTapGestures(
                    onPress = {
                        pressed = true
                        try {
                            tryAwaitRelease()
                        } finally {
                            pressed = false
                        }
                    },
                    onLongPress = { copyLog() }
                )
            }
            .semantics {
                onLongClick(label = "复制日志") {
                    copyLog()
                    true
                }
            }
            .padding(vertical = FintechSpacing.Sm)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)) {
            Text(log.time, style = FintechTypography.MonoCaption, color = colors.textTertiary)
            Text(log.level, style = FintechTypography.MonoCaption, fontWeight = FontWeight.Bold, color = levelColor)
            Text("[${log.tag}]", style = FintechTypography.MonoCaption, color = colors.textSecondary)
        }
        Spacer(Modifier.height(FintechSpacing.Xs))
        Text(log.message, style = FintechTypography.MonoCaption, color = colors.textPrimary)
    }
}
