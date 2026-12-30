package com.advancediptv.app

import com.advancediptv.app.data.BackupAddon
import com.advancediptv.app.data.BackupManager
import com.advancediptv.app.data.BackupSource
import com.advancediptv.app.data.NovaBackupPayload
import com.advancediptv.app.subtitles.SubtitleUtils
import com.advancediptv.app.vod.StremioAddonClient
import com.advancediptv.app.vod.UnifiedContentId
import com.google.gson.JsonParser
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test
import java.nio.charset.Charset

class NovaStreamVodTest {
    private val client = StremioAddonClient(OkHttpClient())

    @Test
    fun manifestParsingSupportsResourcesAndCatalogs() {
        val raw = """
            {
              "id": "com.example.addon",
              "version": "1.2.3",
              "name": "Example Add-on",
              "types": ["movie", "series"],
              "resources": ["catalog", {"name": "meta", "types": ["movie"], "idPrefixes": ["tt"]}],
              "catalogs": [{"type": "movie", "id": "top", "name": "Top Movies", "extra": [{"name": "search"}]}]
            }
        """.trimIndent()
        val m = client.parseManifest(JsonParser.parseString(raw).asJsonObject)
        assertEquals("com.example.addon", m.id)
        assertTrue(m.supportsResource("meta", "movie", "tt1234567"))
        assertFalse(m.supportsResource("meta", "series", "tt1234567"))
        assertTrue(m.catalogs.first().supportsSearch)
    }

    @Test
    fun ssrfBlocksLocalAndPrivateHosts() {
        assertTrue(client.normalizeManifestUrl("https://127.0.0.1/manifest.json").isFailure)
        assertTrue(client.normalizeManifestUrl("http://localhost:8080/manifest.json").isFailure)
        assertTrue(client.normalizeManifestUrl("http://192.168.1.1/manifest.json").isFailure)
        assertTrue(client.normalizeManifestUrl("https://user:pass@example.com/manifest.json").isFailure)
        assertTrue(client.normalizeManifestUrl("stremio://v3-cinemeta.strem.io/manifest.json").isSuccess)
    }

    @Test
    fun unifiedContentIdUsesImdbOrTitleYear() {
        assertEquals("imdb:tt0133093", UnifiedContentId.canonicalKey("tt0133093", "The Matrix", "1999"))
        assertEquals(
            UnifiedContentId.canonicalKey("custom1", "Inception!", "2010"),
            UnifiedContentId.canonicalKey("custom2", "inception", "2010")
        )
    }

    @Test
    fun subtitleUtilsDecodesWindows1255HebrewAndPrioritizesLanguage() {
        val heb = "שלום עולם"
        val win1255Bytes = heb.toByteArray(Charset.forName("windows-1255"))
        assertEquals(heb, SubtitleUtils.decodeBytes(win1255Bytes))
        assertTrue(SubtitleUtils.containsHebrew(heb))
        assertEquals(0, SubtitleUtils.languagePriority("heb"))
        assertEquals(0, SubtitleUtils.languagePriority("he"))
        assertEquals(1, SubtitleUtils.languagePriority("eng"))
        assertEquals("+1.5s", SubtitleUtils.formatDelayMs(1500))
        assertEquals("-0.5s", SubtitleUtils.formatDelayMs(-500))
    }

    @Test
    fun backupRoundTripExcludesPlaintextPasswords() {
        val payload = NovaBackupPayload(
            sources = listOf(BackupSource(name = "Home", type = "XTREAM", username = "user")),
            addons = listOf(BackupAddon(id = "com.linvo.cinemeta", name = "Cinemeta", manifestUrl = "https://v3-cinemeta.strem.io/manifest.json")),
            favoriteUids = listOf("ch_1", "ch_2"),
        )
        val json = BackupManager.exportJson(payload)
        assertFalse(json.contains("password\""))
        val restored = BackupManager.importJson(json).getOrThrow()
        assertEquals(1, restored.sources.size)
        assertEquals(2, restored.favoriteUids.size)
    }
}
