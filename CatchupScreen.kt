package com.advancediptv.app.ui

import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.*
import kotlinx.coroutines.launch
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.advancediptv.app.catchup.CatchupEngine
import com.advancediptv.app.data.*

val ARCHIVE_RANGES = listOf(1, 2, 3, 5, 7, 10, 14)
fun rangeLabel(d: Int, he: Boolean) = when (d) { 1 -> if (he) "24 שעות" else "24 hours"; 2 -> if (he) "48 שעות" else "48 hours"; else -> if (he) "$d ימים" else "$d days" }

@Composable
fun CatchupScreen(vm: MainViewModel, nav: NavHostController) {
    val st by vm.s.collectAsState()
    val src by vm.active.collectAsState()
    val all by remember { vm.catchupChannels() }.collectAsState(emptyList())
    val hidden by vm.hidden.collectAsState()
    var selUid by rememberSaveable { mutableStateOf<String?>(null) }
    val wide = LocalConfiguration.current.screenWidthDp >= 700
    val gate = rememberPinGate(vm)
    val list = remember(all, hidden) { all.filter { it.uid !in hidden } }
    val sel = all.firstOrNull { it.uid == selUid }

    if (src == null) { EmptyState(t("אין מקור פעיל", "No active source"), "", t("הוסף מקור", "Add source")) { nav.go("sources") }; return }
    if (!st.archiveEnabled) { EmptyState(t("הארכיון כבוי", "Archive is off"), t("הפעל אותו בהגדרות ← ארכיון", "Enable it in Settings → Archive")); return }
    if (all.isEmpty()) { EmptyState(t("אין ערוצים התומכים בארכיון", "No catch-up channels"),
        t("הספק אינו מדווח על Catch-up (tv_archive / catchup). ללא תמיכה בצד הספק אין ארכיון.", "The provider reports no catch-up support."), null); return }

    Row(Modifier.fillMaxSize()) {
        if (wide || sel == null) Column(Modifier.then(if (wide) Modifier.width(340.dp) else Modifier.weight(1f)).fillMaxHeight().padding(8.dp)) {
            Text("${list.size} ${t("ערוצים עם ארכיון", "channels with archive")}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            LazyColumn(Modifier.weight(1f)) {
                items(list, key = { it.uid }) { c ->
                    ChannelRow(c, null, false, false, selected = c.uid == selUid, onClick = { gate.require(c.uid) { selUid = c.uid } }, onLong = {})
                }
            }
        }
        if (sel != null) ProgramsPane(vm, nav, sel, Modifier.weight(1f).fillMaxHeight().padding(8.dp), onBack = if (wide) null else ({ selUid = null }))
        else if (wide) Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) { Text(t("בחר ערוץ", "Pick a channel"), color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
    PinGateHost(gate)
}

@Composable
private fun ProgramsPane(vm: MainViewModel, nav: NavHostController, ch: ChannelEntity, modifier: Modifier, onBack: (() -> Unit)?) {
    val st by vm.s.collectAsState()
    val w = vm.repo.archiveWindow(ch)
    var day by rememberSaveable(ch.uid) { mutableStateOf(0) }
    val he = st.language == "he"
    val now = System.currentTimeMillis()
    val dayStart = startOfDay(now - day * DAY); val dayEnd = dayStart + DAY
    var raw by remember { mutableStateOf<List<Program>?>(null) }
    LaunchedEffect(ch.uid, day, st.epgOffsetHours) { raw = null; raw = try { vm.repo.archivePrograms(ch, dayStart, dayEnd) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) { emptyList() } }
    val avail = remember(raw, w, now) { raw.orEmpty().filter { CatchupEngine.isAvailable(it, w, now) } }

    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) TextButton(onClick = onBack) { Text(t("‹ חזרה", "‹ Back")) }
            Logo(ch.logo, ch.name, 40.dp); Spacer(Modifier.width(8.dp))
            Text(ch.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        }
        // provider range vs user selection are shown separately on purpose
        Text(buildString {
            append(t("טווח הספק", "Provider range")).append(": ")
            append(if (w.providerKnown) rangeLabel(w.providerDays, he) else t("לא דווח (הנחה: ", "unknown (assumed ") + rangeLabel(w.providerDays, he) + ")")
            append(" · ").append(t("נבחר בהגדרות", "Your setting")).append(": ").append(rangeLabel(st.archiveDays.coerceAtLeast(1), he))
            append(" → ").append(t("מוצג", "shown")).append(": ").append(if (w.effectiveDays > 0) rangeLabel(w.effectiveDays, he) else "—")
        }, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        var probe by remember(ch.uid) { mutableStateOf<List<com.advancediptv.app.diagnostics.ProbeResult>?>(null) }
        var probing by remember(ch.uid) { mutableStateOf(false) }
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        TextButton(enabled = !probing, onClick = {
            probing = true
            scope.launch { probe = try { com.advancediptv.app.diagnostics.Diagnostics.probeArchive(vm.repo, ch) } catch (e: Throwable) { emptyList() }; probing = false }
        }) { Text(if (probing) t("בודק…", "Probing…") else t("בדוק מה הספק באמת מגיש לערוץ זה", "Probe real archive range for this channel")) }
        probe?.let { l ->
            Card(Modifier.fillMaxWidth().padding(bottom = 6.dp)) { Column(Modifier.padding(10.dp)) {
                if (l.isEmpty()) Text(t("לא ניתן היה לבדוק", "Could not probe"))
                l.forEach { r ->
                    val label = when (r.hoursAgo) { 3 -> "3 ${t("שעות", "h")}"; 24 -> "24 ${t("שעות", "h")}"; 48 -> "48 ${t("שעות", "h")}"; else -> "${r.hoursAgo / 24} ${t("ימים", "days")}" }
                    Text((if (r.ok) "✔ " else "✘ ") + "$label – " + if (r.ok) t("הוגש", "served") else "HTTP ${r.code} ${r.note}", color = if (r.ok) androidx.compose.ui.graphics.Color(0xFF3DDC84) else MaterialTheme.colorScheme.error)
                }
                val best = l.filter { it.ok }.maxOfOrNull { it.hoursAgo }
                if (l.isNotEmpty()) Text(if (best == null) t("הספק לא הגיש ארכיון לערוץ זה בשום טווח שנבדק", "No archive served for this channel") else "${t("טווח מרבי שהוגש", "Longest served")}: $best ${t("שעות", "h")}", fontWeight = FontWeight.Bold)
            } }
        }
        var schemes by remember(ch.uid) { mutableStateOf<List<com.advancediptv.app.diagnostics.SchemeProbe>?>(null) }
        var schemeBusy by remember(ch.uid) { mutableStateOf(false) }
        var chosen by remember(ch.uid) { mutableStateOf(vm.repo.catchupScheme(ch.sourceId)) }
        TextButton(enabled = !schemeBusy, onClick = {
            schemeBusy = true
            scope.launch {
                schemes = try { com.advancediptv.app.diagnostics.Diagnostics.probeSchemes(vm.repo.http, vm.repo.ua(vm.repo.source(ch.sourceId)), ch, vm.repo.source(ch.sourceId)) } catch (e: Throwable) { emptyList() }
                schemeBusy = false
            }
        }) { Text(if (schemeBusy) t("בודק פורמטים…", "Testing formats…") else t("בדוק איזה פורמט ארכיון עובד אצל הספק", "Test which archive format works")) }
        chosen?.let { c -> Text("${t("פורמט שנבחר", "Chosen format")}: $c", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium) }
        schemes?.let { l ->
            Card(Modifier.fillMaxWidth().padding(bottom = 6.dp)) { Column(Modifier.padding(10.dp)) {
                if (l.isEmpty()) Text(t("לא ניתן היה לבדוק", "Could not test"))
                Text(t("נבדקה תוכנית של 30 דקות מלפני 3 שעות. 100 = פלייליסט מלא; חלון קצר = הבעיה של ~30 שניות.", "A 30-minute programme from 3h ago was requested with each scheme."), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                l.forEachIndexed { i, sp ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 2.dp)) {
                        Text(if (sp.ok) "✔" else "✘", color = if (sp.ok) androidx.compose.ui.graphics.Color(0xFF3DDC84) else MaterialTheme.colorScheme.error, modifier = Modifier.width(22.dp))
                        Column(Modifier.weight(1f)) { Text(sp.label + if (i == 0 && sp.score >= 60) "  ★ ${t("מומלץ", "best")}" else "", fontWeight = FontWeight.Medium); Text(sp.summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        if (sp.ok) TextButton(onClick = { vm.repo.setCatchupScheme(ch.sourceId, sp.label); chosen = sp.label; vm.toast.tryEmit("הפורמט \"${sp.label}\" יהיה הראשון בכל הארכיון של המקור") }) { Text(t("השתמש", "Use")) }
                    }
                }
                if (l.isNotEmpty() && l.none { it.score >= 60 }) Text(t("כל הפורמטים החזירו רק חלון קצר - הספק מגיש ארכיון בחלונות קצרים. האפליקציה ממשיכה אוטומטית בין החלונות. אפשר לנסות בהגדרות ← ארכיון \"רענון עם זמן מתקדם\".", "Every format returned only a short window - the provider serves the archive in short windows."), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
                if (chosen != null) TextButton(onClick = { vm.repo.setCatchupScheme(ch.sourceId, null); chosen = null }) { Text(t("חזרה לברירת המחדל", "Back to default")) }
            } }
        }
        val days = (0..w.effectiveDays).toList()
        ChipRow(days.map { d -> d.toString() to when (d) { 0 -> t("היום", "Today"); 1 -> t("אתמול", "Yesterday"); else -> fmtDay(now - d * DAY) } }, day.toString()) { day = it.toInt() }
        when {
            raw == null -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(8.dp))
            raw!!.isEmpty() -> {
                // no guide data: archive URLs only need times, so offer hour blocks (clearly labelled)
                Text(t("אין נתוני EPG ליום זה – ניתן לבחור בלוק שעה:", "No EPG for this day – pick an hour block:"), Modifier.padding(vertical = 6.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                val slots = (0 until 24).map { Program(dayStart + it * HOUR, dayStart + (it + 1) * HOUR, "%02d:00–%02d:00".format(it, (it + 1) % 24)) }
                    .filter { CatchupEngine.isAvailable(it, w, now) }
                ProgramList(slots, ch, vm, nav)
            }
            avail.isEmpty() -> Text(t("אין תוכניות זמינות בארכיון ליום זה", "No programmes available in the archive for this day"), Modifier.padding(12.dp))
            else -> ProgramList(avail, ch, vm, nav)
        }
    }
}

@Composable
private fun ProgramList(list: List<Program>, ch: ChannelEntity, vm: MainViewModel, nav: NavHostController) {
    LazyColumn {
        items(list) { p ->
            Row(Modifier.fillMaxWidth().tv({ vm.playCatchup(ch, p); nav.navigate("player") }).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.width(96.dp)) {
                    Text(fmtClock(p.start), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    Text("→ ${fmtClock(p.end)}", style = MaterialTheme.typography.labelSmall)
                }
                Column(Modifier.weight(1f)) {
                    Text(p.title, fontWeight = FontWeight.Medium, maxLines = 2)
                    if (p.descr.isNotBlank()) Text(p.descr, maxLines = 2, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text("▶", color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}
