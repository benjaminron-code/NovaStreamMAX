package com.advancediptv.app.data

import java.io.IOException
import java.net.*
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.*
import javax.net.ssl.SSLException

/** User-facing (Hebrew) exception. */
class IptvException(val userMessage: String, cause: Throwable? = null) : Exception(userMessage, cause)

/** Maps technical failures to a Hebrew explanation. Never includes URLs/credentials. */
fun Throwable.hebrew(): String = when (this) {
    is IptvException -> userMessage
    is UnknownHostException -> "השרת לא נמצא. בדוק את הכתובת ואת חיבור האינטרנט"
    is SocketTimeoutException -> "תם הזמן המוקצב לתשובת השרת"
    is ConnectException -> "לא ניתן להתחבר לשרת (נדחה או לא זמין)"
    is SSLException -> "שגיאת אבטחה (HTTPS/תעודה) בחיבור לשרת"
    is IOException -> "שגיאת רשת: ${message?.take(80) ?: "לא ידועה"}"
    else -> "שגיאה: ${message?.take(100) ?: javaClass.simpleName}"
}

fun sha256(s: String): String =
    MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

/** Normalises a channel name for EPG name matching (keeps Latin + Hebrew + digits). */
fun normName(s: String): String =
    s.lowercase(Locale.ROOT)
        .replace(Regex("\\b(hd|fhd|uhd|sd|4k|hevc|h265|backup)\\b"), "")
        .replace(Regex("[^\\p{L}\\p{Nd}]"), "")

fun urlEnc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

fun fmtClock(ms: Long, tz: TimeZone = TimeZone.getDefault()): String =
    SimpleDateFormat("HH:mm", Locale.ROOT).apply { timeZone = tz }.format(Date(ms))

fun fmtDay(ms: Long): String = SimpleDateFormat("EEE d/M", Locale.getDefault()).format(Date(ms))
fun fmtDateTime(ms: Long): String = SimpleDateFormat("d/M/yyyy HH:mm", Locale.ROOT).format(Date(ms))

fun fmtDuration(ms: Long): String {
    val s = ms / 1000; val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%02d:%02d".format(m, sec)
}

fun startOfDay(ms: Long): Long = Calendar.getInstance().apply {
    timeInMillis = ms; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
}.timeInMillis

const val HOUR = 3_600_000L
const val DAY = 24 * HOUR
