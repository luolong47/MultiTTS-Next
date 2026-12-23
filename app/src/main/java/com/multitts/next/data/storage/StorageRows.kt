package com.multitts.next.data.storage

import com.multitts.next.engine.PackYamlParser
import com.multitts.next.engine.HTTP_ENGINE_CONFIG_LIMIT_MESSAGE
import com.multitts.next.engine.httpEngineConfigFits
import com.multitts.next.engine.cloudConfigFits
import com.multitts.next.engine.CLOUD_CONFIG_LIMIT_MESSAGE
import com.multitts.next.model.EngineInfo
import com.multitts.next.model.EngineKind
import com.multitts.next.model.OfflinePluginStatus
import com.multitts.next.model.ReplaceGroup
import com.multitts.next.model.ReplaceRule
import com.multitts.next.model.RoleRule
import com.multitts.next.model.Speaker
import com.multitts.next.model.VoicePack
import org.json.JSONArray
import org.json.JSONObject

private val packStatusPrefix = Regex("^(?:【(?:在线|离线)】[\\s\\p{Z}]*)+")

internal fun cleanVoicePackName(name: String, fallback: String = "导入语音包"): String =
    name.trim().replace(packStatusPrefix, "").trim().ifBlank { fallback }

internal fun VoicePack.toRow() = VoicePackRow(packId, name, source, format, packDir, importedAt, version, note, extraJson, sortOrder)

internal fun VoicePackRow.toModel(count: Int) =
    VoicePack(packId, cleanVoicePackName(name), source, format, packDir, importedAt, version, note, extraJson, count, sortOrder)

internal fun EngineInfo.toPackRow(packId: String): PackEngineRow {
    if (kind == EngineKind.HTTP_PLUGIN) {
        require(httpEngineConfigFits(configJson, note)) { HTTP_ENGINE_CONFIG_LIMIT_MESSAGE }
    }
    val config = JSONObject(configJson).apply {
        put("requiresLogin", requiresLogin)
        put("isLoggedIn", isLoggedIn)
        if (pluginPackageName != null) put("pluginPackageName", pluginPackageName)
        if (requiredSoNames.isNotEmpty()) put("requiredSoNames", JSONArray(requiredSoNames))
        put("offlineStatus", offlineStatus.name)
    }
    val storedConfig = config.toString()
    if (kind == EngineKind.HTTP_PLUGIN) {
        require(httpEngineConfigFits(storedConfig, note)) { HTTP_ENGINE_CONFIG_LIMIT_MESSAGE }
    }
    if (kind == EngineKind.CLOUD_AI) {
        require(cloudConfigFits(storedConfig, note)) { CLOUD_CONFIG_LIMIT_MESSAGE }
    }
    return PackEngineRow(packId, code, name, kind.name, note, storedConfig)
}

internal fun PackEngineRow.toModel(enabled: Boolean, count: Int): EngineInfo {
    val config = JSONObject(configJson)
    val storedKind = EngineKind.valueOf(kind)
    return EngineInfo(
        code = engineCode,
        name = name,
        kind = storedKind,
        speakerCount = count,
        enabled = enabled,
        requiresLogin = PackYamlParser.configRequiresLogin(config),
        isLoggedIn = config.optBoolean("isLoggedIn"),
        pluginPackageName = config.optString("pluginPackageName").ifBlank { null },
        requiredSoNames = config.optJSONArray("requiredSoNames")?.let { names ->
            List(names.length()) { names.getString(it) }
        }.orEmpty(),
        offlineStatus = if (storedKind != EngineKind.OFFLINE_PLUGIN) OfflinePluginStatus.NOT_APPLICABLE
            else config.optString("offlineStatus").takeUnless { it == OfflinePluginStatus.NOT_APPLICABLE.name }
                ?.let { status -> OfflinePluginStatus.entries.firstOrNull { it.name == status } }
                ?: OfflinePluginStatus.PLUGIN_MISSING,
        note = note,
        configJson = configJson
    )
}

internal fun Speaker.configWithStyle(updatedOption: String? = null): String = JSONObject(extraJson).apply {
    if (!has("param") && param.isNotEmpty()) put("param", param)
    if (!has("extendUI") && extendUI.isNotEmpty()) {
        put("extendUI", JSONArray(extendUI.map { option ->
            JSONObject().apply {
                put("code", option.code)
                put("name", option.name)
                put("value", option.value)
                put("candidate", JSONObject(option.candidates))
            }
        }))
    }
    if (updatedOption != null) {
        val options = optJSONArray("extendUI") ?: JSONArray(optString("extendUI", "[]"))
        val selected = extendUI.first { it.code == updatedOption }
        for (index in 0 until options.length()) {
            val fields = options.optJSONObject(index) ?: continue
            if (fields.optString("code", "style") == updatedOption) fields.put("value", selected.value)
        }
        put("extendUI", options)
    }
    val defaults = extendUI.mapNotNull { option -> option.defaultValue?.let { option.code to it } }.toMap()
    if (defaults.isNotEmpty()) {
        val options = optJSONArray("extendUI") ?: JSONArray(optString("extendUI", "[]"))
        for (index in 0 until options.length()) {
            val fields = options.optJSONObject(index) ?: continue
            defaults[fields.optString("code", "style")]?.let { fields.put("defaultValue", it) }
        }
        put("extendUI", options)
    }
}.toString()

internal fun Speaker.toRow(packId: String, position: Int) = SpeakerRow(
    id, packId, group, code, name, groupName, desc, gender, locale, sampleRate, isOnline,
    speed, pitch, volume, avatar, resourceDir, avatarPath, position, configWithStyle()
)

internal fun SpeakerRow.toModel(packDir: String): Speaker {
    val config = JSONObject(extraJson)
    return Speaker(
        id = id, code = code, name = name, avatar = avatar, group = engineCode,
        groupName = groupName, desc = description, gender = gender, locale = locale, sampleRate = sampleRate,
        isOnline = isOnline, speed = speed, pitch = pitch, volume = volume, param = config.optString("param"),
        extendUI = PackYamlParser.parseExtendUiJson(config.optString("extendUI")),
        packId = packId, packDir = packDir, resourceDir = resourceDir, avatarPath = avatarPath, extraJson = extraJson
    )
}

internal fun RoleRule.toRow(position: Int = this.position) = RoleRuleRow(
    id, name, profileId, org.json.JSONArray(aliases).toString(), gender.name,
    speakerId, poolId, enabled, speedMultiplier, volumeMultiplier, position, speakerLabel,
    trailingPauseMs = trailingPauseMs.coerceIn(0, RoleRule.MAX_TRAILING_PAUSE_MS)
)

internal fun RoleRuleRow.toModel(): RoleRule {
    val names = org.json.JSONArray(aliases)
    return RoleRule(id, name, profileId, List(names.length()) { names.getString(it) },
        com.multitts.next.model.RoleGender.valueOf(gender), speakerId, poolId, enabled,
        speedMultiplier, volumeMultiplier, position, speakerLabel,
        trailingPauseMs = trailingPauseMs.coerceIn(0, RoleRule.MAX_TRAILING_PAUSE_MS))
}

internal fun ReplaceGroup.toRow() = ReplaceGroupRow(id, name, enabled, collapsed, position)

internal fun ReplaceGroupRow.toModel() = ReplaceGroup(id, name, enabled, collapsed, position)

internal fun ReplaceRule.toRow() =
    ReplaceRuleRow(id, name, pattern, replacement, isRegex, enabled, groupId, position, packId)

internal fun ReplaceRuleRow.toModel() =
    ReplaceRule(id, name, pattern, replacement, isRegex, enabled, groupId, position, packId)
