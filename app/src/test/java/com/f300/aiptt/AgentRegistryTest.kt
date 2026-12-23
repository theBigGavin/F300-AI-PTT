package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentRegistryTest {
    private fun invite(id: String, port: Int) = AgentInvite(
        id, "Agent $id", "agent-$id", "secret-$id-0123456789", port, "7F3A 91C2", 2_000_000_000L,
        frpsAddr = "frps.example", frpsPort = 50193, frpsToken = "frps-token-12345678",
        apiToken = "agent-api-token-$id-0123456789",
    )
    @Test
    fun bindSelectSwitchAndUnbindFallback() {
        val r = AgentRegistry()
        assertTrue(r.isEmpty()); assertNull(r.current())
        r.bind(invite("home", 18102)); r.bind(invite("cloud", 18103))
        assertEquals("home", r.current()!!.agentId)
        assertTrue(r.select("cloud")); assertEquals("cloud", r.current()!!.agentId)
        assertFalse(r.select("missing"))
        assertEquals("http://127.0.0.1:18103/v1", r.current()!!.apiBaseUrl)
        assertEquals(listOf("home", "cloud"), r.visitors().map { it.agentId })
        assertTrue(r.unbind("cloud")); assertEquals("home", r.current()!!.agentId)
        assertFalse(r.unbind("cloud")); assertEquals(1, r.list().size)
    }
    @Test
    fun rebindReplacesSameAgentWithoutChangingCurrent() {
        val r = AgentRegistry(); r.bind(invite("home", 18102)); r.bind(invite("cloud", 18103))
        val changed = invite("home", 18122).copy(name = "新名字")
        r.bind(changed); assertEquals("home", r.current()!!.agentId); assertEquals(2, r.list().size)
        assertEquals("新名字", r.get("home")!!.name); assertEquals(18122, r.get("home")!!.bindPort)
    }
    @Test
    fun jsonRoundTripAndMalformedStateAreSafe() {
        val r = AgentRegistry(); r.bind(invite("home", 18102)); r.bind(invite("cloud", 18103)); r.select("cloud")
        val restored = AgentRegistry.fromJson(r.toJson())
        assertEquals(listOf("home", "cloud"), restored.list().map { it.agentId })
        assertEquals("cloud", restored.current()!!.agentId)
        assertEquals(r.get("home"), restored.get("home"))
        assertTrue(AgentRegistry.fromJson("not json").isEmpty())
        assertTrue(AgentRegistry.fromJson(null).isEmpty())
    }

    @Test
    fun renameChangesOnlyDisplayNameAndRejectsBlank() {
        val r = AgentRegistry(); r.bind(invite("home", 18102))
        assertTrue(r.rename("home", "  书房工作站  "))
        assertEquals("书房工作站", r.current()!!.name)
        assertEquals("home", r.current()!!.agentId)
        assertFalse(r.rename("home", "   "))
        assertFalse(r.rename("missing", "名字"))
        assertEquals("书房工作站", r.current()!!.name)
    }

    @Test
    fun tlsPinMetadataRoundTripsAndCorruptStoredPinIsDroppedSafely() {
        val ca = "-----BEGIN CERTIFICATE-----\n" +
            "MIIBszCCAVugAwIBAgIUQ2hlY2tDZXJ0aWZpY2F0ZTAeFw0yNjEyMjMwMDAwMDBa\n" +
            "-----END CERTIFICATE-----"
        val r = AgentRegistry()
        r.bind(invite("home", 18102).copy(frpTlsCaPem = ca, frpTlsServerName = "frps.example.test"))
        val restored = AgentRegistry.fromJson(r.toJson()).get("home")!!
        assertEquals(ca, restored.frpTlsCaPem)
        assertEquals("frps.example.test", restored.frpTlsServerName)
        assertEquals(ca, restored.frpSettings().trustedCaPem)
        assertEquals("frps.example.test", restored.frpSettings().tlsServerName)
        // Corrupted CA in the stored vault: keep the Agent but fail closed (no pinning emitted).
        val broken = AgentRegistry.fromJson(r.toJson().replace("BEGIN CERTIFICATE", "BEGIN GARBAGE")).get("home")!!
        assertEquals("", broken.frpTlsCaPem)
        assertEquals("", broken.frpTlsServerName)
        // Legacy stored JSON without pin keys loads with pinning disabled.
        val legacy = AgentRegistry()
        legacy.bind(invite("home", 18102))
        val legacyRestored = AgentRegistry.fromJson(legacy.toJson()).get("home")!!
        assertEquals("", legacyRestored.frpTlsCaPem)
        assertEquals("", legacyRestored.frpTlsServerName)
        assertFalse(legacy.toJson().contains("BEGIN CERTIFICATE"))
    }
}
