package com.advancediptv.app.diagnostics

import android.app.ActivityManager
import android.content.Context
import android.media.MediaCodecList
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import androidx.media3.common.MimeTypes
import com.advancediptv.app.catchup.CatchupEngine
import com.advancediptv.app.data.*
import com.advancediptv.app.iptv.XtreamClient
import com.advancediptv.app.player.PlayerHub
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

data class DeviceInfo(
    val model: String, val android: String, val sdk: Int, val ramMb: Int, val lowRam: Boolean, val cores: Int,
    val connection: String, val downKbps: Int, val isWifi: Boolean, val isTv: Boolean, val hevc: Boolean, val av1: Boolean, val memClass: Int,
)

object DeviceProbe {
    fun isTv(ctx: Context): Boolean {
        val ui = ctx.getSystemService(Context.UI_MODE_SERVICE) as android.app.UiModeManager
        return ui.currentModeType == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION ||
            ctx.packageManager.hasSystemFeature("android.software.leanback")
    }

    private fun hasDecoder(mime: String) = runCatching {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { !it.isEncoder && it.supportedTypes.any { t -> t.equals(mime, true) } }
    }.getOrDefault(false)

    fun read(ctx: Context): DeviceInfo {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        val conn = when {
            caps == null -> "אין חיבור"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "סלולרי"
            else -> "אחר"
        }
        return DeviceInfo(
            "${Build.MANUFACTURER} ${Build.MODEL}", Build.VERSION.RELEASE, Build.VERSION.SDK_INT, (mi.totalMem / 1048576).toInt(),
            am.isLowRamDevice, Runtime.getRuntime().availableProcessors(), conn, caps?.linkDownstreamBandwidthKbps ?: 0,
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true, isTv(ctx),
            hasDecoder(MimeTypes.VIDEO_H265), hasDecoder(MimeTypes.VIDEO_AV1), am.memoryClass,
        )
    }
}

enum class Level { OK, WARN, FAIL, SKIP }
data class Check(val name: String, val level: Level, val detail: String)
data class HealthReport(val checks: List<Check>, val recommendations: List<String>, val at: Long = System.currentTimeMillis())
data class ProbeResult(val hoursAgo: Int, val ok: Boolean, val code: Int, val note: String)

/** Health check + archive range probing. Every network step sends a single small request. */
/** Measured result of requesting one archive URL scheme. [score] ranks how usable it is (100 = complete finished playlist). */
data class SchemeProbe(val label: String, val ok: Boolean, val code: Int, val summary: String, val score: Int)

object Diagnostics {

    /**
     * Requests the same past programme with every archive URL scheme we can build and measures what comes back:
     * a complete HLS playlist (ENDLIST) is best, a short sliding window is the ~30s problem, a direct TS stream is also fine.
     * One programme, one or two small requests per scheme; user-triggered only.
     */
    suspend fun probeSchemes(http: OkHttpClient, ua: String, ch: ChannelEntity, src: Source?, now: Long = System.currentTimeMillis(), programMin: Int = 30, hoursAgo: Int = 3): List<SchemeProbe> = withContext(Dispatchers.IO) {
        val start = now - hoursAgo * HOUR; val end = start + programMin * 60_000L
        val want = programMin * 60.0
        val client = http.newBuilder().callTimeout(12, java.util.concurrent.TimeUnit.SECONDS).build()
        fun get(url: String, maxBytes: Int): Triple<Int, ByteArray, String> {
            val req = Request.Builder().url(url).header("User-Agent", ua).build()
            client.newCall(req).execute().use { r ->
                val src2 = r.body?.source(); val buf = okio.Buffer()
                if (src2 != null) src2.request(maxBytes.toLong())
                val n = minOf(src2?.buffer?.size ?: 0L, maxBytes.toLong()); if (src2 != null) src2.buffer.read(buf, n)
                return Triple(r.code, buf.readByteArray(), r.request.url.toString())
            }
        }
        fun analyse(text: String, requestedUrl: String): Pair<String, Int> {
            if (text.contains("#EXT-X-STREAM-INF")) {   // master playlist: look at its first variant
                val variant = text.lines().firstOrNull { it.isNotBlank() && !it.startsWith("#") }?.trim() ?: return "רשימת master ריקה" to 0
                val resolved = requestedUrl.toHttpUrlOrNull()?.resolve(variant)?.toString() ?: return "וריאנט לא תקין" to 0
                val (c, b, u) = get(resolved, 262_144)
                if (c !in 200..299) return "master תקין אך הווריאנט החזיר HTTP $c" to 0
                return analyse(String(b, Charsets.UTF_8), u)
            }
            val segs = text.lines().count { it.startsWith("#EXTINF") }
            val total = Regex("#EXTINF:([0-9.]+)").findAll(text).sumOf { it.groupValues[1].toDoubleOrNull() ?: 0.0 }
            val endlist = text.contains("#EXT-X-ENDLIST")
            val tag = if (endlist) "ENDLIST ✔" else "ללא ENDLIST (חלון/זרם חי)"
            val summary = "$tag · $segs קטעים · ${total.toInt()}s מתוך ${want.toInt()}s"
            return summary to when { endlist && total >= want * 0.8 -> 100; endlist && total > 0 -> 70; !endlist && total >= want * 0.8 -> 60; total > 0 -> 25; else -> 5 }
        }
        CatchupEngine.probeCandidates(ch, src, start, end, now).map { c ->
            try {
                val (code, body, finalUrl) = get(c.url, 262_144)
                if (code !in 200..299) return@map SchemeProbe(c.label, false, code, "HTTP $code", 0)
                val head = String(body, 0, minOf(body.size, 4096), Charsets.ISO_8859_1)
                when {
                    head.trimStart().startsWith("#EXTM3U") -> analyse(String(body, Charsets.UTF_8), finalUrl).let { (sum, score) -> SchemeProbe(c.label, score >= 25, code, sum, score) }
                    body.isNotEmpty() && !head.trimStart().startsWith("<") && !head.trimStart().startsWith("{") && body.size > 1500 -> SchemeProbe(c.label, true, code, "זרם וידאו ישיר (${body.size / 1024}KB התקבלו)", 80)
                    else -> SchemeProbe(c.label, false, code, "תשובה אינה וידאו (${head.take(40).replace('\n', ' ')})", 0)
                }
            } catch (e: Exception) { SchemeProbe(c.label, false, 0, e.hebrew(), 0) }
        }.sortedByDescending { it.score }
    }


    suspend fun healthCheck(ctx: Context, repo: Repo, hub: PlayerHub, src: Source?): HealthReport = withContext(Dispatchers.IO) {
        val out = ArrayList<Check>(); val rec = ArrayList<String>()
        if (src == null) {
            out += Check("מקור IPTV", Level.FAIL, "לא הוגדר מקור פעיל"); rec += "הוסף מקור במסך \"מקורות\"."
            out += deviceCheck(ctx, hub, rec)
            return@withContext HealthReport(out, rec)
        }
        out += Check("מקור IPTV", if (src.lastError.isEmpty()) Level.OK else Level.WARN,
            "${src.name} (${if (src.type == SourceType.XTREAM) "Xtream Codes" else "M3U"})" +
                (if (src.lastUpdated > 0) " · עודכן ${fmtDateTime(src.lastUpdated)}" else " · טרם נטען") + (if (src.lastError.isNotEmpty()) " · שגיאה אחרונה: ${src.lastError}" else ""))
        if (src.lastError.isNotEmpty()) rec += "המקור דיווח על שגיאה בטעינה האחרונה – רענן אותו ובדוק פרטי חיבור."

        // 2. server reachability
        if (src.isFile) out += Check("נגישות לשרת", Level.SKIP, "מקור מקומי (קובץ)")
        else {
            val t0 = System.currentTimeMillis()
            val r = runCatching {
                if (src.type == SourceType.XTREAM) { XtreamClient(repo.http, src, repo.ua(src)).authenticate(); "התחברות מוצלחת" }
                else rangeGet(repo, src, src.url).let { (code, _) -> if (code in 200..299) "השרת זמין" else throw IptvException("קוד $code") }
            }
            val ms = System.currentTimeMillis() - t0
            out += r.fold({ Check("נגישות לשרת", if (ms > 3000) Level.WARN else Level.OK, "$it · ${ms}ms") },
                { Check("נגישות לשרת", Level.FAIL, it.hebrew()).also { rec += "השרת אינו נגיש – בדוק אינטרנט, כתובת ופרטי משתמש." } })
        }

        // 3. lists
        val live = repo.db.channels().count(src.id, K.LIVE); val mov = repo.db.channels().count(src.id, K.MOVIE); val ser = repo.db.channels().count(src.id, K.SERIES)
        out += Check("טעינת רשימות", if (live + mov + ser > 0) Level.OK else Level.FAIL, "ערוצים: $live · סרטים: $mov · סדרות: $ser")
        if (live + mov + ser == 0) rec += "לא נטענו ערוצים – הפעל \"רענון\" במסך המקורות."

        // 4. playback probe (1 KB of the first live channel)
        val sample = repo.db.channels().liveSample(src.id, 1).firstOrNull()
        if (sample == null) out += Check("ניגון", Level.SKIP, "אין ערוץ לבדיקה")
        else {
            val item = repo.resolve(sample)
            val c = item.candidates.first()
            val r = runCatching { rangeGet(repo, src, c.url) }
            out += r.fold({ (code, bytes) ->
                if (code in 200..299 && bytes > 0) Check("ניגון", Level.OK, "הזרם \"${sample.name}\" מחזיר נתונים (קוד $code)")
                else Check("ניגון", Level.FAIL, "הזרם \"${sample.name}\" החזיר קוד $code").also { rec += "ערוץ הבדיקה לא ניגן – ייתכן שהחשבון חסום, פג תוקף או שיש מגבלת חיבורים." }
            }, { Check("ניגון", Level.FAIL, it.hebrew()) })
        }

        // 5. EPG
        val epgN = repo.db.epg().count("${src.id}|"); val epgCh = repo.db.epg().channelCount("${src.id}|")
        out += if (epgN > 0) Check("EPG", Level.OK, "$epgN תוכניות עבור $epgCh ערוצים (הוותיקה: ${repo.db.epg().oldest("${src.id}|")?.let { fmtDateTime(it) } ?: "-"})")
        else Check("EPG", Level.WARN, "לא נטען מדריך שידורים").also { rec += "טען EPG ממסך המקורות (כפתור \"טען EPG\") או הגדר כתובת XMLTV." }

        // 6. archive
        val cu = repo.db.channels().countCatchup(src.id)
        out += if (cu > 0) Check("תמיכה בארכיון", Level.OK, "$cu ערוצים מסמנים תמיכה בארכיון (הטווח בפועל נבדק בכפתור \"בדיקת טווח ארכיון\")")
        else Check("תמיכה בארכיון", Level.WARN, "אין ערוצים התומכים בארכיון במקור זה").also { rec += "הספק אינו מדווח על Catch-up; ללא תמיכה בצד הספק לא ניתן לצפות בארכיון." }

        out += deviceCheck(ctx, hub, rec)
        HealthReport(out, rec.distinct())
    }

    private fun deviceCheck(ctx: Context, hub: PlayerHub, rec: MutableList<String>): Check {
        val d = DeviceProbe.read(ctx)
        val st = hub.state.value
        if (d.lowRam) rec += "המכשיר דל זיכרון – מומלץ פרופיל BUFFER \"מאוזן\"."
        return Check("נגן והמכשיר", Level.OK, "Media3 1.5.1 · ${d.model} · Android ${d.android} · HEVC ${if (d.hevc) "נתמך" else "לא נתמך"}" +
            (if (st.item != null) " · מנגן: ${st.item.title}" else ""))
    }

    /** Fetches ≤2 KB; returns (HTTP code, bytes read). */
    private fun rangeGet(repo: Repo, src: Source, url: String): Pair<Int, Int> {
        val req = Request.Builder().url(url).header("User-Agent", repo.ua(src)).header("Range", "bytes=0-2047").build()
        repo.http.newCall(req).execute().use { r ->
            val buf = ByteArray(2048); val n = r.body?.byteStream()?.use { it.read(buf) } ?: 0
            return r.code to maxOf(n, 0)
        }
    }

    /**
     * Requests the archive at several ages with 1 small ranged request each to find what the provider
     * really serves – independent of the range chosen in settings.
     */
    suspend fun probeArchive(repo: Repo, ch: ChannelEntity, hours: List<Int> = listOf(3, 24, 48, 72, 168, 336)): List<ProbeResult> = withContext(Dispatchers.IO) {
        val src = repo.source(ch.sourceId)
        val s = repo.settings.state.value
        val now = System.currentTimeMillis()
        hours.map { h ->
            val st = now - h * HOUR
            val cands = CatchupEngine.candidates(ch, src, st, st + 10 * 60_000, now, 0, s.catchupOffsetHours.toDouble())
            if (cands.isEmpty()) return@map ProbeResult(h, false, 0, "לא נבנתה כתובת ארכיון")
            var last = ProbeResult(h, false, 0, "")
            for (c in cands) {
                try {
                    val req = Request.Builder().url(c.url).header("User-Agent", repo.ua(src)).header("Range", "bytes=0-2047").build()
                    repo.http.newCall(req).execute().use { r ->
                        val buf = ByteArray(2048); val n = r.body?.byteStream()?.use { it.read(buf) } ?: 0
                        val head = String(buf, 0, maxOf(n, 0), Charsets.ISO_8859_1)
                        val looksMedia = n > 0 && (!head.trimStart().startsWith("<") && !head.contains("error", true) || head.startsWith("#EXTM3U"))
                        last = ProbeResult(h, r.code in 200..299 && looksMedia, r.code, c.label)
                    }
                    if (last.ok) break
                } catch (e: Exception) { last = ProbeResult(h, false, 0, e.hebrew()) }
            }
            last
        }
    }
}
