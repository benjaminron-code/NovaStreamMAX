package com.advancediptv.app.ui

import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.advancediptv.app.data.*

/** List or tile view of channels with now/next loading for the visible window. */
@Composable
fun ChannelList(
    list: List<ChannelEntity>, vm: MainViewModel, tiles: Boolean, selectedUid: String?, modifier: Modifier = Modifier,
    poster: Boolean = false, onOpen: (Int) -> Unit, onMenu: (ChannelEntity) -> Unit,
) {
    val fav by vm.favSet.collectAsState(); val locks by vm.locks.collectAsState()
    val isTv = LocalIsTv.current
    if (tiles) {
        val gs = rememberLazyGridState()
        LazyVerticalGrid(GridCells.Adaptive(if (poster) (if (isTv) 160.dp else 120.dp) else (if (isTv) 150.dp else 110.dp)), modifier, gs, contentPadding = PaddingValues(4.dp)) {
            items(list.size, key = { list[it].uid }) { i ->
                val c = list[i]
                ChannelTile(c, c.uid in fav, c.uid in locks, { onOpen(i) }, { onMenu(c) }, poster)
            }
        }
    } else {
        val ls = rememberLazyListState()
        val page by remember { derivedStateOf { ls.firstVisibleItemIndex / 15 } }
        LaunchedEffect(list, page) {
            if (list.isNotEmpty() && list.first().kind == K.LIVE) {
                val from = (page * 15).coerceAtMost(list.size); vm.loadNowNext(list.subList(from, minOf(list.size, from + 45)))
            }
        }
        LazyColumn(modifier, ls) {
            items(list.size, key = { list[it].uid }) { i ->
                val c = list[i]
                ChannelRow(c, vm.nowNext[c.uid], c.uid in fav, c.uid in locks, selected = c.uid == selectedUid, onClick = { onOpen(i) }, onLong = { onMenu(c) })
            }
        }
    }
}

@Composable
fun LiveScreen(vm: MainViewModel, nav: NavHostController, isTv: Boolean) {
    val st by vm.s.collectAsState()
    val groups by remember { vm.groups(K.LIVE) }.collectAsState(emptyList())
    var group by rememberSaveable { mutableStateOf<String?>(null) }
    val chs by remember(group) { vm.channels(K.LIVE, group) }.collectAsState(emptyList())
    val hidden by vm.hidden.collectAsState()
    val playState by vm.hub.state.collectAsState()
    var menu by remember { mutableStateOf<ChannelEntity?>(null) }
    var groupMenu by remember { mutableStateOf<String?>(null) }
    var pinAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val gate = rememberPinGate(vm)
    val wideWidth = LocalConfiguration.current.screenWidthDp
    val wide = wideWidth >= 840
    val inline = wide && !isTv
    val visibleGroups = groups.filter { vm.gKey(K.LIVE, it.name) !in hidden }
    val shown = remember(chs, hidden, st.sortBy) {
        chs.filter { it.uid !in hidden }.let { if (st.sortBy == "name") it.sortedBy { c -> c.name.lowercase() } else it }
    }
    val src by vm.active.collectAsState()

    if (src == null) { EmptyState(t("אין מקור פעיל", "No active source"), t("הוסף מקור כדי לראות ערוצים", "Add a source to see channels"), t("הוסף מקור", "Add source")) { nav.go("sources") }; return }

    fun openChannel(i: Int) {
        val c = shown[i]
        gate.require(vm.gKey(K.LIVE, c.groupName)) { gate.require(c.uid) {
            val already = playState.item?.channelUid == c.uid
            vm.play(shown, i)
            if (!inline || already) nav.navigate("player")
        } }
    }

    Row(Modifier.fillMaxSize()) {
        val showGroups = visibleGroups.size > 1   // a single category (e.g. only "ISRAEL") needs no filter: channels use the whole screen
        if (wide && showGroups) { // categories side panel
            LazyColumn(Modifier.width(210.dp).fillMaxHeight().background(MaterialTheme.colorScheme.surface), contentPadding = PaddingValues(6.dp)) {
                item { GroupItem(t("הכל", "All"), chs.size.takeIf { group == null } ?: 0, group == null, {}) { group = null } }
                items(visibleGroups, key = { it.name }) { g ->
                    GroupItem(g.name, g.cnt, group == g.name, { groupMenu = g.name }) { gate.require(vm.gKey(K.LIVE, g.name)) { group = g.name } }
                }
            }
        }
        Column(Modifier.weight(1f).fillMaxHeight().padding(horizontal = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { vm.store.listStyle(if (st.listStyle == "list") "tiles" else "list") }) {
                    Text(if (st.listStyle == "list") t("אריחים", "Tiles") else t("רשימה", "List"))
                }
                TextButton(onClick = { vm.store.sortBy(if (st.sortBy == "name") "provider" else "name") }) {
                    Text(if (st.sortBy == "name") "A-Z" else t("סדר ספק", "Provider"))
                }
            }
            if (!wide && showGroups) ChipRow(listOf("" to t("הכל", "All")) + visibleGroups.map { it.name to "${it.name} (${it.cnt})" }, group ?: "") { k ->
                if (k.isEmpty()) group = null else gate.require(vm.gKey(K.LIVE, k)) { group = k }
            }
            if (shown.isEmpty()) EmptyState(t("אין ערוצים להצגה", "No channels"), if (chs.isEmpty()) t("הרשימה ריקה – רענן את המקור", "Empty – refresh the source") else "")
            else ChannelList(shown, vm, st.listStyle == "tiles", playState.item?.channelUid, Modifier.weight(1f), onOpen = ::openChannel, onMenu = { menu = it })
        }
        if (inline) PreviewPanel(vm, nav, Modifier.width(380.dp).fillMaxHeight().padding(8.dp))
    }
    menu?.let { c -> ItemMenu(c, vm, { menu = null }) { val i = shown.indexOf(c); if (i >= 0) openChannel(i) } }
    groupMenu?.let { g ->
        val key = vm.gKey(K.LIVE, g)
        val locks by vm.locks.collectAsState()
        AlertDialog(onDismissRequest = { groupMenu = null }, title = { Text(g) }, confirmButton = {},
            dismissButton = { TextButton(onClick = { groupMenu = null }) { Text(t("סגור", "Close")) } },
            text = {
                Column {
                    Text(t("הסתר קטגוריה", "Hide category"), Modifier.fillMaxWidth().tv({ vm.toggleHidden(key); if (group == g) group = null; groupMenu = null }).padding(14.dp))
                    Text(if (key in locks) t("בטל נעילה (PIN)", "Unlock (PIN)") else t("נעל קטגוריה (PIN)", "Lock category (PIN)"),
                        Modifier.fillMaxWidth().tv({
                            if (!vm.hasPin()) vm.toast.tryEmit("הגדר קוד PIN בהגדרות ← בקרת הורים") else pinAction = { vm.toggleLock(key) }
                            groupMenu = null
                        }).padding(14.dp))
                }
            })
    }
    pinAction?.let { a -> PinDialog(t("קוד הורים", "Parental PIN"), vm::checkPin, { a(); pinAction = null }, { pinAction = null }) }
    PinGateHost(gate)
}

@Composable
private fun GroupItem(name: String, count: Int, selected: Boolean, onLong: () -> Unit, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 1.dp).background(if (selected) MaterialTheme.colorScheme.primary.copy(alpha = .15f) else Color.Transparent, RoundedCornerShape(10.dp))
        .tv(onClick, onLong).padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
        if (count > 0) Text("$count", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
fun PreviewPanel(vm: MainViewModel, nav: NavHostController, modifier: Modifier) {
    val ps by vm.hub.state.collectAsState()
    val item = ps.item
    Column(modifier) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp)).background(Color.Black).tv({ if (item != null) nav.navigate("player") })) {
            if (item != null) {
                VideoSurface(vm, Modifier.fillMaxSize())
                if (ps.loading) CircularProgressIndicator(Modifier.align(Alignment.Center))
                ps.error?.let { Text(it, color = Color.White, modifier = Modifier.align(Alignment.Center).padding(12.dp)) }
            } else Text(t("בחר ערוץ לצפייה", "Pick a channel"), Modifier.align(Alignment.Center), color = Color.Gray)
        }
        if (item != null) {
            Text(item.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp), maxLines = 2)
            vm.nowNext[item.channelUid]?.let { (n, x) ->
                n?.let { Text("${t("עכשיו", "Now")}: ${fmtClock(it.start)}–${fmtClock(it.end)} ${it.title}", style = MaterialTheme.typography.bodyMedium) }
                x?.let { Text("${t("הבא", "Next")}: ${fmtClock(it.start)} ${it.title}", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            ps.message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
            Row(Modifier.padding(top = 8.dp)) {
                Button(onClick = { nav.navigate("player") }) { Text(t("מסך מלא", "Fullscreen")) }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(onClick = { vm.hub.prev() }) { Text("▲") }
                Spacer(Modifier.width(4.dp))
                OutlinedButton(onClick = { vm.hub.next() }) { Text("▼") }
            }
        }
    }
}
