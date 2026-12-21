package com.f300.aiptt

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket

class AgentHealthProbeTest {
    @Test
    fun healthyBodyRequiresOkStatusAndNonEmptyVersion() {
        assertTrue(AgentHealthProbe.isHealthy(200, "{\"status\":\"ok\",\"version\":\"1.2.0\",\"uptime\":12}"))
        assertTrue(AgentHealthProbe.isHealthy(200, "{ \"status\" : \"ok\", \"version\" : \"1.2.0\" }"))
        assertFalse("non-200", AgentHealthProbe.isHealthy(503, "{\"status\":\"ok\",\"version\":\"1.2.0\"}"))
        assertFalse("degraded status", AgentHealthProbe.isHealthy(200, "{\"status\":\"degraded\",\"version\":\"1.2.0\"}"))
        assertFalse("missing version", AgentHealthProbe.isHealthy(200, "{\"status\":\"ok\"}"))
        assertFalse("empty version", AgentHealthProbe.isHealthy(200, "{\"status\":\"ok\",\"version\":\"\"}"))
        assertFalse("not json", AgentHealthProbe.isHealthy(200, "OK"))
        assertFalse("empty body", AgentHealthProbe.isHealthy(200, ""))
    }

    @Test
    fun checkReadsRealLoopbackHttpHealthAndRejectsErrors() {
        withOneShotServer(200, "{\"status\":\"ok\",\"version\":\"1.2.0\"}") { port ->
            assertTrue("healthy loopback", AgentHealthProbe.check(port, 1_500))
        }
        withOneShotServer(503, "{\"status\":\"down\",\"version\":\"1.2.0\"}") { port ->
            assertFalse("503 is unhealthy", AgentHealthProbe.check(port, 1_500))
        }
        withOneShotServer(200, "{\"status\":\"degraded\",\"version\":\"1.2.0\"}") { port ->
            assertFalse("degraded is unhealthy", AgentHealthProbe.check(port, 1_500))
        }
    }

    @Test
    fun closedOrInvalidPortIsUnhealthy() {
        assertFalse(AgentHealthProbe.check(0, 300))
        assertFalse(AgentHealthProbe.check(65536, 300))
        assertFalse(AgentHealthProbe.check(-1, 300))
        val closed = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val port = closed.localPort
        closed.close()
        assertFalse("port closed", AgentHealthProbe.check(port, 400))
    }

    /** Minimal one-request HTTP/1.1 responder; avoids JDK-only com.sun.net.httpserver on Android. */
    private fun withOneShotServer(code: Int, body: String, block: (Int) -> Unit) {
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val worker = Thread({
            try {
                server.accept().use { socket ->
                    socket.soTimeout = 2_000
                    val reader = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                    }
                    val bytes = body.toByteArray(Charsets.UTF_8)
                    val head = "HTTP/1.1 $code ${if (code == 200) "OK" else "ERR"}\r\n" +
                        "Content-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                    val out = socket.getOutputStream()
                    out.write(head.toByteArray(Charsets.US_ASCII))
                    out.write(bytes)
                    out.flush()
                }
            } catch (_: Throwable) {
            }
        }, "r45-one-shot-http").apply { isDaemon = true; start() }
        try {
            block(server.localPort)
        } finally {
            server.close()
            worker.join(1_000)
        }
    }
}
