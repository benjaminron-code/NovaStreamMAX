package com.advancediptv.app.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.advancediptv.app.data.*

@Composable
fun SourcesScreen(vm: MainViewModel) {
    val list by vm.sources.collectAsState()
    val active by vm.active.collectAsState()
    val loading by vm.loading.collectAsState()
    val conn by vm.connInfo.collectAsState()
    LaunchedEffect(list.map { it.id }) { list.filter { it.type == SourceType.XTREAM }.forEach { vm.refreshConn(it) } }
    var editing by remember { mutableStateOf<Source?>(null) }
    var deleting by remember { mutableStateOf<Source?>(null) }

    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(t("מקורות IPTV", "IPTV sources"), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Button(onClick = { editing = Source(0, "", SourceType.XTREAM, "", "", "", "", 0, "", "", 0, "") }) { Text(t("+ הוסף מקור", "+ Add source")) }
        }
        Text(t("האפליקציה אינה מספקת תוכן. השתמש רק במקורות שאתה מורשה לצפות בהם. פרטי ההתחברות מוצפנים באמצעות Android Keystore.",
            "The app provides no content. Use only sources you are authorised to watch. Credentials are encrypted with Android Keystore."),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 6.dp))
        if (list.isEmpty()) EmptyState(t("אין מקורות", "No sources"), t("הוסף רשימת M3U / M3U8 או חשבון Xtream Codes", "Add an M3U/M3U8 playlist or Xtream Codes account"))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(list, key = { it.id }) { s ->
                val busy = loading[s.id]
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(s.name, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                            if (s.id == active?.id) Text("✔ " + t("פעיל", "Active"), color = MaterialTheme.colorScheme.primary)
                        }
                        Text(if (s.type == SourceType.XTREAM) "Xtream Codes" else if (s.isFile) t("M3U – קובץ מקומי", "M3U – local file") else "M3U / M3U8", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (s.type == SourceType.XTREAM || !s.isFile) Text(s.url.substringBefore("?").take(60), style = LtrStyle, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurfaceVariant) // query string (tokens) is hidden
                        conn[s.id]?.takeIf { s.type == SourceType.XTREAM }?.let { c ->
                            val full = c.active >= 0 && c.max > 0 && c.active >= c.max
                            Text("${t("חיבורים", "Connections")}: ${if (c.active >= 0) c.active else "?"} ${t("מתוך", "of")} ${c.max}" + (if (c.exp > 0) " · ${t("תוקף עד", "expires")} ${fmtDateTime(c.exp * 1000)}" else ""),
                                color = if (full) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Medium)
                            if (full) Text(t("כל החיבורים תפוסים – מכשיר נוסף לא יוכל לצפות עד שאחד ייסגר", "All connections in use"), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        }
                        Text(if (s.lastUpdated > 0) "${t("עודכן", "Updated")}: ${fmtDateTime(s.lastUpdated)}" else t("טרם נטען", "Not loaded yet"), style = MaterialTheme.typography.bodySmall)
                        if (s.lastError.isNotEmpty()) Text("⚠ ${s.lastError}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        if (busy != null) { Text(busy, color = MaterialTheme.colorScheme.primary); LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 4.dp)) }
                        Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            if (s.id != active?.id) TextButton(onClick = { vm.setActive(s.id) }) { Text(t("בחר", "Use")) }
                            TextButton(enabled = busy == null, onClick = { vm.refresh(s.id) }) { Text(t("רענן", "Refresh")) }
                            TextButton(enabled = busy == null, onClick = { vm.refreshEpg(s.id) }) { Text("EPG") }
                            TextButton(onClick = { vm.test(s) }) { Text(t("בדוק", "Test")) }
                            TextButton(onClick = { editing = s }) { Text(t("ערוך", "Edit")) }
                            TextButton(onClick = { deleting = s }) { Text(t("מחק", "Delete"), color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
            }
        }
    }
    editing?.let { e -> SourceDialog(e, vm, { editing = null }) }
    deleting?.let { d -> ConfirmDialog(t("מחיקת מקור", "Delete source"), "${t("למחוק את", "Delete")} \"${d.name}\" ${t("וכל הנתונים שנטענו ממנו?", "and all its data?")}", t("מחק", "Delete"), { vm.deleteSource(d.id) }, { deleting = null }) }
}

@Composable
private fun SourceDialog(initial: Source, vm: MainViewModel, onDismiss: () -> Unit) {
    val isNew = initial.id == 0L
    var mode by remember { mutableStateOf(if (initial.type == SourceType.XTREAM) "xtream" else if (initial.isFile) "file" else "m3u") }
    var name by remember { mutableStateOf(initial.name) }
    var url by remember { mutableStateOf(if (initial.isFile) "" else initial.url) }
    var user by remember { mutableStateOf(initial.username) }
    var pass by remember { mutableStateOf(initial.password) }
    var epg by remember { mutableStateOf(initial.epgUrl) }
    var ua by remember { mutableStateOf(initial.userAgent) }
    var auto by remember { mutableStateOf(initial.autoRefreshHours.toString()) }
    var fileUri by remember { mutableStateOf<Uri?>(null) }
    var fileName by remember { mutableStateOf("") }
    var showPass by remember { mutableStateOf(false) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) { fileUri = u; fileName = u.lastPathSegment?.substringAfterLast('/') ?: "file"; if (name.isBlank()) name = fileName.substringBeforeLast('.') }
    }
    val valid = when (mode) {
        "xtream" -> url.startsWith("http", true) && user.isNotBlank() && pass.isNotBlank()
        "m3u" -> url.startsWith("http", true)
        else -> fileUri != null || initial.isFile
    }
    fun build(): Source {
        val type = if (mode == "xtream") SourceType.XTREAM else SourceType.M3U
        return initial.copy(name = name.ifBlank { fileName.ifBlank { url.substringAfter("://").substringBefore('/') } }, type = type,
            url = if (mode == "file") initial.url else url.trim(), username = if (mode == "xtream") user else "", password = if (mode == "xtream") pass else "",
            epgUrl = epg, userAgent = ua, autoRefreshHours = auto.toIntOrNull() ?: 0)
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(if (isNew) t("הוספת מקור", "Add source") else t("עריכת מקור", "Edit source")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (isNew) ChipRow(listOf("xtream" to "Xtream Codes", "m3u" to t("M3U (כתובת)", "M3U (URL)"), "file" to t("M3U (קובץ)", "M3U (file)")), mode) { mode = it }
                OutlinedTextField(name, { name = it }, label = { Text(t("שם אישי", "Name")) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (mode == "file") {
                    OutlinedButton(onClick = { picker.launch(arrayOf("*/*")) }) { Text(if (fileName.isEmpty()) t("בחר קובץ M3U מהמכשיר", "Choose an M3U file") else fileName) }
                } else {
                    OutlinedTextField(url, { url = it }, label = { Text(if (mode == "xtream") t("כתובת השרת (http://host:port)", "Server URL (http://host:port)") else t("כתובת הרשימה (URL)", "Playlist URL")) },
                        singleLine = true, textStyle = LtrStyle, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth())
                }
                if (mode == "xtream") {
                    OutlinedTextField(user, { user = it }, label = { Text(t("שם משתמש", "Username")) }, singleLine = true, textStyle = LtrStyle, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(pass, { pass = it }, label = { Text(t("סיסמה", "Password")) }, singleLine = true, textStyle = LtrStyle,
                        visualTransformation = if (showPass) androidx.compose.ui.text.input.VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = { TextButton(onClick = { showPass = !showPass }) { Text(if (showPass) "🙈" else "👁") } }, modifier = Modifier.fillMaxWidth())
                }
                OutlinedTextField(epg, { epg = it }, label = { Text(t("כתובת EPG XMLTV (אופציונלי)", "XMLTV EPG URL (optional)")) }, singleLine = true, textStyle = LtrStyle, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(ua, { ua = it }, label = { Text("User-Agent (${t("אופציונלי", "optional")})") }, singleLine = true, textStyle = LtrStyle, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(auto, { auto = it.filter(Char::isDigit).take(3) }, label = { Text(t("רענון אוטומטי כל X שעות (0 = לפי הגדרות כלליות)", "Auto-refresh every X hours (0 = global)")) },
                    singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                if (mode != "file" && url.startsWith("http://")) Text(t("הכתובת אינה מוצפנת (HTTP). מומלץ HTTPS כאשר הספק תומך.", "Plain HTTP – prefer HTTPS when supported."), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            Row {
                TextButton(enabled = valid && mode != "file", onClick = { vm.test(build()) }) { Text(t("בדוק חיבור", "Test")) }
                Button(enabled = valid, onClick = { vm.saveSource(build(), fileUri); onDismiss() }) { Text(t("שמור וטען", "Save & load")) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(t("ביטול", "Cancel")) } })
}
