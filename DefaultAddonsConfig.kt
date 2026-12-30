package com.advancediptv.app.vod

/**
 * Default metadata and subtitle add-on URLs.
 * All URLs are user-configurable and contain zero unauthorized scraping services.
 * If any default endpoint is unavailable, the app continues operating with user-installed add-ons and local data.
 */
object DefaultAddonsConfig {
    data class DefaultAddon(
        val id: String,
        val name: String,
        val manifestUrl: String,
        val descriptionHe: String,
        val descriptionEn: String,
    )

    val CINEMETA = DefaultAddon(
        id = "com.linvo.cinemeta",
        name = "Cinemeta",
        manifestUrl = "https://v3-cinemeta.strem.io/manifest.json",
        descriptionHe = "קטלוגים ומידע (מטא-דאטה) לסרטים וסדרות",
        descriptionEn = "Official movie and series metadata and discovery catalogs",
    )

    val OPENSUBTITLES = DefaultAddon(
        id = "org.stremio.opensubtitlesv3",
        name = "OpenSubtitles v3",
        manifestUrl = "https://opensubtitles-v3.strem.io/manifest.json",
        descriptionHe = "איתור כתוביות (כולל עברית ואנגלית)",
        descriptionEn = "Subtitle discovery including Hebrew and English",
    )

    val DEFAULTS: List<DefaultAddon> = listOf(CINEMETA, OPENSUBTITLES)
}
