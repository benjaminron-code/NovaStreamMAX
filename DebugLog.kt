package com.advancediptv.app

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** In-memory ring buffer of diagnostic events (never contains URLs or credentials). */
object DebugLog {
    private val q = java.util.ArrayDeque<String>()
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT)
    @Synchronized fun add(msg: String) { q.addLast("${fmt.format(Date())} $msg"); while (q.size > 500) q.removeFirst() }
    @Synchronized fun dump(): String = q.joinToString("\n")
    @Synchronized fun size(): Int = q.size
    @Synchronized fun clear() { q.clear() }
}
