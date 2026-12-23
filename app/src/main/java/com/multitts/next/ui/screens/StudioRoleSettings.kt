package com.multitts.next.ui.screens

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.multitts.next.data.MainViewModel
import com.multitts.next.data.MultiTtsUiState
import com.multitts.next.ui.components.FintechSectionCard
import com.multitts.next.ui.components.FluidCardAction
import com.multitts.next.ui.components.FluidCardDialog
import com.multitts.next.ui.components.OptionsMenu
import com.multitts.next.ui.components.SettingsSwitchRow
import com.multitts.next.ui.theme.FintechSpacing

@Composable
internal fun StudioRoleSettings(state: MultiTtsUiState, viewModel: MainViewModel, onDismiss: () -> Unit) {
    FluidCardDialog(Unit, "角色分配设置", Icons.Rounded.Settings, onDismiss) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            FintechSectionCard("听书角色与分轨") {
                row {
                    SettingsSwitchRow("过滤内心独白与短强调引号",
                        if (state.dialogueSplitEnabled) "将内心独白和短强调引号归入旁白" else "开启对话与旁白分轨后生效",
                        state.filterMonologueAndEmphasis, viewModel::toggleMonologueFilter, enabled = state.dialogueSplitEnabled)
                }
                row {
                    SettingsSwitchRow("双人对话交替防串音记忆",
                        if (state.dialogueSplitEnabled) "连续对白可沿用最近两位角色，切换章节时重置" else "开启对话与旁白分轨后生效",
                        state.dialogueMemoryEnabled, viewModel::toggleDialogueMemory, enabled = state.dialogueSplitEnabled)
                }
                row {
                    SettingsSwitchRow("边读边发现角色",
                        if (state.dialogueSplitEnabled) "在听书时发现反复出现的新说话人" else "开启对话与旁白分轨后生效",
                        state.autoDiscoverRolesEnabled, viewModel::toggleAutoDiscoverRoles, enabled = state.dialogueSplitEnabled)
                }
                if (state.autoDiscoverRolesEnabled) {
                    row {
                        SettingsSwitchRow("自动添加新角色",
                            "开启后从声音池自动绑定声线。关闭时仅收入工坊的待确认清单。",
                            state.autoDiscoverAutoBind, viewModel::toggleAutoDiscoverAutoBind, enabled = state.dialogueSplitEnabled)
                    }
                    if (state.autoDiscoverAutoBind) row {
                        val selected = state.voicePools.firstOrNull { it.id == state.autoDiscoverPoolId }
                        val automatic = "首个可用声音池"
                        Column(Modifier.padding(horizontal = FintechSpacing.Lg, vertical = FintechSpacing.Md),
                            verticalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)) {
                            StudioTitle("自动选声用的声音池")
                            OptionsMenu(selected?.name ?: automatic, selected?.id,
                                listOf(null to automatic) + state.voicePools.map { it.id to it.name },
                                enabled = state.dialogueSplitEnabled) { viewModel.selectAutoDiscoverPool(it.orEmpty()) }
                            StudioCaption("声音池没有可用声线时，角色会收入待确认清单。")
                        }
                    }
                }
            }
        }
        FluidCardAction("关闭", primary = false, onClick = onDismiss)
    }
}
