package com.multitts.next.data.storage

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.multitts.next.engine.ReplaceProcessor
import com.multitts.next.engine.RoleAiConfig
import com.multitts.next.model.AppSettings
import com.multitts.next.model.ThemeMode
import kotlinx.coroutines.flow.first

private val Context.globalSettings by preferencesDataStore("multitts_settings")

internal object Setting {
    val narrator = stringPreferencesKey("defaultNarratorId")
    val dialogue = stringPreferencesKey("defaultDialogueId")
    val autoStartForward = booleanPreferencesKey("autoStartForward")
    val split = booleanPreferencesKey("dialogueSplitEnabled")
    val wakeLock = booleanPreferencesKey("wakeLockEnabled")
    val notify = booleanPreferencesKey("notifyKeepAlive")
    val localPriority = booleanPreferencesKey("localConfigPriority")
    val sentenceLength = intPreferencesKey("maxSentenceLength")
    val silence = booleanPreferencesKey("silenceTrimEnabled")
    val theme = stringPreferencesKey("themeMode")
    val onboardingHidden = booleanPreferencesKey("onboardingHidden")
    val onboardingVoicesAdded = booleanPreferencesKey("onboardingVoicesAdded")
    val onboardingNarratorChosen = booleanPreferencesKey("onboardingNarratorChosen")
    val onboardingReadingOpened = booleanPreferencesKey("onboardingReadingOpened")
    val keepUnpinnedOnTop = booleanPreferencesKey("keepUnpinnedOnTop")
    val replaceEditorTestText = stringPreferencesKey("replaceEditorTestText")
    val currentRoleProfileId = stringPreferencesKey("currentRoleProfileId")
    val filterMonologueAndEmphasis = booleanPreferencesKey("filterMonologueAndEmphasis")
    val dialogueMemoryEnabled = booleanPreferencesKey("dialogueMemoryEnabled")
    val autoDiscoverRolesEnabled = booleanPreferencesKey("autoDiscoverRolesEnabled")
    val autoDiscoverAutoBind = booleanPreferencesKey("autoDiscoverAutoBind")
    val autoDiscoverPoolId = stringPreferencesKey("autoDiscoverPoolId")
    val roleRehearsalText = stringPreferencesKey("roleRehearsalText")
    val aiRoleBaseUrl = stringPreferencesKey("aiRoleBaseUrl")
    val aiRoleModel = stringPreferencesKey("aiRoleModel")
    val aiRoleApiKeys = stringPreferencesKey("aiRoleApiKeys")
}

internal class PreferenceStore(context: Context) {
    private val store = context.globalSettings

    suspend fun read(): Preferences = store.data.first()

    suspend fun readRoleAiConfig(): RoleAiConfig = read().let {
        RoleAiConfig(it[Setting.aiRoleBaseUrl].orEmpty(), it[Setting.aiRoleModel].orEmpty(), it[Setting.aiRoleApiKeys].orEmpty())
    }

    suspend fun saveRoleAiConfig(config: RoleAiConfig) = store.edit {
        it[Setting.aiRoleBaseUrl] = config.baseUrl.trim()
        it[Setting.aiRoleModel] = config.model.trim()
        it[Setting.aiRoleApiKeys] = config.apiKeys.trim()
    }

    suspend fun <T> set(key: Preferences.Key<T>, value: T) = store.edit {
        it[key] = value
    }

    suspend fun restartOnboarding() = store.edit {
        it.remove(Setting.onboardingHidden)
        it.remove(Setting.onboardingVoicesAdded)
        it.remove(Setting.onboardingNarratorChosen)
        it.remove(Setting.onboardingReadingOpened)
    }

    suspend fun chooseOnboardingNarrator(id: String) = store.edit {
        it[Setting.narrator] = id
        it[Setting.onboardingNarratorChosen] = true
    }

    suspend fun clearDefaults(includeDialogue: Boolean) = store.edit {
        it.remove(Setting.narrator)
        if (includeDialogue) it.remove(Setting.dialogue)
    }

    suspend fun clearMissingDefaults(ids: Set<String>, current: Preferences, markVoicesAdded: Boolean = false): Preferences {
        fun isMissing(id: String?) = !id.isNullOrEmpty() && id !in ids
        val resetProgress = ids.isEmpty() && listOf(
            Setting.onboardingVoicesAdded, Setting.onboardingNarratorChosen, Setting.onboardingReadingOpened
        ).any { current[it] == true }
        val markAdded = markVoicesAdded && ids.isNotEmpty() && current[Setting.onboardingVoicesAdded] != true
        if (!isMissing(current[Setting.narrator]) && !isMissing(current[Setting.dialogue]) &&
            !resetProgress && !markAdded) return current
        return store.edit {
            if (isMissing(it[Setting.narrator])) it.remove(Setting.narrator)
            if (isMissing(it[Setting.dialogue])) it.remove(Setting.dialogue)
            if (resetProgress) {
                it.remove(Setting.onboardingVoicesAdded)
                it.remove(Setting.onboardingNarratorChosen)
                it.remove(Setting.onboardingReadingOpened)
            }
            if (markAdded) it[Setting.onboardingVoicesAdded] = true
        }
    }
}

internal fun PersistedSnapshot.withPreferences(settings: Preferences) = copy(settings = AppSettings(
    narratorSpeakerId = settings[Setting.narrator].orEmpty(),
    dialogueSpeakerId = settings[Setting.dialogue].orEmpty(),
    autoStartForward = settings[Setting.autoStartForward] ?: DEFAULT_SETTINGS.autoStartForward,
    dialogueSplitEnabled = settings[Setting.split] ?: DEFAULT_SETTINGS.dialogueSplitEnabled,
    wakeLockEnabled = settings[Setting.wakeLock] ?: DEFAULT_SETTINGS.wakeLockEnabled,
    localConfigPriority = settings[Setting.localPriority] ?: DEFAULT_SETTINGS.localConfigPriority,
    notifyKeepAlive = settings[Setting.notify] ?: DEFAULT_SETTINGS.notifyKeepAlive,
    maxSentenceLength = (settings[Setting.sentenceLength] ?: DEFAULT_SETTINGS.maxSentenceLength)
        .coerceIn(ReplaceProcessor.sentenceLengthRange),
    silenceTrimEnabled = settings[Setting.silence] ?: DEFAULT_SETTINGS.silenceTrimEnabled,
    themeMode = ThemeMode.entries.firstOrNull { it.name == settings[Setting.theme] } ?: DEFAULT_SETTINGS.themeMode,
    onboardingHidden = settings[Setting.onboardingHidden] ?: DEFAULT_SETTINGS.onboardingHidden,
    onboardingVoicesAdded = settings[Setting.onboardingVoicesAdded] == true,
    onboardingNarratorChosen = settings[Setting.onboardingNarratorChosen] == true,
    onboardingReadingOpened = settings[Setting.onboardingReadingOpened] == true,
    keepUnpinnedOnTop = settings[Setting.keepUnpinnedOnTop] ?: DEFAULT_SETTINGS.keepUnpinnedOnTop,
    replaceEditorTestText = settings[Setting.replaceEditorTestText].orEmpty(),
    currentRoleProfileId = settings[Setting.currentRoleProfileId]
        ?.takeIf { id -> roleProfiles.any { it.id == id } } ?: com.multitts.next.model.RoleProfile.GLOBAL_ID,
    filterMonologueAndEmphasis = settings[Setting.filterMonologueAndEmphasis] ?: DEFAULT_SETTINGS.filterMonologueAndEmphasis,
    dialogueMemoryEnabled = settings[Setting.dialogueMemoryEnabled] ?: DEFAULT_SETTINGS.dialogueMemoryEnabled,
    autoDiscoverRolesEnabled = settings[Setting.autoDiscoverRolesEnabled] ?: DEFAULT_SETTINGS.autoDiscoverRolesEnabled,
    autoDiscoverAutoBind = settings[Setting.autoDiscoverAutoBind] ?: DEFAULT_SETTINGS.autoDiscoverAutoBind,
    autoDiscoverPoolId = settings[Setting.autoDiscoverPoolId].orEmpty(),
    roleRehearsalText = settings[Setting.roleRehearsalText] ?: DEFAULT_SETTINGS.roleRehearsalText,
    aiRoleBaseUrl = settings[Setting.aiRoleBaseUrl].orEmpty(),
    aiRoleModel = settings[Setting.aiRoleModel].orEmpty(),
    aiRoleApiKeys = settings[Setting.aiRoleApiKeys].orEmpty()
))

private val DEFAULT_SETTINGS = AppSettings()
