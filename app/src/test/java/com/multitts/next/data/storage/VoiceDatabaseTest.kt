package com.multitts.next.data.storage

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import com.multitts.next.model.ReplaceRuleDraft
import com.multitts.next.engine.CloudPreset
import com.multitts.next.engine.CloudVoice
import com.multitts.next.model.RoleGender
import com.multitts.next.model.RoleProfile
import com.multitts.next.model.RoleRule
import com.multitts.next.model.VoicePoolGroup
import com.multitts.next.model.VoicePoolMember
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
class VoiceDatabaseTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Before
    fun resetStore() {
        ReflectionHelpers.setStaticField(VoiceStore::class.java, "instance", null)
    }

    @Test
    fun freshStoreCreatesVersionOneAndPersistsTheCatalog() = runBlocking(Dispatchers.IO) {
        val store = VoiceStore.get(app)
        val empty = store.snapshot()
        assertEquals(listOf(RoleProfile.GLOBAL), empty.roleProfiles)
        assertTrue(empty.packs.isEmpty() && empty.speakers.isEmpty() && empty.roles.isEmpty())
        assertTrue(empty.voicePools.isEmpty() && empty.replaces.isEmpty())

        val draft = CloudPreset.COMPAT.draft().copy(
            name = "云端引擎", baseUrl = "http://localhost/v1", model = "demo",
            voices = listOf(CloudVoice("a", "声线甲"))
        )
        store.saveCloudEngine(null, draft)
        val voice = store.snapshot().speakers.single()
        store.togglePin(voice.id)
        val book = store.saveRoleProfile("作品")
        val pool = store.saveVoicePool(VoicePoolGroup("", "男声池", "male", listOf(VoicePoolMember(voice.id))))
        store.saveRole(RoleRule("", "韩立", book.id, listOf("韩老魔"), RoleGender.MALE,
            speakerId = voice.id, poolId = pool.id, speedMultiplier = 1.25f, trailingPauseMs = 275))
        store.saveReplace(null, ReplaceRuleDraft("规则", "原词", "新词", groupName = "分组"))
        val persisted = store.snapshot()

        val room = Room.databaseBuilder(app, VoiceDatabase::class.java, "multitts.db").build()
        try {
            val sqlite = room.openHelper.readableDatabase
            assertEquals(1, sqlite.version)
            sqlite.query("PRAGMA table_info(role_rules)").use { cursor ->
                val names = buildSet {
                    while (cursor.moveToNext()) add(cursor.getString(cursor.getColumnIndexOrThrow("name")))
                }
                assertEquals(setOf("id", "name", "profileId", "aliases", "gender", "speakerId", "poolId",
                    "enabled", "speedMultiplier", "volumeMultiplier", "position", "speakerLabel", "trailingPauseMs"), names)
            }
            val dao = room.voiceDao()
            val pack = persisted.packs.single()
            assertEquals(pack, dao.packs().single().toModel(1))
            assertEquals(persisted.packEngines.values.single(), dao.packEngines().single().toModel(true, 1))
            assertEquals(voice, dao.speakers().single().toModel(pack.packDir).copy(packRevision = voice.packRevision))
            assertEquals(voice.id, dao.speakerOrder().single { it.pinned }.speakerId)
            assertEquals(persisted.roleProfiles, dao.roleProfiles().map { RoleProfile(it.id, it.name) })
            assertEquals(persisted.roles, dao.roles().map { it.toModel() })
            assertEquals(275, dao.roles().single().trailingPauseMs)
            assertEquals(pool.id, dao.pools().single().id)
            assertEquals(voice.id, dao.poolMembers().single().speakerId)
            assertEquals(persisted.replaceGroups, dao.replaceGroups().map { it.toModel() })
            assertEquals(persisted.replaces, dao.replaces().map { it.toModel() })
        } finally {
            room.close()
        }
    }

    @Test
    fun versionFiveDatabaseIsRecreatedThroughTheProductionBuilder() = runBlocking(Dispatchers.IO) {
        val file = app.getDatabasePath("multitts.db")
        val directory = checkNotNull(file.parentFile)
        check(directory.isDirectory || directory.mkdirs())
        SQLiteDatabase.openOrCreateDatabase(file, null).use { sqlite ->
            sqlite.execSQL("CREATE TABLE role_profiles (id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL)")
            sqlite.execSQL("INSERT INTO role_profiles VALUES ('old', '旧档案')")
            sqlite.version = 5
        }

        val store = VoiceStore.get(app)
        assertEquals(listOf(RoleProfile.GLOBAL), store.snapshot().roleProfiles)
        assertEquals("新档案", store.saveRoleProfile("新档案").name)
        val room = Room.databaseBuilder(app, VoiceDatabase::class.java, "multitts.db").build()
        try {
            assertEquals(1, room.openHelper.readableDatabase.version)
            assertEquals(listOf("全局通用", "新档案"), room.voiceDao().roleProfiles().map { it.name })
        } finally {
            room.close()
        }
    }
}
