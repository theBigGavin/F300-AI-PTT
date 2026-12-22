package com.f300.aiptt

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class ChatMessage(val role: String, val content: String, val time: Long = 0L)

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
                    add(ChatMessage(role, content, item.optLong("time", 0L)))
                }
            }
        }
    }

    fun append(message: ChatMessage) {
        val updated = (messages() + message).takeLast(20)
        val array = JSONArray()
        updated.forEach {
            array.put(JSONObject().put("role", it.role).put("content", it.content).put("time", it.time))
        }
        vault.save(array.toString())
    }

    fun clear() = vault.clear()

    fun lastReply(): String = messages().lastOrNull { it.role == "assistant" }?.content ?: ""
}
