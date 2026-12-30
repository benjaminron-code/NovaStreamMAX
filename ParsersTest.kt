package com.advancediptv.app

import com.advancediptv.app.catchup.CatchupEngine
import com.advancediptv.app.data.*
import com.advancediptv.app.epg.XmltvParser
import com.advancediptv.app.iptv.M3uParser
import com.advancediptv.app.player.BufferProfiles
import org.junit.Assert.*
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.*

class ParsersTest {
    private val sample = """
#EXTM3U url-tvg="http://epg.example/guide.xml.gz" catchup="append" catchup-days="3"
#EXTINF:-1 tvg-id="kan11.il" tvg-name="כאן 11" tvg-logo="http://x/l.png" tvg-shift="2" group-title="ישראל" catchup="default" catchup-days="7" catchup-source="http://h/arch?s=${'$'}{start}&e=${'$'}{end}",כאן 11, HD
http://h/live/kan11
#EXTINF:-1 group-title="Movies" tvg-logo="http://x/p.jpg",The, Movie
http://h/movie/u/p/55.mp4
#EXTINF:-1 group-title="Series",Show S01E01
http://h/series/u/p/77.mkv
#EXTINF:-1,No attrs channel
http://h/stream/x.m3u8
""".trimIndent()

    @Test fun m3u_parses_attrs_and_kinds() {
        val pl = M3uParser.parse(sample)
        assertEquals(4, pl.entries.size)
        assertEquals(listOf("http://epg.example/guide.xml.gz"), pl.epgUrls)
        val ch = M3uParser.toChannels(1, pl)
        assertEquals("כאן 11, HD", ch[0].name)               // comma inside the name is preserved
        assertEquals("ישראל", ch[0].groupName); assertEquals("kan11.il", ch[0].tvgId)
        assertEquals(2.0, ch[0].tvgShift, 0.0); assertEquals("default", ch[0].catchupType); assertEquals(7, ch[0].catchupDays)
        assertEquals(K.MOVIE, ch[1].kind); assertEquals(K.SERIES, ch[2].kind); assertEquals(K.LIVE, ch[3].kind)
        assertEquals("append", ch[3].catchupType)             // inherited from the header
        assertEquals(3, ch[3].catchupDays)
        assertEquals(4, ch.map { it.uid }.toSet().size)
    }

    @Test fun m3u_rejects_garbage() {
        try { M3uParser.parse("<html>not a playlist</html>"); fail() } catch (e: IptvException) { assertTrue(e.userMessage.contains("M3U")) }
    }

    private fun ch(type: String, url: String, src: String = "", days: Int = 7) =
        ChannelEntity("u", 1, K.LIVE, "123", "c", url = url, catchupType = type, catchupSource = src, catchupDays = days)

    private fun utc(s: String): Long = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }.parse(s)!!.time

    @Test fun catchup_m3u_variants() {
        val st = utc("2024-03-05 20:00:00"); val en = utc("2024-03-05 21:00:00"); val now = utc("2024-03-06 10:00:00")
        val def = CatchupEngine.candidates(ch("default", "http://h/live/1", "http://h/arch?s=\${start}&e=\${end}&d=\${duration}"), null, st, en, now)
        assertEquals("http://h/arch?s=${st / 1000}&e=${en / 1000}&d=3600", def[0].url)
        val app = CatchupEngine.candidates(ch("append", "http://h/live/1?tok=a", "&utc={utc}&lutc={lutc}"), null, st, en, now)
        assertEquals("http://h/live/1?tok=a&utc=${st / 1000}&lutc=${now / 1000}", app[0].url)
        val sh = CatchupEngine.candidates(ch("shift", "http://h/live/1"), null, st, en, now)
        assertEquals("http://h/live/1?utc=${st / 1000}&lutc=${now / 1000}", sh[0].url)
        val fl = CatchupEngine.candidates(ch("flussonic", "http://h/chan/index.m3u8?token=z"), null, st, en, now)
        assertEquals("http://h/chan/index-${st / 1000}-3600.m3u8?token=z", fl[0].url)
        val xc = CatchupEngine.candidates(ch("xc", "http://h:80/live/user/pw/555.ts"), null, st, en, now)
        assertEquals("http://h:80/timeshift/user/pw/60/2024-03-05:20-00/555.ts", xc[0].url)
        val fmt = CatchupEngine.expand("http://h/\${(b)yyyyMMdd'T'HHmmss:utc}/{Y}{m}{d}-{H}{M}/{utc:YmdHMS}", st, en, now, 3600)
        assertEquals("http://h/20240305T200000/20240305-2000/20240305200000", fmt)
        assertEquals("a=${now / 1000}&b=${(now - st) / 60000}&c=${st / 1000}", CatchupEngine.expand("a=\${now}&b={offset:60}&c=\${utc}", st, en, now, 3600))
        assertTrue(CatchupEngine.candidates(ch("default", "http://h/x"), null, st, en, now).isEmpty()) // no template → nothing invented
    }

    @Test fun catchup_xtream_uses_server_timezone() {
        val src = Source(1, "x", SourceType.XTREAM, "http://srv:8080/", "us er", "p@ss", "", 0, "", "Asia/Jerusalem", 0, "")
        val st = utc("2024-03-05 18:00:00"); val en = utc("2024-03-05 19:30:00")
        val c = CatchupEngine.candidates(ch("xc", ""), src, st, en, st + DAY)
        assertEquals("http://srv:8080/timeshift/us%20er/p%40ss/90/2024-03-05:20-00/123.ts", c[0].url) // UTC+2 in March
        assertTrue(c[1].url.contains("streaming/timeshift.php") && c[1].url.contains("duration=90"))
    }

    @Test fun archive_window_separates_user_and_provider() {
        val w = CatchupEngine.window(ch("xc", "", days = 2), userDays = 14, fallbackProviderDays = 1)
        assertEquals(2, w.effectiveDays)
        val w2 = CatchupEngine.window(ch("xc", "", days = 14), userDays = 3, fallbackProviderDays = 1)
        assertEquals(3, w2.effectiveDays)
        val unk = CatchupEngine.window(ch("xc", "", days = -1), userDays = 7, fallbackProviderDays = 2)
        assertFalse(unk.providerKnown); assertEquals(2, unk.effectiveDays)
        val now = 100 * DAY
        assertTrue(CatchupEngine.isAvailable(Program(now - 3 * HOUR, now - 2 * HOUR, "a"), w, now))
        assertFalse(CatchupEngine.isAvailable(Program(now - 3 * DAY, now - 3 * DAY + HOUR, "old"), w, now))
        assertFalse(CatchupEngine.isAvailable(Program(now - HOUR, now + HOUR, "live"), w, now))
        assertFalse(CatchupEngine.isAvailable(Program(now - 3 * HOUR, now - 2 * HOUR, "x", hasArchive = false), w, now))
    }

    @Test fun xmltv_parses_times_gzip_and_filters() {
        val xml = """<?xml version="1.0"?><tv>
<channel id="kan11.il"><display-name>Kan 11</display-name><display-name>כאן 11</display-name></channel>
<channel id="other"><display-name>Other</display-name></channel>
<programme start="20240305200000 +0200" stop="20240305213000 +0200" channel="kan11.il"><title lang="he">חדשות</title><desc>תיאור</desc></programme>
<programme start="20240305200000 +0000" stop="20240305210000 +0000" channel="other"><title>x</title></programme>
</tv>"""
        val gz = java.io.ByteArrayOutputStream().also { o -> java.util.zip.GZIPOutputStream(o).use { it.write(xml.toByteArray()) } }.toByteArray()
        val names = HashMap<String, List<String>>(); val progs = ArrayList<com.advancediptv.app.epg.XmlProgramme>()
        XmltvParser.parse(gz.inputStream(), 0, Long.MAX_VALUE, { id, n -> names[id] = n }, { it == "kan11.il" }) { progs += it }
        assertEquals(2, names.size); assertEquals(listOf("Kan 11", "כאן 11"), names["kan11.il"])
        assertEquals(1, progs.size); assertEquals("חדשות", progs[0].title)
        assertEquals(utc("2024-03-05 18:00:00"), progs[0].start)          // +0200 → UTC
        assertEquals(90 * 60_000L, progs[0].end - progs[0].start)
    }

    @Test fun buffer_profiles_are_valid_and_distinct() {
        val cfgs = listOf(BufferProfiles.FAST, BufferProfiles.BALANCED, BufferProfiles.STABLE, BufferProfiles.WEAK).map { BufferProfiles.preset(it)!! }
        cfgs.forEach { assertEquals(it, BufferProfiles.sanitize(it)) }
        assertTrue(cfgs.zipWithNext().all { (a, b) -> a.maxBufferMs < b.maxBufferMs })
        val bad = BufferProfiles.sanitize(com.advancediptv.app.player.BufferConfig(100, 50, 9000, 10, 1, "wait", 99))
        assertTrue(bad.minBufferMs >= bad.afterRebufferMs && bad.afterRebufferMs >= bad.startMs && bad.maxBufferMs >= bad.minBufferMs)
        assertEquals(BufferProfiles.WEAK, BufferProfiles.recommend(4000, false, 8, 34, 2000, true).first)
    }

    @Test fun name_normalisation() {
        assertEquals(normName("Kan 11 HD"), normName("KAN-11"))
        assertEquals("כאן11", normName("כאן 11"))
    }
}
