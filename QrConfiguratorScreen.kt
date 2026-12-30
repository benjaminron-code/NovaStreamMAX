package com.advancediptv.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.advancediptv.app.IptvApp
import com.advancediptv.app.data.Source
import com.advancediptv.app.data.SourceType
import com.advancediptv.app.server.LanQrConfigurator
import com.advancediptv.app.server.PhoneConfigSubmission
import kotlinx.coroutines.delay

/**
 * Configure from Phone (LAN QR Configurator) screen.
 * Automatically shuts down the local HTTP server when the user leaves this screen.
 */
@Composable
fun QrConfiguratorScreen() {
    val app = LocalContext.current.applicationContext as IptvApp
    var remainingSec by remember { mutableIntStateOf(600) }
    var lastSaved by remember { mutableStateOf("") }

    val server = remember {
        LanQrConfigurator(port = 8765) { sub: PhoneConfigSubmission ->
            val messages = mutableListOf<String>()
            if (sub.m3uUrl.isNotBlank()) {
                app.repo.saveSource(
                    Source(
                        id = 0,
                        name = sub.playlistName.ifBlank { "IPTV (Phone)" },
                        type = SourceType.M3U,
                        url = sub.m3uUrl,
                        username = "",
                        password = "",
                        epgUrl = sub.epgUrl,
                        lastUpdated = 0,
                        lastError = "",
                        serverTz = "",
                        autoRefreshHours = 12,
                        userAgent = "",
                    )
                )
                messages.add("M3U saved")
            }
            if (sub.xtreamUrl.isNotBlank() && sub.xtreamUser.isNotBlank() && sub.xtreamPass.isNotBlank()) {
                app.repo.saveSource(
                    Source(
                        id = 0,
                        name = sub.playlistName.ifBlank { "Xtream (Phone)" },
                        type = SourceType.XTREAM,
                        url = sub.xtreamUrl,
                        username = sub.xtreamUser,
                        password = sub.xtreamPass,
                        epgUrl = sub.epgUrl,
                        lastUpdated = 0,
                        lastError = "",
                        serverTz = "",
                        autoRefreshHours = 12,
                        userAgent = "",
                    )
                )
                messages.add("Xtream saved")
            }
            if (sub.addonManifestUrl.isNotBlank()) {
                val res = app.vodRepo.verifyAddon(sub.addonManifestUrl)
                if (res.isFailure) return@LanQrConfigurator Result.failure(res.exceptionOrNull() ?: Exception("Invalid add-on URL"))
                val (url, m) = res.getOrThrow()
                app.vodRepo.installAddon(url, m)
                messages.add("Add-on '${m.name}' installed")
            }
            if (messages.isEmpty()) {
                Result.failure(IllegalArgumentException("No fields submitted."))
            } else {
                val summary = messages.joinToString(" • ")
                lastSaved = summary
                Result.success(summary)
            }
        }
    }

    val state by server.state.collectAsState()

    DisposableEffect(Unit) {
        server.start()
        onDispose { server.stop("Left pairing screen.") }
    }

    LaunchedEffect(state.running, state.expiresAtMs) {
        while (state.running) {
            val left = ((state.expiresAtMs - System.currentTimeMillis()) / 1000L).toInt().coerceAtLeast(0)
            remainingSec = left
            delay(1000)
        }
    }

    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            t("הגדרה מהטלפון (רשת מקומית)", "Configure from Phone (Local Wi-Fi)"),
            style = MaterialTheme.typography.headlineSmall,
            color = NovaColors.TextPrimary,
            fontWeight = FontWeight.Bold,
        )
        Text(
            t("חבר את הטלפון לאותה רשת Wi-Fi, פתח את הכתובת למטה בדפדפן והקלד את קוד ה-PIN.", "Connect your phone to the same Wi-Fi, open the URL below in your browser, and enter the PIN."),
            color = NovaColors.TextSecondary,
        )

        Card(
            colors = CardDefaults.cardColors(containerColor = NovaColors.Card),
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth().widthIn(max = 560.dp).border(1.dp, NovaColors.Border, RoundedCornerShape(18.dp)),
        ) {
            Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(t("כתובת זמנית (LTR):", "Temporary LAN URL:"), style = MaterialTheme.typography.labelLarge, color = NovaColors.TextSecondary)
                Box(Modifier.background(NovaColors.Background, RoundedCornerShape(10.dp)).padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Text(
                        if (state.running) state.url else t("השרת כבוי", "Server stopped"),
                        color = NovaColors.PrimaryCyan,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 15.sp,
                    )
                }

                Spacer(Modifier.height(4.dp))
                Text(t("קוד PIN חד-פעמי", "One-time Pairing PIN"), style = MaterialTheme.typography.labelLarge, color = NovaColors.TextSecondary)
                Text(
                    if (state.running) state.pin else "----",
                    color = NovaColors.AccentGold,
                    fontSize = 42.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 8.sp,
                )

                Text(
                    if (state.running) t("תוקף ההפעלה: ${remainingSec / 60}:${(remainingSec % 60).toString().padStart(2, '0')}", "Session expires in: ${remainingSec / 60}:${(remainingSec % 60).toString().padStart(2, '0')}")
                    else state.statusMessage,
                    color = NovaColors.TextSecondary,
                    style = MaterialTheme.typography.bodySmall,
                )

                if (lastSaved.isNotBlank()) {
                    Text(
                        t("נשמר מהטלפון: $lastSaved", "Saved from phone: $lastSaved"),
                        color = NovaColors.Success,
                        fontWeight = FontWeight.SemiBold,
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = { server.start() }) { Text(t("הפעל / חדש קוד", "Start / Refresh PIN")) }
                    OutlinedButton(enabled = state.running, onClick = { server.stop("Stopped by user.") }) { Text(t("עצור שרת", "Stop Server")) }
                }
            }
        }
    }
}
