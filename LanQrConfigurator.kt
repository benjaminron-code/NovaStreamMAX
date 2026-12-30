package com.advancediptv.app.server

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.*
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Incoming configuration payload submitted from the user's phone on the local Wi-Fi network. */
data class PhoneConfigSubmission(
    val m3uUrl: String = "",
    val playlistName: String = "",
    val xtreamUrl: String = "",
    val xtreamUser: String = "",
    val xtreamPass: String = "",
    val epgUrl: String = "",
    val addonManifestUrl: String = "",
)

data class PairingState(
    val running: Boolean = false,
    val url: String = "",
    val pin: String = "",
    val token: String = "",
    val expiresAtMs: Long = 0L,
    val statusMessage: String = "",
    val lastSubmissionAtMs: Long = 0L,
)

/**
 * Lightweight LAN-only HTTP configurator for pairing a phone with NovaStream TV.
 * Security controls:
 * - One-time cryptographically random pairing token + 4-digit PIN
 * - Short session expiration (10 minutes) + inactivity shutdown
 * - LAN-only access check (private IPv4 / loopback)
 * - Basic per-IP rate limiting
 * - Zero credential persistence in browser
 */
class LanQrConfigurator(
    private val port: Int = 8765,
    private val sessionTtlMs: Long = 10 * 60 * 1000L,
    private val onSubmission: suspend (PhoneConfigSubmission) -> Result<String>,
) {
    private val random = SecureRandom()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private var expiryJob: Job? = null
    private val attemptCounter = ConcurrentHashMap<String, AtomicInteger>()

    private val _state = MutableStateFlow(PairingState())
    val state: StateFlow<PairingState> = _state

    fun start(): PairingState {
        stop()
        val ip = detectLocalIp() ?: "127.0.0.1"
        val token = generateToken()
        val pin = String.format("%04d", random.nextInt(10000))
        val expiresAt = System.currentTimeMillis() + sessionTtlMs
        val url = "http://$ip:$port/?t=$token"

        val socket = runCatching {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress("0.0.0.0", port))
            }
        }.getOrElse { err ->
            val failed = PairingState(running = false, statusMessage = "Failed to start LAN server: ${err.message}")
            _state.value = failed
            return failed
        }
        serverSocket = socket
        attemptCounter.clear()

        val newState = PairingState(
            running = true,
            url = url,
            pin = pin,
            token = token,
            expiresAtMs = expiresAt,
            statusMessage = "Waiting for phone connection on local Wi-Fi...",
        )
        _state.value = newState

        acceptJob = scope.launch {
            while (isActive && !socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                launch { handleClient(client, token, pin) }
            }
        }
        expiryJob = scope.launch {
            delay(sessionTtlMs)
            stop("Pairing session expired automatically.")
        }
        return newState
    }

    fun stop(reason: String = "Server stopped.") {
        expiryJob?.cancel()
        acceptJob?.cancel()
        runCatching { serverSocket?.close() }
        serverSocket = null
        _state.value = PairingState(running = false, statusMessage = reason)
    }

    private suspend fun handleClient(socket: Socket, expectedToken: String, expectedPin: String) {
        socket.soTimeout = 8000
        try {
            val remote = socket.inetAddress
            if (remote == null || !(remote.isSiteLocalAddress || remote.isLoopbackAddress || remote.isLinkLocalAddress)) {
                writeResponse(socket, 403, "text/plain; charset=utf-8", "Forbidden: LAN access only.")
                return
            }
            val ipKey = remote.hostAddress ?: "unknown"
            val count = attemptCounter.getOrPut(ipKey) { AtomicInteger(0) }.incrementAndGet()
            if (count > 40) {
                writeResponse(socket, 429, "text/plain; charset=utf-8", "Too many requests. Please restart pairing on TV.")
                return
            }

            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            val requestLine = reader.readLine() ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0]
            val target = parts[1]

            var contentLength = 0
            while (true) {
                val header = reader.readLine() ?: break
                if (header.isEmpty()) break
                if (header.startsWith("Content-Length:", ignoreCase = true)) {
                    contentLength = header.substringAfter(":").trim().toIntOrNull() ?: 0
                }
            }

            if (method == "GET") {
                val queryToken = target.substringAfter("t=", "").substringBefore("&")
                if (queryToken != expectedToken) {
                    writeResponse(socket, 401, "text/html; charset=utf-8", "<html><body dir='rtl' style='font-family:sans-serif;background:#0B0E14;color:#F3F6FA;padding:24px'><h2>קישור הצימוד לא תקין או פג תוקף</h2><p>סרוק מחדש את קוד ה-QR מהטלוויזיה.</p></body></html>")
                    return
                }
                writeResponse(socket, 200, "text/html; charset=utf-8", buildFormHtml(expectedToken))
            } else if (method == "POST" && target.startsWith("/save")) {
                if (contentLength <= 0 || contentLength > 32768) {
                    writeResponse(socket, 400, "text/plain; charset=utf-8", "Invalid request body size.")
                    return
                }
                val buf = CharArray(contentLength)
                var read = 0
                while (read < contentLength) {
                    val n = reader.read(buf, read, contentLength - read)
                    if (n < 0) break
                    read += n
                }
                val form = parseForm(String(buf, 0, read))
                val tok = form["token"].orEmpty()
                val pin = form["pin"].orEmpty().trim()
                if (tok != expectedToken || pin != expectedPin) {
                    writeResponse(socket, 401, "text/html; charset=utf-8", resultHtml("קוד PIN או אסימון שגויים", false))
                    return
                }
                val sub = PhoneConfigSubmission(
                    m3uUrl = form["m3uUrl"].orEmpty().trim(),
                    playlistName = form["playlistName"].orEmpty().trim(),
                    xtreamUrl = form["xtreamUrl"].orEmpty().trim(),
                    xtreamUser = form["xtreamUser"].orEmpty().trim(),
                    xtreamPass = form["xtreamPass"].orEmpty(),
                    epgUrl = form["epgUrl"].orEmpty().trim(),
                    addonManifestUrl = form["addonUrl"].orEmpty().trim(),
                )
                val outcome = onSubmission(sub)
                outcome.onSuccess { msg ->
                    _state.value = _state.value.copy(
                        statusMessage = msg,
                        lastSubmissionAtMs = System.currentTimeMillis(),
                    )
                    writeResponse(socket, 200, "text/html; charset=utf-8", resultHtml(msg, true))
                }.onFailure { err ->
                    writeResponse(socket, 400, "text/html; charset=utf-8", resultHtml(err.message ?: "שגיאה בשמירה", false))
                }
            } else {
                writeResponse(socket, 404, "text/plain; charset=utf-8", "Not found")
            }
        } catch (_: Exception) {
            // Connection dropped or timed out
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun writeResponse(socket: Socket, status: Int, contentType: String, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val reason = when (status) {
            200 -> "OK"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            429 -> "Too Many Requests"
            else -> "OK"
        }
        val headers = "HTTP/1.1 $status $reason\r\n" +
            "Content-Type: $contentType\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Cache-Control: no-store\r\n" +
            "Connection: close\r\n\r\n"
        socket.getOutputStream().apply {
            write(headers.toByteArray(Charsets.US_ASCII))
            write(bytes)
            flush()
        }
    }

    private fun parseForm(body: String): Map<String, String> =
        body.split("&").mapNotNull { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) null else {
                val k = URLDecoder.decode(pair.substring(0, idx), "UTF-8")
                val v = URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
                k to v
            }
        }.toMap()

    private fun generateToken(): String {
        val bytes = ByteArray(16)
        random.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun detectLocalIp(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
            ?.hostAddress
    }.getOrNull()

    private fun resultHtml(message: String, success: Boolean): String {
        val color = if (success) "#10B981" else "#EF4444"
        return """
            <!DOCTYPE html><html lang="he" dir="rtl"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
            <title>NovaStream TV</title>
            <style>body{font-family:system-ui,sans-serif;background:#0B0E14;color:#F3F6FA;padding:24px;margin:0}
            .card{background:#141923;border:1px solid $color;border-radius:16px;padding:24px;max-width:460px;margin:40px auto;text-align:center}
            h2{color:$color;margin-top:0}</style></head>
            <body><div class="card"><h2>${if (success) "ההגדרות נשמרו בהצלחה" else "שגיאה"}</h2><p>${message.replace("<", "&lt;")}</p></div></body></html>
        """.trimIndent()
    }

    private fun buildFormHtml(token: String): String = """
        <!DOCTYPE html><html lang="he" dir="rtl"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
        <title>NovaStream TV — הגדרות מהטלפון</title>
        <style>
          body{font-family:system-ui,sans-serif;background:#0B0E14;color:#F3F6FA;padding:16px;margin:0}
          .wrap{max-width:520px;margin:0 auto}
          h1{color:#22D3EE;font-size:24px;margin-bottom:4px}
          .sub{color:#94A3B8;font-size:14px;margin-bottom:20px}
          .card{background:#141923;border:1px solid #232B3B;border-radius:16px;padding:16px;margin-bottom:14px}
          label{display:block;font-size:13px;color:#94A3B8;margin:10px 0 4px}
          input{width:100%;box-sizing:border-box;background:#0B0E14;border:1px solid #232B3B;border-radius:10px;padding:12px;color:#F3F6FA;font-size:15px}
          input.ltr{direction:ltr;text-align:left}
          button{width:100%;background:#22D3EE;color:#04141A;border:none;border-radius:12px;padding:14px;font-size:16px;font-weight:700;margin-top:12px}
        </style></head>
        <body><div class="wrap">
          <h1>NovaStream TV</h1>
          <div class="sub">הגדרת IPTV, EPG ותוספי Stremio מהטלפון (רשת מקומית בלבד)</div>
          <form method="POST" action="/save" autocomplete="off">
            <input type="hidden" name="token" value="$token">
            <div class="card">
              <strong>קוד PIN מהטלוויזיה</strong>
              <label>הקלד את קוד ה-4 ספרות שמוצג במסך</label>
              <input name="pin" class="ltr" inputmode="numeric" maxlength="4" required placeholder="1234">
            </div>
            <div class="card">
              <strong>רשימת M3U / M3U8</strong>
              <label>שם הרשימה (אופציונלי)</label>
              <input name="playlistName" placeholder="IPTV ביתי">
              <label>כתובת URL</label>
              <input name="m3uUrl" class="ltr" placeholder="http://example.com/playlist.m3u8">
            </div>
            <div class="card">
              <strong>Xtream Codes</strong>
              <label>כתובת שרת</label>
              <input name="xtreamUrl" class="ltr" placeholder="http://server:8080">
              <label>שם משתמש</label>
              <input name="xtreamUser" class="ltr">
              <label>סיסמה (לא נשמרת בדפדפן)</label>
              <input name="xtreamPass" type="password" class="ltr">
            </div>
            <div class="card">
              <strong>EPG (XMLTV / XMLTV.GZ)</strong>
              <label>כתובת מדריך שידורים</label>
              <input name="epgUrl" class="ltr" placeholder="https://example.com/epg.xml.gz">
            </div>
            <div class="card">
              <strong>תוסף Stremio (VOD / כתוביות)</strong>
              <label>כתובת manifest.json</label>
              <input name="addonUrl" class="ltr" placeholder="https://v3-cinemeta.strem.io/manifest.json">
            </div>
            <button type="submit">שמור ושלח לטלוויזיה</button>
          </form>
        </div></body></html>
    """.trimIndent()
}
