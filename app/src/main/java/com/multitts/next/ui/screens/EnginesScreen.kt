package com.multitts.next.ui.screens

import com.multitts.next.model.EngineKey
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.zIndex
import androidx.compose.ui.unit.dp
import com.multitts.next.model.EngineInfo
import com.multitts.next.engine.EngineHealthTracker
import com.multitts.next.engine.TtsRuntimeHub
import com.multitts.next.model.EngineKind
import com.multitts.next.model.OfflinePluginStatus
import com.multitts.next.model.Speaker
import com.multitts.next.model.VoicePack
import com.multitts.next.ui.components.ActionMenuItem
import com.multitts.next.ui.components.FintechScrollList
import com.multitts.next.ui.components.FintechTopBar
import com.multitts.next.ui.components.FintechButton
import com.multitts.next.ui.components.FintechButtonStyle
import com.multitts.next.ui.components.FintechHeroCard
import com.multitts.next.ui.components.FintechSectionCard
import com.multitts.next.ui.components.FintechSectionLabel
import com.multitts.next.ui.components.FintechSectionSurface
import com.multitts.next.ui.components.FintechTextField
import com.multitts.next.ui.components.FluidCardActions
import com.multitts.next.ui.components.FluidCardDialog
import com.multitts.next.ui.components.RowActionMenu
import com.multitts.next.ui.theme.ControlSize
import com.multitts.next.ui.components.FluidCardMessage
import com.multitts.next.ui.components.IosSwitch
import com.multitts.next.ui.components.SoftPill
import com.multitts.next.ui.components.springBounce
import com.multitts.next.ui.components.staggeredCascade
import com.multitts.next.ui.theme.LocalFintechColors
import com.multitts.next.ui.theme.FintechRadii
import com.multitts.next.ui.theme.FintechSpacing
import com.multitts.next.ui.theme.FintechTypography
import com.multitts.next.ui.theme.FintechMotion
import com.multitts.next.ui.theme.FintechDimensions
import com.multitts.next.ui.theme.FintechStroke
import com.multitts.next.ui.theme.FintechElevation
import com.multitts.next.engine.HttpEngineDraft
import com.multitts.next.engine.CLOUD_PACK_SOURCE
import com.multitts.next.engine.CloudEngineDraft
import com.multitts.next.engine.CloudVoice
import com.multitts.next.data.EngineEditor
import com.multitts.next.data.storage.cleanVoicePackName
import kotlinx.coroutines.launch

private val ReorderEdge = 64.dp

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun EnginesScreen(
    engines: List<EngineInfo>,
    packEngines: Map<EngineKey, EngineInfo>,
    packs: List<VoicePack>,
    speakers: List<Speaker>,
    listState: LazyListState,
    cooldowns: Map<EngineKey, EngineHealthTracker.Cooldown>,
    onOpenLogs: () -> Unit,
    onResetCooldown: (EngineKey) -> Unit,
    onToggleEngine: (String) -> Unit,
    onUninstallPack: (VoicePack) -> Unit,
    onRenamePack: suspend (String, String) -> String?,
    editor: EngineEditor?,
    onOpenHttpEditor: (String, String) -> Unit,
    onOpenCloudEditor: (String?) -> Unit,
    onEditEngine: (EngineEditor) -> Unit,
    onDismissEngine: () -> Unit,
    onSaveHttpEngine: suspend (String, String, HttpEngineDraft) -> String?,
    onTestHttpEngine: suspend (String, String, HttpEngineDraft) -> Result<Long>,
    onSaveCloudEngine: suspend (String?, CloudEngineDraft) -> String?,
    onTestCloudEngine: suspend (String?, CloudEngineDraft) -> Result<Long>,
    onDiscoverCloudVoices: suspend (CloudEngineDraft) -> Result<List<CloudVoice>>,
    onReorderPacks: (List<String>) -> Unit,
    onOpenImport: () -> Unit,
    onShowMessage: (String) -> Unit
) {
    val colors = LocalFintechColors.current
    val speakersByPack = remember(speakers) { speakers.groupBy { it.packId } }
    var expandedOfflineCode by remember { mutableStateOf<String?>(null) }
    var uninstallId by remember { mutableStateOf<String?>(null) }
    var renameId by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val packsById = remember(packs) { packs.associateBy { it.packId } }
    val installed = remember(packs) { packs.filter { it.source != CLOUD_PACK_SOURCE } }
    val sharedPacks = remember(packEngines, packsById) {
        packEngines.keys.groupBy(EngineKey::engineCode)
            .filterValues { it.size > 1 }
            .mapValues { (_, keys) -> keys.mapNotNull { packsById[it.packId]?.name } }
    }
    val cloudList = remember(packs, packEngines) {
        packs.filter { it.source == CLOUD_PACK_SOURCE }.mapNotNull { pack ->
            packEngines[EngineKey(pack.packId, "cloud_${pack.packId}")]?.let { EngineEntry(it, pack) }
        }
    }
    val cloudEditor = editor as? EngineEditor.Cloud
    val cloudPack = cloudEditor?.packId?.let(packsById::get)
    val cloudIndex = cloudList.indexOfFirst { it.pack?.packId == cloudPack?.packId }
    fun moveCloud(offset: Int): (() -> Unit)? {
        val pack = cloudPack ?: return null
        val adjacent = cloudList.getOrNull(cloudIndex + offset)?.pack ?: return null
        return {
            val order = packs.map { it.packId }.toMutableList()
            val from = order.indexOf(pack.packId)
            val to = order.indexOf(adjacent.packId)
            order[from] = adjacent.packId
            order[to] = pack.packId
            onReorderPacks(order)
        }
    }
    CloudEngineDialog(
        cloudEditor, cloudPack, onEditEngine, onDismissEngine,
        { name ->
            val cleaned = cleanVoicePackName(name, fallback = "")
            when {
                cleaned.isBlank() -> "请输入引擎名称"
                packs.any { it.packId != cloudEditor?.packId && it.name.equals(cleaned, ignoreCase = true) } ->
                    "已有同名语音包或引擎，请换个名称"
                else -> null
            }
        },
        onSaveCloudEngine, onTestCloudEngine, onDiscoverCloudVoices, onUninstallPack,
        moveCloud(-1), moveCloud(1), { onShowMessage("已保存云端引擎") }
    )
    val pluginList = remember(packs, packEngines) {
        packs.flatMap { pack ->
            packEngines.asSequence().filter { (key, engine) ->
                key.packId == pack.packId && engine.kind == EngineKind.HTTP_PLUGIN
            }.map { (_, engine) -> EngineEntry(engine, pack) }.toList()
        }
    }
    val httpEditor = editor as? EngineEditor.Http
    HttpEngineDialog(
        editor = httpEditor,
        target = pluginList.firstOrNull { it.pack?.packId == httpEditor?.packId && it.engine.code == httpEditor?.code },
        onEdit = onEditEngine,
        onDismiss = onDismissEngine,
        onSave = onSaveHttpEngine,
        onTest = onTestHttpEngine,
        onSaved = { onShowMessage("已保存引擎配置") }
    )
    FluidCardDialog(
        value = packs.firstOrNull { it.packId == uninstallId },
        title = "卸载语音包？",
        icon = Icons.Rounded.DeleteOutline,
        onDismiss = { uninstallId = null }
    ) { pack ->
        FluidCardMessage("「${pack.name}」包含 ${pack.speakerCount} 条声线。卸载后将移除这些声线及包内资源。")
        FluidCardActions("卸载语音包", onCancel = { uninstallId = null }) {
            uninstallId = null
            onUninstallPack(pack)
        }
    }
    FluidCardDialog(
        value = packs.firstOrNull { it.packId == renameId },
        title = "重命名语音包",
        icon = Icons.Rounded.Edit,
        onDismiss = { renameId = null },
        resizeForKeyboard = true
    ) { pack ->
        var input by remember(pack.packId) { mutableStateOf(pack.name) }
        var error by remember(pack.packId) { mutableStateOf<String?>(null) }
        var saving by remember(pack.packId) { mutableStateOf(false) }
        FintechTextField(
            value = input,
            onValueChange = { input = it; error = null },
            label = { Text("语音包名称") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            enabled = !saving,
            isError = error != null,
            supportingText = error?.let { message -> { Text(message) } }
        )
        FluidCardActions("保存名称", onCancel = { renameId = null },
            confirmEnabled = !saving, cancelEnabled = !saving) {
            saving = true
            scope.launch {
                error = onRenamePack(pack.packId, input)
                saving = false
                if (error == null && renameId == pack.packId) renameId = null
            }
        }
    }

    val packIds = remember(installed) { installed.map { it.packId } }
    var pendingOrder by remember(packIds) { mutableStateOf<List<String>?>(null) }
    var draggedId by remember(packIds) { mutableStateOf<String?>(null) }
    var dragCenter by remember { mutableStateOf(0f) }
    val displayedIds = pendingOrder ?: packIds

    fun moveDraggedPack() {
        val id = draggedId ?: return
        val order = pendingOrder ?: packIds
        val from = order.indexOf(id)
        val visible = listState.layoutInfo.visibleItemsInfo
        val current = visible.firstOrNull { it.key == id } ?: return
        val orderedVisible = visible.filter { it.key in order }
        if (orderedVisible.zipWithNext().any { (a, b) -> order.indexOf(a.key) > order.indexOf(b.key) }) return
        val currentCenter = current.offset + current.size / 2f
        val target = if (dragCenter > currentCenter) {
            orderedVisible.lastOrNull { it.offset > current.offset && dragCenter >= it.offset + it.size / 2f }
        } else {
            orderedVisible.firstOrNull { it.offset < current.offset && dragCenter <= it.offset + it.size / 2f }
        } ?: return
        val to = order.indexOf(target.key)
        pendingOrder = order.toMutableList().apply { add(to, removeAt(from)) }
    }

    val edge = with(LocalDensity.current) { ReorderEdge.toPx() }
    val maxStep = with(LocalDensity.current) { FintechSpacing.Md.toPx() }
    LaunchedEffect(draggedId) {
        while (draggedId != null) {
            withFrameNanos {
                val layout = listState.layoutInfo
                val visible = layout.visibleItemsInfo.associateBy { it.key }
                val nearTop = dragCenter < layout.viewportStartOffset + edge && packIds.any { it !in visible } &&
                    visible[displayedIds.first()] == null
                val nearBottom = dragCenter > layout.viewportEndOffset - edge && visible[displayedIds.last()] == null
                if (nearTop || nearBottom) {
                    listState.dispatchRawDelta(if (nearTop) -maxStep else maxStep)
                    moveDraggedPack()
                }
            }
        }
    }

    val offlineList = remember(engines) { engines.filter { it.kind == EngineKind.OFFLINE_PLUGIN } }
    val onlineList = remember(packs, packEngines, engines) {
        val entries = packs.flatMap { pack ->
            packEngines.asSequence().filter { (key, engine) ->
                key.packId == pack.packId && engine.kind == EngineKind.ONLINE_PROTOCOL
            }.map { (_, engine) -> EngineEntry(engine, pack) }.toList()
        }
        entries + engines.filter { engine -> engine.kind == EngineKind.ONLINE_PROTOCOL &&
            entries.none { it.engine.code == engine.code } }.map(::EngineEntry)
    }
    val enabledCount = remember(engines) { engines.count { it.enabled } }
    val readyOfflineCount = remember(offlineList) {
        offlineList.count { it.offlineStatus == OfflinePluginStatus.READY }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.canvasBg)
    ) {
        FintechTopBar("引擎扩展")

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
            // 深午夜蓝 Hero Card
            item {
                FintechHeroCard {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)
                    ) {
                        Column {
                            Text(
                                text = "引擎与语音包",
                                color = colors.onBrand,
                                style = FintechTypography.CardTitle,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(Modifier.height(FintechSpacing.Xs))
                            Text(
                                text = "已启用 $enabledCount 个引擎 · ${installed.size} 个语音包" +
                                    if (offlineList.isEmpty()) "" else " · 离线引擎就绪 $readyOfflineCount/${offlineList.size}",
                                color = colors.onBrand.copy(alpha = 0.76f),
                                style = FintechTypography.Caption
                            )
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Sm),
                            verticalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)) {
                            FintechButton("+ 导入包", style = FintechButtonStyle.Hero,
                                size = ControlSize.Compact, onClick = onOpenImport)
                            FintechButton("+ 云端引擎", style = FintechButtonStyle.Hero, size = ControlSize.Compact) {
                                onOpenCloudEditor(null)
                            }
                        }
                    }
                }
            }

            if (installed.isNotEmpty()) {
                item {
                    FintechSectionLabel("已安装语音包", "${installed.size} 个")
                }
                items(displayedIds, key = { it }) { id ->
                    val pack = packsById.getValue(id)
                    val packSpeakers = speakersByPack[pack.packId].orEmpty()
                    val dragging = draggedId == id
                    val menu = remember { MutableTransitionState(false) }
                    FintechSectionSurface(
                        modifier = Modifier
                            .zIndex(if (dragging) 1f else 0f)
                            .animateItem(fadeInSpec = null, fadeOutSpec = null,
                                placementSpec = if (dragging) null else FintechMotion.Smooth())
                            .graphicsLayer {
                                if (dragging) {
                                    val info = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == id }
                                    if (info != null) translationY = dragCenter - info.offset - info.size / 2f
                                } else translationY = 0f
                            },
                        elevation = if (dragging) FintechElevation.RaisedCard else FintechElevation.Card
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(start = FintechSpacing.Lg, end = FintechSpacing.Sm),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)
                                .combinedClickable(onClick = {}, onLongClick = { menu.targetState = true },
                                    onLongClickLabel = "语音包操作")
                                .padding(vertical = FintechSpacing.Md)) {
                                Text(pack.name, style = FintechTypography.Body, fontWeight = FontWeight.SemiBold,
                                    color = colors.textPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Row(
                                    modifier = Modifier.padding(top = FintechSpacing.Xs),
                                    horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Sm),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("${pack.speakerCount} 条声线", style = FintechTypography.Caption, color = colors.textSecondary)
                                    if (packSpeakers.any { it.isOnline }) {
                                        SoftPill(text = "在线", containerColor = colors.onlineLabelBg, contentColor = colors.onlineLabelFg)
                                    }
                                    if (packSpeakers.any { !it.isOnline }) {
                                        SoftPill(text = "离线", containerColor = colors.offlineLabelBg, contentColor = colors.offlineLabelFg)
                                    }
                                }
                            }
                            if (packs.size > 1) {
                                Box(
                                    Modifier.size(FintechDimensions.CompactTouchTarget).draggable(
                                        state = rememberDraggableState { change ->
                                            dragCenter += change
                                            moveDraggedPack()
                                        },
                                        orientation = Orientation.Vertical,
                                        startDragImmediately = true,
                                        onDragStarted = {
                                            listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == id }?.let {
                                                pendingOrder = displayedIds
                                                dragCenter = it.offset + it.size / 2f
                                                draggedId = id
                                            }
                                        },
                                        onDragStopped = {
                                            if (draggedId == id) {
                                                draggedId = null
                                                val order = pendingOrder
                                                if (order != null && order != packIds) {
                                                    val remaining = order.iterator()
                                                    onReorderPacks(packs.map { pack ->
                                                        if (pack.source == CLOUD_PACK_SOURCE) pack.packId else remaining.next()
                                                    })
                                                }
                                                else pendingOrder = null
                                            }
                                        }
                                    ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Rounded.DragHandle, "拖动排序：${pack.name}", tint = colors.textTertiary)
                                }
                            }
                            RowActionMenu(menu, "语音包操作：${pack.name}") {
                                ActionMenuItem(Icons.Rounded.Edit, "重命名", false, colors.brandSolid) {
                                    menu.targetState = false
                                    renameId = id
                                }
                                HorizontalDivider(thickness = FintechStroke.Hairline, color = colors.hairline,
                                    modifier = Modifier.padding(horizontal = FintechSpacing.Sm))
                                ActionMenuItem(Icons.Rounded.DeleteOutline, "卸载语音包", false, colors.brandSolid) {
                                    menu.targetState = false
                                    uninstallId = id
                                }
                            }
                        }
                    }
                }
            }

            if (sharedPacks.isNotEmpty()) {
                item {
                    FintechSectionCard("共享引擎开关") {
                        engines.filter { it.code in sharedPacks }.forEach { engine ->
                            val names = sharedPacks.getValue(engine.code)
                            row(key = engine.code) {
                                Row(
                                    Modifier.fillMaxWidth().padding(horizontal = FintechSpacing.Lg, vertical = FintechSpacing.Md),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(Modifier.weight(1f).padding(end = FintechSpacing.Md)) {
                                        Text(engine.name, style = FintechTypography.CardTitle, color = colors.textPrimary)
                                        Text(names.joinToString("、"), style = FintechTypography.Caption, color = colors.textSecondary)
                                    }
                                    EngineSwitch(engine, "${engine.name}（${names.size} 个语音包）", onToggleEngine)
                                }
                            }
                        }
                    }
                }
            }

            if (cloudList.isNotEmpty()) {
                item {
                    EngineGroupSection(
                        title = "云端 AI 引擎",
                        entries = cloudList,
                        expandedCode = null,
                        cooldowns = cooldowns,
                        sharedEngineCodes = sharedPacks.keys,
                        onOpenLogs = onOpenLogs,
                        onResetCooldown = onResetCooldown,
                        onToggleEngine = onToggleEngine,
                        onRowClick = { onOpenCloudEditor(checkNotNull(it.pack).packId) },
                        onActionButtonClick = {}
                    )
                }
            }

            if (onlineList.isNotEmpty()) {
                item {
                    EngineGroupSection(
                        title = "在线语音引擎",
                        entries = onlineList,
                        expandedCode = null,
                        cooldowns = cooldowns,
                        sharedEngineCodes = sharedPacks.keys,
                        onOpenLogs = onOpenLogs,
                        onResetCooldown = onResetCooldown,
                        onToggleEngine = onToggleEngine,
                        onRowClick = { (eng) ->
                            val status = TtsRuntimeHub.inspectDriver(eng)
                            onShowMessage(
                                if (!status.available) "「${eng.name}」暂不可用"
                                else status.unavailableReason ?: "${eng.name} 已就绪（${eng.speakerCount} 声线）"
                            )
                        },
                        onActionButtonClick = {}
                    )
                }
            }

            if (pluginList.isNotEmpty()) {
                item {
                    EngineGroupSection(
                        title = "自定义网络引擎",
                        entries = pluginList,
                        expandedCode = null,
                        cooldowns = cooldowns,
                        sharedEngineCodes = sharedPacks.keys,
                        onOpenLogs = onOpenLogs,
                        onResetCooldown = onResetCooldown,
                        onToggleEngine = onToggleEngine,
                        onRowClick = { (engine, pack) ->
                            pack?.let { onOpenHttpEditor(it.packId, engine.code) }
                        },
                        onActionButtonClick = {}
                    )
                }
            }
            if (offlineList.isNotEmpty()) {
                item {
                    EngineGroupSection(
                        title = "离线语音插件",
                        entries = offlineList.map(::EngineEntry),
                        expandedCode = expandedOfflineCode,
                        cooldowns = cooldowns,
                        sharedEngineCodes = sharedPacks.keys,
                        onOpenLogs = onOpenLogs,
                        onResetCooldown = onResetCooldown,
                        onToggleEngine = onToggleEngine,
                        onRowClick = { (eng) ->
                            expandedOfflineCode = if (expandedOfflineCode == eng.code) null else eng.code
                        },
                        onActionButtonClick = { eng ->
                            val reason = TtsRuntimeHub.inspectDriver(eng).unavailableReason
                            onShowMessage(
                                when {
                                    eng.offlineStatus == OfflinePluginStatus.READY && reason == null ->
                                        "「${eng.name}」离线引擎已就绪，可直接试听与朗读"
                                    reason != null -> "「${eng.name}」：$reason"
                                    eng.offlineStatus == OfflinePluginStatus.PLUGIN_MISSING ->
                                        "「${eng.name}」暂不支持内置离线合成，当前内置支持 IssTTS（isstts）与 BDeTTS（bdetts）离线语音包"
                                    else -> "「${eng.name}」离线引擎尚不可用"
                                }
                            )
                        }
                    )
                }
            }
        }
    }
}

internal data class EngineEntry(val engine: EngineInfo, val pack: VoicePack? = null)

@Composable
private fun EngineSwitch(engine: EngineInfo, label: String, onToggle: (String) -> Unit) {
    val action = if (engine.enabled) "停用" else "启用"
    IosSwitch(
        checked = engine.enabled,
        contentDescription = "$action $label 引擎",
        onCheckedChange = { onToggle(engine.code) }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EngineGroupSection(
    title: String,
    entries: List<EngineEntry>,
    expandedCode: String?,
    sharedEngineCodes: Set<String>,
    cooldowns: Map<EngineKey, EngineHealthTracker.Cooldown>,
    onOpenLogs: () -> Unit,
    onResetCooldown: (EngineKey) -> Unit,
    onToggleEngine: (String) -> Unit,
    onRowClick: (EngineEntry) -> Unit,
    onActionButtonClick: (EngineInfo) -> Unit
) {
    val colors = LocalFintechColors.current
    val epochMs = remember(entries.size) { System.currentTimeMillis() }
    FintechSectionCard(title) {
        entries.forEachIndexed { idx, entry ->
            val (engine, pack) = entry
            val engineKey = EngineKey(pack?.packId.orEmpty(), engine.code)
            row(key = pack?.packId to engine.code) { rowShape ->
                val cooling = cooldowns[engineKey]
                val driver = TtsRuntimeHub.inspectDriver(engine)
                val isRowExpanded = expandedCode == engine.code && engine.kind == EngineKind.OFFLINE_PLUGIN
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .staggeredCascade(idx, "engines", epochMs)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .springBounce(
                                pressedScale = FintechMotion.RowPressScale,
                                shape = rowShape
                            ) { onRowClick(entry) }
                            .padding(horizontal = FintechSpacing.Lg, vertical = FintechSpacing.Md),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier.weight(1f).padding(end = FintechSpacing.Md),
                            verticalArrangement = Arrangement.spacedBy(FintechSpacing.Xs)
                        ) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Sm),
                                verticalArrangement = Arrangement.spacedBy(FintechSpacing.Xs)
                            ) {
                                Text(
                                    text = engine.name,
                                    style = FintechTypography.CardTitle,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.textPrimary,
                                    modifier = Modifier.align(Alignment.CenterVertically)
                                )
                                SoftPill(
                                    text = "${engine.speakerCount} 声线",
                                    containerColor = colors.surfaceSubtle,
                                    contentColor = colors.textSecondary,
                                    modifier = Modifier.align(Alignment.CenterVertically)
                                )
                                if (cooling != null) {
                                    SoftPill("冷却中 ${cooling.seconds}s", colors.warnBg, colors.warnFg,
                                        modifier = Modifier.align(Alignment.CenterVertically))
                                } else if (engine.kind == EngineKind.OFFLINE_PLUGIN) {
                                    val ready = engine.offlineStatus == OfflinePluginStatus.READY &&
                                        driver.unavailableReason == null
                                    val (label, bg, fg) = when {
                                        ready -> Triple("已就绪", colors.readyBg, colors.readyFg)
                                        engine.offlineStatus == OfflinePluginStatus.RESOURCE_MISSING ->
                                            Triple("缺少资源", colors.warnBg, colors.warnFg)
                                        engine.offlineStatus == OfflinePluginStatus.READY ->
                                            Triple("暂不可用", colors.warnBg, colors.warnFg)
                                        else -> Triple("需装插件", colors.warnBg, colors.warnFg)
                                    }
                                    SoftPill(
                                        text = label,
                                        containerColor = bg,
                                        contentColor = fg,
                                        modifier = Modifier.align(Alignment.CenterVertically)
                                    )
                                } else if (!driver.available) {
                                    SoftPill(
                                        text = "暂不可用",
                                        containerColor = colors.warnBg,
                                        contentColor = colors.warnFg,
                                        modifier = Modifier.align(Alignment.CenterVertically)
                                    )
                                } else if (driver.unavailableReason == null) {
                                    SoftPill(
                                        text = "已就绪",
                                        containerColor = colors.readyBg,
                                        contentColor = colors.readyFg,
                                        modifier = Modifier.align(Alignment.CenterVertically)
                                    )
                                }
                                if (driver.requiresLogin) {
                                    SoftPill(
                                        text = if (engine.isLoggedIn) "已登录" else "需要登录",
                                        containerColor = colors.warnBg,
                                        contentColor = colors.warnFg,
                                        modifier = Modifier.align(Alignment.CenterVertically)
                                    )
                                }
                            }
                            Text(
                                text = if (pack == null || engine.kind == EngineKind.CLOUD_AI) engine.note
                                    else "${pack.name} · ${engine.note}",
                                style = FintechTypography.Caption,
                                color = colors.textSecondary
                            )
                            if (cooling != null) {
                                Text(cooling.reason, style = FintechTypography.Caption, color = colors.warnFg)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)) {
                                    FintechButton("立即恢复", style = FintechButtonStyle.Text, size = ControlSize.Compact) {
                                        onResetCooldown(engineKey)
                                    }
                                    FintechButton("查看运行日志", style = FintechButtonStyle.Text, size = ControlSize.Compact,
                                        onClick = onOpenLogs)
                                }
                            }
                        }
                        if (engine.code !in sharedEngineCodes) EngineSwitch(engine, engine.name, onToggleEngine)
                    }

                    // 原位流体展开插件详情（Fluid Morph 展开，比生硬弹窗更轻量优雅）
                    AnimatedVisibility(
                        visible = isRowExpanded,
                        enter = expandVertically(FintechMotion.Smooth()) + fadeIn(),
                        exit = shrinkVertically(FintechMotion.Smooth()) + fadeOut()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = FintechSpacing.Lg, end = FintechSpacing.Lg, bottom = FintechSpacing.Md)
                                .clip(RoundedCornerShape(FintechRadii.Row))
                                .background(colors.surfaceSubtle)
                                .padding(FintechSpacing.Md),
                            verticalArrangement = Arrangement.spacedBy(FintechSpacing.Xs)
                        ) {
                            val detail = when {
                                engine.pluginPackageName != null -> "插件包名 ${engine.pluginPackageName}"
                                driver.unavailableReason != null -> driver.unavailableReason
                                engine.offlineStatus == OfflinePluginStatus.READY -> "内置离线引擎 · 资源已就绪"
                                else -> "离线引擎状态：${engine.offlineStatus.name}"
                            }
                            Text(
                                text = detail,
                                fontFamily = FontFamily.Monospace,
                                style = FintechTypography.Caption,
                                color = colors.textSecondary
                            )
                            Spacer(Modifier.height(FintechSpacing.Xs))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(FintechRadii.Control))
                                    .background(colors.brandSolid)
                                    .springBounce(
                                        shape = RoundedCornerShape(FintechRadii.Control),
                                        pressOverlayColor = colors.lightPressOverlay
                                    ) { onActionButtonClick(engine) }
                                    .padding(horizontal = FintechSpacing.Md, vertical = FintechSpacing.Sm)
                            ) {
                                Text(
                                    text = when (engine.offlineStatus) {
                                        OfflinePluginStatus.READY -> "检查离线引擎"
                                        OfflinePluginStatus.RESOURCE_MISSING -> "查看资源提示"
                                        else -> "查看安装提示"
                                    },
                                    color = colors.onBrand,
                                    style = FintechTypography.Caption,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
