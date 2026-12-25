package com.f300.aiptt

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * One persisted conversation turn. [meta] is optional JSON produced by the app (never by the
 * model) for assistant bubbles: R142 stores client-observed turn duration and A2UI presence so the
 * unified simple bubble can still show "用时" and an A2UI badge after history reload.
 */
data class ChatMessage(val role: String, val content: String, val time: Long = 0L, val meta: String = "")

class ConversationStore(
    context: Context,
    prefsName: String = "conversation",
    alias: String = ConversationVault.DEFAULT_ALIAS,
) {
    private val vault = ConversationVault(context, prefsName, alias)

    fun messages(): List<ChatMessage> {
        val raw = vault.load() ?: "[]"
        val array = try {
            JSONArray(raw)
        } catch (_: Throwable) {
            return emptyList()
        }
        return buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val role = item.optString("role")
                val content = item.optString("content")
                if ((role == "user" || role == "assistant") && content.isNotBlank()) {
                    add(ChatMessage(role, content, item.optLong("time", 0L), item.optString("meta", "")))
                }
            }
        }
    }

    fun append(message: ChatMessage) {
        val updated = (messages() + message).takeLast(20)
        val array = JSONArray()
        updated.forEach {
            array.put(JSONObject().put("role", it.role).put("content", it.content).put("time", it.time).put("meta", it.meta))
        }
        vault.save(array.toString())
    }

    fun clear() = vault.clear()

    fun lastReply(): String = messages().lastOrNull { it.role == "assistant" }?.content ?: ""
}
