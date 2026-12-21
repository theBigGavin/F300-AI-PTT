package com.f300.aiptt

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Verifies AndroidKeyStore AES-GCM vault round-trip and legacy plaintext migration. */
@RunWith(AndroidJUnit4::class)
class AgentVaultInstrumentedTest {
    @Test
    fun keystoreVaultEncryptsMigratesAndRoundTripsWithoutPlaintextSecrets() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val prefsName = "agents_vault_test"
        val vault = AgentVault(target, prefsName, "f300_agent_vault_test_v1")
        vault.wipeForTest()
        try {
            val registry = AgentRegistry()
            registry.bind(AgentInvite(
                agentId = "VAULT-TEST",
                name = "加密保险库测试",
                serverName = "agent-vault-test",
                secretKey = "stcp-secret-0123456789abcdef-0123456789",
                bindPort = 18199,
                fingerprint = "7F3A 91C2 4D8E C9E1",
                expiresAt = 4_000_000_000L,
                frpsAddr = "frps.example",
                frpsPort = 7000,
                frpsToken = "frps-secret-token-0123456789",
                apiToken = "api-secret-token-0123456789abcdef",
            ))
            vault.save(registry)
            val prefs = target.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            val ciphertext = prefs.getString(AgentVault.KEY_ENC, null)
            assertNotNull("encrypted vault entry missing", ciphertext)
            assertNull("legacy plaintext entry must not be written", prefs.getString(AgentVault.KEY_LEGACY, null))
            assertFalse("ciphertext must not contain frps token", ciphertext!!.contains("frps-secret-token"))
            assertFalse("ciphertext must not contain apiToken", ciphertext.contains("api-secret-token"))
            assertFalse("ciphertext must not contain stcp secret", ciphertext.contains("stcp-secret-0123456789"))
            assertTrue("ciphertext should be opaque base64", ciphertext.length > 80)

            val loaded = vault.load().get("VAULT-TEST")
            assertNotNull(loaded)
            assertEquals("frps-secret-token-0123456789", loaded!!.frpsToken)
            assertEquals("api-secret-token-0123456789abcdef", loaded.apiToken)
            assertEquals("stcp-secret-0123456789abcdef-0123456789", loaded.secretKey)
            assertEquals("加密保险库测试", loaded.name)

            // Simulate an old build that left a plaintext state_json in SharedPreferences.
            prefs.edit().remove(AgentVault.KEY_ENC).putString(AgentVault.KEY_LEGACY, registry.toJson()).commit()
            val migrated = vault.load().get("VAULT-TEST")
            assertEquals("frps-secret-token-0123456789", migrated!!.frpsToken)
            assertEquals("api-secret-token-0123456789abcdef", migrated.apiToken)
            assertNotNull("migration must create encrypted entry", prefs.getString(AgentVault.KEY_ENC, null))
            assertNull("migration must remove plaintext entry", prefs.getString(AgentVault.KEY_LEGACY, null))
            assertFalse(prefs.getString(AgentVault.KEY_ENC, null)!!.contains("frps-secret-token"))
        } finally {
            vault.wipeForTest()
        }
    }
}
