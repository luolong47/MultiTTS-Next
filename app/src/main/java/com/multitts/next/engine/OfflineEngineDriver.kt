package com.multitts.next.engine

import com.multitts.next.engine.offline.BaiduOfflineEngine
import com.multitts.next.engine.offline.IssTtsEngine
import com.multitts.next.engine.offline.OfflineEngineRegistry
import com.multitts.next.model.EngineInfo
import com.multitts.next.model.EngineKind
import com.multitts.next.model.OfflinePluginStatus

/**
 * Driver for offline voice packs bundled with this fork (currently IssTTS).
 *
 * Unlike the online protocol drivers, offline engines never require a login,
 * network connection or pitch control; speed and gain are applied to the
 * synthesised PCM16 locally by the shared pipeline.
 */
internal object OfflineEngineDriver : TtsEngineDriver {

    override val capabilities = DriverCapabilities(
        requiresNetwork = false,
        supportsPitch = false,
        tuningSpeedRange = 0.5f..2f,
        playbackSpeedRange = 0.5f..2f,
        tuningPitchRange = 1f..1f
    )

    override fun supports(engine: EngineInfo): Boolean =
        engine.kind == EngineKind.OFFLINE_PLUGIN && OfflineEngineRegistry.supports(engine.code)

    override fun unavailableReason(engine: EngineInfo): String? {
        if (engine.kind != EngineKind.OFFLINE_PLUGIN) return null
        val spec = OfflineEngineRegistry.spec(engine.code)
            ?: return "未安装对应合成驱动或扩展插件"
        return when (engine.offlineStatus) {
            OfflinePluginStatus.RESOURCE_MISSING -> spec.resourceHint()
            OfflinePluginStatus.PLUGIN_MISSING -> "未安装对应合成驱动或扩展插件"
            OfflinePluginStatus.READY, OfflinePluginStatus.NOT_APPLICABLE -> {
                if (arm64Supported()) null else "当前设备架构不支持内置离线引擎（需要 arm64-v8a）"
            }
        }
    }

    override fun synthesize(request: DriverRequest): SynthesisAudio {
        request.cancelToken.throwIfCancelled()
        return when (request.engine.code.trim().lowercase()) {
            "isstts" -> IssTtsEngine.synthesize(request)
            "bdetts" -> BaiduOfflineEngine.synthesize(request)
            else -> throw TtsRuntimeHub.DriverUnavailableException("未安装对应合成驱动或扩展插件")
        }
    }

    private fun arm64Supported(): Boolean {
        val abis = runCatching { android.os.Build.SUPPORTED_ABIS?.toList() }.getOrNull().orEmpty()
        return abis.isEmpty() || abis.any { it == "arm64-v8a" }
    }
}
