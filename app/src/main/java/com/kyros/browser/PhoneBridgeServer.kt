package com.kyros.browser

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Hardened ephemeral LAN HTTP server + QR generator for sending URLs from phone to TV.
 *
 * Security defenses:
 *  - Cryptographically random 128-bit session token checked in constant time
 *  - Accepts connections ONLY from private LAN / loopback IPv4 addresses
 *  - Auto-expires after 5 minutes or when dismissed
 *  - Strict request body cap (4 KB) and session request rate limit
 *  - Full HTML escaping + CSP + X-Frame-Options + nosniff + no-store headers
 */
class PhoneBridgeServer(
    private val onUrlReceived: (String) -> Unit
) {
    private var serverSocket: ServerSocket? = null
    private var workerThread: Thread? = null
    private val running = AtomicBoolean(false)
    private val requestCount = AtomicInteger(0)
    private var token: String = ""
    private var expiresAtMs: Long = 0L

    var bridgeUrl: String = ""
        private set

    fun start(bindHost: String? = null, portOverride: Int = 0): String? {
        if (running.get()) return bridgeUrl
        val ip = bindHost ?: getLocalIpv4() ?: return null
        token = generateToken()
        expiresAtMs = System.currentTimeMillis() + SESSION_TTL_MS
        requestCount.set(0)
        return try {
            val socket = ServerSocket(portOverride)
            serverSocket = socket
            val port = socket.localPort
            bridgeUrl = "http://$ip:$port/$token"
            running.set(true)
            workerThread = Thread { serveLoop(socket) }.apply {
                isDaemon = true
                name = "Kyros-QR-Bridge"
                start()
            }
            bridgeUrl
        } catch (_: Exception) {
            stop()
            null
        }
    }

    fun stop() {
        running.set(false)
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        workerThread = null
    }

    private fun serveLoop(socket: ServerSocket) {
        while (running.get() && !socket.isClosed) {
            if (System.currentTimeMillis() > expiresAtMs) {
                stop()
                break
            }
            try {
                val client = socket.accept()
                client.soTimeout = 4000
                handleClient(client)
            } catch (_: Exception) {
                if (!running.get()) break
            }
        }
    }

    private fun handleClient(client: Socket) {
        client.use { sock ->
            val remoteIp = sock.inetAddress?.hostAddress ?: return
            if (!isAllowedLanIp(remoteIp)) {
                writeHttp(sock, "403 Forbidden", "text/plain; charset=utf-8", "Forbidden")
                return
            }
            if (System.currentTimeMillis() > expiresAtMs) {
                writeHttp(sock, "410 Gone", "text/plain; charset=utf-8", "Session expired")
                stop()
                return
            }
            if (requestCount.incrementAndGet() > MAX_REQUESTS_PER_SESSION) {
                writeHttp(sock, "429 Too Many Requests", "text/plain; charset=utf-8", "Rate limit exceeded")
                return
            }

            val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
            val requestLine = reader.readLine() ?: return
            if (requestLine.length > 512) {
                writeHttp(sock, "400 Bad Request", "text/plain; charset=utf-8", "Bad request")
                return
            }
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0]
            val path = parts[1].substringBefore('?')

            var contentLength = 0
            var headerLines = 0
            while (headerLines++ < 40) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                if (line.startsWith("Content-Length:", ignoreCase = true)) {
                    contentLength = line.substringAfter(':').trim().toIntOrNull() ?: 0
                }
            }

            val candidateToken = path.removePrefix("/")
            if (!constantTimeEquals(candidateToken, token)) {
                writeHttp(sock, "404 Not Found", "text/plain; charset=utf-8", "Not found")
                return
            }

            if (method == "POST") {
                if (contentLength !in 1..MAX_BODY_BYTES) {
                    writeHttp(sock, "400 Bad Request", "text/html; charset=utf-8", renderPage("Invalid payload size."))
                    return
                }
                val buf = CharArray(contentLength)
                var read = 0
                while (read < contentLength) {
                    val r = reader.read(buf, read, contentLength - read)
                    if (r <= 0) break
                    read += r
                }
                val body = String(buf, 0, read)
                val target = body.split("&")
                    .firstOrNull { it.startsWith("url=") }
                    ?.substringAfter("url=")
                    ?.let { URLDecoder.decode(it, "UTF-8") }
                    ?.trim()
                if (!target.isNullOrBlank() && target.length <= 2048) {
                    val lower = target.lowercase()
                    if (lower.startsWith("javascript:") || lower.startsWith("file:") ||
                        lower.startsWith("content:") || lower.startsWith("data:")
                    ) {
                        writeHttp(sock, "400 Bad Request", "text/html; charset=utf-8", renderPage("Blocked unsafe URL scheme."))
                        return
                    }
                    onUrlReceived(target)
                    writeHttp(sock, "200 OK", "text/html; charset=utf-8", renderPage("Sent to Kyros Browser on TV!"))
                } else {
                    writeHttp(sock, "400 Bad Request", "text/html; charset=utf-8", renderPage("Enter a valid URL or search."))
                }
                return
            }

            if (method != "GET") {
                writeHttp(sock, "405 Method Not Allowed", "text/plain; charset=utf-8", "Method not allowed")
                return
            }

            writeHttp(sock, "200 OK", "text/html; charset=utf-8", renderPage(null))
        }
    }

    private fun writeHttp(sock: Socket, status: String, contentType: String, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val headers = "HTTP/1.1 $status\r\n" +
            "Content-Type: $contentType\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "X-Content-Type-Options: nosniff\r\n" +
            "X-Frame-Options: DENY\r\n" +
            "Referrer-Policy: no-referrer\r\n" +
            "Cache-Control: no-store\r\n" +
            "Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; form-action 'self'\r\n" +
            "Connection: close\r\n\r\n"
        val out = sock.getOutputStream()
        out.write(headers.toByteArray(Charsets.UTF_8))
        out.write(bytes)
        out.flush()
    }

    private fun renderPage(message: String?): String {
        val banner = if (message != null) {
            "<div style='background:#1f3d2b;color:#2ED573;padding:12px;border-radius:10px;margin-bottom:14px;font-weight:600;'>${escapeHtml(message)}</div>"
        } else ""
        val safeToken = escapeHtml(token)
        return """
            <!doctype html><html><head>
            <meta name='viewport' content='width=device-width,initial-scale=1'>
            <title>Kyros Browser</title>
            <style>
              body{background:#0B0B12;color:#F5F6FA;font-family:-apple-system,system-ui,sans-serif;padding:24px;margin:0}
              .card{max-width:440px;margin:20px auto;background:#161624;border:1px solid #2A2A42;border-radius:16px;padding:22px}
              h2{margin:0 0 6px;color:#fff}p{color:#9CA3B8;font-size:14px;margin:0 0 18px}
              input{width:100%;box-sizing:border-box;padding:14px;border-radius:10px;border:1px solid #3B3B5C;background:#0F0F1A;color:#fff;font-size:16px}
              button{width:100%;margin-top:12px;padding:14px;border:0;border-radius:10px;background:linear-gradient(90deg,#FB542B,#7C5CFF);color:#fff;font-size:16px;font-weight:700}
            </style></head><body><div class='card'>
            <h2>Kyros Browser</h2>
            <p>Send a link or search privately to your Android TV.</p>
            $banner
            <form method='post' action='/$safeToken'>
              <input name='url' maxlength='2048' placeholder='https://... or search terms' autofocus required />
              <button type='submit'>Open on TV</button>
            </form></div></body></html>
        """.trimIndent()
    }

    companion object {
        private const val SESSION_TTL_MS = 5 * 60 * 1000L
        private const val MAX_BODY_BYTES = 4096
        private const val MAX_REQUESTS_PER_SESSION = 20

        fun generateQrBitmap(content: String, sizePx: Int = 420): Bitmap {
            val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx)
            val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.RGB_565)
            for (x in 0 until sizePx) {
                for (y in 0 until sizePx) {
                    bmp.setPixel(x, y, if (matrix.get(x, y)) Color.BLACK else Color.WHITE)
                }
            }
            return bmp
        }

        fun escapeHtml(raw: String): String = raw
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&#39;")

        fun constantTimeEquals(a: String, b: String): Boolean =
            MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

        fun isAllowedLanIp(ip: String): Boolean {
            if (ip == "127.0.0.1" || ip == "::1" || ip == "0:0:0:0:0:0:0:1") return true
            return ShieldEngine.isLocalHost(ip)
        }

        private fun generateToken(): String {
            val bytes = ByteArray(16) // 128-bit cryptographic token
            SecureRandom().nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }

        private fun getLocalIpv4(): String? {
            return try {
                val interfaces = NetworkInterface.getNetworkInterfaces()
                while (interfaces.hasMoreElements()) {
                    val nif = interfaces.nextElement()
                    if (!nif.isUp || nif.isLoopback) continue
                    val addrs = nif.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val addr = addrs.nextElement()
                        if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                            return addr.hostAddress
                        }
                    }
                }
                null
            } catch (_: Exception) {
                null
            }
        }
    }
}
