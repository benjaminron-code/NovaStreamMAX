package com.advancediptv.app.player

import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import androidx.media3.common.*
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import com.advancediptv.app.catchup.Candidate
import com.advancediptv.app.data.ChannelEntity
import com.advancediptv.app.settings.AppSettings
import com.advancediptv.app.settings.SettingsStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Rewrites `utc` / `lutc` query values of playlist requests by the time elapsed since the first request of that playlist. */
internal class TimeAdvance {
    private val first = java.util.concurrent.ConcurrentHashMap<String, Long>()
    fun rewrite(spec: androidx.media3.datasource.DataSpec): androidx.media3.datasource.DataSpec {
        val u = spec.uri
        if (u.path?.lowercase()?.contains("m3u8") != true || u.getQueryParameter("utc") == null) return spec
        val key = u.buildUpon().clearQuery().build().toString()
        val d = (System.currentTimeMillis() - first.getOrPut(key) { System.currentTimeMillis() }) / 1000
        if (d <= 0) return spec
        val b = u.buildUpon().clearQuery()
        u.queryParameterNames.forEach { n ->
            val v = u.getQueryParameter(n) ?: ""
            b.appendQueryParameter(n, if ((n == "utc" || n == "lutc") && v.toLongOrNull() != null) (v.toLong() + d).toString() else v)
        }
        return spec.withUri(b.build())
    }
}

/** Everything the player needs to start an item. URLs are tried in order. */
data class PlayItem(
    val key: String, val title: String, val kind: String, val candidates: List<Candidate>, val userAgent: String,
    val sourceId: Long, val refId: String, val subtitle: String = "", val logo: String = "", val ext: String = "",
    val seriesUid: String = "", val catchStart: Long = 0, val catchEnd: Long = 0, val startPositionMs: Long = 0,
    val channelUid: String = "", val url: String = "",
    val headers: Map<String, String> = emptyMap(),
) { val isLive: Boolean get() = kind == "LIVE" }

data class PlayState(
    val item: PlayItem? = null, val loading: Boolean = false, val playing: Boolean = false, val error: String? = null,
    val message: String? = null, val candidateIndex: Int = 0, val retry: Int = 0, val reconnects: Int = 0,
    val positionMs: Long = 0, val durationMs: Long = 0, val seekable: Boolean = false, val tracksVersion: Int = 0,
    val online: Boolean = true,
)

/** Only values that are really measured from the player are present here. -1 / empty = not available. */
data class PlayStats(
    val bufferedMs: Long = 0, val playbackState: String = "", val bitrate: Int = -1, val width: Int = 0, val height: Int = 0,
    val fps: Float = -1f, val bandwidthBps: Long = -1, val dropped: Int = 0, val codec: String = "",
    val lowBufferEvents: Int = 0, val errors: Int = 0, val readyMs: Long = -1, val firstFrameMs: Long = -1, val vIn: Int = -1, val vOut: Int = -1, val vSkip: Int = 0, val vDrop: Int = 0, val decoder: String = "", val lastError: String = "", val url: String = "",
)

data class TrackOpt(val label: String, val selected: Boolean, val group: Tracks.Group?, val index: Int)

/**
 * Owns the single ExoPlayer instance. Features:
 *  - LoadControl built from the user's buffer profile (rebuilt automatically when settings change)
 *  - disk cache for VOD/catch-up, none for live
 *  - stall watchdog, exponential-backoff retry, candidate fallback, reconnect on network return
 *  - measured statistics for the overlay / diagnostics
 * Must be used from the main thread.
 */
class PlayerHub(
    private val ctx: Context, private val settings: SettingsStore, private val http: OkHttpClient, private val cacheMgr: CacheManager,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _player = MutableStateFlow<ExoPlayer?>(null)
    val playerFlow: StateFlow<ExoPlayer?> = _player.asStateFlow()
    private val _state = MutableStateFlow(PlayState()); val state: StateFlow<PlayState> = _state.asStateFlow()
    private val _stats = MutableStateFlow(PlayStats()); val stats: StateFlow<PlayStats> = _stats.asStateFlow()

    var historySink: (suspend (PlayItem, Long, Long) -> Unit)? = null
    var resolver: (suspend (ChannelEntity) -> PlayItem)? = null
    var queue: List<ChannelEntity> = emptyList(); private set
    var queueIndex = -1; private set

    private var sig = ""
    private var cfg: BufferConfig = BufferProfiles.preset(BufferProfiles.BALANCED)!!
    private val bandwidth = DefaultBandwidthMeter.Builder(ctx).build()
    private var retryJob: Job? = null
    private var ticker: Job? = null
    private var bufferingSince = 0L
    private var everReady = false
    private var lowBufFlag = false
    private var errors = 0; private var lowBufEvents = 0; private var lastError = ""; private var dropped = 0
    private var extraSubs: List<Triple<String, String, String>> = emptyList()  // uri, mime, language
    private var lastSave = 0L
    private var autoSubFor: String? = null
    private val _log = MutableStateFlow<List<String>>(emptyList()); val log: StateFlow<List<String>> = _log.asStateFlow()
    private var stuckSince = 0L; private var ladder = 0
    private var liveLike = false        // the current item is a growing/sliding (live-type) stream even though it is archive/VOD
    private var origCatchup: PlayItem? = null   // the catch-up item as the user chose it
    private var catchPlayed = 0L               // ms of archive actually played so far (survives re-requests)
    private var lastContAt = -1L
    var catchupBuilder: (suspend (PlayItem, Long) -> PlayItem?)? = null
    private var autoSw = false          // switched to the software video decoder because the hardware one never output a frame
    private fun logEv(m: String) { com.advancediptv.app.DebugLog.add("[${current?.kind ?: "-"}] $m"); _log.value = (_log.value + "+${System.currentTimeMillis() - tPlay}ms $m").takeLast(20) }
    private var tPlay = 0L; private var tReady = -1L; private var tFrame = -1L

    /** Prefers software video decoders (c2.android.*) – a workaround for hardware decoders that accept data but output no frames. */
    private val softwareFirst = androidx.media3.exoplayer.mediacodec.MediaCodecSelector { mime, secure, tunneling ->
        val all = androidx.media3.exoplayer.mediacodec.MediaCodecUtil.getDecoderInfos(mime, secure, tunneling)
        if (mime.startsWith("video/")) all.filter { it.softwareOnly }.ifEmpty { all } else all
    }

    private val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val netCb = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { scope.launch { onNetwork(true) } }
        override fun onLost(network: Network) { scope.launch { onNetwork(false) } }
    }
    private var netRegistered = false

    val current: PlayItem? get() = _state.value.item

    // ---------------------------------------------------------------- player lifecycle
    private fun signature(s: AppSettings, live: Boolean) = "${s.bufferConfig()}|${s.audioLang}|${s.subLang}|$live|${useSw(s)}"

    private fun useSw(s: AppSettings) = autoSw || s.videoDecoder == "software"

    private fun ensurePlayer(live: Boolean): ExoPlayer {
        val s = settings.state.value
        val want = signature(s, live)
        val existing = _player.value
        if (existing != null && want == sig) return existing
        existing?.release()
        val mem = (ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).memoryClass
        var base = BufferProfiles.sanitize(s.bufferConfig())
        // Live TV arrives in real time: waiting for a big start buffer only delays the picture. Built-in profiles
        // therefore start live streams after <=1.5s; the profile's min/max/after-rebuffer values still apply. Custom keeps your value.
        if (live && s.bufferProfile != BufferProfiles.CUSTOM) base = base.copy(startMs = minOf(base.startMs, 1500))
        cfg = base.copy(targetBytes = BufferManager.targetBytesFor(mem))
        val ts = DefaultTrackSelector(ctx)
        ts.setParameters(ts.buildUponParameters().apply {
            if (s.audioLang.isNotBlank() && s.audioLang != "auto") setPreferredAudioLanguage(s.audioLang)
            if (s.subLang.isNotBlank() && s.subLang != "off" && s.subLang != "any") setPreferredTextLanguage(s.subLang)
            if (s.subLang != "off") setSelectUndeterminedTextLanguage(true)
            if (cfg.capTo720p) setMaxVideoSize(1280, 720)
        })
        val p = ExoPlayer.Builder(ctx, DefaultRenderersFactory(ctx).setEnableDecoderFallback(true).apply { if (useSw(s)) setMediaCodecSelector(softwareFirst) })
            .setTrackSelector(ts).setLoadControl(BufferManager.loadControl(cfg)).setBandwidthMeter(bandwidth)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .setHandleAudioBecomingNoisy(true).build()
        p.addListener(listener)
        p.addAnalyticsListener(object : AnalyticsListener {
            override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) { dropped += droppedFrames }
            override fun onVideoDecoderInitialized(e: AnalyticsListener.EventTime, name: String, at: Long, ms: Long) = logEv("video decoder $name (${ms}ms)")
            override fun onAudioDecoderInitialized(e: AnalyticsListener.EventTime, name: String, at: Long, ms: Long) = logEv("audio decoder $name (${ms}ms)")
            override fun onVideoInputFormatChanged(e: AnalyticsListener.EventTime, f: Format, r: androidx.media3.exoplayer.DecoderReuseEvaluation?) = logEv("video ${f.sampleMimeType} ${f.width}x${f.height}")
            override fun onAudioInputFormatChanged(e: AnalyticsListener.EventTime, f: Format, r: androidx.media3.exoplayer.DecoderReuseEvaluation?) = logEv("audio ${f.sampleMimeType} ${f.channelCount}ch ${f.sampleRate}Hz")
            override fun onRenderedFirstFrame(e: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) = logEv("first frame rendered")
            override fun onAudioSinkError(e: AnalyticsListener.EventTime, ex: Exception) = logEv("audio sink error: ${ex.javaClass.simpleName}")
            override fun onAudioUnderrun(e: AnalyticsListener.EventTime, bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) = logEv("audio underrun")
            override fun onVideoCodecError(e: AnalyticsListener.EventTime, ex: Exception) = logEv("video codec error: ${ex.javaClass.simpleName}")
            override fun onAudioCodecError(e: AnalyticsListener.EventTime, ex: Exception) = logEv("audio codec error: ${ex.javaClass.simpleName}")
            override fun onPlaybackStateChanged(e: AnalyticsListener.EventTime, state: Int) = logEv("state " + when (state) { 1 -> "IDLE"; 2 -> "BUFFERING"; 3 -> "READY"; else -> "ENDED" })
            override fun onTracksChanged(e: AnalyticsListener.EventTime, tracks: Tracks) {
                val sb = tracks.groups.joinToString(" ") { g ->
                    val t = when (g.type) { C.TRACK_TYPE_VIDEO -> "V"; C.TRACK_TYPE_AUDIO -> "A"; C.TRACK_TYPE_TEXT -> "T"; else -> "?" }
                    "$t${g.length}" + (if (g.isSelected) "*" else "") + (if (!g.isSupported) "(unsupported)" else "")
                }
                logEv("tracks $sb")
            }
        })
        sig = want
        _player.value = p
        if (!netRegistered) { runCatching { cm.registerDefaultNetworkCallback(netCb); netRegistered = true } }
        startTicker()
        return p
    }

    /** Re-reads settings; when buffer/track settings changed the player is rebuilt and the current item resumes. */
    fun applySettings() {
        val s = settings.state.value
        if (_player.value != null && signature(s, current?.isLive == true) != sig) {
            val it = current; val pos = _player.value?.currentPosition ?: 0
            if (it != null) startCandidate(it, _state.value.candidateIndex, if (it.isLive) 0 else pos)
            else { _player.value?.release(); _player.value = null; sig = "" }
        }
    }

    fun release() {
        retryJob?.cancel(); ticker?.cancel()
        saveProgress(force = true)
        _player.value?.release(); _player.value = null; sig = ""
        if (netRegistered) { runCatching { cm.unregisterNetworkCallback(netCb) }; netRegistered = false }
        _state.value = PlayState()
    }

    // ---------------------------------------------------------------- playback API
    /** Plays [list] starting at [index]; next()/prev() move within the list. */
    fun playQueue(list: List<ChannelEntity>, index: Int) {
        queue = list; queueIndex = index
        val ch = list.getOrNull(index) ?: return
        scope.launch { resolver?.invoke(ch)?.let { play(it) } }
    }

    fun next() = step(+1)
    fun prev() = step(-1)
    private fun step(d: Int) {
        if (queue.size < 2) return
        queueIndex = (queueIndex + d + queue.size) % queue.size
        val ch = queue[queueIndex]
        scope.launch { resolver?.invoke(ch)?.let { play(it) } }
    }

    fun play(item: PlayItem) {
        saveProgress(force = true)
        retryJob?.cancel(); extraSubs = emptyList(); autoSubFor = null
        _player.value?.let { p -> p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_TEXT).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false).build() }
        if (item.candidates.isEmpty()) {
            _state.value = PlayState(item = item, error = "לא נמצאה כתובת ניגון עבור הפריט (הספק אינו תומך או חסר מידע)")
            return
        }
        _state.value = PlayState(item = item, loading = true, online = _state.value.online)
        errors = 0; lowBufEvents = 0; lastError = ""; dropped = 0
        com.advancediptv.app.DebugLog.add("play kind=${item.kind} urls=${item.candidates.size}")
        tPlay = System.currentTimeMillis(); tReady = -1; tFrame = -1; ladder = 0; stuckSince = 0; liveLike = false; autoSw = false; origCatchup = if (item.kind == "CATCHUP") item else null; catchPlayed = 0; prefetchFails = 0; lastContAt = -1; _log.value = emptyList()
        if (item.kind == "CATCHUP") logEv("catch-up start=${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.ROOT).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(item.catchStart))} UTC, ${(item.catchEnd - item.catchStart) / 60000}min, ${item.candidates.size} urls")
        if (item.isLive) scope.launch(Dispatchers.IO) { historySink?.invoke(item, 0, 0) }
        if (item.kind == "CATCHUP" && item.startPositionMs > 30_000 && catchupBuilder != null) {
            _state.value = _state.value.copy(durationMs = item.catchEnd - item.catchStart, seekable = true)
            restartCatchupAt(item.startPositionMs)
        } else startCandidate(item, 0, if (item.kind == "CATCHUP") 0 else item.startPositionMs)
    }

    private fun startCandidate(item: PlayItem, idx: Int, startPos: Long) {
        val p = ensurePlayer(item.isLive)
        val cand = item.candidates[idx.coerceIn(0, item.candidates.lastIndex)]
        everReady = false; bufferingSince = System.currentTimeMillis(); resetHandoff()
        _state.value = _state.value.copy(item = item, candidateIndex = idx, loading = true, error = null, message = null)
        _stats.value = _stats.value.copy(url = "")  // never show URLs (may include credentials)
        p.setMediaSource(mediaSource(item, cand), if (item.isLive || (startPos <= 0 && item.kind != "CATCHUP")) C.TIME_UNSET else startPos)   // archive served as a live-type window: start at the window start, not ~3 segments before its end
        p.prepare(); p.playWhenReady = true
    }

    private fun mediaSource(item: PlayItem, c: Candidate): MediaSource {
        val s = settings.state.value
        val client = http.newBuilder().connectTimeout(cfg.loadTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(cfg.loadTimeoutMs.toLong(), TimeUnit.MILLISECONDS).build()
        val upstream = OkHttpDataSource.Factory(client).setUserAgent(item.userAgent).apply { if (item.headers.isNotEmpty()) setDefaultRequestProperties(item.headers) }
        val net: DataSource.Factory =
            if (s.cacheEnabled && !item.isLive)
                CacheDataSource.Factory().setCache(cacheMgr.get(s.cacheMb)).setUpstreamDataSourceFactory(upstream)
                    .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            else upstream
        // DefaultDataSource adds content:// and file:// support (external subtitle files) on top of the network source
        val base: DataSource.Factory = androidx.media3.datasource.DefaultDataSource.Factory(ctx, net)
        val dsf: DataSource.Factory = base
        // Many IPTV encoders never send IDR frames (only recovery-point I-frames). Without FLAG_ALLOW_NON_IDR_KEYFRAMES the
        // sample queue drops every frame while waiting for an IDR, so the decoder gets no input and playback never starts.
        val tsFlags = DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
            (if (c.tsCompat) DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS else 0)
        val extractors = DefaultExtractorsFactory().setTsExtractorFlags(tsFlags)
        val policy = DefaultLoadErrorHandlingPolicy(cfg.maxRetries.coerceIn(1, 8))
        val factory = DefaultMediaSourceFactory(dsf, extractors).setLoadErrorHandlingPolicy(policy)
        val mi = MediaItem.Builder().setUri(c.url).apply {
            if (c.forceHls) setMimeType(MimeTypes.APPLICATION_M3U8)
            if (item.kind == "CATCHUP") setLiveConfiguration(MediaItem.LiveConfiguration.Builder().setMinPlaybackSpeed(1f).setMaxPlaybackSpeed(1f).build())
            if (extraSubs.isNotEmpty()) setSubtitleConfigurations(extraSubs.map { (u, m, l) ->
                MediaItem.SubtitleConfiguration.Builder(android.net.Uri.parse(u)).setMimeType(m).setLanguage(l)
                    .setSelectionFlags(if (l == settings.state.value.subLang) C.SELECTION_FLAG_DEFAULT else 0).build()
            })
        }.build()
        val isHls = c.forceHls || androidx.media3.common.util.Util.inferContentType(android.net.Uri.parse(c.url)) == C.CONTENT_TYPE_HLS
        logEv("source ${if (isHls) "hls" else "progressive"} ${c.label} flags=$tsFlags")
        // HLS has its own extractor factory: the TS flags must be passed to it explicitly
        return if (isHls) androidx.media3.exoplayer.hls.HlsMediaSource.Factory(dsf)
            .setExtractorFactory(androidx.media3.exoplayer.hls.DefaultHlsExtractorFactory(tsFlags, true))
            .apply { if (item.kind == "CATCHUP") setPlaylistTrackerFactory { d, pol, parser -> androidx.media3.exoplayer.hls.playlist.DefaultHlsPlaylistTracker(d, pol, parser, 30.0) } }
            .setLoadErrorHandlingPolicy(policy).createMediaSource(mi)
        else factory.createMediaSource(mi)
    }

    /** Adds an external subtitle file/URL (SRT/VTT/SSA) and resumes at the same position. */
    fun addSubtitle(uri: String, mime: String) {
        val it = current ?: return; val p = _player.value ?: return
        extraSubs = extraSubs + Triple(uri, mime, "he")
        startCandidate(it, _state.value.candidateIndex, p.currentPosition)
    }

    fun togglePlay() { _player.value?.let { if (it.isPlaying) it.pause() else { if (it.playbackState == Player.STATE_IDLE) reconnect("manual") else it.play() } } }
    fun pause() { _player.value?.pause() }
    fun seekBy(ms: Long) { if (origCatchup != null) { restartCatchupAt(catchPlayed + ms); return }; _player.value?.let { if (it.isCurrentMediaItemSeekable) it.seekTo((it.currentPosition + ms).coerceIn(0, if (it.duration > 0) it.duration else Long.MAX_VALUE)) } }
    fun seekTo(ms: Long) { if (origCatchup != null) { restartCatchupAt(ms); return }; _player.value?.let { if (it.isCurrentMediaItemSeekable) it.seekTo(ms) } }

    fun stop() {
        saveProgress(force = true)
        retryJob?.cancel()
        _player.value?.let { it.stop(); it.clearMediaItems() }
        _state.value = PlayState(online = _state.value.online)
    }

    // ---------------------------------------------------------------- recovery
    /** Re-opens the current candidate (keeps position for non-live items). Counted in diagnostics. */
    fun reconnect(reason: String) {
        val it = current ?: return; val p = _player.value ?: return
        if (origCatchup != null && everReady && catchupBuilder != null) { restartCatchupAt(catchPlayed); return }
        val pos = if (it.isLive || liveLike || !everReady) 0L else p.currentPosition
        logEv("reconnect ($reason) at ${pos}ms")
        _state.value = _state.value.copy(reconnects = _state.value.reconnects + 1, message = "מתחבר מחדש…")
        startCandidate(it, _state.value.candidateIndex, pos)
    }

    /**
     * Some providers serve an archive as a short, static HLS playlist (~30s) that never grows. Instead of failing or
     * restarting from the beginning, ask the provider again starting exactly where playback stopped.
     */
    private fun continueCatchup(why: String): Boolean {
        val orig = origCatchup ?: return false
        if (catchupBuilder == null || orig.catchEnd - (orig.catchStart + catchPlayed) < 15_000) return false
        val now = System.currentTimeMillis()
        if (lastContAt > 0 && now - lastContAt < 4000 && catchPlayed - lastContPlayed < 1500) return false   // no progress: give up
        lastContAt = now; lastContPlayed = catchPlayed
        logEv("archive window ended ($why) -> continuing from +${catchPlayed / 1000}s")
        restartCatchupAt(catchPlayed + 250)   // +250ms: providers snap the start back to a segment boundary; never land just before one
        return true
    }

    /** Archive seek/resume: ask the provider for the programme again, starting [target] ms after its beginning. */
    fun restartCatchupAt(target: Long) {
        val orig = origCatchup ?: return; val b = catchupBuilder ?: return
        val total = (orig.catchEnd - orig.catchStart).coerceAtLeast(1)
        val t = target.coerceIn(0, (total - 15_000).coerceAtLeast(0))
        catchPlayed = t
        logEv("archive: start from +${t / 1000}s")
        _state.value = _state.value.copy(loading = true, message = "טוען מהנקודה שנבחרה…", error = null, retry = 0, positionMs = t, durationMs = total, seekable = true)
        retryJob?.cancel()
        retryJob = scope.launch {
            val next = b(orig, orig.catchStart + t)
            if (next == null || next.candidates.isEmpty()) { _state.value = _state.value.copy(loading = false, message = null, error = "לא ניתן לטעון את הארכיון מנקודה זו"); return@launch }
            startCandidate(next.copy(key = orig.key, subtitle = orig.subtitle, catchStart = orig.catchStart, catchEnd = orig.catchEnd, startPositionMs = 0), 0, 0)
        }
    }
    private var lastContPlayed = 0L

    // ---- seamless hand-over between short archive windows ----
    private var prefetched = false; private var pendingOffset = 0L; private var bufMax = 0L; private var lastGrowAt = 0L; private var dryingSince = 0L
    private var handing = false; private var prefetchFails = 0; private var lastPosTick = -1L
    private fun resetHandoff() { prefetched = false; handing = false; lastPosTick = -1; bufMax = 0; lastGrowAt = System.currentTimeMillis(); dryingSince = 0 }

    /**
     * The provider serves archives as ~30s windows. Once the current window is fully loaded we already request the next
     * one, let ExoPlayer preload it, and switch the moment the first window runs dry – no re-prepare, no spinner.
     */
    private fun handoffTick(p: ExoPlayer, now: Long) {
        val oc = origCatchup ?: return
        val buf = p.totalBufferedDuration
        if (buf > bufMax + 300) { bufMax = buf; lastGrowAt = now }
        val total = oc.catchEnd - oc.catchStart
        val prefetchOn = settings.state.value.archivePrefetch && prefetchFails < 2
        if (!prefetched) {
            if (prefetchOn && p.isPlaying && now - lastGrowAt > 4000 && buf > 2000 && total - (catchPlayed + buf) > 20_000 && catchupBuilder != null) {
                prefetched = true
                val offset = catchPlayed + buf
                scope.launch {
                    val next = catchupBuilder?.invoke(oc, oc.catchStart + offset + 250)
                    val cand = next?.candidates?.let { c -> c.getOrNull(_state.value.candidateIndex) ?: c.firstOrNull() }
                    if (next == null || cand == null || _player.value !== p || origCatchup !== oc) return@launch
                    pendingOffset = offset
                    p.setPreloadConfiguration(ExoPlayer.PreloadConfiguration(8_000_000L))
                    p.addMediaSource(mediaSource(next.copy(kind = "CATCHUP"), cand))
                    logEv("archive: next window prefetched (+${offset / 1000}s)")
                }
            }
        } else if (p.mediaItemCount > 1 && buf < 700 && !handing) {
            val tl = p.currentTimeline
            if (tl.windowCount < 2 || tl.getWindow(1, Timeline.Window()).isPlaceholder) {   // 2nd connection refused / too slow -> single-connection fallback
                prefetchFails++; prefetched = false
                logEv("archive: prefetch not ready (fail #$prefetchFails) -> single connection")
                p.removeMediaItems(1, p.mediaItemCount)
            } else {
                handing = true
                scope.launch {
                    delay((buf - 120).coerceAtLeast(0))   // play the current window to its very end
                    if (_player.value !== p || origCatchup !== oc || p.mediaItemCount < 2 || p.currentMediaItemIndex != 0) { handing = false; return@launch }
                    val w0 = Timeline.Window(); val w1 = Timeline.Window()
                    p.currentTimeline.getWindow(0, w0); p.currentTimeline.getWindow(1, w1)
                    // exact continuation by programme-date-time when the stream carries it (no repeated / skipped frames)
                    val target = if (w0.windowStartTimeMs != C.TIME_UNSET && w1.windowStartTimeMs != C.TIME_UNSET) w0.windowStartTimeMs + p.currentPosition - w1.windowStartTimeMs else -1L
                    if (target in 1..20_000) { pendingOffset = catchPlayed; logEv("archive: hand-over by timestamp (+${target}ms into next window)"); p.seekTo(1, target) }
                    else { logEv("archive: gapless hand-over"); p.seekToNextMediaItem() }
                }
            }
        }
        // single-connection mode (no 2nd link): no tricks - when the window runs dry it is simply re-requested (a few seconds delay)
        // safety net: window dried up and nothing was queued -> classic re-request
        if (p.playbackState == Player.STATE_BUFFERING && buf < 500 && p.mediaItemCount <= 1) {
            if (dryingSince == 0L) dryingSince = now
            else if (now - dryingSince > 3000) { dryingSince = 0; continueCatchup("dry") }
        } else dryingSince = 0
    }

    private fun onPlayerError(e: PlaybackException) {
        val it = current ?: return
        if (it.kind == "CATCHUP" && everReady) { if (prefetched) prefetchFails++; if (continueCatchup(e.errorCodeName)) return }
        errors++; lastError = describe(e)
        val st = _state.value
        val p = _player.value
        val pos = if (it.isLive || liveLike || !everReady) 0L else (p?.currentPosition ?: 0)
        // 4xx responses will not fix themselves: go straight to the next candidate
        val http = (e.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode ?: 0
        val hopeless = http in 400..499 && http != 408 && http != 429
        when {
            !everReady && st.candidateIndex + 1 < it.candidates.size -> {   // never loaded: try the alternate URL right away
                _state.value = st.copy(retry = 0, candidateIndex = st.candidateIndex + 1, message = "מנסה כתובת חלופית…")
                startCandidate(it, st.candidateIndex + 1, pos)
            }
            !hopeless && st.retry < cfg.maxRetries -> {
                val n = st.retry + 1
                val wait = minOf(1000L shl (n - 1), 8000L)
                _state.value = st.copy(retry = n, reconnects = st.reconnects + 1, loading = true, error = null,
                    message = "תקלה בניגון – ניסיון $n מתוך ${cfg.maxRetries}…")
                retryJob?.cancel()
                retryJob = scope.launch { delay(wait); startCandidate(it, _state.value.candidateIndex, pos) }
            }
            st.candidateIndex + 1 < it.candidates.size -> {
                _state.value = st.copy(retry = 0, candidateIndex = st.candidateIndex + 1, message = "מנסה כתובת חלופית…")
                startCandidate(it, st.candidateIndex + 1, pos)
            }
            else -> _state.value = st.copy(loading = false, playing = false, error = describe(e), message = null)
        }
    }

    private fun onNetwork(up: Boolean) {
        com.advancediptv.app.DebugLog.add("network " + if (up) "up" else "down")
        _state.value = _state.value.copy(online = up)
        if (up) {
            val st = _state.value
            if (current != null && (st.error != null || (st.loading && !everReady) || _player.value?.playbackState == Player.STATE_IDLE)) {
                _state.value = st.copy(retry = 0, error = null); reconnect("network")
            }
        }
    }

    // ---------------------------------------------------------------- listener / ticker
    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(state: Int) {
            val p = _player.value ?: return
            when (state) {
                Player.STATE_BUFFERING -> { bufferingSince = System.currentTimeMillis(); _state.value = _state.value.copy(loading = true) }
                Player.STATE_READY -> {
                    if (tReady < 0) tReady = System.currentTimeMillis() - tPlay
                    everReady = true
                    if (p.isCurrentMediaItemLive || p.isCurrentMediaItemDynamic) { if (!liveLike && current?.isLive == false) logEv("archive is served as a live-type stream: no resume/seek-back on reconnect"); liveLike = true }
                    _state.value = _state.value.copy(loading = false, error = null, message = null, retry = 0,
                        durationMs = origCatchup?.let { o -> o.catchEnd - o.catchStart } ?: if (p.duration > 0 && !p.isCurrentMediaItemLive) p.duration else 0, seekable = origCatchup != null || p.isCurrentMediaItemSeekable)
                }
                Player.STATE_ENDED -> {
                    if (current?.kind == "CATCHUP" && continueCatchup("ended")) return
                    _state.value = _state.value.copy(loading = false)
                    current?.let { if (!it.isLive) scope.launch { historySink?.invoke(it, 0, 0) } }
                }
            }
        }
        override fun onIsPlayingChanged(isPlaying: Boolean) { _state.value = _state.value.copy(playing = isPlaying) }
        override fun onPlayerError(error: PlaybackException) { logEv("ERROR ${error.errorCodeName}" + ((error.cause as? HttpDataSource.InvalidResponseCodeException)?.let { " http=${it.responseCode}" } ?: "") + " ${error.cause?.javaClass?.simpleName ?: ""}"); this@PlayerHub.onPlayerError(error) }
        override fun onTracksChanged(tracks: Tracks) {
            _state.value = _state.value.copy(tracksVersion = _state.value.tracksVersion + 1)
            autoSelectSubtitle(tracks)
        }
        override fun onVideoSizeChanged(videoSize: VideoSize) {}
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val p = _player.value ?: return
            if (origCatchup != null && prefetched && p.currentMediaItemIndex > 0) {
                catchPlayed = pendingOffset
                val idx = p.currentMediaItemIndex
                scope.launch { _player.value?.removeMediaItems(0, idx) }
                resetHandoff(); lastContAt = -1
                logEv("archive: hand-over done at +${catchPlayed / 1000}s")
            }
        }
        override fun onRenderedFirstFrame() { if (tFrame < 0) tFrame = System.currentTimeMillis() - tPlay }
    }

    /** Turns subtitles on automatically (unless "off"): any track in the preferred language, else the first real one. */
    private fun autoSelectSubtitle(tracks: Tracks) {
        val s = settings.state.value; val key = current?.key ?: return
        if (s.subLang == "off" || autoSubFor == key) return
        val groups = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
        if (groups.isEmpty()) return
        autoSubFor = key
        if (groups.any { it.isSelected } || textDisabled()) return
        val opts = tracks(C.TRACK_TYPE_TEXT)
        val real = opts.filter { it.group?.getTrackFormat(it.index)?.sampleMimeType != MimeTypes.APPLICATION_CEA608 }
        val pick = (real.ifEmpty { opts }).let { l -> l.firstOrNull { o -> o.group?.getTrackFormat(o.index)?.language == s.subLang } ?: l.firstOrNull() }
        pick?.let { selectTrack(C.TRACK_TYPE_TEXT, it) }
    }

    private fun startTicker() {
        ticker?.cancel()
        ticker = scope.launch {
            while (isActive) {
                delay(500)
                val p = _player.value ?: continue
                val it = current
                val now = System.currentTimeMillis()
                val buffering = p.playbackState == Player.STATE_BUFFERING
                // stall watchdog: initial load always; mid-stream only when the user chose "reconnect"
                if (it != null && buffering && p.totalBufferedDuration < 1500 && now - bufferingSince > (if (everReady) cfg.loadTimeoutMs else minOf(cfg.loadTimeoutMs, 9000)) && _state.value.error == null &&
                    (!everReady || cfg.rebufferMode == "reconnect") && _state.value.online) {
                    bufferingSince = now
                    errors++; lastError = "תקיעה – לא התקבל מידע ${cfg.loadTimeoutMs / 1000} שניות"
                    val st = _state.value
                    if (!everReady && st.candidateIndex + 1 < it.candidates.size) { _state.value = st.copy(retry = 0); startCandidate(it, st.candidateIndex + 1, 0) }
                    else if (st.retry < cfg.maxRetries) { _state.value = st.copy(retry = st.retry + 1); reconnect("stall") }
                    else if (st.candidateIndex + 1 < it.candidates.size) { _state.value = st.copy(retry = 0); startCandidate(it, st.candidateIndex + 1, 0) }
                    else _state.value = st.copy(loading = false, error = "השידור אינו מגיב. בדוק את החיבור או נסה ערוץ אחר")
                }
                if (it?.kind == "CATCHUP") {   // real player progress (exact); 500ms estimate only when the position is not comparable
                    val cp = p.currentPosition; val d = cp - lastPosTick
                    if (lastPosTick >= 0 && d in 1..1500) catchPlayed += d else if (p.isPlaying) catchPlayed += 500
                    lastPosTick = cp
                }
                if (it?.kind == "CATCHUP" && everReady && origCatchup != null) handoffTick(p, now)
                val buf = p.totalBufferedDuration
                // data is buffered but the player never becomes READY -> a renderer/decoder is stuck, not the network
                if (it != null && buffering && buf >= 1500 && _state.value.error == null) {
                    if (stuckSince == 0L) stuckSince = now
                    val stuck = now - stuckSince
                    val stNow = _state.value
                    if (stuck > 5000 && stNow.candidateIndex + 1 < it.candidates.size) {
                        logEv("stuck: buffered ${buf}ms but not READY -> trying alternate URL (${it.candidates[stNow.candidateIndex + 1].label.ifEmpty { "alt" }})")
                        stuckSince = 0; ladder = 0; _state.value = stNow.copy(retry = 0); startCandidate(it, stNow.candidateIndex + 1, 0)
                    } else if (!useSw(settings.state.value) && stuck > 5000 && stNow.candidateIndex + 1 >= it.candidates.size && (p.videoDecoderCounters?.queuedInputBufferCount ?: 0) > 0) {
                        autoSw = true; stuckSince = 0; ladder = 0
                        logEv("stuck: hardware decoder outputs no frames (in=${p.videoDecoderCounters?.queuedInputBufferCount} out=${p.videoDecoderCounters?.renderedOutputBufferCount}) -> switching to software decoder")
                        startCandidate(it, stNow.candidateIndex, 0)
                    } else if (ladder == 0 && stuck > 4000) {
                        ladder = 1; logEv("stuck: buffered ${buf}ms but not READY -> disabling text track")
                        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
                    } else if (ladder == 1 && stuck > 8000) {
                        ladder = 2
                        val st = _state.value
                        if (st.candidateIndex + 1 < it.candidates.size) { logEv("stuck: trying alternate URL"); stuckSince = 0; _state.value = st.copy(retry = 0); startCandidate(it, st.candidateIndex + 1, 0) }
                    } else if (ladder == 2 && stuck > 12000) {
                        ladder = 3; logEv("stuck: disabling audio to check the audio renderer")
                        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build()
                    }
                } else stuckSince = 0
                if (p.isPlaying && it?.isLive == true) { // count low-buffer episodes (measured)
                    if (buf < 400 && !lowBufFlag) { lowBufFlag = true; lowBufEvents++ } else if (buf > 1500) lowBufFlag = false
                }
                val f = p.videoFormat
                val vc = p.videoDecoderCounters?.also { c -> c.ensureUpdated() }
                _stats.value = PlayStats(
                    bufferedMs = buf, playbackState = when (p.playbackState) { Player.STATE_IDLE -> "IDLE"; Player.STATE_BUFFERING -> "BUFFERING"; Player.STATE_READY -> if (p.isPlaying) "PLAYING" else "PAUSED"; else -> "ENDED" },
                    bitrate = f?.bitrate?.takeIf { it > 0 } ?: -1, width = f?.width ?: 0, height = f?.height ?: 0,
                    fps = f?.frameRate?.takeIf { it > 0 } ?: -1f, bandwidthBps = bandwidth.bitrateEstimate.takeIf { it > 0 } ?: -1,
                    dropped = dropped, codec = f?.sampleMimeType?.substringAfter('/') ?: "", lowBufferEvents = lowBufEvents,
                    errors = errors, lastError = lastError, readyMs = tReady, firstFrameMs = tFrame,
                    vIn = vc?.queuedInputBufferCount ?: -1, vOut = vc?.renderedOutputBufferCount ?: -1, vSkip = vc?.skippedOutputBufferCount ?: 0, vDrop = vc?.droppedBufferCount ?: 0,
                    decoder = if (useSw(settings.state.value)) "software" else "hardware",
                )
                val st = _state.value
                val oc = origCatchup
                val pos = if (oc != null) catchPlayed.coerceAtMost(oc.catchEnd - oc.catchStart) else p.currentPosition
                val dur = if (oc != null) oc.catchEnd - oc.catchStart else if (p.duration > 0 && it?.isLive == false && !liveLike) p.duration else 0
                if (pos / 500 != st.positionMs / 500 || dur != st.durationMs || (oc != null && !st.seekable)) _state.value = st.copy(positionMs = pos, durationMs = dur, seekable = st.seekable || oc != null)
                if (it != null && !it.isLive && p.isPlaying) saveProgress(false)
            }
        }
    }

    private fun saveProgress(force: Boolean) {
        val it = current ?: return; val p = _player.value ?: return
        val now = System.currentTimeMillis()
        if (!force && now - lastSave < 10_000) return
        lastSave = now
        if (it.isLive) return
        val oc = origCatchup
        val pos = if (oc != null) catchPlayed else if (liveLike) 0L else p.currentPosition
        val dur = if (oc != null) oc.catchEnd - oc.catchStart else if (liveLike) 0L else p.duration.coerceAtLeast(0)
        scope.launch(Dispatchers.IO) { historySink?.invoke(it, pos, dur) }
    }

    private fun subMime(u: String): String = u.substringBefore('?').lowercase().let { if (it.endsWith("vtt")) "text/vtt" else if (it.endsWith("ass") || it.endsWith("ssa")) "text/x-ssa" else "application/x-subrip" }
    private fun langOf(l: String): String = mapOf("heb" to "he", "eng" to "en", "ara" to "ar", "rus" to "ru", "fra" to "fr", "fre" to "fr", "spa" to "es", "tur" to "tr", "ger" to "de", "deu" to "de", "ita" to "it", "por" to "pt").getOrDefault(l.lowercase(), l)

    // ---------------------------------------------------------------- tracks
    fun tracks(type: Int): List<TrackOpt> {
        val p = _player.value ?: return emptyList()
        val out = ArrayList<TrackOpt>()
        p.currentTracks.groups.filter { it.type == type }.forEach { g ->
            for (i in 0 until g.length) {
                if (!g.isTrackSupported(i)) continue
                val f = g.getTrackFormat(i)
                val lang = f.language?.takeIf { it != "und" }?.let { Locale(it).getDisplayLanguage(Locale("he")) }
                val label = listOfNotNull(f.label, lang, if (type == C.TRACK_TYPE_AUDIO && f.channelCount > 0) "${f.channelCount}ch" else null,
                    f.sampleMimeType?.substringAfter('/')?.uppercase()).distinct().joinToString(" · ").ifEmpty { "רצועה ${out.size + 1}" }
                out += TrackOpt(label, g.isTrackSelected(i), g, i)
            }
        }
        return out
    }

    fun textDisabled(): Boolean = _player.value?.trackSelectionParameters?.disabledTrackTypes?.contains(C.TRACK_TYPE_TEXT) == true

    fun selectTrack(type: Int, opt: TrackOpt?) {
        val p = _player.value ?: return
        val b = p.trackSelectionParameters.buildUpon().clearOverridesOfType(type)
        if (opt == null) { if (type == C.TRACK_TYPE_TEXT) b.setTrackTypeDisabled(type, true) }
        else { b.setTrackTypeDisabled(type, false); b.addOverride(TrackSelectionOverride(opt.group!!.mediaTrackGroup, opt.index)) }
        p.trackSelectionParameters = b.build()
    }

    // ---------------------------------------------------------------- helpers
    private fun describe(e: PlaybackException): String {
        val http = (e.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
        return when {
            http == 404 -> "התוכן אינו זמין בשרת (404) – ייתכן שאינו קיים בארכיון הספק"
            http == 401 || http == 403 -> "אין הרשאה לצפות בתוכן (קוד $http) – בדוק פרטי חשבון/מגבלת חיבורים"
            http != null -> "השרת החזיר שגיאה $http"
            e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "בעיית רשת – לא ניתן להתחבר לשידור"
            e.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
                e.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ||
                e.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED -> "פורמט הזרם פגום או אינו נתמך"
            e.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED || e.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ->
                "שגיאת פענוח וידאו/אודיו במכשיר"
            else -> "שגיאת ניגון (${e.errorCodeName})"
        }
    }
}
