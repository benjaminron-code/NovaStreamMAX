package com.advancediptv.app.ui

import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.advancediptv.app.catchup.CatchupEngine
import com.advancediptv.app.data.*

private const val NAME_W = 130

@Composable
fun EpgScreen(vm: MainViewModel, nav: NavHostController) {
    val st by vm.s.collectAsState()
    val src by vm.active.collectAsState()
    val groups by remember { vm.groups(K.LIVE) }.collectAsState(emptyList())
    var group by rememberSaveable { mutableStateOf<String?>(null) }
    val effGroup = group ?: groups.firstOrNull()?.name
    val chs by remember(effGroup) { vm.channels(K.LIVE, effGroup) }.collectAsState(emptyList())
    val hidden by vm.hidden.collectAsState()
    val loading by vm.loading.collectAsState()
    var day by rememberSaveable { mutableStateOf(0) }
    var q by rememberSaveable { mutableStateOf("") }
    var sel by remember { mutableStateOf<Pair<ChannelEntity, Program>?>(null) }
    val isTv = LocalIsTv.current
    val ppm = if (isTv) 4 else if (androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp < 600) 2 else 3
    val now = System.currentTimeMillis()
    val dayStart = startOfDay(now) + day * DAY
    val shown = remember(chs, hidden) { chs.filter { it.uid !in hidden }.take(150) }
    var progs by remember { mutableStateOf<Map<String, List<Program>>>(emptyMap()) }
    var results by remember { mutableStateOf<List<Pair<ChannelEntity, Program>>>(emptyList()) }
    val h = rememberScrollState()
    val density = LocalDensity.current
    val gate = rememberPinGate(vm)

    if (src == null) { EmptyState(t("אין מקור פעיל", "No active source"), "", t("הוסף מקור", "Add source")) { nav.go("sources") }; return }

    var epgError by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(shown, dayStart, st.epgOffsetHours, loading.isEmpty()) {
        try { progs = vm.repo.programsMany(shown, dayStart, dayStart + DAY); epgError = null }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Throwable) { progs = emptyMap(); epgError = e.hebrew() }
    }
    LaunchedEffect(dayStart) {
        if (day == 0) { val mins = ((now - dayStart) / 60000L - 30L).coerceAtLeast(0L).toInt(); h.scrollTo(with(density) { (mins * ppm).dp.roundToPx() }) } else h.scrollTo(0)
    }
    LaunchedEffect(q) {
        if (q.length < 2) { results = emptyList(); return@LaunchedEffect }
        kotlinx.coroutines.delay(300)
        val rows = try { vm.repo.searchPrograms(src!!.id, q) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) { emptyList() }
        results = rows.mapNotNull { (e, c) -> c?.let { it to Program(e.start, e.end, e.title, e.descr, if (e.hasArchive) true else null) } }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SearchField(q, { q = it }, Modifier.weight(1f), t("חיפוש תוכניות…", "Search programmes…"))
            TextButton(enabled = !loading.containsKey(src!!.id), onClick = { vm.refreshEpg(src!!.id) }) {
                Text(if (loading.containsKey(src!!.id)) t("טוען…", "Loading…") else t("רענן EPG", "Refresh EPG"))
            }
        }
        if (q.length >= 2) {
            if (results.isEmpty()) Text(t("לא נמצאו תוכניות", "No programmes found"), Modifier.padding(16.dp))
            LazyColumn(Modifier.weight(1f)) {
                items(results) { (c, p) ->
                    Row(Modifier.fillMaxWidth().tv({ sel = c to p }).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Logo(c.logo, c.name, 36.dp); Spacer(Modifier.width(10.dp))
                        Column { Text(p.title, fontWeight = FontWeight.Medium, maxLines = 1); Text("${c.name} · ${fmtDay(p.start)} ${fmtClock(p.start)}–${fmtClock(p.end)}", style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
        } else {
            ChipRow(groups.map { it.name to it.name }, effGroup ?: "") { group = it }
            LazyRowDays(day, st.archiveDays) { day = it }
            // time header
            Row(Modifier.fillMaxWidth()) {
                Spacer(Modifier.width(NAME_W.dp))
                Row(Modifier.weight(1f).horizontalScroll(h)) {
                    for (hr in 0 until 24) Text("%02d:00".format(hr), Modifier.width((60 * ppm).dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
            }
            epgError?.let { Text("EPG: $it", color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(8.dp)) }
            val withData = progs.values.sumOf { it.size }
            if (shown.isNotEmpty() && withData == 0 && !loading.containsKey(src!!.id))
                Text(t("אין נתוני EPG ליום זה. טען EPG (XMLTV) או בחר יום/קטגוריה אחרת.", "No EPG data for this day. Load EPG or pick another day."),
                    Modifier.padding(12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            LazyColumn(Modifier.weight(1f)) {
                items(shown, key = { it.uid }) { c ->
                    Row(Modifier.fillMaxWidth().height(58.dp).padding(vertical = 1.dp)) {
                        Row(Modifier.width(NAME_W.dp).fillMaxHeight().tv({ gate.require(c.uid) { vm.play(shown, shown.indexOf(c)); nav.navigate("player") } }).padding(4.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Logo(c.logo, c.name, 28.dp); Spacer(Modifier.width(4.dp))
                            Text(c.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium)
                        }
                        Row(Modifier.weight(1f).horizontalScroll(h)) {
                            var cursor = dayStart
                            val l = progs[c.uid].orEmpty()
                            val w = vm.repo.archiveWindow(c)
                            for (p in l.take(120)) {
                                val s0 = maxOf(p.start, cursor); val e0 = minOf(p.end, dayStart + DAY)
                                if (e0 <= s0) continue
                                if (s0 > cursor) Spacer(Modifier.width(((((s0 - cursor) / 60000f) * ppm)).coerceAtLeast(0f).dp))
                                val live = now in p.start until p.end
                                val avail = st.archiveEnabled && CatchupEngine.supported(c) && CatchupEngine.isAvailable(p, w, now)
                                Column(
                                    Modifier.width((((e0 - s0) / 60000f) * ppm).dp.coerceAtLeast(12.dp)).fillMaxHeight().padding(1.dp)
                                        .tv({ sel = c to p }, shape = RoundedCornerShape(6.dp))
                                        .background(if (live) MaterialTheme.colorScheme.primary.copy(alpha = .35f) else MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(6.dp))
                                        .padding(horizontal = 5.dp, vertical = 2.dp)
                                ) {
                                    Text(p.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Medium)
                                    Text(fmtClock(p.start) + if (avail) " ⟲" else "", maxLines = 1, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    if (live) LinearProgressIndicator(progress = { ((now - p.start).toFloat() / (p.end - p.start).coerceAtLeast(1)).coerceIn(0f, 1f) },
                                        Modifier.fillMaxWidth().padding(top = 2.dp), color = androidx.compose.ui.graphics.Color(0xFFFF5252))
                                }
                                cursor = e0
                            }
                            Spacer(Modifier.width(((1440 * ppm).toFloat() - ((cursor - dayStart) / 60000f) * ppm).coerceAtLeast(0f).dp))
                        }
                    }
                }
            }
        }
    }
    sel?.let { (c, p) -> ProgramDialog(vm, nav, c, p) { sel = null } }
    PinGateHost(gate)
}

@Composable
fun LazyRowDays(day: Int, archiveDays: Int, onSelect: (Int) -> Unit) {
    val now = System.currentTimeMillis()
    val items = (2 downTo -archiveDays).map { off ->
        val label = when (off) { 0 -> t("היום", "Today"); 1 -> t("מחר", "Tomorrow"); -1 -> t("אתמול", "Yesterday"); else -> fmtDay(now + off * DAY) }
        off.toString() to label
    }
    ChipRow(items, day.toString()) { onSelect(it.toInt()) }
}

@Composable
fun ProgramDialog(vm: MainViewModel, nav: NavHostController, c: ChannelEntity, p: Program, onDismiss: () -> Unit) {
    val now = System.currentTimeMillis()
    val st by vm.s.collectAsState()
    val w = vm.repo.archiveWindow(c)
    val avail = st.archiveEnabled && CatchupEngine.supported(c) && CatchupEngine.isAvailable(p, w, now)
    AlertDialog(onDismissRequest = onDismiss, title = { Text(p.title) }, dismissButton = { TextButton(onClick = onDismiss) { Text(t("סגור", "Close")) } },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("${c.name} · ${fmtDay(p.start)} ${fmtClock(p.start)}–${fmtClock(p.end)} (${(p.end - p.start) / 60000} ${t("דק'", "min")})", color = MaterialTheme.colorScheme.primary)
                if (p.descr.isNotBlank()) Text(p.descr) else Text(t("אין תיאור זמין מהמקור", "No description from the source"), color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (p.end <= now && !avail) Text(t("התוכנית אינה זמינה בארכיון (מחוץ לטווח או שהספק אינו תומך)", "Not available in the archive (out of range or unsupported)"),
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            Row {
                if (avail) Button(onClick = { vm.playCatchup(c, p); onDismiss(); nav.navigate("player") }) { Text(t("צפה בארכיון", "Watch from archive")) }
                if (p.end > now) Button(onClick = { vm.play(listOf(c), 0); onDismiss(); nav.navigate("player") }) { Text(t("עבור לערוץ", "Watch live")) }
            }
        })
}
