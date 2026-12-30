package com.advancediptv.app.ui

import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import coil.compose.AsyncImage
import com.advancediptv.app.data.*
import com.advancediptv.app.iptv.Episode
import com.advancediptv.app.iptv.SeriesInfo
import com.advancediptv.app.iptv.VodInfo

/** Movies & Series browser (poster grid with categories). */
@Composable
fun VodScreen(vm: MainViewModel, nav: NavHostController, kind: String) {
    val groups by remember(kind) { vm.groups(kind) }.collectAsState(emptyList())
    var group by rememberSaveable(kind) { mutableStateOf<String?>(null) }
    val list by remember(kind, group) { vm.channels(kind, group) }.collectAsState(emptyList())
    val hidden by vm.hidden.collectAsState()
    val st by vm.s.collectAsState()
    var q by rememberSaveable(kind) { mutableStateOf("") }
    var menu by remember { mutableStateOf<ChannelEntity?>(null) }
    var detail by remember { mutableStateOf<ChannelEntity?>(null) }
    val src by vm.active.collectAsState()
    val gate = rememberPinGate(vm)
    if (src == null) { EmptyState(t("אין מקור פעיל", "No active source"), "", t("הוסף מקור", "Add source")) { nav.go("sources") }; return }
    val shown = remember(list, hidden, q) { list.filter { it.uid !in hidden && (q.isBlank() || it.name.contains(q, true)) } }
    val vis = groups.filter { vm.gKey(kind, it.name) !in hidden }

    fun open(c: ChannelEntity) = gate.require(c.uid) {
        if (kind == K.SERIES && c.seriesId.isNotBlank()) nav.navigate("series/${android.net.Uri.encode(c.uid)}")
        else if (kind == K.MOVIE) detail = c
        else { vm.play(listOf(c), 0); nav.navigate("player") }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 8.dp)) {
        SearchField(q, { q = it })
        ChipRow(listOf("" to t("הכל", "All")) + vis.map { it.name to "${it.name} (${it.cnt})" }, group ?: "") { k ->
            if (k.isEmpty()) group = null else gate.require(vm.gKey(kind, k)) { group = k }
        }
        if (shown.isEmpty()) EmptyState(if (kind == K.MOVIE) t("אין סרטים", "No movies") else t("אין סדרות", "No series"),
            t("המקור אינו מספק תוכן מסוג זה, או שהרשימה טרם נטענה", "The source has no such content or it is not loaded yet"))
        else ChannelList(shown, vm, true, null, Modifier.weight(1f), poster = true, onOpen = { open(shown[it]) }, onMenu = { menu = it })
    }
    menu?.let { c -> ItemMenu(c, vm, { menu = null }) { open(c) } }
    detail?.let { MovieDialog(vm, it, { detail = null }) { nav.navigate("player") } }
    PinGateHost(gate)
}

@Composable
private fun MovieDialog(vm: MainViewModel, ch: ChannelEntity, onDismiss: () -> Unit, onPlay: () -> Unit) {
    var info by remember { mutableStateOf<VodInfo?>(null) }
    var resume by remember { mutableStateOf(0L) }
    val fav by vm.favSet.collectAsState()
    LaunchedEffect(ch.uid) { info = vm.repo.vodInfo(ch); resume = vm.repo.user.historyOf(ch.uid)?.posMs ?: 0 }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(ch.name) }, dismissButton = { TextButton(onClick = onDismiss) { Text(t("סגור", "Close")) } },
        confirmButton = {
            Row {
                TextButton(onClick = { vm.toggleFavorite(ch.uid) }) { Text(if (ch.uid in fav) t("הסר ממועדפים", "Unfavorite") else t("הוסף למועדפים", "Favorite")) }
                Button(onClick = { vm.play(listOf(ch), 0); onDismiss(); onPlay() }) {
                    Text(if (resume > 30_000 && vm.s.value.resumeEnabled) "${t("המשך מ", "Resume at ")}${fmtDuration(resume)}" else t("נגן", "Play"))
                }
            }
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (ch.logo.isNotBlank()) AsyncImage(ch.logo, ch.name, Modifier.height(220.dp).align(Alignment.CenterHorizontally), contentScale = ContentScale.Fit)
                val meta = listOfNotNull(info?.genre?.takeIf { it.isNotBlank() }, (info?.year?.takeIf { it.isNotBlank() } ?: ch.year.takeIf { it.isNotBlank() })?.take(4),
                    (info?.rating?.takeIf { it.isNotBlank() } ?: ch.rating.takeIf { it.isNotBlank() })?.let { "★ $it" }, info?.duration?.takeIf { it.isNotBlank() }).joinToString(" · ")
                if (meta.isNotEmpty()) Text(meta, color = MaterialTheme.colorScheme.primary)
                info?.plot?.takeIf { it.isNotBlank() }?.let { Text(it) }
                info?.cast?.takeIf { it.isNotBlank() }?.let { Text("${t("שחקנים", "Cast")}: $it", style = MaterialTheme.typography.bodySmall) }
                if (info == null) Text(t("טוען פרטים מהשרת…", "Loading details…"), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        })
}

@Composable
fun SeriesDetailScreen(vm: MainViewModel, nav: NavHostController, uid: String) {
    var ch by remember { mutableStateOf<ChannelEntity?>(null) }
    var info by remember { mutableStateOf<SeriesInfo?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    var season by rememberSaveable { mutableStateOf(1) }
    val fav by vm.favSet.collectAsState()
    var last by remember { mutableStateOf<HistoryEntity?>(null) }
    LaunchedEffect(uid) {
        val c = vm.repo.channel(uid) ?: run { err = "הסדרה לא נמצאה"; return@LaunchedEffect }
        ch = c
        try {
            val i = vm.repo.seriesInfo(c); info = i; season = i.seasons.firstOrNull() ?: 1
            last = vm.recent.value.firstOrNull { it.seriesUid == uid }
        } catch (e: Exception) { err = e.hebrew() }
    }
    val c = ch
    Column(Modifier.fillMaxSize().padding(12.dp)) {
        if (c != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Logo(c.logo, c.name, 72.dp)
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(c.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(listOf(c.genre, c.year, c.rating.takeIf { it.isNotBlank() }?.let { "★ $it" }).filter { !it.isNullOrBlank() }.joinToString(" · "), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton(onClick = { vm.toggleFavorite(c.uid) }) { Text(if (c.uid in fav) t("♥ במועדפים", "♥ Favorite") else t("♡ הוסף למועדפים", "♡ Favorite")) }
            }
            (info?.plot?.takeIf { it.isNotBlank() } ?: c.plot.takeIf { it.isNotBlank() })?.let { Text(it, maxLines = 4, modifier = Modifier.padding(vertical = 6.dp)) }
        }
        err?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        val i = info
        if (i == null && err == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (i != null && c != null) {
            last?.let { h ->
                Button(onClick = { vm.playHistory(h) { nav.navigate("player") } }, Modifier.padding(vertical = 4.dp)) {
                    Text("${t("המשך מהפרק האחרון", "Resume last episode")}: ${h.subtitle}")
                }
            }
            ChipRow(i.seasons.map { it.toString() to "${t("עונה", "Season")} $it" }, season.toString()) { season = it.toInt() }
            LazyColumn(Modifier.weight(1f)) {
                items(i.episodes[season].orEmpty()) { ep ->
                    Row(Modifier.fillMaxWidth().tv({ vm.playEpisode(c, ep); nav.navigate("player") }).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("${ep.num}", Modifier.width(36.dp), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                        Column(Modifier.weight(1f)) {
                            Text(ep.title, fontWeight = FontWeight.Medium)
                            if (ep.plot.isNotBlank()) Text(ep.plot, maxLines = 2, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (ep.durationSec > 0) Text(fmtDuration(ep.durationSec * 1000L), style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}
