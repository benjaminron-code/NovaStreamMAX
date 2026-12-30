package com.advancediptv.app.ui

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.focusable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.C
import androidx.navigation.NavHostController
import com.advancediptv.app.data.*
import kotlinx.coroutines.delay

@Composable
fun PlayerScreen(vm: MainViewModel, nav: NavHostController, isTv: Boolean) {
    val hub = vm.hub
    val ps by hub.state.collectAsState(); val stats by hub.stats.collectAsState(); val evLog by hub.log.collectAsState(); val st by vm.s.collectAsState()
    val fav by vm.favSet.collectAsState()
    val item = ps.item
    var controls by remember { mutableStateOf(true) }
    var tick by remember { mutableStateOf(0) }
    var showStats by remember { mutableStateOf(st.showStats) }
    var menu by remember { mutableStateOf<String?>(null) }
    var info by remember { mutableStateOf(false) }
    val root = remember { FocusRequester() }; val playBtn = remember { FocusRequester() }
    val view = LocalView.current; val ctx = LocalContext.current
    var seeking by remember { mutableStateOf<Float?>(null) }
    val prevRoute = remember { nav.previousBackStackEntry?.destination?.route }

    // immersive fullscreen
    DisposableEffect(Unit) {
        val w = (ctx as? Activity)?.window
        val c = w?.let { WindowCompat.getInsetsController(it, view) }
        c?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        c?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { c?.show(WindowInsetsCompat.Type.systemBars()) }
    }
    fun poke() { controls = true; tick++ }
    fun exit() {
        if (!(prevRoute == "live" && (ctx.resources.configuration.screenWidthDp >= 840) && !isTv)) hub.stop()
        nav.popBackStack()
    }
    LaunchedEffect(controls, tick, ps.playing, menu) { if (controls && menu == null && ps.playing) { delay(4500); controls = false } }
    LaunchedEffect(controls, menu) { runCatching { if (menu != null) return@runCatching; if (controls) playBtn.requestFocus() else root.requestFocus() } }
    LaunchedEffect(Unit) { runCatching { root.requestFocus() } }
    LaunchedEffect(item?.channelUid) { // now/next for live and catch-up items
        while (true) {
            item?.channelUid?.takeIf { it.isNotEmpty() }?.let { uid -> vm.repo.channel(uid)?.let { vm.loadNowNext(listOf(it)) } }
            delay(60_000)
        }
    }
    LaunchedEffect(ps.item?.key) { if (ps.item == null && ps.error == null && !ps.loading) { /* stopped elsewhere */ } }
    BackHandler { when { info -> info = false; menu != null -> menu = null; else -> exit() } }

    val live = item?.isLive == true
    val archive = item?.kind == "CATCHUP"
    val simple = live || archive            // live + archive: no progress bar, no aspect/audio menus
    val ccCount = remember(ps.tracksVersion) { hub.tracks(C.TRACK_TYPE_TEXT).size }
    val noSeekMsg = t("הרצה קדימה/אחורה אינה נתמכת בזרם זה", "Seeking is not supported on this stream")
    var seekFlash by remember { mutableStateOf(0L) }
    fun seek(ms: Long) { if (ps.seekable) hub.seekBy(ms) else vm.toast.tryEmit(noSeekMsg); if (archive) seekFlash = System.currentTimeMillis() else poke() }

    Box(
        Modifier.fillMaxSize().background(Color.Black).focusRequester(root).focusable()
            .pointerInput(Unit) { detectTapGestures(onTap = { controls = !controls; tick++ }) }
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (e.key) {
                    Key.MediaPlayPause, Key.MediaPlay, Key.MediaPause -> { hub.togglePlay(); poke(); true }
                    Key.ChannelUp, Key.PageUp, Key.MediaNext -> { if (live || vm.hub.queue.size > 1) hub.next() else seek(60_000); true }
                    Key.ChannelDown, Key.PageDown, Key.MediaPrevious -> { if (live || vm.hub.queue.size > 1) hub.prev() else seek(-60_000); true }
                    Key.MediaFastForward -> { seek(30_000); true }
                    Key.MediaRewind -> { seek(-10_000); true }
                    Key.Info, Key.Guide -> { info = !info; true }
                    Key.Menu -> { info = false; menu = "main"; true }
                    Key.Escape, Key.Back -> false
                    else -> if (!controls && menu == null) when (e.key) {
                        Key.DirectionUp -> { if (live) hub.next() else poke(); true }
                        Key.DirectionDown -> { if (live) hub.prev() else poke(); true }
                        Key.DirectionLeft -> { if (!live) seek(-15_000) else poke(); true }
                        Key.DirectionRight -> { if (!live) seek(30_000) else poke(); true }
                        Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> { poke(); true }
                        else -> false
                    } else false
                }
            }
    ) {
        VideoSurface(vm, Modifier.fillMaxSize(), st.resizeMode)

        // a short re-request in the middle of an archive is not worth a spinner: only show it if it lasts >1.5s
        val showSpin by produceState(false, ps.loading, ps.positionMs > 5000 && archive) {
            if (!ps.loading) value = false else { if (ps.positionMs > 5000 && archive) delay(1500); value = true }
        }
        if (showSpin && ps.error == null) CircularProgressIndicator(Modifier.align(Alignment.Center))
        ps.message?.let { if (ps.error == null) Text(it, color = Color.White, modifier = Modifier.align(Alignment.Center).padding(top = 80.dp).background(Color(0x99000000), RoundedCornerShape(8.dp)).padding(8.dp)) }
        if (!ps.online) Text(t("אין חיבור אינטרנט – ממתין לחיבור…", "No internet – waiting…"), color = Color(0xFFFFC107), modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp).background(Color(0x99000000), RoundedCornerShape(8.dp)).padding(8.dp))
        ps.error?.let { e ->
            Column(Modifier.align(Alignment.Center).background(Color(0xCC000000), RoundedCornerShape(16.dp)).padding(20.dp).widthIn(max = 480.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(t("לא ניתן לנגן", "Cannot play"), color = Color.White, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                Text(e, color = Color.White, modifier = Modifier.padding(vertical = 8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { vm.hub.reconnect("manual") }) { Text(t("נסה שוב", "Retry")) }
                    OutlinedButton(onClick = { exit() }) { Text(t("חזרה", "Back")) }
                }
            }
        }
        if (showStats || st.showStats) StatsOverlay(stats, ps.reconnects, log = evLog, modifier = Modifier.align(Alignment.TopStart).padding(top = if (controls) 72.dp else 8.dp, start = 8.dp, end = 8.dp))

        if (!controls && item != null && !live && item.kind != "CATCHUP" && ps.durationMs > 0) CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {   // thin progress line stays visible at the bottom
            LinearProgressIndicator(progress = { (ps.positionMs.toFloat() / ps.durationMs).coerceIn(0f, 1f) },
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(4.dp), color = MaterialTheme.colorScheme.primary, trackColor = Color(0x66000000))
        }

        if (info && item != null) {
            LaunchedEffect(Unit) { delay(12_000); info = false }
            val nn = vm.nowNext[item.channelUid]?.takeIf { item.isLive }
            val cur = nn?.first; val nxt = nn?.second
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xF2000000)))).padding(horizontal = 32.dp, vertical = 24.dp)) {
                Text(item.title, color = Color(0xCCFFFFFF), style = MaterialTheme.typography.labelLarge, maxLines = 1)
                if (cur == null) Text(t("אין מידע זמין", "No information available"), color = Color.White, style = MaterialTheme.typography.titleLarge)
                else {
                    Text(cur.title, color = Color.White, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge, maxLines = 2)
                    Text("${fmtClock(cur.start)}–${fmtClock(cur.end)}", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium)
                    val el = ((System.currentTimeMillis() - cur.start).toFloat() / (cur.end - cur.start).coerceAtLeast(1)).coerceIn(0f, 1f)
                    LinearProgressIndicator(progress = { el }, Modifier.fillMaxWidth().padding(vertical = 6.dp).height(4.dp), color = MaterialTheme.colorScheme.primary, trackColor = Color(0x44FFFFFF))
                    if (cur.descr.isNotBlank()) Text(cur.descr, color = Color(0xE6FFFFFF), maxLines = 5, style = MaterialTheme.typography.bodyMedium)
                    nxt?.let { Text("${t("הבא", "Next")} ${fmtClock(it.start)} ${it.title}", color = Color(0x99FFFFFF), maxLines = 1, modifier = Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
        if (controls && item != null) {
            // top bar
            Row(Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Brush.verticalGradient(listOf(Color(0xCC000000), Color.Transparent))).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                PBtn("›", onClick = { exit() })
                Spacer(Modifier.width(8.dp))
                Logo(item.logo, item.title, 40.dp)
                Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                    Text(item.title, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1, style = MaterialTheme.typography.titleMedium)
                    if (item.subtitle.isNotEmpty()) Text(item.subtitle, color = Color(0xCCFFFFFF), maxLines = 1, style = MaterialTheme.typography.bodySmall)
                    vm.nowNext[item.channelUid]?.takeIf { item.isLive }?.let { (n, x) ->
                        n?.let { Text("${t("עכשיו", "Now")} ${fmtClock(it.start)}–${fmtClock(it.end)} ${it.title}", color = Color(0xCCFFFFFF), maxLines = 1, style = MaterialTheme.typography.bodySmall)
                            val el = ((System.currentTimeMillis() - it.start).toFloat() / (it.end - it.start).coerceAtLeast(1)).coerceIn(0f, 1f)
                            LinearProgressIndicator(progress = { el }, Modifier.fillMaxWidth().padding(vertical = 3.dp).height(3.dp), color = MaterialTheme.colorScheme.primary, trackColor = Color(0x44FFFFFF)) }
                        x?.let { Text("${t("הבא", "Next")} ${fmtClock(it.start)} ${it.title}", color = Color(0x99FFFFFF), maxLines = 1, style = MaterialTheme.typography.labelSmall) }
                    }
                }
                Text(fmtClock(System.currentTimeMillis()), color = Color.White)
            }
            // bottom bar (always left-to-right like a normal media player: back on the left, forward on the right)
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xDD000000)))).padding(12.dp)) {
                if (!live && item.kind != "CATCHUP" && ps.durationMs > 0) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(fmtDuration(seeking?.toLong() ?: ps.positionMs), color = Color.White, style = LtrStyle.copy(color = Color.White))
                        Slider((seeking ?: ps.positionMs.toFloat()), { seeking = it; tick++ }, Modifier.weight(1f).padding(horizontal = 8.dp),
                            valueRange = 0f..ps.durationMs.toFloat(), onValueChangeFinished = { seeking?.let { hub.seekTo(it.toLong()) }; seeking = null })
                        Text(fmtDuration(ps.durationMs), color = Color.White, style = LtrStyle.copy(color = Color.White))
                    }
                } else if (live) Text("● LIVE", color = Color(0xFFFF5252), fontWeight = FontWeight.Bold)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    val multi = hub.queue.size > 1
                    if (multi) PBtn("|◀", onClick = { hub.prev(); poke() })
                    if (!live && ps.durationMs > 600_000) PBtn("«5", onClick = { seek(-300_000) })
                    if (!live) PBtn("◀◀", onClick = { seek(-10_000) })
                    PBtn(if (ps.playing) "❚❚" else "▶", Modifier.focusRequester(playBtn), onClick = { hub.togglePlay(); poke() })
                    if (!live) PBtn("▶▶", onClick = { seek(30_000) })
                    if (!live && ps.durationMs > 600_000) PBtn("5»", onClick = { seek(300_000) })
                    if (multi) PBtn("▶|", onClick = { hub.next(); poke() })
                    Spacer(Modifier.width(16.dp))
                    if (!simple) PBtn("🔊", onClick = { menu = "audio" }); PBtn(if (ccCount > 0) "CC·$ccCount" else "CC", onClick = { menu = "text" }); if (!simple) PBtn("▭", onClick = { menu = "aspect" })
                    PBtn("ℹ", onClick = { showStats = !showStats; poke() })
                    if (item.kind == "LIVE" || item.kind == "MOVIE") PBtn(if (item.refId in fav) "♥" else "♡", onClick = { vm.toggleFavorite(item.refId); poke() })
                }
            }
            }
        }
    }

    when (menu) {
        "audio" -> TrackDialog(vm, C.TRACK_TYPE_AUDIO, t("רצועת אודיו", "Audio track")) { menu = null }
        "text" -> SubtitleDialog(vm) { menu = null }
        "aspect" -> ChoiceDialog(t("יחס תמונה", "Aspect ratio"), listOf(0 to t("התאם למסך", "Fit"), 3 to t("מתיחה", "Stretch"), 4 to t("חיתוך (Zoom)", "Zoom"), 1 to t("התאם לרוחב", "Fit width"), 2 to t("התאם לגובה", "Fit height")),
            st.resizeMode, { vm.store.resizeMode(it) }, { menu = null })
        "main" -> AlertDialog(onDismissRequest = { menu = null }, title = { Text(t("אפשרויות נגן", "Player options")) }, confirmButton = {},
            dismissButton = { TextButton(onClick = { menu = null }) { Text(t("סגור", "Close")) } },
            text = { Column {
                listOf("audio" to t("רצועת אודיו", "Audio"), "text" to t("כתוביות", "Subtitles"), "aspect" to t("יחס תמונה", "Aspect ratio")).filter { simple.not() || it.first == "text" }.forEach { (k, l) -> Text(l, Modifier.fillMaxWidth().tv({ menu = k }).padding(14.dp)) }
                Text(t("הצג/הסתר נתוני ניגון", "Toggle stats"), Modifier.fillMaxWidth().tv({ showStats = !showStats; menu = null }).padding(14.dp))
            } })
    }
}

@Composable
private fun PBtn(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Text(label, color = Color.White, style = MaterialTheme.typography.titleLarge, modifier = modifier.padding(horizontal = 4.dp).tv(onClick, shape = RoundedCornerShape(50)).padding(horizontal = 14.dp, vertical = 10.dp))
}

@Composable
private fun TrackDialog(vm: MainViewModel, type: Int, title: String, onDismiss: () -> Unit) {
    val opts = remember { vm.hub.tracks(type) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) }, confirmButton = {}, dismissButton = { TextButton(onClick = onDismiss) { Text(t("סגור", "Close")) } },
        text = { Column {
            if (opts.isEmpty()) Text(t("אין רצועות זמינות", "No tracks available"))
            opts.forEach { o -> Row(Modifier.fillMaxWidth().tv({ vm.hub.selectTrack(type, o); onDismiss() }).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(o.selected, null); Spacer(Modifier.width(8.dp)); Text(o.label) } }
        } })
}

@Composable
private fun SubtitleDialog(vm: MainViewModel, onDismiss: () -> Unit) {
    val opts = remember { vm.hub.tracks(C.TRACK_TYPE_TEXT) }
    val off = remember { vm.hub.textDisabled() || opts.none { it.selected } }
    var url by remember { mutableStateOf("") }
    val ctx = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) {
            val name = u.toString().lowercase()
            val mime = if (name.endsWith("vtt")) "text/vtt" else if (name.endsWith("ssa") || name.endsWith("ass")) "text/x-ssa" else "application/x-subrip"
            vm.hub.addSubtitle(u.toString(), mime); onDismiss()
        }
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(t("כתוביות", "Subtitles")) }, confirmButton = {}, dismissButton = { TextButton(onClick = onDismiss) { Text(t("סגור", "Close")) } },
        text = { Column {
            Row(Modifier.fillMaxWidth().tv({ vm.hub.selectTrack(C.TRACK_TYPE_TEXT, null); onDismiss() }).padding(12.dp), verticalAlignment = Alignment.CenterVertically) { RadioButton(off, null); Spacer(Modifier.width(8.dp)); Text(t("כבוי", "Off")) }
            opts.forEach { o -> Row(Modifier.fillMaxWidth().tv({ vm.hub.selectTrack(C.TRACK_TYPE_TEXT, o); onDismiss() }).padding(12.dp), verticalAlignment = Alignment.CenterVertically) { RadioButton(o.selected, null); Spacer(Modifier.width(8.dp)); Text(o.label) } }
            if (opts.isEmpty()) Text(t("אין כתוביות פנימיות בזרם זה", "No embedded subtitles"), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(8.dp))
            OutlinedButton(onClick = { picker.launch(arrayOf("*/*")) }, Modifier.padding(top = 8.dp)) { Text(t("טען קובץ כתוביות (SRT/VTT/ASS)…", "Load subtitle file…")) }
            OutlinedTextField(url, { url = it }, singleLine = true, label = { Text(t("או כתובת כתוביות (URL)", "or subtitle URL")) }, textStyle = LtrStyle, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
            if (url.startsWith("http")) TextButton(onClick = {
                val l = url.lowercase().substringBefore('?')
                vm.hub.addSubtitle(url, if (l.endsWith("vtt")) "text/vtt" else if (l.endsWith("ass") || l.endsWith("ssa")) "text/x-ssa" else "application/x-subrip"); onDismiss()
            }) { Text(t("טען", "Load")) }
        } })
}
