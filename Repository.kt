package com.advancediptv.app.data

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.advancediptv.app.catchup.ArchiveWindow
import com.advancediptv.app.catchup.Candidate
import com.advancediptv.app.catchup.CatchupEngine
import com.advancediptv.app.epg.XmltvParser
import com.advancediptv.app.iptv.*
import com.advancediptv.app.player.PlayItem
import com.advancediptv.app.settings.SettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Single entry point for sources, content, EPG, archive and history. */
class Repo(
    private val ctx: Context, val db: AppDb, private val box: SecretBox, baseHttp: OkHttpClient, val settings: SettingsStore,
) {
    /** Client for API / list downloads (generous timeouts: some panels are slow). */
    val http: OkHttpClient = baseHttp.newBuilder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    private val epgHttp = baseHttp.newBuilder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(180, TimeUnit.SECONDS).build()
    private val locks = ConcurrentHashMap<Long, Mutex>()
    private val epgLocks = ConcurrentHashMap<Long, Mutex>()

    // ------------------------------------------------------------------ account connection info (Xtream)
    data class ConnInfo(val max: Int, val active: Int, val exp: Long, val at: Long)
    private val connPrefs = ctx.getSharedPreferences("conn_info", Context.MODE_PRIVATE)
    val connInfo = kotlinx.coroutines.flow.MutableStateFlow(
        connPrefs.all.mapNotNull { (k, v) -> k.toLongOrNull()?.let { id -> (v as? String)?.split('|')?.takeIf { it.size == 4 }?.let { p -> id to ConnInfo(p[0].toInt(), p[1].toInt(), p[2].toLong(), p[3].toLong()) } } }.toMap())

    fun recordAuth(id: Long, a: XtreamAuth) {
        val c = ConnInfo(a.maxConn, a.activeCons, a.expDate, System.currentTimeMillis())
        connPrefs.edit().putString(id.toString(), "${c.max}|${c.active}|${c.exp}|${c.at}").apply()
        connInfo.value = connInfo.value + (id to c)
    }

    /** One small request: refreshes max/active connections and expiry for the source card. */
    suspend fun refreshConnInfo(s: Source) {
        if (s.type != SourceType.XTREAM) return
        runCatching { withContext(Dispatchers.IO) { XtreamClient(http, s, ua(s)).authenticate() } }.onSuccess { recordAuth(s.id, it) }
    }

    // ------------------------------------------------------------------ sources
    private fun SourceEntity.toSource() = Source(
        id, name, SourceType.valueOf(type), box.dec(urlEnc), username, box.dec(passEnc), epgUrl,
        lastUpdated, lastError, serverTz, autoRefreshHours, userAgent,
    )

    val sources: Flow<List<Source>> = db.sources().all().map { l -> l.map { it.toSource() } }
    suspend fun source(id: Long): Source? = db.sources().get(id)?.toSource()
    suspend fun sourcesNow(): List<Source> = db.sources().allNow().map { it.toSource() }
    fun ua(src: Source?): String = src?.userAgent?.takeIf { it.isNotBlank() } ?: settings.state.value.userAgent

    suspend fun saveSource(s: Source): Long {
        val e = SourceEntity(s.id, s.name.trim().ifBlank { "מקור חדש" }, s.type.name, box.enc(s.url.trim()), s.username.trim(),
            box.enc(s.password), s.epgUrl.trim(), s.lastUpdated, s.lastError, s.serverTz, s.autoRefreshHours, s.userAgent.trim())
        return if (s.id == 0L) db.sources().insert(e) else { db.sources().update(e); s.id }
    }

    suspend fun deleteSource(id: Long) {
        db.channels().clearSource(id); db.epg().clearSource("$id|"); db.epg().clearChannels(id)
        epgIdx.remove(id)
        runCatching { File(ctx.filesDir, "m3u_$id.m3u").delete() }
        db.sources().delete(id)
    }

    /** Copies a user-picked M3U file into private storage and returns a file: URL. */
    suspend fun importFile(uri: Uri, sourceId: Long): String = withContext(Dispatchers.IO) {
        val f = File(ctx.filesDir, "m3u_$sourceId.m3u")
        ctx.contentResolver.openInputStream(uri)?.use { i -> f.outputStream().use { o -> i.copyTo(o) } } ?: throw IptvException("לא ניתן לקרוא את הקובץ שנבחר")
        "file:${f.absolutePath}"
    }

    // ------------------------------------------------------------------ loading
    /** Validates the connection without storing anything. Returns a short Hebrew summary. */
    suspend fun testSource(s: Source): String = withContext(Dispatchers.IO) {
        if (s.type == SourceType.XTREAM) {
            val a = XtreamClient(http, s, ua(s)).authenticate().also { recordAuth(s.id, it) }
            val exp = if (a.expDate > 0) " · תוקף עד ${fmtDateTime(a.expDate * 1000)}" else ""
            "החיבור תקין (סטטוס: ${a.status}$exp, חיבורים מקסימליים: ${a.maxConn})"
        } else {
            val pl = openM3u(s) { M3uParser.parse(it) }
            "הרשימה תקינה – נמצאו ${pl.entries.size} פריטים"
        }
    }

    private fun <T> openM3u(s: Source, f: (java.io.BufferedReader) -> T): T {
        if (s.isFile) return File(s.url.removePrefix("file:")).bufferedReader().use(f)
        val req = Request.Builder().url(s.url).header("User-Agent", ua(s)).build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IptvException(if (r.code in listOf(401, 403)) "השרת סירב לגישה (${r.code})" else "הורדת הרשימה נכשלה (קוד ${r.code})")
            return f(r.body!!.charStream().buffered())
        }
    }

    /** Downloads + stores channels/VOD. Returns a summary. Concurrent calls for one source are rejected. */
    suspend fun refreshSource(id: Long, progress: (String) -> Unit = {}): String {
        val m = locks.getOrPut(id) { Mutex() }
        if (!m.tryLock()) throw IptvException("המקור כבר בטעינה")
        try {
            return withContext(Dispatchers.IO) { doRefresh(id, progress) }
        } finally { m.unlock() }
    }

    private suspend fun doRefresh(id: Long, progress: (String) -> Unit): String {
        val s = source(id) ?: throw IptvException("המקור לא נמצא")
        try {
            var live = 0; var vod = 0; var ser = 0; var warn = ""
            var tz = s.serverTz
            var epgUrl = s.epgUrl
            if (s.type == SourceType.XTREAM) {
                val c = XtreamClient(http, s, ua(s))
                progress("מתחבר לשרת…"); val auth = c.authenticate().also { recordAuth(id, it) }; if (auth.timezone.isNotBlank()) tz = auth.timezone
                progress("טוען ערוצים…")
                val l = c.liveChannels(id)
                val mv = runCatching { progress("טוען סרטים…"); c.movies(id) }.getOrElse { warn += " (סרטים לא נטענו: ${it.hebrew()})"; null }
                val sr = runCatching { progress("טוען סדרות…"); c.series(id) }.getOrElse { warn += " (סדרות לא נטענו: ${it.hebrew()})"; null }
                progress("שומר…")
                db.withTransaction {
                    db.channels().clear(id, listOf(K.LIVE)); l.chunked(1000).forEach { db.channels().insertAll(it) }
                    if (mv != null) { db.channels().clear(id, listOf(K.MOVIE)); mv.chunked(1000).forEach { db.channels().insertAll(it) } }
                    if (sr != null) { db.channels().clear(id, listOf(K.SERIES)); sr.chunked(1000).forEach { db.channels().insertAll(it) } }
                }
                live = l.size; vod = mv?.size ?: 0; ser = sr?.size ?: 0
            } else {
                progress("מוריד רשימה…")
                val pl = openM3u(s) { M3uParser.parse(it) }
                val ch = M3uParser.toChannels(id, pl)
                if (epgUrl.isBlank()) epgUrl = pl.epgUrls.joinToString(",")
                progress("שומר ${ch.size} פריטים…")
                db.withTransaction {
                    db.channels().clear(id, listOf(K.LIVE, K.MOVIE, K.SERIES)); ch.chunked(1000).forEach { db.channels().insertAll(it) }
                }
                live = ch.count { it.kind == K.LIVE }; vod = ch.count { it.kind == K.MOVIE }; ser = ch.count { it.kind == K.SERIES }
            }
            db.sources().update(db.sources().get(id)!!.copy(lastUpdated = System.currentTimeMillis(), lastError = "", serverTz = tz, epgUrl = epgUrl))
            return "נטענו $live ערוצים, $vod סרטים, $ser סדרות$warn"
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            db.sources().get(id)?.let { db.sources().update(it.copy(lastError = e.hebrew())) }
            throw if (e is IptvException) e else IptvException(e.hebrew(), e)
        }
    }

    /** Refreshes sources whose data is older than their (or the global) auto-refresh interval. */
    suspend fun autoRefresh() {
        val global = settings.state.value.autoRefreshHours
        for (s in sourcesNow()) {
            val hours = if (s.autoRefreshHours > 0) s.autoRefreshHours else global
            if (hours <= 0 || s.isFile) continue
            if (System.currentTimeMillis() - s.lastUpdated > hours * HOUR) {
                runCatching { refreshSource(s.id) }
                runCatching { refreshEpg(s.id) }
            }
        }
    }

    // ------------------------------------------------------------------ channel queries
    fun groups(src: Long, kind: String) = db.channels().groups(src, kind)
    fun channels(src: Long, kind: String, group: String?) = db.channels().list(src, kind, group)
    fun catchupChannels(src: Long) = db.channels().catchupChannels(src)
    suspend fun search(src: Long, q: String) = db.channels().search(src, q.trim())
    suspend fun channel(uid: String) = db.channels().get(uid)

    // ------------------------------------------------------------------ EPG
    private class EpgIndex(val ids: Map<String, String>, val names: Map<String, String>)
    private val epgIdx = ConcurrentHashMap<Long, EpgIndex>()

    private suspend fun index(src: Long): EpgIndex = epgIdx[src] ?: run {
        val rows = db.epg().channels(src)
        EpgIndex(rows.associate { it.id.lowercase() to it.key }, rows.filter { it.nameNorm.isNotEmpty() }.associate { it.nameNorm to it.key })
            .also { epgIdx[src] = it }
    }

    /** XMLTV key for a channel, or null when no guide data is known for it. */
    suspend fun epgKey(ch: ChannelEntity): String? {
        val ix = index(ch.sourceId)
        if (ch.tvgId.isNotBlank()) ix.ids[ch.tvgId.lowercase()]?.let { return it }
        return ix.names[normName(ch.tvgName.ifBlank { ch.name })] ?: ix.names[normName(ch.name)]
    }

    private fun shiftMs(ch: ChannelEntity) = (ch.tvgShift * HOUR).toLong() + settings.state.value.epgOffsetHours * HOUR

    /** Downloads XMLTV for a source and merges it into the DB. Returns number of programmes stored. */
    suspend fun refreshEpg(sourceId: Long, progress: (String) -> Unit = {}): Int {
        val m = epgLocks.getOrPut(sourceId) { Mutex() }
        if (!m.tryLock()) return 0
        try {
            return withContext(Dispatchers.IO) {
                val s = source(sourceId) ?: return@withContext 0
                val urls = (s.epgUrl.split(',').map { it.trim() }.filter { it.startsWith("http") } +
                    (if (s.type == SourceType.XTREAM) listOf(XtreamClient(http, s, ua(s)).xmltvUrl()) else emptyList())).distinct()
                if (urls.isEmpty()) throw IptvException("לא הוגדרה כתובת EPG (XMLTV) למקור זה")
                val live = db.channels().liveSample(sourceId, 200_000)
                val wantedIds = live.mapNotNull { it.tvgId.takeIf { x -> x.isNotBlank() }?.lowercase() }.toHashSet()
                val wantedNames = live.map { normName(it.tvgName.ifBlank { it.name }) }.filter { it.isNotEmpty() }.toHashSet()
                val now = System.currentTimeMillis()
                var stored = 0; var lastErr: Exception? = null
                val keepChannels = ArrayList<EpgChannelEntity>()
                val accepted = HashSet<String>()
                for (u in urls) {
                    try {
                        progress("מוריד מדריך שידורים…")
                        val req = Request.Builder().url(u).header("User-Agent", ua(s)).build()
                        epgHttp.newCall(req).execute().use { r ->
                            if (!r.isSuccessful) throw IptvException("הורדת ה-EPG נכשלה (קוד ${r.code})")
                            val batch = ArrayList<EpgEntity>(2000)
                            XmltvParser.parse(r.body!!.byteStream(), now - 15 * DAY, now + 4 * DAY,
                                onChannel = { id, names ->
                                    val norms = names.map { normName(it) }.filter { it.isNotEmpty() }
                                    if (id.lowercase() in wantedIds || norms.any { it in wantedNames }) {
                                        accepted += id.lowercase()
                                        val key = "$sourceId|${id.lowercase()}"
                                        keepChannels += EpgChannelEntity(key, sourceId, id, norms.firstOrNull() ?: "")
                                        norms.drop(1).forEach { n -> keepChannels += EpgChannelEntity("$key#$n", sourceId, id, n) }
                                    }
                                },
                                accept = { it.lowercase() in accepted || it.lowercase() in wantedIds },
                            ) { p ->
                                batch += EpgEntity("$sourceId|${p.channel.lowercase()}", p.start, p.end, p.title, p.desc)
                                if (batch.size >= 2000) { stored += batch.size; runBlockingInsert(batch.toList()); batch.clear() }
                            }
                            if (batch.isNotEmpty()) { stored += batch.size; runBlockingInsert(batch.toList()) }
                        }
                        lastErr = null; break
                    } catch (e: Exception) { lastErr = e }
                }
                lastErr?.let { throw if (it is IptvException) it else IptvException(it.hebrew(), it) }
                if (keepChannels.isNotEmpty()) { db.epg().clearChannels(sourceId); keepChannels.chunked(1000).forEach { db.epg().insertChannels(it) } }
                epgIdx.remove(sourceId)
                stored
            }
        } finally { m.unlock() }
    }

    private fun runBlockingInsert(l: List<EpgEntity>) = kotlinx.coroutines.runBlocking { db.epg().insertAll(l) }

    private val xcEpgCache = ConcurrentHashMap<String, Pair<Long, List<Program>>>()

    /** Programmes of one channel in [from,to] with tvg-shift / user offset applied. */
    suspend fun programs(ch: ChannelEntity, from: Long, to: Long): List<Program> = withContext(Dispatchers.IO) {
        val sh = shiftMs(ch)
        val key = epgKey(ch)
        val rows = if (key != null) db.epg().range(key, from - sh, to - sh) else emptyList()
        rows.map { Program(it.start + sh, it.end + sh, it.title, it.descr, if (it.hasArchive) true else null) }
    }

    /** Programmes for many channels at once (grid / now-next). */
    suspend fun programsMany(chs: List<ChannelEntity>, from: Long, to: Long): Map<String, List<Program>> = withContext(Dispatchers.IO) {
        val keyed = chs.mapNotNull { c -> epgKey(c)?.let { c to it } }
        val out = HashMap<String, List<Program>>()
        keyed.map { it.second }.distinct().chunked(400).forEach { ks ->
            val rows = db.epg().rangeMany(ks, from - 2 * HOUR, to + 2 * HOUR).groupBy { it.chKey }
            for ((c, k) in keyed) if (k in ks) {
                val sh = shiftMs(c)
                out[c.uid] = rows[k].orEmpty().map { Program(it.start + sh, it.end + sh, it.title, it.descr) }.filter { it.end > from && it.start < to }
            }
        }
        out
    }

    /** What is on now / next for each channel. */
    suspend fun nowNext(chs: List<ChannelEntity>): Map<String, Pair<Program?, Program?>> {
        val now = System.currentTimeMillis()
        val m = programsMany(chs, now - HOUR, now + 12 * HOUR)
        return m.mapValues { (_, l) ->
            val cur = l.firstOrNull { now in it.start until it.end }
            val nxt = l.filter { it.start >= (cur?.end ?: now) }.minByOrNull { it.start }
            cur to nxt
        }
    }

    suspend fun searchPrograms(src: Long, q: String): List<Pair<EpgEntity, ChannelEntity?>> = withContext(Dispatchers.IO) {
        val rows = db.epg().search(q.trim(), "$src|", System.currentTimeMillis() - 14 * DAY)
        val ix = index(src)
        val chs = db.channels().liveSample(src, 200_000)
        val byKey = HashMap<String, ChannelEntity>()
        for (c in chs) epgKey(c)?.let { byKey.putIfAbsent(it, c) }
        rows.map { it to byKey[it.chKey] }.also { ix.hashCode() }
    }

    // ------------------------------------------------------------------ archive
    private val schemePrefs = ctx.getSharedPreferences("catchup_scheme", Context.MODE_PRIVATE)
    fun catchupScheme(sourceId: Long): String? = schemePrefs.getString(sourceId.toString(), null)
    fun setCatchupScheme(sourceId: Long, label: String?) { schemePrefs.edit().apply { if (label == null) remove(sourceId.toString()) else putString(sourceId.toString(), label) }.apply() }

    fun archiveWindow(ch: ChannelEntity): ArchiveWindow {
        val s = settings.state.value
        return CatchupEngine.window(ch, if (s.archiveEnabled) s.archiveDays else 0, s.fallbackProviderDays)
    }

    /**
     * Past programmes of a channel that can really be requested. For Xtream the panel's own
     * get_simple_data_table (with has_archive) is preferred; XMLTV in the DB is the fallback and the M3U source.
     */
    suspend fun archivePrograms(ch: ChannelEntity, dayStart: Long, dayEnd: Long): List<Program> = withContext(Dispatchers.IO) {
        val src = source(ch.sourceId)
        var list: List<Program> = emptyList()
        if (src?.type == SourceType.XTREAM) {
            val cached = xcEpgCache[ch.uid]
            val all = if (cached != null && System.currentTimeMillis() - cached.first < 10 * 60_000) cached.second
            else runCatching {
                val sh = settings.state.value.epgOffsetHours * HOUR
                XtreamClient(http, src, ua(src)).simpleDataTable(ch.streamId).map { Program(it.start + sh, it.end + sh, it.title, it.descr, it.hasArchive) }
            }.getOrDefault(emptyList()).also { xcEpgCache[ch.uid] = System.currentTimeMillis() to it }
            list = all.filter { it.end > dayStart && it.start < dayEnd }
        }
        if (list.isEmpty()) list = programs(ch, dayStart, dayEnd)
        list.sortedBy { it.start }
    }

    // ------------------------------------------------------------------ playback items
    private fun hasKnownExt(u: String): Boolean = u.substringBefore('?').lowercase().let { p -> listOf(".m3u8", ".ts", ".mp4", ".mkv", ".avi", ".mpd", ".mov", ".flv").any { p.endsWith(it) } }

    private val xcTsRe = Regex("^(https?://[^/]+/(?:live/)?[^/]+/[^/]+/\\d+)\\.ts((?:\\?.*)?)$")

    private val xcM3u8Re = Regex("^(https?://[^/]+/(?:live/)?[^/]+/[^/]+/\\d+)\\.m3u8((?:\\?.*)?)$")

    private fun m3uCandidates(u: String): List<Candidate> {
        val l = ArrayList<Candidate>()
        when {
            hasKnownExt(u) -> l += Candidate(u, label = "direct")
            "m3u8" in u.lowercase() -> { l += Candidate(u, forceHls = true, label = "hls"); l += Candidate(u) }
            else -> { l += Candidate(u); l += Candidate(u, forceHls = true, label = "hls") }
        }
        val m3 = xcM3u8Re.matchEntire(u)
        if (m3 != null) l += Candidate(m3.groupValues[1] + ".ts" + m3.groupValues[2], label = "ts")   // HLS link: also try the raw TS stream
        val m = xcTsRe.matchEntire(u)
        if (m != null) {   // Xtream-style .ts link: the same stream is usually also served as HLS
            l += Candidate(m.groupValues[1] + ".m3u8" + m.groupValues[2], label = "hls")
            l += Candidate(u, label = "ts-compat", tsCompat = true)
        } else if (u.substringBefore('?').lowercase().endsWith(".ts")) l += Candidate(u, label = "ts-compat", tsCompat = true)
        return l
    }

    suspend fun resolve(ch: ChannelEntity): PlayItem {
        val src = source(ch.sourceId)
        val set = settings.state.value
        val cands: List<Candidate> = if (src?.type == SourceType.XTREAM) {
            val u = urlEnc(src.username); val p = urlEnc(src.password)
            when (ch.kind) {
                K.LIVE -> {
                    val first = set.xtreamLiveExt; val second = if (first == "ts") "m3u8" else "ts"
                    listOf(first, second).map { Candidate("${src.base}/live/$u/$p/${ch.streamId}.$it", label = it) } +
                        Candidate("${src.base}/live/$u/$p/${ch.streamId}.ts", label = "ts-compat", tsCompat = true)
                }
                else -> listOf(Candidate("${src.base}/movie/$u/$p/${ch.streamId}.${ch.ext.ifBlank { "mp4" }}"))
            }
        } else m3uCandidates(ch.url)
        val pos = if (ch.kind != K.LIVE && set.resumeEnabled) db.user().historyOf(ch.uid)?.takeIf { it.durMs == 0L || it.posMs < it.durMs - 30_000 }?.posMs ?: 0 else 0
        return PlayItem(ch.uid, ch.name, ch.kind, cands, ua(src), ch.sourceId, ch.uid, logo = ch.logo, ext = ch.ext, startPositionMs = pos, channelUid = ch.uid)
    }

    suspend fun resolveEpisode(series: ChannelEntity, ep: Episode): PlayItem {
        val src = source(series.sourceId) ?: throw IptvException("המקור לא נמצא")
        val u = urlEnc(src.username); val p = urlEnc(src.password)
        val key = "e|${series.sourceId}|${ep.id}"
        val pos = if (settings.state.value.resumeEnabled) db.user().historyOf(key)?.takeIf { it.durMs == 0L || it.posMs < it.durMs - 30_000 }?.posMs ?: 0 else 0
        return PlayItem(key, series.name, "EPISODE", listOf(Candidate("${src.base}/series/$u/$p/${ep.id}.${ep.ext}")), ua(src), series.sourceId, ep.id,
            subtitle = "עונה ${ep.season} פרק ${ep.num} · ${ep.title}", logo = series.logo, ext = ep.ext, seriesUid = series.uid, startPositionMs = pos)
    }

    suspend fun resolveCatchup(ch: ChannelEntity, p: Program): PlayItem {
        val src = source(ch.sourceId)
        val s = settings.state.value
        val cands = CatchupEngine.candidates(ch, src, p.start, p.end, padAfterMin = s.catchupPadMin, hourOffset = s.catchupOffsetHours.toDouble(), prefer = catchupScheme(ch.sourceId))
        val key = "c|${ch.uid}|${p.start}"
        val pos = if (s.resumeEnabled) db.user().historyOf(key)?.takeIf { it.durMs == 0L || it.posMs < it.durMs - 30_000 }?.posMs ?: 0 else 0
        return PlayItem(key, ch.name, "CATCHUP", cands, ua(src), ch.sourceId, ch.uid, subtitle = "${p.title} · ${fmtDateTime(p.start)}",
            logo = ch.logo, catchStart = p.start, catchEnd = p.end, startPositionMs = pos, channelUid = ch.uid)
    }

    /** Rebuilds a PlayItem from a history row (resume / recently watched). */
    suspend fun resolveHistory(h: HistoryEntity): PlayItem? = when (h.kind) {
        "LIVE", "MOVIE" -> db.channels().get(h.refId)?.let { resolve(it) }
        "CATCHUP" -> db.channels().get(h.refId)?.let { resolveCatchup(it, Program(h.catchStart, h.catchEnd, h.subtitle.substringBefore(" · "))) }
        "EPISODE" -> {
            val src = source(h.sourceId)
            if (src == null) null else {
                val u = urlEnc(src.username); val p = urlEnc(src.password)
                PlayItem(h.key, h.title, "EPISODE", listOf(Candidate("${src.base}/series/$u/$p/${h.refId}.${h.ext}")), ua(src), h.sourceId, h.refId,
                    subtitle = h.subtitle, logo = h.logo, ext = h.ext, seriesUid = h.seriesUid, startPositionMs = h.posMs)
            }
        }
        else -> null
    }

    suspend fun recordHistory(it: PlayItem, pos: Long, dur: Long) {
        if (!settings.state.value.historyEnabled) return
        db.user().putHistory(HistoryEntity(it.key, it.sourceId, it.kind, it.refId, it.ext, it.title, it.subtitle, it.logo, pos, dur,
            System.currentTimeMillis(), it.seriesUid, it.catchStart, it.catchEnd))
    }

    // ------------------------------------------------------------------ VOD details
    suspend fun vodInfo(ch: ChannelEntity): VodInfo? = withContext(Dispatchers.IO) {
        val s = source(ch.sourceId)
        if (s?.type == SourceType.XTREAM) runCatching { XtreamClient(http, s, ua(s)).vodInfo(ch.streamId) }.getOrNull() else null
    }

    suspend fun seriesInfo(ch: ChannelEntity): SeriesInfo = withContext(Dispatchers.IO) {
        val s = source(ch.sourceId) ?: throw IptvException("המקור לא נמצא")
        try { XtreamClient(http, s, ua(s)).seriesInfo(ch.seriesId) } catch (e: Exception) { throw if (e is IptvException) e else IptvException(e.hebrew(), e) }
    }

    // ------------------------------------------------------------------ user data
    val user get() = db.user()
}
