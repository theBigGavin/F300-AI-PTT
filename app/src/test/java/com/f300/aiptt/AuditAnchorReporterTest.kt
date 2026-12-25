package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicReference

class AuditAnchorReporterTest {
    @Test
    fun urlPolicyAllowsHttpsAndLoopbackHttpOnly() {
        assertNull("blank means reporting disabled", AuditAnchorReporter.urlError(""))
        assertNull(AuditAnchorReporter.urlError("   "))
        assertNull(AuditAnchorReporter.urlError("https://audit.example.com/anchor"))
        assertNull("loopback HTTP is allowed for local tests", AuditAnchorReporter.urlError("http://127.0.0.1:18083/audit-anchor"))
        assertNotNull("plain HTTP to a non-loopback host is rejected", AuditAnchorReporter.urlError("http://audit.example.com/anchor"))
        assertNotNull(AuditAnchorReporter.urlError("ftp://audit.example.com/anchor"))
        assertFalse(AuditAnchorReporter.isEnabled(""))
        assertFalse(AuditAnchorReporter.isEnabled("http://audit.example.com/anchor"))
        assertTrue(AuditAnchorReporter.isEnabled("https://audit.example.com/anchor"))
        assertTrue(AuditAnchorReporter.isEnabled("http://127.0.0.1:18083/audit-anchor"))
    }

    @Test
    fun postDeliversTheAnchorJsonWithExpectedMethodAndContentType() {
        val server = OneShotHttpServer(204)
        try {
            val json = KioskAuditAnchor.exportJson(
                AuditChainVerification(true, "链完整", 43, 4, 4L, "a".repeat(64), 2, true, 3L),
                1798000000000L,
            )
            val url = "http://127.0.0.1:${server.port}/audit-anchor"
            assertTrue("204 should count as success", AuditAnchorReporter.post(url, json, "s3cr3t-demo-token"))
            server.await()
            assertEquals("POST", server.method.get())
            assertTrue(server.contentType.get().contains("application/json"))
            assertEquals("Bearer s3cr3t-demo-token", server.authorization.get())
            assertFalse("token must never be written into the anchor body", server.body.get().contains("s3cr3t-demo-token"))
            assertEquals(json, server.body.get())
            assertTrue(server.body.get().contains("\"schema\": \"f300-audit-anchor/1\""))
            assertTrue(server.body.get().contains("\"exportedAt\": 1798000000000"))
            assertEquals("f300-audit-anchor/1", server.anchorHeader.get())
        } finally {
            server.close()
        }
        val noTokenServer = OneShotHttpServer(204)
        try {
            assertTrue(AuditAnchorReporter.post("http://127.0.0.1:${noTokenServer.port}/audit-anchor", "{}"))
            noTokenServer.await()
            assertEquals("", noTokenServer.authorization.get())
        } finally {
            noTokenServer.close()
        }
    }

    @Test
    fun nonSuccessInvalidPolicyAndUnreachableEndpointsReturnFalse() {
        val server = OneShotHttpServer(500, 500)
        try {
            val url = "http://127.0.0.1:${server.port}/fail"
            assertFalse("HTTP 500 must not be reported as success", AuditAnchorReporter.post(url, "{}"))
            server.await()
            assertEquals("one retry after a 500", 2, server.requestCount.get())
        } finally {
            server.close()
        }
        assertFalse("non-loopback plain HTTP is rejected before any connection", AuditAnchorReporter.post("http://audit.example.com/anchor", "{}"))
        // Port 1 on loopback is not listening: connection refused must be swallowed and return false.
        assertFalse(AuditAnchorReporter.post("http://127.0.0.1:1/audit-anchor", "{}"))
    }

    @Test
    fun retriesOnceOnServerErrorAndSucceedsWhenTheSecondAttemptIs2xx() {
        val server = OneShotHttpServer(500, 204)
        try {
            assertTrue("second attempt is 204, so the retry should report success", AuditAnchorReporter.post("http://127.0.0.1:${server.port}/audit-anchor", "{}"))
            server.await()
            assertEquals(2, server.requestCount.get())
        } finally {
            server.close()
        }
    }

    @Test
    fun retriesTransientStatusesButNotClientErrors() {
        val unauthorized = OneShotHttpServer(401)
        try {
            assertFalse("401 must not be retried", AuditAnchorReporter.post("http://127.0.0.1:${unauthorized.port}/audit-anchor", "{}"))
            unauthorized.await()
            assertEquals(1, unauthorized.requestCount.get())
        } finally {
            unauthorized.close()
        }
        val throttled = OneShotHttpServer(429, 204)
        try {
            assertTrue("429 is transient and may be retried once", AuditAnchorReporter.post("http://127.0.0.1:${throttled.port}/audit-anchor", "{}"))
            throttled.await()
            assertEquals(2, throttled.requestCount.get())
        } finally {
            throttled.close()
        }
    }

    @Test
    fun detailedOutcomeCarriesHttpCodeAttemptsClassAndPinnedFlagForStatusFile() {
        val server = OneShotHttpServer(500, 204)
        try {
            val outcome = AuditAnchorReporter.postDetailed("http://127.0.0.1:${server.port}/audit-anchor", "{}", "tok")
            server.await()
            assertTrue("204 on second attempt is success", outcome.ok)
            assertEquals(204, outcome.httpCode)
            assertEquals("two network attempts were made", 2, outcome.attempts)
            assertFalse(outcome.pinnedCa)
            assertNull(outcome.errorClass)
            assertNull(outcome.errorDetail)
        } finally {
            server.close()
        }
        val unauthorized = OneShotHttpServer(401)
        try {
            val outcome = AuditAnchorReporter.postDetailed("http://127.0.0.1:${unauthorized.port}/audit-anchor", "{}")
            unauthorized.await()
            assertFalse(outcome.ok)
            assertEquals(401, outcome.httpCode)
            assertEquals("HttpStatus", outcome.errorClass)
            assertEquals("HTTP 401", outcome.errorDetail)
            assertEquals("401 is not retried", 1, outcome.attempts)
        } finally {
            unauthorized.close()
        }
        val refused = AuditAnchorReporter.postDetailed("http://127.0.0.1:1/audit-anchor", "{}")
        assertFalse(refused.ok)
        assertNull(refused.httpCode)
        assertEquals("ConnectException", refused.errorClass)
        assertEquals("two failed attempts before giving up", 2, refused.attempts)
        val inactive = AuditAnchorReporter.postDetailed("http://audit.example.com/anchor", "{}")
        assertFalse(inactive.ok)
        assertEquals("InactiveConfiguration", inactive.errorClass)
        assertEquals("no network attempt for inactive configuration", 0, inactive.attempts)
    }

    /** Minimal one-request HTTP server on loopback using only java.net (available in Android unit tests). */
    private class OneShotHttpServer(vararg statusCodes: Int) {
        private val statuses = statusCodes.toList()
        private val socket = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))
        val port: Int get() = socket.localPort
        val method = AtomicReference<String>("")
        val contentType = AtomicReference<String>("")
        val body = AtomicReference<String>("")
        val anchorHeader = AtomicReference<String>("")
        val authorization = AtomicReference<String>("")
        val requestCount = java.util.concurrent.atomic.AtomicInteger(0)
        private val worker = Thread {
            try {
                socket.soTimeout = 8_000
                for (statusCode in statuses) {
                    socket.accept().use { client ->
                    client.soTimeout = 4_000
                    val input = client.getInputStream()
                    val headerBytes = ByteArrayOutputStream()
                    var tail = 0
                    while (tail != 0x0D0A0D0A) {
                        val b = input.read()
                        if (b < 0) break
                        headerBytes.write(b)
                        tail = ((tail shl 8) or b) and 0xFFFFFFFF.toInt()
                    }
                    val headerText = headerBytes.toString("ISO-8859-1")
                    val lines = headerText.split("\r\n")
                    val requestLine = lines.firstOrNull().orEmpty().split(" ")
                    if (requestLine.isNotEmpty()) method.set(requestLine[0])
                    var contentLength = 0
                    for (line in lines.drop(1)) {
                        val colon = line.indexOf(':')
                        if (colon <= 0) continue
                        val name = line.substring(0, colon).trim().lowercase()
                        val value = line.substring(colon + 1).trim()
                        when (name) {
                            "content-length" -> contentLength = value.toIntOrNull() ?: 0
                            "content-type" -> contentType.set(value)
                            "x-f300-audit-anchor" -> anchorHeader.set(value)
                            "authorization" -> authorization.set(value)
                        }
                    }
                    val payload = ByteArray(contentLength)
                    var read = 0
                    while (read < contentLength) {
                        val n = input.read(payload, read, contentLength - read)
                        if (n < 0) break
                        read += n
                    }
                    body.set(String(payload, 0, read, Charsets.UTF_8))
                    requestCount.incrementAndGet()
                    val reason = when (statusCode) {
                        204 -> "No Content"
                        200 -> "OK"
                        401 -> "Unauthorized"
                        429 -> "Too Many Requests"
                        else -> "Internal Server Error"
                    }
                    val response = "HTTP/1.1 $statusCode $reason\r\nConnection: close\r\nContent-Length: 0\r\n\r\n"
                    client.getOutputStream().write(response.toByteArray(Charsets.US_ASCII))
                    client.getOutputStream().flush()
                }
                }
            } catch (_: Exception) {
                // Test assertions will fail if the request never arrived.
            }
        }.apply { isDaemon = true; start() }

        fun await() { worker.join(5_000) }
        fun close() { try { socket.close() } catch (_: Exception) {} }
    }
}
