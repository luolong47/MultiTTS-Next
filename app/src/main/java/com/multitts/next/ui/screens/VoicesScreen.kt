package com.multitts.next.ui.screens

import androidx.compose.foundation.BorderStroke

import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import java.util.Locale
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Deselect
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreInterceptKeyBeforeSoftKeyboard
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.Dp
import com.multitts.next.data.VoiceFilter
import com.multitts.next.model.Speaker
import com.multitts.next.model.VoicePack
import com.multitts.next.ui.components.CircleIconButton
import com.multitts.next.ui.components.FintechCheckbox
import com.multitts.next.ui.components.FintechScrollList
import com.multitts.next.ui.components.FluidCardActions
import com.multitts.next.ui.components.FluidCardDialog
import com.multitts.next.ui.components.FluidCardMessage
import com.multitts.next.ui.components.FintechTopBar
import com.multitts.next.ui.components.FintechTopBarTitle
import com.multitts.next.ui.components.SearchField
import com.multitts.next.ui.components.DragHandle
import com.multitts.next.ui.components.FintechButton
import com.multitts.next.ui.components.FintechButtonStyle
import com.multitts.next.ui.theme.ControlSize
import com.multitts.next.ui.components.VoiceOnboarding
import com.multitts.next.ui.components.VoiceSourceFilters
import com.multitts.next.ui.components.QuickFilterPill
import com.multitts.next.engine.TtsRuntimeHub
import com.multitts.next.ui.components.springBounce
import com.multitts.next.ui.components.staggeredCascade
import com.multitts.next.ui.theme.LocalFintechColors
import com.multitts.next.ui.theme.FintechRadii
import com.multitts.next.ui.theme.FintechSpacing
import com.multitts.next.ui.theme.FintechTypography
import com.multitts.next.ui.theme.FintechMotion
import com.multitts.next.ui.theme.FintechStroke
import com.multitts.next.ui.theme.FintechDimensions
import com.multitts.next.ui.theme.FintechElevation
import kotlinx.coroutines.launch

private val FilterTightTopPadding = 6.dp
private val FilterRowPadding = 10.dp
private val DrawerHeaderVerticalPadding = 10.dp
private val VoiceDeckHeight = 114.dp
private val VoiceDeckVerticalPadding = 4.dp
private val VoiceDeckDot = 7.dp
private val VoiceDeckCardHorizontalPadding = 14.dp
private val VoiceDeckTitleSize = 19.sp
private val VoiceDeckTitle = FintechTypography.DialogTitle.copy(
    fontSize = VoiceDeckTitleSize,
    fontWeight = FontWeight.Bold
)

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun VoicesScreen(
    allSpeakers: List<Speaker>,
    enabledSpeakers: List<Speaker>,
    availableSpeakers: List<Speaker>,
    packs: List<VoicePack>,
    speakers: List<Speaker>,
    narratorSpeakerId: String,
    dialogueSpeakerId: String,
    pinnedSpeakerIds: List<String>,
    synthesizingSpeakerId: String?,
    playingSpeakerId: String?,
    searchQuery: String,
    searchExpanded: Boolean,
    voiceFilter: VoiceFilter,
    selectedPackId: String?,
    dialogueSplitEnabled: Boolean,
    revealRows: Boolean,
    listState: LazyListState,
    lastFilterKey: String,
    onFilterKeyObserved: (String) -> Unit,
    isDeckCollapsed: Boolean,
    onDeckCollapsedChange: (Boolean) -> Unit,
    onSearchChanged: (String) -> Unit,
    onOpenSearch: () -> Unit,
    onCloseSearch: () -> Unit,
    onResetFilters: () -> Unit,
    onOpenEngines: () -> Unit,
    onFilterChanged: (VoiceFilter) -> Unit,
    onPackChipClick: (String?) -> Unit,
    onSetNarrator: (Speaker) -> Unit,
    onSetDialogue: (Speaker) -> Unit,
    onTogglePinned: (Speaker) -> Unit,
    onTogglePreview: (Speaker) -> Unit,
    onDeleteSpeakers: (List<String>) -> Unit,
    onOpenTuning: (speaker: Speaker) -> Unit,
    onOpenImport: () -> Unit,
    onClearSelected: () -> Unit,
    onboardingHidden: Boolean,
    onboardingVoicesAdded: Boolean,
    onboardingNarratorChosen: Boolean,
    onboardingReadingOpened: Boolean,
    onUseExistingVoices: () -> Unit,
    onReadingGuideOpened: () -> Unit,
    onAddCloudEngine: () -> Unit,
    onDismissOnboarding: (Boolean) -> Unit,
    onPickZip: () -> Unit,
    onChooseNarrator: (Speaker) -> Unit,
    driverStatus: (Speaker) -> TtsRuntimeHub.DriverStatus,
    onConnectReading: () -> Unit,
    onOpenSystemTts: () -> Unit,
    onShowMessage: (String) -> Unit
) {
    val colors = LocalFintechColors.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val narrator = remember(allSpeakers, narratorSpeakerId) {
        allSpeakers.firstOrNull { it.id == narratorSpeakerId }
    }
    val dialogue = remember(allSpeakers, dialogueSpeakerId) {
        allSpeakers.firstOrNull { it.id == dialogueSpeakerId }
    }
    val narratorUnavailable = narrator?.let { driverStatus(it).unavailableReason != null } == true
    val dialogueUnavailable = dialogue?.let { driverStatus(it).unavailableReason != null } == true
    fun voiceSubtitle(speaker: Speaker, unavailable: Boolean): String {
        if (unavailable) return "不可用 · ${speaker.groupName}"
        val status = if (speaker.isOnline) "在线" else "离线"
        return "${speaker.groupName} · ${String.format(Locale.ROOT, "%.2f", speaker.speed)}x · $status"
    }
    val narratorSubtitle = narrator?.let { voiceSubtitle(it, narratorUnavailable) }
    val dialogueSubtitle = dialogue?.let { voiceSubtitle(it, dialogueUnavailable) }
    val pinnedSet = remember(pinnedSpeakerIds) { pinnedSpeakerIds.toHashSet() }

    var selectionMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf(emptySet<String>()) }
    var pendingDelete by remember { mutableStateOf<List<Speaker>?>(null) }
    var pendingDeleteTitle by remember { mutableStateOf("删除声线？") }
    fun exitSelection() {
        selectionMode = false
        selectedIds = emptySet()
    }
    LaunchedEffect(allSpeakers) {
        if (selectedIds.isNotEmpty()) {
            val alive = allSpeakers.mapTo(hashSetOf()) { it.id }
            val kept = selectedIds.filterTo(linkedSetOf()) { it in alive }
            if (kept != selectedIds) selectedIds = kept
        }
        if (allSpeakers.isEmpty() && selectionMode) exitSelection()
    }
    BackHandler(enabled = selectionMode) { exitSelection() }

    // 仅折叠声线卡区域，下方的分类胶囊条保留吸顶。
    val maxDeckHeightDp = VoiceDeckHeight
    val maxDeckPx = with(density) { maxDeckHeightDp.toPx() }
    val deck = remember { DeckCollapseState(isDeckCollapsed, scope) }
    val overscrollPx = remember { Animatable(0f) }
    val latestOnDeckCollapsedChange by rememberUpdatedState(onDeckCollapsedChange)
    val latestMaxDeckPx by rememberUpdatedState(maxDeckPx)
    val latestVelocityThreshold by rememberUpdatedState(with(density) { 400.dp.toPx() })

    LaunchedEffect(isDeckCollapsed) {
        if (deck.collapsed != isDeckCollapsed) deck.settle(isDeckCollapsed)
    }

    val cascadeKey = "${voiceFilter}_${selectedPackId}_${searchQuery}"
    LaunchedEffect(cascadeKey) {
        if (cascadeKey != lastFilterKey) {
            onFilterKeyObserved(cascadeKey)
            listState.scrollToItem(0)
        }
    }

    var prevPinnedCount by remember { mutableStateOf(pinnedSpeakerIds.size) }
    LaunchedEffect(pinnedSpeakerIds) {
        val curCount = pinnedSpeakerIds.size
        if (curCount > prevPinnedCount && listState.firstVisibleItemIndex <= curCount + 1) {
            listState.animateScrollToItem(0)
        }
        prevPinnedCount = curCount
    }

    val nestedScrollConnection = remember(listState, deck) {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput || listState.canScrollBackward) return Offset.Zero
                return Offset(0f, deck.dragAtListEdge(available.y, latestMaxDeckPx))
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                deck.finish(available.y, latestVelocityThreshold, latestOnDeckCollapsedChange)
                return Velocity.Zero
            }
        }
    }

    val clampedP = deck.progress.coerceIn(0f, 1f)
    val isExpanded = clampedP > 0.55f
    val deckHeight = maxDeckHeightDp * (1f - clampedP)
    val rubberOffsetDp = FintechDimensions.TouchTarget * (-deck.progress).coerceAtLeast(0f)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.canvasBg)
    ) {
        // 搜索展开时让出标题槽，右侧按钮保留标准尺寸。
        if (selectionMode) {
            FintechTopBar {
                FintechTopBarTitle(
                    AnnotatedString(if (selectedIds.isEmpty()) "选择声线" else "已选 ${selectedIds.size} 项"),
                    Modifier.weight(1f)
                )
                val visibleIds = speakers.mapTo(linkedSetOf()) { it.id }
                val allVisibleSelected = visibleIds.isNotEmpty() && visibleIds.all { it in selectedIds }
                CircleIconButton(
                    icon = if (allVisibleSelected) Icons.Rounded.Deselect else Icons.Rounded.SelectAll,
                    contentDescription = if (allVisibleSelected) "取消全选当前列表" else "全选当前列表",
                    tint = if (visibleIds.isEmpty()) colors.textTertiary else colors.textPrimary
                ) {
                    selectedIds = if (allVisibleSelected) selectedIds - visibleIds else selectedIds + visibleIds
                }
                CircleIconButton(
                    icon = Icons.Rounded.DeleteOutline,
                    contentDescription = "删除所选声线",
                    tint = if (selectedIds.isEmpty()) colors.textTertiary else colors.warnFg
                ) {
                    if (selectedIds.isEmpty()) {
                        onShowMessage("请先勾选要删除的声线")
                    } else {
                        pendingDeleteTitle = "批量删除声线？"
                        pendingDelete = allSpeakers.filter { it.id in selectedIds }
                    }
                }
                CircleIconButton(Icons.Rounded.Close, "退出批量管理") { exitSelection() }
            }
        } else {
            FintechTopBar {
                AnimatedVisibility(
                    visible = !searchExpanded,
                    enter = expandHorizontally(FintechMotion.Smooth()) + fadeIn(FintechMotion.FadeOut()),
                    exit = shrinkHorizontally(FintechMotion.Smooth()) + fadeOut(FintechMotion.QuickFade())
                ) {
                    if (isExpanded) {
                        FintechTopBarTitle(AnnotatedString("全部声线"))
                    } else {
                        FintechTopBarTitle(
                            buildAnnotatedString {
                                append("MultiTTS ")
                                withStyle(
                                    SpanStyle(
                                        color = colors.brandAccent,
                                        fontWeight = FontWeight.ExtraBold
                                    )
                                ) {
                                    append("Next")
                                }
                            }
                        )
                    }
                }

                if (!searchExpanded) {
                    Spacer(Modifier.weight(1f))
                }

                // 流体变形搜索胶囊
                if (allSpeakers.isNotEmpty()) {
                    SearchField(
                        value = searchQuery,
                        onValueChange = onSearchChanged,
                        placeholder = "搜索发音人、描述或风格…",
                        size = ControlSize.Compact,
                        modifier = if (searchExpanded) Modifier.weight(1f) else Modifier.requiredSize(ControlSize.Standard.iconButton),
                        textFieldModifier = Modifier.onPreInterceptKeyBeforeSoftKeyboard { event ->
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU || event.key != Key.Back) {
                                return@onPreInterceptKeyBeforeSoftKeyboard false
                            }
                            if (event.type == KeyEventType.KeyUp) onCloseSearch()
                            true
                        },
                        onExpand = onOpenSearch.takeUnless { searchExpanded },
                        clearDescription = "关闭搜索",
                        onClear = onCloseSearch
                    )
                }

                CircleIconButton(Icons.Rounded.Add, "导入", onClick = onOpenImport)
                if (narrator != null || (dialogueSplitEnabled && dialogue != null)) {
                    CircleIconButton(Icons.Rounded.Close, "清空当前选中的声线", colors.warnFg, onClick = onClearSelected)
                }
            }
        }

        if (allSpeakers.isNotEmpty() && deckHeight > FintechSpacing.None) {
            val cardShape = RoundedCornerShape(FintechRadii.Card)
            val whiteCardBorder = colors.floatingBorder?.let {
                Modifier.border(FintechStroke.Hairline, it, cardShape)
            } ?: Modifier
            val narratorAssignmentHint = if (dialogueSplitEnabled) "从下方菜单设为旁白" else "从下方菜单设为主声线"
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(deckHeight)
                    .alpha((1f - clampedP * 1.25f).coerceIn(0f, 1f))
                    .padding(horizontal = FintechSpacing.Page, vertical = VoiceDeckVerticalPadding),
                horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Md)
            ) {
                val leftDot = when {
                    narrator == null -> colors.textTertiary.copy(alpha = 0.4f)
                    narratorUnavailable -> colors.textTertiary
                    narrator.isOnline -> colors.onlineDot
                    else -> colors.offlineDot
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .shadow(FintechElevation.Card, cardShape, ambientColor = colors.shadowAmbient, spotColor = colors.shadowSpot)
                        .clip(cardShape)
                        .background(colors.surfaceWhite)
                        .then(whiteCardBorder)
                        .springBounce(shape = cardShape) {
                            if (narrator != null) onOpenTuning(narrator)
                            else onShowMessage(narratorAssignmentHint)
                        }
                        .padding(horizontal = VoiceDeckCardHorizontalPadding, vertical = FintechSpacing.Md)
                ) {
                    Column(Modifier.fillMaxSize()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("旁白声线", style = FintechTypography.LabelSemiBold, color = colors.textSecondary)
                            Box(modifier = Modifier.size(VoiceDeckDot).clip(CircleShape).background(leftDot))
                        }
                        Spacer(Modifier.weight(2f))
                        Text(
                            text = narrator?.name ?: "未选择旁白",
                            style = VoiceDeckTitle,
                            color = if (narrator != null) colors.textPrimary else colors.textTertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.weight(1f))
                        Text(
                            text = narratorSubtitle ?: narratorAssignmentHint,
                            style = FintechTypography.Label,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                val rightDot = when {
                    !dialogueSplitEnabled -> colors.onBrand.copy(alpha = 0.35f)
                    dialogue == null -> colors.onBrand.copy(alpha = 0.35f)
                    dialogueUnavailable -> colors.textTertiary
                    dialogue.isOnline -> colors.onlineDot
                    else -> colors.offlineDot
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .shadow(FintechElevation.RaisedCard, cardShape, ambientColor = colors.shadowAmbient, spotColor = colors.shadowSpot)
                        .clip(cardShape)
                        .background(Brush.linearGradient(listOf(colors.dialogueGradientStart, colors.dialogueGradientEnd)))
                        .border(FintechStroke.Hairline, colors.cardBorder, cardShape)
                        .springBounce(
                            enabled = dialogueSplitEnabled,
                            shape = cardShape,
                            pressOverlayColor = colors.lightPressOverlay
                        ) {
                            if (dialogue != null) onOpenTuning(dialogue)
                            else onShowMessage("请在下方声线列表右侧 ⋮ 设为对话")
                        }
                        .padding(horizontal = VoiceDeckCardHorizontalPadding, vertical = FintechSpacing.Md)
                ) {
                    Column(Modifier.fillMaxSize()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("对话声线", style = FintechTypography.LabelSemiBold, color = colors.onBrand.copy(alpha = 0.72f))
                            Box(modifier = Modifier.size(VoiceDeckDot).clip(CircleShape).background(rightDot))
                        }
                        Spacer(Modifier.weight(2f))
                        Text(
                            text = when {
                                !dialogueSplitEnabled -> "分轨已关闭"
                                dialogue == null -> "跟随旁白"
                                else -> dialogue.name
                            },
                            style = VoiceDeckTitle,
                            color = if (dialogueSplitEnabled && dialogue != null) colors.onBrand
                                else colors.onBrand.copy(alpha = 0.72f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.weight(1f))
                        Text(
                            text = if (dialogueSplitEnabled) dialogueSubtitle ?: "未单独设置" else "可在设置中开启",
                            style = FintechTypography.Label,
                            color = colors.onBrand.copy(alpha = 0.68f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        val showPackFilters = packs.size > 1 && allSpeakers.isNotEmpty()
        if (showPackFilters) {
            VoiceSourceFilters(packs, selectedPackId, FintechSpacing.Page, onSelect = onPackChipClick)
        }

        // 常驻吸顶分类胶囊栏（即使列表上滑到全屏，也永远可见并可随时切换！）
        if (allSpeakers.isNotEmpty()) Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(
                    start = FintechSpacing.Page,
                    end = FintechSpacing.Page,
                    top = if (showPackFilters) FilterTightTopPadding else FilterRowPadding,
                    bottom = FilterRowPadding
                ),
            horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)
        ) {
            val quickPills = listOf(
                VoiceFilter.ALL to "全部",
                VoiceFilter.FEMALE to "女声",
                VoiceFilter.MALE to "男声",
                VoiceFilter.MULTI_STYLE to "多风格"
            )
            quickPills.forEach { (filter, label) ->
                val selected = voiceFilter == filter
                QuickFilterPill(
                    label = label,
                    selected = selected,
                    onClick = { onFilterChanged(filter) }
                )
            }
        }

        if (!onboardingHidden) {
            VoiceOnboarding(
                hasVoices = allSpeakers.isNotEmpty(),
                packs = packs,
                voicesAdded = onboardingVoicesAdded,
                narratorChosen = onboardingNarratorChosen,
                readingOpened = onboardingReadingOpened,
                onUseExistingVoices = onUseExistingVoices,
                onReadingGuideOpened = onReadingGuideOpened,
                onAddCloudEngine = onAddCloudEngine,
                onTogglePreview = onTogglePreview,
                synthesizingSpeakerId = synthesizingSpeakerId,
                playingSpeakerId = playingSpeakerId,
                eligibleSpeakers = availableSpeakers,
                narrator = narrator,
                dialogueSplitEnabled = dialogueSplitEnabled,
                onPickZip = onPickZip,
                onSetNarrator = onChooseNarrator,
                onConnectReading = onConnectReading,
                onOpenSystemTts = onOpenSystemTts,
                onDismiss = onDismissOnboarding,
                modifier = if (allSpeakers.isEmpty()) Modifier.weight(1f) else Modifier
            )
        }

        if (allSpeakers.isEmpty() && onboardingHidden) {
            FintechButton("导入语音包", Modifier.padding(horizontal = FintechSpacing.Page), onClick = onPickZip)
        }
        if (allSpeakers.isEmpty()) return@Column

        // 纯白大圆角声音列表抽屉
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .offset { IntOffset(0, rubberOffsetDp.roundToPx()) }
                .shadow(FintechElevation.Sheet, RoundedCornerShape(topStart = FintechRadii.Sheet, topEnd = FintechRadii.Sheet), ambientColor = colors.shadowAmbient)
                .nestedScroll(nestedScrollConnection),
            color = colors.surfaceWhite,
            shape = RoundedCornerShape(topStart = FintechRadii.Sheet, topEnd = FintechRadii.Sheet),
            border = BorderStroke(FintechStroke.Hairline, colors.cardBorder)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                val velocityTracker = remember { VelocityTracker() }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .pointerInput(maxDeckPx) {
                            detectVerticalDragGestures(
                                onDragStart = { velocityTracker.resetTracking() },
                                onDragEnd = {
                                    deck.finish(velocityTracker.calculateVelocity().y, latestVelocityThreshold, latestOnDeckCollapsedChange)
                                },
                                onDragCancel = deck::cancel,
                                onVerticalDrag = { change, dragAmount ->
                                    velocityTracker.addPosition(change.uptimeMillis, change.position)
                                    deck.dragHandle(dragAmount, maxDeckPx)
                                }
                            )
                        }
                        .springBounce(
                            pressedScale = FintechMotion.PanelPressScale,
                            shape = RoundedCornerShape(topStart = FintechRadii.Sheet, topEnd = FintechRadii.Sheet)
                        ) {
                            deck.settle(!deck.collapsed, latestOnDeckCollapsedChange)
                        }
                        .padding(horizontal = FintechSpacing.Page, vertical = DrawerHeaderVerticalPadding),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    DragHandle()
                    Spacer(Modifier.height(FintechSpacing.Sm))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "全部声线 · ${speakers.size}",
                            style = FintechTypography.SubheadSemiBold,
                            color = colors.textSecondary
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)
                        ) {
                            if (!selectionMode) {
                                Text(
                                    text = "批量管理",
                                    style = FintechTypography.Caption,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.brandAccent,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(FintechRadii.Pill))
                                        .background(colors.surfaceSubtle, RoundedCornerShape(FintechRadii.Pill))
                                        .springBounce(shape = RoundedCornerShape(FintechRadii.Pill)) {
                                            selectionMode = true
                                            selectedIds = emptySet()
                                        }
                                        .padding(horizontal = FintechSpacing.Sm, vertical = FintechSpacing.Xs)
                                )
                            }
                            Text(
                                text = if (isExpanded) "展开声线卡 ↓" else "上滑全屏 ↑",
                                style = FintechTypography.Caption,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.brandAccent
                            )
                        }
                    }
                }

                // 列表快速滑动零延迟，只在切换条件初期 420ms 内触发优雅交错动画；顶部/底部均支持统一平滑拉伸回弹
                val cascadeEpochMs = remember(cascadeKey, revealRows) { System.currentTimeMillis() }
                FintechScrollList(
                    listState = listState,
                    modifier = Modifier.weight(1f),
                    showScrollbar = speakers.isNotEmpty(),
                    contentPadding = PaddingValues(
                        start = FintechSpacing.Md,
                        end = FintechSpacing.Md,
                        bottom = FintechSpacing.Lg
                    ),
                    overscrollPx = overscrollPx,
                    allowTopOverscroll = { deck.progress <= 0.01f },
                    onShortListPreDrag = { dy -> deck.dragAtListEdge(dy, latestMaxDeckPx) },
                    onShortListDragEnd = { velocity ->
                        deck.finish(velocity, latestVelocityThreshold, latestOnDeckCollapsedChange)
                    }
                ) {
                    if (speakers.isEmpty()) {
                        item {
                            val noEnabledEngine = enabledSpeakers.isEmpty()
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(vertical = FintechSpacing.Page),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)
                            ) {
                                Text(
                                    if (noEnabledEngine) "当前没有已启用的引擎，请前往引擎页开启" else "没有符合条件的声线",
                                    color = colors.textSecondary
                                )
                                if (noEnabledEngine) {
                                    FintechButton("前往引擎页", style = FintechButtonStyle.Text, onClick = onOpenEngines)
                                } else {
                                    FintechButton("重置筛选", style = FintechButtonStyle.Text, onClick = onResetFilters)
                                }
                            }
                        }
                    }
                    itemsIndexed(speakers, key = { _, it -> it.id }) { index, speaker ->
                        val isNarr = speaker.id == narratorSpeakerId
                        val isDlg = speaker.id == dialogueSpeakerId
                        val isPinned = speaker.id in pinnedSet
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .animateItem(
                                    fadeInSpec = FintechMotion.FadeIn(),
                                    fadeOutSpec = FintechMotion.FadeOut(),
                                    placementSpec = FintechMotion.Smooth()
                                )
                        ) {
                            VoiceListRow(
                                driverStatus = driverStatus(speaker),
                                speaker = speaker,
                                isNarrator = isNarr,
                                isDialogue = isDlg,
                                dialogueSplitEnabled = dialogueSplitEnabled,
                                isPinned = isPinned,
                                isSynthesizing = speaker.id == synthesizingSpeakerId,
                                isPlaying = speaker.id == playingSpeakerId,
                                selectionMode = selectionMode,
                                selected = speaker.id in selectedIds,
                                modifier = Modifier.staggeredCascade(index, cascadeKey, cascadeEpochMs, revealRows),
                                onOpenTuning = { onOpenTuning(speaker) },
                                onSetNarrator = { onSetNarrator(speaker) },
                                onSetDialogue = { onSetDialogue(speaker) },
                                onTogglePinned = { onTogglePinned(speaker) },
                                onTogglePreview = { onTogglePreview(speaker) },
                                onToggleSelected = {
                                    selectedIds = if (speaker.id in selectedIds) {
                                        selectedIds - speaker.id
                                    } else {
                                        selectedIds + speaker.id
                                    }
                                },
                                onDelete = {
                                    pendingDeleteTitle = "删除声线？"
                                    pendingDelete = listOf(speaker)
                                }
                            )
                            if (index < speakers.lastIndex) {
                                HorizontalDivider(
                                    thickness = FintechStroke.Hairline,
                                    color = colors.hairline,
                                    modifier = Modifier.padding(horizontal = FintechSpacing.Sm)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    FluidCardDialog(
        value = pendingDelete,
        title = pendingDeleteTitle,
        icon = Icons.Rounded.DeleteOutline,
        onDismiss = { pendingDelete = null }
    ) { targets ->
        val names = targets.take(3).joinToString("、") { it.name } +
            if (targets.size > 3) " 等 ${targets.size} 个声线" else ""
        FluidCardMessage(
            if (targets.size == 1) {
                "将删除声线「${targets.first().name}」。语音包文件会保留，之后仍可重新导入；若该声线正被设为旁白或对话，将自动清空。"
            } else {
                "将删除 $names。语音包文件会保留；若旁白或对话在这些声线中，将自动清空。"
            }
        )
        FluidCardActions(
            confirmLabel = if (targets.size == 1) "删除声线" else "删除 ${targets.size} 个",
            onCancel = { pendingDelete = null }
        ) {
            val ids = targets.map { it.id }
            pendingDelete = null
            exitSelection()
            onDeleteSpeakers(ids)
        }
    }
}
