package com.advancediptv.app.player

import android.content.Context
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File

/**
 * Disk cache (distinct from the in-RAM playback BUFFER). Used for VOD / catch-up media and HLS segments;
 * LRU eviction keeps it under the configured size so files never accumulate.
 */
class CacheManager(private val ctx: Context) {
    private var cache: SimpleCache? = null
    private var maxBytes: Long = 0
    private val dir = File(ctx.cacheDir, "media_cache")
    private var dbProvider: StandaloneDatabaseProvider? = null

    @Synchronized fun get(maxMb: Int): SimpleCache {
        val want = maxMb.toLong() * 1024 * 1024
        if (cache == null || want != maxBytes) {
            cache?.release(); cache = null
            maxBytes = want
            dbProvider = dbProvider ?: StandaloneDatabaseProvider(ctx)
            cache = SimpleCache(dir, LeastRecentlyUsedCacheEvictor(want), dbProvider!!)
        }
        return cache!!
    }

    /** Bytes currently used on disk (0 if the cache has not been opened yet). */
    fun usedBytes(): Long = cache?.cacheSpace ?: dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    @Synchronized fun clear() {
        val c = cache
        if (c != null) { c.keys.toList().forEach { runCatching { c.removeResource(it) } } }
        else dir.deleteRecursively()
    }

    @Synchronized fun release() { cache?.release(); cache = null }
}
