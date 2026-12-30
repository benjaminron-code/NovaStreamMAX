package com.advancediptv.app.player

import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl

/** Immutable set of values that fully describes ExoPlayer buffering behaviour. */
data class BufferConfig(
    val minBufferMs: Int, val maxBufferMs: Int,
    val startMs: Int,            // buffer before playback starts
    val afterRebufferMs: Int,    // buffer before resuming after underrun
    val loadTimeoutMs: Int,      // network connect/read timeout and stall watchdog
    val rebufferMode: String,    // "wait" | "reconnect"
    val maxRetries: Int,
    val capTo720p: Boolean = false,
    val targetBytes: Int = -1,
    val prioritizeTime: Boolean = false,
)

object BufferProfiles {
    const val FAST = "fast"; const val BALANCED = "balanced"; const val STABLE = "stable"; const val WEAK = "weak"; const val CUSTOM = "custom"
    val ids = listOf(FAST, BALANCED, STABLE, WEAK, CUSTOM)

    fun title(id: String) = when (id) {
        FAST -> "מהיר" ; BALANCED -> "מאוזן"; STABLE -> "יציב"; WEAK -> "אינטרנט חלש"; else -> "מותאם אישית"
    }
    fun describe(id: String) = when (id) {
        FAST -> "התחלת ניגון מהירה, BUFFER קטן (≈15 שנ'). מתאים לרשת מהירה ויציבה."
        BALANCED -> "איזון בין מהירות התחלה ליציבות (BUFFER ≈30 שנ')."
        STABLE -> "BUFFER גדול (≈60 שנ') להפחתת תקיעות; התחלה איטית יותר."
        WEAK -> "BUFFER גדול מאוד (≈90 שנ'), הגבלת איכות ל-720p, ניסיונות חוזרים מרובים."
        else -> "הערכים שהוגדרו ידנית בהגדרות."
    }

    /** Fixed numbers for the built-in profiles. [CUSTOM] is supplied by the user. */
    fun preset(id: String): BufferConfig? = when (id) {
        FAST -> BufferConfig(2000, 15000, 1000, 2000, 8000, "wait", 3)
        BALANCED -> BufferConfig(15000, 30000, 1500, 5000, 12000, "wait", 4)
        STABLE -> BufferConfig(30000, 60000, 5000, 10000, 20000, "wait", 5, prioritizeTime = true)
        WEAK -> BufferConfig(40000, 90000, 8000, 15000, 30000, "reconnect", 8, capTo720p = true, prioritizeTime = true)
        else -> null
    }

    /** Makes sure values satisfy Media3's invariants (min >= start, max >= min, after >= 0...). */
    fun sanitize(c: BufferConfig): BufferConfig {
        val start = c.startMs.coerceAtLeast(250)
        val after = c.afterRebufferMs.coerceAtLeast(start)
        val min = c.minBufferMs.coerceAtLeast(after)
        val max = c.maxBufferMs.coerceAtLeast(min)
        return c.copy(startMs = start, afterRebufferMs = after, minBufferMs = min, maxBufferMs = max,
            loadTimeoutMs = c.loadTimeoutMs.coerceIn(3000, 120000), maxRetries = c.maxRetries.coerceIn(0, 20))
    }

    /** Recommended profile for a device (see DeviceInfo). */
    fun recommend(ramMb: Int, lowRam: Boolean, cores: Int, sdk: Int, downKbps: Int, isWifi: Boolean): Pair<String, String> {
        return when {
            downKbps in 1..4000 -> WEAK to "קצב ההורדה המדווח נמוך (${downKbps / 1000.0} Mbps)"
            lowRam || ramMb < 1500 -> BALANCED to "זיכרון מוגבל – BUFFER מאוזן כדי לחסוך RAM"
            isWifi && downKbps in 4001..20000 -> STABLE to "Wi-Fi עם קצב בינוני – מומלץ BUFFER גדול"
            cores >= 6 && ramMb >= 3000 && downKbps > 20000 -> FAST to "מכשיר חזק ורשת מהירה"
            else -> BALANCED to "הגדרה כללית מומלצת"
        }
    }
}

object BufferManager {
    /** Builds the actual Media3 LoadControl – every field of [c] maps to a real parameter. */
    fun loadControl(c: BufferConfig): LoadControl {
        val s = BufferProfiles.sanitize(c)
        val b = DefaultLoadControl.Builder()
            .setBufferDurationsMs(s.minBufferMs, s.maxBufferMs, s.startMs, s.afterRebufferMs)
            .setPrioritizeTimeOverSizeThresholds(s.prioritizeTime)
        if (s.targetBytes > 0) b.setTargetBufferBytes(s.targetBytes)
        return b.build()
    }

    /** Size cap so that very large time buffers cannot exhaust RAM on small devices. */
    fun targetBytesFor(memoryClassMb: Int): Int = (memoryClassMb.toLong() * 1024 * 1024 / 4).coerceIn(24L shl 20, 160L shl 20).toInt()
}
