package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * Compatibility check for an invite URI produced by tools/agent-pairing/issue_invite.py
 * (Python quote_plus encoding, deterministic dummy values, generated with --now 1900000000).
 */
class AgentInviteGeneratorCompatTest {
    private val generated =
        "f300://pair?v=1&agentId=HOME-02&name=%E5%AE%B6%E4%B8%AD%E5%B7%A5%E4%BD%9C%E7%AB%99&serverName=agent-home-02" +
            "&secretKey=0123456789abcdef-secret&bindPort=18102&fingerprint=7F3A+91C2+4D8E+C9E1&expiresAt=1900000900" +
            "&apiBasePath=%2Fv1&frpsAddr=frps.example&frpsPort=7000&frpsToken=frps-login-token-0123456789" +
            "&apiToken=agent-api-token-0123456789abcdef"

    @Test
    fun pythonIssuedInviteDecodesWithPerDeviceApiToken() {
        val invite = AgentInviteCodec.decode(generated, 1_900_000_000L)
        assertEquals("HOME-02", invite.agentId)
        assertEquals("家中工作站", invite.name)
        assertEquals("agent-home-02", invite.serverName)
        assertEquals("0123456789abcdef-secret", invite.secretKey)
        assertEquals(18102, invite.bindPort)
        assertEquals("7F3A 91C2 4D8E C9E1", invite.fingerprint)
        assertEquals(1_900_000_900L, invite.expiresAt)
        assertEquals("/v1", invite.apiBasePath)
        assertEquals("frps.example", invite.frpsAddr)
        assertEquals(7000, invite.frpsPort)
        assertEquals("frps-login-token-0123456789", invite.frpsToken)
        assertEquals("agent-api-token-0123456789abcdef", invite.apiToken)
        assertThrows(IllegalArgumentException::class.java) { AgentInviteCodec.decode(generated, 1_900_000_901L) }
    }
}
