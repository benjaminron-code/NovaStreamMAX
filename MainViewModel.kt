package com.advancediptv.app.ui

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.mutableStateMapOf
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.advancediptv.app.IptvApp
import com.advancediptv.app.LocaleHelper
import com.advancediptv.app.data.*
import com.advancediptv.app.diagnostics.*
import com.advancediptv.app.iptv.Episode
import com.advancediptv.app.player.PlayItem
import com.advancediptv.app.settings.AppSettings
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val a = app as IptvApp
    val repo = a.repo
    val store = a.settings
    val hub = a.hub
    val cacheMgr = a.cacheMgr

    val s: StateFlow<AppSettings> = store.state
    val sources: StateFlow<List<Source>> = repo.sources.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** The source whose content is shown; falls back to the first one when the saved id is gone. */
    val active: StateFlow<Source?> = combine(sources, s) { l, st -> l.firstOrNull { it.id == st.activeSourceId } ?: l.firstOrNull() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val toast = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val connInfo = repo.connInfo
    fun refreshConn(src: Source) { viewModelScope.launch { repo.refreshConnInfo(src) } }
    /** sourceId -> progress text while loading (also prevents double loads from the UI). */
    val loading = MutableStateFlow<Map<Long, String>>(emptyMap())

    val favorites = repo.user.favorites().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val favSet: StateFlow<Set<String>> = favorites.map { l -> l.map { it.uid }.toSet() }.stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())
    val favGroups = repo.user.favoriteGroups().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val favChannels = repo.user.favoriteChannels().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val hidden: StateFlow<Set<String>> = repo.user.hidden().map { it.toSet() }.stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())
    val locks: StateFlow<Set<String>> = repo.user.locks().map { it.toSet() }.stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())
    val recent = repo.user.recent(60).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val unlocked = MutableStateFlow<Set<String>>(emptySet())

    val nowNext = mutableStateMapOf<String, Pair<Program?, Program?>>()

    init {
        viewModelScope.launch { runCatching { repo.autoRefresh() } }
        viewModelScope.launch { // keep the player in sync with buffer/track settings
            s.map { it.bufferConfig() to (it.audioLang to it.subLang) }.distinctUntilChanged().drop(1).collect { hub.applySettings() }
        }
    }

    // -------------------------------------------------------------- content flows
    fun groups(kind: String): Flow<List<GroupCount>> = active.flatMapLatest { src -> if (src == null) flowOf(emptyList()) else repo.groups(src.id, kind) }
    fun channels(kind: String, group: String?): Flow<List<ChannelEntity>> =
        active.flatMapLatest { src -> if (src == null) flowOf(emptyList()) else repo.channels(src.id, kind, group) }
    fun catchupChannels(): Flow<List<ChannelEntity>> = active.flatMapLatest { src -> if (src == null) flowOf(emptyList()) else repo.catchupChannels(src.id) }

    fun gKey(kind: String, group: String) = "g|$kind|${active.value?.id}|$group"

    fun isLocked(key: String) = key in locks.value && key !in unlocked.value
    fun relock() { unlocked.value = emptySet() }

    // -------------------------------------------------------------- sources
    fun saveSource(src: Source, file: Uri?, refreshAfter: Boolean = true) = viewModelScope.launch {
        try {
            var id = repo.saveSource(src)
            if (file != null) { val u = repo.importFile(file, id); repo.saveSource(src.copy(id = id, url = u)) }
            if (active.value == null || s.value.activeSourceId !in sources.value.map { it.id }) store.activeSource(id)
            if (refreshAfter) refresh(id)
        } catch (e: Exception) { toast.tryEmit(e.hebrew()) }
    }

    fun deleteSource(id: Long) = viewModelScope.launch {
        repo.deleteSource(id)
        if (s.value.activeSourceId == id) store.activeSource(-1)
    }

    fun setActive(id: Long) { store.activeSource(id) }

    fun refresh(id: Long, withEpg: Boolean = true) = viewModelScope.launch {
        if (loading.value.containsKey(id)) return@launch
        loading.update { it + (id to "מתחיל…") }
        try {
            val msg = repo.refreshSource(id) { p -> loading.update { m -> m + (id to p) } }
            toast.tryEmit(msg); com.advancediptv.app.DebugLog.add("refresh source: $msg")
            if (withEpg) {
                loading.update { it + (id to "טוען מדריך שידורים…") }
                runCatching { repo.refreshEpg(id) }.onSuccess { if (it > 0) toast.tryEmit("נטענו $it תוכניות EPG") }
                    .onFailure { toast.tryEmit("EPG: ${it.hebrew()}") }
            }
        } catch (e: Exception) { toast.tryEmit("שגיאה: ${e.hebrew()}"); com.advancediptv.app.DebugLog.add("refresh source failed: ${e.hebrew()}") }
        finally { loading.update { it - id } }
    }

    fun refreshEpg(id: Long) = viewModelScope.launch {
        if (loading.value.containsKey(id)) return@launch
        loading.update { it + (id to "טוען מדריך שידורים…") }
        try { toast.tryEmit("נטענו ${repo.refreshEpg(id)} תוכניות EPG") } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) { toast.tryEmit("EPG: ${e.hebrew()}") }
        finally { loading.update { it - id } }
    }

    fun test(src: Source) = viewModelScope.launch {
        toast.tryEmit("בודק חיבור…")
        try { toast.tryEmit(repo.testSource(src)) } catch (e: Exception) { toast.tryEmit("הבדיקה נכשלה: ${e.hebrew()}") }
    }

    // -------------------------------------------------------------- user data
    fun toggleFavorite(uid: String, group: String = "כללי") = viewModelScope.launch {
        if (uid in favSet.value) repo.user.removeFavorite(uid)
        else repo.user.putFavorite(FavoriteEntity(uid, group, (favorites.value.maxOfOrNull { it.sortIdx } ?: 0) + 1, System.currentTimeMillis()))
    }
    fun addFavorite(uid: String, group: String) = viewModelScope.launch {
        repo.user.putFavorite(FavoriteEntity(uid, group.ifBlank { "כללי" }, (favorites.value.maxOfOrNull { it.sortIdx } ?: 0) + 1, System.currentTimeMillis()))
    }
    fun moveFavorite(list: List<FavChannel>, index: Int, delta: Int) = viewModelScope.launch {
        val j = index + delta; if (j !in list.indices) return@launch
        val reordered = list.toMutableList().apply { add(j, removeAt(index)) }
        reordered.forEachIndexed { i, f -> repo.user.setFavIdx(f.ch.uid, i) }
    }
    fun toggleHidden(key: String) = viewModelScope.launch { if (key in hidden.value) repo.user.unhide(key) else repo.user.hide(HiddenEntity(key)) }
    fun toggleLock(key: String) = viewModelScope.launch { if (key in locks.value) repo.user.unlock(key) else repo.user.lock(LockEntity(key)) }
    fun deleteHistory(key: String) = viewModelScope.launch { repo.user.deleteHistory(key) }
    fun clearHistory() = viewModelScope.launch { repo.user.clearHistory() }

    // -------------------------------------------------------------- PIN
    fun hasPin() = s.value.pinHash.isNotEmpty()
    private fun hash(pin: String) = sha256("advanced-iptv:$pin")
    fun checkPin(pin: String) = hash(pin) == s.value.pinHash
    fun setPin(pin: String) = store.pinHash(if (pin.isEmpty()) "" else hash(pin))
    fun unlockForSession(key: String) { unlocked.update { it + key } }

    // -------------------------------------------------------------- playback
    fun play(list: List<ChannelEntity>, index: Int) {
        val ch = list.getOrNull(index) ?: return
        if (ch.kind == K.LIVE) store.lastChannel(ch.uid)
        hub.playQueue(list, index)
    }
    fun playItem(i: PlayItem) = hub.play(i)
    fun playEpisode(series: ChannelEntity, ep: Episode) = viewModelScope.launch { hub.play(repo.resolveEpisode(series, ep)) }
    fun playCatchup(ch: ChannelEntity, p: Program) = viewModelScope.launch { hub.play(repo.resolveCatchup(ch, p)) }
    fun playHistory(h: HistoryEntity, onReady: () -> Unit) = viewModelScope.launch {
        val item = repo.resolveHistory(h)
        if (item == null) toast.tryEmit("הפריט כבר אינו זמין במקור") else { hub.play(item); onReady() }
    }
    fun playLast(onReady: () -> Unit) = viewModelScope.launch {
        val uid = s.value.lastChannelUid
        val ch = if (uid.isNotBlank()) repo.channel(uid) else null
        if (ch != null) { hub.playQueue(listOf(ch), 0); onReady() }
    }

    fun loadNowNext(list: List<ChannelEntity>) = viewModelScope.launch {
        val m = runCatching { repo.nowNext(list) }.getOrNull() ?: return@launch
        m.forEach { (k, v) -> nowNext[k] = v }
    }

    fun setLanguage(lang: String, ctx: android.content.Context) { LocaleHelper.save(ctx, lang); store.language(lang) }
}
