package com.multitts.next.engine

import com.multitts.next.model.EngineKey
import com.multitts.next.model.AppSettings
import com.multitts.next.model.EngineInfo
import com.multitts.next.model.EngineKind
import com.multitts.next.model.ReplaceRule
import com.multitts.next.model.RoleProfile
import com.multitts.next.model.RoleRule
import com.multitts.next.model.Speaker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RoleRoutingTest {
    private val a = RoleRule("a", "张三", aliases = listOf("老张"), speakerId = "a")
    private val b = RoleRule("b", "李四", speakerId = "b")
    private val c = RoleRule("c", "张小", speakerId = "a")
    private val d = RoleRule("d", "张小凡", speakerId = "b")
    private val e = RoleRule("e", "C++", aliases = listOf("(小王)", "[*]?"), speakerId = "b")
    private val roster = listOf(a, b, c, d, e)

    private fun route(text: String, session: RoleRouter.Session = RoleRouter.Session(),
        now: Long = 1, profile: String = RoleProfile.GLOBAL_ID, remember: Boolean = true,
        roles: List<RoleRule> = roster, unavailable: Set<String> = emptySet(), revision: Long = 0
    ) = RoleRouter.preview(text, roles, profile, filter = true, remember, session, now, revision) {
        it.speakerId != null && it.speakerId !in unavailable
    }.also { session.commit(it.update) }.segments.filter { it.dialogue }

    @Test
    fun filtersMonologueAndShortEmphasisWithAnIndependentSwitch() {
        val text = "他暗道：“来意不明。”她心想：“不能留他！”所谓：“筑基期”。李四说道：“走吧”"
        val filtered = DialogueSplitter.split(text, true)
        assertEquals(listOf("走吧"), filtered.filter { it.second }.map { it.first })
        assertEquals(listOf("来意不明。", "不能留他！", "筑基期", "走吧"),
            DialogueSplitter.split(text, false).filter { it.second }.map { it.first })
        assertFalse(DialogueSplitter.split("祭出“青竹蜂云剑”", true).single().second)
        assertEquals("好！" to true, DialogueSplitter.split("“好！”", true).single())
        assertEquals(listOf("走吧！"), DialogueSplitter.split("他祭出“宝物”，李四说道：“走吧！”", true)
            .filter { it.second }.map { it.first })
    }

    @Test
    fun markerWinsStripsUnknownAndTreatsEveryNameLiterally() {
        assertEquals(RoleRouter.Routed("等等！", true, e, turnEnded = true), route("李四说道：“<<[*]?>>等等！”").single())
        assertEquals(RoleRouter.Routed("走吗？", true, a, turnEnded = true), route("张三问道：“<<未知>>走吗？”").single())
        assertEquals(e, route("C++说道：“来了。”").single().role)
        assertEquals(e, route("(小王)喊道：“等等！”").single().role)
        assertEquals(e, route("“<<C++>>好”").single().role)
    }

    @Test
    fun nearestSpeakerAliasLongNameAndFollowingAttribution() {
        assertEquals(b, route("张三说道，李四低声道：“好”").single().role)
        assertEquals(b, route("“好。”李四说道。").single().role)
        assertEquals(a, route("“走！”张三喝道。").single().role)
        assertEquals(b, route("“好”李四说道。").single().role)
        assertEquals(b, route("张三看着李四说道：“接着来！”").single().role)
        assertEquals(a, route("老张低声道：“小心。”").single().role)
        assertEquals(d, route("张小凡低声道：“我到了。”").single().role)
        assertEquals(b, route("“我到了。”李四说道。").single().role)
        assertEquals(d, route("张小凡转过身：“是我。”").single().role)
        assertEquals(listOf(null, a), route("“是谁？”\n张三说道：“是我。”").map { it.role })
    }

    @Test
    fun emptyClosingParagraphClearsBothKindsOfOpenQuote() {
        for ((open, close) in listOf('“' to '”', '"' to '"')) {
            val session = RoleRouter.Session()
            assertEquals(a, route("张三说道：${open}话还没说完", session).single().role)
            assertEquals(emptyList<RoleRouter.Routed>(), route(" \n$close", session))
            assertEquals(emptyList<RoleRouter.Routed>(), route("这句属于旁白。", session))
        }
    }

    @Test
    fun thirdExplicitSpeakerStartsANewPair() {
        val session = RoleRouter.Session()
        assertEquals(listOf(a, b, c, c, b, c), route(
            "张三说道：“甲。”李四说道：“乙。”张小说道：“丙。”“再次。”“<<李四>>回话。”“轮到谁？”", session
        ).map { it.role })
    }

    @Test
    fun onlyActiveSuccessfulAndCurrentPreviewsCommit() {
        val shared = RoleRouter.Session()
        fun preview(text: String, session: RoleRouter.Session = shared) = RoleRouter.preview(
            text, roster, RoleProfile.GLOBAL_ID, true, true, session, nowMillis = 1
        ) { true }
        val failed = preview("张三说道：“未输出。”")
        assertNull(preview("“下一句。”").segments.single().role)
        val cancelled = DriverCancelToken().also { it.cancel() }
        cancelled.commitIfActive { shared.commit(failed.update) }
        assertNull(preview("“下一句。”").segments.single().role)
        val earlier = preview("张三说道：“先到。”")
        val later = preview("李四说道：“先完成。”")
        DriverCancelToken().commitIfActive { shared.commit(later.update) }
        assertFalse(shared.commit(earlier.update))
        assertEquals(b, preview("“下一句。”").segments.single().role)
        assertNull(preview("“下一句。”", RoleRouter.Session()).segments.single().role)
    }

    @Test
    fun channelRegistryKeepsNamedClientsSeparateAndAnonymousRequestsIsolated() {
        val channels = RoleRouter.Sessions<String>()
        val reader = channels.forChannel("reader")
        route("张三说道：“第一句。”", reader)
        assertEquals(a, route("“第二句。”", channels.forChannel("reader")).single().role)
        assertNull(route("“另一本书。”", channels.forChannel("other")).single().role)
        route("李四说道：“独立请求。”", channels.forChannel(null))
        assertNull(route("“独立请求。”", channels.forChannel(null)).single().role)
        channels.clear()
        assertNull(route("“重启服务。”", channels.forChannel("reader")).single().role)
    }

    @Test
    fun twoSpeakerMemoryAlternatesContinuesOpenQuotesAndResets() {
        fun seeded() = RoleRouter.Session().also {
            assertEquals(a, route("张三说道：“走吗？”", it).single().role)
            assertEquals(a, route("“这边走。”", it).single().role)
            assertEquals(b, route("李四说道：“等等！”", it).single().role)
        }
        val session = seeded()
        assertEquals(listOf(a, b, a), route("“现在呢？”“好了！”“走吧。”", session).map { it.role })
        assertEquals(a, route("张三说：“还没说完", session).single().role)
        assertEquals(a, route("后面还有话。”", session).single().role)
        for (boundary in listOf("第十章 风起", "Chapter 5 The End", "***", "雨".repeat(81))) {
            assertNull(route("$boundary\n“走吧。”", seeded()).single().role)
        }
        assertNull(route("“走吧。”", seeded(), now = 60_002).single().role)
        assertNull(route("“走吧。”", seeded(), profile = "book").single().role)
        assertNull(route("“走吧。”", seeded(), revision = 1).single().role)
        assertNull(route("“走吧。”", seeded(), remember = false).single().role)
        assertEquals(listOf(a, null), route("“早！”\n第十章\n“晚！”", seeded()).map { it.role })
    }

    @Test
    fun currentProfileShadowsGlobalEvenWhenItsRoleIsUnavailable() {
        val local = a.copy(id = "local", profileId = "book", speakerId = "b")
        assertEquals(local, route("老张说道：“看来如此。”", profile = "book", roles = roster + local).single().role)
        assertNull(route("张三说道：“看来如此。”", profile = "book", roles = roster + local,
            unavailable = setOf("b")).single().role)
        assertNull(route("“<<老张>>看来如此。”", profile = "book",
            roles = roster + local.copy(enabled = false)).single().role)
    }

    @Test
    fun playbackUsesRolePackBeforeSentenceSplittingAndKeepsRehearsalIsolated() {
        val narrator = Speaker("n", "n", "旁白", group = "xfpeiyin", groupName = "讯飞", packId = "narrator")
        val first = narrator.copy(id = "a", code = "a", name = "海洋老师", packId = "role", speed = 1.25f, volume = 1.2f)
        val second = narrator.copy(id = "b", code = "b", name = "默认", packId = "default")
        val engine = EngineInfo("xfpeiyin", "讯飞", EngineKind.ONLINE_PROTOCOL, 3)
        val runtime = TtsRuntimeHub.RuntimeSnapshot(listOf(narrator, first, second), listOf(engine),
            listOf(ReplaceRule("p", "包内", "原词。跨句", "包内！\n***", position = 1, packId = "role"),
                ReplaceRule("g", "全局", "包内", "全局", position = 2)), AppSettings(narratorSpeakerId = "n", dialogueSpeakerId = "b"),
            roles = listOf(a.copy(speedMultiplier = 1.5f, volumeMultiplier = 0.5f), b))
        val session = RoleRouter.Session()
        fun read(text: String, state: TtsRuntimeHub.RuntimeSnapshot = runtime) =
            TtsRuntimeHub.buildRoutedPlaybackPlan(state, text, null, speedOverride = 1.2f, volumeOverride = 1.5f,
                session = session).also { it.commitMemory() }.plan.chunks.last()
        val hit = read("张三说道：“<<老张>>原词。跨句”")
        assertEquals("全局！", hit.text)
        assertEquals("张三", hit.roleName)
        assertEquals(2.25f, hit.speaker.speed, 0.0001f)
        assertEquals(0.9f, hit.speaker.volume, 0.0001f)
        val local = read("张三说道：“这边走。”", runtime.copy(settings = runtime.settings.copy(localConfigPriority = true)))
        assertEquals(1.875f, local.speaker.speed, 0f)
        assertEquals(0.6f, local.speaker.volume, 0f)
        assertEquals("b", TtsRuntimeHub.buildRehearsalPlan(runtime, "李四说道：“换人。”").chunks.last().speaker.id)
        assertEquals("a", read("“继续。”").speaker.id)
        val unready = runtime.copy(packEngines = mapOf(EngineKey("role", engine.code) to engine.copy(enabled = false)))
        assertEquals("b", read("“<<张三>>正是！”", unready).speaker.id)
        assertEquals("n", read("“<<张三>>正是！”", unready.copy(settings = unready.settings.copy(dialogueSpeakerId = ""))).speaker.id)
        assertNull(TtsRuntimeHub.buildPlaybackPlan(runtime, "张三说道：“走吧。”", "b",
            strictExplicitVoice = true).chunks.last().roleName)
        assertEquals("角色「张三」→ 海洋老师", DriverRequest(hit.speaker, engine, null, hit.text,
            roleName = hit.roleName).voiceLogLabel())
    }

    @Test
    fun rolePauseAppliesOnlyToTheLastSentenceOfTheMatchedDialogue() {
        val narrator = Speaker("n", "n", "旁白", group = "xfpeiyin", groupName = "讯飞")
        val voice = narrator.copy(id = "a", code = "a", name = "角色声线")
        val engine = EngineInfo("xfpeiyin", "讯飞", EngineKind.ONLINE_PROTOCOL, 2)
        val runtime = TtsRuntimeHub.RuntimeSnapshot(listOf(narrator, voice), listOf(engine), emptyList(),
            AppSettings(narratorSpeakerId = "n", dialogueSpeakerId = "a", maxSentenceLength = 32,
                dialogueMemoryEnabled = false, filterMonologueAndEmphasis = false))
        val first = "前".repeat(24) + "。"
        val last = "后".repeat(24) + "。"
        val text = "雨停了。“<<张三>>$first$last” 门开了。“走吧！”"
        for ((configured, expected) in listOf(300 to 300, 900 to 400, -50 to 0)) {
            val state = runtime.copy(roles = listOf(a.copy(trailingPauseMs = configured)))
            val chunks = TtsRuntimeHub.buildPlaybackPlan(state, text, null).chunks
            assertEquals(listOf("雨停了。", first, last, "门开了。", "走吧！"), chunks.map { it.text })
            assertEquals(listOf(0, 0, expected, 0, 0), chunks.map { it.trailingPauseMs })
            assertEquals(chunks, TtsRuntimeHub.buildRehearsalPlan(state, text).chunks)
            val explicit = TtsRuntimeHub.buildPlaybackPlan(state, text, "a", strictExplicitVoice = true)
            assertTrue(explicit.chunks.all { it.trailingPauseMs == 0 })
        }
    }

    @Test
    fun rolePauseWaitsForQuoteToCloseAcrossPlaybackRequests() {
        val voice = Speaker("a", "a", "角色声线", group = "xfpeiyin", groupName = "讯飞")
        val engine = EngineInfo("xfpeiyin", "讯飞", EngineKind.ONLINE_PROTOCOL, 1)
        val runtime = TtsRuntimeHub.RuntimeSnapshot(listOf(voice), listOf(engine), emptyList(),
            AppSettings(narratorSpeakerId = "a", dialogueSpeakerId = "a", filterMonologueAndEmphasis = false),
            roles = listOf(a.copy(trailingPauseMs = 300)))
        val session = RoleRouter.Session()
        val requests = listOf("“<<张三>>我刚到。", "还要说一件事。", "这就说完了。”")
        val chunks = requests.map { text ->
            val plan = TtsRuntimeHub.buildRoutedPlaybackPlan(runtime, text, null, session = session)
            plan.commitMemory()
            plan.plan.chunks.single()
        }
        assertEquals(listOf("张三", "张三", "张三"), chunks.map { it.roleName })
        assertEquals(listOf(0, 0, 300), chunks.map { it.trailingPauseMs })
    }

    @Test
    fun newSpeakerBeforeTheOldClosingQuoteKeepsTheirOwnPause() {
        val voice = Speaker("a", "a", "角色声线", group = "xfpeiyin", groupName = "讯飞")
        val engine = EngineInfo("xfpeiyin", "讯飞", EngineKind.ONLINE_PROTOCOL, 2)
        val runtime = TtsRuntimeHub.RuntimeSnapshot(listOf(voice, voice.copy(id = "b", code = "b")), listOf(engine),
            emptyList(), AppSettings(narratorSpeakerId = "a", dialogueSpeakerId = "a"),
            roles = listOf(a.copy(trailingPauseMs = 300), b.copy(trailingPauseMs = 100)))
        for ((open, close) in listOf('“' to '”', '「' to '」', '『' to '』', '"' to '"')) {
            val session = RoleRouter.Session()
            fun read(text: String) = TtsRuntimeHub.buildRoutedPlaybackPlan(runtime, text, null, session = session)
                .also { it.commitMemory() }.plan.chunks
            assertEquals(0, read("张三说道：${open}话还没说完").last().trailingPauseMs)
            val chunks = read("李四说道：${open}轮到我了。${close}")
            assertEquals(listOf("李四说道：", "轮到我了。"), chunks.map { it.text })
            assertEquals(listOf(null, "李四"), chunks.map { it.roleName })
            assertEquals(listOf(0, 100), chunks.map { it.trailingPauseMs })
            assertTrue(read("门外下起雨来。").none { it.dialogue })
        }
    }

    @Test
    fun openingInNarrationStillDiscardsTheOldOpenSpeaker() {
        val session = RoleRouter.Session()
        assertEquals(a, route("张三说道：“话还没说完", session).single().role)
        assertTrue(route("他拿起了所谓的‘法宝’。", session).isEmpty())
        assertTrue(route("门外下起雨来。", session).isEmpty())
    }

    @Test
    fun rehearsalShowsFallbackLinesBeforeVoicesAreConfigured() {
        val empty = TtsRuntimeHub.RuntimeSnapshot(emptyList(), emptyList(), emptyList(), AppSettings(dialogueSplitEnabled = false))
        val lines = TtsRuntimeHub.previewRehearsal(empty, "雨停了。\n“走吧！”")
        assertEquals(listOf("雨停了。", "走吧！"), lines.map { it.text })
        assertEquals(listOf(false, true), lines.map { it.dialogue })
        assertEquals(listOf(null, null), lines.map { it.chunk })
        assertThrows(TtsRuntimeHub.NoVoiceException::class.java) {
            TtsRuntimeHub.rehearsalPlaybackPlan(empty, lines)
        }
    }
}
