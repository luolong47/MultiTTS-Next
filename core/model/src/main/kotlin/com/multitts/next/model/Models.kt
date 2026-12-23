package com.multitts.next.model

enum class ThemeMode {
    SYSTEM, LIGHT, DARK
}

data class EngineKey(val packId: String, val engineCode: String)

data class ReplaceRuleDraft(
    val name: String = "",
    val pattern: String = "",
    val replacement: String = "",
    val isRegex: Boolean = false,
    val groupName: String = "",
    val enabled: Boolean = true
) {
    companion object {
        const val MAX_NAME_LENGTH = 200
        const val MAX_GROUP_LENGTH = 80
    }
}

data class AppSettings(
    val narratorSpeakerId: String = "",
    val dialogueSpeakerId: String = "",
    val autoStartForward: Boolean = false,
    val dialogueSplitEnabled: Boolean = true,
    val wakeLockEnabled: Boolean = true,
    val notifyKeepAlive: Boolean = false,
    val localConfigPriority: Boolean = false,
    val maxSentenceLength: Int = 60,
    val silenceTrimEnabled: Boolean = false,
    val themeMode: ThemeMode = ThemeMode.LIGHT,
    val onboardingHidden: Boolean = false,
    val onboardingVoicesAdded: Boolean = false,
    val onboardingNarratorChosen: Boolean = false,
    val onboardingReadingOpened: Boolean = false,
    val keepUnpinnedOnTop: Boolean = false,
    val replaceEditorTestText: String = "",
    val currentRoleProfileId: String = RoleProfile.GLOBAL_ID,
    val filterMonologueAndEmphasis: Boolean = true,
    val dialogueMemoryEnabled: Boolean = true,
    val autoDiscoverRolesEnabled: Boolean = false,
    val autoDiscoverAutoBind: Boolean = false,
    val autoDiscoverPoolId: String = "",
    val roleRehearsalText: String = "韩立心想：“此人来意不明。”他看了一眼“筑基期”的玉简。\n韩立问道：“你是谁？”\n南宫婉答道：“故人。”\n“何时见过？”\n“就在昨日。”",
    val aiRoleBaseUrl: String = "",
    val aiRoleModel: String = "",
    val aiRoleApiKeys: String = ""
) {
    override fun toString() = "AppSettings"
}

enum class EngineKind {
    ONLINE_PROTOCOL, // 协议适配类在线引擎 (原 F6/*)
    HTTP_PLUGIN,     // 纯配置 YAML/JSON HTTP 模板引擎 (http_*)
    OFFLINE_PLUGIN,  // 方案 A 独立离线扩展插件 (IssTTS/BDeTTS/Vocalizer/Sherpa...)
    CLOUD_AI
}

enum class OfflinePluginStatus {
    NOT_APPLICABLE,
    READY,            // 扩展插件与本地资源包均就绪
    PLUGIN_MISSING,   // 已导入离线语音包，但未安装对应离线引擎插件 APK
    RESOURCE_MISSING  // 插件已安装，但未导入离线模型包
}

data class ExtendUiOption(
    val code: String,
    val name: String,
    val value: String,
    val candidates: Map<String, String>,
    val defaultValue: String? = null
)

data class Speaker(
    val id: String,
    val code: String,
    val name: String,
    val avatar: String = "",
    val group: String,         // 引擎 code，如 xfpeiyin / isstts / http_fish
    val groupName: String,     // 引擎显示名
    val desc: String = "",
    val gender: Int = 0,       // 0=女, 1=男
    val locale: String = "zh-CN",
    val sampleRate: Int = 24000,
    val isOnline: Boolean = true,
    val speed: Float = 1.0f,
    val pitch: Float = 1.0f,
    val volume: Float = 1.0f,
    val param: String = "",
    val extendUI: List<ExtendUiOption> = emptyList(),
    val packId: String = "",
    val packDir: String = "",
    val resourceDir: String = "",
    val avatarPath: String = "",
    val extraJson: String = "{}",
    val packRevision: String = ""
)

data class EngineInfo(
    val code: String,
    val name: String,
    val kind: EngineKind,
    val speakerCount: Int,
    val enabled: Boolean = true,
    val requiresLogin: Boolean = false,
    val isLoggedIn: Boolean = false,
    val pluginPackageName: String? = null,
    val requiredSoNames: List<String> = emptyList(),
    val offlineStatus: OfflinePluginStatus = OfflinePluginStatus.NOT_APPLICABLE,
    val note: String = "",
    val configJson: String = "{}"
)

data class VoicePack(
    val packId: String,
    val name: String,
    val source: String,
    val format: String,
    val packDir: String,
    val importedAt: Long,
    val version: String = "",
    val note: String = "",
    val extraJson: String = "{}",
    val speakerCount: Int = 0,
    val sortOrder: Int = 0
)

data class RoleProfile(val id: String, val name: String) {
    companion object {
        const val GLOBAL_ID = "global"
        val GLOBAL = RoleProfile(GLOBAL_ID, "全局通用")
    }
}

enum class RoleGender { UNKNOWN, MALE, FEMALE }

data class RoleRule(
    val id: String,
    val name: String,
    val profileId: String = RoleProfile.GLOBAL_ID,
    val aliases: List<String> = emptyList(),
    val gender: RoleGender = RoleGender.UNKNOWN,
    val speakerId: String? = null,
    val poolId: String? = null,
    val enabled: Boolean = true,
    val speedMultiplier: Float = 1f,
    val volumeMultiplier: Float = 1f,
    val position: Int = 0,
    val speakerLabel: String = "",
    val trailingPauseMs: Int = 0
) {
    val isPool: Boolean get() = poolId != null

    companion object {
        const val MAX_TRAILING_PAUSE_MS = 400
        val TUNING_MULTIPLIER_RANGE = 0.5f..2f
    }
}

data class VoicePoolMember(
    val speakerId: String,
    val position: Int = 0,
    val enabled: Boolean = true,
    val previewName: String = ""
)

data class VoicePoolGroup(
    val id: String,
    val name: String,
    val genderHint: String,
    val members: List<VoicePoolMember> = emptyList(),
    val position: Int = 0
) {
    val speakerIds: List<String> get() = members.map { it.speakerId }
    val previewNames: List<String> get() = members.map { it.previewName }
}

data class ReplaceGroup(
    val id: String,
    val name: String,
    val enabled: Boolean = true,
    val collapsed: Boolean = false,
    val position: Long = 0
) {
    init {
        require(name.isNotBlank())
    }

    val isUngrouped: Boolean get() = id == UNGROUPED_ID

    companion object {
        const val UNGROUPED_ID = "ungrouped"
        const val UNGROUPED_NAME = "未分组"

        fun normalizedName(name: String): String = name.trim().ifEmpty { UNGROUPED_NAME }
    }
}

data class ReplaceRule(
    val id: String,
    val name: String,
    val pattern: String,
    val replacement: String,
    val isRegex: Boolean = false,
    val enabled: Boolean = true,
    val groupId: String = ReplaceGroup.UNGROUPED_ID,
    val position: Long = 0,
    val packId: String? = null
) {
    init {
        require(name.isNotBlank())
    }
}

data class LogEntry(
    val time: String,
    val level: String, // INFO / WARN / ERR
    val tag: String,
    val message: String
)
