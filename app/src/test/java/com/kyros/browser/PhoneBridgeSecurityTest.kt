package com.kyros.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicReference

class PhoneBridgeSecurityTest {

    @Test
    fun validatesPrivateLanIpsAndBlocksPublicIps() {
        assertTrue(PhoneBridgeServer.isAllowedLanIp("127.0.0.1"))
        assertTrue(PhoneBridgeServer.isAllowedLanIp("192.168.1.25"))
        assertTrue(PhoneBridgeServer.isAllowedLanIp("10.0.0.14"))
        assertTrue(PhoneBridgeServer.isAllowedLanIp("172.16.5.2"))
        assertFalse(PhoneBridgeServer.isAllowedLanIp("8.8.8.8"))
        assertFalse(PhoneBridgeServer.isAllowedLanIp("203.0.113.10"))
    }

    @Test
    fun escapesHtmlPreventingXss() {
        val evil = "<script>alert('xss')</script>&\"test\""
        val escaped = PhoneBridgeServer.escapeHtml(evil)
        assertFalse(escaped.contains("<script>"))
        assertTrue(escaped.contains("&lt;script&gt;"))
        assertTrue(escaped.contains("&quot;test&quot;"))
        assertTrue(escaped.contains("&#39;xss&#39;"))
    }

    @Test
    fun constantTimeTokenCheckMatchesAccurately() {
        assertTrue(PhoneBridgeServer.constantTimeEquals("abcdef123456", "abcdef123456"))
        assertFalse(PhoneBridgeServer.constantTimeEquals("abcdef123456", "abcdef123457"))
        assertFalse(PhoneBridgeServer.constantTimeEquals("short", "longer-token"))
    }

    @Test
    fun liveServerEnforcesTokenHeadersAndRejectsUnsafeSchemes() {
        val received = AtomicReference<String?>(null)
        val server = PhoneBridgeServer { received.set(it) }
        val baseUrl = server.start(bindHost = "127.0.0.1", portOverride = 0)
        assertTrue(baseUrl != null)

        try {
            val port = URL(baseUrl).port

            // 1. Wrong token returns 404
            val badConn = (URL("http://127.0.0.1:$port/wrongtoken").openConnection() as HttpURLConnection)
            assertEquals(404, badConn.responseCode)
            badConn.disconnect()

            // 2. Valid GET returns 200 with strict security headers
            val getConn = (URL(baseUrl).openConnection() as HttpURLConnection)
            assertEquals(200, getConn.responseCode)
            assertEquals("DENY", getConn.getHeaderField("X-Frame-Options"))
            assertEquals("nosniff", getConn.getHeaderField("X-Content-Type-Options"))
            assertEquals("no-store", getConn.getHeaderField("Cache-Control"))
            assertTrue(getConn.getHeaderField("Content-Security-Policy").contains("default-src 'none'"))
            val html = getConn.inputStream.bufferedReader().use { it.readText() }
            assertTrue(html.contains("Kyros Browser"))
            getConn.disconnect()

            // 3. Malicious javascript: POST is blocked with 400
            val evilPost = (URL(baseUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
            }
            val evilPayload = "url=javascript%3Aalert(1)".toByteArray(Charsets.UTF_8)
            evilPost.outputStream.use { it.write(evilPayload) }
            assertEquals(400, evilPost.responseCode)
            assertEquals(null, received.get())
            evilPost.disconnect()

            // 4. Legit HTTPS URL POST succeeds
            val goodPost = (URL(baseUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
            }
            val goodPayload = "url=https%3A%2F%2Fen.wikipedia.org".toByteArray(Charsets.UTF_8)
            goodPost.outputStream.use { it.write(goodPayload) }
            assertEquals(200, goodPost.responseCode)
            assertEquals("https://en.wikipedia.org", received.get())
            goodPost.disconnect()
        } finally {
            server.stop()
        }
    }
}
