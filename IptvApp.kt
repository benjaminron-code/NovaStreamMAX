package com.advancediptv.app

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import androidx.room.Room
import com.advancediptv.app.data.*
import com.advancediptv.app.player.CacheManager
import com.advancediptv.app.player.PlayerHub
import com.advancediptv.app.settings.SettingsStore
import com.advancediptv.app.vod.*
import okhttp3.OkHttpClient
import java.util.Locale

/** Manual service locator – keeps startup fast and low-memory for 2GB-class Android TV boxes. */
open class IptvApp : Application() {
    /** Overridable so JVM tests (no Android Keystore) can inject a fake cipher. */
    protected open fun createBox(): SecretBox = KeystoreBox()

    lateinit var db: AppDb; private set
    lateinit var vodDb: VodDb; private set
    lateinit var settings: SettingsStore; private set
    lateinit var repo: Repo; private set
    lateinit var vodRepo: VodRepository; private set
    lateinit var cacheMgr: CacheManager; private set
    lateinit var hub: PlayerHub; private set

    override fun onCreate() {
        super.onCreate()
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { th, e ->
            runCatching { java.io.File(filesDir, CRASH_FILE).writeText("${java.util.Date()}\n${android.util.Log.getStackTraceString(e).take(6000)}") }
            prev?.uncaughtException(th, e)
        }
        db = Room.databaseBuilder(this, AppDb::class.java, "iptv.db").fallbackToDestructiveMigration().build()
        vodDb = Room.databaseBuilder(this, VodDb::class.java, "vod.db").fallbackToDestructiveMigration().build()
        settings = SettingsStore(this)
        val http = OkHttpClient.Builder().retryOnConnectionFailure(true).build()
        repo = Repo(this, db, createBox(), http, settings)
        vodRepo = VodRepository(vodDb, StremioAddonClient(http))
        cacheMgr = CacheManager(this)
        hub = PlayerHub(this, settings, http, cacheMgr)
        hub.resolver = { repo.resolve(it) }
        hub.catchupBuilder = { item, newStart ->
            repo.channel(item.channelUid)?.let { ch -> repo.resolveCatchup(ch, com.advancediptv.app.data.Program(newStart, item.catchEnd, item.subtitle.substringBefore(" · "))) }
        }
        hub.historySink = { item, pos, dur -> repo.recordHistory(item, pos, dur) }
    }
}

const val CRASH_FILE = "last_crash.txt"

object LocaleHelper {
    private const val P = "ui_prefs"
    fun saved(ctx: Context): String = ctx.getSharedPreferences(P, Context.MODE_PRIVATE).getString("lang", "he") ?: "he"
    fun save(ctx: Context, lang: String) { ctx.getSharedPreferences(P, Context.MODE_PRIVATE).edit().putString("lang", lang).apply() }

    /** Wraps a context so resources + layout direction follow the chosen app language (Hebrew/RTL by default). */
    fun wrap(base: Context): Context {
        val loc = Locale(saved(base))
        Locale.setDefault(loc)
        val cfg = Configuration(base.resources.configuration)
        cfg.setLocale(loc); cfg.setLayoutDirection(loc)
        return base.createConfigurationContext(cfg)
    }
}
