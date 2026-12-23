package com.multitts.next.ui.screens

import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.DriveFileRenameOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.multitts.next.data.MultiTtsUiState
import com.multitts.next.data.RoleStudioController
import com.multitts.next.data.RoleStudioDialog
import com.multitts.next.data.StudioTab
import com.multitts.next.engine.DiscoveredRole
import com.multitts.next.engine.TtsRuntimeHub
import com.multitts.next.model.RoleGender
import com.multitts.next.model.RoleProfile
import com.multitts.next.model.RoleRule
import com.multitts.next.model.Speaker
import com.multitts.next.ui.components.ActionMenuItem
import com.multitts.next.ui.components.FintechButton
import com.multitts.next.ui.components.FintechButtonStyle
import com.multitts.next.ui.components.FintechScrollList
import com.multitts.next.ui.components.FintechSectionCard
import com.multitts.next.ui.components.FintechSectionLabel
import com.multitts.next.ui.components.FintechSectionSurface
import com.multitts.next.ui.components.IosSwitch
import com.multitts.next.ui.components.RowActionMenu
import com.multitts.next.ui.components.SearchField
import com.multitts.next.ui.components.SoftPill
import com.multitts.next.ui.components.springBounce
import com.multitts.next.ui.components.staggeredCascade
import com.multitts.next.ui.theme.ControlSize
import com.multitts.next.ui.theme.FintechDimensions
import com.multitts.next.ui.theme.FintechMotion
import com.multitts.next.ui.theme.FintechRadii
import com.multitts.next.ui.theme.FintechSpacing
import com.multitts.next.ui.theme.FintechTypography
import com.multitts.next.ui.theme.LocalFintechColors

@Composable
internal fun StudioActions(label: String, content: @Composable (() -> Unit) -> Unit) {
    val visibility = remember { MutableTransitionState(false) }
    RowActionMenu(visibility, label) { content { visibility.targetState = false } }
}

@Composable
internal fun StudioAction(
    icon: ImageVector, label: String, close: () -> Unit, enabled: Boolean = true,
    selected: Boolean = false, destructive: Boolean = false, onClick: () -> Unit
) {
    val colors = LocalFintechColors.current
    ActionMenuItem(icon, label, enabled = enabled, selected = selected,
        accentColor = if (destructive) colors.warnFg else colors.brandAccent) {
        close()
        onClick()
    }
}

internal fun RoleGender.studioLabel() = when (this) {
    RoleGender.MALE -> "男"
    RoleGender.FEMALE -> "女"
    RoleGender.UNKNOWN -> "未知"
}

internal fun String.poolGenderLabel() = when (lowercase()) {
    "male", "男", "男声" -> "男声"
    "female", "女", "女声" -> "女声"
    else -> "通用"
}

internal fun Speaker.matchesStudioSearch(query: String) =
    name.contains(query, ignoreCase = true) || code.contains(query, ignoreCase = true) ||
        groupName.contains(query, ignoreCase = true)

internal fun MultiTtsUiState.bindingStatus(role: RoleRule, speaker: Speaker?) = when {
    role.speakerId == null -> TtsRuntimeHub.RoleBindingStatus.UNBOUND
    speaker == null -> TtsRuntimeHub.RoleBindingStatus.MISSING_VOICE
    TtsRuntimeHub.engineFor(speaker, engines, packEngines)?.enabled == false -> TtsRuntimeHub.RoleBindingStatus.ENGINE_DISABLED
    driverStatus(speaker).unavailableReason != null -> TtsRuntimeHub.RoleBindingStatus.DRIVER_UNAVAILABLE
    else -> TtsRuntimeHub.RoleBindingStatus.AVAILABLE
}

@Composable
internal fun StudioTitle(text: String) {
    Text(text, style = FintechTypography.BodySemiBold, color = LocalFintechColors.current.textPrimary)
}

@Composable
internal fun StudioCaption(text: String, maxLines: Int = Int.MAX_VALUE) {
    Text(text, style = FintechTypography.Caption, color = LocalFintechColors.current.textSecondary,
        maxLines = maxLines, overflow = TextOverflow.Ellipsis)
}

@Composable
internal fun StudioPill(text: String, warning: Boolean = false) {
    val colors = LocalFintechColors.current
    SoftPill(text, if (warning) colors.warnBg else colors.surfaceSubtle,
        if (warning) colors.warnFg else colors.textSecondary)
}

internal fun Modifier.studioRowClick(shape: Shape, onClick: () -> Unit) =
    springBounce(pressedScale = FintechMotion.RowPressScale, shape = shape, role = Role.Button, onClick = onClick)

@Composable
internal fun StudioRoles(
    state: MultiTtsUiState, profile: RoleProfile, studio: RoleStudioController,
    listState: LazyListState, onOpenDiscoverySettings: () -> Unit, modifier: Modifier
) {
    val colors = LocalFintechColors.current
    var search by rememberSaveable(profile.id) { mutableStateOf("") }
    var previousProfile by rememberSaveable { mutableStateOf(profile.id) }
    LaunchedEffect(profile.id) {
        if (previousProfile != profile.id) {
            listState.scrollToItem(0)
            previousProfile = profile.id
        }
    }
    val owned = profile.id != RoleProfile.GLOBAL_ID
    val speakers = remember(state.speakers) { state.speakers.associateBy(Speaker::id) }
    val query = search.trim()
    val roles = remember(state.roles, speakers, query) {
        state.roles.filter { role ->
            role.name.contains(query, true) || role.aliases.any { it.contains(query, true) } ||
                (speakers[role.speakerId]?.name ?: role.speakerLabel).contains(query, true)
        }.groupBy(RoleRule::profileId)
    }
    val current = roles[profile.id].orEmpty()
    val global = if (owned) roles[RoleProfile.GLOBAL_ID].orEmpty() else emptyList()
    val discovered by studio.discoveredRoles.collectAsState()
    val pending = discovered[profile.id].orEmpty()
    val discoveryStatus = when {
        !state.autoDiscoverRolesEnabled -> "已关闭"
        !state.dialogueSplitEnabled -> "等待开启分轨"
        state.autoDiscoverAutoBind -> "自动添加新角色"
        else -> "仅收入待确认清单"
    }
    val epoch = remember { System.currentTimeMillis() }
    FintechScrollList(listState, modifier, contentPadding = PaddingValues(start = FintechSpacing.Page,
        end = FintechSpacing.Page, top = FintechSpacing.Sm, bottom = FintechDimensions.ListBottomPadding),
        verticalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)) {
        item("profile") {
            FintechSectionCard("作品档案") {
                row { shape ->
                    Row(Modifier.fillMaxWidth().studioRowClick(shape) { studio.open(RoleStudioDialog.Profiles) }
                        .padding(FintechSpacing.Lg), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(FintechSpacing.Xs)) {
                            StudioTitle(profile.name)
                            if (owned) StudioCaption("同时生效全局通用角色")
                        }
                        Icon(Icons.Rounded.ChevronRight, "管理作品档案", tint = colors.textSecondary)
                    }
                }
            }
        }
        item("discovery-status") {
            Row(Modifier.fillMaxWidth().padding(horizontal = FintechSpacing.Xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)) {
                Column(Modifier.weight(1f)) { StudioCaption("听书角色发现 · $discoveryStatus") }
                FintechButton("角色设置", style = FintechButtonStyle.Text, size = ControlSize.Compact,
                    onClick = onOpenDiscoverySettings)
            }
        }
        if (pending.isNotEmpty()) item("discovered-roles") {
            StudioDiscoveredRoles(profile.id, pending, studio)
        }
        item("search") { SearchField(search, { search = it }, "搜索角色、别名或声线", onClear = { search = "" }) }
        val section = if (owned) "当前作品角色" else "全局通用角色"
        if (current.isEmpty()) item("roles-empty") {
            FintechSectionCard(section, "0 个") {
                row {
                    Column(Modifier.padding(FintechSpacing.Lg), verticalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)) {
                        StudioCaption(if (query.isBlank()) "此档案还没有角色" else "当前档案没有匹配的角色")
                        if (query.isBlank()) {
                            FintechButton("提取与 AI 分析角色", Modifier.fillMaxWidth()) { studio.openExtract(profile) }
                            FintechButton("新建角色", Modifier.fillMaxWidth(), FintechButtonStyle.Secondary) {
                                studio.createRole(profile.id)
                            }
                        }
                    }
                }
            }
        } else {
            item("roles") { FintechSectionLabel(section, "${current.size} 个") }
            itemsIndexed(current, key = { _, role -> "current:${role.id}" }) { index, role ->
                FintechSectionSurface(Modifier.staggeredCascade(index, StudioTab.ROLES, epoch)) {
                    StudioRoleRow(role, state, speakers[role.speakerId], studio, RoundedCornerShape(FintechRadii.Card), editable = true)
                }
            }
        }
        if (global.isNotEmpty()) {
            item("global") { FintechSectionLabel("全局通用角色 · 只读", "${global.size} 个") }
            itemsIndexed(global, key = { _, role -> "global:${role.id}" }) { _, role ->
                FintechSectionSurface {
                    StudioRoleRow(role, state, speakers[role.speakerId], studio, RoundedCornerShape(FintechRadii.Card), editable = false)
                }
            }
        }
    }
}

@Composable
private fun StudioDiscoveredRoles(profileId: String, roles: List<DiscoveredRole>, studio: RoleStudioController) {
    FintechSectionCard("听书新发现 ${roles.size} 个角色", action = {
        FintechButton("全部忽略", style = FintechButtonStyle.Text, size = ControlSize.Compact) {
            studio.ignoreDiscoveredRoles(profileId, roles.map(DiscoveredRole::name))
        }
    }) {
        for (role in roles) row(key = role.name) {
            Row(Modifier.fillMaxWidth().padding(horizontal = FintechSpacing.Lg, vertical = FintechSpacing.Xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)) {
                Column(Modifier.weight(1f)) {
                    StudioTitle(role.name)
                    StudioCaption("出现 ${role.count} 次")
                }
                FintechButton("加入", modifier = Modifier.semantics { contentDescription = "加入 ${role.name}" },
                    style = FintechButtonStyle.Text, size = ControlSize.Compact) {
                    studio.confirmDiscoveredRole(profileId, role.name)
                }
                FintechButton("忽略", modifier = Modifier.semantics { contentDescription = "忽略 ${role.name}" },
                    style = FintechButtonStyle.Text, size = ControlSize.Compact) {
                    studio.ignoreDiscoveredRoles(profileId, listOf(role.name))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StudioRoleRow(
    rule: RoleRule, state: MultiTtsUiState, speaker: Speaker?, studio: RoleStudioController, shape: Shape,
    editable: Boolean
) {
    val status = state.bindingStatus(rule, speaker)
    val edit = { studio.open(RoleStudioDialog.RoleEditor(rule)) }
    Row(Modifier.fillMaxWidth().padding(end = FintechSpacing.Sm), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).then(if (editable) Modifier.studioRowClick(shape, edit) else Modifier)
            .padding(horizontal = FintechSpacing.Lg, vertical = FintechSpacing.Md),
            verticalArrangement = Arrangement.spacedBy(FintechSpacing.Xs)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Sm),
                verticalArrangement = Arrangement.spacedBy(FintechSpacing.Xs)) {
                StudioTitle(rule.name)
                StudioPill(rule.gender.studioLabel())
                when (status) {
                    TtsRuntimeHub.RoleBindingStatus.MISSING_VOICE, TtsRuntimeHub.RoleBindingStatus.DRIVER_UNAVAILABLE ->
                        StudioPill("声线失效", warning = true)
                    TtsRuntimeHub.RoleBindingStatus.ENGINE_DISABLED -> StudioPill("引擎停用", warning = true)
                    else -> Unit
                }
                if (!editable && !rule.enabled) StudioPill("已停用")
            }
            if (rule.aliases.isNotEmpty()) StudioCaption(rule.aliases.joinToString("、"), maxLines = 1)
            StudioCaption(speaker?.name ?: rule.speakerLabel.ifBlank { "未绑定声线" }, maxLines = 1)
        }
        if (editable) {
            IosSwitch(rule.enabled, { studio.setRoleEnabled(rule.id, it) }, size = ControlSize.Compact,
                contentDescription = "${if (rule.enabled) "停用" else "启用"}角色 ${rule.name}")
            StudioActions("${rule.name}的操作") { close ->
                StudioAction(Icons.Rounded.Edit, "编辑角色", close, onClick = edit)
                if (rule.poolId != null) StudioAction(Icons.Rounded.Shuffle, "换一条", close) { studio.redrawRoleVoice(rule.id) }
                StudioAction(Icons.Rounded.PlayArrow, "试听一句", close, status == TtsRuntimeHub.RoleBindingStatus.AVAILABLE) {
                    studio.previewRole(rule)
                }
                StudioAction(Icons.Rounded.DeleteOutline, "删除角色", close, destructive = true) {
                    studio.open(RoleStudioDialog.Delete(RoleStudioDialog.Delete.Kind.ROLE, rule.id, rule.name))
                }
            }
        }
    }
}

@Composable
internal fun StudioPools(
    state: MultiTtsUiState, studio: RoleStudioController, listState: LazyListState,
    newPool: () -> Unit, modifier: Modifier
) {
    val epoch = remember { System.currentTimeMillis() }
    val speakers = remember(state.speakers) { state.speakers.associateBy(Speaker::id) }
    FintechScrollList(listState, modifier, contentPadding = PaddingValues(start = FintechSpacing.Page,
        end = FintechSpacing.Page, bottom = FintechDimensions.ListBottomPadding),
        verticalArrangement = Arrangement.spacedBy(FintechSpacing.Sm)) {
        if (state.voicePools.isEmpty()) item("pools-empty") {
            FintechSectionCard("声音池", "0 组") {
                row {
                    Column(Modifier.padding(FintechSpacing.Lg), verticalArrangement = Arrangement.spacedBy(FintechSpacing.Md)) {
                        StudioCaption("将声线加入声音池，为多个角色分配声线时可以减少重复。")
                        FintechButton("创建默认男女声池", Modifier.fillMaxWidth(), onClick = studio::createDefaultPools)
                        FintechButton("手动新建声音池", Modifier.fillMaxWidth(), FintechButtonStyle.Secondary, onClick = newPool)
                    }
                }
            }
        } else {
            item("pools") { FintechSectionLabel("声音池", "${state.voicePools.size} 组") }
            itemsIndexed(state.voicePools, key = { _, pool -> "pool:${pool.id}" }) { index, pool ->
                FintechSectionSurface(Modifier.staggeredCascade(index, StudioTab.POOLS, epoch)) {
                    val edit = { studio.open(RoleStudioDialog.PoolEditor(pool)) }
                    val shape = RoundedCornerShape(FintechRadii.Card)
                    Row(Modifier.fillMaxWidth().padding(end = FintechSpacing.Sm), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).studioRowClick(shape, edit).padding(FintechSpacing.Lg),
                            verticalArrangement = Arrangement.spacedBy(FintechSpacing.Xs)) {
                            StudioTitle(pool.name)
                            Row(horizontalArrangement = Arrangement.spacedBy(FintechSpacing.Sm),
                                verticalAlignment = Alignment.CenterVertically) {
                                StudioPill(pool.genderHint.poolGenderLabel())
                                StudioCaption("${pool.members.count { it.enabled }}/${pool.members.size} 条启用")
                            }
                            StudioCaption(pool.members.asSequence().take(5).joinToString("、") {
                                speakers[it.speakerId]?.name ?: it.previewName
                            }.ifBlank { "空池" }, maxLines = 1)
                        }
                        StudioActions("${pool.name}的操作") { close ->
                            StudioAction(Icons.Rounded.Edit, "编辑声音池", close, onClick = edit)
                            StudioAction(Icons.Rounded.DriveFileRenameOutline, "重命名", close) {
                                studio.open(RoleStudioDialog.PoolName(pool.id, pool.name))
                            }
                            StudioAction(Icons.Rounded.DeleteOutline, "删除声音池", close, destructive = true) {
                                studio.open(RoleStudioDialog.Delete(RoleStudioDialog.Delete.Kind.POOL, pool.id, pool.name))
                            }
                        }
                    }
                }
            }
        }
    }
}
