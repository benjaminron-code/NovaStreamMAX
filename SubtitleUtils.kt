package com.advancediptv.app.subtitles

import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Locale

/**
 * Hebrew subtitle encoding, RTL normalization, and language preference helpers.
 * Supports UTF-8 (with/without BOM) and Windows-1255 (common legacy Hebrew SRT encoding).
 */
object SubtitleUtils {
    private val WINDOWS_1255: Charset = Charset.forName("windows-1255")
    private const val RLM = "\u200F"
    private const val LRM = "\u200E"
    private const val RLE = "\u202B"
    private const val PDF = "\u202C"

    private val hebrewCharRegex = Regex("[\\u0590-\\u05FF]")
    private val latinOrDigitRunRegex = Regex("[A-Za-z0-9]+(?:[\\s:'./-][A-Za-z0-9]+)*")

    /** Decodes raw subtitle bytes, automatically detecting UTF-8 vs Windows-1255 for Hebrew files. */
    fun decodeBytes(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        // Check UTF-8 BOM
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        // Check UTF-16 LE/BE BOM
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        }
        // Strict UTF-8 decode first
        val utf8Decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return runCatching {
            utf8Decoder.decode(ByteBuffer.wrap(bytes)).toString()
        }.getOrElse {
            // Fall back to Windows-1255 for legacy Hebrew subtitles
            String(bytes, WINDOWS_1255)
        }
    }

    /** Returns true if the line contains Hebrew characters. */
    fun containsHebrew(text: String): Boolean = hebrewCharRegex.containsMatchIn(text)

    /**
     * Wraps Hebrew subtitle lines with Right-to-Left embedding and isolates embedded English/numbers
     * so punctuation, parentheses, and mixed-language dialogue render in the right visual order.
     */
    fun normalizeHebrewBidi(text: String): String {
        return text.lines().joinToString("\n") { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty() || !containsHebrew(trimmed)) {
                line
            } else {
                val protected = latinOrDigitRunRegex.replace(trimmed) { m -> "$LRM${m.value}$LRM" }
                "$RLE$RLM$protected$PDF"
            }
        }
    }

    /** Returns priority rank for subtitle language matching (0 = Hebrew, 1 = English, 2 = other). */
    fun languagePriority(langCode: String): Int {
        val l = langCode.lowercase(Locale.ROOT).trim()
        return when {
            l == "he" || l == "heb" || l == "iw" || l.startsWith("he-") || l.contains("hebrew") -> 0
            l == "en" || l == "eng" || l.startsWith("en-") || l.contains("english") -> 1
            else -> 2
        }
    }

    /** Formats a positive or negative subtitle delay offset in milliseconds for display. */
    fun formatDelayMs(delayMs: Long): String {
        val sign = when {
            delayMs > 0 -> "+"
            delayMs < 0 -> "-"
            else -> ""
        }
        val sec = kotlin.math.abs(delayMs) / 1000.0
        return String.format(Locale.US, "%s%.1fs", sign, sec)
    }

    /** Normalizes SRT timestamps and line endings before playback or custom rendering. */
    fun normalizeSrt(raw: String): String =
        raw.replace("\r\n", "\n").replace("\r", "\n").trimStart('\uFEFF')
}
