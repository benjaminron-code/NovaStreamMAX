package com.advancediptv.app.iptv

import com.advancediptv.app.data.*
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.stream.JsonReader
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.Reader
import java.util.Base64

data class XtreamAuth(val ok: Boolean, val status: String, val expDate: Long, val maxConn: Int, val timezone: String, val message: String, val activeCons: Int = -1)
data class Episode(val id: String, val title: String, val season: Int, val num: Int, val ext: String, val plot: String, val image: String, val durationSec: Int)
data class VodInfo(val plot: String, val genre: String, val year: String, val rating: String, val duration: String, val cast: String)
data class SeriesInfo(val plot: String, val seasons: List<Int>, val episodes: Map<Int, List<Episode>>)

/** JSON helpers tolerant of the many shapes Xtream panels return (numbers as strings, nulls, etc.). */
internal fun JsonObject.s(k: String): String {
    val e = get(k) ?: return ""
    return if (e.isJsonNull) "" else if (e.isJsonPrimitive) e.asString else ""
}
internal fun JsonObject.i(k: String): Int = s(k).toDoubleOrNull()?.toInt() ?: 0
internal fun JsonObject.l(k: String): Long = s(k).toDoubleOrNull()?.toLong() ?: 0L
internal fun JsonObject.o(k: String): JsonObject? = get(k)?.takeIf { it.isJsonObject }?.asJsonObject

/** Xtream Codes player_api client. All calls are blocking – run them on Dispatchers.IO. */
class XtreamClient(private val http: OkHttpClient, private val src: Source, private val ua: String) {

    private fun url(action: String?, vararg p: Pair<String, String>): HttpUrl {
        val b = (src.base + "/player_api.php").toHttpUrl().newBuilder()
            .addQueryParameter("username", src.username).addQueryParameter("password", src.password)
        if (action != null) b.addQueryParameter("action", action)
        p.forEach { b.addQueryParameter(it.first, it.second) }
        return b.build()
    }

    private fun <T> call(u: HttpUrl, block: (Reader) -> T): T {
        val req = Request.Builder().url(u).header("User-Agent", ua).build()
        http.newCall(req).execute().use { r ->
            when {
                r.code == 401 || r.code == 403 -> throw IptvException("השרת סירב לגישה (קוד ${r.code}). בדוק שם משתמש וסיסמה")
                r.code == 404 -> throw IptvException("כתובת השרת אינה נכונה (404)")
                !r.isSuccessful -> throw IptvException("השרת החזיר שגיאה ${r.code}")
            }
            return block(r.body!!.charStream())
        }
    }

    private fun parseTree(r: Reader): JsonElement = try {
        JsonParser.parseReader(JsonReader(r).apply { isLenient = true })
    } catch (e: Exception) { throw IptvException("תשובת השרת אינה בפורמט Xtream תקין", e) }

    /** Streams a JSON array one element at a time (keeps memory flat for 50k+ item lists). */
    private fun forEachObject(r: Reader, f: (JsonObject) -> Unit) {
        val jr = JsonReader(r).apply { isLenient = true }
        try {
            when (jr.peek()) {
                com.google.gson.stream.JsonToken.BEGIN_ARRAY -> {
                    jr.beginArray()
                    while (jr.hasNext()) { val e = JsonParser.parseReader(jr); if (e.isJsonObject) f(e.asJsonObject) }
                    jr.endArray()
                }
                com.google.gson.stream.JsonToken.BEGIN_OBJECT -> { // some panels return {"0":{...},"1":{...}}
                    val o = JsonParser.parseReader(jr).asJsonObject
                    o.entrySet().forEach { if (it.value.isJsonObject) f(it.value.asJsonObject) }
                }
                else -> {}
            }
        } catch (e: IptvException) { throw e } catch (e: java.io.IOException) { throw e }
        catch (e: Exception) { throw IptvException("תשובת השרת אינה בפורמט Xtream תקין", e) }
    }

    fun authenticate(): XtreamAuth = call(url(null)) { r ->
        val root = parseTree(r)
        val o = if (root.isJsonObject) root.asJsonObject else throw IptvException("תשובת השרת אינה בפורמט Xtream תקין")
        val ui = o.o("user_info") ?: throw IptvException("פרטי התחברות שגויים או שהשרת אינו Xtream Codes")
        val auth = ui.s("auth")
        val status = ui.s("status")
        if (auth == "0" || (auth.isEmpty() && status.isEmpty())) throw IptvException("פרטי התחברות שגויים (שם משתמש/סיסמה)")
        if (status.isNotEmpty() && !status.equals("Active", true)) throw IptvException("החשבון אינו פעיל (סטטוס: $status)")
        XtreamAuth(true, status, ui.l("exp_date"), ui.i("max_connections"), o.o("server_info")?.s("timezone") ?: "", "", ui.s("active_cons").toIntOrNull() ?: -1)
    }

    private fun categories(action: String): Map<String, String> = call(url(action)) { r ->
        val m = HashMap<String, String>(); forEachObject(r) { m[it.s("category_id")] = it.s("category_name") }; m
    }

    fun liveChannels(sourceId: Long): List<ChannelEntity> {
        val cats = categories("get_live_categories")
        val out = ArrayList<ChannelEntity>()
        call(url("get_live_streams")) { r ->
            var n = 0
            forEachObject(r) { o ->
                val id = o.s("stream_id"); if (id.isEmpty()) return@forEachObject
                val days = if (o.s("tv_archive") == "1") (o.i("tv_archive_duration").takeIf { it > 0 } ?: -1) else 0
                out += ChannelEntity(
                    uid = "$sourceId|LIVE|$id", sourceId = sourceId, kind = K.LIVE, streamId = id, name = o.s("name"),
                    logo = o.s("stream_icon"), groupName = cats[o.s("category_id")] ?: "ללא קטגוריה",
                    tvgId = o.s("epg_channel_id"), tvgName = o.s("name"), catchupType = if (days != 0) "xc" else "",
                    catchupDays = days, num = n++,
                )
            }
        }
        return out
    }

    fun movies(sourceId: Long): List<ChannelEntity> {
        val cats = categories("get_vod_categories")
        val out = ArrayList<ChannelEntity>()
        call(url("get_vod_streams")) { r ->
            var n = 0
            forEachObject(r) { o ->
                val id = o.s("stream_id"); if (id.isEmpty()) return@forEachObject
                out += ChannelEntity(
                    uid = "$sourceId|MOVIE|$id", sourceId = sourceId, kind = K.MOVIE, streamId = id, name = o.s("name"),
                    logo = o.s("stream_icon"), groupName = cats[o.s("category_id")] ?: "ללא קטגוריה",
                    ext = o.s("container_extension").ifEmpty { "mp4" }, rating = o.s("rating"), num = n++,
                    year = o.s("year"),
                )
            }
        }
        return out
    }

    fun series(sourceId: Long): List<ChannelEntity> {
        val cats = categories("get_series_categories")
        val out = ArrayList<ChannelEntity>()
        call(url("get_series")) { r ->
            var n = 0
            forEachObject(r) { o ->
                val id = o.s("series_id"); if (id.isEmpty()) return@forEachObject
                out += ChannelEntity(
                    uid = "$sourceId|SERIES|$id", sourceId = sourceId, kind = K.SERIES, streamId = id, name = o.s("name"),
                    logo = o.s("cover"), groupName = cats[o.s("category_id")] ?: "ללא קטגוריה", plot = o.s("plot"),
                    genre = o.s("genre"), year = o.s("releaseDate").take(4), rating = o.s("rating"), seriesId = id, num = n++,
                )
            }
        }
        return out
    }

    fun vodInfo(id: String): VodInfo = call(url("get_vod_info", "vod_id" to id)) { r ->
        val info = parseTree(r).takeIf { it.isJsonObject }?.asJsonObject?.o("info")
        VodInfo(info?.s("plot") ?: info?.s("description") ?: "", info?.s("genre") ?: "", info?.s("releasedate") ?: "",
            info?.s("rating") ?: "", info?.s("duration") ?: "", info?.s("cast") ?: info?.s("actors") ?: "")
    }

    fun seriesInfo(id: String): SeriesInfo = call(url("get_series_info", "series_id" to id)) { r ->
        val root = parseTree(r).takeIf { it.isJsonObject }?.asJsonObject ?: throw IptvException("אין מידע על הסדרה")
        val eps = LinkedHashMap<Int, List<Episode>>()
        val epEl = root.get("episodes")
        fun parseEp(o: JsonObject, season: Int): Episode {
            val info = o.o("info")
            return Episode(o.s("id"), o.s("title").ifEmpty { "פרק ${o.s("episode_num")}" }, o.i("season").takeIf { it > 0 } ?: season,
                o.i("episode_num"), o.s("container_extension").ifEmpty { "mp4" }, info?.s("plot") ?: "",
                info?.s("movie_image") ?: "", info?.i("duration_secs") ?: 0)
        }
        if (epEl != null && epEl.isJsonObject) {
            epEl.asJsonObject.entrySet().forEach { (k, v) ->
                val sn = k.toIntOrNull() ?: 0
                if (v.isJsonArray) eps[sn] = v.asJsonArray.filter { it.isJsonObject }.map { parseEp(it.asJsonObject, sn) }
            }
        } else if (epEl != null && epEl.isJsonArray) { // some panels return a list of lists
            epEl.asJsonArray.forEachIndexed { idx, v ->
                if (v.isJsonArray) eps[idx + 1] = (v as JsonArray).filter { it.isJsonObject }.map { parseEp(it.asJsonObject, idx + 1) }
            }
        }
        SeriesInfo(root.o("info")?.s("plot") ?: "", eps.keys.sorted(), eps)
    }

    /** Full per-channel EPG incl. past programmes (has_archive flag). Titles/descriptions are base64 in this API. */
    fun simpleDataTable(streamId: String): List<EpgEntity> = call(url("get_simple_data_table", "stream_id" to streamId)) { r ->
        val root = parseTree(r).takeIf { it.isJsonObject }?.asJsonObject
        val list = root?.get("epg_listings")?.takeIf { it.isJsonArray }?.asJsonArray ?: JsonArray()
        list.filter { it.isJsonObject }.mapNotNull { e ->
            val o = e.asJsonObject
            val st = o.l("start_timestamp"); val en = o.l("stop_timestamp")
            if (st == 0L || en == 0L) null
            else EpgEntity("", st * 1000, en * 1000, decode(o.s("title")), decode(o.s("description")), o.s("has_archive") == "1")
        }
    }

    fun xmltvUrl(): String = "${src.base}/xmltv.php?username=${urlEnc(src.username)}&password=${urlEnc(src.password)}"

    private fun decode(s: String): String = try {
        if (s.isEmpty()) "" else String(Base64.getMimeDecoder().decode(s), Charsets.UTF_8)
    } catch (e: Exception) { s }
}
