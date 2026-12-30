package com.advancediptv.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.advancediptv.app.data.*

@Composable
fun HomeScreen(vm: MainViewModel, nav: NavHostController, isTv: Boolean) {
    val st by vm.s.collectAsState()
    val src by vm.active.collectAsState()
    val recent by vm.recent.collectAsState()
    val favs by vm.favChannels.collectAsState()
    val loading by vm.loading.collectAsState()
    val tiles = st.homeOrder.filter { it !in st.homeHidden }
    val gate = rememberPinGate(vm)
    LazyVerticalGrid(GridCells.Adaptive(if (isTv) 200.dp else 150.dp), Modifier.fillMaxSize().padding(horizontal = 12.dp),
        contentPadding = PaddingValues(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("ScreenSphere", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    HomeClock()
                }
                if (src == null) {
                    Card(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                        Column(Modifier.padding(16.dp)) {
                            Text(t("עדיין לא הוגדר מקור", "No source configured yet"), style = MaterialTheme.typography.titleMedium)
                            Text(t("הוסף רשימת M3U או חשבון Xtream Codes כדי להתחיל. האפליקציה אינה כוללת תוכן – יש להשתמש במקורות שאתה מורשה לצפות בהם.",
                                "Add an M3U playlist or Xtream Codes account to begin. The app ships no content – use sources you are authorised to watch."),
                                modifier = Modifier.padding(vertical = 8.dp))
                            Button(onClick = { nav.go("sources") }) { Text(t("הוסף מקור", "Add source")) }
                        }
                    }
                } else Text("${t("מקור פעיל", "Active source")}: ${src!!.name}" + (loading[src!!.id]?.let { " · $it" } ?: ""),
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        recent.firstOrNull()?.takeIf { "recent" !in st.homeHidden }?.let { h ->
            item(span = { GridItemSpan(maxLineSpan) }) {
                val sh = RoundedCornerShape(20.dp)
                val acc = MaterialTheme.colorScheme.primary
                Row(Modifier.fillMaxWidth().height(if (isTv) 160.dp else 120.dp).tv({ vm.playHistory(h) { nav.navigate("player") } }, shape = sh)
                    .background(androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(acc.copy(alpha = 0.35f), MaterialTheme.colorScheme.surfaceVariant)), sh)
                    .padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Logo(h.logo, h.title, if (isTv) 96.dp else 72.dp)
                    Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                        Text(t("המשך צפייה", "Continue watching"), style = MaterialTheme.typography.labelLarge, color = acc)
                        Text(h.title, maxLines = 1, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        if (h.subtitle.isNotEmpty()) Text(h.subtitle, maxLines = 1, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (h.durMs > 0) LinearProgressIndicator(progress = { (h.posMs.toFloat() / h.durMs).coerceIn(0f, 1f) }, Modifier.fillMaxWidth().padding(top = 8.dp))
                    }
                    Icon(androidx.compose.material.icons.Icons.Default.PlayArrow, null, tint = acc, modifier = Modifier.size(48.dp))
                }
            }
        }
        items(tiles.filter { it != "recent" }, key = { it }) { id ->
            val d = DESTS.first { it.id == id }
            Card(Modifier.fillMaxWidth().height(if (isTv) 120.dp else 96.dp).tv({ nav.go(id) }, shape = RoundedCornerShape(16.dp)),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant), shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(d.icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(if (isTv) 40.dp else 30.dp))
                    Text(if (st.language == "he") d.he else d.en, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 6.dp))
                }
            }
        }
        if ("recent" !in st.homeHidden && recent.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    SectionTitle(t("צפייה אחרונה", "Recently watched"))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(recent.take(15), key = { it.key }) { h ->
                            Column(Modifier.width(if (isTv) 160.dp else 120.dp).tv({ vm.playHistory(h) { nav.navigate("player") } }).padding(6.dp),
                                horizontalAlignment = Alignment.CenterHorizontally) {
                                Logo(h.logo, h.title, 64.dp)
                                Text(h.title, maxLines = 1, style = MaterialTheme.typography.bodySmall)
                                if (h.subtitle.isNotEmpty()) Text(h.subtitle, maxLines = 1, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                if (h.durMs > 0) LinearProgressIndicator(progress = { (h.posMs.toFloat() / h.durMs).coerceIn(0f, 1f) }, Modifier.fillMaxWidth().padding(top = 4.dp))
                            }
                        }
                    }
                }
            }
        }
        if ("favorites" !in st.homeHidden && favs.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    SectionTitle(t("מועדפים", "Favorites"))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(favs.take(20), key = { it.ch.uid }) { f ->
                            Column(Modifier.width(if (isTv) 130.dp else 100.dp).tv({
                                gate.require(f.ch.uid) { if (f.ch.kind == K.SERIES && f.ch.seriesId.isNotBlank()) nav.navigate("series/${android.net.Uri.encode(f.ch.uid)}") else { vm.play(listOf(f.ch), 0); nav.navigate("player") } }
                            }).padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Logo(f.ch.logo, f.ch.name, 56.dp)
                                Text(f.ch.name, maxLines = 1, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
    }
    PinGateHost(gate)
}

/** Clock + date for the home screen (updates every second; always left-to-right digits). */
@Composable
private fun HomeClock() {
    val now by produceState(System.currentTimeMillis()) { while (true) { value = System.currentTimeMillis(); kotlinx.coroutines.delay(1000) } }
    val time = remember(now / 1000) { java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.ROOT).format(java.util.Date(now)) }
    val date = remember(now / 60000) { java.text.SimpleDateFormat("EEEE, d MMMM yyyy", java.util.Locale.getDefault()).format(java.util.Date(now)) }
    Column(horizontalAlignment = Alignment.End) {
        Text(time, style = LtrStyle.copy(fontSize = androidx.compose.ui.unit.TextUnit(30f, androidx.compose.ui.unit.TextUnitType.Sp), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary))
        Text(date, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
