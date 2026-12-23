package com.multitts.next.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PersonSearch
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.multitts.next.data.MainViewModel
import com.multitts.next.data.MultiTtsUiState
import com.multitts.next.data.RoleStudioDialog
import com.multitts.next.data.StudioTab
import com.multitts.next.model.RoleProfile
import com.multitts.next.model.VoicePoolGroup
import com.multitts.next.ui.components.ActionMenu
import com.multitts.next.ui.components.CircleIconButton
import com.multitts.next.ui.components.FintechTopBar
import com.multitts.next.ui.components.IosSegmentedControl
import com.multitts.next.ui.theme.FintechDimensions
import com.multitts.next.ui.theme.FintechSpacing
import com.multitts.next.ui.theme.LocalFintechColors

@Composable
fun StudioScreen(
    state: MultiTtsUiState,
    viewModel: MainViewModel,
    listState: LazyListState,
    rolesListState: LazyListState,
    poolsListState: LazyListState,
    onShowMessage: (String) -> Unit
) {
    var showRoleSettings by rememberSaveable { mutableStateOf(false) }
    val tab = state.studioTab
    val studio = viewModel.roleStudio
    val form by studio.state.collectAsState()
    val profile = state.roleProfiles.firstOrNull { it.id == state.currentRoleProfileId } ?: RoleProfile.GLOBAL
    var replaceDialog by rememberSaveable(tab, stateSaver = ReplaceDialogSaver) {
        mutableStateOf<ReplaceDialog?>(null)
    }
    val importRoles = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), studio::importRoles)
    val exportRoles = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip"), studio::exportRoles)
    val importPools = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), studio::importPools)
    val exportPools = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip"), studio::exportPools)
    val extractFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(studio::extractFile)
    }
    val openPool = { studio.open(RoleStudioDialog.PoolEditor(VoicePoolGroup("", "", ""))) }

    Column(Modifier.fillMaxSize().background(LocalFintechColors.current.canvasBg)) {
        StudioHeader(tab, viewModel::setStudioTab) {
            when (tab) {
                StudioTab.ROLES -> {
                    CircleIconButton(Icons.Rounded.Add, "新建角色") { studio.createRole(profile.id) }
                    CircleIconButton(Icons.Rounded.Headphones, "多角色演练台", onClick = studio::openRehearsal)
                    StudioTopBarMenu("角色分配更多操作") { close ->
                        StudioAction(Icons.Rounded.PersonSearch, "提取与 AI 分析角色", close) { studio.openExtract(profile) }
                        StudioAction(Icons.Rounded.Upload, "导入角色", close, enabled = !form.busy) {
                            if (studio.targetRoleImport(profile.id)) importRoles.launch(arrayOf("*/*"))
                        }
                        StudioAction(Icons.Rounded.Download, "导出角色", close, enabled = !form.busy) {
                            if (studio.targetRoleExport(profile.id)) exportRoles.launch("roles.zip")
                        }
                    }
                }
                StudioTab.POOLS -> {
                    CircleIconButton(Icons.Rounded.Add, "新建声音池", onClick = openPool)
                    StudioTopBarMenu("声音池更多操作") { close ->
                        StudioAction(Icons.Rounded.Upload, "导入声音池", close, enabled = !form.busy) {
                            if (studio.targetPoolImport()) importPools.launch(arrayOf("*/*"))
                        }
                        StudioAction(Icons.Rounded.Download, "导出声音池", close, enabled = !form.busy) {
                            if (studio.targetPoolExport()) exportPools.launch("voicePool.zip")
                        }
                    }
                }
                StudioTab.REPLACES -> {
                    ReplaceRulesActions(state, viewModel, onShowMessage, onDialogChange = { replaceDialog = it })
                }
            }
        }

        when (tab) {
            StudioTab.ROLES -> StudioRoles(state, profile, studio, rolesListState,
                { showRoleSettings = true }, Modifier.weight(1f))
            StudioTab.POOLS -> StudioPools(state, studio, poolsListState, openPool, Modifier.weight(1f))
            StudioTab.REPLACES -> ReplaceRulesContent(state, viewModel, listState, replaceDialog,
                onDialogChange = { replaceDialog = it }, modifier = Modifier.weight(1f))
        }
    }

    if (showRoleSettings && tab == StudioTab.ROLES) {
        StudioRoleSettings(state, viewModel) { showRoleSettings = false }
    }
    if (tab != StudioTab.REPLACES) {
        RoleStudioDialogHost(state, studio, form, onExtractFile = {
            extractFile.launch(arrayOf("text/plain", "application/epub+zip", "application/octet-stream", "application/zip"))
        })
    }
}

@Composable
private fun StudioTopBarMenu(label: String, content: @Composable (() -> Unit) -> Unit) {
    val visibility = remember { MutableTransitionState(false) }
    Box {
        CircleIconButton(Icons.Rounded.MoreVert, label) {
            visibility.targetState = !visibility.targetState
        }
        ActionMenu(visibility, width = FintechDimensions.WideMenuWidth) {
            content { visibility.targetState = false }
        }
    }
}

@Composable
private fun StudioHeader(
    tab: StudioTab,
    onTabSelected: (StudioTab) -> Unit,
    actions: @Composable () -> Unit
) {
    FintechTopBar("配音工坊", actions = { actions() })
    IosSegmentedControl(
        items = listOf("角色分配", "声音池", "替换规则"),
        selectedIndex = StudioTab.entries.indexOf(tab),
        onSelected = { onTabSelected(StudioTab.entries[it]) },
        modifier = Modifier.padding(horizontal = FintechSpacing.Page, vertical = FintechSpacing.Sm)
    )
    Spacer(Modifier.height(FintechSpacing.Xs))
}
