package com.multitts.next.data.storage

import com.multitts.next.model.EngineKey
import com.multitts.next.engine.buildPlaybackPlan
import com.multitts.next.data.PreviewPlayer
import com.multitts.next.bindVoiceStore
import android.app.Application
import android.net.Uri
import androidx.room.Room
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import com.multitts.next.data.MultiTtsUiState
import com.multitts.next.model.ThemeMode
import com.multitts.next.data.ReplaceImportPreview
import com.multitts.next.data.ReplaceImportSections
import com.multitts.next.data.ReplaceImportSelection
import com.multitts.next.model.ReplaceRuleDraft
import com.multitts.next.data.PreviewCache
import com.multitts.next.data.RoleStudioController
import com.multitts.next.data.RoleStudioDialog
import com.multitts.next.engine.CloudPreset
import com.multitts.next.engine.CloudEngineDraft
import com.multitts.next.engine.CloudVoice
import com.multitts.next.engine.DiscoveredRole
import com.multitts.next.engine.RoleAiConfig
import com.multitts.next.engine.SynthesisAudio
import com.multitts.next.model.EngineKind
import com.multitts.next.model.RoleGender
import com.multitts.next.model.RoleProfile
import com.multitts.next.model.RoleRule
import com.multitts.next.model.VoicePoolGroup
import com.multitts.next.model.VoicePoolMember
import com.multitts.next.engine.HTTP_ENGINE_CONFIG_LIMIT_MESSAGE
import com.multitts.next.engine.HTTP_ENGINE_CONFIG_MAX_BYTES
import com.multitts.next.engine.HttpEngineDraft
import com.multitts.next.engine.RuntimeLog
import com.multitts.next.engine.TtsRuntimeHub
import com.multitts.next.service.ForwardHttpServerImpl
import java.io.File
import java.io.FilterInputStream
import java.util.concurrent.CountDownLatch
import java.io.IOException
import java.net.Socket
import java.net.URLEncoder
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class VoiceImportStorageTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val store get() = VoiceStore.get(app)

    @Before
    fun useStoreForThisApplication() {
        ReflectionHelpers.setStaticField(VoiceStore::class.java, "instance", null)
        bindVoiceStore(app, store)
    }

    @Test
    fun restartingOnboardingClearsOnlyGuideProgress() = runBlocking {
        val draft = CloudPreset.COMPAT.draft().copy(name = "Reading fixture", baseUrl = "http://localhost/v1",
            model = "demo", voices = listOf(CloudVoice("narrator", "Narrator")))
        store.saveCloudEngine(null, draft)
        val speakerId = store.snapshot().speakers.single().id
        assertTrue(store.selectNarrator(speakerId))
        store.setSetting(Setting.onboardingReadingOpened, true)
        store.setSetting(Setting.onboardingHidden, true)
        val done = store.snapshot().settings
        assertTrue(done.onboardingVoicesAdded && done.onboardingNarratorChosen && done.onboardingReadingOpened)

        store.restartOnboarding()
        val reset = store.snapshot().settings
        assertFalse(reset.onboardingHidden)
        assertFalse(reset.onboardingVoicesAdded || reset.onboardingNarratorChosen || reset.onboardingReadingOpened)
        assertEquals(speakerId, reset.narratorSpeakerId)
        assertEquals(speakerId, store.snapshot().speakers.single().id)
        assertTrue(store.selectNarrator(speakerId))
        assertTrue(store.snapshot().settings.onboardingNarratorChosen)
    }

    @Test
    fun savingRehearsalDraftKeepsPreviewReadyAndPlayable() = runBlocking {
        val draft = CloudPreset.COMPAT.draft().copy(name = "Rehearsal fixture", baseUrl = "http://localhost/v1",
            model = "demo", voices = listOf(CloudVoice("narrator", "Narrator")))
        store.saveCloudEngine(null, draft)
        assertTrue(store.selectNarrator(store.snapshot().speakers.single().id))
        val text = "演练草稿。"
        val job = Job()
        val scope = CoroutineScope(coroutineContext + job)
        val player = PreviewPlayer(
            scope, TtsRuntimeHub::currentRuntimeSnapshot, TtsRuntimeHub::resolveRuntimeSnapshot, {},
            playAudio = { _, _, _ -> }, stopAudio = {},
            synthesizePreview = { _, _ -> error("Unexpected single-voice preview") },
            synthesizeRehearsal = { _, _, _ -> SynthesisAudio.Pcm16(ByteArray(2), 16_000, 1) }
        )
        val studio = RoleStudioController(app, store, scope, {}, player)
        val writeLock = ReflectionHelpers.getField<Mutex>(store, "mutex")
        try {
            writeLock.lock()
            val invalidated = try {
                studio.openRehearsal()
                studio.editRehearsal(text)
                val ready = withTimeout(5_000) { studio.rehearsal.first { it.text == text } }
                assertTrue(ready.lines.isNotEmpty() && ready.lines.all { it.chunk != null })
                assertFalse(store.snapshot().roleRehearsalText == text)
                async(start = CoroutineStart.UNDISPATCHED) {
                    withTimeoutOrNull(1_000) { studio.rehearsal.first { it.text == null } }
                }
            } finally {
                writeLock.unlock()
            }
            withTimeout(5_000) { store.state.first { it?.roleRehearsalText == text } }
            store.setSetting(Setting.wakeLock, false)
            store.saveRoleAiConfig(RoleAiConfig("https://example.org/v1", "test", "test-key"))
            studio.toggleRehearsalPlayback()
            assertTrue(player.rehearsal.value.playing)
            assertNull(invalidated.await())
        } finally {
            player.stopRehearsal()
            job.cancelAndJoin()
        }
    }

    @Test
    fun committedCloudSavePublishesWhenDefaultPreferenceCleanupFails() = runBlocking {
        val draft = CloudPreset.COMPAT.draft().copy(name = "Cloud fixture", baseUrl = "http://localhost/v1",
            model = "demo", voices = listOf(CloudVoice("keep", "Keep"), CloudVoice("drop", "Drop")))
        store.saveCloudEngine(null, draft)
        val before = store.snapshot()
        val keep = before.speakers.single { it.code == "keep" }
        val drop = before.speakers.single { it.code == "drop" }
        assertTrue(store.selectNarrator(keep.id))
        assertTrue(store.toggleDefault(Setting.dialogue, drop.id))

        val preferences = PreferenceStore(app)
        val backing = ReflectionHelpers.getField<DataStore<Preferences>>(preferences, "store")
        var cleanupAttempts = 0
        ReflectionHelpers.setField(preferences, "store", object : DataStore<Preferences> by backing {
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
                cleanupAttempts++
                throw IOException("Fixture preference write failure")
            }
        })
        ReflectionHelpers.setField(store, "preferences\$delegate", lazyOf(preferences))
        RuntimeLog.clear()
        try {
            store.saveCloudEngine(before.packs.single().packId, draft.copy(voices = draft.voices.take(1)))

            assertEquals(1, cleanupAttempts)
            assertEquals(drop.id, backing.data.first()[Setting.dialogue])
            val database = ReflectionHelpers.getField<Lazy<VoiceDatabase>>(store, "database\$delegate").value
            assertEquals(listOf(keep.id), database.voiceDao().speakers().map { it.id })
            val after = store.snapshot()
            assertEquals(listOf(keep.id), after.speakers.map { it.id })
            assertEquals(keep.id, after.narratorSpeakerId)
            assertEquals("", after.dialogueSpeakerId)
            assertEquals(before.roleRoutingRevision + 1, after.roleRoutingRevision)
            assertTrue(RuntimeLog.state.value.any { it.tag == "VoiceStore" && it.message.contains("Fixture preference write failure") })
        } finally {
            ReflectionHelpers.setField(preferences, "store", backing)
            RuntimeLog.clear()
        }
    }

    @Test
    fun catalogMutationsInvalidateRoleRoutingRevision() = runBlocking {
        val zip = httpPack("initial", "https://example.org/initial", "initial")
        store.importZip(Uri.fromFile(zip))
        assertTrue((awaitImport() as VoiceStore.ImportState.Idle).notice.orEmpty().startsWith("已导入"))
        val initial = store.snapshot()
        val packId = initial.packs.single().packId
        val engine = initial.engines.single()
        var revision = initial.roleRoutingRevision

        store.toggleEngine(engine.code)
        assertEquals(++revision, store.snapshot().roleRoutingRevision)
        assertFalse(store.snapshot().engines.single().enabled)
        store.toggleEngine(engine.code)
        assertEquals(++revision, store.snapshot().roleRoutingRevision)
        assertTrue(store.snapshot().engines.single().enabled)

        store.saveHttpEngine(packId, engine.code, HttpEngineDraft.from(engine).copy(note = "Edited"))
        assertEquals(++revision, store.snapshot().roleRoutingRevision)

        store.importZip(Uri.fromFile(zip))
        val conflict = awaitImport() as VoiceStore.ImportState.Conflict
        store.resolveImport(conflict.info.id, true)
        assertTrue((awaitImport() as VoiceStore.ImportState.Idle).notice.orEmpty().startsWith("已导入"))
        assertEquals(++revision, store.snapshot().roleRoutingRevision)

        store.uninstall(packId)
        assertEquals(++revision, store.snapshot().roleRoutingRevision)

        val cloud = CloudPreset.COMPAT.draft().copy(name = "Cloud fixture", baseUrl = "http://localhost/v1",
            model = "demo", voices = listOf(CloudVoice("voice", "Voice")))
        store.saveCloudEngine(null, cloud)
        assertEquals(++revision, store.snapshot().roleRoutingRevision)
        store.saveCloudEngine(store.snapshot().packs.single().packId, cloud.copy(model = "updated"))
        assertEquals(revision + 1, store.snapshot().roleRoutingRevision)
    }

    @Test
    fun extractionDoesNotBlockCatalogReadsOrWritesAndCancellationRemovesStaging() = runBlocking {
        store.importZip(Uri.fromFile(httpPack("initial", "https://example.org/initial", "initial")))
        assertTrue(awaitImport() is VoiceStore.ImportState.Idle)
        val speaker = store.snapshot().speakers.single()
        val zip = httpPack("incoming", "https://example.org/incoming", "incoming")
        val readingBody = CompletableDeferred<Unit>()
        val blocked = CountDownLatch(1)
        val closed = CompletableDeferred<Unit>()
        val import = async {
            store.stageZip {
                "incoming" to object : FilterInputStream(zip.inputStream()) {
                    private var remaining = 50

                    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                        if (remaining == 0) {
                            readingBody.complete(Unit)
                            blocked.await()
                        }
                        val count = super.read(buffer, offset, minOf(length, remaining))
                        if (count > 0) remaining -= count
                        return count
                    }

                    override fun close() {
                        super.close()
                        closed.complete(Unit)
                    }
                }
            }
        }
        try {
            withTimeout(5_000) { readingBody.await() }
            assertTrue(File(app.filesDir, "packs").listFiles().orEmpty().any {
                it.name.startsWith(".staging-") && File(it, "config.yaml").exists()
            })
            withTimeout(5_000) {
                assertEquals(listOf(speaker), store.snapshot().speakers)
                store.updateTuning(speaker.id, 1.4f, 1f, 1f)
                assertTrue(store.selectNarrator(speaker.id))
                val runtime = TtsRuntimeHub.resolveRuntimeSnapshot()
                assertEquals(1.4f, runtime.narrator()!!.speed, 0f)
            }
            withTimeout(5_000) { import.cancelAndJoin() }
            assertTrue(closed.isCompleted)
            assertTrue(File(app.filesDir, "packs").listFiles().orEmpty().none { it.name.startsWith(".staging-") })
            assertEquals(listOf(speaker.packId), store.snapshot().packs.map { it.packId })
            assertEquals(speaker.id, store.snapshot().settings.narratorSpeakerId)
        } finally {
            blocked.countDown()
            import.cancelAndJoin()
        }
    }

    @Test
    fun persistsAutoStartIntentAndKeepsRoutingRevisionInMemory() = runBlocking {
        val seed = PreferenceStore(app)
        seed.set(Setting.autoStartForward, true)
        seed.set(Setting.theme, ThemeMode.DARK.name)

        ReflectionHelpers.setStaticField(VoiceStore::class.java, "instance", null)
        val migratedStore = VoiceStore.get(app)
        val initial = migratedStore.snapshot()
        val preferences = PreferenceStore(app)
        assertTrue(initial.settings.autoStartForward)
        assertEquals(ThemeMode.DARK, initial.settings.themeMode)
        assertEquals(0L, initial.roleRoutingRevision)
        assertEquals(initial.settings, initial.toRuntimeSnapshot().settings)
        val ui = MultiTtsUiState(settings = initial.settings)
        assertTrue(ui.settings.autoStartForward)
        assertFalse(ui.forwardRunning)

        val profile = migratedStore.saveRoleProfile("回归档案")
        migratedStore.selectRoleProfile(profile.id)
        assertEquals(1L, migratedStore.snapshot().roleRoutingRevision)
        migratedStore.selectRoleProfile(profile.id)
        migratedStore.setSetting(Setting.autoStartForward, false)
        assertEquals(1L, migratedStore.snapshot().roleRoutingRevision)
        assertFalse(migratedStore.snapshot().settings.autoStartForward)
        assertFalse(migratedStore.toggleSetting(Setting.dialogueMemoryEnabled, true, invalidateRouting = true))
        assertEquals(2L, migratedStore.snapshot().roleRoutingRevision)
        migratedStore.saveRole(RoleRule("", "人物", profile.id))
        assertEquals(3L, migratedStore.snapshot().roleRoutingRevision)

        ReflectionHelpers.setStaticField(VoiceStore::class.java, "instance", null)
        val restarted = VoiceStore.get(app)
        assertEquals(0L, restarted.snapshot().roleRoutingRevision)
        assertEquals(profile.id, restarted.snapshot().settings.currentRoleProfileId)
        assertEquals(listOf("人物"), restarted.snapshot().roles.map { it.name })
        restarted.deleteRoleProfile(profile.id)
        restarted.setSetting(Setting.autoStartForward, false)
        restarted.setSetting(Setting.dialogueMemoryEnabled, true)
        restarted.setSetting(Setting.filterMonologueAndEmphasis, true)
    }

    @Test
    fun defaultVoicePoolsUseAvailableVoicesAndKeepExistingPools() = runBlocking {
        val draft = CloudPreset.COMPAT.draft().copy(baseUrl = "http://127.0.0.1/v1", model = "demo")
        store.saveCloudEngine(null, draft.copy(name = "Available",
            voices = listOf(CloudVoice("female", "女声甲", 0), CloudVoice("male", "男声甲", 1))))
        store.saveCloudEngine(null, draft.copy(name = "Disabled", voices = listOf(CloudVoice("disabled", "停用男声", 1))))
        store.toggleEngine(store.snapshot().speakers.single { it.code == "disabled" }.group)

        val pools = store.createDefaultVoicePools()
        assertEquals(listOf("男声池", "女声池"), pools.map { it.name })
        val voiceNames = store.snapshot().speakers.associate { it.id to it.name }
        assertEquals(listOf(listOf("男声甲"), listOf("女声甲")), pools.map { pool ->
            pool.members.map { voiceNames.getValue(it.speakerId) }
        })
        val edited = store.saveVoicePool(pools.first().copy(members = emptyList()))
        assertTrue(store.createDefaultVoicePools().isEmpty())
        assertEquals(edited, store.snapshot().voicePools.first())
    }

    @Test
    fun savesAiConfigAndExtractedRoles() = runBlocking {
        val cloud = CloudPreset.COMPAT.draft().copy(name = "Voice fixture", baseUrl = "http://localhost/v1", model = "speech",
            voices = listOf(CloudVoice("a", "声线甲"), CloudVoice("b", "声线乙")))
        store.saveCloudEngine(null, cloud)
        val before = store.snapshot()
        val config = RoleAiConfig("http://localhost/text", "text-model", "fixture-key")
        store.saveRoleAiConfig(config)
        assertEquals(config, store.readRoleAiConfig())
        assertEquals(before.packEngines, store.snapshot().packEngines)

        val book = store.saveRoleProfile("样本档案")
        val voices = before.speakers.map { it.id }
        val pool = store.saveVoicePool(VoicePoolGroup("", "通用池", "", voices.map { VoicePoolMember(it) }))
        repeat(3) { store.saveRole(RoleRule("", "旧角色$it", book.id, speakerId = voices.first())) }
        val result = store.addExtractedRoles(book.id, listOf(
            RoleRepository.ExtractedRole("林动", aliases = listOf("动儿", "林公子")),
            RoleRepository.ExtractedRole("青檀"),
            RoleRepository.ExtractedRole("旧角色0")
        ), mapOf(RoleGender.UNKNOWN to pool.id))
        assertEquals(1, result.skipped)
        assertEquals(voices.toSet(), result.added.map { it.speakerId }.toSet())
        assertTrue(result.added.all { it.gender == RoleGender.UNKNOWN })
        assertEquals(listOf("动儿", "林公子"), store.snapshot().roles.single { it.name == "林动" }.aliases)
    }

    @Test
    fun uninstallRetainsRoleAliasesAndEmptyPoolWhileRoutingFallsBack() = runBlocking {
        assertEquals(listOf(RoleProfile.GLOBAL), store.snapshot().roleProfiles)
        val book = store.saveRoleProfile("  凡人修仙传  ")
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { store.saveRoleProfile(book.name) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { store.deleteRoleProfile(RoleProfile.GLOBAL_ID) }
        }
        store.selectRoleProfile(book.id)
        store.saveRoleRehearsalText("测".repeat(4100))
        assertEquals(4000, store.snapshot().roleRehearsalText.length)
        assertTrue(store.snapshot().dialogueMemoryEnabled)
        assertTrue(store.snapshot().filterMonologueAndEmphasis)

        store.importZip(Uri.fromFile(httpPack("role", "https://example.org/role", "role")))
        awaitImport()
        val voice = store.snapshot().speakers.single()
        val draft = CloudPreset.COMPAT.draft().copy(name = "Fallback", baseUrl = "http://127.0.0.1/v1",
            model = "demo", voices = listOf(CloudVoice("narrator", "旁白"), CloudVoice("dialogue", "对话")))
        store.saveCloudEngine(null, draft)
        val current = store.snapshot()
        val narrator = current.speakers.single { it.code == "narrator" }
        val dialogue = current.speakers.single { it.code == "dialogue" }
        store.selectNarrator(narrator.id)
        store.toggleDefault(Setting.dialogue, dialogue.id)
        val pool = store.saveVoicePool(VoicePoolGroup("", "男声池", "male", listOf(VoicePoolMember(voice.id))))
        val originalRole = store.saveRole(RoleRule("", "韩立", book.id, listOf("韩老魔"), speakerId = voice.id, poolId = pool.id))
        fun play(snapshot: PersistedSnapshot): String = TtsRuntimeHub.buildPlaybackPlan(
            snapshot.toRuntimeSnapshot(), "“<<韩老魔>>你来了。”", null
        ).chunks.single().speaker.id
        assertEquals(voice.id, play(store.snapshot()))
        store.uninstall(voice.packId)
        val after = store.snapshot()
        assertEquals(listOf(originalRole), after.roles)
        assertTrue(after.voicePools.single().members.isEmpty())
        assertEquals(TtsRuntimeHub.RoleBindingStatus.MISSING_VOICE,
            TtsRuntimeHub.roleBindingStatus(after.toRuntimeSnapshot(), originalRole))
        assertEquals(dialogue.id, play(after))
        assertEquals(narrator.id, play(after.copy(settings = after.settings.copy(dialogueSpeakerId = ""))))
        store.deleteVoicePool(pool.id)
        assertNull(store.snapshot().roles.single().poolId)
        store.deleteRoleProfile(book.id)
        assertEquals(RoleProfile.GLOBAL_ID, store.snapshot().currentRoleProfileId)
        assertTrue(store.snapshot().roles.isEmpty())
    }

    @Test
    fun oversizedCloudVoiceIsRejectedBeforeAnyDatabaseWrite() = runBlocking {
        val draft = CloudPreset.COMPAT.draft().copy(name = "Cloud fixture",
            baseUrl = "http://127.0.0.1/v1", model = "demo", voices = listOf(CloudVoice("𠀀".repeat(40), "中".repeat(40))))
        store.saveCloudEngine(null, draft)
        val before = store.snapshot()
        val packId = before.packs.single().packId
        for (badVoice in listOf(CloudVoice("𠀀".repeat(40) + "a", "合法"), CloudVoice("valid", "中".repeat(40) + "a"))) {
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { store.saveCloudEngine(packId, draft.copy(voices = listOf(badVoice))) }
            }
        }
        assertEquals(before.speakers, store.snapshot().speakers)
    }

    @Test
    fun v2ForwardReturnsClientErrorsForDisabledMissingAndAmbiguousExplicitVoices() = runBlocking {
        val draft = CloudPreset.COMPAT.draft().copy(name = "Cloud A", baseUrl = "http://127.0.0.1/v1",
            model = "demo", voices = listOf(CloudVoice("shared", "Shared")))
        store.saveCloudEngine(null, draft)
        store.saveCloudEngine(null, draft.copy(name = "Cloud B"))
        val catalog = store.snapshot()
        val first = catalog.speakers.first()
        assertTrue(store.toggleDefault(Setting.narrator, first.id))
        val server = ForwardHttpServerImpl()
        try {
            server.start(app, port = 0)
            val port = withTimeout(5_000) { server.stateFlow.first { it.running }.port }
            fun status(path: String): Int = Socket("127.0.0.1", port).use { socket ->
                socket.soTimeout = 5_000
                socket.getOutputStream().write("GET $path HTTP/1.1\r\nHost: localhost\r\n\r\n".toByteArray())
                socket.shutdownOutput()
                socket.getInputStream().bufferedReader().readLine().split(' ')[1].toInt()
            }
            assertEquals(404, status("/v2/forward?text=x&voice=missing"))
            assertEquals(404, status("/v2/forward?text=.&voice="))
            assertEquals(422, status("/v2/forward?text=x&voice=shared"))
            assertEquals(200, status("/v2/forward?text=.&voice=${first.id}"))
            store.toggleEngine(first.group)
            assertEquals(422, status("/v2/forward?text=.&voice=${first.id}"))
            assertEquals(200, status("/v2/forward?text=.&voice=shared"))
            assertEquals(200, status("/forward?text=.&voice=missing"))
        } finally {
            server.stop()
        }
    }

    @Test
    fun onlySuccessfulDefaultVoiceV2ForwardFeedsDiscovery() = runBlocking {
        val wave = TtsRuntimeHub.encodePcm16ToWav(ByteArray(480), 24_000, 1)
        val url = "base64://" + Base64.getEncoder().encodeToString(wave)
        store.importZip(Uri.fromFile(httpPack("discovery", url, "discovery")))
        awaitImport()
        val voice = store.snapshot().speakers.single()
        val book = store.saveRoleProfile("转发发现")
        store.selectRoleProfile(book.id)
        store.setSetting(Setting.wakeLock, false)
        store.setSetting(Setting.autoDiscoverRolesEnabled, true)
        val server = ForwardHttpServerImpl()
        try {
            server.start(app, port = 0)
            val port = withTimeout(5_000) { server.stateFlow.first { it.running }.port }
            fun request(name: String, path: String = "/v2/forward", voiceQuery: String = ""): Int =
                Socket("127.0.0.1", port).use { socket ->
                    socket.soTimeout = 5_000
                    val text = URLEncoder.encode(discoveryText(name, name), Charsets.UTF_8.name())
                    socket.getOutputStream().write("GET $path?text=$text$voiceQuery HTTP/1.1\r\nHost: localhost\r\n\r\n"
                        .toByteArray(Charsets.US_ASCII))
                    socket.shutdownOutput()
                    socket.getInputStream().readBytes().toString(Charsets.ISO_8859_1).substringBefore("\r\n")
                        .split(' ')[1].toInt()
                }
            assertEquals(409, request("未合成"))
            assertTrue(store.selectNarrator(voice.id))
            assertEquals(200, request("旧版", path = "/forward"))
            assertEquals(200, request("指定", voiceQuery = "&voice=${voice.id}"))
            assertEquals(404, request("空声线", voiceQuery = "&voice"))
            assertEquals(404, request("空声线", voiceQuery = "&voice="))
            store.setSetting(Setting.split, false)
            assertEquals(200, request("未分轨"))
            store.setSetting(Setting.split, true)
            assertNull(withTimeoutOrNull(200) { store.roleDiscovery.pending.first { it.isNotEmpty() } })
            assertEquals(200, request("林动"))
            val pending = withTimeout(5_000) { store.roleDiscovery.pending.first { it.isNotEmpty() } }
            assertEquals(mapOf(book.id to listOf(DiscoveredRole("林动", 2))), pending)
        } finally {
            server.stop()
        }
    }

    @Test
    fun discoveryBindsFromConfiguredOrFirstUsablePoolAndKeepsFallbackCandidates() = runBlocking {
        val cloud = CloudPreset.COMPAT.draft().copy(name = "Discovery fixture", baseUrl = "http://localhost/v1",
            model = "speech", voices = listOf(CloudVoice("a", "声线甲"), CloudVoice("b", "声线乙"), CloudVoice("c", "声线丙")))
        store.saveCloudEngine(null, cloud)
        val voices = store.snapshot().speakers.associateBy { it.code }
        fun member(code: String) = VoicePoolMember(voices.getValue(code).id)
        store.saveVoicePool(VoicePoolGroup("", "空池", "", listOf(member("c").copy(enabled = false))))
        val fallback = store.saveVoicePool(VoicePoolGroup("", "回退池", "", listOf(member("b"))))
        val selected = store.saveVoicePool(VoicePoolGroup("", "指定池", "", listOf(member("a"), member("c"))))
        val book = store.saveRoleProfile("自动入表")
        store.selectRoleProfile(book.id)
        store.setSetting(Setting.autoDiscoverRolesEnabled, true)
        store.setSetting(Setting.autoDiscoverAutoBind, true)
        store.setSetting(Setting.autoDiscoverPoolId, selected.id)
        val before = store.snapshot().roleRoutingRevision
        RuntimeLog.clear()
        try {
            store.roleDiscovery.offer(book.id, discoveryText("林动", "林动", "青檀", "青檀", "小貂", "小貂"))
            val pending = withTimeout(5_000) { store.roleDiscovery.pending.first { it[book.id]?.isNotEmpty() == true } }
            assertEquals(listOf(DiscoveredRole("小貂", 2)), pending[book.id])
            val snapshot = store.snapshot()
            assertEquals(before + 1, snapshot.roleRoutingRevision)
            assertEquals(setOf("林动", "青檀"), snapshot.roles.map { it.name }.toSet())
            assertTrue(snapshot.roles.all { it.profileId == book.id && it.poolId == selected.id })
            assertEquals(setOf(member("a").speakerId, member("c").speakerId), snapshot.roles.map { it.speakerId }.toSet())
            assertEquals(1, RuntimeLog.state.value.count { it.tag == "RoleDiscovery" })
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { store.saveRole(RoleRule("", "林动", book.id), discoveredName = "林动") }
            }

            store.deleteVoicePool(selected.id)
            val nextBook = store.saveRoleProfile("回退")
            store.selectRoleProfile(nextBook.id)
            store.roleDiscovery.offer(nextBook.id, discoveryText("岩师", "岩师"))
            val added = withTimeout(5_000) { store.state.first { state -> state?.roles?.any { it.name == "岩师" } == true } }
            assertEquals(fallback.id, added?.roles?.single { it.name == "岩师" }?.poolId)
            assertEquals(member("b").speakerId, added?.roles?.single { it.name == "岩师" }?.speakerId)

            store.deleteVoicePool(fallback.id)
            val noPoolBook = store.saveRoleProfile("无可用池")
            store.selectRoleProfile(noPoolBook.id)
            val unchanged = store.snapshot().roleRoutingRevision
            store.roleDiscovery.offer(noPoolBook.id, discoveryText("绫清竹", "绫清竹"))
            val fallbackPending = withTimeout(5_000) { store.roleDiscovery.pending.first { noPoolBook.id in it } }
            assertEquals(listOf(DiscoveredRole("绫清竹", 2)), fallbackPending[noPoolBook.id])
            assertEquals(unchanged, store.snapshot().roleRoutingRevision)
            assertTrue(store.snapshot().roles.none { it.profileId == noPoolBook.id })
        } finally {
            RuntimeLog.clear()
        }
    }

    @Test
    fun savingDiscoveryUnderEditedNameConsumesOriginalAndPreventsAutoBindingItAgain() = runBlocking {
        val cloud = CloudPreset.COMPAT.draft().copy(name = "Discovery fixture", baseUrl = "http://localhost/v1",
            model = "speech", voices = listOf(CloudVoice("a", "声线甲"), CloudVoice("b", "声线乙")))
        store.saveCloudEngine(null, cloud)
        val pool = store.saveVoicePool(VoicePoolGroup("", "可用声音池", "",
            store.snapshot().speakers.map { VoicePoolMember(it.id) }))
        val book = store.saveRoleProfile("改名确认")
        store.selectRoleProfile(book.id)
        store.setSetting(Setting.split, true)
        store.setSetting(Setting.autoDiscoverRolesEnabled, true)
        store.setSetting(Setting.autoDiscoverAutoBind, false)
        store.roleDiscovery.offer(book.id, discoveryText("林动", "林动"))
        val pending = withTimeout(5_000) { store.roleDiscovery.pending.first { book.id in it } }
        assertEquals(listOf(DiscoveredRole("林动", 2)), pending[book.id])

        val job = Job()
        try {
            val scope = CoroutineScope(coroutineContext + job)
            val studio = RoleStudioController(app, store, scope, {}, PreviewPlayer.create(app, scope) {})
            studio.confirmDiscoveredRole(book.id, "林动")
            val editor = studio.state.value.dialog as RoleStudioDialog.RoleEditor
            studio.saveRole(editor.copy(rule = editor.rule.copy(name = "林公子")))
            val saved = withTimeout(5_000) { studio.state.first { !it.busy } }
            assertNull(saved.error)
            assertNull(saved.dialog)
        } finally {
            job.cancel()
        }
        withTimeout(5_000) { store.roleDiscovery.pending.first { book.id !in it } }
        assertEquals(listOf("林公子"), store.snapshot().roles.map { it.name })

        store.setSetting(Setting.autoDiscoverPoolId, pool.id)
        store.setSetting(Setting.autoDiscoverAutoBind, true)
        delay(3_000)
        store.roleDiscovery.offer(book.id, discoveryText("林动", "林动", "岩师", "岩师"))
        val rescanned = withTimeout(5_000) { store.state.first { state -> state?.roles?.any { it.name == "岩师" } == true } }
        assertEquals(setOf("林公子", "岩师"), rescanned?.roles?.map { it.name }?.toSet())
        assertNull(store.roleDiscovery.pending.value[book.id])
    }

    private fun discoveryText(vararg speakers: String) =
        speakers.joinToString("") { "。${it}说道：“你好。”" }.padEnd(400, '。')

    @Test
    fun cloudSaveKeepsPreferencesChangedDuringTheDatabaseTransaction() = runBlocking {
        val preferences = PreferenceStore(app)
        var newDefault: String? = null
        var changedDuringSave = false
        val database = Room.databaseBuilder(app, VoiceDatabase::class.java, "multitts.db")
            .setQueryCallback(Dispatchers.Unconfined) { sql, _ ->
                val id = newDefault
                if (id != null && sql.startsWith("UPDATE `voice_packs`") && !changedDuringSave) {
                    runBlocking {
                        preferences.set(Setting.narrator, id)
                        preferences.set(Setting.silence, true)
                    }
                    changedDuringSave = true
                }
            }
            .build()
        ReflectionHelpers.setField(store, "database\$delegate", lazyOf(database))
        try {
            val draft = CloudPreset.COMPAT.draft().copy(
                name = "Cloud fixture", baseUrl = "http://127.0.0.1/v1", model = "demo",
                voices = listOf(CloudVoice("keep", "Keep"), CloudVoice("drop", "Drop"))
            )
            store.saveCloudEngine(null, draft)
            val initial = store.snapshot()
            val keep = initial.speakers.single { it.code == "keep" }
            val drop = initial.speakers.single { it.code == "drop" }
            assertTrue(store.toggleDefault(Setting.narrator, drop.id))
            assertTrue(store.toggleDefault(Setting.dialogue, drop.id))
            newDefault = keep.id

            val packId = initial.packs.single().packId
            store.saveCloudEngine(packId, draft)

            assertTrue("Expected the preference update during the pack write", changedDuringSave)
            val saved = store.snapshot()
            assertEquals(keep.id, saved.narratorSpeakerId)
            assertEquals(drop.id, saved.dialogueSpeakerId)
            assertTrue(saved.silenceTrimEnabled)

            store.saveCloudEngine(packId, draft.copy(voices = draft.voices.take(1)))
            val pruned = store.snapshot()
            assertEquals(keep.id, pruned.narratorSpeakerId)
            assertEquals("", pruned.dialogueSpeakerId)
            val settings = preferences.read()
            assertEquals(keep.id, settings[Setting.narrator])
            assertNull(settings[Setting.dialogue])
        } finally {
            database.close()
        }
    }

    @Test
    fun cloudEngineRoundTripsAndKeepsOnlyLiveBindingsAndCacheEntries() = runBlocking {
        val draft = CloudPreset.COMPAT.draft().copy(
            name = "Cloud fixture",
            baseUrl = "http://127.0.0.1:19876/v1",
            model = "demo",
            apiKeys = "fixture-key-a\nfixture-key-b",
            voices = listOf(CloudVoice("keep", "Keep"), CloudVoice("drop", "Drop", 1))
        )
        store.saveCloudEngine(null, draft)
        val created = store.snapshot()
        val pack = created.packs.single()
        assertEquals("cloud_ai", pack.source)
        assertEquals("cloud_ai", pack.format)
        val engine = created.packEngines.values.single()
        assertEquals(EngineKind.CLOUD_AI, engine.kind)
        assertEquals(draft, CloudEngineDraft.from(engine, created.speakers))
        val keep = created.speakers.first()
        val drop = created.speakers.last()
        assertTrue(store.toggleDefault(Setting.narrator, keep.id))
        assertTrue(store.toggleDefault(Setting.dialogue, drop.id))
        store.togglePin(keep.id)
        store.togglePin(drop.id)
        store.updateTuning(keep.id, 1.4f, 1f, 0.8f)
        val tuned = store.snapshot().speakers.first()
        val cache = PreviewCache()
        val oldKey = PreviewCache.Key.from(tuned, engine, listOf("测试"), false)
        cache.put(oldKey, SynthesisAudio.Pcm16(byteArrayOf(1, 2), 24000, 1))
        assertTrue(cache[oldKey] != null)

        store.toggleEngine(engine.code)
        val editedDraft = draft.copy(name = "Edited Cloud", model = "demo-new", apiKeys = "fixture-key-c",
            voices = listOf(CloudVoice("keep", "Renamed"), CloudVoice("new", "New")))
        store.saveCloudEngine(pack.packId, editedDraft)
        val edited = store.snapshot()
        assertEquals(pack.packId, edited.packs.single().packId)
        val editedEngine = edited.packEngines.values.single()
        assertFalse(editedEngine.enabled)
        assertEquals(editedDraft, CloudEngineDraft.from(editedEngine, edited.speakers))
        assertEquals(keep.id, edited.narratorSpeakerId)
        assertEquals("", edited.dialogueSpeakerId)
        assertEquals(listOf(keep.id), edited.pinnedSpeakerIds)
        assertEquals(1.4f, edited.speakers.first().speed, 0f)
        cache.retainCurrentPacks(edited.speakers.associate { it.packId to it.packRevision })
        assertNull(cache[oldKey])
        assertFalse(oldKey == PreviewCache.Key.from(edited.speakers.first(), editedEngine, listOf("测试"), false))

        val db = Room.databaseBuilder(app, VoiceDatabase::class.java, "multitts.db").build()
        try {
            assertEquals(editedEngine.configJson, db.voiceDao().packEngines().single().configJson)
            assertEquals(listOf("keep", "new"), db.voiceDao().speakers().map { row -> row.code })
        } finally {
            db.close()
        }
        store.uninstall(pack.packId)
        val deleted = store.snapshot()
        assertTrue(deleted.packs.isEmpty() && deleted.engines.isEmpty() && deleted.packEngines.isEmpty())
        assertTrue(deleted.speakers.isEmpty() && deleted.pinnedSpeakerIds.isEmpty())
        assertEquals("", deleted.narratorSpeakerId)
        assertEquals("", deleted.dialogueSpeakerId)
    }

    @Test
    fun overwriteKeepsSpeakerTuningBindingsAndPinOrderAndRefreshesPackRules() = runBlocking {
        val original = packFile(listOf("narrator", "dialogue", "unpinned", "removed"), "旧名称", "旧文本",
            """{"calm":"平静","default":"原默认"}""", "default")
        store.importZip(Uri.fromFile(original))
        val installed = awaitImport() as VoiceStore.ImportState.Idle
        assertTrue(installed.notice.orEmpty(), installed.notice.orEmpty().startsWith("已导入"))
        val initial = store.snapshot()
        val pack = initial.packs.single()
        val identities = initial.speakers.associate { it.code to it.id }
        val narrator = identities.getValue("narrator")
        val dialogue = identities.getValue("dialogue")
        val removed = identities.getValue("removed")
        store.updateTuning(narrator, 1.5f, 0.75f, 1.25f)
        store.updateTuning(dialogue, 0.75f, 1.5f, 0.5f)
        store.updateStyle(narrator, "calm")
        assertTrue(store.toggleDefault(Setting.narrator, narrator))
        assertTrue(store.toggleDefault(Setting.dialogue, dialogue))
        store.togglePin(dialogue)
        store.togglePin(removed)
        store.togglePin(narrator)
        val originalRule = initial.replaces.single()
        store.saveReplace(originalRule.id, ReplaceRuleDraft("自定义名称", "原词", "自定义文本", groupName = "手动分组"))
        store.toggleReplace(originalRule.id)
        val before = store.snapshot()
        val beforeRule = before.replaces.single()
        val tracker = TtsRuntimeHub.engineHealth
        val engine = EngineKey(pack.packId, "xfpeiyin")
        val removedEngine = EngineKey(pack.packId, "removed-engine")
        val unrelated = EngineKey("other-pack", "xfpeiyin")
        for (key in listOf(engine, removedEngine, unrelated)) repeat(3) {
            assertThrows(IOException::class.java) { tracker.run(key, "Test") { throw IOException() } }
        }

        val updated = packFile(listOf("unpinned", "narrator", "dialogue", "new"), "新名称", "新文本",
            """{"newDefault":"新默认"}""", "newDefault")
        store.importZip(Uri.fromFile(updated))
        val conflict = awaitImport() as VoiceStore.ImportState.Conflict
        assertEquals(pack.packId, conflict.info.original.packId)
        store.resolveImport(conflict.info.id, true)
        val result = awaitImport() as VoiceStore.ImportState.Idle
        assertTrue(result.notice.orEmpty(), result.notice.orEmpty().startsWith("已导入"))
        assertEquals(0L, tracker.secondsLeft(engine))
        assertEquals(0L, tracker.secondsLeft(removedEngine))
        assertTrue(tracker.secondsLeft(unrelated) > 0)
        tracker.reset(unrelated)

        val after = store.snapshot()
        assertEquals(pack.packId, after.packs.single().packId)
        assertEquals(narrator, after.narratorSpeakerId)
        assertEquals(dialogue, after.dialogueSpeakerId)
        assertEquals(listOf(dialogue, narrator), after.pinnedSpeakerIds)
        assertFalse(removed in after.speakers.map { it.id })
        for (id in listOf(narrator, dialogue)) {
            val oldVoice = before.speakers.single { it.id == id }
            val newVoice = after.speakers.single { it.id == id }
            assertEquals(oldVoice.speed, newVoice.speed, 0f)
            assertEquals(oldVoice.pitch, newVoice.pitch, 0f)
            assertEquals(oldVoice.volume, newVoice.volume, 0f)
            assertEquals(oldVoice.extendUI.single().value, newVoice.extendUI.single().value)
            assertTrue(newVoice.extendUI.single().candidates.containsKey("newDefault"))
            assertEquals("newDefault", newVoice.extendUI.single().defaultValue)
            store.updateStyle(newVoice.id, "newDefault", "style")
            val resetStyle = store.snapshot().speakers.single { it.id == newVoice.id }.extendUI.single()
            assertEquals("newDefault", resetStyle.value)
            assertEquals("newDefault", resetStyle.defaultValue)
            assertTrue(newVoice.name.startsWith("新名称"))
        }
        assertEquals(beforeRule.copy(name = "新名称", replacement = "新文本"), after.replaces.single())
        assertFalse(after.replaces.single().enabled)
    }

    @Test
    fun selectedGlobalConflictOverwritesInPlaceAndInvalidRuleIsDisabled() = runBlocking {
        store.saveReplace(null, ReplaceRuleDraft("原规则", "原词", "旧文本", groupName = "示例"))
        store.saveReplace(null, ReplaceRuleDraft("保留", "保留", "旧文", groupName = "示例"))
        store.saveReplace(null, ReplaceRuleDraft("非法覆盖", "(.)", "旧文", true))
        val initial = store.snapshot()
        assertEquals(3, initial.replaces.size)
        val replaced = initial.replaces[0]
        val skipped = initial.replaces[1]
        val invalid = initial.replaces[2]
        val preview = ReplaceImportPreview.build(listOf(
            ReplaceRuleDraft("新规则", "原词", "新文本", groupName = "示例", enabled = false),
            ReplaceRuleDraft("跳过的冲突", "保留", "新文", groupName = "示例"),
            ReplaceRuleDraft("非法覆盖", "(.)", "$9", true)
        ), initial.replaces, initial.replaceGroups)

        assertEquals(0, preview.addedCount)
        assertNull(preview.entries[0].error)
        val applied = store.importReplaces(preview, ReplaceImportSelection(emptySet(), mapOf(replaced.id to 0, invalid.id to 2)))
        assertEquals(2, applied.overwritten.size)
        assertEquals(1, applied.skippedCount)
        assertEquals(listOf(
            replaced.copy(name = "新规则", replacement = "新文本", enabled = false),
            skipped,
            invalid.copy(replacement = "$9", enabled = false)
        ), store.snapshot().replaces)
    }

    @Test
    fun selectedNewRulesArePersistedInOrderAndUnselectedGroupIsNotCreated() = runBlocking {
        val first = ReplaceRuleDraft("一", "甲", "乙", groupName = "已选分组")
        val skipped = ReplaceRuleDraft("二", "丙", "丁", groupName = "未选分组")
        val invalid = ReplaceRuleDraft("三", "[", "", isRegex = true, groupName = first.groupName)
        val before = store.snapshot()
        val preview = ReplaceImportPreview.build(listOf(first, skipped, invalid), before.replaces, before.replaceGroups)
        val selection = ReplaceImportSelection(ReplaceImportSections(preview).newEntries).toggleNew(1)
        val applied = store.importReplaces(preview, selection)
        val saved = store.snapshot()

        assertEquals(2, applied.added.size)
        assertEquals(1, applied.skippedCount)
        assertEquals(listOf(first.name, invalid.name), saved.replaces.map { it.name })
        assertEquals(listOf(true, false), saved.replaces.map { it.enabled })
        val group = saved.replaceGroups.single { it.name == first.groupName }
        assertTrue(saved.replaces.all { it.groupId == group.id })
        assertTrue(saved.replaceGroups.none { it.name == skipped.groupName })
    }

    @Test
    fun unsupportedEnabledRegexDoesNotReturnHttp500() = runBlocking {
        val imported = store.snapshot()
        assertTrue(imported.replaces.isEmpty())
        val preview = ReplaceImportPreview.build(
            listOf(ReplaceRuleDraft("屏蔽输入", "abc", ""), ReplaceRuleDraft("不支持", "\\X", "", isRegex = true)),
            imported.replaces, imported.replaceGroups
        )
        assertEquals("暂不支持该正则语法", preview.entries[1].error)
        store.importReplaces(preview, ReplaceImportSelection(ReplaceImportSections(preview).newEntries))
        // Simulate an enabled rule from an older database.
        val database = Room.databaseBuilder(app, VoiceDatabase::class.java, "multitts.db").build()
        try {
            database.voiceDao().toggleReplace(store.snapshot().replaces.single { it.name == "不支持" }.id)
        } finally {
            database.close()
        }
        store.createReplaceGroup("刷新规则", enabled = true, collapsed = false)
        RuntimeLog.clear()
        val server = ForwardHttpServerImpl()
        try {
            server.start(app, port = 0)
            val port = withTimeout(5_000) { server.stateFlow.first { it.running }.port }
            Socket("127.0.0.1", port).use { socket ->
                socket.soTimeout = 5_000
                socket.getOutputStream().write("GET /v2/forward?text=abc HTTP/1.1\r\nHost: localhost\r\n\r\n"
                    .toByteArray(Charsets.US_ASCII))
                socket.shutdownOutput()
                val response = socket.getInputStream().readBytes().toString(Charsets.ISO_8859_1)
                assertTrue(RuntimeLog.state.value.toString(), response.startsWith("HTTP/1.1 200 "))
            }
            assertTrue(RuntimeLog.state.value.any { it.message.contains("暂不支持该正则语法") })
        } finally {
            server.stop()
            RuntimeLog.clear()
        }
    }

    @Test
    fun sameCodePackVariantsKeepIndependentUrlsHeadersAndNotes() = runBlocking {
        store.importZip(Uri.fromFile(httpPack("a", "https://example.org/a", "a")))
        assertTrue((awaitImport() as VoiceStore.ImportState.Idle).notice.orEmpty().startsWith("已导入"))
        store.importZip(Uri.fromFile(httpPack("b", "https://example.org/b", "b", extraVoice = "b2")))
        val conflict = awaitImport() as VoiceStore.ImportState.Conflict
        store.resolveImport(conflict.info.id, false)
        assertTrue((awaitImport() as VoiceStore.ImportState.Idle).notice.orEmpty().startsWith("已导入"))
        val before = store.snapshot()
        val a = EngineKey(before.speakers.single { it.code == "a" }.packId, "http_test")
        val b = EngineKey(before.speakers.single { it.code == "b" }.packId, "http_test")
        val first = before.packEngines.getValue(a)
        val second = before.packEngines.getValue(b)
        assertEquals(1, first.speakerCount)
        assertEquals(2, second.speakerCount)
        assertEquals(3, before.engines.single().speakerCount)
        assertEquals("https://example.org/a", HttpEngineDraft.from(first).url)
        assertEquals("""{"X-Variant":"b"}""", HttpEngineDraft.from(second).headers)

        store.saveHttpEngine(a.packId, a.engineCode, HttpEngineDraft.from(first).copy(note = "仅更新 A"))
        val edited = store.snapshot()
        assertEquals(first.copy(note = "仅更新 A"), edited.packEngines.getValue(a))
        assertEquals(second, edited.packEngines.getValue(b))
    }

    @Test
    fun voicePackKeepsDistinctSamePatternRulesAndTheirOrder() = runBlocking {
        val disabled = "- {name: 停用, source: 原词, target: 一, activate: false}"
        val active = "- {name: 启用, source: 原词, target: 二, activate: true}"
        val file = packFile(listOf("a"), "fixture", "unused", "{}", "",
            replaces = listOf(disabled, active, active).joinToString("\n"))
        store.importZip(Uri.fromFile(file))
        assertTrue((awaitImport() as VoiceStore.ImportState.Idle).notice.orEmpty().startsWith("已导入"))
        val rules = store.snapshot().replaces
        assertEquals(listOf("一", "二"), rules.map { it.replacement })
        assertEquals(listOf(false, true), rules.map { it.enabled })
    }

    @Test
    fun oversizedHttpImportRollsBack() = runBlocking {
        store.importZip(Uri.fromFile(httpPack("large", "base64://" + "A".repeat(HTTP_ENGINE_CONFIG_MAX_BYTES), "large")))
        val rejected = awaitImport() as VoiceStore.ImportState.Idle
        assertTrue(rejected.notice.orEmpty(), rejected.notice.orEmpty().contains(HTTP_ENGINE_CONFIG_LIMIT_MESSAGE))
        assertTrue(store.snapshot().packs.isEmpty())
        assertTrue(File(app.filesDir, "packs").listFiles().orEmpty().isEmpty())
    }

    private fun httpPack(voice: String, url: String, header: String, extraVoice: String? = null): File =
        File(app.cacheDir, "$voice.zip").also { target ->
            ZipOutputStream(target.outputStream(), Charsets.UTF_8).use { zip ->
                val config = listOfNotNull(voice, extraVoice).joinToString("", prefix = "http_test:\n") {
                    "  - code: $it\n    name: $it\n"
                }
                val engines = "- code: http_test\n  name: HTTP\n  url: '$url'\n  header: {X-Variant: $header}\n"
                for ((path, value) in listOf("config.yaml" to config, "engines.yaml" to engines)) {
                    zip.putNextEntry(ZipEntry(path))
                    zip.write(value.toByteArray(Charsets.UTF_8))
                    zip.closeEntry()
                }
            }
        }

    private suspend fun awaitImport(): VoiceStore.ImportState =
        withTimeout(10_000) { store.importState.first { it !is VoiceStore.ImportState.Importing } }

    private fun packFile(codes: List<String>, name: String, replacement: String,
                         styleCandidates: String, style: String,
                         replaces: String = """- {name: $name, source: 原词, target: $replacement}"""): File {
        val config = buildString {
            appendLine("xfpeiyin:")
            for (code in codes) {
                appendLine("  - code: $code")
                appendLine("    name: $name-$code")
                appendLine("""    extendUI: [{"code":"style","name":"风格","value":"$style","candidate":$styleCandidates}]""")
            }
        }
        return File(app.cacheDir, "contract.zip").also { target ->
            ZipOutputStream(target.outputStream(), Charsets.UTF_8).use { zip ->
                for ((path, value) in listOf("config.yaml" to config, "replaces.yaml" to replaces)) {
                    zip.putNextEntry(ZipEntry(path))
                    zip.write(value.toByteArray(Charsets.UTF_8))
                    zip.closeEntry()
                }
            }
        }
    }

    @Test
    fun deleteSpeakersRemovesOnlySelectedVoicesAndCleansBindings() = runBlocking {
        val zip = httpPack("keeper", "https://example.org/keep", "keep", extraVoice = "drop")
        store.importZip(Uri.fromFile(zip))
        assertTrue(awaitImport() is VoiceStore.ImportState.Idle)
        val before = store.snapshot()
        val keep = before.speakers.single { it.code == "keeper" }
        val drop = before.speakers.single { it.code == "drop" }
        assertTrue(store.toggleDefault(Setting.narrator, keep.id))
        assertTrue(store.toggleDefault(Setting.dialogue, drop.id))
        store.togglePin(keep.id)
        store.togglePin(drop.id)
        val beforeRevision = before.roleRoutingRevision

        assertEquals(1, store.deleteSpeakers(listOf(drop.id, "missing-id")))
        val after = store.snapshot()
        assertEquals(listOf(keep.id), after.speakers.map { it.id })
        assertEquals(keep.id, after.narratorSpeakerId)
        assertEquals("", after.dialogueSpeakerId)
        assertEquals(listOf(keep.id), after.pinnedSpeakerIds)
        assertEquals(1, after.packs.single().speakerCount)
        assertEquals(beforeRevision + 1, after.roleRoutingRevision)
        assertEquals(0, store.deleteSpeakers(listOf(drop.id)))

        val db = Room.databaseBuilder(app, VoiceDatabase::class.java, "multitts.db").build()
        try {
            assertEquals(listOf(keep.id), db.voiceDao().speakers().map { it.id })
        } finally {
            db.close()
        }
    }
}
