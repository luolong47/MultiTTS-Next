package com.multitts.next.ui.screens

import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.multitts.next.engine.ReplaceProcessor
import com.multitts.next.ui.components.FintechButton
import com.multitts.next.ui.components.SettingsSwitchRow
import com.multitts.next.ui.components.FintechButtonStyle
import com.multitts.next.ui.components.FintechHeroCard
import com.multitts.next.ui.components.FintechSectionCard
import com.multitts.next.ui.components.FintechSlider
import com.multitts.next.ui.components.FintechScrollList
import com.multitts.next.ui.theme.ControlSize
import com.multitts.next.ui.components.FintechTopBar
import com.multitts.next.ui.components.IosSegmentedControl
import com.multitts.next.ui.components.IosSwitch
import com.multitts.next.ui.components.SoftPill
import com.multitts.next.ui.components.springBounce
import com.multitts.next.ui.components.staggeredCascade
import com.multitts.next.ui.theme.LocalFintechColors
import com.multitts.next.model.ThemeMode
import com.multitts.next.ui.theme.FintechSpacing
import com.multitts.next.ui.theme.FintechTypography
import com.multitts.next.ui.theme.FintechMotion
import com.multitts.next.ui.theme.FintechDimensions
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(
    forwardRunning: Boolean,
    forwardStarting: Boolean,
    forwardCount: Int,
    dialogueSplitEnabled: Boolean,
    keepUnpinnedOnTop: Boolean,
    wakeLockEnabled: Boolean,
    localConfigPriority: Boolean,
    notifyKeepAlive: Boolean,
    maxSentenceLength: Int,
    silenceTrimEnabled: Boolean,
    themeMode: ThemeMode,
    logsCount: Int,
    listState: LazyListState,
    onToggleForward: () -> Unit,
    onToggleDialogueSplit: () -> Unit,
    onToggleKeepUnpinnedOnTop: () -> Unit,
    onMaxSentenceLengthChanged: (Int) -> Unit,
    onToggleSilenceTrim: () -> Unit,
    onToggleWakeLock: () -> Unit,
    onToggleLocalConfigPriority: () -> Unit,
    onToggleNotifyKeepAlive: () -> Unit,
    onThemeModeChanged: (ThemeMode) -> Unit,
    onOpenLogs: () -> Unit,
    onConnectReading: () -> Unit,
    onOpenSystemTts: () -> Unit,
    onOpenSetupGuide: () -> Unit,
    onShowMessage: (String) -> Unit
) {
    val colors = LocalFintechColors.current
    var sentenceDraft by remember(maxSentenceLength) { mutableStateOf(maxSentenceLength) }
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val powerManager = remember(context) { context.getSystemService(PowerManager::class.java) }
    val packageName = context.packageName
    var ignoringBatteryOptimizations by remember(context) {
        mutableStateOf(powerManager?.isIgnoringBatteryOptimizations(packageName) == true)
    }
    DisposableEffect(lifecycle, powerManager, packageName) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                ignoringBatteryOptimizations = powerManager?.isIgnoringBatteryOptimizations(packageName) == true
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.canvasBg)
    ) {
        FintechTopBar("设置")

        val epochMs = remember { System.currentTimeMillis() }

        FintechScrollList(
            listState = listState,
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(
                start = FintechSpacing.Page,
                end = FintechSpacing.Page,
                top = FintechSpacing.Sm,
                bottom = FintechDimensions.ListBottomPadding
            ),
            verticalArrangement = Arrangement.spacedBy(FintechSpacing.Md)
        ) {
            // 深墨蓝 HTTP 转发服务 Hero 卡
            item {
                FintechHeroCard(Modifier.staggeredCascade(0, "settings", epochMs)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = FintechSpacing.Md)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)
                            ) {
                                Text(
                                    text = "HTTP 转发",
                                    color = colors.onBrand,
                                    style = FintechTypography.CardTitle,
                                    fontWeight = FontWeight.Bold
                                )
                                SoftPill(
                                    text = when {
                                        forwardStarting -> "正在启动…"
                                        forwardRunning -> "运行中 :8774"
                                        else -> "已停止"
                                    },
                                    containerColor = if (forwardRunning) colors.heroStatusOn else colors.onBrand.copy(alpha = 0.2f),
                                    contentColor = colors.onBrand
                                )
                            }
                            Spacer(Modifier.height(FintechSpacing.Xs))
                            Text(
                                text = "127.0.0.1:8774 · 已转发 $forwardCount 次",
                                color = colors.onBrand.copy(alpha = 0.76f),
                                style = FintechTypography.Caption
                            )
                        }
                        IosSwitch(
                            checked = forwardRunning,
                            enabled = !forwardStarting,
                            onCheckedChange = { onToggleForward() },
                            contentDescription = "HTTP 转发"
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)
                    ) {
                        FintechButton("添至阅读", Modifier.weight(1f), FintechButtonStyle.Hero,
                            ControlSize.Compact, onClick = onConnectReading)
                        FintechButton("系统 TTS", Modifier.weight(1f), FintechButtonStyle.Hero,
                            ControlSize.Compact, onClick = onOpenSystemTts)
                    }
                }
            }

            // 合成管线
            item {
                FintechSectionCard("朗读与音频处理", modifier = Modifier.staggeredCascade(1, "settings", epochMs)) {
                    row {
                        SettingsSwitchRow("对话与旁白分轨", "自动区分引号内的对话与旁白声线", dialogueSplitEnabled, onToggleDialogueSplit)
                    }
                    row {
                        SettingsSwitchRow(
                            "优先使用本地配置",
                            "开启后沿用本地调音，旧版转发也沿用本地选定的声线。关闭后外部语速、音调和音量会与声线调音相乘。",
                            localConfigPriority,
                            onToggleLocalConfigPriority
                        )
                    }
                    row {
                        val range = ReplaceProcessor.sentenceLengthRange
                        FintechSlider(
                            label = "句长限制",
                            valueLabel = "$sentenceDraft 字",
                            value = sentenceDraft.toFloat(),
                            valueRange = range.first.toFloat()..range.last.toFloat(),
                            modifier = Modifier.padding(horizontal = FintechSpacing.Lg, vertical = FintechSpacing.Md),
                            description = "限制单次合成句子长度，较小值首句响应更快",
                            onValueChangeFinished = { onMaxSentenceLengthChanged(sentenceDraft) },
                            onValueChange = { sentenceDraft = it.roundToInt() }
                        )
                    }
                    row {
                        SettingsSwitchRow(
                            "静音检测",
                            "开启后自动压缩音频中的过长无声空白，让句间衔接更紧凑",
                            silenceTrimEnabled,
                            onToggleSilenceTrim
                        )
                    }
                }
            }

            item {
                FintechSectionCard("后台保活", modifier = Modifier.staggeredCascade(2, "settings", epochMs)) {
                    row {
                        SettingsSwitchRow("防止锁屏休眠", "防止锁屏朗读中断", wakeLockEnabled, onToggleWakeLock)
                    }
                    row {
                        SettingsSwitchRow(
                            "通知保活",
                            "系统 TTS 朗读时常驻前台通知，降低后台中断概率",
                            notifyKeepAlive,
                            onToggleNotifyKeepAlive
                        )
                    }
                    row { shape ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .springBounce(
                                    pressedScale = FintechMotion.RowPressScale,
                                    shape = shape
                                ) {
                                    if (ignoringBatteryOptimizations) {
                                        onShowMessage("已处于电池优化白名单")
                                    } else {
                                        try {
                                            context.startActivity(
                                                Intent(
                                                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                                    Uri.parse("package:$packageName")
                                                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                            )
                                        } catch (_: Exception) {
                                            try {
                                                context.startActivity(
                                                    Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                )
                                            } catch (_: Exception) {
                                                onShowMessage("无法打开系统电池优化设置")
                                            }
                                        }
                                    }
                                }
                                .padding(horizontal = FintechSpacing.Lg, vertical = FintechSpacing.Md),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = FintechSpacing.Md)) {
                                Text("忽略电池优化", style = FintechTypography.Body, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
                                Text(
                                    if (ignoringBatteryOptimizations) "已关闭电池优化" else "未忽略，后台朗读可能被系统杀掉",
                                    style = FintechTypography.Caption,
                                    color = colors.textSecondary
                                )
                            }
                            Text("›", style = FintechTypography.DialogTitle, color = colors.textTertiary, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }

            item {
                FintechSectionCard("声音列表", modifier = Modifier.staggeredCascade(3, "settings", epochMs)) {
                    row {
                        SettingsSwitchRow(
                            "取消置顶后暂留上方",
                            "开启后，取消置顶的声线暂留在置顶区下方。关闭后，声线回到列表原位。",
                            keepUnpinnedOnTop,
                            onToggleKeepUnpinnedOnTop
                        )
                    }
                }
            }

            item {
                FintechSectionCard("外观与诊断", modifier = Modifier.staggeredCascade(4, "settings", epochMs)) {
                    row {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(FintechSpacing.Lg),
                            verticalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)
                        ) {
                            Text("界面主题", style = FintechTypography.Body, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
                            IosSegmentedControl(
                                items = listOf("跟随系统", "浅色", "极夜深色"),
                                selectedIndex = ThemeMode.entries.indexOf(themeMode),
                                onSelected = { idx -> onThemeModeChanged(ThemeMode.entries[idx]) }
                            )
                        }
                    }
                    row { shape ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .springBounce(pressedScale = FintechMotion.RowPressScale, shape = shape, onClick = onOpenLogs)
                                .padding(horizontal = FintechSpacing.Lg, vertical = FintechSpacing.Md),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column {
                                Text("实时运行日志", style = FintechTypography.Body, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
                                Text("$logsCount 条本地记录", style = FintechTypography.Caption, color = colors.textSecondary)
                            }
                            Text("›", style = FintechTypography.DialogTitle, color = colors.textTertiary, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }

            item {
                FintechSectionCard("帮助与关于") {
                    row { shape -> SettingsLinkRow("接入引导", shape, onOpenSetupGuide) }
                    row { shape ->
                        SettingsLinkRow("GitHub", shape) {
                            try {
                                context.startActivity(Intent(Intent.ACTION_VIEW,
                                    Uri.parse("https://github.com/CatechumenLee/MultiTTS-Next")))
                            } catch (_: android.content.ActivityNotFoundException) {
                                onShowMessage("无法打开 GitHub")
                            }
                        }
                    }
                }
            }

            item {
                Text(
                    text = "MultiTTS Next · 多源语音朗读容器",
                    modifier = Modifier
                        .fillMaxWidth()
                        .staggeredCascade(5, "settings", epochMs)
                        .padding(vertical = FintechSpacing.Xs),
                    fontFamily = FontFamily.Monospace,
                    style = FintechTypography.Caption,
                    textAlign = TextAlign.Center,
                    color = colors.textTertiary
                )
            }
        }
    }
}

@Composable
private fun SettingsLinkRow(label: String, shape: Shape, onClick: () -> Unit) {
    val colors = LocalFintechColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .springBounce(pressedScale = FintechMotion.RowPressScale, shape = shape, onClick = onClick)
            .padding(horizontal = FintechSpacing.Lg, vertical = FintechSpacing.Md),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, Modifier.weight(1f), style = FintechTypography.Body,
            fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
        Text("›", style = FintechTypography.DialogTitle, color = colors.textTertiary, fontWeight = FontWeight.Medium)
    }
}
