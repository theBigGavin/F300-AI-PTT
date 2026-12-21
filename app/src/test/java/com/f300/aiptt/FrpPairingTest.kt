package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FrpPairingTest {
    private val invite = AgentInvite(
        agentId = "HOME-02",
        name = "家中工作站",
        serverName = "agent-home-02",
        secretKey = "0123456789abcdef-secret",
        bindPort = 18102,
        fingerprint = "7F3A 91C2 4D8E C9E1",
        expiresAt = 2_000_000_000L,
        frpsAddr = "121.9.219.163",
        frpsPort = 50193,
        frpsToken = "frps-login-token-0123456789",
        apiToken = "agent-api-token-0123456789abcdef",
    )

    @Test
    fun qrInviteRoundTripsUnicodeAndRejectsExpiredOrInvalid() {
        val raw = AgentInviteCodec.encode(invite)
        assertTrue(raw.startsWith("f300://pair?"))
        assertEquals(invite, AgentInviteCodec.decode(raw, 1_900_000_000L))
        val decoded = AgentInviteCodec.decode(raw, 1_900_000_000L)
        assertEquals("121.9.219.163", decoded.frpSettings().serverAddr)
        assertEquals(18102, decoded.boundAgent().bindPort)
        assertEquals("agent-api-token-0123456789abcdef", decoded.apiToken)
        assertTrue(FrpConfigBuilder.build(decoded.frpSettings(), listOf(decoded.boundAgent())).contains("serverName = \"agent-home-02\""))
        assertThrows(IllegalArgumentException::class.java) { AgentInviteCodec.decode(raw, 2_000_000_001L) }
        assertThrows(IllegalArgumentException::class.java) { AgentInviteCodec.decode("https://evil", 1L) }
        assertThrows(IllegalArgumentException::class.java) {
            AgentInviteCodec.decode(raw.replace("secretKey=0123456789abcdef-secret", "secretKey=short"), 1_900_000_000L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AgentInviteCodec.decode(raw.replace("apiToken=agent-api-token-0123456789abcdef", "apiToken=short"), 1_900_000_000L)
        }
    }

    @Test
    fun configIsVisitorOnlyAndKeepsSecretsOutOfNames() {
        val config = FrpConfigBuilder.build(
            FrpClientSettings("121.9.219.163", 50193, "server-token"),
            listOf(BoundFrpAgent("HOME-02", 18102, "agent-home-02", "agent-secret-0123456789")),
        )
        assertTrue(config.contains("type = \"stcp\""))
        assertTrue(config.contains("bindAddr = \"127.0.0.1\""))
        assertTrue(config.contains("bindPort = 18102"))
        assertTrue(config.contains("serverName = \"agent-home-02\""))
        assertTrue(config.contains("name = \"f300-HOME-02\""))
        assertTrue(config.contains("transport.tls.enable = true"))
        assertFalse(config.contains("[[proxies]]"))
        assertFalse(config.contains("localPort"))
    }

    @Test
    fun duplicatePortsAndNamesAreRejected() {
        val settings = FrpClientSettings("frps.example", 7000, "token-1234567890")
        assertThrows(IllegalArgumentException::class.java) {
            FrpConfigBuilder.build(settings, listOf(
                BoundFrpAgent("A", 18102, "agent-a", "secret-0123456789"),
                BoundFrpAgent("B", 18102, "agent-b", "secret-0123456789"),
            ))
        }
        assertThrows(IllegalArgumentException::class.java) {
            FrpConfigBuilder.build(settings, listOf(
                BoundFrpAgent("A", 18102, "agent-a", "secret-0123456789"),
                BoundFrpAgent("B", 18103, "agent-a", "secret-0123456789"),
            ))
        }
    }

    @Test
    fun frpLogsRedactTokensAndSecrets() {
        assertEquals("auth.token = [redacted]", EmbeddedFrp.redact("auth.token = super-secret"))
        assertEquals("secretKey = [redacted]", EmbeddedFrp.redact("secretKey = abcdef0123456789"))
        assertTrue(EmbeddedFrp.redact("login to server success").contains("login to server success"))
    }
}
