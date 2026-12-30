package com.advancediptv.app.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow

/** Content kinds stored in the `channels` table. */
object K { const val LIVE = "LIVE"; const val MOVIE = "MOVIE"; const val SERIES = "SERIES" }

enum class SourceType { M3U, XTREAM }

/** Source as persisted. Sensitive fields (url / password) are stored encrypted with Android Keystore. */
@Entity(tableName = "sources")
data class SourceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val type: String,
    val urlEnc: String,
    val username: String = "",
    val passEnc: String = "",
    val epgUrl: String = "",
    val lastUpdated: Long = 0,
    val lastError: String = "",
    val serverTz: String = "",
    val autoRefreshHours: Int = 0,
    val userAgent: String = "",
)

/** Decrypted, in-memory representation of a source. Never logged. */
data class Source(
    val id: Long, val name: String, val type: SourceType, val url: String,
    val username: String, val password: String, val epgUrl: String,
    val lastUpdated: Long, val lastError: String, val serverTz: String,
    val autoRefreshHours: Int, val userAgent: String,
) {
    /** Normalised Xtream base URL (no trailing slash, no player_api.php). */
    val base: String get() = url.trim().substringBefore("/player_api.php").substringBefore("/get.php").trimEnd('/')
    val isFile: Boolean get() = type == SourceType.M3U && url.startsWith("file:")
    override fun toString() = "Source($id,$name,$type)" // never print credentials
}

@Entity(
    tableName = "channels",
    indices = [Index("sourceId", "kind", "groupName"), Index("name"), Index("tvgId")]
)
data class ChannelEntity(
    @PrimaryKey val uid: String,
    val sourceId: Long,
    val kind: String,
    val streamId: String,
    val name: String,
    val logo: String = "",
    val groupName: String = "",
    val url: String = "",           // M3U only; Xtream URLs are built at play time
    val tvgId: String = "",
    val tvgName: String = "",
    val tvgShift: Double = 0.0,
    val catchupType: String = "",   // "", xc, default, append, shift, flussonic, ...
    val catchupSource: String = "",
    val catchupDays: Int = 0,
    val num: Int = 0,
    val ext: String = "",           // container extension (Xtream VOD)
    val plot: String = "",
    val year: String = "",
    val genre: String = "",
    val rating: String = "",
    val seriesId: String = "",
)

data class GroupCount(val name: String, val cnt: Int)
data class FavChannel(@Embedded val ch: ChannelEntity, val favGroup: String, val sortIdx: Int)

@Entity(tableName = "favorites")
data class FavoriteEntity(@PrimaryKey val uid: String, val groupName: String = "כללי", val sortIdx: Int = 0, val addedAt: Long = 0)

@Entity(tableName = "hidden") data class HiddenEntity(@PrimaryKey val key: String)
@Entity(tableName = "locks") data class LockEntity(@PrimaryKey val key: String)

@Entity(tableName = "history")
data class HistoryEntity(
    @PrimaryKey val key: String,
    val sourceId: Long,
    val kind: String,        // LIVE, MOVIE, EPISODE, CATCHUP
    val refId: String,       // channel uid (live/movie/catchup) or episode id
    val ext: String = "",
    val title: String,
    val subtitle: String = "",
    val logo: String = "",
    val posMs: Long = 0,
    val durMs: Long = 0,
    val updated: Long = 0,
    val seriesUid: String = "",
    val catchStart: Long = 0,
    val catchEnd: Long = 0,
    val url: String = "",
)

@Entity(tableName = "epg", primaryKeys = ["chKey", "start"], indices = [Index("chKey", "start"), Index("end")])
data class EpgEntity(
    val chKey: String, val start: Long, val end: Long,
    val title: String, val descr: String = "", val hasArchive: Boolean = false,
)

@Entity(tableName = "epg_ch", indices = [Index("sourceId", "nameNorm")])
data class EpgChannelEntity(@PrimaryKey val key: String, val sourceId: Long, val id: String, val nameNorm: String)

/** Domain-level programme (times already adjusted by tvg-shift / user offset). */
data class Program(
    val start: Long, val end: Long, val title: String, val descr: String = "",
    val hasArchive: Boolean? = null, // null = unknown
)

@Dao
interface SourceDao {
    @Query("SELECT * FROM sources ORDER BY id") fun all(): Flow<List<SourceEntity>>
    @Query("SELECT * FROM sources ORDER BY id") suspend fun allNow(): List<SourceEntity>
    @Query("SELECT * FROM sources WHERE id=:id") suspend fun get(id: Long): SourceEntity?
    @Insert suspend fun insert(s: SourceEntity): Long
    @Update suspend fun update(s: SourceEntity)
    @Query("DELETE FROM sources WHERE id=:id") suspend fun delete(id: Long)
}

@Dao
interface ChannelDao {
    @Query("SELECT groupName AS name, COUNT(*) AS cnt FROM channels WHERE sourceId=:s AND kind=:k GROUP BY groupName ORDER BY MIN(num)")
    fun groups(s: Long, k: String): Flow<List<GroupCount>>
    @Query("SELECT * FROM channels WHERE sourceId=:s AND kind=:k AND (:g IS NULL OR groupName=:g) ORDER BY num")
    fun list(s: Long, k: String, g: String?): Flow<List<ChannelEntity>>
    @Query("SELECT * FROM channels WHERE uid=:uid") suspend fun get(uid: String): ChannelEntity?
    @Query("SELECT * FROM channels WHERE uid IN (:uids)") suspend fun getMany(uids: List<String>): List<ChannelEntity>
    @Query("SELECT * FROM channels WHERE sourceId=:s AND kind='LIVE' AND catchupDays<>0 ORDER BY num")
    fun catchupChannels(s: Long): Flow<List<ChannelEntity>>
    @Query("SELECT * FROM channels WHERE sourceId=:s AND name LIKE '%'||:q||'%' ORDER BY kind, num LIMIT 200")
    suspend fun search(s: Long, q: String): List<ChannelEntity>
    @Query("SELECT COUNT(*) FROM channels WHERE sourceId=:s AND kind=:k") suspend fun count(s: Long, k: String): Int
    @Query("SELECT COUNT(*) FROM channels WHERE sourceId=:s AND kind='LIVE' AND catchupDays<>0") suspend fun countCatchup(s: Long): Int
    @Query("SELECT * FROM channels WHERE sourceId=:s AND kind='LIVE' ORDER BY num LIMIT :n") suspend fun liveSample(s: Long, n: Int): List<ChannelEntity>
    @Query("SELECT * FROM channels WHERE sourceId=:s AND kind='LIVE' AND catchupDays<>0 ORDER BY num LIMIT 1") suspend fun firstCatchup(s: Long): ChannelEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertAll(list: List<ChannelEntity>)
    @Query("DELETE FROM channels WHERE sourceId=:s AND kind IN (:kinds)") suspend fun clear(s: Long, kinds: List<String>)
    @Query("DELETE FROM channels WHERE sourceId=:s") suspend fun clearSource(s: Long)
}

@Dao
interface UserDao {
    @Query("SELECT * FROM favorites") fun favorites(): Flow<List<FavoriteEntity>>
    @Query("SELECT c.*, f.groupName AS favGroup, f.sortIdx AS sortIdx FROM channels c JOIN favorites f ON c.uid=f.uid ORDER BY f.groupName, f.sortIdx")
    fun favoriteChannels(): Flow<List<FavChannel>>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putFavorite(f: FavoriteEntity)
    @Query("DELETE FROM favorites WHERE uid=:uid") suspend fun removeFavorite(uid: String)
    @Query("UPDATE favorites SET sortIdx=:idx WHERE uid=:uid") suspend fun setFavIdx(uid: String, idx: Int)
    @Query("SELECT DISTINCT groupName FROM favorites ORDER BY groupName") fun favoriteGroups(): Flow<List<String>>

    @Query("SELECT `key` FROM hidden") fun hidden(): Flow<List<String>>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun hide(h: HiddenEntity)
    @Query("DELETE FROM hidden WHERE `key`=:k") suspend fun unhide(k: String)
    @Query("SELECT `key` FROM locks") fun locks(): Flow<List<String>>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun lock(l: LockEntity)
    @Query("DELETE FROM locks WHERE `key`=:k") suspend fun unlock(k: String)

    @Query("SELECT * FROM history ORDER BY updated DESC LIMIT :n") fun recent(n: Int): Flow<List<HistoryEntity>>
    @Query("SELECT * FROM history WHERE `key`=:k") suspend fun historyOf(k: String): HistoryEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putHistory(h: HistoryEntity)
    @Query("DELETE FROM history") suspend fun clearHistory()
    @Query("DELETE FROM history WHERE `key`=:k") suspend fun deleteHistory(k: String)
}

@Dao
interface EpgDao {
    @Query("SELECT * FROM epg WHERE chKey=:k AND end>:from AND start<:to ORDER BY start")
    suspend fun range(k: String, from: Long, to: Long): List<EpgEntity>
    @Query("SELECT * FROM epg WHERE chKey IN (:ks) AND end>:from AND start<:to ORDER BY chKey, start")
    suspend fun rangeMany(ks: List<String>, from: Long, to: Long): List<EpgEntity>
    @Query("SELECT * FROM epg WHERE title LIKE '%'||:q||'%' AND chKey LIKE :prefix||'%' AND end>:from ORDER BY start LIMIT 150")
    suspend fun search(q: String, prefix: String, from: Long): List<EpgEntity>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertAll(list: List<EpgEntity>)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertChannels(list: List<EpgChannelEntity>)
    @Query("SELECT * FROM epg_ch WHERE sourceId=:s") suspend fun channels(s: Long): List<EpgChannelEntity>
    @Query("SELECT COUNT(*) FROM epg WHERE chKey LIKE :prefix||'%'") suspend fun count(prefix: String): Int
    @Query("SELECT COUNT(DISTINCT chKey) FROM epg WHERE chKey LIKE :prefix||'%'") suspend fun channelCount(prefix: String): Int
    @Query("SELECT MIN(start) FROM epg WHERE chKey LIKE :prefix||'%'") suspend fun oldest(prefix: String): Long?
    @Query("DELETE FROM epg WHERE chKey LIKE :prefix||'%'") suspend fun clearSource(prefix: String)
    @Query("DELETE FROM epg_ch WHERE sourceId=:s") suspend fun clearChannels(s: Long)
}

@Database(
    entities = [SourceEntity::class, ChannelEntity::class, FavoriteEntity::class, HiddenEntity::class,
        LockEntity::class, HistoryEntity::class, EpgEntity::class, EpgChannelEntity::class],
    version = 1, exportSchema = false
)
abstract class AppDb : RoomDatabase() {
    abstract fun sources(): SourceDao
    abstract fun channels(): ChannelDao
    abstract fun user(): UserDao
    abstract fun epg(): EpgDao
}
