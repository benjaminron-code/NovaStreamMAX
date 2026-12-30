package com.advancediptv.app.vod

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "vod_addons")
data class InstalledAddonEntity(
    @PrimaryKey val id: String,
    val name: String,
    val version: String,
    val manifestUrl: String,
    val description: String = "",
    val logo: String = "",
    val manifestJson: String = "",
    val enabled: Boolean = true,
    val priority: Int = 0,
    val lastError: String = "",
    val addedAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "vod_progress")
data class VodProgressEntity(
    @PrimaryKey val key: String, // "movie:<id>" or "series:<seriesId>:<episodeId>"
    val itemId: String,
    val seriesId: String = "",
    val type: String, // "movie" | "series"
    val title: String,
    val subtitle: String = "",
    val poster: String = "",
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val watched: Boolean = false,
    val lastStreamUrl: String = "",
    val updatedAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "vod_library")
data class VodLibraryEntity(
    @PrimaryKey val unifiedKey: String,
    val itemId: String,
    val type: String,
    val name: String,
    val poster: String = "",
    val year: String = "",
    val addedAt: Long = System.currentTimeMillis(),
)

@Dao
interface VodAddonDao {
    @Query("SELECT * FROM vod_addons ORDER BY priority ASC, addedAt ASC")
    fun allFlow(): Flow<List<InstalledAddonEntity>>

    @Query("SELECT * FROM vod_addons ORDER BY priority ASC, addedAt ASC")
    suspend fun all(): List<InstalledAddonEntity>

    @Query("SELECT * FROM vod_addons WHERE enabled = 1 ORDER BY priority ASC, addedAt ASC")
    suspend fun enabled(): List<InstalledAddonEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: InstalledAddonEntity)

    @Query("UPDATE vod_addons SET enabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: String, enabled: Boolean)

    @Query("UPDATE vod_addons SET priority = :priority WHERE id = :id")
    suspend fun setPriority(id: String, priority: Int)

    @Query("UPDATE vod_addons SET lastError = :error WHERE id = :id")
    suspend fun setError(id: String, error: String)

    @Query("DELETE FROM vod_addons WHERE id = :id")
    suspend fun delete(id: String)
}

@Dao
interface VodProgressDao {
    @Query("SELECT * FROM vod_progress WHERE watched = 0 AND positionMs > 10000 ORDER BY updatedAt DESC LIMIT 30")
    fun continueWatching(): Flow<List<VodProgressEntity>>

    @Query("SELECT * FROM vod_progress ORDER BY updatedAt DESC LIMIT 100")
    fun history(): Flow<List<VodProgressEntity>>

    @Query("SELECT * FROM vod_progress WHERE `key` = :key")
    suspend fun get(key: String): VodProgressEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: VodProgressEntity)

    @Query("DELETE FROM vod_progress WHERE `key` = :key")
    suspend fun delete(key: String)
}

@Dao
interface VodLibraryDao {
    @Query("SELECT * FROM vod_library ORDER BY addedAt DESC")
    fun allFlow(): Flow<List<VodLibraryEntity>>

    @Query("SELECT EXISTS(SELECT 1 FROM vod_library WHERE unifiedKey = :key)")
    suspend fun exists(key: String): Boolean

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: VodLibraryEntity)

    @Query("DELETE FROM vod_library WHERE unifiedKey = :key")
    suspend fun delete(key: String)
}

@Database(
    entities = [InstalledAddonEntity::class, VodProgressEntity::class, VodLibraryEntity::class],
    version = 1,
    exportSchema = false,
)
abstract class VodDb : RoomDatabase() {
    abstract fun addons(): VodAddonDao
    abstract fun progress(): VodProgressDao
    abstract fun library(): VodLibraryDao
}
