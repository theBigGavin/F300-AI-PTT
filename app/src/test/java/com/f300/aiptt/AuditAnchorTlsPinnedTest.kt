package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.Socket
import java.security.KeyFactory
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

/**
 * Real-TLS tests for [AuditAnchorReporter]'s optional CA pinning (`auditAnchorCaPem`, Round 126).
 * The test PKI lives in `app/src/test/resources/audit-tls/` (test-only, no production value):
 *   ca.pem       - test CA that signs server.pem
 *   server.pem   - server certificate for localhost / IP 127.0.0.1
 *   server.key   - PKCS#8 private key for server.pem
 *   other-ca.pem - unrelated CA used to prove wrong pinning fails closed
 */
class AuditAnchorTlsPinnedTest {
    private val caPem = resource("ca.pem")
    private val otherCaPem = resource("other-ca.pem")
    private val serverPem = resource("server.pem")
    private val serverKeyPem = resource("server.key")

    private fun resource(name: String): String =
        javaClass.getResourceAsStream("/audit-tls/$name")?.use { it.readBytes().toString(Charsets.UTF_8) }
            ?: error("missing test resource /audit-tls/$name")

    private val anchorJson = KioskAuditAnchor.exportJson(
        AuditChainVerification(true, "链完整：4 条链式记录；设备 MAC 校验通过（2 条）", 43, 4, 4L, "b".repeat(64), 2, true, 3L),
        1798123456789L,
    )

    @Test
    fun caPolicyAcceptsBlankOrValidPemAndRejectsGarbage() {
        assertNull("blank means system trust store", AuditAnchorReporter.caError(""))
        assertNull(AuditAnchorReporter.caError("  \n "))
        assertNull(AuditAnchorReporter.caError(caPem))
        assertNull("multiple PEM blocks are accepted", AuditAnchorReporter.caError(caPem + "\n" + otherCaPem))
        assertNotNull(AuditAnchorReporter.caError("not a certificate"))
        assertNotNull(AuditAnchorReporter.caError("prefix\n$caPem"))
        assertTrue(AuditAnchorReporter.isActive("https://audit.example.com/a", ""))
        assertTrue(AuditAnchorReporter.isActive("https://audit.example.com/a", caPem))
        assertFalse("invalid CA makes reporting inactive", AuditAnchorReporter.isActive("https://audit.example.com/a", "garbage"))
        assertFalse("URL policy still applies with a valid CA", AuditAnchorReporter.isActive("http://audit.example.com/a", caPem))
    }

    @Test
    fun pinnedCaDeliversAnchorOverTlsWithBearerAndHeaders() {
        val server = TlsEchoServer(serverPem, serverKeyPem)
        try {
            val url = "https://127.0.0.1:${server.port}/audit-anchor"
            assertTrue(
                "pinned CA must trust exactly our test CA and pass hostname check for IP SAN 127.0.0.1",
                AuditAnchorReporter.post(url, anchorJson, "pinned-demo-token", caPem),
            )
            assertTrue("server should have received the request", server.waitForRequest(2_000))
            assertEquals("POST", server.method.get())
            assertTrue(server.contentType.get().contains("application/json"))
            assertEquals("pinned-demo-token", server.authorization.get())
            assertFalse("token must never be written into the anchor body", server.body.get().contains("pinned-demo-token"))
            assertEquals(anchorJson, server.body.get())
            assertEquals("f300-audit-anchor/1", server.anchorHeader.get())
        } finally {
            server.close()
        }
    }

    @Test
    fun unrelatedPinnedCaIsRejectedBeforeAnyAnchorIsSent() {
        val server = TlsEchoServer(serverPem, serverKeyPem)
        try {
            val url = "https://127.0.0.1:${server.port}/audit-anchor"
            assertFalse("a CA that did not sign the server certificate must not validate", AuditAnchorReporter.post(url, anchorJson, "", otherCaPem))
            Thread.sleep(600)
            assertEquals("no HTTP request may reach the server with a wrong pinned CA", 0, server.requestCount.get())
            assertTrue("the TLS handshake should have been rejected", server.handshakeErrors.get() >= 1)
        } finally {
            server.close()
        }
    }

    @Test
    fun selfSignedTestServerIsNotTrustedByDefaultSystemStore() {
        // Proves the positive test is due to the pinned CA, not a permissive JVM trust store.
        val server = TlsEchoServer(serverPem, serverKeyPem)
        try {
            val url = "https://127.0.0.1:${server.port}/audit-anchor"
            assertFalse("without auditAnchorCaPem the system trust store must reject the private test CA", AuditAnchorReporter.post(url, anchorJson))
            Thread.sleep(600)
            assertEquals(0, server.requestCount.get())
            assertTrue(server.handshakeErrors.get() >= 1)
        } finally {
            server.close()
        }
    }

    @Test
    fun invalidPinnedCaNeverOpensAConnection() {
        val server = TlsEchoServer(serverPem, serverKeyPem)
        try {
            val url = "https://127.0.0.1:${server.port}/audit-anchor"
            assertFalse(AuditAnchorReporter.post(url, anchorJson, "", "not-a-cert"))
            Thread.sleep(300)
            assertEquals(0, server.requestCount.get())
            assertEquals(0, server.handshakeErrors.get())
        } finally {
            server.close()
        }
    }

    /** Raw TLS HTTP server on loopback; records one or more POST requests and answers 204. */
    private class TlsEchoServer(serverCertPem: String, serverKeyPem: String) : AutoCloseable {
        private val cert = CertificateFactory.getInstance("X.509").generateCertificate(serverCertPem.byteInputStream()) as X509Certificate
        private val key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(pemBody(serverKeyPem)))
        private val context = SSLContext.getInstance("TLS").apply {
            val keyStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null, null)
                setKeyEntry("server", key, "".toCharArray(), arrayOf(cert))
            }
            val keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keyStore, "".toCharArray()) }.keyManagers
            init(keyManagers, null, null)
        }
        private val socket = (context.serverSocketFactory.createServerSocket(0, 8, InetAddress.getByName("127.0.0.1")) as SSLServerSocket).apply {
            soTimeout = 700
        }
        @Volatile private var running = true
        val port: Int get() = socket.localPort
        val method = AtomicReference<String>("")
        val contentType = AtomicReference<String>("")
        val body = AtomicReference<String>("")
        val anchorHeader = AtomicReference<String>("")
        val authorization = AtomicReference<String>("")
        val requestCount = AtomicInteger(0)
        val handshakeErrors = AtomicInteger(0)
        private val worker = Thread({ acceptLoop() }, "audit-tls-test-server").apply {
            isDaemon = true
            start()
        }

        private fun acceptLoop() {
            while (running) {
                var client: SSLSocket? = null
                try {
                    client = socket.accept() as SSLSocket
                    client.soTimeout = 4_000
                    handle(client)
                } catch (_: SocketTimeoutException) {
                    // idle poll
                } catch (_: Exception) {
                    if (running) handshakeErrors.incrementAndGet()
                } finally {
                    try { client?.close() } catch (_: Exception) {}
                }
            }
        }

        private fun handle(client: SSLSocket) {
            val input = client.inputStream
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
                    "authorization" -> {
                        val raw = value
                        authorization.set(if (raw.startsWith("Bearer ")) raw.removePrefix("Bearer ").trim() else raw)
                    }
                }
            }
            val payload = ByteArray(contentLength)
            var read = 0
            while (read < contentLength) {
                val n = input.read(payload, read, contentLength - read)
                if (n < 0) break
                read += n
            }
            if (requestLine.isNotEmpty()) method.set(requestLine[0])
            body.set(String(payload, 0, read, Charsets.UTF_8))
            requestCount.incrementAndGet()
            val response = "HTTP/1.1 204 No Content\r\nConnection: close\r\nContent-Length: 0\r\n\r\n"
            client.outputStream.write(response.toByteArray(Charsets.US_ASCII))
            client.outputStream.flush()
        }

        fun waitForRequest(timeoutMs: Long): Boolean {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                if (requestCount.get() > 0) return true
                Thread.sleep(30)
            }
            return requestCount.get() > 0
        }

        override fun close() {
            running = false
            try { socket.close() } catch (_: Exception) {}
            worker.interrupt()
        }
    }

    companion object {
        private fun pemBody(pem: String): ByteArray {
            val begin = "-----BEGIN PRIVATE KEY-----"
            val end = "-----END PRIVATE KEY-----"
            val start = pem.indexOf(begin)
            val stop = pem.indexOf(end)
            require(start >= 0 && stop > start) { "not a PKCS#8 private key PEM" }
            val body = pem.substring(start + begin.length, stop).replace(Regex("\\s+"), "")
            return Base64.getDecoder().decode(body)
        }
    }
}
