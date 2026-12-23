package com.multitts.next.ui

import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateDp
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.multitts.next.R
import com.multitts.next.SystemTtsEntry
import com.multitts.next.service.canShowTtsNotifications
import com.multitts.next.service.isTtsNotificationChannelBlocked
import kotlinx.coroutines.flow.StateFlow
import com.multitts.next.data.MainViewModel
import com.multitts.next.data.StartupStatus
import com.multitts.next.data.MultiTtsUiState
import com.multitts.next.model.OfflinePluginStatus
import com.multitts.next.ui.components.DampedLogsSheet
import com.multitts.next.ui.components.rememberRuntimeLogSaver
import com.multitts.next.ui.components.FluidCardAction
import com.multitts.next.ui.components.FluidCardActions
import com.multitts.next.ui.components.FluidCardDialog
import com.multitts.next.ui.components.FluidCardMessage
import com.multitts.next.ui.components.ImmersiveTuningDetail
import com.multitts.next.ui.components.connectReading
import com.multitts.next.ui.components.openSystemTtsSettings
import com.multitts.next.ui.components.preloadSpeakerAvatars
import com.multitts.next.ui.components.springBounce
import com.multitts.next.ui.screens.EnginesScreen
import com.multitts.next.ui.screens.SettingsScreen
import com.multitts.next.ui.screens.StudioScreen
import com.multitts.next.ui.screens.VoicesScreen
import com.multitts.next.ui.theme.LocalFintechColors
import com.multitts.next.ui.theme.MultiTtsTheme
import com.multitts.next.model.ThemeMode
import com.multitts.next.ui.components.retainCurrentSpeakerAvatars
import com.multitts.next.ui.theme.FintechRadii
import com.multitts.next.ui.theme.FintechSpacing
import com.multitts.next.ui.theme.FintechTypography
import com.multitts.next.ui.theme.FintechMotion
import com.multitts.next.ui.theme.FintechStroke
import com.multitts.next.ui.theme.FintechDimensions
import com.multitts.next.ui.theme.FintechElevation
import kotlinx.coroutines.launch

private val BottomBarIcon = 22.dp
private val BottomBarHeight = 60.dp
private val BottomBarSnackbarOffset = 72.dp
private val BottomBarIndicator = 7.dp
private val BottomBarIndicatorX = 3.dp
private val BottomBarIndicatorY = (-1).dp

enum class RootTab(
    val label: String,
    val icon: ImageVector
) {
    VOICES("声音", Icons.Rounded.GraphicEq),
    STUDIO("工坊", Icons.Rounded.AutoFixHigh),
    ENGINES("引擎", Icons.Rounded.Extension),
    SETTINGS("设置", Icons.Rounded.Settings)
}

private data class TuningRoute(
    val speakerId: String
)


internal enum class DuplicatePackAction(val label: String, val primary: Boolean, val overwrite: Boolean) {
    Coexist("作为新包共存（自动顺延编号）", primary = true, overwrite = false),
    Overwrite("覆盖更新原包", primary = false, overwrite = true)
}

@Composable
internal fun MultiTtsApp(
    ttsEntry: StateFlow<SystemTtsEntry?>,
    onTtsEntryHandled: () -> Unit,
    animateStartup: Boolean,
    startupWindowReleased: Boolean,
    viewModel: MainViewModel = viewModel()
) {
    val state by viewModel.uiState.collectAsState()
    LaunchedEffect(state.packs) {
        retainCurrentSpeakerAvatars(state.speakers.associate { it.packId to it.packRevision })
    }
    val startupVisibility = remember {
        MutableTransitionState(
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && (animateStartup || state.startupStatus.showSplash)
        )
    }
    if (!state.startupStatus.showSplash && startupWindowReleased) startupVisibility.targetState = false
    val startupTransition = rememberTransition(startupVisibility, label = "Startup")
    val contentOffset = startupTransition.animateDp(
        transitionSpec = { FintechMotion.Startup() },
        label = "Startup content offset"
    ) { splashVisible -> if (splashVisible) FintechSpacing.Md else FintechSpacing.None }

    val tuningVisibleState = remember { MutableTransitionState(false) }
    MultiTtsTheme(
        themeMode = if (state.isLoaded) state.themeMode else ThemeMode.SYSTEM,
        forceDarkStatusBars = startupVisibility.currentState || tuningVisibleState.currentState ||
            tuningVisibleState.targetState || !tuningVisibleState.isIdle
    ) {
        Box(Modifier.fillMaxSize().background(LocalFintechColors.current.canvasBg)) {
            MultiTtsContent(
                ttsEntry, onTtsEntryHandled, viewModel, state,
                startupContentOffset = contentOffset,
                revealStartupContent = !startupVisibility.targetState,
                tuningVisibleState = tuningVisibleState
            )
            startupTransition.AnimatedVisibility(
                visible = { it },
                enter = EnterTransition.None,
                exit = fadeOut(FintechMotion.StartupFade())
            ) {
                AndroidView(
                    factory = { context -> View(context).apply { setBackgroundResource(R.drawable.splash_background) } },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }
}

@Composable
private fun MultiTtsContent(
    ttsEntry: StateFlow<SystemTtsEntry?>,
    onTtsEntryHandled: () -> Unit,
    viewModel: MainViewModel,
    state: MultiTtsUiState,
    startupContentOffset: State<Dp>,
    revealStartupContent: Boolean,
    tuningVisibleState: MutableTransitionState<Boolean>
) {
    val engineEditor by viewModel.engineEditors.state.collectAsState()
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val pendingSystemAction by ttsEntry.collectAsState()
    var currentTab by rememberSaveable { mutableStateOf(RootTab.VOICES) }
    fun selectRootTab(tab: RootTab) {
        if (currentTab == RootTab.STUDIO && tab != RootTab.STUDIO) viewModel.roleStudio.leave()
        currentTab = tab
    }
    var voiceSearchOpen by rememberSaveable { mutableStateOf(false) }
    val voiceSearchActive = state.speakers.isNotEmpty() && (voiceSearchOpen || state.searchQuery.isNotEmpty())
    var isDeckCollapsed by rememberSaveable { mutableStateOf(false) }
    var lastVoiceFilterKey by rememberSaveable {
        mutableStateOf("${state.voiceFilter}_${state.selectedPackId}_${state.searchQuery}")
    }
    val voicesListState = rememberLazyListState()
    val studioListState = rememberLazyListState()
    val studioRolesListState = rememberLazyListState()
    val studioPoolsListState = rememberLazyListState()
    val enginesListState = rememberLazyListState()
    val settingsListState = rememberLazyListState()
    var tuningRoute by remember { mutableStateOf<TuningRoute?>(null) }
    var lastTuningRoute by remember { mutableStateOf<TuningRoute?>(null) }
    LaunchedEffect(tuningRoute) {
        if (tuningRoute != null) lastTuningRoute = tuningRoute
    }
    var showLogs by remember { mutableStateOf(false) }
    var showImportFluidCard by remember { mutableStateOf(false) }
    var showClearVoices by remember { mutableStateOf(false) }
    LaunchedEffect(pendingSystemAction, state.isLoaded) {
        val action = pendingSystemAction ?: return@LaunchedEffect
        if (!state.isLoaded) return@LaunchedEffect
        selectRootTab(RootTab.VOICES)
        tuningRoute = null
        showLogs = false
        showClearVoices = false
        showImportFluidCard = action == SystemTtsEntry.INSTALL || state.packs.isEmpty()
        onTtsEntryHandled()
    }
    val startupFailure = state.startupStatus as? StartupStatus.Failed
    if (startupFailure != null) {
        val colors = LocalFintechColors.current
        Box(Modifier.fillMaxSize().background(colors.canvasBg).padding(FintechSpacing.Page), contentAlignment = Alignment.Center) {
            Column(verticalArrangement = Arrangement.spacedBy(FintechSpacing.Md)) {
                Text(startupFailure.message, color = colors.textPrimary)
                FluidCardAction(if (startupFailure.retrying) "正在重试…" else "重试",
                    enabled = !startupFailure.retrying, onClick = viewModel::retryStartup)
            }
        }
        return
    }
    if (!state.isLoaded) return

    LaunchedEffect(state.speakers) {
        if (state.speakers.isNotEmpty()) {
            preloadSpeakerAvatars(context, state.speakers)
        }
    }

    val zipPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importZipUri(uri)
        }
    }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var connectingReading by remember { mutableStateOf(false) }

    fun showMessage(msg: String) {
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(msg)
        }
    }

    val saveRuntimeLogs = rememberRuntimeLogSaver(::showMessage)

    fun canOpenImport(): Boolean {
        val current = viewModel.uiState.value
        if (current.importBusy) showMessage("正在导入语音包，请稍候…")
        return !current.importBusy && current.importConflict == null
    }

    fun openImport() {
        if (canOpenImport()) showImportFluidCard = true
    }

    fun openZipPicker() {
        if (!canOpenImport()) return
        showImportFluidCard = false
        zipPicker.launch(arrayOf("application/zip", "application/x-zip-compressed", "*/*"))
    }

    fun addToReading() {
        if (connectingReading) return
        connectingReading = true
        scope.launch {
            try {
                connectReading(context.applicationContext, ::showMessage, viewModel::startForwardForReading)?.let {
                    showMessage(it.message)
                }
            } finally {
                connectingReading = false
            }
        }
    }

    fun openTtsSettings() {
        openSystemTtsSettings(context, ::showMessage)?.let { showMessage(it.message) }
    }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var notificationsAllowed by remember { mutableStateOf(canShowTtsNotifications(context)) }
    fun notificationUnavailableMessage(): String = if (isTtsNotificationChannelBlocked(context)) {
        "「系统 TTS 朗读」通知已关闭，请在系统通知设置中开启此类别"
    } else {
        "请在系统设置中允许 MultiTTS Next 发送通知"
    }

    DisposableEffect(lifecycle, context, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                notificationsAllowed = canShowTtsNotifications(context)
                if (!notificationsAllowed && viewModel.uiState.value.notifyKeepAlive) {
                    viewModel.setNotifyKeepAlive(false)
                }
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        notificationsAllowed = granted && canShowTtsNotifications(context)
        viewModel.setNotifyKeepAlive(notificationsAllowed)
        if (!notificationsAllowed) showMessage(notificationUnavailableMessage())
    }

    LaunchedEffect(state.toastEvent) {
        state.toastEvent?.let { msg ->
            showMessage(msg)
            viewModel.consumeToast()
        }
    }
    LaunchedEffect(state.importNotice) {
        state.importNotice?.let { msg ->
            showMessage(msg)
            viewModel.consumeImportNotice(msg)
        }
    }

    fun closeVoiceSearch() {
        keyboardController?.hide()
        focusManager.clearFocus()
        voiceSearchOpen = false
        viewModel.updateSearch("")
    }
    LaunchedEffect(state.speakers.isEmpty()) {
        if (state.speakers.isEmpty() && (voiceSearchOpen || state.searchQuery.isNotEmpty())) {
            closeVoiceSearch()
        }
    }

    val overlayOpen = tuningRoute != null || showLogs || showImportFluidCard || showClearVoices ||
        state.importBusy || state.importConflict != null
    val voiceSearchCanHandleBack = currentTab == RootTab.VOICES && voiceSearchActive && !overlayOpen
    BackHandler(enabled = overlayOpen || voiceSearchCanHandleBack || currentTab != RootTab.VOICES) {
        when {
            showImportFluidCard -> showImportFluidCard = false
            showClearVoices -> showClearVoices = false
            showLogs -> showLogs = false
            tuningRoute != null -> tuningRoute = null
            currentTab != RootTab.VOICES -> selectRootTab(RootTab.VOICES)
            else -> closeVoiceSearch()
        }
    }

    val hasMissingPlugin = remember(state.engines) {
        state.engines.any { it.offlineStatus == OfflinePluginStatus.PLUGIN_MISSING }
    }
    val enabledSpeakers = remember(state.speakers, state.engines) { state.enabledSpeakers() }
    val availableSpeakers = remember(state.speakers, state.engines, state.packEngines) { state.availableSpeakers() }
    val filteredSpeakers = remember(
        enabledSpeakers,
        state.pinnedSpeakerIds,
        state.unpinnedTopIds,
        state.searchQuery,
        state.voiceFilter,
        state.selectedPackId
    ) {
        viewModel.filteredSpeakers(state, enabledSpeakers)
    }
    val activeTuningSpeaker = remember(tuningRoute, lastTuningRoute, state.speakers) {
        (tuningRoute ?: lastTuningRoute)?.let { r ->
            state.speakers.firstOrNull { it.id == r.speakerId }
        }
    }
    tuningVisibleState.targetState = tuningRoute != null && activeTuningSpeaker != null

    val colors = LocalFintechColors.current

    Box(modifier = Modifier.fillMaxSize().background(colors.canvasBg)) {
        // 主界面保持常驻不销毁，彻底消除进入详情返回时的短暂白屏与重构卡顿
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = colors.canvasBg,
            bottomBar = {
                IosBottomBar(
                    currentTab = currentTab,
                    hasEngineBadge = hasMissingPlugin,
                    onSelectTab = ::selectRootTab
                )
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .padding(bottom = innerPadding.calculateBottomPadding())
                    .clipToBounds()
                    .graphicsLayer { translationY = startupContentOffset.value.toPx() }
            ) {
                when (currentTab) {
                    RootTab.VOICES -> VoicesScreen(
                        allSpeakers = state.speakers,
                        enabledSpeakers = enabledSpeakers,
                        availableSpeakers = availableSpeakers,
                        packs = state.packs,
                        speakers = filteredSpeakers,
                        narratorSpeakerId = state.narratorSpeakerId,
                        dialogueSpeakerId = state.dialogueSpeakerId,
                        pinnedSpeakerIds = state.pinnedSpeakerIds,
                        synthesizingSpeakerId = state.synthesizingSpeakerId,
                        playingSpeakerId = state.playingSpeakerId,
                        searchQuery = state.searchQuery,
                        searchExpanded = state.speakers.isNotEmpty() && voiceSearchActive,
                        voiceFilter = state.voiceFilter,
                        selectedPackId = state.selectedPackId,
                        dialogueSplitEnabled = state.dialogueSplitEnabled,
                        revealRows = revealStartupContent,
                        listState = voicesListState,
                        lastFilterKey = lastVoiceFilterKey,
                        onFilterKeyObserved = { lastVoiceFilterKey = it },
                        isDeckCollapsed = isDeckCollapsed,
                        onDeckCollapsedChange = { isDeckCollapsed = it },
                        onSearchChanged = viewModel::updateSearch,
                        onOpenSearch = { voiceSearchOpen = true },
                        onCloseSearch = ::closeVoiceSearch,
                        onResetFilters = {
                            closeVoiceSearch()
                            viewModel.resetVoiceFilters()
                        },
                        onOpenEngines = { selectRootTab(RootTab.ENGINES) },
                        onFilterChanged = viewModel::updateVoiceFilter,
                        onPackChipClick = viewModel::selectPackFilter,
                        onSetNarrator = viewModel::setNarrator,
                        onSetDialogue = viewModel::setDialogue,
                        onTogglePinned = viewModel::togglePinned,
                        onTogglePreview = { sp -> viewModel.togglePreview(sp) },
                        onDeleteSpeakers = viewModel::deleteSpeakers,
                        onOpenTuning = { sp ->
                            tuningRoute = TuningRoute(sp.id)
                        },
                        onOpenImport = ::openImport,
                        onClearSelected = { showClearVoices = true },
                        onboardingHidden = state.onboardingHidden,
                        onboardingVoicesAdded = state.settings.onboardingVoicesAdded,
                        onboardingNarratorChosen = state.settings.onboardingNarratorChosen,
                        onboardingReadingOpened = state.settings.onboardingReadingOpened,
                        onUseExistingVoices = viewModel::useExistingOnboardingVoices,
                        onReadingGuideOpened = viewModel::markOnboardingReadingOpened,
                        onAddCloudEngine = {
                            selectRootTab(RootTab.ENGINES)
                            viewModel.engineEditors.openCloudEditor(null)
                        },
                        onDismissOnboarding = { completed ->
                            viewModel.dismissOnboarding()
                            if (!completed) {
                                showMessage("需要帮助时，可在设置 → 帮助与关于 → 接入引导中重新开始。")
                            }
                        },
                        onPickZip = ::openZipPicker,
                        onChooseNarrator = viewModel::chooseNarrator,
                        driverStatus = state::driverStatus,
                        onConnectReading = ::addToReading,
                        onOpenSystemTts = ::openTtsSettings,
                        onShowMessage = ::showMessage
                    )

                    RootTab.STUDIO -> StudioScreen(
                        state = state,
                        viewModel = viewModel,
                        listState = studioListState,
                        rolesListState = studioRolesListState,
                        poolsListState = studioPoolsListState,
                        onShowMessage = ::showMessage
                    )

                    RootTab.ENGINES -> EnginesScreen(
                        cooldowns = viewModel.engineCooldowns.collectAsState().value,
                        onOpenLogs = { showLogs = true },
                        onResetCooldown = viewModel::resetEngineCooldown,
                        engines = state.engines,
                        packEngines = state.packEngines,
                        packs = state.packs,
                        speakers = state.speakers,
                        listState = enginesListState,
                        onToggleEngine = viewModel::toggleEngineEnabled,
                        onUninstallPack = viewModel::uninstallPack,
                        onRenamePack = viewModel::renamePack,
                        editor = engineEditor,
                        onOpenHttpEditor = viewModel.engineEditors::openHttpEditor,
                        onOpenCloudEditor = viewModel.engineEditors::openCloudEditor,
                        onEditEngine = viewModel.engineEditors::editEngine,
                        onDismissEngine = viewModel.engineEditors::dismissEngineEditor,
                        onSaveHttpEngine = viewModel.engineEditors::saveHttpEngine,
                        onTestHttpEngine = viewModel.engineEditors::testHttpEngine,
                        onSaveCloudEngine = viewModel.engineEditors::saveCloudEngine,
                        onTestCloudEngine = viewModel.engineEditors::testCloudEngine,
                        onDiscoverCloudVoices = viewModel.engineEditors::discoverCloudVoices,
                        onReorderPacks = viewModel::reorderPacks,
                        onOpenImport = ::openImport,
                        onShowMessage = ::showMessage
                    )

                    RootTab.SETTINGS -> SettingsScreen(
                        forwardRunning = state.forwardRunning,
                        forwardStarting = state.forwardStarting,
                        forwardCount = state.forwardCount,
                        dialogueSplitEnabled = state.dialogueSplitEnabled,
                        keepUnpinnedOnTop = state.keepUnpinnedOnTop,
                        wakeLockEnabled = state.wakeLockEnabled,
                        localConfigPriority = state.localConfigPriority,
                        notifyKeepAlive = state.notifyKeepAlive && notificationsAllowed,
                        maxSentenceLength = state.maxSentenceLength,
                        silenceTrimEnabled = state.silenceTrimEnabled,
                        themeMode = state.themeMode,
                        logsCount = state.logs.size,
                        listState = settingsListState,
                        onToggleForward = viewModel::toggleForwardService,
                        onToggleDialogueSplit = viewModel::toggleDialogueSplit,
                        onToggleKeepUnpinnedOnTop = viewModel::toggleKeepUnpinnedOnTop,
                        onMaxSentenceLengthChanged = viewModel::updateMaxSentenceLength,
                        onToggleSilenceTrim = viewModel::toggleSilenceTrim,
                        onToggleWakeLock = viewModel::toggleWakeLock,
                        onToggleLocalConfigPriority = viewModel::toggleLocalConfigPriority,
                        onToggleNotifyKeepAlive = {
                            notificationsAllowed = canShowTtsNotifications(context)
                            if (state.notifyKeepAlive && notificationsAllowed) {
                                viewModel.setNotifyKeepAlive(false)
                            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                                PackageManager.PERMISSION_GRANTED
                            ) {
                                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else if (notificationsAllowed) {
                                viewModel.setNotifyKeepAlive(true)
                            } else {
                                viewModel.setNotifyKeepAlive(false)
                                showMessage(notificationUnavailableMessage())
                            }
                        },
                        onThemeModeChanged = viewModel::setThemeMode,
                        onOpenLogs = { showLogs = true },
                        onConnectReading = ::addToReading,
                        onOpenSystemTts = ::openTtsSettings,
                        onOpenSetupGuide = {
                            viewModel.restartOnboarding()
                            isDeckCollapsed = false
                            selectRootTab(RootTab.VOICES)
                        },
                        onShowMessage = ::showMessage
                    )
                }
            }
        }

        // 声线调音台详情浮层（常驻组合树以支持进场途中按返回平滑逆转退场动画）
        AnimatedVisibility(
            visibleState = tuningVisibleState,
            enter = fadeIn(FintechMotion.FadeIn()) + slideInVertically(
                initialOffsetY = { it / 10 },
                animationSpec = FintechMotion.Smooth()
            ),
            exit = fadeOut(FintechMotion.FadeIn()) + slideOutVertically(
                targetOffsetY = { it / 10 },
                animationSpec = FintechMotion.FadeIn()
            )
        ) {
            activeTuningSpeaker?.let { sp ->
                val isNarr = sp.id == state.narratorSpeakerId
                val isDlg = sp.id == state.dialogueSpeakerId
                ImmersiveTuningDetail(
                    speaker = sp,
                    driverStatus = state.driverStatus(sp),
                    isNarrator = isNarr,
                    isDialogue = isDlg,
                    dialogueSplitEnabled = state.dialogueSplitEnabled,
                    isSynthesizing = sp.id == state.synthesizingSpeakerId,
                    isPlaying = sp.id == state.playingSpeakerId,
                    onBack = { tuningRoute = null },
                    onTuningChanged = { speed, pitch, volume ->
                        viewModel.updateSpeakerTuning(sp.id, speed, pitch, volume)
                    },
                    onStyleChanged = { option, value -> viewModel.updateSpeakerStyle(sp.id, option, value) },
                    onSetNarrator = { viewModel.setNarrator(sp) },
                    onSetDialogue = { viewModel.setDialogue(sp) },
                    onTogglePreview = { tuned, txt ->
                        viewModel.togglePreview(tuned, txt)
                    }
                )
            }
        }

        FluidCardDialog(
            value = Unit.takeIf { showClearVoices },
            title = "清空当前声线？",
            icon = Icons.Rounded.Clear,
            onDismiss = { showClearVoices = false }
        ) {
            FluidCardMessage(if (state.dialogueSplitEnabled) "将取消当前选中的旁白与对话声线。" else "将取消当前选中的主声线。")
            FluidCardActions("确认清空", onCancel = { showClearVoices = false }) {
                showClearVoices = false
                viewModel.clearSelectedVoices()
            }
        }

        FluidCardDialog(
            value = Unit.takeIf { showImportFluidCard },
            title = "导入语音包",
            icon = Icons.Rounded.FileUpload,
            onDismiss = { showImportFluidCard = false }
        ) {
            FluidCardMessage("支持导入原版 MultiTTS 的 ZIP 语音包。导入后可在声音页选择声线。")
            FluidCardAction("选择 .zip 文件", onClick = ::openZipPicker)
        }

        DampedLogsSheet(
            visible = showLogs,
            logs = state.logs,
            onSave = saveRuntimeLogs,
            onShowMessage = ::showMessage,
            onClear = viewModel::clearLogs,
            onDismiss = { showLogs = false }
        )

        if (state.importBusy) {
            val shape = RoundedCornerShape(FintechRadii.Row)
            Row(
                modifier = Modifier.align(Alignment.Center)
                    .shadow(FintechElevation.RaisedCard, shape)
                    .background(colors.surfaceWhite, shape)
                    .padding(horizontal = FintechSpacing.Page, vertical = FintechSpacing.Lg),
                horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Md),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(Modifier.size(FintechDimensions.Icon), strokeWidth = FintechStroke.Strong)
                Text("正在导入…", color = colors.textPrimary)
            }
        }

        FluidCardDialog(
            value = state.importConflict,
            title = "发现重复语音包",
            icon = Icons.Rounded.FileUpload,
            onDismiss = { state.importConflict?.let { viewModel.resolveImport(it.id, null) } }
        ) { conflict ->
            FluidCardMessage("「${conflict.incomingName}」与已安装的「${conflict.original.name}」同名或声线重合。")
            FluidCardMessage("覆盖更新会保留已有声线的调音、旁白与对话绑定、置顶状态与顺序，" +
                "以及包内匹配规则的开关和分组。包内规则正文及其他包内容将按新包更新。")
            for (action in DuplicatePackAction.entries) {
                FluidCardAction(action.label, primary = action.primary) {
                    viewModel.resolveImport(conflict.id, action.overwrite)
                }
            }
        }

        // 全局最顶层提醒条：确保调音详情页、弹窗打开时也能在页面内直接看到提醒，不再被压在底层
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = if (tuningRoute != null) FintechSpacing.Lg else BottomBarSnackbarOffset)
        ) { data ->
            Snackbar(
                shape = RoundedCornerShape(FintechRadii.Row),
                containerColor = colors.snackbarSurface,
                contentColor = colors.snackbarContent,
                modifier = Modifier.padding(horizontal = FintechSpacing.Lg)
            ) {
                Text(data.visuals.message, style = FintechTypography.Body, fontWeight = FontWeight.Medium)
            }
        }
    }
}

@Composable
private fun IosBottomBar(
    currentTab: RootTab,
    hasEngineBadge: Boolean,
    onSelectTab: (RootTab) -> Unit
) {
    val colors = LocalFintechColors.current
    Surface(
        color = colors.surfaceWhite.copy(alpha = 0.96f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column {
            HorizontalDivider(thickness = FintechStroke.Hairline, color = colors.hairline)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .height(BottomBarHeight)
                    .selectableGroup()
                    .padding(horizontal = FintechSpacing.Sm),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RootTab.entries.forEach { tab ->
                    val selected = currentTab == tab
                    val activeColor = colors.brandAccent
                    val tint = if (selected) activeColor else colors.textTertiary

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(FintechRadii.Row))
                            .semantics {
                                this.selected = selected
                                if (tab == RootTab.ENGINES && hasEngineBadge) stateDescription = "有引擎缺少插件"
                            }
                            .springBounce(
                                shape = RoundedCornerShape(FintechRadii.Row),
                                role = Role.Tab
                            ) { onSelectTab(tab) }
                            .padding(vertical = FintechSpacing.Xs),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Box {
                            Icon(
                                imageVector = tab.icon,
                                contentDescription = null,
                                tint = tint,
                                modifier = Modifier.size(BottomBarIcon)
                            )
                            if (tab == RootTab.ENGINES && hasEngineBadge) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .offset(x = BottomBarIndicatorX, y = BottomBarIndicatorY)
                                        .size(BottomBarIndicator)
                                        .clip(CircleShape)
                                        .background(colors.accentRed)
                                )
                            }
                        }
                        Spacer(Modifier.height(FintechSpacing.Xs))
                        Text(
                            text = tab.label,
                            style = FintechTypography.Micro,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = tint
                        )
                    }
                }
            }
        }
    }
}
