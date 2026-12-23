package com.multitts.next.engine

import com.multitts.next.model.EngineKey
import android.content.Context
import android.os.Looper
import com.multitts.next.model.AppSettings
import com.multitts.next.model.EngineInfo
import com.multitts.next.model.ReplaceGroup
import com.multitts.next.model.ReplaceRule
import com.multitts.next.model.RoleProfile
import com.multitts.next.model.RoleRule
import com.multitts.next.model.Speaker
import kotlinx.coroutines.runBlocking
import java.io.File

/**
 * 全局合成路由（UI 试听、HTTP 转发服务、系统 TextToSpeechService 共用）
 */
object TtsRuntimeHub {

    data class RuntimeSnapshot(
        val speakers: List<Speaker>,
        val engines: List<EngineInfo>,
        val replaces: List<ReplaceRule>,
        val settings: AppSettings = AppSettings(),
        val packEngines: Map<EngineKey, EngineInfo> = emptyMap(),
        val replaceGroups: List<ReplaceGroup> = emptyList(),
        val roles: List<RoleRule> = emptyList(),
        val roleRoutingRevision: Long = 0
    ) {
        val narratorSpeakerId get() = settings.narratorSpeakerId
        val dialogueSpeakerId get() = settings.dialogueSpeakerId
        val dialogueSplitEnabled get() = settings.dialogueSplitEnabled
        val wakeLockEnabled get() = settings.wakeLockEnabled
        val localConfigPriority get() = settings.localConfigPriority
        val notifyKeepAlive get() = settings.notifyKeepAlive
        val maxSentenceLength get() = settings.maxSentenceLength
        val silenceTrimEnabled get() = settings.silenceTrimEnabled
        val currentRoleProfileId get() = settings.currentRoleProfileId
        val filterMonologueAndEmphasis get() = settings.filterMonologueAndEmphasis
        val dialogueMemoryEnabled get() = settings.dialogueMemoryEnabled
        val autoDiscoverRolesEnabled get() = settings.autoDiscoverRolesEnabled

        fun rulesFor(speaker: Speaker?) = ReplaceProcessor.rulesForPack(replaces, speaker?.packId, replaceGroups)

        fun narrator(): Speaker? = speakers.firstOrNull { it.id == narratorSpeakerId }

        fun chunk(speaker: Speaker, text: String) =
            SynthesisChunk(speaker, text, engineFor(speaker, engines, packEngines))
    }

    data class SynthesisChunk(
        val speaker: Speaker,
        val text: String,
        val engine: EngineInfo?,
        val roleName: String? = null,
        val dialogue: Boolean = false,
        val trailingPauseMs: Int = 0
    )

    data class PlaybackPlan(
        val chunks: List<SynthesisChunk>,
        val silenceTrimEnabled: Boolean
    )

    data class RehearsalLine(
        val text: String,
        val dialogue: Boolean,
        val roleName: String?,
        val chunk: SynthesisChunk?
    )

    internal data class RoutedPlayback(val plan: PlaybackPlan, val commitMemory: () -> Unit)

    private data class PreparedPlayback(val lines: List<RehearsalLine>, val update: RoleRouter.Update? = null)

    class NetworkUnavailableException : IllegalStateException("当前无网络连接，已停止在线合成")
    class NoVoiceException : IllegalStateException("请先选择旁白声线")
    class ExplicitVoiceNotFoundException : IllegalStateException("未找到指定声线")
    class DriverUnavailableException(message: String) : IllegalStateException(message)

    private val drivers by lazy {
        DriverRegistry(
            CloudAiDriver, HttpTemplateDriver, EdgeV2Driver, MsTranslatorDriver,
            VolcTranslatorDriver, XfPeiyinDriver, BdoTtsDriver, OfflineEngineDriver
        )
    }
    internal val engineHealth = EngineHealthTracker()

    data class DriverStatus(
        val available: Boolean,
        val unavailableReason: String?,
        val supportsPitch: Boolean,
        val requiresLogin: Boolean,
        val tuningSpeedRange: ClosedFloatingPointRange<Float> = 0.5f..2.5f,
        val tuningPitchRange: ClosedFloatingPointRange<Float> = 0.5f..2f
    )

    fun inspectDriver(engine: EngineInfo?): DriverStatus {
        val driver = engine?.let(drivers::find)
        val capabilities = driver?.capabilities
        val readiness = driver?.let { it.readiness(checkNotNull(engine)) }
        val reason = if (readiness == null) "未安装对应合成驱动或扩展插件" else readiness.reason
        val login = readiness?.requiresLogin ?: (engine?.requiresLogin == true)
        return DriverStatus(
            capabilities != null, reason, capabilities?.supportsPitch ?: true, login,
            capabilities?.tuningSpeedRange ?: 0.5f..2.5f, capabilities?.tuningPitchRange ?: 0.5f..2f
        )
    }

    fun engineFor(
        speaker: Speaker,
        engines: List<EngineInfo>,
        packEngines: Map<EngineKey, EngineInfo>
    ): EngineInfo? = packEngines[EngineKey(speaker.packId, speaker.group)]
        ?: engines.firstOrNull { it.code == speaker.group }

    fun isVoiceAvailable(engine: EngineInfo?): Boolean =
        engine?.enabled == true && inspectDriver(engine).unavailableReason == null

    fun availableSpeakers(runtime: RuntimeSnapshot): List<Speaker> =
        runtime.speakers.filter { isVoiceAvailable(runtime.chunk(it, "").engine) }

    enum class RoleBindingStatus { UNBOUND, MISSING_VOICE, ENGINE_DISABLED, DRIVER_UNAVAILABLE, AVAILABLE }

    fun roleBindingStatus(runtime: RuntimeSnapshot, role: RoleRule): RoleBindingStatus {
        val id = role.speakerId ?: return RoleBindingStatus.UNBOUND
        val speaker = runtime.speakers.firstOrNull { it.id == id } ?: return RoleBindingStatus.MISSING_VOICE
        val engine = engineFor(speaker, runtime.engines, runtime.packEngines)
        return when {
            engine?.enabled == false -> RoleBindingStatus.ENGINE_DISABLED
            !isVoiceAvailable(engine) -> RoleBindingStatus.DRIVER_UNAVAILABLE
            else -> RoleBindingStatus.AVAILABLE
        }
    }

    const val SILENT_SAMPLE_RATE = 24000

    fun silentPcm16(): ByteArray = ByteArray(SILENT_SAMPLE_RATE / 100 * 2)

    @Volatile
    private var appContext: Context? = null

    fun init(context: Context) {
        if (appContext == null) {
            appContext = context.applicationContext
        }
    }

    fun resolveCacheDir(fallbackContext: Context? = null): File {
        val ctx = appContext ?: fallbackContext?.applicationContext
            ?: error("TtsRuntimeHub 尚未初始化 Context")
        return ctx.cacheDir
    }

    fun resolveFilesDir(fallbackContext: Context? = null): File {
        val ctx = appContext ?: fallbackContext?.applicationContext
            ?: error("TtsRuntimeHub 尚未初始化 Context")
        return ctx.filesDir
    }

    private data class SnapshotProvider(
        val current: () -> RuntimeSnapshot?,
        val load: suspend () -> RuntimeSnapshot
    )

    @Volatile
    private var snapshotProvider: SnapshotProvider? = null

    internal fun bindSnapshots(current: () -> RuntimeSnapshot?, load: suspend () -> RuntimeSnapshot) {
        snapshotProvider = SnapshotProvider(current, load)
    }

    fun currentRuntimeSnapshot(): RuntimeSnapshot? = snapshotProvider?.current?.invoke()

    fun resolveRuntimeSnapshot(): RuntimeSnapshot {
        val provider = checkNotNull(snapshotProvider) { "TtsRuntimeHub 尚未绑定配置" }
        return provider.current() ?: run {
            check(Looper.myLooper() != Looper.getMainLooper()) { "冷启动快照须从后台线程读取" }
            runBlocking { provider.load() }
        }
    }

    fun availableLocaleTags(runtime: RuntimeSnapshot): List<String> =
        availableSpeakers(runtime).map { it.locale }.distinct()

    fun enabledEngineCodes(engines: List<EngineInfo>): Set<String> {
        return engines.filter { it.enabled }.mapTo(HashSet()) { it.code }
    }

    fun previewRehearsal(runtime: RuntimeSnapshot, text: String, checkCancelled: () -> Unit = {}): List<RehearsalLine> =
        preparePlayback(runtime.copy(settings = runtime.settings.copy(dialogueSplitEnabled = true)), text.take(4000), null, null, null, null,
            checkCancelled, RoleRouter.Session()).lines

    fun buildRehearsalPlan(runtime: RuntimeSnapshot, text: String, checkCancelled: () -> Unit = {}): PlaybackPlan =
        rehearsalPlaybackPlan(runtime, previewRehearsal(runtime, text, checkCancelled))

    fun rehearsalPlaybackPlan(runtime: RuntimeSnapshot, preview: List<RehearsalLine>): PlaybackPlan =
        PlaybackPlan(preview.map { it.chunk ?: throw NoVoiceException() }, runtime.silenceTrimEnabled)

    internal fun buildRoutedPlaybackPlan(
        runtime: RuntimeSnapshot,
        rawText: String,
        explicitVoice: String?,
        speedOverride: Float? = null,
        pitchOverride: Float? = null,
        volumeOverride: Float? = null,
        checkCancelled: () -> Unit = {},
        strictExplicitVoice: Boolean = false,
        session: RoleRouter.Session,
        onRoleDiscovery: ((profileId: String, text: String) -> Unit)? = null
    ): RoutedPlayback {
        checkCancelled()
        val queryVoice = explicitVoice?.trim().orEmpty()
        val matchedExplicit = when {
            strictExplicitVoice && explicitVoice != null -> resolveExplicitVoice(runtime, explicitVoice)
            !runtime.localConfigPriority && queryVoice.isNotEmpty() ->
                runtime.speakers.firstOrNull { it.id == queryVoice || it.code == queryVoice || it.name == queryVoice }
            else -> null
        }
        val prepared = preparePlayback(runtime, rawText, matchedExplicit, speedOverride, pitchOverride, volumeOverride,
            checkCancelled, session)
        val chunks = prepared.lines.map { line ->
            line.chunk ?: if (matchedExplicit != null) {
                val reason = inspectDriver(runtime.chunk(matchedExplicit, "").engine).unavailableReason
                throw DriverUnavailableException("声线「${matchedExplicit.name}」不可用：$reason")
            } else throw NoVoiceException()
        }
        val discover = onRoleDiscovery != null && runtime.autoDiscoverRolesEnabled && runtime.dialogueSplitEnabled &&
            if (strictExplicitVoice) explicitVoice == null
            // Android also passes a locale-based default voice name, which is not a catalog voice.
            else queryVoice.isEmpty() || runtime.speakers.none {
                it.id == queryVoice || it.code == queryVoice || it.name == queryVoice
            }
        return RoutedPlayback(PlaybackPlan(chunks, runtime.silenceTrimEnabled)) {
            if (prepared.update?.let(session::commit) == true && discover) {
                onRoleDiscovery?.invoke(runtime.currentRoleProfileId, rawText)
            }
        }
    }

    private fun preparePlayback(
        runtime: RuntimeSnapshot, rawText: String, matchedExplicit: Speaker?, speedOverride: Float?,
        pitchOverride: Float?, volumeOverride: Float?, checkCancelled: () -> Unit, session: RoleRouter.Session
    ): PreparedPlayback {
        checkCancelled()
        if (rawText.isBlank()) return PreparedPlayback(emptyList())
        val narrator = matchedExplicit ?: runtime.narrator()
        val splitEnabled = matchedExplicit == null && runtime.dialogueSplitEnabled
        val available = if (splitEnabled) availableSpeakers(runtime).associateBy(Speaker::id) else emptyMap()
        val dialogue = available[runtime.dialogueSpeakerId]
        val routed = if (splitEnabled) RoleRouter.preview(rawText, runtime.roles, runtime.currentRoleProfileId,
            runtime.filterMonologueAndEmphasis, runtime.dialogueMemoryEnabled, session,
            revision = runtime.roleRoutingRevision) { it.speakerId in available } else null
        val segments = routed?.segments ?: listOf(RoleRouter.Routed(rawText, false))
        val update = routed?.update ?: RoleRouter.Update(session.snapshot(), RoleRouter.Memory())

        fun applyOverrides(sp: Speaker, role: RoleRule?): Speaker {
            if (runtime.localConfigPriority && role == null) return sp
            val capabilities = runtime.chunk(sp, "").engine?.let(drivers::find)?.capabilities
            val speedRange = capabilities?.playbackSpeedRange ?: 0.4f..2.5f
            val pitchRange = capabilities?.tuningPitchRange ?: 0.5f..2f
            val speed = speedOverride.takeUnless { runtime.localConfigPriority || it?.isFinite() != true }
            val volume = volumeOverride.takeUnless { runtime.localConfigPriority || it?.isFinite() != true }
            return sp.copy(
                speed = relativeTuning(sp.speed, role?.let { it.speedMultiplier * (speed ?: 1f) } ?: speed,
                    speedRange.start, speedRange.endInclusive),
                pitch = relativeTuning(sp.pitch, pitchOverride.takeUnless { runtime.localConfigPriority },
                    pitchRange.start, pitchRange.endInclusive),
                volume = relativeTuning(sp.volume, role?.let { it.volumeMultiplier * (volume ?: 1f) } ?: volume, 0.1f, 2f)
            )
        }

        val rulesByPack = mutableMapOf<String?, List<ReplaceRule>>()
        val lines = segments.flatMap { segment ->
            val role = segment.role
            val speaker = role?.speakerId?.let(available::get) ?: dialogue.takeIf { segment.dialogue } ?: narrator
            val rules = rulesByPack.getOrPut(speaker?.packId) { runtime.rulesFor(speaker) }
            val sentences = ReplaceProcessor.prepareSentences(segment.text, rules, runtime.maxSentenceLength, checkCancelled)
            if (sentences.isEmpty()) return@flatMap emptyList()
            val tuned = speaker?.takeIf { isVoiceAvailable(runtime.chunk(it, "").engine) }?.let { applyOverrides(it, role) }
            sentences.mapIndexed { sentenceIndex, text ->
                val trailingPauseMs = if (segment.turnEnded && sentenceIndex == sentences.lastIndex && role != null) {
                    role.trailingPauseMs.coerceIn(0, RoleRule.MAX_TRAILING_PAUSE_MS)
                } else 0
                val chunk = tuned?.let {
                    runtime.chunk(it, text).copy(roleName = role?.name, dialogue = segment.dialogue, trailingPauseMs = trailingPauseMs)
                }
                RehearsalLine(text, segment.dialogue, role?.name, chunk)
            }
        }
        return PreparedPlayback(lines, update)
    }

    private fun resolveExplicitVoice(runtime: RuntimeSnapshot, voice: String): Speaker {
        if (voice.isBlank()) throw ExplicitVoiceNotFoundException()
        val exact = runtime.speakers.firstOrNull { it.id == voice }
        val aliases = if (exact != null) listOf(exact)
            else runtime.speakers.filter { it.code == voice || it.name == voice }
        if (aliases.isEmpty()) throw ExplicitVoiceNotFoundException()
        val enabled = aliases.filter { runtime.chunk(it, "").engine?.enabled == true }
        if (enabled.size > 1) throw DriverUnavailableException("指定声线别名有歧义，请传入声线 ID")
        val selected = enabled.singleOrNull() ?: throw DriverUnavailableException("指定声线已停用或不可用")
        val status = inspectDriver(runtime.chunk(selected, "").engine)
        status.unavailableReason?.let { throw DriverUnavailableException("指定声线不可用：$it") }
        return selected
    }

    fun previewSentences(
        runtime: RuntimeSnapshot,
        speaker: Speaker,
        text: String,
        checkCancelled: () -> Unit = {}
    ): List<String> =
        ReplaceProcessor.prepareSentences(text, runtime.rulesFor(speaker), runtime.maxSentenceLength, checkCancelled)

    fun convertedTextSentences(text: String, maxSentenceLength: Int): List<String> =
        ReplaceProcessor.splitSentences(text, maxSentenceLength)

    private fun relativeTuning(base: Float, factor: Float?, min: Float, max: Float): Float =
        factor?.takeIf { it.isFinite() }?.let { (base * it).coerceIn(min, max) } ?: base

    fun synthesizeChunk(
        chunk: SynthesisChunk, token: DriverCancelToken, logSource: String, test: Boolean = false
    ): SynthesisAudio {
        token.throwIfCancelled()
        val (speaker, text, engine) = chunk
        check(ReplaceProcessor.hasSpeakableText(text)) { "没有可朗读的内容" }
        val unavailable = "引擎「${speaker.groupName}」未安装对应合成驱动或扩展插件"
        check(Looper.myLooper() != Looper.getMainLooper()) { "合成须从后台线程执行" }
        val definition = engine ?: throw DriverUnavailableException(unavailable)
        val driver = drivers.find(definition) ?: throw DriverUnavailableException(unavailable)
        val packRoot = appContext?.let { containedFile(it.filesDir, speaker.packDir) }
        val request = DriverRequest(speaker, definition, packRoot, text, cancelToken = token, logSource = logSource,
            roleName = chunk.roleName)
        val readiness = driver.readiness(definition, speaker)
        readiness.reason?.let { throw DriverUnavailableException(it) }
        val needsNetwork = readiness.needsNetwork
        if (needsNetwork) checkOnlineNetwork()
        val synthesize = {
            try {
                val audio = driver.synthesize(request)
                val result = if (needsNetwork || test) {
                    val pcm = PcmPipeline.decodeUpstream(resolveCacheDir(), audio, token)
                    SynthesisAudio.Pcm16(pcm.pcmBytes, pcm.sampleRate, pcm.channelCount)
                } else audio
                result.also { token.throwIfCancelled() }
            } catch (error: java.io.IOException) {
                token.throwIfCancelled()
                throw error
            }
        }
        return if (needsNetwork && !test) engineHealth.run(EngineKey(speaker.packId, definition.code), definition.name, synthesize)
        else synthesize()
    }

    private fun checkOnlineNetwork() {
        if (hasOnlineNetwork(appContext)) return

        val error = NetworkUnavailableException()
        RuntimeLog.failure("Network", "网络不可用", error)
        throw error
    }

    /**
     * 完整多角色分轨合成并封装为标准 RIFF WAV（供 HTTP /forward 等接口直接返回）
     */
    fun synthesizePlanToWav(
        context: Context?,
        plan: PlaybackPlan,
        token: DriverCancelToken,
        logSource: String = "合成"
    ): ByteArray {
        token.throwIfCancelled()
        if (plan.chunks.isEmpty()) return encodePcm16ToWav(silentPcm16(), SILENT_SAMPLE_RATE, 1)
        val cacheDir = resolveCacheDir(context)
        val pcmOut = Pcm16WavBuffer()
        var outSampleRate = 0
        for (chunk in plan.chunks) {
            val pcm = PcmPipeline.forPlayback(
                cacheDir, synthesizeChunk(chunk, token, logSource), plan.silenceTrimEnabled, token,
                targetRate = outSampleRate, mono = true, trailingPauseMs = chunk.trailingPauseMs
            )
            outSampleRate = pcm.sampleRate
            pcmOut.append(pcm.bytes)
        }
        token.throwIfCancelled()
        return pcmOut.finish(outSampleRate, 1)
    }

    fun encodePcm16ToWav(pcmData: ByteArray, sampleRate: Int, channels: Int): ByteArray =
        Pcm16WavBuffer(pcmData.size).apply { append(pcmData) }.finish(sampleRate, channels)
}
