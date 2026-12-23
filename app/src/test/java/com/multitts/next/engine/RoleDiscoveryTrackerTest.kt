package com.multitts.next.engine

import com.multitts.next.model.AppSettings
import com.multitts.next.data.storage.PersistedSnapshot
import com.multitts.next.model.EngineInfo
import com.multitts.next.model.EngineKind
import com.multitts.next.model.RoleProfile
import com.multitts.next.model.RoleRule
import com.multitts.next.model.Speaker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoleDiscoveryTrackerTest {
    private val book = RoleProfile("book", "作品")
    private val other = RoleProfile("other", "另一本书")

    @Test
    fun disabledByDefaultAndWhenDialogueSplittingIsOff() = withTracker { fixture ->
        assertFalse(fixture.state.value.autoDiscoverRolesEnabled)
        assertFalse(fixture.state.value.autoDiscoverAutoBind)
        assertEquals("", fixture.state.value.autoDiscoverPoolId)
        val text = padded(speech("林动", "林动"))
        fixture.offer(text)
        assertTrue(fixture.pending().isEmpty())
        fixture.state.value = fixture.state.value.copy(settings = fixture.state.value.settings.copy(autoDiscoverRolesEnabled = true, dialogueSplitEnabled = false))
        fixture.offer(text)
        assertTrue(fixture.pending().isEmpty())
        fixture.state.value = fixture.state.value.copy(settings = fixture.state.value.settings.copy(dialogueSplitEnabled = true))
        fixture.offer(text.take(399))
        assertTrue(fixture.pending().isEmpty())
    }

    @Test
    fun requiresBothThresholdsAndIgnoresOneOffSpeakers() = withTracker { fixture ->
        fixture.enable()
        fixture.offer(padded(speech("林动", "青檀"), 199))
        fixture.offer(padded(speech("林动"), 200))
        assertTrue(fixture.pending().isEmpty())
        fixture.offer("。")
        assertEquals(listOf(DiscoveredRole("林动", 2)), fixture.pending())

        fixture.now = 2_999
        fixture.offer(padded(speech("小貂", "小貂", "小貂")))
        assertEquals(listOf(DiscoveredRole("林动", 2)), fixture.pending())
        fixture.now = 3_000
        fixture.offer("。")
        assertEquals(listOf(DiscoveredRole("小貂", 3), DiscoveredRole("林动", 2)), fixture.pending())
    }

    @Test
    fun filtersKnownAndIgnoredNamesAndReconcilesProfileAndRoleEdits() = withTracker { fixture ->
        fixture.enable()
        val global = RoleRule("global-role", "岩师", aliases = listOf("岩大师"))
        val local = RoleRule("local-role", "林动", book.id, aliases = listOf("林公子"), enabled = false)
        fixture.state.value = fixture.state.value.copy(roles = listOf(local, global))
        val names = listOf("林动", "林公子", "岩师", "岩大师", "青檀", "小貂")
        val text = padded(speech(*(names + names).toTypedArray()))
        fixture.offer(text)
        assertEquals(listOf("青檀", "小貂"), fixture.pending().map(DiscoveredRole::name))

        fixture.tracker.ignore(book.id, listOf("青檀"))
        fixture.settle()
        assertEquals(listOf("小貂"), fixture.pending().map(DiscoveredRole::name))
        fixture.state.value = fixture.state.value.copy(roles = listOf(local, global.copy(aliases = listOf("岩大师", "小貂"))))
        fixture.settle()
        assertTrue(fixture.pending().isEmpty())

        fixture.state.value = fixture.state.value.copy(settings = fixture.state.value.settings.copy(currentRoleProfileId = other.id))
        fixture.offer(text, other.id)
        assertEquals(listOf("林动", "林公子", "青檀"), fixture.pending(other.id).map(DiscoveredRole::name))
        assertTrue(fixture.pending().isEmpty())
        fixture.tracker.ignore(other.id, fixture.pending(other.id).map(DiscoveredRole::name))
        fixture.settle()
        assertTrue(fixture.pending(other.id).isEmpty())

        fixture.state.value = fixture.state.value.copy(roles = listOf(global), settings = fixture.state.value.settings.copy(currentRoleProfileId = book.id))
        fixture.now = 3_000
        fixture.offer(text)
        assertEquals(setOf("林动", "林公子", "小貂"), fixture.pending().map(DiscoveredRole::name).toSet())
        fixture.state.value = fixture.state.value.copy(roleProfiles = listOf(RoleProfile.GLOBAL, other), settings = fixture.state.value.settings.copy(currentRoleProfileId = other.id))
        fixture.settle()
        assertNull(fixture.tracker.pending.value[book.id])
    }

    @Test
    fun windowsAndPendingCountsAreBoundedPerProfile() = withTracker { fixture ->
        fixture.enable()
        fixture.offer(padded(speech("林动"), 399))
        fixture.offer(padded(speech("林动"), 399), other.id)
        assertTrue(fixture.tracker.pending.value.isEmpty())
        val names = (0..34).map { "角色%02d".format(it) }
        val repeated = names.flatMap { name -> List(if (name == names.last()) 3 else 2) { name } }
        fixture.offer(speech("旧角", "旧角") + "。".repeat(4_000) + speech(*repeated.toTypedArray()))
        assertEquals(30, fixture.pending().size)
        assertEquals(DiscoveredRole(names.last(), 3), fixture.pending().first())
        assertTrue(fixture.pending().none { it.name == "旧角" })
        assertTrue(fixture.pending(other.id).isEmpty())
        fixture.offer(speech("林动"), other.id)
        assertEquals(listOf(DiscoveredRole("林动", 2)), fixture.pending(other.id))
    }

    @Test
    fun autoBindingRunsOnlyForActiveProfileAndKeepsUnboundCandidates() = withTracker { fixture ->
        fixture.enable(autoBind = true)
        val text = padded(speech("林动", "林动", "青檀", "青檀"))
        fixture.bind = { profileId, candidates ->
            assertEquals(book.id, profileId)
            assertEquals(listOf("林动", "青檀"), candidates.map(DiscoveredRole::name))
            fixture.state.value = fixture.state.value.copy(roles = listOf(RoleRule("bound", "林动", book.id)))
        }
        fixture.offer(text, other.id)
        assertEquals(2, fixture.pending(other.id).size)
        fixture.offer(text)
        assertEquals(listOf(DiscoveredRole("青檀", 2)), fixture.pending())
        assertEquals(1, fixture.bindCalls)
    }

    @Test(timeout = 5_000)
    fun fullQueueDropsOldestAndProducerReturnsBeforeConsumerRuns() = withTracker { fixture ->
        fixture.enable()
        val names = (0..9).map { "角色%02d".format(it) }
        for (name in names) fixture.tracker.offer(book.id, padded(speech(name, name)))
        assertTrue(fixture.pending().isEmpty())
        fixture.settle()
        assertEquals(listOf(DiscoveredRole(names[2], 2)), fixture.pending())
        fixture.now = 3_000
        fixture.offer("。")
        assertEquals(names.drop(2), fixture.pending().map(DiscoveredRole::name))
    }

    @Test
    fun playbackOffersOriginalTextOnlyAfterSuccessfulCommitAndInScope() {
        val narrator = Speaker("voice", "narrator", "旁白", group = "edgetts", groupName = "Edge")
        val engine = EngineInfo("edgetts", "Edge", EngineKind.ONLINE_PROTOCOL, 1)
        val runtime = TtsRuntimeHub.RuntimeSnapshot(listOf(narrator), listOf(engine), emptyList(),
            AppSettings(narratorSpeakerId = narrator.id, currentRoleProfileId = book.id, autoDiscoverRolesEnabled = true))
        val text = padded(speech("林动", "林动"))
        val offered = mutableListOf<Pair<String, String>>()
        fun plan(
            snapshot: TtsRuntimeHub.RuntimeSnapshot = runtime,
            voice: String? = null, strict: Boolean = false, session: RoleRouter.Session = RoleRouter.Session()
        ) = TtsRuntimeHub.buildRoutedPlaybackPlan(snapshot, text, voice, strictExplicitVoice = strict, session = session,
            onRoleDiscovery = { profileId, original ->
                assertEquals(profileId, session.snapshot().profileId)
                offered += profileId to original
            })

        val cancelled = DriverCancelToken().apply { cancel() }
        cancelled.commitIfActive(plan().commitMemory)
        plan(runtime.copy(settings = runtime.settings.copy(autoDiscoverRolesEnabled = false))).commitMemory()
        plan(runtime.copy(settings = runtime.settings.copy(dialogueSplitEnabled = false))).commitMemory()
        plan(voice = narrator.id).commitMemory()
        plan(runtime.copy(settings = runtime.settings.copy(localConfigPriority = true)), voice = narrator.id).commitMemory()
        plan(voice = narrator.id, strict = true).commitMemory()
        TtsRuntimeHub.buildRehearsalPlan(runtime, text)
        TtsRuntimeHub.buildPlaybackPlan(runtime, text, narrator.id)
        val success = plan(voice = "zh-CN")
        assertTrue(offered.isEmpty())
        success.commitMemory()
        success.commitMemory()
        assertEquals(listOf(book.id to text), offered)
    }

    private fun speech(vararg names: String) = names.joinToString("") { "。${it}说道：“好。”" }

    private fun padded(text: String, size: Int = 400) = text.padEnd(size, '。')

    private fun withTracker(test: suspend (Fixture) -> Unit) = runBlocking {
        val job = Job()
        try {
            test(Fixture(CoroutineScope(coroutineContext + job)))
        } finally {
            job.cancel()
        }
    }

    private inner class Fixture(scope: CoroutineScope) {
        val state = MutableStateFlow(PersistedSnapshot(roleProfiles = listOf(RoleProfile.GLOBAL, book, other),
            settings = AppSettings(currentRoleProfileId = book.id)))
        var now = 0L
        var bindCalls = 0
        var bind: (String, List<DiscoveredRole>) -> Unit = { _, _ -> }
        val tracker = RoleDiscoveryTracker(scope, state, { profileId, roles ->
            bindCalls++
            bind(profileId, roles)
        }, nowMillis = { now })

        fun enable(autoBind: Boolean = false) {
            state.value = state.value.copy(settings = state.value.settings.copy(autoDiscoverRolesEnabled = true, autoDiscoverAutoBind = autoBind))
        }

        fun pending(profileId: String = book.id) = tracker.pending.value[profileId].orEmpty()

        suspend fun offer(text: String, profileId: String = book.id) {
            tracker.offer(profileId, text)
            settle()
        }

        suspend fun settle() {
            yield()
            yield()
        }
    }
}
