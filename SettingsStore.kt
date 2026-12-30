package com.advancediptv.app.settings

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import com.advancediptv.app.player.BufferConfig
import com.advancediptv.app.player.BufferProfiles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

private val Context.ds by preferencesDataStore("settings")

val HOME_SECTIONS = listOf("live", "now", "movies", "series", "catchup", "epg", "favorites", "recent", "search", "sources", "settings", "diagnostics")

/** Every user-adjustable option. Defaults are the out-of-the-box behaviour. */
data class AppSettings(
    // general
    val language: String = "he", val deviceMode: String = "auto", val theme: String = "dark", val accent: String = "neon",
    val homeOrder: List<String> = HOME_SECTIONS, val homeHidden: Set<String> = emptySet(),
    val startDestination: String = "home", val autoOpenLast: Boolean = false, val lastChannelUid: String = "",
    val activeSourceId: Long = -1, val autoRefreshHours: Int = 12, val listStyle: String = "list", val sortBy: String = "provider",
    val xtreamLiveExt: String = "ts", val userAgent: String = "AdvancedIPTV/1.0 (Android)",
    // player
    val resizeMode: Int = 0, val subtitleSize: Float = 0.0533f, val subtitleBottom: Float = 0.08f,
    val audioLang: String = "he", val subLang: String = "he", val showStats: Boolean = false,
    // buffer
    val bufferProfile: String = BufferProfiles.BALANCED, val minBuf: Int = 15000, val maxBuf: Int = 30000,
    val startBuf: Int = 2500, val rebufBuf: Int = 5000, val loadTimeout: Int = 12000,
    val rebufferMode: String = "wait", val maxRetries: Int = 4,
    // cache
    val cacheEnabled: Boolean = true, val cacheMb: Int = 256, val clearCacheOnExit: Boolean = false,
    // archive / history
    val archiveEnabled: Boolean = true, val archiveDays: Int = 14, val historyEnabled: Boolean = true,
    val resumeEnabled: Boolean = true, val fallbackProviderDays: Int = 2, val epgOffsetHours: Int = 0,
    val catchupOffsetHours: Int = 0, val catchupPadMin: Int = 0,
    // parental
    val pinHash: String = "",
    val videoDecoder: String = "auto",   // auto | software
    val archivePrefetch: Boolean = true, // preload the next archive window (needs a 2nd simultaneous connection)
    val vodCompletePct: Int = 92,         // VOD item counts as watched at this percentage
    val archiveTimeAdvance: Boolean = false, // experimental: advance utc/lutc on every HLS playlist refresh of an archive
) {
    /** The buffer configuration that is really handed to the player. */
    fun bufferConfig(): BufferConfig = BufferProfiles.preset(bufferProfile)
        ?: BufferProfiles.sanitize(BufferConfig(minBuf, maxBuf, startBuf, rebufBuf, loadTimeout, rebufferMode, maxRetries))
}

private object Keys {
    val language = stringPreferencesKey("language"); val deviceMode = stringPreferencesKey("deviceMode")
    val theme = stringPreferencesKey("theme"); val accent = stringPreferencesKey("accent")
    val homeOrder = stringPreferencesKey("homeOrder"); val homeHidden = stringPreferencesKey("homeHidden")
    val startDestination = stringPreferencesKey("startDestination"); val autoOpenLast = booleanPreferencesKey("autoOpenLast")
    val lastChannelUid = stringPreferencesKey("lastChannelUid"); val activeSourceId = longPreferencesKey("activeSourceId")
    val autoRefreshHours = intPreferencesKey("autoRefreshHours"); val listStyle = stringPreferencesKey("listStyle")
    val sortBy = stringPreferencesKey("sortBy"); val xtreamLiveExt = stringPreferencesKey("xtreamLiveExt")
    val userAgent = stringPreferencesKey("userAgent"); val resizeMode = intPreferencesKey("resizeMode")
    val subtitleSize = floatPreferencesKey("subtitleSize"); val subtitleBottom = floatPreferencesKey("subtitleBottom")
    val audioLang = stringPreferencesKey("audioLang"); val subLang = stringPreferencesKey("subLang")
    val showStats = booleanPreferencesKey("showStats"); val bufferProfile = stringPreferencesKey("bufferProfile")
    val minBuf = intPreferencesKey("minBuf"); val maxBuf = intPreferencesKey("maxBuf"); val startBuf = intPreferencesKey("startBuf")
    val rebufBuf = intPreferencesKey("rebufBuf"); val loadTimeout = intPreferencesKey("loadTimeout")
    val rebufferMode = stringPreferencesKey("rebufferMode"); val maxRetries = intPreferencesKey("maxRetries")
    val cacheEnabled = booleanPreferencesKey("cacheEnabled"); val cacheMb = intPreferencesKey("cacheMb")
    val clearCacheOnExit = booleanPreferencesKey("clearCacheOnExit"); val archiveEnabled = booleanPreferencesKey("archiveEnabled")
    val archiveDays = intPreferencesKey("archiveDays"); val historyEnabled = booleanPreferencesKey("historyEnabled")
    val resumeEnabled = booleanPreferencesKey("resumeEnabled"); val fallbackProviderDays = intPreferencesKey("fallbackProviderDays")
    val epgOffsetHours = intPreferencesKey("epgOffsetHours"); val catchupOffsetHours = intPreferencesKey("catchupOffsetHours")
    val catchupPadMin = intPreferencesKey("catchupPadMin"); val pinHash = stringPreferencesKey("pinHash")
    val videoDecoder = stringPreferencesKey("videoDecoder"); val archivePrefetch = booleanPreferencesKey("archivePrefetch"); val vodCompletePct = intPreferencesKey("vodCompletePct"); val archiveTimeAdvance = booleanPreferencesKey("archiveTimeAdvance"); val allowLocalAddons = booleanPreferencesKey("allowLocalAddons")
}

/** DataStore-backed settings with a synchronously readable StateFlow. */
class SettingsStore(private val ctx: Context, private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)) {
    private val d = AppSettings()
    val flow: Flow<AppSettings> = ctx.ds.data.map { p ->
        val order = p[Keys.homeOrder]?.split(',')?.filter { it in HOME_SECTIONS }?.let { o -> o + HOME_SECTIONS.filter { it !in o } } ?: d.homeOrder
        AppSettings(
            p[Keys.language] ?: d.language, p[Keys.deviceMode] ?: d.deviceMode, p[Keys.theme] ?: d.theme, p[Keys.accent] ?: d.accent,
            order, p[Keys.homeHidden]?.split(',')?.filter { it.isNotEmpty() }?.toSet() ?: d.homeHidden,
            p[Keys.startDestination] ?: d.startDestination, p[Keys.autoOpenLast] ?: d.autoOpenLast, p[Keys.lastChannelUid] ?: "",
            p[Keys.activeSourceId] ?: d.activeSourceId, p[Keys.autoRefreshHours] ?: d.autoRefreshHours, p[Keys.listStyle] ?: d.listStyle,
            p[Keys.sortBy] ?: d.sortBy, p[Keys.xtreamLiveExt] ?: d.xtreamLiveExt, p[Keys.userAgent] ?: d.userAgent,
            p[Keys.resizeMode] ?: d.resizeMode, p[Keys.subtitleSize] ?: d.subtitleSize, p[Keys.subtitleBottom] ?: d.subtitleBottom,
            p[Keys.audioLang] ?: d.audioLang, p[Keys.subLang] ?: d.subLang, p[Keys.showStats] ?: d.showStats,
            p[Keys.bufferProfile] ?: d.bufferProfile, p[Keys.minBuf] ?: d.minBuf, p[Keys.maxBuf] ?: d.maxBuf,
            p[Keys.startBuf] ?: d.startBuf, p[Keys.rebufBuf] ?: d.rebufBuf, p[Keys.loadTimeout] ?: d.loadTimeout,
            p[Keys.rebufferMode] ?: d.rebufferMode, p[Keys.maxRetries] ?: d.maxRetries,
            p[Keys.cacheEnabled] ?: d.cacheEnabled, p[Keys.cacheMb] ?: d.cacheMb, p[Keys.clearCacheOnExit] ?: d.clearCacheOnExit,
            p[Keys.archiveEnabled] ?: d.archiveEnabled, p[Keys.archiveDays] ?: d.archiveDays, p[Keys.historyEnabled] ?: d.historyEnabled,
            p[Keys.resumeEnabled] ?: d.resumeEnabled, p[Keys.fallbackProviderDays] ?: d.fallbackProviderDays,
            p[Keys.epgOffsetHours] ?: d.epgOffsetHours, p[Keys.catchupOffsetHours] ?: d.catchupOffsetHours,
            p[Keys.catchupPadMin] ?: d.catchupPadMin, p[Keys.pinHash] ?: "", p[Keys.videoDecoder] ?: d.videoDecoder, p[Keys.archivePrefetch] ?: d.archivePrefetch, p[Keys.vodCompletePct] ?: d.vodCompletePct, p[Keys.archiveTimeAdvance] ?: d.archiveTimeAdvance,
        )
    }
    val state: StateFlow<AppSettings> = flow.stateIn(scope, SharingStarted.Eagerly, d)

    /** Suspends until the first value is loaded from disk (use at startup). */
    suspend fun awaitLoaded(): AppSettings = flow.first()

    private fun <T> put(k: Preferences.Key<T>, v: T) { scope.launch { ctx.ds.edit { it[k] = v } } }

    fun language(v: String) = put(Keys.language, v); fun deviceMode(v: String) = put(Keys.deviceMode, v)
    fun theme(v: String) = put(Keys.theme, v); fun accent(v: String) = put(Keys.accent, v)
    fun homeOrder(v: List<String>) = put(Keys.homeOrder, v.joinToString(",")); fun homeHidden(v: Set<String>) = put(Keys.homeHidden, v.joinToString(","))
    fun startDestination(v: String) = put(Keys.startDestination, v); fun autoOpenLast(v: Boolean) = put(Keys.autoOpenLast, v)
    fun lastChannel(v: String) = put(Keys.lastChannelUid, v); fun activeSource(v: Long) = put(Keys.activeSourceId, v)
    fun autoRefreshHours(v: Int) = put(Keys.autoRefreshHours, v); fun listStyle(v: String) = put(Keys.listStyle, v)
    fun sortBy(v: String) = put(Keys.sortBy, v); fun xtreamLiveExt(v: String) = put(Keys.xtreamLiveExt, v)
    fun userAgent(v: String) = put(Keys.userAgent, v); fun resizeMode(v: Int) = put(Keys.resizeMode, v)
    fun subtitleSize(v: Float) = put(Keys.subtitleSize, v); fun subtitleBottom(v: Float) = put(Keys.subtitleBottom, v)
    fun audioLang(v: String) = put(Keys.audioLang, v); fun subLang(v: String) = put(Keys.subLang, v)
    fun showStats(v: Boolean) = put(Keys.showStats, v); fun bufferProfile(v: String) = put(Keys.bufferProfile, v)
    fun minBuf(v: Int) = put(Keys.minBuf, v); fun maxBuf(v: Int) = put(Keys.maxBuf, v); fun startBuf(v: Int) = put(Keys.startBuf, v)
    fun rebufBuf(v: Int) = put(Keys.rebufBuf, v); fun loadTimeout(v: Int) = put(Keys.loadTimeout, v)
    fun rebufferMode(v: String) = put(Keys.rebufferMode, v); fun maxRetries(v: Int) = put(Keys.maxRetries, v)
    fun cacheEnabled(v: Boolean) = put(Keys.cacheEnabled, v); fun cacheMb(v: Int) = put(Keys.cacheMb, v)
    fun clearCacheOnExit(v: Boolean) = put(Keys.clearCacheOnExit, v); fun archiveEnabled(v: Boolean) = put(Keys.archiveEnabled, v)
    fun archiveDays(v: Int) = put(Keys.archiveDays, v); fun historyEnabled(v: Boolean) = put(Keys.historyEnabled, v)
    fun resumeEnabled(v: Boolean) = put(Keys.resumeEnabled, v); fun fallbackProviderDays(v: Int) = put(Keys.fallbackProviderDays, v)
    fun epgOffset(v: Int) = put(Keys.epgOffsetHours, v); fun catchupOffset(v: Int) = put(Keys.catchupOffsetHours, v)
    fun catchupPad(v: Int) = put(Keys.catchupPadMin, v); fun pinHash(v: String) = put(Keys.pinHash, v)
    fun videoDecoder(v: String) = put(Keys.videoDecoder, v)
    fun archivePrefetch(v: Boolean) = put(Keys.archivePrefetch, v)
    fun vodCompletePct(v: Int) = put(Keys.vodCompletePct, v)
    fun archiveTimeAdvance(v: Boolean) = put(Keys.archiveTimeAdvance, v)

    /** Applies a whole custom buffer set at once and switches the profile to "custom". */
    fun customBuffer(min: Int, max: Int, start: Int, rebuf: Int, timeout: Int, mode: String, retries: Int) {
        scope.launch {
            ctx.ds.edit {
                it[Keys.bufferProfile] = BufferProfiles.CUSTOM; it[Keys.minBuf] = min; it[Keys.maxBuf] = max
                it[Keys.startBuf] = start; it[Keys.rebufBuf] = rebuf; it[Keys.loadTimeout] = timeout
                it[Keys.rebufferMode] = mode; it[Keys.maxRetries] = retries
            }
        }
    }
}
