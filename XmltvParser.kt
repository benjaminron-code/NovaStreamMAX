package com.advancediptv.app.epg

import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.InputStream
import java.util.zip.GZIPInputStream

data class XmlProgramme(val channel: String, val start: Long, val end: Long, val title: String, val desc: String)

/** Streaming XMLTV parser (supports plain XML and gzip). Times are converted to UTC epoch millis. */
object XmltvParser {

    /** Wraps a stream, transparently un-gzipping when the gzip magic number is present. */
    fun open(input: InputStream): InputStream {
        val b = java.io.BufferedInputStream(input, 64 * 1024)
        b.mark(2)
        val m1 = b.read(); val m2 = b.read()
        b.reset()
        return if (m1 == 0x1f && m2 == 0x8b) GZIPInputStream(b, 64 * 1024) else b
    }

    /** Parses "20240115183000 +0100" (offset optional, seconds optional). */
    fun parseTime(s: String): Long {
        val t = s.trim()
        if (t.length < 12) return 0
        val digits = t.takeWhile { it.isDigit() }
        if (digits.length < 12) return 0
        fun n(a: Int, b: Int) = digits.substring(a, b).toInt()
        val sec = if (digits.length >= 14) n(12, 14) else 0
        val cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"))
        cal.clear(); cal.set(n(0, 4), n(4, 6) - 1, n(6, 8), n(8, 10), n(10, 12), sec)
        var ms = cal.timeInMillis
        val rest = t.substring(digits.length).trim()
        if (rest.length >= 5 && (rest[0] == '+' || rest[0] == '-')) {
            val sign = if (rest[0] == '-') -1 else 1
            val hh = rest.substring(1, 3).toIntOrNull() ?: 0
            val mm = rest.substring(3, 5).toIntOrNull() ?: 0
            ms -= sign * (hh * 3600_000L + mm * 60_000L)
        }
        return ms
    }

    /**
     * @param onChannel called for every <channel> with its id and display names
     * @param accept decides (by channel id) whether programmes of that channel are needed
     * @param from/to only programmes overlapping this window are delivered
     */
    fun parse(
        input: InputStream,
        from: Long, to: Long,
        onChannel: (id: String, names: List<String>) -> Unit,
        accept: (channelId: String) -> Boolean,
        onProgramme: (XmlProgramme) -> Unit,
    ) {
        val p = XmlPullParserFactory.newInstance().newPullParser()
        p.setInput(open(input), null)
        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                when (p.name) {
                    "channel" -> {
                        val id = p.getAttributeValue(null, "id") ?: ""
                        val names = ArrayList<String>()
                        while (true) {
                            ev = p.next()
                            if (ev == XmlPullParser.END_TAG && p.name == "channel") break
                            if (ev == XmlPullParser.END_DOCUMENT) break
                            if (ev == XmlPullParser.START_TAG && p.name == "display-name") names += p.nextText().trim()
                        }
                        onChannel(id, names)
                    }
                    "programme" -> {
                        val ch = p.getAttributeValue(null, "channel") ?: ""
                        val st = parseTime(p.getAttributeValue(null, "start") ?: "")
                        val en = parseTime(p.getAttributeValue(null, "stop") ?: "")
                        var title = ""; var desc = ""
                        while (true) {
                            ev = p.next()
                            if (ev == XmlPullParser.END_TAG && p.name == "programme") break
                            if (ev == XmlPullParser.END_DOCUMENT) break
                            if (ev == XmlPullParser.START_TAG) when (p.name) {
                                "title" -> if (title.isEmpty()) title = p.nextText().trim() else p.nextText()
                                "desc" -> if (desc.isEmpty()) desc = p.nextText().trim() else p.nextText()
                            }
                        }
                        if (st > 0 && en > st && en > from && st < to && accept(ch)) onProgramme(XmlProgramme(ch, st, en, title, desc))
                    }
                }
            }
            ev = p.next()
        }
    }
}
