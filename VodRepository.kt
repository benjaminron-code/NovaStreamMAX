package com.advancediptv.app.vod

import com.google.gson.Gson
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow

/**
 * Coordinates installed Stremio add-ons, unified content deduplication, stream ranking,
 * subtitle discovery (prioritizing Hebrew & English), watch progress, and user library.
 */
class VodRepository(
    private val db: VodDb,
    val client: StremioAddonClient,
    private val gson: Gson = Gson(),
) {
    val addonsFlow: Flow<List<InstalledAddonEntity>> = db.addons().allFlow()
    val continueWatchingFlow: Flow<List<VodProgressEntity>> = db.progress().continueWatching()
    val historyFlow: Flow<List<VodProgressEntity>> = db.progress().history()
    val libraryFlow: Flow<List<VodLibraryEntity>> = db.library().allFlow()

    suspend fun verifyAddon(rawUrl: String): Result<Pair<String, AddonManifest>> =
        client.fetchManifest(rawUrl)

    suspend fun installAddon(manifestUrl: String, manifest: AddonManifest): InstalledAddonEntity {
        val current = db.addons().all()
        val nextPriority = (current.maxOfOrNull { it.priority } ?: -1) + 1
        val entity = InstalledAddonEntity(
            id = manifest.id,
            name = manifest.name,
            version = manifest.version,
            manifestUrl = manifestUrl,
            description = manifest.description,
            logo = manifest.logo,
            manifestJson = gson.toJson(manifest),
            enabled = true,
            priority = current.firstOrNull { it.id == manifest.id }?.priority ?: nextPriority,
        )
        db.addons().upsert(entity)
        return entity
    }

    suspend fun installDefaultsIfEmpty() {
        if (db.addons().all().isNotEmpty()) return
        for (def in DefaultAddonsConfig.DEFAULTS) {
            client.fetchManifest(def.manifestUrl).onSuccess { (url, m) ->
                installAddon(url, m)
            }
        }
    }

    suspend fun setAddonEnabled(id: String, enabled: Boolean) = db.addons().setEnabled(id, enabled)
    suspend fun removeAddon(id: String) = db.addons().delete(id)

    suspend fun refreshAddon(entity: InstalledAddonEntity): Result<AddonManifest> {
        return client.fetchManifest(entity.manifestUrl).map { (url, m) ->
            db.addons().upsert(
                entity.copy(
                    name = m.name,
                    version = m.version,
                    manifestUrl = url,
                    description = m.description,
                    logo = m.logo,
                    manifestJson = gson.toJson(m),
                    lastError = "",
                )
            )
            m
        }.onFailure { err ->
            db.addons().setError(entity.id, err.message ?: "Refresh failed")
        }
    }

    suspend fun moveAddonPriority(id: String, delta: Int) {
        val list = db.addons().all().toMutableList()
        val idx = list.indexOfFirst { it.id == id }
        if (idx < 0) return
        val target = (idx + delta).coerceIn(0, list.lastIndex)
        if (idx == target) return
        val item = list.removeAt(idx)
        list.add(target, item)
        list.forEachIndexed { i, e -> db.addons().setPriority(e.id, i) }
    }

    fun parseSavedManifest(entity: InstalledAddonEntity): AddonManifest? =
        runCatching { gson.fromJson(entity.manifestJson, AddonManifest::class.java) }.getOrNull()

    /** Lists all catalogs across enabled add-ons, optionally filtered by content type. */
    suspend fun listCatalogs(type: String? = null): List<Pair<InstalledAddonEntity, ManifestCatalog>> {
        val result = mutableListOf<Pair<InstalledAddonEntity, ManifestCatalog>>()
        for (addon in db.addons().enabled()) {
            val m = parseSavedManifest(addon) ?: continue
            for (cat in m.catalogs) {
                if (type == null || cat.type.equals(type, ignoreCase = true)) {
                    result.add(addon to cat)
                }
            }
        }
        return result
    }

    /** Searches all search-capable catalogs in parallel and deduplicates using UnifiedContentId. */
    suspend fun searchCatalogs(query: String, type: String? = null): List<MetaItem> = coroutineScope {
        if (query.isBlank()) return@coroutineScope emptyList()
        val cats = listCatalogs(type).filter { it.second.supportsSearch }
        val batches = cats.map { (addon, cat) ->
            async {
                client.fetchCatalog(addon.manifestUrl, addon.name, cat.type, cat.id, search = query)
                    .getOrDefault(emptyList())
            }
        }.awaitAll().flatten()
        deduplicate(batches)
    }

    suspend fun fetchCatalogPage(
        addon: InstalledAddonEntity,
        catalog: ManifestCatalog,
        genre: String? = null,
        skip: Int = 0,
    ): Result<List<MetaItem>> =
        client.fetchCatalog(addon.manifestUrl, addon.name, catalog.type, catalog.id, genre = genre, skip = skip)
            .map { deduplicate(it) }

    /** Fetches full metadata from the highest-priority compatible add-on. */
    suspend fun fetchMeta(type: String, itemId: String): Result<MetaItem> {
        val candidates = db.addons().enabled().mapNotNull { e ->
            val m = parseSavedManifest(e) ?: return@mapNotNull null
            if (m.supportsResource("meta", type, itemId)) e else null
        }
        var lastErr: Throwable = IllegalStateException("No enabled add-on supports metadata for $type / $itemId")
        for (addon in candidates) {
            val res = client.fetchMeta(addon.manifestUrl, addon.name, type, itemId)
            if (res.isSuccess) return res
            res.exceptionOrNull()?.let { lastErr = it }
        }
        return Result.failure(lastErr)
    }

    /** Discovers streams from all compatible enabled add-ons in parallel. */
    suspend fun discoverStreams(type: String, itemId: String): List<VodStream> = coroutineScope {
        val candidates = db.addons().enabled().mapNotNull { e ->
            val m = parseSavedManifest(e) ?: return@mapNotNull null
            if (m.supportsResource("stream", type, itemId)) e else null
        }
        candidates.map { addon ->
            async {
                client.fetchStreams(addon.manifestUrl, addon.id, addon.name, type, itemId)
                    .getOrDefault(emptyList())
            }
        }.awaitAll().flatten()
    }

    /**
     * Ranks playable streams for optional Auto-Play Best Stream.
     * Prefers direct/HLS/DASH playable streams up to maxResolution, cached flags, HDR, and codec stability.
     */
    fun pickBestStream(streams: List<VodStream>, maxResolution: Int = 2160): VodStream? {
        return streams
            .filter { it.isPlayable }
            .filter { it.resolutionRank == 0 || it.resolutionRank <= maxResolution }
            .maxByOrNull { s ->
                var score = 0
                if (s.cached) score += 100
                score += s.resolutionRank / 10
                if (s.type == StreamType.DIRECT_HTTP || s.type == StreamType.HLS) score += 25
                if (s.isHdr) score += 10
                if (s.isDolbyVision) score += 5
                score
            }
    }

    /** Discovers subtitles from all compatible add-ons, prioritizing Hebrew then English. */
    suspend fun discoverSubtitles(type: String, itemId: String): List<VodSubtitle> = coroutineScope {
        val candidates = db.addons().enabled().mapNotNull { e ->
            val m = parseSavedManifest(e) ?: return@mapNotNull null
            if (m.supportsResource("subtitles", type, itemId)) e else null
        }
        val all = candidates.map { addon ->
            async { client.fetchSubtitles(addon.manifestUrl, type, itemId).getOrDefault(emptyList()) }
        }.awaitAll().flatten()
        all.sortedBy { s ->
            when {
                s.isHebrew -> 0
                s.isEnglish -> 1
                else -> 2
            }
        }
    }

    suspend fun saveProgress(
        itemId: String,
        seriesId: String = "",
        type: String,
        title: String,
        subtitle: String = "",
        poster: String = "",
        positionMs: Long,
        durationMs: Long,
        streamUrl: String = "",
        completePct: Int = 92,
    ) {
        val key = if (seriesId.isNotBlank()) "series:$seriesId:$itemId" else "$type:$itemId"
        val watched = durationMs > 0 && (positionMs * 100L / durationMs) >= completePct
        db.progress().upsert(
            VodProgressEntity(
                key = key,
                itemId = itemId,
                seriesId = seriesId,
                type = type,
                title = title,
                subtitle = subtitle,
                poster = poster,
                positionMs = positionMs,
                durationMs = durationMs,
                watched = watched,
                lastStreamUrl = streamUrl,
                updatedAt = System.currentTimeMillis(),
            )
        )
    }

    suspend fun markWatched(key: String, watched: Boolean) {
        val cur = db.progress().get(key) ?: return
        db.progress().upsert(cur.copy(watched = watched, updatedAt = System.currentTimeMillis()))
    }

    suspend fun toggleLibrary(item: MetaItem): Boolean {
        val k = item.unifiedKey
        val exists = db.library().exists(k)
        if (exists) {
            db.library().delete(k)
            return false
        } else {
            db.library().upsert(
                VodLibraryEntity(
                    unifiedKey = k,
                    itemId = item.id,
                    type = item.type,
                    name = item.name,
                    poster = item.poster,
                    year = item.year,
                )
            )
            return true
        }
    }

    fun deduplicate(items: List<MetaItem>): List<MetaItem> {
        val seen = LinkedHashMap<String, MetaItem>()
        for (item in items) {
            val k = item.unifiedKey
            val prev = seen[k]
            if (prev == null) {
                seen[k] = item
            } else if (prev.poster.isBlank() && item.poster.isNotBlank()) {
                seen[k] = item
            }
        }
        return seen.values.toList()
    }
}
