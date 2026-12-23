package com.multitts.next.engine.offline

import com.multitts.next.engine.containedFile
import com.multitts.next.model.EngineInfo
import com.multitts.next.model.EngineKind
import com.multitts.next.model.OfflinePluginStatus
import com.multitts.next.model.Speaker
import java.io.File

/**
 * Catalogue of offline TTS engines that ship with this fork.
 *
 * Engines listed here are resolved in-process against the resources extracted
 * from an imported voice pack. Engines that are not listed stay in
 * [OfflinePluginStatus.PLUGIN_MISSING] so packs can still be imported and
 * inspected without installing anything.
 */
internal object OfflineEngineRegistry {

    private val specs: Map<String, OfflineEngineSpec> = listOf(IssTtsSpec, BaiduOfflineSpec).associateBy { it.code }

    fun supportedCodes(): Set<String> = specs.keys

    fun supports(code: String): Boolean = specs.containsKey(code.trim().lowercase())

    fun spec(code: String): OfflineEngineSpec? = specs[code.trim().lowercase()]

    fun isBuiltin(engine: EngineInfo): Boolean =
        engine.kind == EngineKind.OFFLINE_PLUGIN && supports(engine.code)

    /**
     * Resolves the directories that may contain resources for one pack engine.
     * [Speaker.resourceDir] is relative to the pack root and can be blank when
     * the manifest sits directly in the pack root.
     */
    fun engineDirs(packRoot: File?, speakers: List<Speaker>): List<File> {
        if (packRoot == null) return emptyList()
        return speakers.mapNotNull { speaker ->
            val relative = speaker.resourceDir
            if (relative.isBlank()) packRoot
            else containedFile(packRoot, relative) ?: packRoot.takeIf { speaker.resourceDir.isEmpty() }
        }.distinctBy { it.canonicalPath }
    }

    fun statusFor(code: String, kind: EngineKind, engineDirs: List<File>): OfflinePluginStatus {
        if (kind != EngineKind.OFFLINE_PLUGIN) return OfflinePluginStatus.NOT_APPLICABLE
        val spec = spec(code) ?: return OfflinePluginStatus.PLUGIN_MISSING
        return if (engineDirs.any(spec::hasUsableResources)) OfflinePluginStatus.READY
        else OfflinePluginStatus.RESOURCE_MISSING
    }

    /**
     * Re-evaluates the persisted status against what is actually on disk and
     * what this build can execute. Unsupported engines keep [OfflinePluginStatus.PLUGIN_MISSING].
     */
    fun normalize(engine: EngineInfo, engineDirs: List<File>): EngineInfo {
        if (engine.kind != EngineKind.OFFLINE_PLUGIN) return engine
        val spec = spec(engine.code)
        val status = when {
            spec == null -> {
                // Unknown offline engines can only become ready through an external plugin.
                if (engine.pluginPackageName != null) engine.offlineStatus else OfflinePluginStatus.PLUGIN_MISSING
            }
            engineDirs.any(spec::hasUsableResources) -> OfflinePluginStatus.READY
            else -> OfflinePluginStatus.RESOURCE_MISSING
        }
        return if (status == engine.offlineStatus) engine else engine.copy(offlineStatus = status)
    }

    /**
     * Aggregates per-pack statuses for the shared engine row shown on the engine page.
     */
    fun aggregate(code: String, kind: EngineKind, statuses: List<OfflinePluginStatus>): OfflinePluginStatus {
        if (kind != EngineKind.OFFLINE_PLUGIN) return OfflinePluginStatus.NOT_APPLICABLE
        if (!supports(code)) return OfflinePluginStatus.PLUGIN_MISSING
        return when {
            statuses.any { it == OfflinePluginStatus.READY } -> OfflinePluginStatus.READY
            else -> OfflinePluginStatus.RESOURCE_MISSING
        }
    }
}

internal interface OfflineEngineSpec {
    val code: String
    val displayName: String
    fun hasUsableResources(engineDir: File): Boolean
    fun resourceHint(): String
}
