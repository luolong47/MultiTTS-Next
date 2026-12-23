package com.multitts.next.data.storage

import androidx.room.Dao
import androidx.room.ColumnInfo
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Upsert

@Entity(tableName = "voice_packs")
internal data class VoicePackRow(
    @PrimaryKey val packId: String,
    val name: String,
    val source: String,
    val format: String,
    val packDir: String,
    val importedAt: Long,
    val version: String,
    val note: String,
    val extraJson: String,
    @ColumnInfo(defaultValue = "0") val sortOrder: Int
)

@Entity(tableName = "engines")
internal data class EngineRow(@PrimaryKey val code: String, val enabled: Boolean)

@Entity(
    tableName = "pack_engines",
    primaryKeys = ["packId", "engineCode"],
    foreignKeys = [
        ForeignKey(VoicePackRow::class, ["packId"], ["packId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(EngineRow::class, ["code"], ["engineCode"], onDelete = ForeignKey.CASCADE)
    ],
    indices = [Index("engineCode")]
)
internal data class PackEngineRow(
    val packId: String,
    val engineCode: String,
    val name: String,
    val kind: String,
    val note: String,
    val configJson: String
)

@Entity(
    tableName = "speakers",
    foreignKeys = [ForeignKey(
        PackEngineRow::class, ["packId", "engineCode"], ["packId", "engineCode"],
        onDelete = ForeignKey.CASCADE
    )],
    indices = [Index(value = ["packId", "engineCode"]), Index("engineCode")]
)
internal data class SpeakerRow(
    @PrimaryKey val id: String,
    val packId: String,
    val engineCode: String,
    val code: String,
    val name: String,
    val groupName: String,
    val description: String,
    val gender: Int,
    val locale: String,
    val sampleRate: Int,
    val isOnline: Boolean,
    val speed: Float,
    val pitch: Float,
    val volume: Float,
    val avatar: String,
    val resourceDir: String,
    val avatarPath: String,
    val position: Int,
    val extraJson: String
)

@Entity(
    tableName = "speaker_order",
    foreignKeys = [ForeignKey(SpeakerRow::class, ["id"], ["speakerId"], onDelete = ForeignKey.CASCADE)]
)
internal data class SpeakerOrderRow(@PrimaryKey val speakerId: String, val pinned: Boolean, val position: Int)

@Entity(tableName = "role_profiles", indices = [Index(value = ["name"], unique = true)])
internal data class RoleProfileRow(@PrimaryKey val id: String, val name: String)

@Entity(
    tableName = "role_rules",
    foreignKeys = [ForeignKey(RoleProfileRow::class, ["id"], ["profileId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("profileId"), Index("poolId")]
)
internal data class RoleRuleRow(
    @PrimaryKey val id: String,
    val name: String,
    val profileId: String,
    val aliases: String,
    val gender: String,
    val speakerId: String?,
    val poolId: String?,
    val enabled: Boolean,
    val speedMultiplier: Float,
    val volumeMultiplier: Float,
    val position: Int,
    val speakerLabel: String,
    @ColumnInfo(defaultValue = "0") val trailingPauseMs: Int = 0
)

@Entity(tableName = "voice_pool_groups")
internal data class VoicePoolRow(@PrimaryKey val id: String, val name: String, val genderHint: String, val position: Int)

@Entity(
    tableName = "voice_pool_members",
    primaryKeys = ["poolId", "position"],
    foreignKeys = [
        ForeignKey(VoicePoolRow::class, ["id"], ["poolId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(SpeakerRow::class, ["id"], ["speakerId"], onDelete = ForeignKey.CASCADE)
    ],
    indices = [Index("speakerId")]
)
internal data class VoicePoolMemberRow(
    val poolId: String, val position: Int, val speakerId: String, val previewName: String,
    @ColumnInfo(defaultValue = "1") val enabled: Boolean = true
)

@Entity(tableName = "replace_groups", indices = [Index(value = ["name"], unique = true)])
internal data class ReplaceGroupRow(
    @PrimaryKey val id: String,
    val name: String,
    val enabled: Boolean,
    val collapsed: Boolean,
    val position: Long
)

@Entity(
    tableName = "replace_rules",
    foreignKeys = [
        ForeignKey(VoicePackRow::class, ["packId"], ["packId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(ReplaceGroupRow::class, ["id"], ["groupId"])
    ],
    indices = [Index("packId"), Index("groupId")]
)
internal data class ReplaceRuleRow(
    @PrimaryKey val id: String, val name: String, val pattern: String, val replacement: String,
    val isRegex: Boolean, val enabled: Boolean, val groupId: String, val position: Long, val packId: String?
)

@Dao
internal interface VoiceDao {
    @Query("SELECT * FROM voice_packs ORDER BY sortOrder, importedAt, packId")
    suspend fun packs(): List<VoicePackRow>

    @Query("UPDATE voice_packs SET name = :name WHERE packId = :id")
    suspend fun renamePack(id: String, name: String)

    @Query("UPDATE voice_packs SET sortOrder = :position WHERE packId = :id")
    suspend fun updatePackOrder(id: String, position: Int)

    @Query("SELECT * FROM engines ORDER BY rowid")
    suspend fun engines(): List<EngineRow>

    @Query("SELECT * FROM pack_engines ORDER BY rowid")
    suspend fun packEngines(): List<PackEngineRow>

    @Query("SELECT * FROM speakers ORDER BY position, id")
    suspend fun speakers(): List<SpeakerRow>

    @Query("SELECT * FROM speakers WHERE packId = :packId")
    suspend fun speakersForPack(packId: String): List<SpeakerRow>

    @Query("SELECT * FROM speaker_order ORDER BY position, speakerId")
    suspend fun speakerOrder(): List<SpeakerOrderRow>

    @Query("SELECT * FROM role_rules ORDER BY position, id")
    suspend fun roles(): List<RoleRuleRow>

    @Query("SELECT * FROM role_profiles ORDER BY id != 'global', name, id")
    suspend fun roleProfiles(): List<RoleProfileRow>

    @Upsert
    suspend fun saveRoleProfile(profile: RoleProfileRow)

    @Query("DELETE FROM role_profiles WHERE id = :id AND id != 'global'")
    suspend fun deleteRoleProfile(id: String)

    @Upsert
    suspend fun saveRole(role: RoleRuleRow)

    @Query("DELETE FROM role_rules WHERE id = :id")
    suspend fun deleteRole(id: String)

    @Upsert
    suspend fun savePool(pool: VoicePoolRow)

    @Query("DELETE FROM voice_pool_members WHERE poolId = :poolId")
    suspend fun clearPoolMembers(poolId: String)

    @Query("SELECT * FROM voice_pool_groups ORDER BY position, id")
    suspend fun pools(): List<VoicePoolRow>

    @Query("SELECT * FROM voice_pool_members ORDER BY position")
    suspend fun poolMembers(): List<VoicePoolMemberRow>

    @Query("SELECT * FROM replace_rules ORDER BY position ASC, id")
    suspend fun replaces(): List<ReplaceRuleRow>

    @Query("SELECT * FROM replace_rules WHERE packId = :packId ORDER BY position ASC, id")
    suspend fun replacesForPack(packId: String): List<ReplaceRuleRow>

    @Query("SELECT * FROM replace_rules WHERE id = :id")
    suspend fun replaceRule(id: String): ReplaceRuleRow?

    @Query("SELECT * FROM replace_groups ORDER BY position ASC, id")
    suspend fun replaceGroups(): List<ReplaceGroupRow>

    @Query("SELECT * FROM replace_groups WHERE id = :id")
    suspend fun replaceGroup(id: String): ReplaceGroupRow?

    @Query("SELECT * FROM replace_groups WHERE name = :name")
    suspend fun replaceGroupByName(name: String): ReplaceGroupRow?

    @Query("SELECT COALESCE(MAX(position), -1) + 1 FROM replace_groups")
    suspend fun nextReplaceGroupPosition(): Long

    @Insert
    suspend fun insertReplaceGroup(group: ReplaceGroupRow)

    @Query("UPDATE replace_groups SET name = :name, enabled = :enabled, collapsed = :collapsed WHERE id = :id")
    suspend fun updateReplaceGroup(id: String, name: String, enabled: Boolean, collapsed: Boolean)

    @Query("UPDATE replace_groups SET enabled = NOT enabled WHERE id = :id")
    suspend fun toggleReplaceGroup(id: String)

    @Query("UPDATE replace_groups SET collapsed = NOT collapsed WHERE id = :id")
    suspend fun toggleReplaceGroupCollapsed(id: String)

    @Query("SELECT COUNT(*) FROM replace_rules WHERE groupId = :id")
    suspend fun replaceGroupRuleCount(id: String): Int

    @Query("UPDATE replace_rules SET groupId = :toId WHERE groupId = :fromId")
    suspend fun moveReplaceGroupRules(fromId: String, toId: String)

    @Query("DELETE FROM replace_groups WHERE id = :id")
    suspend fun deleteReplaceGroup(id: String)

    @Query("""
        UPDATE replace_rules SET name = :name, pattern = :pattern, replacement = :replacement,
            isRegex = :isRegex, groupId = :groupId WHERE id = :id
    """)
    suspend fun updateReplace(id: String, name: String, pattern: String, replacement: String, isRegex: Boolean, groupId: String)

    @Query("""
        UPDATE replace_rules SET name = :name, replacement = :replacement, enabled = :enabled
        WHERE id = :id AND packId IS NULL
    """)
    suspend fun overwriteImportedReplace(id: String, name: String, replacement: String, enabled: Boolean)

    @Query("SELECT COALESCE(MAX(position), -1) + 1 FROM speakers")
    suspend fun nextSpeakerPosition(): Int

    @Query("SELECT COALESCE(MAX(position), 0) + 1 FROM replace_rules")
    suspend fun nextReplacePosition(): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertPack(pack: VoicePackRow)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertEngines(engines: List<EngineRow>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertPackEngines(engines: List<PackEngineRow>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSpeakers(speakers: List<SpeakerRow>)

    @Upsert
    suspend fun updatePack(pack: VoicePackRow)

    @Upsert
    suspend fun updatePackEngines(engines: List<PackEngineRow>)

    @Query("UPDATE pack_engines SET configJson = :configJson, note = :note WHERE packId = :packId AND engineCode = :code")
    suspend fun updateHttpEngineConfig(packId: String, code: String, configJson: String, note: String)

    @Upsert
    suspend fun updatePackSpeakers(speakers: List<SpeakerRow>)

    @Query("DELETE FROM speakers WHERE id = :id")
    suspend fun deleteSpeaker(id: String)

    @Query("DELETE FROM speakers WHERE id IN (:ids)")
    suspend fun deleteSpeakers(ids: List<String>)

    @Query("DELETE FROM pack_engines WHERE packId = :packId AND NOT EXISTS (SELECT 1 FROM speakers WHERE speakers.packId = pack_engines.packId AND speakers.engineCode = pack_engines.engineCode)")
    suspend fun deleteUnusedPackEngines(packId: String)

    @Query("DELETE FROM replace_rules WHERE packId = :packId")
    suspend fun deletePackReplaces(packId: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertRoles(roles: List<RoleRuleRow>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertPools(pools: List<VoicePoolRow>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertPoolMembers(members: List<VoicePoolMemberRow>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertReplaces(replaces: List<ReplaceRuleRow>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun setSpeakerOrder(order: SpeakerOrderRow)

    @Query("DELETE FROM speaker_order WHERE speakerId = :id")
    suspend fun deleteSpeakerOrder(id: String)

    @Query("DELETE FROM speaker_order WHERE pinned = 0")
    suspend fun clearUnpinnedOrder()

    @Query("SELECT COALESCE(MAX(position), -1) + 1 FROM speaker_order WHERE pinned = :pinned")
    suspend fun nextOrderPosition(pinned: Boolean): Int

    @Query("UPDATE engines SET enabled = NOT enabled WHERE code = :code")
    suspend fun toggleEngine(code: String)

    @Query("UPDATE speakers SET speed = :speed, pitch = :pitch, volume = :volume WHERE id = :id")
    suspend fun updateTuning(id: String, speed: Float, pitch: Float, volume: Float)

    @Query("UPDATE speakers SET extraJson = :extraJson WHERE id = :id")
    suspend fun updateSpeakerExtra(id: String, extraJson: String)

    @Query("UPDATE replace_rules SET enabled = NOT enabled WHERE id = :id")
    suspend fun toggleReplace(id: String)

    @Query("DELETE FROM replace_rules WHERE id = :id")
    suspend fun deleteReplace(id: String)

    @Query("DELETE FROM voice_packs WHERE packId = :packId")
    suspend fun deletePack(packId: String)

    @Query("DELETE FROM engines WHERE NOT EXISTS (SELECT 1 FROM speakers WHERE speakers.engineCode = engines.code)")
    suspend fun deleteEmptyEngines()

    @Query("DELETE FROM engines WHERE NOT EXISTS (SELECT 1 FROM pack_engines WHERE pack_engines.engineCode = engines.code)")
    suspend fun deleteUnreferencedEngines()

    @Query("DELETE FROM voice_pool_groups WHERE id = :poolId")
    suspend fun deletePool(poolId: String)

    @Query("UPDATE role_rules SET poolId = NULL WHERE poolId = :poolId")
    suspend fun clearRolePool(poolId: String)
}

@Database(
    entities = [
        VoicePackRow::class, EngineRow::class, PackEngineRow::class, SpeakerRow::class,
        SpeakerOrderRow::class, RoleProfileRow::class, RoleRuleRow::class, VoicePoolRow::class,
        VoicePoolMemberRow::class, ReplaceGroupRow::class, ReplaceRuleRow::class
    ],
    version = 1
)
internal abstract class VoiceDatabase : RoomDatabase() {
    abstract fun voiceDao(): VoiceDao
}
