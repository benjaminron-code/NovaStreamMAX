package com.advancediptv.app.catchup

import com.advancediptv.app.data.*
import java.text.SimpleDateFormat
import java.util.*

/** A concrete URL to try. `forceHls` sets the HLS mime type for extension-less URLs. */
data class Candidate(val url: String, val forceHls: Boolean = false, val label: String = "", val tsCompat: Boolean = false)

/** Result of resolving what the user may watch from the archive. */
data class ArchiveWindow(val providerDays: Int, val userDays: Int, val providerKnown: Boolean) {
    /** Days actually offered = min(user selection, provider support). */
    val effectiveDays: Int get() = minOf(providerDays, userDays).coerceAtLeast(0)
}

/**
 * Catch-up (archive) engine.
 *
 * Builds playback URLs for past programmes for the main scheme families found in the wild:
 *  - Xtream Codes  : /timeshift/{u}/{p}/{minutes}/{YYYY-MM-DD:HH-mm}/{id}.ts  and  streaming/timeshift.php
 *  - M3U "default" : catchup-source template with ${start}/${end}/{utc}/{lutc}/{duration}/{Y}{m}{d}{H}{M}{S}...
 *  - M3U "append"  : stream URL + catchup-source
 *  - M3U "shift"   : ?utc=START&lutc=NOW
 *  - M3U "flussonic"/"fs" : /archive-START-DURATION.m3u8 style paths
 *  - M3U "xc"      : Xtream style derived from a /live/user/pass/id URL
 *
 * Providers differ, so several candidates are returned in priority order; the player falls back through them.
 */
object CatchupEngine {

    fun window(ch: ChannelEntity, userDays: Int, fallbackProviderDays: Int): ArchiveWindow {
        val d = ch.catchupDays
        return when {
            d > 0 -> ArchiveWindow(d, userDays, true)
            d < 0 -> ArchiveWindow(fallbackProviderDays, userDays, false)
            else -> ArchiveWindow(0, userDays, true)
        }
    }

    /** A programme is available if it already ended and started within the effective window. */
    fun isAvailable(p: Program, w: ArchiveWindow, now: Long): Boolean =
        p.end <= now && p.start >= now - w.effectiveDays * DAY && (p.hasArchive != false)

    fun supported(ch: ChannelEntity) = ch.kind == K.LIVE && ch.catchupDays != 0

    fun candidates(
        ch: ChannelEntity, src: Source?, start: Long, end: Long, now: Long = System.currentTimeMillis(),
        padAfterMin: Int = 0, hourOffset: Double = 0.0, liveExt: String = "ts", prefer: String? = null,
    ): List<Candidate> {
        val realEnd = end + padAfterMin * 60_000L
        val durSec = ((realEnd - start) / 1000).coerceAtLeast(60)
        val shifted = start + (hourOffset * HOUR).toLong()
        val e = realEnd + (hourOffset * HOUR).toLong()
        val declared = if (src?.type == SourceType.XTREAM) xtream(ch, src, shifted, durSec) else m3u(ch, shifted, e, now, durSec)
        if (prefer == null) return declared
        // the user picked (via the archive format test) a scheme that is known to work for this provider: it goes first
        val all = declared + (if (src?.type == SourceType.XTREAM) emptyList() else extras(ch, shifted, e, now, durSec)).filter { x -> declared.none { it.url == x.url } }
        return all.sortedBy { if (it.label == prefer) 0 else 1 }
    }

    /** Every scheme we know how to build, declared or not – used by the archive format test. */
    fun probeCandidates(ch: ChannelEntity, src: Source?, start: Long, end: Long, now: Long = System.currentTimeMillis()): List<Candidate> {
        val durSec = ((end - start) / 1000).coerceAtLeast(60)
        val declared = if (src?.type == SourceType.XTREAM) xtream(ch, src, start, durSec) else m3u(ch, start, end, now, durSec)
        val more = if (src?.type == SourceType.XTREAM) emptyList() else extras(ch, start, end, now, durSec) + flussonic(ch.url, start, durSec).mapIndexed { i, u -> Candidate(u, label = "flussonic-${i + 1}") }
        return (declared + more).distinctBy { it.url }
    }

    /** Less common query-string schemes used by some panels (not tied to a catchup= attribute). */
    private fun extras(ch: ChannelEntity, start: Long, end: Long, now: Long, durSec: Long): List<Candidate> {
        val base = ch.url; if (base.isBlank()) return emptyList()
        val sep = if ('?' in base) "&" else "?"
        val s = start / 1000; val e = end / 1000
        return listOf(
            Candidate("$base${sep}utc=$s&lutc=$e", label = "shift-end"),
            Candidate("$base${sep}utc=$s&end=$e", label = "utc-end"),
            Candidate("$base${sep}utc=$s&duration=$durSec", label = "utc-dur"),
            Candidate("$base${sep}start=$s&end=$e", label = "start-end"),
            Candidate("$base${sep}start=$s&duration=$durSec", label = "start-dur"),
        )
    }

    // ---------------- Xtream ----------------
    private fun xtream(ch: ChannelEntity, src: Source, start: Long, durSec: Long): List<Candidate> {
        val tz = if (src.serverTz.isNotBlank()) TimeZone.getTimeZone(src.serverTz) else TimeZone.getTimeZone("UTC")
        val st = SimpleDateFormat("yyyy-MM-dd:HH-mm", Locale.ROOT).apply { timeZone = tz }.format(Date(start))
        val mins = ((durSec + 59) / 60).coerceAtLeast(1)
        val u = urlEnc(src.username); val p = urlEnc(src.password); val id = ch.streamId
        return listOf(
            Candidate("${src.base}/timeshift/$u/$p/$mins/$st/$id.ts", label = "timeshift .ts"),
            Candidate("${src.base}/streaming/timeshift.php?username=$u&password=$p&stream=$id&start=$st&duration=$mins", label = "timeshift.php"),
            Candidate("${src.base}/timeshift/$u/$p/$mins/$st/$id.m3u8", label = "timeshift .m3u8"),
        )
    }

    // ---------------- M3U ----------------
    private val xcLiveRe = Regex("""^(https?://[^/]+)/(?:live/)?([^/]+)/([^/]+)/(\d+)(?:\.\w+)?(?:\?.*)?$""")

    private fun m3u(ch: ChannelEntity, start: Long, end: Long, now: Long, durSec: Long): List<Candidate> {
        val base = ch.url
        val type = ch.catchupType.lowercase()
        val src = ch.catchupSource
        val out = ArrayList<Candidate>()
        fun add(u: String, label: String) { if (u.isNotBlank() && out.none { it.url == u }) out += Candidate(u, label = label) }

        when (type) {
            "append" -> add(base + expand(src, start, end, now, durSec), "append")
            "shift", "timeshift" -> {
                val sep = if ('?' in base) "&" else "?"
                add("$base${sep}utc=${start / 1000}&lutc=${now / 1000}", "shift")
            }
            "flussonic", "flussonic-hls", "flussonic-ts", "fs" -> flussonic(base, start, durSec).forEachIndexed { i, u -> add(u, "flussonic-${i + 1}") }
            "xc" -> xcFromUrl(base, start, durSec)?.let { l -> l.forEachIndexed { i, u -> add(u, "xc-${i + 1}") } }
            "vod" -> if (src.isNotBlank()) add(expand(src, start, end, now, durSec), "vod")
            else -> { // "default" and unknown types
                if (src.isNotBlank()) {
                    val e = expand(src, start, end, now, durSec)
                    add(if (e.startsWith("http", true) || e.startsWith("rtmp", true)) e else base + e, "default")
                }
            }
        }
        // many panels advertise one scheme but also serve the Xtream-style timeshift path for the same /live/user/pass/id link
        xcFromUrl(base, start, durSec)?.forEachIndexed { i, u -> add(u, "xc-auto-${i + 1}") }
        return out
    }

    private fun xcFromUrl(url: String, start: Long, durSec: Long): List<String>? {
        val m = xcLiveRe.matchEntire(url) ?: return null
        val (host, u, p, id) = m.destructured
        val st = SimpleDateFormat("yyyy-MM-dd:HH-mm", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(start))
        val mins = ((durSec + 59) / 60).coerceAtLeast(1)
        return listOf("$host/timeshift/$u/$p/$mins/$st/$id.ts", "$host/streaming/timeshift.php?username=$u&password=$p&stream=$id&start=$st&duration=$mins")
    }

    private fun flussonic(url: String, start: Long, durSec: Long): List<String> {
        val s = start / 1000
        val q = url.substringAfter('?', ""); val noQ = url.substringBefore('?')
        val tail = if (q.isNotEmpty()) "?$q" else ""
        val dir = noQ.substringBeforeLast('/')
        val file = noQ.substringAfterLast('/')
        return when {
            file.startsWith("mpegts") || file.endsWith(".ts") -> listOf("$dir/timeshift_abs-$s.ts$tail", "$dir/archive-$s-$durSec.ts$tail")
            file.startsWith("index") -> listOf("$dir/index-$s-$durSec.m3u8$tail", "$dir/archive-$s-$durSec.m3u8$tail")
            file.startsWith("video") -> listOf("$dir/video-$s-$durSec.m3u8$tail", "$dir/archive-$s-$durSec.m3u8$tail")
            else -> listOf("$dir/archive-$s-$durSec.m3u8$tail", "$noQ/../archive-$s-$durSec.m3u8$tail".replace("/../", "/"))
        }
    }

    private val fmtRe = Regex("""\$\{\((b|e)\)([^\}|:]+)(?:[|:]\s*([A-Za-z0-9_/+\-]+))?\}""") // ${(b)yyyyMMddHHmmss:utc}

    /** Expands every known placeholder style in [tpl]. */
    fun expand(tpl: String, start: Long, end: Long, now: Long, durSec: Long): String {
        var s = tpl
        // Perfect-Player style: ${(b)yyyyMMdd'T'HHmmss|UTC}
        s = fmtRe.replace(s) { m ->
            val t = if (m.groupValues[1] == "b") start else end
            val tz = m.groupValues[3].ifEmpty { "UTC" }
            SimpleDateFormat(m.groupValues[2], Locale.ROOT).apply { timeZone = TimeZone.getTimeZone(tz.uppercase()) }.format(Date(t))
        }
        // normalise ${name} -> {name} so every placeholder style shares one code path
        s = Regex("""\$\{(utc|lutc|utcend|now|duration|offset|start|end|timestamp)([:\}])""").replace(s) { "{" + it.groupValues[1] + it.groupValues[2] }
        // Kodi-style with formats: {utc:YmdHMS}
        s = Regex("""\{(utc|start|lutc|timestamp|end|utcend|now):([YmdHMS]+)\}""").replace(s) { m ->
            val t = when (m.groupValues[1]) { "utc", "start" -> start; "end", "utcend" -> end; else -> now }
            kodiFormat(m.groupValues[2], t)
        }
        val epoch = mapOf(
            "\${start}" to start / 1000, "{utc}" to start / 1000, "{start}" to start / 1000,
            "\${end}" to end / 1000, "{utcend}" to end / 1000, "{end}" to end / 1000,
            "\${timestamp}" to now / 1000, "{lutc}" to now / 1000, "{timestamp}" to now / 1000, "{now}" to now / 1000,
            "\${duration}" to durSec, "{duration}" to durSec, "\${offset}" to (now - start) / 1000, "{offset}" to (now - start) / 1000,
        )
        epoch.forEach { (k, v) -> s = s.replace(k, v.toString()) }
        s = Regex("""\{offset:(\d+)\}""").replace(s) { ((now - start) / 1000 / it.groupValues[1].toLong()).toString() }
        s = Regex("""\{duration:(\d+)\}""").replace(s) { (durSec / it.groupValues[1].toLong()).toString() }
        s = s.replace("{Y}", kodiFormat("Y", start)).replace("{m}", kodiFormat("m", start)).replace("{d}", kodiFormat("d", start))
            .replace("{H}", kodiFormat("H", start)).replace("{M}", kodiFormat("M", start)).replace("{S}", kodiFormat("S", start))
        return s
    }

    private fun kodiFormat(spec: String, t: Long): String {
        val f = spec.map { when (it) { 'Y' -> "yyyy"; 'm' -> "MM"; 'd' -> "dd"; 'H' -> "HH"; 'M' -> "mm"; 'S' -> "ss"; else -> "" } }.joinToString("")
        return SimpleDateFormat(f, Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(t))
    }
}
