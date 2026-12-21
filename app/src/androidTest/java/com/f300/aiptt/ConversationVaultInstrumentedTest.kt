package com.f300.aiptt

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** AndroidKeyStore AES-GCM conversation history round-trip, legacy migration and clear. */
@RunWith(AndroidJUnit4::class)
class ConversationVaultInstrumentedTest {
    @Test
    fun conversationHistoryIsEncryptedMigratedAndClearedWithoutPlaintext() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val prefsName = "conversation_vault_test"
        val alias = "f300_conversation_vault_test_v1"
        val vault = ConversationVault(target, prefsName, alias)
        vault.wipeForTest()
        try {
            val store = ConversationStore(target, prefsName, alias)
            val privateQuestion = "私密测试问题：明天会议改到几点？"
            val privateReply = "私密测试回答：建议改到上午十点，王经理。"
            store.append(ChatMessage("user", privateQuestion))
            store.append(ChatMessage("assistant", privateReply))
            assertEquals(listOf(ChatMessage("user", privateQuestion), ChatMessage("assistant", privateReply)), store.messages())

            val prefs = target.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            val ciphertext = prefs.getString("messages_enc", null)
            assertNotNull("encrypted conversation entry missing", ciphertext)
            assertNull("legacy plaintext entry must not be written", prefs.getString("messages", null))
            assertFalse("ciphertext must not contain user text", ciphertext!!.contains("私密测试问题"))
            assertFalse("ciphertext must not contain assistant text", ciphertext.contains("建议改到上午十点"))
            assertTrue("ciphertext should be opaque base64", ciphertext.length > 80)

            // Old build left plaintext `messages`; first read must encrypt and remove it.
            val legacy = JSONArray()
                .put(JSONObject().put("role", "user").put("content", privateQuestion))
                .put(JSONObject().put("role", "assistant").put("content", privateReply))
            prefs.edit().remove("messages_enc").putString("messages", legacy.toString()).commit()
            val migrated = store.messages()
            assertEquals(listOf(ChatMessage("user", privateQuestion), ChatMessage("assistant", privateReply)), migrated)
            assertNotNull("migration must create encrypted entry", prefs.getString("messages_enc", null))
            assertNull("migration must remove plaintext entry", prefs.getString("messages", null))
            assertFalse(prefs.getString("messages_enc", null)!!.contains("私密测试问题"))

            store.clear()
            assertNull(prefs.getString("messages_enc", null))
            assertNull(prefs.getString("messages", null))
            assertTrue(store.messages().isEmpty())
        } finally {
            vault.wipeForTest()
        }
    }
}
