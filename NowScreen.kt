package com.advancediptv.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.advancediptv.app.data.*
import kotlinx.coroutines.delay

/** "On now": what is airing right now on the favourite channels (falls back to the first channels). */
@Composable
fun NowScreen(vm: MainViewModel, nav: NavHostController, isTv: Boolean) {
    val favs by vm.favChannels.collectAsState()
    val src by vm.active.collectAsState()
    val hidden by vm.hidden.collectAsState()
    val locks by vm.locks.collectAsState()
    var fallback by remember { mutableStateOf<List<ChannelEntity>>(emptyList()) }
    val liveFavs = favs.map { it.ch }.filter { it.kind == K.LIVE && it.uid !in hidden }
    val gate = rememberPinGate(vm)
    if (src == null) { EmptyState(t("אין מקור פעיל", "No active source"), "", t("הוסף מקור", "Add source")) { nav.go("sources") }; return }
    LaunchedEffect(src?.id, liveFavs.isEmpty()) { if (liveFavs.isEmpty()) fallback = vm.repo.db.channels().liveSample(src!!.id, 40).filter { it.uid !in hidden } }
    val list = if (liveFavs.isNotEmpty()) liveFavs else fallback
    LaunchedEffect(list) { while (true) { if (list.isNotEmpty()) vm.loadNowNext(list); delay(60_000) } }
    val now = System.currentTimeMillis()

    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Text(t("עכשיו בטלוויזיה", "On now"), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(if (liveFavs.isNotEmpty()) t("הערוצים המועדפים שלך", "Your favourite channels") else t("אין מועדפים – מוצגים הערוצים הראשונים. הוסף מועדפים בלחיצה ארוכה על ערוץ", "No favourites yet – showing the first channels"),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 8.dp))
        if (list.isEmpty()) EmptyState(t("אין ערוצים", "No channels"))
        LazyVerticalGrid(GridCells.Adaptive(if (isTv) 340.dp else 280.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(list.size, key = { list[it].uid }) { i ->
                val c = list[i]
                val (cur, nxt) = vm.nowNext[c.uid] ?: (null to null)
                Card(Modifier.fillMaxWidth().tv({ gate.require(c.uid) { vm.play(list, i); nav.navigate("player") } }, shape = RoundedCornerShape(14.dp)), shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                    Column(Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Logo(c.logo, c.name, 48.dp); Spacer(Modifier.width(10.dp))
                            Text(c.name, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            if (c.uid in locks) Text("🔒")
                        }
                        if (cur != null) {
                            Text(cur.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
                            Text("${fmtClock(cur.start)}–${fmtClock(cur.end)} · ${((cur.end - now) / 60000).coerceAtLeast(0)} ${t("דק' נותרו", "min left")}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            LinearProgressIndicator(progress = { ((now - cur.start).toFloat() / (cur.end - cur.start).coerceAtLeast(1)).coerceIn(0f, 1f) }, Modifier.fillMaxWidth().padding(vertical = 6.dp).height(4.dp))
                        } else Text(t("אין מידע על התוכנית", "No programme info"), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp, bottom = 8.dp))
                        nxt?.let { Text("${t("הבא", "Next")}: ${fmtClock(it.start)} ${it.title}", style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
            }
        }
    }
    PinGateHost(gate)
}
