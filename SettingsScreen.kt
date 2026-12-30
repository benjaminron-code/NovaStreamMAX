package com.advancediptv.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.advancediptv.app.diagnostics.DeviceProbe
import com.advancediptv.app.player.BufferConfig
import com.advancediptv.app.player.BufferProfiles
import com.advancediptv.app.settings.HOME_SECTIONS
import kotlin.math.roundToInt

@Composable
private fun Group(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth().padding(vertical = 6.dp), shape = RoundedCornerShape(16.dp)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
            content()
        }
    }
}

@Composable
private fun SwitchRow(title: String, desc: String = "", checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().tv({ onChange(!checked) }).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Text(title); if (desc.isNotEmpty()) Text(desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Switch(checked, null)
    }
}

@Composable
private fun <T> ChoiceRow(title: String, desc: String = "", options: List<Pair<T, String>>, current: T, onSelect: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().tv({ open = true }).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Text(title); if (desc.isNotEmpty()) Text(desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Text(options.firstOrNull { it.first == current }?.second ?: "", color = MaterialTheme.colorScheme.primary)
    }
    if (open) ChoiceDialog(title, options, current, onSelect, { open = false })
}

@Composable
private fun SliderRow(title: String, desc: String, value: Int, min: Int, max: Int, step: Int, fmt: (Int) -> String, onCommit: (Int) -> Unit) {
    var v by remember(value) { mutableStateOf(value.toFloat()) }
    Column(Modifier.fillMaxWidth().padding(8.dp)) {
        Row { Text(title, Modifier.weight(1f)); Text(fmt(v.roundToInt()), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold) }
        Slider(v, { v = (it / step).roundToInt().toFloat() * step }, valueRange = min.toFloat()..max.toFloat(), steps = ((max - min) / step - 1).coerceAtLeast(0),
            onValueChangeFinished = { onCommit(v.roundToInt()) })
        Text(desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun SettingsScreen(vm: MainViewModel, nav: androidx.navigation.NavHostController? = null) {
    val s by vm.s.collectAsState()
    val ctx = LocalContext.current
    val he = s.language == "he"
    var pinStep by remember { mutableStateOf<String?>(null) }
    var newPin by remember { mutableStateOf("") }
    val hidden by vm.hidden.collectAsState(); val locks by vm.locks.collectAsState()
    var cacheUsed by remember { mutableStateOf(vm.cacheMgr.usedBytes()) }
    var confirmCache by remember { mutableStateOf(false) }
    val dev = remember { DeviceProbe.read(ctx) }
    val rec = remember(dev) { BufferProfiles.recommend(dev.ramMb, dev.lowRam, dev.cores, dev.sdk, dev.downKbps, dev.isWifi) }
    val cfg = s.bufferConfig()
    val custom = s.bufferProfile == BufferProfiles.CUSTOM

    fun setBuf(f: (BufferConfig) -> BufferConfig) { val c = f(cfg); vm.store.customBuffer(c.minBufferMs, c.maxBufferMs, c.startMs, c.afterRebufferMs, c.loadTimeoutMs, c.rebufferMode, c.maxRetries) }

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
        item {
            Text(t("הגדרות", "Settings"), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)

            Group(t("כללי", "General")) {
                ChoiceRow(t("שפה", "Language"), t("עברית (RTL) כברירת מחדל", "Hebrew (RTL) is the default"), listOf("he" to "עברית", "en" to "English"), s.language) { vm.setLanguage(it, ctx); (ctx as? android.app.Activity)?.recreate() }
                ChoiceRow(t("מצב תצוגה", "Display mode"), t("זיהוי אוטומטי: טלוויזיה / טאבלט", "Auto-detects TV / tablet"),
                    listOf("auto" to t("אוטומטי", "Auto"), "tv" to t("טלוויזיה (שלט)", "TV (remote)"), "tablet" to t("טאבלט (מגע)", "Tablet (touch)")), s.deviceMode) { vm.store.deviceMode(it) }
                ChoiceRow(t("ערכת נושא", "Theme"), "", listOf("dark" to t("כהה", "Dark"), "light" to t("בהיר", "Light"), "system" to t("לפי המערכת", "System")), s.theme) { vm.store.theme(it) }
                ChoiceRow(t("צבע דגש", "Accent colour"), "", accentNames.map { it.first to if (he) it.second.first else it.second.second }, s.accent) { vm.store.accent(it) }
                ChoiceRow(t("מסך פתיחה", "Start screen"), "", listOf("home", "live", "favorites", "catchup", "epg").map { id -> id to DESTS.first { it.id == id }.let { d -> if (he) d.he else d.en } }, s.startDestination) { vm.store.startDestination(it) }
                SwitchRow(t("פתח אוטומטית את הערוץ האחרון", "Auto-open last channel"), t("בעת הפעלת האפליקציה", "On app launch"), s.autoOpenLast) { vm.store.autoOpenLast(it) }
                ChoiceRow(t("עדכון רשימות אוטומטי", "Auto-refresh lists"), t("נבדק בעת פתיחת האפליקציה", "Checked at app start"),
                    listOf(0, 6, 12, 24, 48).map { it to if (it == 0) t("כבוי", "Off") else "${t("כל", "every")} $it ${t("שעות", "h")}" }, s.autoRefreshHours) { vm.store.autoRefreshHours(it) }
                ChoiceRow(t("תצוגת ערוצים", "Channel view"), "", listOf("list" to t("רשימה", "List"), "tiles" to t("אריחים עם לוגו", "Logo tiles")), s.listStyle) { vm.store.listStyle(it) }
                ChoiceRow(t("מיון ערוצים", "Channel order"), "", listOf("provider" to t("סדר הספק", "Provider order"), "name" to t("לפי שם", "By name")), s.sortBy) { vm.store.sortBy(it) }
                ChoiceRow(t("פורמט שידור חי (Xtream)", "Live format (Xtream)"), t("HLS יציב יותר ברוב השרתים; TS מהיר יותר בחלקם", "HLS is usually steadier; TS starts faster on some panels"),
                    listOf("m3u8" to "HLS (m3u8)", "ts" to "MPEG-TS"), s.xtreamLiveExt) { vm.store.xtreamLiveExt(it) }
            }

            Group(t("מסך הבית – סדר והסתרה", "Home – order & visibility")) {
                s.homeOrder.forEachIndexed { i, id ->
                    val d = DESTS.first { it.id == id }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(id !in s.homeHidden, { on -> vm.store.homeHidden(if (on) s.homeHidden - id else s.homeHidden + id) })
                        Text(if (he) d.he else d.en, Modifier.weight(1f).padding(horizontal = 10.dp))
                        Text("▲", Modifier.tv({ if (i > 0) vm.store.homeOrder(s.homeOrder.toMutableList().also { l -> l.add(i - 1, l.removeAt(i)) }) }).padding(10.dp))
                        Text("▼", Modifier.tv({ if (i < HOME_SECTIONS.lastIndex) vm.store.homeOrder(s.homeOrder.toMutableList().also { l -> l.add(i + 1, l.removeAt(i)) }) }).padding(10.dp))
                    }
                }
            }

            Group(t("נגן", "Player")) {
                ChoiceRow(t("יחס תמונה", "Aspect ratio"), "", listOf(0 to t("התאם למסך", "Fit"), 3 to t("מתיחה", "Stretch"), 4 to t("חיתוך (Zoom)", "Zoom"), 1 to t("התאם לרוחב", "Fit width"), 2 to t("התאם לגובה", "Fit height")), s.resizeMode) { vm.store.resizeMode(it) }
                SliderRow(t("גודל כתוביות", "Subtitle size"), t("משפיע על כתוביות פנימיות וחיצוניות", "Applies to embedded and external subtitles"), (s.subtitleSize * 1000).roundToInt(), 30, 120, 5, { "%.1f%%".format(it / 10f) }) { vm.store.subtitleSize(it / 1000f) }
                SliderRow(t("מיקום כתוביות", "Subtitle position"), t("מרחק מתחתית המסך", "Distance from the bottom"), (s.subtitleBottom * 100).roundToInt(), 0, 40, 2, { "$it%" }) { vm.store.subtitleBottom(it / 100f) }
                ChoiceRow(t("שפת אודיו מועדפת", "Preferred audio"), "", listOf("he" to "עברית", "en" to "English", "ru" to "Русский", "ar" to "العربية", "auto" to t("ברירת מחדל של הזרם", "Stream default")), s.audioLang) { vm.store.audioLang(it) }
                ChoiceRow(t("שפת כתוביות מועדפת", "Preferred subtitles"), t("כתוביות שבשידור/בסרט נבחרות אוטומטית. \"כבוי\" = לא להפעיל", "Subtitles in the stream are picked automatically"), listOf("he" to t("עברית (אוטומטי)", "Hebrew (auto)"), "en" to "English", "any" to t("כל כתובית זמינה", "Any available"), "off" to t("כבוי", "Off")), s.subLang) { vm.store.subLang(it) }
                ChoiceRow(t("מפענח וידאו", "Video decoder"), t("אם יש קול בלי תמונה או תקיעה ב-BUFFERING, נסה \"תוכנה\". במצב אוטומטי האפליקציה עוברת לתוכנה לבד אם החומרה תקועה", "Try Software if audio plays without picture"),
                    listOf("auto" to t("אוטומטי (חומרה)", "Auto (hardware)"), "software" to t("תוכנה", "Software")), s.videoDecoder) { vm.store.videoDecoder(it) }
                SwitchRow(t("הצג נתוני ניגון תמיד", "Always show playback stats"), t("BUFFER, Bitrate, רזולוציה, FPS – נמדדים בפועל", "Measured values only"), s.showStats) { vm.store.showStats(it) }
            }

            Group(t("ניהול BUFFER וביצועי צפייה", "BUFFER & performance")) {
                Text(t("כל ההגדרות כאן מועברות ישירות ל-LoadControl של Media3 ובונות מחדש את הנגן מיד (הערוץ הנוכחי ימשיך להתנגן).", "Everything here maps straight to Media3's LoadControl; the player is rebuilt immediately."),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                ChoiceRow(t("פרופיל", "Profile"), BufferProfiles.describe(s.bufferProfile), BufferProfiles.ids.map { it to BufferProfiles.title(it) }, s.bufferProfile) { vm.store.bufferProfile(it) }
                Text("${t("המלצה למכשיר זה", "Recommended for this device")}: ${BufferProfiles.title(rec.first)} – ${rec.second}", style = MaterialTheme.typography.bodySmall)
                Text("${dev.model} · ${dev.ramMb}MB RAM · ${dev.cores} cores · Android ${dev.android} · ${dev.connection}" + if (dev.downKbps > 0) " ~${dev.downKbps / 1000} Mbps" else "", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row { if (s.bufferProfile != rec.first) Button(onClick = { vm.store.bufferProfile(rec.first) }) { Text(t("החל המלצה", "Apply recommendation")) }
                    Spacer(Modifier.width(8.dp))
                    if (!custom) OutlinedButton(onClick = { setBuf { it } }) { Text(t("העתק לעריכה ידנית", "Copy to manual")) } }
                Text(if (custom) t("ערכים ידניים (פעילים):", "Manual values (active):") else t("ערכי הפרופיל הנוכחי (שינוי ידני יעביר ל\"מותאם אישית\"):", "Current profile values (editing switches to Custom):"),
                    fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 6.dp))
                SliderRow("Minimum Buffer", t("כמות הווידאו המינימלית שהנגן שואף להחזיק מראש. מתחת לכך הוא ממשיך לטעון.", "Minimum media duration the player tries to keep buffered."),
                    cfg.minBufferMs / 1000, 1, 120, 1, { "${it}s" }) { v -> setBuf { it.copy(minBufferMs = v * 1000) } }
                SliderRow("Maximum Buffer", t("תקרה: הנגן מפסיק לטעון כשהגיע לכמות זו. גדול יותר = יציב יותר, אך משתמש ביותר זיכרון.", "Ceiling: loading stops here. Larger = steadier but uses more RAM."),
                    cfg.maxBufferMs / 1000, 5, 180, 5, { "${it}s" }) { v -> setBuf { it.copy(maxBufferMs = v * 1000) } }
                SliderRow("Buffer Before Playback", t("כמה לצבור לפני תחילת ניגון. קטן = פתיחה מהירה, גדול = פחות עצירות בתחילה.", "Buffer required before playback starts."),
                    cfg.startMs / 100, 3, 300, 1, { "%.1fs".format(it / 10f) }) { v -> setBuf { it.copy(startMs = v * 100) } }
                SliderRow("Buffer After Rebuffering", t("כמה לצבור לפני המשך לאחר תקיעה. גבוה = פחות עצירות חוזרות.", "Buffer required to resume after an underrun."),
                    cfg.afterRebufferMs / 100, 3, 600, 1, { "%.1fs".format(it / 10f) }) { v -> setBuf { it.copy(afterRebufferMs = v * 100) } }
                SliderRow("Loading Timeout", t("זמן המתנה לתשובת השרת (חיבור/קריאה) ולזיהוי תקיעה לפני ניסיון חיבור מחדש.", "Network timeout and stall-detection window."),
                    cfg.loadTimeoutMs / 1000, 3, 60, 1, { "${it}s" }) { v -> setBuf { it.copy(loadTimeoutMs = v * 1000) } }
                SliderRow(t("מספר ניסיונות התאוששות", "Recovery attempts"), t("כמה פעמים לנסות להתחבר מחדש לאחר שגיאה/תקיעה לפני מעבר לכתובת חלופית או הצגת שגיאה.", "Reconnect attempts before falling back or failing."),
                    cfg.maxRetries, 0, 15, 1, { "$it" }) { v -> setBuf { it.copy(maxRetries = v) } }
                ChoiceRow("Rebuffering Behavior", t("מה לעשות כשה-BUFFER מתרוקן באמצע צפייה", "What to do when the buffer runs dry mid-playback"),
                    listOf("wait" to t("להמתין לטעינה", "Wait for data"), "reconnect" to t("להתחבר מחדש אחרי ה-Timeout", "Reconnect after timeout")), cfg.rebufferMode) { m -> setBuf { it.copy(rebufferMode = m) } }
                if (cfg.capTo720p) Text(t("בפרופיל זה האיכות מוגבלת ל-720p (משפיע על זרמי HLS אדפטיביים).", "This profile caps video at 720p (adaptive HLS)."), style = MaterialTheme.typography.bodySmall)
            }

            Group(t("Cache (דיסק) – נפרד מה-BUFFER", "Disk cache – separate from BUFFER")) {
                Text(t("ה-BUFFER נמצא בזיכרון ומשמש לרציפות הניגון. ה-Cache נשמר בדיסק ומשמש סרטים/סדרות/ארכיון (לא שידור חי) כדי למנוע הורדה חוזרת. מנוהל אוטומטית (LRU) ולכן אינו מצטבר מעבר לגודל שנבחר.",
                    "BUFFER lives in RAM; the cache is on disk for VOD/catch-up (not live) and is evicted automatically (LRU)."), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                SwitchRow(t("הפעל Cache", "Enable cache"), "", s.cacheEnabled) { vm.store.cacheEnabled(it) }
                ChoiceRow(t("גודל מקסימלי", "Max size"), "", listOf(64, 128, 256, 512, 1024, 2048).map { it to "$it MB" }, s.cacheMb) { vm.store.cacheMb(it) }
                Text("${t("בשימוש כעת", "In use")}: ${"%.1f".format(cacheUsed / 1048576.0)} MB")
                Row { OutlinedButton(onClick = { cacheUsed = vm.cacheMgr.usedBytes() }) { Text(t("רענן", "Refresh")) }; Spacer(Modifier.width(8.dp)); OutlinedButton(onClick = { confirmCache = true }) { Text(t("נקה Cache", "Clear cache")) } }
                SwitchRow(t("נקה Cache ביציאה מהאפליקציה", "Clear cache on exit"), "", s.clearCacheOnExit) { vm.store.clearCacheOnExit(it) }
            }

            Group(t("ארכיון והיסטוריה", "Archive & history")) {
                SwitchRow(t("הפעל ארכיון (Catch-up)", "Enable archive (catch-up)"), "", s.archiveEnabled) { vm.store.archiveEnabled(it) }
                ChoiceRow(t("טווח ארכיון מבוקש", "Requested archive range"), t("בפועל יוצג הקטן מבין טווח זה לטווח שהספק תומך בו", "The smaller of this and the provider's real range is shown"),
                    ARCHIVE_RANGES.map { it to rangeLabel(it, he) }, s.archiveDays) { vm.store.archiveDays(it) }
                ChoiceRow(t("הנחת טווח כשהספק לא מדווח", "Assumed range if provider is silent"), t("לערוצים שמסמנים ארכיון ללא מספר ימים", "For channels flagging archive without a day count"),
                    listOf(1, 2, 3, 7).map { it to rangeLabel(it, he) }, s.fallbackProviderDays) { vm.store.fallbackProviderDays(it) }
                ChoiceRow(t("הפרש שעות EPG", "EPG time offset"), t("מזיז את שעות התוכניות (אזור זמן). נוסף ל-tvg-shift", "Shifts programme times (added to tvg-shift)"),
                    (-12..12).map { it to "${if (it > 0) "+" else ""}$it ${t("שעות", "h")}" }, s.epgOffsetHours) { vm.store.epgOffset(it) }
                ChoiceRow(t("הפרש שעות לבקשת ארכיון", "Archive request offset"), t("אם הארכיון מנגן תוכנית מוסטת – תקן כאן", "Use if the archive starts at a shifted time"),
                    (-12..12).map { it to "${if (it > 0) "+" else ""}$it ${t("שעות", "h")}" }, s.catchupOffsetHours) { vm.store.catchupOffset(it) }
                ChoiceRow(t("תוספת זמן בסוף תוכנית", "Extra minutes after programme"), "", listOf(0, 2, 5, 10).map { it to "$it ${t("דק'", "min")}" }, s.catchupPadMin) { vm.store.catchupPad(it) }
                SwitchRow(t("מעבר חלק בין קטעי ארכיון (חיבור שני)", "Seamless archive hand-over (2nd connection)"),
                    t("מופעל (ברירת מחדל): נפתח חיבור שני לספק והמעבר חלק. כבוי: בסוף כל קטע השהיה של כמה שניות. אם הספק דוחה חיבור שני, האפליקציה עוברת לבד לחיבור יחיד", "Opens a 2nd simultaneous connection for a few seconds. Turn off if your provider limits connections"),
                    s.archivePrefetch) { vm.store.archivePrefetch(it) }
                SwitchRow(t("שמור היסטוריית צפייה", "Keep watch history"), "", s.historyEnabled) { vm.store.historyEnabled(it) }
                SwitchRow(t("המשך צפייה מנקודת העצירה", "Resume where you stopped"), t("סרטים, פרקים וארכיון", "Movies, episodes, catch-up"), s.resumeEnabled) { vm.store.resumeEnabled(it) }
            }


            Group(t("בקרת הורים", "Parental control")) {
                Text(if (vm.hasPin()) t("קוד PIN מוגדר. נעילת ערוצים/קטגוריות: לחיצה ארוכה על פריט.", "PIN set. Long-press an item/category to lock it.")
                    else t("לא הוגדר קוד PIN. הגדר קוד כדי לנעול ערוצים וקטגוריות.", "No PIN yet."), style = MaterialTheme.typography.bodySmall)
                Row {
                    Button(onClick = { pinStep = if (vm.hasPin()) "verify" else "new" }) { Text(if (vm.hasPin()) t("שנה קוד", "Change PIN") else t("הגדר קוד", "Set PIN")) }
                    Spacer(Modifier.width(8.dp))
                    if (vm.hasPin()) OutlinedButton(onClick = { pinStep = "remove" }) { Text(t("הסר קוד", "Remove PIN")) }
                }
                Text("${t("נעולים", "Locked")}: ${locks.size} · ${t("מוסתרים", "Hidden")}: ${hidden.size}")
                if (hidden.isNotEmpty()) OutlinedButton(onClick = { hidden.forEach { vm.toggleHidden(it) } }) { Text(t("בטל את כל ההסתרות", "Unhide everything")) }
            }

            Text("v${com.advancediptv.app.BuildConfig.VERSION_NAME}", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    when (pinStep) {
        "verify" -> PinDialog(t("הזן את הקוד הנוכחי", "Current PIN"), vm::checkPin, { pinStep = "new" }, { pinStep = null })
        "remove" -> PinDialog(t("הזן קוד להסרה", "Enter PIN to remove"), vm::checkPin, { vm.setPin(""); locks.forEach { vm.toggleLock(it) }; pinStep = null }, { pinStep = null })
        "new" -> AlertDialog(onDismissRequest = { pinStep = null; newPin = "" }, title = { Text(t("קוד PIN חדש (4–8 ספרות)", "New PIN (4–8 digits)")) },
            text = { OutlinedTextField(newPin, { newPin = it.filter(Char::isDigit).take(8) }, singleLine = true, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword)) },
            confirmButton = { TextButton(enabled = newPin.length >= 4, onClick = { vm.setPin(newPin); newPin = ""; pinStep = null }) { Text(t("שמור", "Save")) } },
            dismissButton = { TextButton(onClick = { pinStep = null; newPin = "" }) { Text(t("ביטול", "Cancel")) } })
    }
    if (confirmCache) ConfirmDialog(t("ניקוי Cache", "Clear cache"), t("למחוק את כל הקבצים השמורים בדיסק?", "Delete all cached media?"), t("נקה", "Clear"), { vm.cacheMgr.clear(); cacheUsed = vm.cacheMgr.usedBytes() }, { confirmCache = false })
}
