package com.advancediptv.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.advancediptv.app.data.*
import com.advancediptv.app.diagnostics.*
import kotlinx.coroutines.launch

@Composable
fun DiagnosticsScreen(vm: MainViewModel) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val src by vm.active.collectAsState()
    val ps by vm.hub.state.collectAsState()
    val stats by vm.hub.stats.collectAsState()
    var dev by remember { mutableStateOf(DeviceProbe.read(ctx)) }
    var report by remember { mutableStateOf<HealthReport?>(null) }
    var running by remember { mutableStateOf(false) }
    var probe by remember { mutableStateOf<List<ProbeResult>?>(null) }
    var probing by remember { mutableStateOf(false) }
    var cache by remember { mutableStateOf(vm.cacheMgr.usedBytes()) }

    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(2000); dev = DeviceProbe.read(ctx); cache = vm.cacheMgr.usedBytes() } }

    LazyColumn(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Text(t("אבחון", "Diagnostics"), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold) }
        item {
            val f = remember { java.io.File(ctx.filesDir, com.advancediptv.app.CRASH_FILE) }
            var crash by remember { mutableStateOf(if (f.exists()) f.readText() else null) }
            crash?.let { c ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) { Column(Modifier.padding(12.dp)) {
                    SectionTitle(t("קריסה אחרונה של האפליקציה", "Last crash"))
                    Text(c.take(1800), style = LtrStyle.copy(fontSize = androidx.compose.ui.unit.TextUnit(10f, androidx.compose.ui.unit.TextUnitType.Sp)))
                    TextButton(onClick = { f.delete(); crash = null }) { Text(t("מחק", "Dismiss")) }
                } }
            }
        }
        item {
            val clip = androidx.compose.ui.platform.LocalClipboardManager.current
            var lines by remember { mutableStateOf(com.advancediptv.app.DebugLog.size()) }
            LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(1500); lines = com.advancediptv.app.DebugLog.size() } }
            fun report(): String = buildString {
                val d = DeviceProbe.read(ctx); val st = vm.s.value; val a = vm.active.value
                appendLine("ScreenSphere ${com.advancediptv.app.BuildConfig.VERSION_NAME} (${com.advancediptv.app.BuildConfig.VERSION_CODE})")
                appendLine("${d.model} · Android ${d.android} · RAM ${d.ramMb}MB · ${d.connection}")
                appendLine("buffer=${st.bufferProfile} decoder=${st.videoDecoder} liveExt=${st.xtreamLiveExt} archivePrefetch=${st.archivePrefetch} archiveDays=${st.archiveDays}")
                if (a != null) appendLine("source=${a.type}" + (vm.connInfo.value[a.id]?.let { " conn=${it.active}/${it.max}" } ?: ""))
                val f = java.io.File(ctx.filesDir, com.advancediptv.app.CRASH_FILE); if (f.exists()) { appendLine("--- last crash ---"); appendLine(f.readText().take(3000)) }
                appendLine("--- log ---"); append(com.advancediptv.app.DebugLog.dump().takeLast(60_000))
            }
            Card { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SectionTitle(t("יומן אבחון", "Diagnostic log"))
                Text("$lines ${t("אירועים נשמרו (ללא כתובות וסיסמאות)", "events kept (no URLs or passwords)")}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { clip.setText(androidx.compose.ui.text.AnnotatedString(report())); vm.toast.tryEmit("היומן הועתק ללוח") }) { Text(t("העתק", "Copy")) }
                    OutlinedButton(onClick = {
                        try {
                            val name = "ScreenSphere-log-${java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.ROOT).format(java.util.Date())}.txt"
                            val text = report()
                            if (android.os.Build.VERSION.SDK_INT >= 29) {
                                val cv = android.content.ContentValues().apply { put(android.provider.MediaStore.Downloads.DISPLAY_NAME, name); put(android.provider.MediaStore.Downloads.MIME_TYPE, "text/plain") }
                                val uri = ctx.contentResolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)!!
                                ctx.contentResolver.openOutputStream(uri)!!.use { it.write(text.toByteArray()) }
                                vm.toast.tryEmit("נשמר ב-Downloads: $name")
                            } else {
                                val d = ctx.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS)!!.also { it.mkdirs() }
                                java.io.File(d, name).writeText(text); vm.toast.tryEmit("נשמר: ${d.absolutePath}/$name")
                            }
                        } catch (e: Exception) { vm.toast.tryEmit("השמירה נכשלה: ${e.message}") }
                    }) { Text("DOWNLOAD") }
                    OutlinedButton(onClick = {
                        try {
                            val i = android.content.Intent(android.content.Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(android.content.Intent.EXTRA_SUBJECT, "ScreenSphere log"); putExtra(android.content.Intent.EXTRA_TEXT, report()) }
                            ctx.startActivity(android.content.Intent.createChooser(i, "שתף יומן").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                        } catch (e: Exception) { vm.toast.tryEmit("אין אפליקציה לשיתוף במכשיר – השתמש ב\"העתק\"") }
                    }) { Text(t("שתף", "Share")) }
                    TextButton(onClick = { com.advancediptv.app.DebugLog.clear(); lines = 0 }) { Text(t("נקה", "Clear")) }
                }
            } }
        }
        item {
            Card { Column(Modifier.padding(12.dp)) {
                SectionTitle(t("חיבור", "Connection"))
                Text("${dev.connection}" + if (dev.downKbps > 0) " · ${t("קצב מדווח", "reported")} ~${dev.downKbps / 1000} Mbps" else "")
                Text("${t("מצב אינטרנט", "Internet")}: " + if (ps.online) t("מחובר", "online") else t("מנותק", "offline"), color = if (ps.online) Color.Unspecified else MaterialTheme.colorScheme.error)
            } }
        }
        item {
            Card { Column(Modifier.padding(12.dp)) {
                SectionTitle(t("נגן (נמדד בזמן אמת)", "Player (measured live)"))
                if (ps.item == null) Text(t("אין ניגון פעיל", "Nothing playing"))
                else {
                    Text("${ps.item!!.title} · ${stats.playbackState}")
                    StatLine("BUFFER", "%.1f s".format(stats.bufferedMs / 1000.0))
                    StatLine(t("זמן עד מוכן / עד תמונה ראשונה", "Time to ready / first frame"), "${if (stats.readyMs >= 0) "${stats.readyMs}ms" else "—"} / ${if (stats.firstFrameMs >= 0) "${stats.firstFrameMs}ms" else "—"}")
                    StatLine("Resolution", if (stats.width > 0) "${stats.width}x${stats.height}" else "—")
                    StatLine("Frame rate", if (stats.fps > 0) "%.2f".format(stats.fps) else "—")
                    StatLine("Bitrate", if (stats.bitrate > 0) "${stats.bitrate / 1000} kbps" else "—")
                    StatLine("Bandwidth est.", if (stats.bandwidthBps > 0) "%.1f Mbps".format(stats.bandwidthBps / 1e6) else "—")
                    StatLine("Codec", stats.codec.ifEmpty { "—" })
                    StatLine(t("פריימים שנפלו", "Dropped frames"), "${stats.dropped}")
                    StatLine(t("ניסיונות חיבור מחדש", "Reconnect attempts"), "${ps.reconnects}")
                    StatLine(t("אירועי BUFFER נמוך", "Low-buffer events"), "${stats.lowBufferEvents}")
                    StatLine(t("שגיאות", "Errors"), "${stats.errors}")
                    if (stats.lastError.isNotEmpty()) Text(stats.lastError, color = MaterialTheme.colorScheme.error)
                }
            } }
        }
        item {
            Card { Column(Modifier.padding(12.dp)) {
                SectionTitle(t("Cache", "Cache")); Text("${"%.1f".format(cache / 1048576.0)} MB / ${vm.s.value.cacheMb} MB")
                SectionTitle(t("מכשיר", "Device"))
                Text("${dev.model} · Android ${dev.android} (API ${dev.sdk})"); Text("RAM ${dev.ramMb} MB · ${dev.cores} ${t("ליבות", "cores")} · ${t("מחלקת זיכרון", "mem class")} ${dev.memClass} MB" + if (dev.lowRam) " · low-RAM" else "")
                Text("${t("סוג מכשיר", "Type")}: ${if (dev.isTv) "Android TV" else t("טאבלט/טלפון", "Tablet/phone")} · HEVC ${if (dev.hevc) "✔" else "✘"} · AV1 ${if (dev.av1) "✔" else "✘"}")
            } }
        }
        item {
            Card { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SectionTitle(t("בדיקת תקינות", "Health check"))
                Text(t("בודק מקור, שרת, רשימות, ניגון (בקשה קטנה אחת), EPG, ארכיון ונגן. שולח מספר מינימלי של בקשות לשרת.", "Checks source, server, lists, playback (one tiny request), EPG, archive and player."),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(enabled = !running, onClick = { running = true; scope.launch { report = Diagnostics.healthCheck(ctx, vm.repo, vm.hub, src); running = false } }) {
                    Text(if (running) t("בודק…", "Running…") else t("הרץ בדיקת תקינות", "Run health check"))
                }
                if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
                report?.let { r ->
                    Text("${t("דוח מ-", "Report at ")}${fmtDateTime(r.at)}", style = MaterialTheme.typography.labelSmall)
                    r.checks.forEach { c ->
                        val (icon, color) = when (c.level) { Level.OK -> "✔" to Color(0xFF3DDC84); Level.WARN -> "⚠" to Color(0xFFFFC107); Level.FAIL -> "✘" to Color(0xFFFF6B6B); Level.SKIP -> "–" to Color.Gray }
                        Row { Text(icon, color = color, modifier = Modifier.width(24.dp)); Column { Text(c.name, fontWeight = FontWeight.Medium); Text(c.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
                    }
                    if (r.recommendations.isNotEmpty()) { SectionTitle(t("המלצות", "Recommendations")); r.recommendations.forEach { Text("• $it") } }
                    else Text(t("לא נמצאו בעיות הדורשות טיפול.", "No issues found."), color = Color(0xFF3DDC84))
                }
            } }
        }
        item {
            Card { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SectionTitle(t("בדיקת טווח ארכיון אמיתי", "Real archive range probe"))
                Text(t("מבקש (בקשת Range של 2KB) תוכנית של 10 דקות מלפני 3 שעות, 24 שעות, 48 שעות, 3, 7 ו-14 ימים מערוץ התומך בארכיון, ומראה מה הספק באמת מגיש – בלי קשר להגדרות. 6 בקשות קטנות בסך הכל.",
                    "Requests a 10-minute programme from 3h, 24h, 48h, 3d, 7d and 14d ago (2 KB each) to reveal the provider's real range."), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(enabled = !probing && src != null, onClick = {
                    probing = true
                    scope.launch {
                        val ch = src?.let { vm.repo.db.channels().firstCatchup(it.id) }
                        probe = if (ch == null) emptyList() else Diagnostics.probeArchive(vm.repo, ch)
                        probing = false
                    }
                }) { Text(if (probing) t("בודק…", "Probing…") else t("בדוק טווח ארכיון", "Probe archive range")) }
                probe?.let { l ->
                    if (l.isEmpty()) Text(t("אין ערוץ התומך בארכיון במקור הפעיל – לא בוצעה בדיקה.", "No catch-up channel – nothing probed."))
                    l.forEach { r ->
                        val label = when (r.hoursAgo) { 3 -> "3 ${t("שעות", "h")}"; 24 -> "24 ${t("שעות", "h")}"; 48 -> "48 ${t("שעות", "h")}"; else -> "${r.hoursAgo / 24} ${t("ימים", "days")}" }
                        Row { Text(if (r.ok) "✔" else "✘", color = if (r.ok) Color(0xFF3DDC84) else Color(0xFFFF6B6B), modifier = Modifier.width(24.dp))
                            Text("$label – " + if (r.ok) t("הספק הגיש מדיה", "served") else "${t("נכשל", "failed")} (HTTP ${r.code}${if (r.note.isNotEmpty()) " ${r.note}" else ""})") }
                    }
                    val best = l.filter { it.ok }.maxOfOrNull { it.hoursAgo }
                    if (l.isNotEmpty()) Text(if (best == null) t("הספק לא הגיש ארכיון באף אחד מהטווחים שנבדקו.", "The provider served none of the probed ages.") else "${t("הטווח המרבי שהוגש בפועל", "Longest served age")}: ${best} ${t("שעות", "h")} (≈ ${"%.1f".format(best / 24.0)} ${t("ימים", "days")})", fontWeight = FontWeight.Bold)
                }
            } }
        }
    }
}

@Composable private fun StatLine(k: String, v: String) = Row { Text(k, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant); Text(v, style = LtrStyle) }
