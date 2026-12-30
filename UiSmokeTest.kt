package com.advancediptv.app

import android.content.res.Configuration
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.advancediptv.app.data.*
import com.advancediptv.app.ui.MainViewModel
import okhttp3.mockwebserver.*
import kotlinx.coroutines.launch
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

class TestApp : IptvApp() {
    override fun createBox() = object : SecretBox { override fun enc(plain: String) = "x:$plain"; override fun dec(blob: String) = blob.removePrefix("x:") }
}

/** Runs the real MainActivity + Compose UI + Room + OkHttp on the JVM (Robolectric) against a mock Xtream panel. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = TestApp::class, sdk = [34], qualifiers = "he-w1000dp-h700dp-land")
class UiSmokeTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private lateinit var server: MockWebServer

    @Before fun up() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(r: RecordedRequest): MockResponse {
                val a = if (r.requestUrl!!.encodedPath.contains("xmltv.php")) "xmltv" else r.requestUrl!!.queryParameter("action")
                return when (a) {
                    null -> MockResponse().setBody("""{"user_info":{"auth":1,"status":"Active","exp_date":"1999999999","max_connections":"1"},"server_info":{"timezone":"UTC"}}""")
                    "get_live_categories" -> MockResponse().setBody("""[{"category_id":"1","category_name":"חדשות"}]""")
                    "get_live_streams" -> MockResponse().setBody("""[{"name":"ערוץ בדיקה 1","stream_id":11,"category_id":"1","tv_archive":1,"tv_archive_duration":"3"},{"name":"Test Channel 2","stream_id":12,"category_id":"1"}]""")
                    "xmltv" -> MockResponse().setBody(xmltv())
                    "get_vod_categories", "get_series_categories", "get_vod_streams", "get_series" -> MockResponse().setBody("[]")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
    }
    private fun xmltv(): String {
        val f = java.text.SimpleDateFormat("yyyyMMddHHmmss Z", java.util.Locale.ROOT)
        val now = System.currentTimeMillis()
        val sb = StringBuilder("<?xml version=\"1.0\"?><tv><channel id=\"c1\"><display-name>ערוץ בדיקה 1</display-name></channel>")
        for (i in -30..6) { val st = now - now % 3600000 + i * 3600000L
            sb.append("<programme start=\"${f.format(java.util.Date(st))}\" stop=\"${f.format(java.util.Date(st + 3600000))}\" channel=\"c1\"><title>תוכנית $i</title><desc>תיאור</desc></programme>") }
        return sb.append("</tv>").toString()
    }
    @After fun down() = server.shutdown()

    /** Robolectric's main looper is paused: pump it while background (IO) work completes. */
    private fun await(ms: Long = 20000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper(); rule.waitForIdle()
            if (cond()) return
            Thread.sleep(50)
        }
        throw AssertionError("condition not met in ${ms}ms")
    }

    private fun vm() = ViewModelProvider(rule.activity)[MainViewModel::class.java]

    @Test fun hebrew_rtl_home_and_navigation() {
        await { rule.onAllNodesWithText("ScreenSphere").fetchSemanticsNodes().isNotEmpty() }
        Assert.assertEquals(Configuration.SCREENLAYOUT_LAYOUTDIR_RTL, rule.activity.resources.configuration.screenLayout and Configuration.SCREENLAYOUT_LAYOUTDIR_MASK)
        for (dest in listOf("הגדרות", "אבחון", "מקורות", "ארכיון", "מדריך שידורים", "סרטים", "סדרות", "מועדפים", "חיפוש", "שידור חי")) {
            rule.onAllNodesWithText(dest).onFirst().performClick()
            rule.waitForIdle()
        }
        rule.onAllNodesWithText("הגדרות").onFirst().performClick()
        rule.onNodeWithText("ניהול BUFFER וביצועי צפייה").assertExists()
        rule.onNodeWithText("Minimum Buffer").assertExists()
    }

    @Test fun xtream_source_loads_channels_into_live_screen() {
        await { rule.onAllNodesWithText("ScreenSphere").fetchSemanticsNodes().isNotEmpty() }
        val v = vm()
        val toasts = java.util.concurrent.CopyOnWriteArrayList<String>()
        kotlinx.coroutines.GlobalScope.launch(kotlinx.coroutines.Dispatchers.Unconfined) { v.toast.collect { toasts += it } }
        v.saveSource(Source(0, "בדיקה", SourceType.XTREAM, server.url("/").toString(), "u", "p", "", 0, "", "", 0, ""), null, refreshAfter = true)
        try { await(20000) { v.sources.value.isNotEmpty() && v.active.value?.lastUpdated?.let { it > 0 } == true } }
        catch (e: Throwable) { throw AssertionError("sources=${v.sources.value.map { it.name + "/" + it.lastError + "/" + it.lastUpdated }} loading=${v.loading.value} requests=${server.requestCount} toasts=$toasts", e) }
        Assert.assertEquals("", v.active.value!!.lastError)
        rule.onAllNodesWithText("שידור חי").onFirst().performClick()
        await(10000) { rule.onAllNodesWithText("ערוץ בדיקה 1", substring = true).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Test Channel 2", substring = true).assertExists()
        // catch-up channel list contains only the channel that reported tv_archive
        rule.onAllNodesWithText("ארכיון").onFirst().performClick()
        await(10000) { rule.onAllNodesWithText("ערוץ בדיקה 1", substring = true).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Test Channel 2", substring = true).assertDoesNotExist()
    }

    @Test fun epg_loads_and_epg_screen_renders() {
        await { rule.onAllNodesWithText("ScreenSphere").fetchSemanticsNodes().isNotEmpty() }
        val v = vm()
        v.saveSource(Source(0, "epg", SourceType.XTREAM, server.url("/").toString(), "u", "p", "", 0, "", "", 0, ""), null, refreshAfter = true)
        await(25000) { v.sources.value.isNotEmpty() && v.active.value?.lastUpdated?.let { it > 0 } == true && v.loading.value.isEmpty() }
        Thread.sleep(500); await { true }
        rule.onAllNodesWithText("מדריך שידורים").onFirst().performClick()
        await(15000) { rule.onAllNodesWithText("תוכנית", substring = true).fetchSemanticsNodes().isNotEmpty() }
    }
}
