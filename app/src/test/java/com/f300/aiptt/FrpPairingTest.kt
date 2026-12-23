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

    private val caPem = "-----BEGIN CERTIFICATE-----\n" +
        "MIIBszCCAVugAwIBAgIUQ2hlY2tDZXJ0aWZpY2F0ZTAeFw0yNjEyMjMwMDAwMDBa\n" +
        "-----END CERTIFICATE-----"
    private val agent = BoundFrpAgent("HOME-02", 18102, "agent-home-02", "agent-secret-0123456789")

    @Test
    fun pinnedTlsEmitsCaAndServerNameAndLeavesLegacyConfigUnchanged() {
        val legacy = FrpConfigBuilder.build(FrpClientSettings("frps.example", 7000, "token-1234567890"), listOf(agent))
        assertFalse(legacy.contains("trustedCaFile"))
        assertFalse(legacy.contains("transport.tls.serverName"))
        val settings = FrpClientSettings(
            "frps.example", 7000, "token-1234567890",
            trustedCaPem = caPem, tlsServerName = "frps.example.test",
        )
        val pinned = FrpConfigBuilder.build(settings, listOf(agent), "/data/user/0/com.f300.aiptt/no_backup/frp/frps-ca.pem")
        assertTrue(pinned.contains("transport.tls.enable = true"))
        assertTrue(pinned.contains("transport.tls.trustedCaFile = \"/data/user/0/com.f300.aiptt/no_backup/frp/frps-ca.pem\""))
        assertTrue(pinned.contains("transport.tls.serverName = \"frps.example.test\""))
        assertTrue(pinned.indexOf("transport.tls.trustedCaFile") < pinned.indexOf("loginFailExit"))
        // A serverName without CA is allowed (verify against system roots for that name).
        val named = FrpConfigBuilder.build(
            FrpClientSettings("frps.example", 7000, "token-1234567890", tlsServerName = "frps.example.test"),
            listOf(agent),
        )
        assertTrue(named.contains("transport.tls.serverName = \"frps.example.test\""))
        assertFalse(named.contains("trustedCaFile"))
    }

    @Test
    fun pinnedTlsRejectsMissingPathBadPemBadServerNameAndDisabledTls() {
        val pinned = FrpClientSettings(
            "frps.example", 7000, "token-1234567890", trustedCaPem = caPem, tlsServerName = "frps.example.test",
        )
        assertThrows(IllegalArgumentException::class.java) { FrpConfigBuilder.build(pinned, listOf(agent)) }
        assertThrows(IllegalArgumentException::class.java) {
            FrpConfigBuilder.build(pinned, listOf(agent), "relative/ca.pem")
        }
        assertThrows(IllegalArgumentException::class.java) {
            FrpConfigBuilder.build(pinned, listOf(agent), "/data/user/0/../secret.pem")
        }
        assertThrows(IllegalArgumentException::class.java) {
            FrpConfigBuilder.build(pinned.copy(trustedCaPem = "not a pem"), listOf(agent), "/data/frps-ca.pem")
        }
        assertThrows(IllegalArgumentException::class.java) {
            FrpConfigBuilder.build(pinned.copy(tlsServerName = "https://frps.example.test"), listOf(agent), "/data/frps-ca.pem")
        }
        assertThrows(IllegalArgumentException::class.java) {
            FrpConfigBuilder.build(pinned.copy(tls = false), listOf(agent), "/data/frps-ca.pem")
        }
        // Extra text outside PEM blocks is rejected, and non-PEM content is rejected.
        assertFalse(FrpTlsPin.isValidCaPem("prefix\n$caPem\nsuffix"))
        assertTrue(FrpTlsPin.isValidCaPem(caPem.replace("\n", "\r\n")))
    }

    @Test
    fun inviteCodecRejectsIncompleteOrMalformedPinning() {
        val raw = AgentInviteCodec.encode(invite)
        val pinnedRaw = raw + "&frpTlsCa=" + java.net.URLEncoder.encode(caPem, "UTF-8") + "&frpTlsServerName=frps.example.test"
        val decoded = AgentInviteCodec.decode(pinnedRaw, 1_900_000_000L)
        assertEquals(caPem, decoded.frpTlsCaPem)
        assertEquals("frps.example.test", decoded.frpTlsServerName)
        // CA without serverName, serverName without CA, garbage CA and bad names must all fail closed.
        assertThrows(IllegalArgumentException::class.java) {
            AgentInviteCodec.decode(raw + "&frpTlsCa=" + java.net.URLEncoder.encode(caPem, "UTF-8"), 1_900_000_000L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AgentInviteCodec.decode(raw + "&frpTlsServerName=frps.example.test", 1_900_000_000L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AgentInviteCodec.decode(raw + "&frpTlsCa=not-a-cert&frpTlsServerName=frps.example.test", 1_900_000_000L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AgentInviteCodec.decode(raw + "&frpTlsCa=" + java.net.URLEncoder.encode(caPem, "UTF-8") + "&frpTlsServerName=bad name", 1_900_000_000L)
        }
    }
}
