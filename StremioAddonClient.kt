package com.advancediptv.app.vod

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetAddress
import java.net.URI
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Stremio Add-on Protocol HTTP client.
 * - Reads manifest.json and honors declared resources, types, idPrefixes, and extra parameters.
 * - Blocks SSRF / private / loopback URLs and credentials-in-URL.
 * - Limits responses to 5 MB and caches GET results in memory for 5 minutes.
 */
class StremioAddonClient(
    baseHttp: OkHttpClient,
    private val cacheTtlMs: Long = 5 * 60 * 1000L,
    private val maxBytes: Long = 5L * 1024L * 1024L,
) {
    private val http: OkHttpClient = baseHttp.newBuilder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private data class CacheEntry(val body: String, val at: Long)
    private val cache = object : LinkedHashMap<String, CacheEntry>(48, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry>?): Boolean = size > 64
    }

    /** Normalizes stremio:// URLs to https:// and validates safe manifest URL. */
    fun normalizeManifestUrl(raw: String): Result<String> {
        var u = raw.trim()
        if (u.startsWith("stremio://", ignoreCase = true)) {
            u = "https://" + u.substring("stremio://".length)
        }
        val uri = runCatching { URI(u) }.getOrElse { return Result.failure(IllegalArgumentException("Invalid URL format")) }
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme != "https" && scheme != "http") {
            return Result.failure(IllegalArgumentException("Only HTTPS/HTTP add-on URLs are allowed"))
        }
        if (!uri.userInfo.isNullOrEmpty()) {
            return Result.failure(IllegalArgumentException("URLs containing embedded credentials are rejected"))
        }
        val host = uri.host ?: return Result.failure(IllegalArgumentException("Missing host in add-on URL"))
        if (isBlockedHost(host)) {
            return Result.failure(IllegalArgumentException("Local or private network add-on hosts are blocked for security"))
        }
        val path = uri.path.orEmpty()
        val finalUrl = if (path.endsWith("/manifest.json", ignoreCase = true)) u else u.trimEnd('/') + "/manifest.json"
        return Result.success(finalUrl)
    }

    fun baseUrlFromManifest(manifestUrl: String): String =
        manifestUrl.removeSuffix("/manifest.json").trimEnd('/')

    private fun isBlockedHost(host: String): Boolean {
        val h = host.lowercase(Locale.ROOT).trim('[', ']')
        if (h == "localhost" || h.endsWith(".local") || h == "0.0.0.0" || h == "::1") return true
        return runCatching {
            val addrs = InetAddress.getAllByName(h)
            addrs.any { a ->
                a.isLoopbackAddress || a.isAnyLocalAddress || a.isLinkLocalAddress || a.isSiteLocalAddress || a.isMulticastAddress
            }
        }.getOrDefault(false)
    }

    private suspend fun getJson(url: String): Result<JsonObject> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        synchronized(cache) {
            val hit = cache[url]
            if (hit != null && now - hit.at < cacheTtlMs) {
                return@withContext runCatching { JsonParser.parseString(hit.body).asJsonObject }
            }
        }
        runCatching {
            val uri = URI(url)
            val host = uri.host ?: error("Missing host")
            if (isBlockedHost(host)) error("Blocked private host")
            val req = Request.Builder().url(url).header("Accept", "application/json").build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                val body = resp.body ?: error("Empty response")
                val len = body.contentLength()
                if (len > maxBytes) error("Response too large (>5MB)")
                val bytes = body.byteStream().use { ins ->
                    val buf = java.io.ByteArrayOutputStream()
                    val tmp = ByteArray(8192)
                    var total = 0L
                    while (true) {
                        val n = ins.read(tmp)
                        if (n <= 0) break
                        total += n
                        if (total > maxBytes) error("Response exceeded 5MB limit")
                        buf.write(tmp, 0, n)
                    }
                    buf.toString(Charsets.UTF_8.name())
                }
                synchronized(cache) { cache[url] = CacheEntry(bytes, now) }
                JsonParser.parseString(bytes).asJsonObject
            }
        }
    }

    fun clearCache() { synchronized(cache) { cache.clear() } }

    suspend fun fetchManifest(rawUrl: String): Result<Pair<String, AddonManifest>> {
        val norm = normalizeManifestUrl(rawUrl).getOrElse { return Result.failure(it) }
        val json = getJson(norm).getOrElse { return Result.failure(it) }
        return runCatching { norm to parseManifest(json) }
    }

    fun parseManifest(j: JsonObject): AddonManifest {
        val id = j.str("id").ifBlank { error("Manifest missing required 'id'") }
        val name = j.str("name").ifBlank { id }
        val version = j.str("version").ifBlank { "1.0.0" }
        val types = j.strList("types")
        val idPrefixes = j.strList("idPrefixes")
        val resources = mutableListOf<ManifestResource>()
        j.getAsJsonArray("resources")?.forEach { el ->
            if (el.isJsonPrimitive) {
                resources.add(ManifestResource(el.asString, types, idPrefixes))
            } else if (el.isJsonObject) {
                val o = el.asJsonObject
                resources.add(
                    ManifestResource(
                        name = o.str("name"),
                        types = o.strList("types").ifEmpty { types },
                        idPrefixes = o.strList("idPrefixes").ifEmpty { idPrefixes },
                    )
                )
            }
        }
        val catalogs = mutableListOf<ManifestCatalog>()
        j.getAsJsonArray("catalogs")?.forEach { el ->
            if (el.isJsonObject) {
                val o = el.asJsonObject
                val extras = mutableListOf<ManifestExtra>()
                o.getAsJsonArray("extra")?.forEach { ex ->
                    if (ex.isJsonObject) {
                        val eo = ex.asJsonObject
                        extras.add(
                            ManifestExtra(
                                name = eo.str("name"),
                                isRequired = eo.bool("isRequired"),
                                options = eo.strList("options"),
                            )
                        )
                    }
                }
                catalogs.add(
                    ManifestCatalog(
                        type = o.str("type"),
                        id = o.str("id"),
                        name = o.str("name").ifBlank { o.str("id") },
                        extra = extras,
                    )
                )
            }
        }
        val behavior = j.getAsJsonObject("behaviorHints")
        return AddonManifest(
            id = id,
            version = version,
            name = name,
            description = j.str("description"),
            logo = j.str("logo"),
            background = j.str("background"),
            resources = resources,
            types = types,
            idPrefixes = idPrefixes,
            catalogs = catalogs,
            isConfigurable = behavior?.bool("configurable") ?: false,
            configRequired = behavior?.bool("configurationRequired") ?: false,
        )
    }

    suspend fun fetchCatalog(
        manifestUrl: String,
        addonName: String,
        type: String,
        catalogId: String,
        search: String? = null,
        genre: String? = null,
        skip: Int = 0,
    ): Result<List<MetaItem>> {
        val base = baseUrlFromManifest(manifestUrl)
        val extras = mutableListOf<String>()
        if (!search.isNullOrBlank()) extras.add("search=${enc(search)}")
        if (!genre.isNullOrBlank()) extras.add("genre=${enc(genre)}")
        if (skip > 0) extras.add("skip=$skip")
        val url = if (extras.isEmpty()) "$base/catalog/$type/$catalogId.json"
        else "$base/catalog/$type/$catalogId/${extras.joinToString("&")}.json"
        val json = getJson(url).getOrElse { return Result.failure(it) }
        return runCatching {
            val arr = json.getAsJsonArray("metas") ?: JsonArray()
            arr.mapNotNull { el ->
                if (!el.isJsonObject) null else parseMeta(el.asJsonObject, type, addonName)
            }
        }
    }

    suspend fun fetchMeta(manifestUrl: String, addonName: String, type: String, itemId: String): Result<MetaItem> {
        val base = baseUrlFromManifest(manifestUrl)
        val url = "$base/meta/$type/${enc(itemId)}.json"
        val json = getJson(url).getOrElse { return Result.failure(it) }
        return runCatching {
            val m = json.getAsJsonObject("meta") ?: error("Missing meta object")
            parseMeta(m, type, addonName)
        }
    }

    suspend fun fetchStreams(
        manifestUrl: String,
        addonId: String,
        addonName: String,
        type: String,
        itemId: String,
    ): Result<List<VodStream>> {
        val base = baseUrlFromManifest(manifestUrl)
        val url = "$base/stream/$type/${enc(itemId)}.json"
        val json = getJson(url).getOrElse { return Result.failure(it) }
        return runCatching {
            val arr = json.getAsJsonArray("streams") ?: JsonArray()
            arr.mapNotNull { el ->
                if (!el.isJsonObject) null else parseStream(el.asJsonObject, addonId, addonName)
            }
        }
    }

    suspend fun fetchSubtitles(manifestUrl: String, type: String, itemId: String): Result<List<VodSubtitle>> {
        val base = baseUrlFromManifest(manifestUrl)
        val url = "$base/subtitles/$type/${enc(itemId)}.json"
        val json = getJson(url).getOrElse { return Result.failure(it) }
        return runCatching {
            val arr = json.getAsJsonArray("subtitles") ?: JsonArray()
            arr.mapNotNull { el ->
                if (!el.isJsonObject) return@mapNotNull null
                val o = el.asJsonObject
                val sUrl = o.str("url")
                if (sUrl.isBlank()) null else VodSubtitle(
                    id = o.str("id").ifBlank { sUrl },
                    url = sUrl,
                    lang = o.str("lang").ifBlank { "und" },
                    label = o.str("name").ifBlank { o.str("lang") },
                )
            }
        }
    }

    private fun parseMeta(o: JsonObject, fallbackType: String, addonName: String): MetaItem {
        val videos = mutableListOf<VideoEpisode>()
        o.getAsJsonArray("videos")?.forEach { el ->
            if (el.isJsonObject) {
                val vo = el.asJsonObject
                val vid = vo.str("id")
                if (vid.isNotBlank()) {
                    videos.add(
                        VideoEpisode(
                            id = vid,
                            title = vo.str("title").ifBlank { vo.str("name") },
                            season = vo.int("season"),
                            episode = vo.int("episode").takeIf { it > 0 } ?: vo.int("number"),
                            thumbnail = vo.str("thumbnail"),
                            overview = vo.str("overview").ifBlank { vo.str("description") },
                            released = vo.str("released"),
                        )
                    )
                }
            }
        }
        return MetaItem(
            id = o.str("id"),
            type = o.str("type").ifBlank { fallbackType },
            name = o.str("name").ifBlank { o.str("id") },
            originalName = o.str("originalName"),
            poster = o.str("poster"),
            background = o.str("background"),
            year = o.str("releaseInfo").ifBlank { o.str("year") },
            runtime = o.str("runtime"),
            imdbRating = o.str("imdbRating"),
            genres = o.strList("genres").ifEmpty { o.strList("genre") },
            description = o.str("description"),
            cast = o.strList("cast"),
            director = o.strList("director").joinToString(", "),
            videos = videos.sortedWith(compareBy({ it.season }, { it.episode })),
            sourceAddonName = addonName,
        )
    }

    private fun parseStream(o: JsonObject, addonId: String, addonName: String): VodStream {
        val url = o.str("url")
        val infoHash = o.str("infoHash")
        val ytId = o.str("ytId")
        val externalUrl = o.str("externalUrl")
        val title = o.str("title").ifBlank { o.str("description") }
        val name = o.str("name").ifBlank { addonName }
        val combined = "$name $title $url".lowercase(Locale.ROOT)

        val streamType = when {
            url.startsWith("http://", true) || url.startsWith("https://", true) -> when {
                url.contains(".m3u8", true) -> StreamType.HLS
                url.contains(".mpd", true) -> StreamType.DASH
                else -> StreamType.DIRECT_HTTP
            }
            infoHash.isNotBlank() -> StreamType.TORRENT_UNSUPPORTED
            ytId.isNotBlank() -> StreamType.YOUTUBE_UNSUPPORTED
            externalUrl.isNotBlank() -> StreamType.EXTERNAL_UNSUPPORTED
            else -> StreamType.UNKNOWN_UNSUPPORTED
        }

        val (resLabel, resRank) = when {
            combined.contains("2160p") || combined.contains("4k") || combined.contains("uhd") -> "4K" to 2160
            combined.contains("1080p") || combined.contains("fhd") -> "1080p" to 1080
            combined.contains("720p") || combined.contains(" hd ") -> "720p" to 720
            combined.contains("480p") || combined.contains(" sd ") -> "480p" to 480
            else -> "" to 0
        }

        val sizeMatch = Regex("(\\d+(?:\\.\\d+)?\\s*(?:GB|MB))", RegexOption.IGNORE_CASE).find(combined)?.value.orEmpty()
        val headers = mutableMapOf<String, String>()
        o.getAsJsonObject("behaviorHints")?.getAsJsonObject("proxyHeaders")?.getAsJsonObject("request")?.entrySet()?.forEach { (k, v) ->
            if (v.isJsonPrimitive) headers[k] = v.asString
        }

        return VodStream(
            title = title,
            name = name,
            url = url,
            infoHash = infoHash,
            ytId = ytId,
            externalUrl = externalUrl,
            addonId = addonId,
            addonName = addonName,
            type = streamType,
            qualityLabel = resLabel,
            resolutionRank = resRank,
            isHdr = combined.contains("hdr") || combined.contains("hdr10"),
            isDolbyVision = combined.contains("dolby vision") || combined.contains("dovi") || Regex("\\bdv\\b").containsMatchIn(combined),
            audioInfo = when {
                combined.contains("atmos") -> "Atmos"
                combined.contains("ddp") || combined.contains("eac3") -> "DD+"
                combined.contains("aac") -> "AAC"
                else -> ""
            },
            sizeInfo = sizeMatch.uppercase(Locale.ROOT),
            cached = combined.contains("[rd+]") || combined.contains("[ad+]") || combined.contains("[tb+]") || combined.contains("⚡"),
            requestHeaders = headers,
        )
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    private fun JsonObject.str(k: String): String = get(k)?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
    private fun JsonObject.bool(k: String): Boolean = get(k)?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asBoolean }.getOrDefault(false) } ?: false
    private fun JsonObject.int(k: String): Int = get(k)?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asInt }.getOrDefault(0) } ?: 0
    private fun JsonObject.strList(k: String): List<String> = getAsJsonArray(k)?.mapNotNull { if (it.isJsonPrimitive) it.asString else null } ?: emptyList()
}
