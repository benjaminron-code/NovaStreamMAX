package com.advancediptv.app

import com.advancediptv.app.catchup.CatchupEngine
import com.advancediptv.app.data.*
import com.advancediptv.app.iptv.XtreamClient
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.Base64

/** Runs the Xtream client + catch-up URL builder against a local mock Xtream panel. */
class XtreamClientTest {
    private lateinit var server: MockWebServer
    private val http = OkHttpClient()
    private val now = System.currentTimeMillis()

    @Before fun up() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val u = request.requestUrl!!
                val path = u.encodedPath
                if (path.startsWith("/timeshift/") || path.startsWith("/streaming/timeshift.php")) {
                    // provider only keeps 48h: parse the start timestamp from the path and answer 200/404 accordingly
                    val st = if (path.startsWith("/timeshift/")) path.split("/")[5] else u.queryParameter("start")!!
                    val f = java.text.SimpleDateFormat("yyyy-MM-dd:HH-mm").apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
                    val age = now - f.parse(st)!!.time
                    return if (age <= 48 * HOUR) MockResponse().setResponseCode(206).setBody("TSDATA") else MockResponse().setResponseCode(404)
                }
                if (u.queryParameter("username") != "user" || u.queryParameter("password") != "pass")
                    return MockResponse().setBody("""{"user_info":{"auth":0}}""")
                return when (u.queryParameter("action")) {
                    null -> MockResponse().setBody("""{"user_info":{"auth":1,"status":"Active","exp_date":"1999999999","max_connections":"2"},"server_info":{"timezone":"UTC"}}""")
                    "get_live_categories" -> MockResponse().setBody("""[{"category_id":"1","category_name":"חדשות"}]""")
                    "get_live_streams" -> MockResponse().setBody("""[{"num":1,"name":"Kan 11","stream_id":101,"stream_icon":"http://l/1.png","epg_channel_id":"kan11.il","category_id":"1","tv_archive":1,"tv_archive_duration":"2"},
                        {"num":2,"name":"NoArch","stream_id":"102","category_id":"9","tv_archive":0,"tv_archive_duration":0}]""")
                    "get_vod_categories" -> MockResponse().setBody("[]")
                    "get_vod_streams" -> MockResponse().setBody("""[{"stream_id":"7","name":"Film","container_extension":"mkv","rating":"7.5","category_id":"2"}]""")
                    "get_series_categories" -> MockResponse().setBody("""[{"category_id":"3","category_name":"Drama"}]""")
                    "get_series" -> MockResponse().setBody("""[{"series_id":"5","name":"Show","cover":"c","category_id":"3","plot":"p"}]""")
                    "get_series_info" -> MockResponse().setBody("""{"info":{"plot":"pp"},"episodes":{"1":[{"id":"900","episode_num":1,"title":"E1","container_extension":"mp4","season":1,"info":{"duration_secs":1800}}]}}""")
                    "get_simple_data_table" -> {
                        val t = Base64.getEncoder().encodeToString("חדשות הערב".toByteArray())
                        val st = now / 1000 - 3 * 3600
                        MockResponse().setBody("""{"epg_listings":[{"title":"$t","description":"","start_timestamp":"$st","stop_timestamp":"${st + 3600}","has_archive":1}]}""")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
    }
    @After fun down() = server.shutdown()

    private fun src(pass: String = "pass") = Source(1, "t", SourceType.XTREAM, server.url("/").toString(), "user", pass, "", 0, "", "UTC", 0, "")

    @Test fun login_ok_and_wrong_password() {
        val a = XtreamClient(http, src(), "UA").authenticate()
        assertTrue(a.ok); assertEquals("UTC", a.timezone)
        try { XtreamClient(http, src("bad"), "UA").authenticate(); fail() } catch (e: IptvException) { assertTrue(e.userMessage.contains("שגויים")) }
    }

    @Test fun lists_and_catchup_flags() {
        val c = XtreamClient(http, src(), "UA")
        val live = c.liveChannels(1)
        assertEquals(2, live.size); assertEquals("חדשות", live[0].groupName); assertEquals("kan11.il", live[0].tvgId)
        assertEquals(2, live[0].catchupDays); assertEquals("xc", live[0].catchupType); assertEquals(0, live[1].catchupDays)
        assertEquals("ללא קטגוריה", live[1].groupName)
        assertEquals("mkv", c.movies(1)[0].ext); assertEquals("Drama", c.series(1)[0].groupName)
        val si = c.seriesInfo("5"); assertEquals(listOf(1), si.seasons); assertEquals("900", si.episodes[1]!![0].id)
        val epg = c.simpleDataTable("101"); assertEquals("חדשות הערב", epg[0].title); assertTrue(epg[0].hasArchive)
    }

    /** Real HTTP round-trip against the mock provider: 3h works, 24h works, 72h is rejected by the provider. */
    @Test fun catchup_probe_respects_provider_range() {
        val s = src(); val ch = XtreamClient(http, s, "UA").liveChannels(1)[0]
        fun probe(hoursAgo: Int): Int {
            val st = now - hoursAgo * HOUR
            val cand = CatchupEngine.candidates(ch, s, st, st + HOUR, now)[0]
            http.newCall(okhttp3.Request.Builder().url(cand.url).header("Range", "bytes=0-1023").build()).execute().use { return it.code }
        }
        assertEquals(206, probe(3)); assertEquals(206, probe(24)); assertEquals(206, probe(47)); assertEquals(404, probe(72))
    }
}
