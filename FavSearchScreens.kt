package com.advancediptv.app.ui

import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.advancediptv.app.data.*

private fun openItem(vm: MainViewModel, nav: NavHostController, c: ChannelEntity, list: List<ChannelEntity>, idx: Int) {
    if (c.kind == K.SERIES && c.seriesId.isNotBlank()) nav.navigate("series/${android.net.Uri.encode(c.uid)}")
    else { if (c.kind == K.LIVE) vm.play(list, idx) else vm.play(listOf(c), 0); nav.navigate("player") }
}

@Composable
fun FavoritesScreen(vm: MainViewModel, nav: NavHostController, initialTab: Int) {
    var tab by rememberSaveable { mutableStateOf(initialTab) }
    val favs by vm.favChannels.collectAsState()
    val recent by vm.recent.collectAsState()
    val hidden by vm.hidden.collectAsState()
    var group by rememberSaveable { mutableStateOf("") }
    var confirmClear by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf<ChannelEntity?>(null) }
    val gate = rememberPinGate(vm)
    val locks by vm.locks.collectAsState()
    val groups = favs.map { it.favGroup }.distinct()
    val filtered = favs.filter { it.ch.uid !in hidden && (group.isEmpty() || it.favGroup == group) }
    val chList = filtered.map { it.ch }

    Column(Modifier.fillMaxSize().padding(8.dp)) {
        TabRow(selectedTabIndex = tab) {
            Tab(tab == 0, { tab = 0 }, text = { Text(t("מועדפים", "Favorites")) })
            Tab(tab == 1, { tab = 1 }, text = { Text(t("צפייה אחרונה", "Recently watched")) })
        }
        if (tab == 0) {
            if (favs.isEmpty()) EmptyState(t("אין מועדפים עדיין", "No favorites yet"), t("לחיצה ארוכה על ערוץ, סרט או סדרה (או החזקת OK בשלט) מוסיפה למועדפים", "Long-press an item to add it to favorites"))
            else {
                if (groups.size > 1) ChipRow(listOf("" to t("הכל", "All")) + groups.map { it to it }, group) { group = it }
                LazyColumn(Modifier.weight(1f)) {
                    items(filtered.size, key = { filtered[it].ch.uid }) { i ->
                        val f = filtered[i]
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.weight(1f)) {
                                ChannelRow(f.ch, null, true, f.ch.uid in locks, onClick = { gate.require(f.ch.uid) { openItem(vm, nav, f.ch, chList, i) } }, onLong = { menu = f.ch })
                            }
                            Text("▲", Modifier.tv({ vm.moveFavorite(filtered, i, -1) }).padding(10.dp))
                            Text("▼", Modifier.tv({ vm.moveFavorite(filtered, i, +1) }).padding(10.dp))
                        }
                    }
                }
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                if (recent.isNotEmpty()) TextButton(onClick = { confirmClear = true }) { Text(t("נקה היסטוריה", "Clear history")) }
            }
            if (recent.isEmpty()) EmptyState(t("אין היסטוריית צפייה", "Nothing watched yet"), t("ההיסטוריה נשמרת רק אם היא מופעלת בהגדרות", "History is stored only when enabled in Settings"))
            LazyColumn(Modifier.weight(1f)) {
                items(recent, key = { it.key }) { h ->
                    Row(Modifier.fillMaxWidth().tv({ vm.playHistory(h) { nav.navigate("player") } }, { vm.deleteHistory(h.key) }).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Logo(h.logo, h.title, 44.dp); Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(h.title, fontWeight = FontWeight.Medium, maxLines = 1)
                            Text(listOf(kindName(h.kind), h.subtitle, fmtDateTime(h.updated)).filter { it.isNotBlank() }.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                            if (h.durMs > 0) LinearProgressIndicator(progress = { (h.posMs.toFloat() / h.durMs).coerceIn(0f, 1f) }, Modifier.fillMaxWidth().padding(top = 3.dp))
                        }
                        Text("✕", Modifier.tv({ vm.deleteHistory(h.key) }).padding(10.dp))
                    }
                }
            }
        }
    }
    if (confirmClear) ConfirmDialog(t("נקה היסטוריה", "Clear history"), t("למחוק את כל היסטוריית הצפייה ונקודות ההמשך?", "Delete all history and resume points?"), t("מחק", "Delete"), { vm.clearHistory() }, { confirmClear = false })
    menu?.let { c -> ItemMenu(c, vm, { menu = null }) { val i = chList.indexOf(c); openItem(vm, nav, c, chList, i.coerceAtLeast(0)) } }
    PinGateHost(gate)
}

@Composable
private fun kindName(k: String) = when (k) { "LIVE" -> t("שידור חי", "Live"); "MOVIE" -> t("סרט", "Movie"); "EPISODE" -> t("פרק", "Episode"); "CATCHUP" -> t("ארכיון", "Catch-up"); else -> k }

@Composable
fun SearchScreen(vm: MainViewModel, nav: NavHostController) {
    var q by rememberSaveable { mutableStateOf("") }
    val src by vm.active.collectAsState()
    var chs by remember { mutableStateOf<List<ChannelEntity>>(emptyList()) }
    var progs by remember { mutableStateOf<List<Pair<ChannelEntity, Program>>>(emptyList()) }
    var sel by remember { mutableStateOf<Pair<ChannelEntity, Program>?>(null) }
    val hidden by vm.hidden.collectAsState()
    val gate = rememberPinGate(vm)
    val kindTitles = listOf(K.LIVE to t("ערוצים", "Channels"), K.MOVIE to t("סרטים", "Movies"), K.SERIES to t("סדרות", "Series"))
    val progTitle = t("תוכניות", "Programmes"); val noRes = t("לא נמצאו תוצאות", "No results")
    LaunchedEffect(q, src?.id) {
        val s = src ?: return@LaunchedEffect
        if (q.trim().length < 2) { chs = emptyList(); progs = emptyList(); return@LaunchedEffect }
        kotlinx.coroutines.delay(250)
        chs = vm.repo.search(s.id, q).filter { it.uid !in hidden }
        progs = vm.repo.searchPrograms(s.id, q).mapNotNull { (e, c) -> c?.let { it to Program(e.start, e.end, e.title, e.descr) } }
    }
    Column(Modifier.fillMaxSize().padding(8.dp)) {
        SearchField(q, { q = it }, hint = t("חיפוש ערוצים, סרטים, סדרות ותוכניות…", "Search channels, movies, series, programmes…"))
        if (src == null) EmptyState(t("אין מקור פעיל", "No active source"), "", t("הוסף מקור", "Add source")) { nav.go("sources") }
        else if (q.trim().length < 2) EmptyState(t("הקלד לפחות 2 תווים", "Type at least 2 characters"))
        else LazyColumn {
            val groupsByKind = chs.groupBy { it.kind }
            kindTitles.forEach { (k, title) ->
                val l = groupsByKind[k].orEmpty()
                if (l.isNotEmpty()) {
                    item { SectionTitle("$title (${l.size})") }
                    items(l, key = { it.uid }) { c -> ChannelRow(c, null, false, false, onClick = { gate.require(c.uid) { openItem(vm, nav, c, l, l.indexOf(c)) } }, onLong = {}) }
                }
            }
            if (progs.isNotEmpty()) {
                item { SectionTitle("$progTitle (${progs.size})") }
                items(progs) { (c, p) ->
                    Column(Modifier.fillMaxWidth().tv({ sel = c to p }).padding(10.dp)) {
                        Text(p.title, fontWeight = FontWeight.Medium, maxLines = 1)
                        Text("${c.name} · ${fmtDay(p.start)} ${fmtClock(p.start)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (chs.isEmpty() && progs.isEmpty()) item { Text(noRes, Modifier.padding(16.dp)) }
        }
    }
    sel?.let { (c, p) -> ProgramDialog(vm, nav, c, p) { sel = null } }
    PinGateHost(gate)
}
