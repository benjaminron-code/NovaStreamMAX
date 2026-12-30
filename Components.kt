package com.advancediptv.app.ui

import android.content.Context
import android.view.ViewGroup
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.advancediptv.app.data.*
import com.advancediptv.app.player.PlayStats

/** LTR-forced text style for URLs / numbers inside an RTL layout. */
val LtrStyle @Composable get() = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr)

@Composable
fun Logo(url: String, name: String, size: Dp = 44.dp, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(8.dp)
    Box(modifier.size(size).clip(shape).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        if (url.isNotBlank()) AsyncImage(url, name, Modifier.fillMaxSize().padding(2.dp), contentScale = ContentScale.Fit)
        else Text(name.take(1).uppercase(), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
    }
}
typealias Dp = androidx.compose.ui.unit.Dp

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) =
    Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(horizontal = 4.dp, vertical = 8.dp))

@Composable
fun EmptyState(title: String, body: String = "", action: String? = null, onAction: () -> Unit = {}) {
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, style = MaterialTheme.typography.titleLarge)
        if (body.isNotEmpty()) Text(body, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
        if (action != null) Button(onClick = onAction, modifier = Modifier.padding(top = 16.dp)) { Text(action) }
    }
}

@Composable
fun ChannelRow(
    ch: ChannelEntity, now: Pair<Program?, Program?>?, fav: Boolean, locked: Boolean, selected: Boolean = false,
    onClick: () -> Unit, onLong: () -> Unit,
) {
    val tv = LocalIsTv.current
    val clockNow = System.currentTimeMillis()
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp)
            .background(if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) else Color.Transparent, RoundedCornerShape(12.dp))
            .tv(onClick, onLong).padding(horizontal = 10.dp, vertical = if (tv) 10.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Logo(ch.logo, ch.name, if (tv) 56.dp else 44.dp)
        Column(Modifier.weight(1f)) {
            Text(ch.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium, style = MaterialTheme.typography.bodyLarge)
            val cur = now?.first
            if (cur != null) {
                val pct = ((clockNow - cur.start).toFloat() / (cur.end - cur.start).coerceAtLeast(1)).coerceIn(0f, 1f)
                Text("${fmtClock(cur.start)} ${cur.title}", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                LinearProgressIndicator(progress = { pct }, modifier = Modifier.fillMaxWidth().padding(top = 2.dp).height(2.dp))
                now.second?.let { Text("${t("הבא", "Next")}: ${fmtClock(it.start)} ${it.title}", maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
        if (ch.catchupDays != 0) Text("⟲", color = MaterialTheme.colorScheme.primary)
        if (locked) Icon(Icons.Default.Lock, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
        if (fav) Icon(Icons.Default.Favorite, null, tint = Color(0xFFFF5C7A), modifier = Modifier.size(18.dp))
    }
}

@Composable
fun ChannelTile(ch: ChannelEntity, fav: Boolean, locked: Boolean, onClick: () -> Unit, onLong: () -> Unit, poster: Boolean = false) {
    Column(Modifier.padding(4.dp).tv(onClick, onLong).padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box {
            if (poster) {
                Box(Modifier.fillMaxWidth().aspectRatio(0.68f).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
                    if (ch.logo.isNotBlank()) AsyncImage(ch.logo, ch.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    else Text(ch.name.take(2), Modifier.align(Alignment.Center), style = MaterialTheme.typography.titleLarge)
                }
            } else Logo(ch.logo, ch.name, 72.dp, Modifier.fillMaxWidth().height(72.dp))
            if (fav) Icon(Icons.Default.Favorite, null, tint = Color(0xFFFF5C7A), modifier = Modifier.align(Alignment.TopEnd).size(18.dp))
            if (locked) Icon(Icons.Default.Lock, null, modifier = Modifier.align(Alignment.TopStart).size(18.dp))
        }
        Text(ch.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
    }
}

// ------------------------------------------------------------------ dialogs
@Composable
fun ConfirmDialog(title: String, body: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) }, text = { Text(body) },
        confirmButton = { TextButton(onClick = { onConfirm(); onDismiss() }) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(t("ביטול", "Cancel")) } })
}

@Composable
fun <T> ChoiceDialog(title: String, options: List<Pair<T, String>>, current: T, onSelect: (T) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) }, confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(t("סגור", "Close")) } },
        text = {
            LazyColumn {
                items(options) { (v, label) ->
                    Row(Modifier.fillMaxWidth().tv({ onSelect(v); onDismiss() }).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = v == current, onClick = null)
                        Spacer(Modifier.width(10.dp)); Text(label)
                    }
                }
            }
        })
}

@Composable
fun PinDialog(title: String, check: (String) -> Boolean, onOk: () -> Unit, onDismiss: () -> Unit) {
    var pin by remember { mutableStateOf("") }; var err by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(pin, { pin = it.filter(Char::isDigit).take(8); err = false }, singleLine = true, isError = err,
                    label = { Text(t("קוד PIN", "PIN")) }, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword))
                if (err) Text(t("קוד שגוי", "Wrong PIN"), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = { TextButton(onClick = { if (check(pin)) onOk() else err = true }) { Text(t("אישור", "OK")) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(t("ביטול", "Cancel")) } })
}

/** Guards locked categories/channels behind the parental PIN. */
class PinGate(val vm: MainViewModel) {
    var pending by mutableStateOf<(() -> Unit)?>(null); var key by mutableStateOf<String?>(null)
    fun require(key: String, action: () -> Unit) { if (vm.isLocked(key)) { pending = action; this.key = key } else action() }
}
@Composable fun rememberPinGate(vm: MainViewModel) = remember { PinGate(vm) }
@Composable
fun PinGateHost(g: PinGate) {
    if (g.pending != null) PinDialog(t("הזן קוד הורים", "Enter parental PIN"), g.vm::checkPin,
        onOk = { g.key?.let(g.vm::unlockForSession); val a = g.pending; g.pending = null; a?.invoke() }, onDismiss = { g.pending = null })
}

/** Long-press menu for a channel / movie / series. */
@Composable
fun ItemMenu(ch: ChannelEntity, vm: MainViewModel, onDismiss: () -> Unit, onPlay: (() -> Unit)? = null) {
    val fav by vm.favSet.collectAsState(); val hidden by vm.hidden.collectAsState(); val locks by vm.locks.collectAsState()
    val groups by vm.favGroups.collectAsState()
    var step by remember { mutableStateOf("main") }; var newGroup by remember { mutableStateOf("") }
    var pinFor by remember { mutableStateOf<(() -> Unit)?>(null) }
    val ctx = LocalContext.current
    fun withPin(action: () -> Unit) { if (vm.hasPin()) pinFor = action else { android.widget.Toast.makeText(ctx, "הגדר קוד PIN בהגדרות ← בקרת הורים", android.widget.Toast.LENGTH_LONG).show() } }
    if (pinFor != null) { PinDialog(t("קוד הורים", "Parental PIN"), vm::checkPin, { pinFor?.invoke(); pinFor = null; onDismiss() }, { pinFor = null }); return }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(ch.name, maxLines = 2) }, confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(t("סגור", "Close")) } },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                @Composable fun item(label: String, f: () -> Unit) = Text(label, Modifier.fillMaxWidth().tv(f).padding(14.dp))
                if (step == "main") {
                    if (onPlay != null) item(t("נגן", "Play")) { onPlay(); onDismiss() }
                    if (ch.uid in fav) item(t("הסר ממועדפים", "Remove from favorites")) { vm.toggleFavorite(ch.uid); onDismiss() }
                    else item(t("הוסף למועדפים…", "Add to favorites…")) { step = "fav" }
                    item(if (ch.uid in hidden) t("בטל הסתרה", "Unhide") else t("הסתר", "Hide")) { vm.toggleHidden(ch.uid); onDismiss() }
                    item(if (ch.uid in locks) t("בטל נעילה (דורש PIN)", "Unlock (PIN)") else t("נעל בקוד הורים", "Lock with PIN")) { withPin { vm.toggleLock(ch.uid) } }
                } else {
                    (listOf("כללי") + groups.filter { it != "כללי" }).forEach { g -> item(g) { vm.addFavorite(ch.uid, g); onDismiss() } }
                    OutlinedTextField(newGroup, { newGroup = it }, label = { Text(t("קבוצה חדשה", "New group")) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    if (newGroup.isNotBlank()) item("${t("הוסף לקבוצה", "Add to")} \"$newGroup\"") { vm.addFavorite(ch.uid, newGroup.trim()); onDismiss() }
                }
            }
        })
}

// ------------------------------------------------------------------ video surface + stats
@Composable
fun VideoSurface(vm: MainViewModel, modifier: Modifier = Modifier, resize: Int = AspectRatioFrameLayout.RESIZE_MODE_FIT) {
    val player by vm.hub.playerFlow.collectAsState()
    val s by vm.s.collectAsState()
    AndroidView(
        modifier = modifier,
        factory = { c: Context ->
            PlayerView(c).apply {
                useController = false
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                setShutterBackgroundColor(android.graphics.Color.BLACK); keepScreenOn = true
            }
        },
        update = { v ->
            if (v.player !== player) v.player = player
            v.resizeMode = resize
            v.subtitleView?.setFractionalTextSize(s.subtitleSize)
            v.subtitleView?.setBottomPaddingFraction(s.subtitleBottom)
        },
        onRelease = { it.player = null },
    )
}

@Composable
fun StatsOverlay(st: PlayStats, retries: Int, modifier: Modifier = Modifier, log: List<String> = emptyList()) {
    val lines = buildList {
        add("BUFFER: ${"%.1f".format(st.bufferedMs / 1000.0)}s · ${st.playbackState}")
        add(t("זמן פתיחה", "Startup") + ": " + (if (st.readyMs >= 0) "ready ${st.readyMs}ms" else "…") + (if (st.firstFrameMs >= 0) " · " + t("תמונה", "frame") + " ${st.firstFrameMs}ms" else ""))
        add(t("רזולוציה", "Resolution") + ": " + if (st.width > 0) "${st.width}x${st.height}" else "—")
        add("Frame rate: " + if (st.fps > 0) "%.2f".format(st.fps) else "—")
        add("Bitrate: " + if (st.bitrate > 0) "${st.bitrate / 1000} kbps" else "—")
        add(t("רוחב פס (הערכה)", "Bandwidth est.") + ": " + if (st.bandwidthBps > 0) "%.1f Mbps".format(st.bandwidthBps / 1e6) else "—")
        if (st.codec.isNotEmpty()) add("Codec: ${st.codec} (${st.decoder})")
        if (st.vIn >= 0) add("Video decoder in/out/skip/drop: ${st.vIn}/${st.vOut}/${st.vSkip}/${st.vDrop}")
        add(t("פריימים שנפלו", "Dropped") + ": ${st.dropped} · " + t("חיבורים מחדש", "Reconnects") + ": $retries")
        add(t("אירועי BUFFER נמוך", "Low-buffer events") + ": ${st.lowBufferEvents} · " + t("שגיאות", "Errors") + ": ${st.errors}")
        if (st.lastError.isNotEmpty()) add(st.lastError)
        addAll(log.takeLast(12))
    }
    Column(modifier.background(Color(0xB3000000), RoundedCornerShape(8.dp)).padding(8.dp)) {
        lines.forEach { Text(it, color = Color.White, fontSize = 12.sp, style = TextStyle(textDirection = TextDirection.Content)) }
    }
}

@Composable
fun Chip(text: String, selected: Boolean, onClick: () -> Unit) {
    val tv = LocalIsTv.current
    val bg = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant
    Text(text, color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface, maxLines = 1,
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.padding(horizontal = 3.dp).tv(onClick, shape = RoundedCornerShape(50)).background(bg, RoundedCornerShape(50))
            .padding(horizontal = 14.dp, vertical = if (tv) 10.dp else 7.dp))
}

@Composable
fun ChipRow(items: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    LazyRow(Modifier.fillMaxWidth().padding(vertical = 4.dp)) { items(items) { (k, label) -> Chip(label, k == selected) { onSelect(k) } } }
}

@Composable
fun SearchField(value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier, hint: String = t("חיפוש…", "Search…")) {
    OutlinedTextField(value, onChange, modifier = modifier.fillMaxWidth(), singleLine = true, placeholder = { Text(hint) },
        leadingIcon = { Icon(Icons.Default.Search, null) },
        trailingIcon = { if (value.isNotEmpty()) IconButton(onClick = { onChange("") }) { Icon(Icons.Default.Clear, null) } })
}
