package com.multitts.next.engine

import com.multitts.next.model.EngineKey
import com.multitts.next.model.AppSettings
import com.multitts.next.model.ReplaceRule
import com.multitts.next.model.ReplaceGroup
import com.multitts.next.model.EngineInfo
import com.multitts.next.model.EngineKind
import com.multitts.next.model.Speaker
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PlaybackPlanTest {
    private val narrator = Speaker("a", "a", "旁白", group = "xfpeiyin", groupName = "讯飞",
        speed = 1.2f, pitch = 0.8f, volume = 1.6f, packId = "a")
    private val dialogue = narrator.copy(id = "b", code = "b", name = "对话", packId = "b", speed = 1f)
    private val engine = EngineInfo("xfpeiyin", "讯飞", EngineKind.ONLINE_PROTOCOL, 2)
    private val offline = EngineInfo("offline", "离线", EngineKind.OFFLINE_PLUGIN, 1)
    private val unsupported = narrator.copy(id = "offline", code = "offline", group = offline.code)
    private val runtime = TtsRuntimeHub.RuntimeSnapshot(
        listOf(narrator, dialogue, unsupported), listOf(engine, offline), emptyList(), AppSettings(narratorSpeakerId = "a", dialogueSpeakerId = "b")
    )

    @Test
    fun strictForwardVoiceUsesExactIdOrOneEnabledAliasEvenWithLocalPriority() {
        val shadow = dialogue.copy(id = "shadow", code = "a", name = "共享")
        val shared = narrator.copy(name = "共享")
        val state = runtime.copy(speakers = listOf(shadow, shared, dialogue), settings = runtime.settings.copy(localConfigPriority = true))
        fun plan(voice: String?, snapshot: TtsRuntimeHub.RuntimeSnapshot = state, text: String = "你好") =
            TtsRuntimeHub.buildPlaybackPlan(snapshot, text, voice, speedOverride = 2f, strictExplicitVoice = true)
        assertEquals(shared, plan("a").chunks.single().speaker)
        assertEquals(dialogue, plan("对话").chunks.single().speaker)
        assertEquals(shared, plan(null).chunks.single().speaker)
        assertThrows(TtsRuntimeHub.ExplicitVoiceNotFoundException::class.java) { plan("missing") }
        assertThrows(TtsRuntimeHub.ExplicitVoiceNotFoundException::class.java) { plan("", text = "") }
        val ambiguous = assertThrows(TtsRuntimeHub.DriverUnavailableException::class.java) { plan("共享") }
        assertEquals("指定声线别名有歧义，请传入声线 ID", ambiguous.message)
        val disabled = state.copy(packEngines = mapOf(EngineKey("a", engine.code) to engine.copy(enabled = false)))
        assertEquals(shadow, plan("共享", disabled).chunks.single().speaker)
        assertThrows(TtsRuntimeHub.DriverUnavailableException::class.java) { plan("a", disabled) }
    }

    @Test
    fun onlyEnabledVoicesWithReadyDriversAreAvailable() {
        assertEquals(listOf(narrator, dialogue), TtsRuntimeHub.availableSpeakers(runtime))
        for (unready in listOf(engine.copy(enabled = false), engine.copy(requiresLogin = true))) {
            assertEquals(emptyList<Speaker>(), TtsRuntimeHub.availableSpeakers(runtime.copy(engines = listOf(unready, offline))))
        }
        assertEquals(listOf(dialogue), TtsRuntimeHub.availableSpeakers(
            runtime.copy(packEngines = mapOf(EngineKey("a", engine.code) to engine.copy(enabled = false)))
        ))
    }

    @Test
    fun narratorIsRequiredWhenAbsentOrUnavailableEvenWithDialogue() {
        for (state in listOf(
            runtime.copy(settings = runtime.settings.copy(narratorSpeakerId = "", dialogueSpeakerId = "")),
            runtime.copy(settings = runtime.settings.copy(narratorSpeakerId = "")),
            runtime.copy(settings = runtime.settings.copy(narratorSpeakerId = unsupported.id)),
            runtime.copy(packEngines = mapOf(EngineKey("a", engine.code) to engine.copy(enabled = false)))
        )) {
            val error = assertThrows(TtsRuntimeHub.NoVoiceException::class.java) {
                TtsRuntimeHub.buildPlaybackPlan(state, "你好", null)
            }
            assertEquals("请先选择旁白声线", error.message)
        }
    }

    @Test
    fun unreadableTextProducesTenMillisecondsOfSilenceWithoutAnAvailableVoice() {
        val noNarrator = runtime.copy(settings = runtime.settings.copy(narratorSpeakerId = ""))
        val disabled = runtime.copy(engines = listOf(engine.copy(enabled = false)))
        for ((state, text, explicit) in listOf(
            Triple(noNarrator, "------", null),
            Triple(noNarrator, "\t\n\u0001\u3000", null),
            Triple(disabled, "……『！？』", null),
            Triple(disabled, "------", "a"),
            Triple(noNarrator.copy(replaces = listOf(ReplaceRule("global", "消音", "消音", ""))), "消音！", null),
            Triple(disabled.copy(replaces = listOf(ReplaceRule("pack", "消音", "消音", "", packId = "a"))), "消音！", null)
        )) {
            val plan = TtsRuntimeHub.buildPlaybackPlan(state, text, explicit)
            assertEquals(emptyList<TtsRuntimeHub.SynthesisChunk>(), plan.chunks)
            val wave = TtsRuntimeHub.synthesizePlanToWav(null, plan, DriverCancelToken())
            assertEquals(524, wave.size)
            assertArrayEquals(ByteArray(480), wave.copyOfRange(44, wave.size))
        }
    }

    @Test
    fun missingOrUnreadyDialogueFollowsNarratorAndExplicitVoiceCanStandAlone() {
        for (id in listOf("", unsupported.id)) {
            val plan = TtsRuntimeHub.buildPlaybackPlan(runtime.copy(settings = runtime.settings.copy(dialogueSpeakerId = id, filterMonologueAndEmphasis = false)), "你好。『再见』", null)
            assertEquals(listOf("a", "a"), plan.chunks.map { it.speaker.id })
        }
        val noNarrator = runtime.copy(settings = runtime.settings.copy(narratorSpeakerId = ""))
        assertEquals("b", TtsRuntimeHub.buildPlaybackPlan(noNarrator, "你好", "b").chunks.single().speaker.id)
        assertThrows(TtsRuntimeHub.DriverUnavailableException::class.java) {
            TtsRuntimeHub.buildPlaybackPlan(noNarrator, "你好", unsupported.id)
        }
    }

    @Test
    fun multipliesExternalFactorsAndClampsTheResult() {
        val voice = TtsRuntimeHub.buildPlaybackPlan(runtime, "你好", null, 1.25f, 1f, null)
            .chunks.single().speaker
        assertEquals(1.5f, voice.speed, 0.0001f)
        assertEquals(0.8f, voice.pitch, 0.0001f)
        assertEquals(1.6f, voice.volume, 0.0001f)
        val limited = TtsRuntimeHub.buildPlaybackPlan(runtime, "你好", null, 9f, 0.1f, 4f)
            .chunks.single().speaker
        assertEquals(5f, limited.speed, 0f)
        assertEquals(0.5f, limited.pitch, 0f)
        assertEquals(2f, limited.volume, 0f)
    }

    @Test
    fun edgeAndMicrosoftExternalPitchUsesTheTuningRange() {
        for (code in listOf("edgetts", "mstrans")) {
            val definition = engine.copy(code = code)
            val voice = narrator.copy(group = code, pitch = 1.2f)
            val state = runtime.copy(speakers = listOf(voice), engines = listOf(definition))
            assertEquals(0.5f..1.5f, TtsRuntimeHub.inspectDriver(definition).tuningPitchRange)
            val plan = TtsRuntimeHub.buildPlaybackPlan(state, "你好", null, pitchOverride = 2f)
            assertEquals(1.5f, plan.chunks.single().speaker.pitch, 0f)
        }
    }

    @Test
    fun localPriorityKeepsSelectedVoiceAndTuning() {
        val local = runtime.copy(settings = runtime.settings.copy(localConfigPriority = true))
        assertEquals(narrator, TtsRuntimeHub.buildPlaybackPlan(local, "你好", "b", 2f, 2f, 2f)
            .chunks.single().speaker)
        assertEquals(dialogue, TtsRuntimeHub.buildPlaybackPlan(runtime, "你好", "b")
            .chunks.single().speaker)
    }

    @Test
    fun externalRateMultipliesEachVoiceUntilItsPlaybackLimit() {
        val fastNarrator = narrator.copy(speed = 2.5f)
        val state = runtime.copy(speakers = listOf(fastNarrator, dialogue))
        fun speeds(localPriority: Boolean) = TtsRuntimeHub.buildPlaybackPlan(
            state.copy(settings = state.settings.copy(localConfigPriority = localPriority, filterMonologueAndEmphasis = false)), "你好。『再见』", null, 1.2f
        ).chunks.map { it.speaker.speed }
        assertEquals(listOf(3f, 1.2f), speeds(false))
        assertEquals(listOf(2.5f, 1f), speeds(true))
    }

    @Test
    fun packRulesStayWithTheVoiceAndEnabledCustomRulesWin() {
        val packRule = ReplaceRule("a:replace:0", "随包发音", "重", "虫", packId = "a")
        val custom = ReplaceRule("custom", "自定义发音", "重", "众")
        fun read(voice: String, vararg rules: ReplaceRule) = TtsRuntimeHub.buildPlaybackPlan(
            runtime.copy(replaces = rules.toList()), "重", voice
        ).chunks.single().text

        assertEquals("虫", read("a", packRule))
        assertEquals("重", read("b", packRule))
        assertEquals("众", read("a", packRule, custom))
        assertEquals("众", read("b", packRule, custom))
        assertEquals("虫", read("a", packRule, custom.copy(enabled = false)))
        val chunks = TtsRuntimeHub.buildPlaybackPlan(runtime.copy(replaces = listOf(packRule), settings = runtime.settings.copy(filterMonologueAndEmphasis = false)),
            "重。『重重』", null).chunks
        assertEquals(listOf("虫。" to "a", "重重" to "b"), chunks.map { it.text to it.speaker.id })
    }

    @Test
    fun groupSwitchAndPositivePositionsApplyToBothPlaybackAndPreview() {
        val group = ReplaceGroup("g", "测试")
        val rules = listOf(
            ReplaceRule("last", "接着改后缀", "B", "C", position = 3),
            ReplaceRule("regex", "同词正则", "A", "D", isRegex = true, position = 2, packId = "a"),
            ReplaceRule("first", "先加后缀", "A", "AB", groupId = group.id, position = 1)
        )
        val on = runtime.copy(replaces = rules, replaceGroups = listOf(group))
        val off = on.copy(replaceGroups = listOf(group.copy(enabled = false)))
        for ((state, text) in listOf(on to "DC", off to "D")) {
            assertEquals(text, TtsRuntimeHub.buildPlaybackPlan(state, "A", "a").chunks.single().text)
            assertEquals(listOf(text), TtsRuntimeHub.previewSentences(state, narrator, "A"))
        }
        assertEquals("AC", TtsRuntimeHub.buildPlaybackPlan(on, "A", "b").chunks.single().text)
    }

    @Test
    fun combinationPlaybackUsesAlreadyConvertedTextOnce() {
        val rule = ReplaceRule("repeat", "加后缀", "A", "AB")
        val state = runtime.copy(replaces = listOf(rule))
        val converted = ReplaceProcessor.combinedText("A", state.rulesFor(narrator)).text
        assertEquals("AB", converted)
        assertEquals(listOf("AB"), TtsRuntimeHub.convertedTextSentences(converted, state.maxSentenceLength))
        assertEquals(emptyList<String>(), TtsRuntimeHub.convertedTextSentences("……", state.maxSentenceLength))
    }

    @Test
    fun convertsSymbolsAndPatternsCrossingSentenceBoundariesBeforeSplit() {
        val rules = listOf(
            ReplaceRule("symbols", "省略", "***", "此处省略"),
            ReplaceRule("boundary", "跨切句", "词，尾。下一", "已转换")
        )
        val state = runtime.copy(replaces = rules, settings = runtime.settings.copy(maxSentenceLength = 32))
        for ((source, replacements, rule) in listOf(
            Triple("***", "此处省略", rules[0]),
            Triple("长".repeat(30) + "词，尾。下一段", "长".repeat(30) + "已转换段", rules[1])
        )) {
            assertEquals(replacements, ReplaceProcessor.preview(source, rule.pattern, rule.replacement, false).text)
            val converted = ReplaceProcessor.combinedText(source, state.rulesFor(narrator)).text
            assertEquals(replacements, converted)
            val preview = TtsRuntimeHub.convertedTextSentences(converted, state.maxSentenceLength)
            assertEquals(preview, TtsRuntimeHub.buildPlaybackPlan(state, source, "a").chunks.map { it.text })
            assertEquals(preview, TtsRuntimeHub.buildPlaybackPlan(state, source, null).chunks.map { it.text })
            assertEquals(preview, TtsRuntimeHub.previewSentences(state, narrator, source))
        }
    }
}
