package com.multitts.next.data.storage

import com.multitts.next.model.EngineKey
import com.multitts.next.engine.RoleDiscoveryCatalog
import com.multitts.next.model.AppSettings
import com.multitts.next.model.EngineInfo
import com.multitts.next.model.ReplaceGroup
import com.multitts.next.model.ReplaceRule
import com.multitts.next.model.RoleRule
import com.multitts.next.model.Speaker
import com.multitts.next.model.RoleProfile
import com.multitts.next.model.ThemeMode
import com.multitts.next.model.VoicePack
import com.multitts.next.model.VoicePoolGroup

internal data class PersistedSnapshot(
    val speakers: List<Speaker> = emptyList(),
    val engines: List<EngineInfo> = emptyList(),
    override val roles: List<RoleRule> = emptyList(),
    val voicePools: List<VoicePoolGroup> = emptyList(),
    val replaces: List<ReplaceRule> = emptyList(),
    val replaceGroups: List<ReplaceGroup> = emptyList(),
    val pinnedSpeakerIds: List<String> = emptyList(),
    val unpinnedTopIds: List<String> = emptyList(),
    override val settings: AppSettings = AppSettings(),
    val packs: List<VoicePack> = emptyList(),
    val packEngines: Map<EngineKey, EngineInfo> = emptyMap(),
    override val roleProfiles: List<com.multitts.next.model.RoleProfile> = emptyList(),
    val roleRoutingRevision: Long = 0
) : RoleDiscoveryCatalog {
    val narratorSpeakerId get() = settings.narratorSpeakerId
    val dialogueSpeakerId get() = settings.dialogueSpeakerId
    val dialogueSplitEnabled get() = settings.dialogueSplitEnabled
    val wakeLockEnabled get() = settings.wakeLockEnabled
    val themeMode get() = settings.themeMode
    val localConfigPriority get() = settings.localConfigPriority
    val notifyKeepAlive get() = settings.notifyKeepAlive
    val maxSentenceLength get() = settings.maxSentenceLength
    val silenceTrimEnabled get() = settings.silenceTrimEnabled
    val onboardingHidden get() = settings.onboardingHidden
    val keepUnpinnedOnTop get() = settings.keepUnpinnedOnTop
    val replaceEditorTestText get() = settings.replaceEditorTestText
    val currentRoleProfileId get() = settings.currentRoleProfileId
    val filterMonologueAndEmphasis get() = settings.filterMonologueAndEmphasis
    val dialogueMemoryEnabled get() = settings.dialogueMemoryEnabled
    val autoDiscoverRolesEnabled get() = settings.autoDiscoverRolesEnabled
    val autoDiscoverAutoBind get() = settings.autoDiscoverAutoBind
    val autoDiscoverPoolId get() = settings.autoDiscoverPoolId
    val roleRehearsalText get() = settings.roleRehearsalText
}

internal fun PersistedSnapshot.toRuntimeSnapshot() =
    com.multitts.next.engine.TtsRuntimeHub.RuntimeSnapshot(
        speakers = speakers, engines = engines, replaces = replaces, settings = settings,
        packEngines = packEngines, replaceGroups = replaceGroups, roles = roles,
        roleRoutingRevision = roleRoutingRevision
    )

internal fun PersistedSnapshot.toRehearsalRuntimeSnapshot() =
    com.multitts.next.engine.TtsRuntimeHub.RuntimeSnapshot(
        speakers = speakers,
        engines = engines,
        replaces = replaces,
        settings = AppSettings(
            narratorSpeakerId = narratorSpeakerId,
            dialogueSpeakerId = dialogueSpeakerId,
            localConfigPriority = localConfigPriority,
            maxSentenceLength = maxSentenceLength,
            silenceTrimEnabled = silenceTrimEnabled,
            currentRoleProfileId = currentRoleProfileId,
            filterMonologueAndEmphasis = filterMonologueAndEmphasis,
            dialogueMemoryEnabled = dialogueMemoryEnabled
        ),
        packEngines = packEngines,
        replaceGroups = replaceGroups,
        roles = roles.filter { it.profileId == currentRoleProfileId || it.profileId == RoleProfile.GLOBAL_ID }
    )

internal fun PersistedSnapshot.canAssignVoice(id: String): Boolean =
    speakers.firstOrNull { it.id == id }?.let(::canAssignVoice) == true

internal fun PersistedSnapshot.canAssignVoice(speaker: Speaker): Boolean =
    com.multitts.next.engine.TtsRuntimeHub.isVoiceAvailable(
        com.multitts.next.engine.TtsRuntimeHub.engineFor(speaker, engines, packEngines)
    )
