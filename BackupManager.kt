package com.advancediptv.app.data

import com.google.gson.Gson
import com.google.gson.GsonBuilder

/**
 * Local JSON configuration backup payload.
 * Security: Never exports passwords or raw Xtream credentials in plain text.
 */
data class NovaBackupPayload(
    val formatVersion: Int = 1,
    val app: String = "NovaStream TV",
    val exportedAtMs: Long = System.currentTimeMillis(),
    val sources: List<BackupSource> = emptyList(),
    val addons: List<BackupAddon> = emptyList(),
    val favoriteUids: List<String> = emptyList(),
    val preferences: Map<String, String> = emptyMap(),
    val excludedNote: String = "Passwords and Xtream credentials are intentionally excluded from plain JSON backups.",
)

data class BackupSource(
    val name: String,
    val type: String,
    val epgUrl: String = "",
    val username: String = "",
    val serverTz: String = "",
    val autoRefreshHours: Int = 0,
)

data class BackupAddon(
    val id: String,
    val name: String,
    val manifestUrl: String,
    val enabled: Boolean = true,
    val priority: Int = 0,
)

object BackupManager {
    private val gson: Gson = GsonBuilder().setPrettyPrinting().create()

    fun exportJson(payload: NovaBackupPayload): String = gson.toJson(payload)

    fun importJson(raw: String): Result<NovaBackupPayload> = runCatching {
        val parsed = gson.fromJson(raw, NovaBackupPayload::class.java)
            ?: error("Backup JSON is empty or invalid")
        if (parsed.formatVersion > 1) error("Unsupported backup version: ${parsed.formatVersion}")
        parsed
    }
}
