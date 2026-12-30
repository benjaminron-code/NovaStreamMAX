package com.advancediptv.app.iptv

import com.advancediptv.app.data.*
import java.io.BufferedReader

data class M3uEntry(val name: String, val url: String, val attrs: Map<String, String>, val group: String)
data class M3uPlaylist(val header: Map<String, String>, val entries: List<M3uEntry>) {
    /** EPG URLs advertised by the header (url-tvg / x-tvg-url, comma separated). */
    val epgUrls: List<String> get() =
        (header["url-tvg"] ?: header["x-tvg-url"] ?: header["tvg-url"] ?: "").split(',').map { it.trim() }.filter { it.startsWith("http") }
}

/** Streaming, tolerant M3U / M3U8 parser. */
object M3uParser {
    private val attrRe = Regex("""([A-Za-z0-9_\-:.]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s",]+))""")

    fun parseAttrs(s: String): Map<String, String> {
        val m = LinkedHashMap<String, String>()
        for (r in attrRe.findAll(s)) m[r.groupValues[1].lowercase()] = r.groupValues[2].ifEmpty { r.groupValues[3].ifEmpty { r.groupValues[4] } }
        return m
    }

    fun looksLikeM3u(firstLines: String) = firstLines.trimStart('﻿', ' ', '\n', '\r').startsWith("#EXTM3U") || firstLines.contains("#EXTINF")

    fun parse(reader: BufferedReader): M3uPlaylist {
        var header: Map<String, String> = emptyMap()
        val out = ArrayList<M3uEntry>()
        var pendingInfo: String? = null
        var pendingGroup: String? = null
        var sawHeader = false
        var first = true
        reader.forEachLine { raw ->
            var line = raw.trim()
            if (first) { line = line.trimStart('﻿'); first = false }
            if (line.isEmpty()) return@forEachLine
            when {
                line.startsWith("#EXTM3U") -> { header = parseAttrs(line.removePrefix("#EXTM3U")); sawHeader = true }
                line.startsWith("#EXTINF") -> { pendingInfo = line.substringAfter(':', ""); }
                line.startsWith("#EXTGRP:") -> pendingGroup = line.substringAfter(':').trim()
                line.startsWith("#") -> {}
                else -> {
                    val info = pendingInfo
                    if (info != null || sawHeader || line.contains("://")) {
                        val comma = findNameComma(info ?: "")
                        val attrPart = if (comma >= 0) info!!.substring(0, comma) else info ?: ""
                        val name = (if (comma >= 0) info!!.substring(comma + 1) else "").trim()
                        val attrs = parseAttrs(attrPart)
                        val group = attrs["group-title"]?.takeIf { it.isNotBlank() } ?: pendingGroup ?: ""
                        out += M3uEntry(name.ifEmpty { attrs["tvg-name"] ?: line.substringAfterLast('/') }, line, attrs, group)
                    }
                    pendingInfo = null; pendingGroup = null
                }
            }
        }
        if (!sawHeader && out.isEmpty()) throw IptvException("הקובץ אינו רשימת M3U תקינה")
        return M3uPlaylist(header, out)
    }

    /** The comma separating attributes from the display name (ignores commas inside quotes). */
    private fun findNameComma(s: String): Int {
        var q: Char? = null
        for (i in s.indices) {
            val c = s[i]
            if (q != null) { if (c == q) q = null } else if (c == '"') q = '"' else if (c == ',') return i
        }
        return -1
    }

    fun parse(text: String) = parse(text.reader().buffered())

    /** Converts parsed entries into DB rows for the given source. */
    fun toChannels(sourceId: Long, pl: M3uPlaylist): List<ChannelEntity> {
        val hdrCatchup = pl.header["catchup"] ?: pl.header["catchup-type"] ?: ""
        val hdrDays = (pl.header["catchup-days"] ?: pl.header["timeshift"] ?: "").toIntOrNull() ?: 0
        val hdrSource = pl.header["catchup-source"] ?: ""
        val seen = HashSet<String>()
        return pl.entries.mapIndexed { i, e ->
            val a = e.attrs
            val lower = e.url.lowercase()
            val kind = when {
                "/movie/" in lower || e.group.contains("vod", true) && "/series/" !in lower -> K.MOVIE
                "/series/" in lower -> K.SERIES
                else -> K.LIVE
            }
            var uid = "$sourceId|$kind|${sha256(e.url).take(16)}"
            if (!seen.add(uid)) uid += "|$i"
            val cType = (a["catchup"] ?: a["catchup-type"] ?: hdrCatchup).lowercase()
            val cDays = (a["catchup-days"] ?: a["timeshift"] ?: a["tvg-rec"])?.toIntOrNull() ?: hdrDays
            val cSrc = a["catchup-source"] ?: hdrSource
            ChannelEntity(
                uid = uid, sourceId = sourceId, kind = kind, streamId = a["tvg-chno"] ?: (i + 1).toString(),
                name = e.name, logo = a["tvg-logo"] ?: a["logo"] ?: "", groupName = e.group.ifBlank { "ללא קטגוריה" },
                url = e.url, tvgId = a["tvg-id"] ?: "", tvgName = a["tvg-name"] ?: "",
                tvgShift = a["tvg-shift"]?.replace(',', '.')?.toDoubleOrNull() ?: 0.0,
                catchupType = if (cType.isNotEmpty()) cType else if (cSrc.isNotEmpty() || cDays > 0) "default" else "",
                catchupSource = cSrc, catchupDays = if (cType.isNotEmpty() || cSrc.isNotEmpty() || cDays > 0) (if (cDays > 0) cDays else -1) else 0,
                num = i,
            )
        }
    }
}
