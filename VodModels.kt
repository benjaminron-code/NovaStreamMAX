package com.advancediptv.app.vod

import java.util.Locale

/** Supported stream classifications for Stremio add-on responses. */
enum class StreamType {
    DIRECT_HTTP,
    HLS,
    DASH,
    TORRENT_UNSUPPORTED,
    YOUTUBE_UNSUPPORTED,
    EXTERNAL_UNSUPPORTED,
    UNKNOWN_UNSUPPORTED,
}

/** Parsed resource entry declared inside an add-on's manifest.json. */
data class ManifestResource(
    val name: String,
    val types: List<String> = emptyList(),
    val idPrefixes: List<String> = emptyList(),
)

/** Extra parameter declared by a catalog (e.g., search, genre, skip). */
data class ManifestExtra(
    val name: String,
    val isRequired: Boolean = false,
    val options: List<String> = emptyList(),
)

/** Catalog entry declared by an add-on manifest. */
data class ManifestCatalog(
    val type: String,
    val id: String,
    val name: String = id,
    val extra: List<ManifestExtra> = emptyList(),
) {
    val supportsSearch: Boolean get() = extra.any { it.name == "search" }
    val supportsSkip: Boolean get() = extra.any { it.name == "skip" }
    val genres: List<String> get() = extra.firstOrNull { it.name == "genre" }?.options ?: emptyList()
}

/** Parsed Stremio Add-on manifest. */
data class AddonManifest(
    val id: String,
    val version: String,
    val name: String,
    val description: String = "",
    val logo: String = "",
    val background: String = "",
    val resources: List<ManifestResource> = emptyList(),
    val types: List<String> = emptyList(),
    val idPrefixes: List<String> = emptyList(),
    val catalogs: List<ManifestCatalog> = emptyList(),
    val isConfigurable: Boolean = false,
    val configRequired: Boolean = false,
) {
    fun supportsResource(name: String, type: String? = null, itemId: String? = null): Boolean {
        val matches = resources.filter { it.name.equals(name, ignoreCase = true) }
        if (matches.isEmpty()) return false
        return matches.any { res ->
            val allowedTypes = res.types.ifEmpty { types }
            val typeOk = type == null || allowedTypes.isEmpty() || allowedTypes.any { it.equals(type, ignoreCase = true) }
            val allowedPrefixes = res.idPrefixes.ifEmpty { idPrefixes }
            val prefixOk = itemId == null || allowedPrefixes.isEmpty() || allowedPrefixes.any { itemId.startsWith(it) }
            typeOk && prefixOk
        }
    }
}

/** Unified VOD catalog/meta item (deduplicated across add-ons & Xtream VOD). */
data class MetaItem(
    val id: String,
    val type: String, // "movie" | "series"
    val name: String,
    val originalName: String = "",
    val poster: String = "",
    val background: String = "",
    val year: String = "",
    val runtime: String = "",
    val imdbRating: String = "",
    val genres: List<String> = emptyList(),
    val description: String = "",
    val cast: List<String> = emptyList(),
    val director: String = "",
    val videos: List<VideoEpisode> = emptyList(),
    val sourceAddonName: String = "",
    val xtreamUid: String? = null,
) {
    /** Stable key for deduplicating the same title across multiple sources. */
    val unifiedKey: String
        get() = UnifiedContentId.canonicalKey(id, name, year)
}

/** Series episode entry returned by meta endpoint. */
data class VideoEpisode(
    val id: String,
    val title: String,
    val season: Int,
    val episode: Int,
    val thumbnail: String = "",
    val overview: String = "",
    val released: String = "",
)

/** Classified stream returned by an add-on stream endpoint. */
data class VodStream(
    val title: String,
    val name: String,
    val url: String = "",
    val infoHash: String = "",
    val ytId: String = "",
    val externalUrl: String = "",
    val addonId: String = "",
    val addonName: String = "",
    val type: StreamType = StreamType.UNKNOWN_UNSUPPORTED,
    val qualityLabel: String = "",
    val resolutionRank: Int = 0,
    val isHdr: Boolean = false,
    val isDolbyVision: Boolean = false,
    val audioInfo: String = "",
    val sizeInfo: String = "",
    val cached: Boolean = false,
    val requestHeaders: Map<String, String> = emptyMap(),
) {
    val isPlayable: Boolean get() = type == StreamType.DIRECT_HTTP || type == StreamType.HLS || type == StreamType.DASH
}

/** Subtitle track returned by subtitle add-ons (prioritizing Hebrew & English). */
data class VodSubtitle(
    val id: String,
    val url: String,
    val lang: String,
    val label: String = "",
) {
    val isHebrew: Boolean get() {
        val l = lang.lowercase(Locale.ROOT)
        return l == "he" || l == "heb" || l == "iw" || l.startsWith("he-") || l.contains("hebrew")
    }
    val isEnglish: Boolean get() {
        val l = lang.lowercase(Locale.ROOT)
        return l == "en" || l == "eng" || l.startsWith("en-") || l.contains("english")
    }
}

/** Unified content identifier helper to avoid duplicate cards across add-ons and Xtream VOD. */
object UnifiedContentId {
    private val imdbRegex = Regex("tt\\d{6,10}", RegexOption.IGNORE_CASE)
    private val yearRegex = Regex("\\b(19|20)\\d{2}\\b")

    fun extractImdbId(raw: String): String? = imdbRegex.find(raw)?.value?.lowercase(Locale.ROOT)

    fun canonicalKey(id: String, title: String, year: String): String {
        val imdb = extractImdbId(id)
        if (imdb != null) return "imdb:$imdb"
        val cleanTitle = title.lowercase(Locale.ROOT)
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()
        val y = yearRegex.find(year)?.value.orEmpty()
        return if (y.isNotEmpty()) "ty:$cleanTitle:$y" else "t:$cleanTitle"
    }
}

/**
 * Modular interface for optional P2P/torrent playback.
 * Disabled by default in NovaStream TV; HTTP, HLS, and DASH are prioritized.
 */
interface TorrentStreamEngine {
    val isAvailable: Boolean get() = false
    val statusMessage: String get() = "P2P/Torrent engine is not enabled in this build."
    suspend fun resolveMagnetOrHash(infoHash: String, fileIdx: Int? = null): Result<String>
    fun stopAll()
}

/** Default disabled stub for P2P/Torrent streaming. */
object DisabledTorrentEngine : TorrentStreamEngine {
    override suspend fun resolveMagnetOrHash(infoHash: String, fileIdx: Int?): Result<String> =
        Result.failure(UnsupportedOperationException(statusMessage))
    override fun stopAll() = Unit
}

/**
 * Modular interface for Debrid service integrations.
 * Only implement when official API access and user credentials are provided.
 */
interface DebridProvider {
    val providerId: String
    val displayName: String
    val isConfigured: Boolean
    suspend fun resolveCachedUrl(infoHash: String, fileIdx: Int? = null): Result<String>
}
