package com.advancediptv.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import coil.compose.AsyncImage
import com.advancediptv.app.IptvApp
import com.advancediptv.app.vod.*
import kotlinx.coroutines.launch

/** Stremio Add-on Manager screen: verify manifest, install, enable/disable, reorder priority, refresh, remove. */
@Composable
fun AddonsManagerScreen(nav: NavHostController) {
    val app = LocalContext.current.applicationContext as IptvApp
    val vodRepo = app.vodRepo
    val scope = rememberCoroutineScope()
    val addons by vodRepo.addonsFlow.collectAsState(initial = emptyList())

    var urlInput by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var pendingManifest by remember { mutableStateOf<Pair<String, AddonManifest>?>(null) }
    var confirmRemove by remember { mutableStateOf<InstalledAddonEntity?>(null) }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                t("תוספים ומקורות VOD (Stremio)", "VOD Add-ons & Sources (Stremio)"),
                style = MaterialTheme.typography.headlineSmall,
                color = NovaColors.TextPrimary,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(onClick = { nav.go("qr_config") }) {
                Icon(Icons.Default.Settings, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(t("הוסף מהטלפון (QR)", "Add via Phone (QR)"))
            }
        }

        Card(colors = CardDefaults.cardColors(containerColor = NovaColors.Card), shape = RoundedCornerShape(14.dp)) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = urlInput,
                    onValueChange = { urlInput = it; pendingManifest = null },
                    label = { Text(t("כתובת manifest.json או stremio://", "manifest.json or stremio:// URL")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = urlInput.isNotBlank() && !busy,
                        onClick = {
                            busy = true; status = ""
                            scope.launch {
                                vodRepo.verifyAddon(urlInput).onSuccess { pair ->
                                    pendingManifest = pair
                                    status = t("התוסף אומת בהצלחה – אשר התקנה למטה.", "Manifest verified – confirm install below.")
                                }.onFailure { err ->
                                    status = err.message ?: t("שגיאה באימות התוסף", "Failed to verify add-on")
                                }
                                busy = false
                            }
                        },
                    ) { Text(t("בדוק תוסף", "Verify")) }

                    OutlinedButton(
                        enabled = !busy,
                        onClick = {
                            busy = true
                            scope.launch {
                                vodRepo.installDefaultsIfEmpty()
                                status = t("הוגדרו תוספי ברירת המחדל (Cinemeta & OpenSubtitles).", "Default integrations checked (Cinemeta & OpenSubtitles).")
                                busy = false
                            }
                        },
                    ) { Text(t("טען ברירות מחדל", "Load Defaults")) }
                }
                if (status.isNotBlank()) {
                    Text(status, style = MaterialTheme.typography.bodySmall, color = NovaColors.PrimaryCyan)
                }
                pendingManifest?.let { (normUrl, m) ->
                    Surface(color = NovaColors.BackgroundSecondary, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("${m.name} v${m.version}", fontWeight = FontWeight.Bold, color = NovaColors.TextPrimary)
                            if (m.description.isNotBlank()) Text(m.description, style = MaterialTheme.typography.bodySmall, color = NovaColors.TextSecondary)
                            Text(
                                t("משאבים: ", "Resources: ") + m.resources.joinToString(", ") { it.name },
                                style = MaterialTheme.typography.labelMedium,
                                color = NovaColors.AccentGold,
                            )
                            Button(onClick = {
                                scope.launch {
                                    vodRepo.installAddon(normUrl, m)
                                    pendingManifest = null
                                    urlInput = ""
                                    status = t("התוסף הותקן בהצלחה!", "Add-on installed!")
                                }
                            }) { Text(t("אשר והתקן", "Confirm & Install")) }
                        }
                    }
                }
            }
        }

        if (addons.isEmpty()) {
            Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                Text(
                    t("אין תוספים מותקנים עדיין. לחץ על 'טען ברירות מחדל' או הדבק כתובת manifest.json.", "No add-ons installed yet. Click 'Load Defaults' or paste a manifest.json URL."),
                    color = NovaColors.TextSecondary,
                )
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(addons, key = { it.id }) { addon ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = NovaColors.Card),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth().border(1.dp, NovaColors.Border, RoundedCornerShape(14.dp)),
                    ) {
                        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("${addon.name} · v${addon.version}", fontWeight = FontWeight.SemiBold, color = NovaColors.TextPrimary)
                                Text(addon.manifestUrl, style = MaterialTheme.typography.bodySmall, color = NovaColors.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (addon.lastError.isNotBlank()) {
                                    Text(addon.lastError, style = MaterialTheme.typography.labelSmall, color = NovaColors.Error)
                                }
                            }
                            Switch(checked = addon.enabled, onCheckedChange = { scope.launch { vodRepo.setAddonEnabled(addon.id, it) } })
                            IconButton(onClick = { scope.launch { vodRepo.moveAddonPriority(addon.id, -1) } }) { Icon(Icons.Default.KeyboardArrowUp, null) }
                            IconButton(onClick = { scope.launch { vodRepo.moveAddonPriority(addon.id, 1) } }) { Icon(Icons.Default.KeyboardArrowDown, null) }
                            IconButton(onClick = { scope.launch { vodRepo.refreshAddon(addon) } }) { Icon(Icons.Default.Refresh, null) }
                            IconButton(onClick = { confirmRemove = addon }) { Icon(Icons.Default.Delete, null, tint = NovaColors.Error) }
                        }
                    }
                }
            }
        }
    }

    confirmRemove?.let { target ->
        AlertDialog(
            onDismissRequest = { confirmRemove = null },
            title = { Text(t("הסרת תוסף", "Remove Add-on")) },
            text = { Text(t("להסיר את ${target.name}? היסטוריית הצפייה תישמר.", "Remove ${target.name}? Watch history will be preserved.")) },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch { vodRepo.removeAddon(target.id); confirmRemove = null }
                }) { Text(t("הסר", "Remove"), color = NovaColors.Error) }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = null }) { Text(t("ביטול", "Cancel")) } },
        )
    }
}

/** Discover screen pulling live catalogs from enabled Stremio add-ons. */
@Composable
fun DiscoverScreen(nav: NavHostController) {
    val app = LocalContext.current.applicationContext as IptvApp
    val vodRepo = app.vodRepo
    val scope = rememberCoroutineScope()

    var catalogs by remember { mutableStateOf<List<Pair<InstalledAddonEntity, ManifestCatalog>>>(emptyList()) }
    var rows by remember { mutableStateOf<Map<String, List<MetaItem>>>(emptyMap()) }
    var query by remember { mutableStateOf("") }
    var searchResults by remember { mutableStateOf<List<MetaItem>?>(null) }
    var selectedItem by remember { mutableStateOf<MetaItem?>(null) }
    var streams by remember { mutableStateOf<List<VodStream>>(emptyList()) }
    var loadingStreams by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        val list = vodRepo.listCatalogs()
        catalogs = list
        val loaded = mutableMapOf<String, List<MetaItem>>()
        list.take(6).forEach { (addon, cat) ->
            vodRepo.fetchCatalogPage(addon, cat).onSuccess { items ->
                if (items.isNotEmpty()) loaded["${addon.id}:${cat.type}:${cat.id}"] = items.take(18)
            }
        }
        rows = loaded
    }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                t("גילוי (VOD)", "Discover (VOD)"),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = NovaColors.TextPrimary,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(onClick = { nav.go("addons") }) { Text(t("ניהול תוספים", "Manage Add-ons")) }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it; if (it.isBlank()) searchResults = null },
                label = { Text(t("חיפוש סרטים וסדרות בתוספים", "Search movies & series across add-ons")) },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            Button(enabled = query.isNotBlank(), onClick = {
                scope.launch { searchResults = vodRepo.searchCatalogs(query) }
            }) { Icon(Icons.Default.Search, null) }
        }

        if (catalogs.isEmpty() && searchResults == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(t("לא נמצאו קטלוגים פעילים מתוספי Stremio.", "No active catalogs found from Stremio add-ons."), color = NovaColors.TextSecondary)
                    Button(onClick = { nav.go("addons") }) { Text(t("התקן תוספים", "Install Add-ons")) }
                }
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                searchResults?.let { found ->
                    item {
                        Text(t("תוצאות חיפוש (${found.size})", "Search Results (${found.size})"), style = MaterialTheme.typography.titleMedium, color = NovaColors.AccentGold)
                        Spacer(Modifier.height(8.dp))
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            items(found, key = { it.unifiedKey }) { item ->
                                PosterCard(item) {
                                    selectedItem = item
                                    loadingStreams = true
                                    scope.launch {
                                        streams = vodRepo.discoverStreams(item.type, item.id)
                                        loadingStreams = false
                                    }
                                }
                            }
                        }
                    }
                }
                rows.entries.forEach { (key, itemsList) ->
                    val label = catalogs.firstOrNull { "${it.first.id}:${it.second.type}:${it.second.id}" == key }
                        ?.let { "${it.second.name} · ${it.first.name}" } ?: key
                    item(key = key) {
                        Text(label, style = MaterialTheme.typography.titleMedium, color = NovaColors.TextPrimary, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(8.dp))
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            items(itemsList, key = { it.unifiedKey }) { item ->
                                PosterCard(item) {
                                    selectedItem = item
                                    loadingStreams = true
                                    scope.launch {
                                        streams = vodRepo.discoverStreams(item.type, item.id)
                                        loadingStreams = false
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    selectedItem?.let { item ->
        AlertDialog(
            onDismissRequest = { selectedItem = null; streams = emptyList() },
            title = { Text("${item.name}${if (item.year.isNotBlank()) " (${item.year})" else ""}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (item.description.isNotBlank()) {
                        Text(item.description, maxLines = 4, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                    }
                    Divider(color = NovaColors.Border)
                    Text(t("מקורות צפייה (Source Picker)", "Available Sources (Source Picker)"), fontWeight = FontWeight.Bold, color = NovaColors.PrimaryCyan)
                    if (loadingStreams) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    } else if (streams.isEmpty()) {
                        Text(
                            t("לא נמצאו מקורות מתוספים פעילים. הוסף תוסף מקורות במסך התוספים.", "No streams returned from enabled add-ons. Add a stream add-on in Add-ons."),
                            style = MaterialTheme.typography.bodySmall,
                            color = NovaColors.TextSecondary,
                        )
                    } else {
                        val playable = streams.count { it.isPlayable }
                        val unsupported = streams.size - playable
                        Text(
                            t("ניתנים לניגון: $playable | לא נתמכים (טורנט/חיצוני): $unsupported", "Playable: $playable | Unsupported (torrent/external): $unsupported"),
                            style = MaterialTheme.typography.labelSmall,
                            color = NovaColors.AccentGold,
                        )
                        LazyColumn(Modifier.heightIn(max = 260.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(streams.take(20)) { s ->
                                Surface(
                                    color = if (s.isPlayable) NovaColors.BackgroundSecondary else NovaColors.Card,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(Modifier.padding(10.dp)) {
                                        Text(
                                            buildString {
                                                append(s.addonName)
                                                if (s.qualityLabel.isNotBlank()) append(" · ${s.qualityLabel}")
                                                if (s.isHdr) append(" HDR")
                                                if (s.isDolbyVision) append(" DV")
                                                if (s.sizeInfo.isNotBlank()) append(" · ${s.sizeInfo}")
                                                append(" · ${s.type.name}")
                                            },
                                            style = MaterialTheme.typography.labelMedium,
                                            color = if (s.isPlayable) NovaColors.PrimaryCyan else NovaColors.TextSecondary,
                                        )
                                        if (s.title.isNotBlank()) {
                                            Text(s.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = NovaColors.TextPrimary)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch { vodRepo.toggleLibrary(item) }
                }) { Text(t("שמור לספרייה", "Save to Library")) }
            },
            dismissButton = {
                TextButton(onClick = { selectedItem = null; streams = emptyList() }) { Text(t("סגור", "Close")) }
            },
        )
    }
}

@Composable
private fun PosterCard(item: MetaItem, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .width(136.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(NovaColors.Card)
            .tv(onClick = onClick, shape = RoundedCornerShape(12.dp))
            .padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        AsyncImage(
            model = item.poster,
            contentDescription = item.name,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxWidth().height(185.dp).clip(RoundedCornerShape(8.dp)).background(NovaColors.BackgroundSecondary),
        )
        Text(item.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = NovaColors.TextPrimary)
        if (item.year.isNotBlank()) {
            Text(item.year, style = MaterialTheme.typography.labelSmall, color = NovaColors.TextSecondary)
        }
    }
}

/** My Library screen: Continue Watching + Saved VOD Library. */
@Composable
fun MyLibraryScreen(nav: NavHostController) {
    val app = LocalContext.current.applicationContext as IptvApp
    val continueWatching by app.vodRepo.continueWatchingFlow.collectAsState(initial = emptyList())
    val library by app.vodRepo.libraryFlow.collectAsState(initial = emptyList())

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(
            t("הספרייה שלי", "My Library"),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = NovaColors.TextPrimary,
        )

        if (continueWatching.isNotEmpty()) {
            Text(t("המשך צפייה", "Continue Watching"), style = MaterialTheme.typography.titleMedium, color = NovaColors.AccentGold)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(continueWatching, key = { it.key }) { p ->
                    Card(colors = CardDefaults.cardColors(containerColor = NovaColors.Card), modifier = Modifier.width(200.dp)) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(p.title, maxLines = 1, overflow = TextOverflow.Ellipsis, color = NovaColors.TextPrimary, fontWeight = FontWeight.SemiBold)
                            if (p.subtitle.isNotBlank()) Text(p.subtitle, maxLines = 1, style = MaterialTheme.typography.bodySmall, color = NovaColors.TextSecondary)
                            val pct = if (p.durationMs > 0) (p.positionMs.toFloat() / p.durationMs).coerceIn(0f, 1f) else 0f
                            LinearProgressIndicator(progress = { pct }, modifier = Modifier.fillMaxWidth(), color = NovaColors.PrimaryCyan)
                        }
                    }
                }
            }
        }

        Text(t("שמורים בספרייה (${library.size})", "Saved in Library (${library.size})"), style = MaterialTheme.typography.titleMedium, color = NovaColors.TextPrimary)
        if (library.isEmpty()) {
            Box(Modifier.fillMaxWidth().padding(28.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(t("הספרייה ריקה כרגע. גלה סרטים וסדרות ושמור אותם כאן.", "Your library is empty. Discover movies and series to save them here."), color = NovaColors.TextSecondary)
                    Button(onClick = { nav.go("discover") }) { Text(t("עבור לגילוי", "Go to Discover")) }
                }
            }
        } else {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(library, key = { it.unifiedKey }) { entry ->
                    Card(colors = CardDefaults.cardColors(containerColor = NovaColors.Card), modifier = Modifier.width(136.dp)) {
                        Column(Modifier.padding(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            AsyncImage(
                                model = entry.poster,
                                contentDescription = entry.name,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxWidth().height(180.dp).clip(RoundedCornerShape(8.dp)),
                            )
                            Text(entry.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = NovaColors.TextPrimary)
                        }
                    }
                }
            }
        }
    }
}
