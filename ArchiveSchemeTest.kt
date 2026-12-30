package com.advancediptv.app

import com.advancediptv.app.catchup.CatchupEngine
import com.advancediptv.app.data.*
import com.advancediptv.app.diagnostics.Diagnostics
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** The archive format test must tell a short sliding window apart from a complete playlist, using real HTTP responses. */
class ArchiveSchemeTest {
    private lateinit var server: MockWebServer

    private fun playlist(segs: Int, seg: Int, endlist: Boolean) = buildString {
        appendLine("#EXTM3U"); appendLine("#EXT-X-VERSION:3"); appendLine("#EXT-X-TARGETDURATION:$seg")
        repeat(segs) { appendLine("#EXTINF:$seg.0,"); appendLine("seg$it.ts") }
        if (endlist) appendLine("#EXT-X-ENDLIST")
    }

    @Before fun up() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(r: RecordedRequest): MockResponse {
                val p = r.path!!
                return when {
                    p.contains("lutc=1700000000") -> MockResponse().setBody(playlist(3, 10, false))   // "shift": 30s window, no ENDLIST (the real-world problem)
                    p.contains("start=") && p.contains("duration=") -> MockResponse().setBody(playlist(180, 10, true))                     // full 30 min VOD playlist
                    p.contains("start=") && p.contains("end=") -> MockResponse().setBody("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000\nvariant.m3u8\n")
                    p.startsWith("/chan/variant.m3u8") -> MockResponse().setBody(playlist(90, 20, true))
                    p.contains("utc=") && p.contains("end=") -> MockResponse().setBody("<html>error</html>")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
    }
    @After fun down() = server.shutdown()

    @Test fun probe_ranks_complete_playlist_above_short_window() = runBlocking {
        val ch = ChannelEntity("u", 1, K.LIVE, "1", "c", url = server.url("/chan/index.m3u8").toString(), catchupType = "shift", catchupDays = 7)
        val r = Diagnostics.probeSchemes(OkHttpClient(), "UA", ch, null, now = 1_700_000_000_000L)
        val by = r.associateBy { it.label }
        assertEquals(100, by.getValue("start-dur").score); assertTrue(by.getValue("start-dur").summary.contains("ENDLIST ✔"))
        assertTrue(by.getValue("start-end").ok)                                      // master playlist is followed to its variant
        assertEquals(100, by.getValue("start-end").score)
        assertEquals(25, by.getValue("shift").score); assertTrue(by.getValue("shift").summary.contains("ללא ENDLIST"))   // the 30s-window scheme is flagged
        assertFalse(by.getValue("utc-end").ok)                                        // HTML error page is not mistaken for media
        assertTrue(r.first().score == 100)                                            // best first
    }

    @Test fun preferred_scheme_goes_first_and_default_is_unchanged() {
        val ch = ChannelEntity("u", 1, K.LIVE, "1", "c", url = "http://h/chan/index.m3u8", catchupType = "shift", catchupDays = 7)
        val now = 1_700_000_000_000L
        val plain = CatchupEngine.candidates(ch, null, now - 3600_000, now - 1800_000, now)
        assertEquals("shift", plain[0].label); assertEquals(1, plain.size)            // untouched without a user choice
        val pref = CatchupEngine.candidates(ch, null, now - 3600_000, now - 1800_000, now, prefer = "start-dur")
        assertEquals("start-dur", pref[0].label); assertTrue(pref[0].url.contains("start=") && pref[0].url.contains("duration="))
        assertTrue(pref.any { it.label == "shift" })                                  // others remain as fallbacks
    }
}

@org.junit.runner.RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
@org.robolectric.annotation.Config(sdk = [34])
class TimeAdvanceTest {
    @Test fun advances_utc_and_lutc_only_on_playlists() {
        val adv = com.advancediptv.app.player.TimeAdvance()
        val spec = { u: String -> androidx.media3.datasource.DataSpec(android.net.Uri.parse(u)) }
        val first = adv.rewrite(spec("http://h/c/index.m3u8?token=a&utc=1000&lutc=5000"))
        assertEquals("http://h/c/index.m3u8?token=a&utc=1000&lutc=5000", first.uri.toString())      // nothing elapsed yet
        Thread.sleep(2100)
        val later = adv.rewrite(spec("http://h/c/index.m3u8?token=a&utc=1000&lutc=5000")).uri
        assertEquals("a", later.getQueryParameter("token")); assertTrue(later.getQueryParameter("utc")!!.toLong() in 1002..1003); assertTrue(later.getQueryParameter("lutc")!!.toLong() in 5002..5003)
        assertEquals("http://h/c/seg1.ts?utc=1000", adv.rewrite(spec("http://h/c/seg1.ts?utc=1000")).uri.toString())   // segments untouched
    }
}
