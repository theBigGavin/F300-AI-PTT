package com.f300.aiptt

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class ChatMessage(val role: String, val content: String)

class ConversationStore(context: Context) {
    private val preferences = context.getSharedPreferences("conversation", Context.MODE_PRIVATE)

    fun messages(): List<ChatMessage> {
        val raw = preferences.getString("messages", "[]") ?: "[]"
        val array = JSONArray(raw)
        return buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val role = item.optString("role")
                val content = item.optString("content")
                if ((role == "user" || role == "assistant") && content.isNotBlank()) {
                    add(ChatMessage(role, content))
                }
            }
        }
    }

    fun append(message: ChatMessage) {
        val updated = (messages() + message).takeLast(20)
        val array = JSONArray()
        updated.forEach {
            array.put(JSONObject().put("role", it.role).put("content", it.content))
        }
        preferences.edit().putString("messages", array.toString()).apply()
    }

    fun clear() = preferences.edit().remove("messages").apply()

    fun lastReply(): String = messages().lastOrNull { it.role == "assistant" }?.content ?: ""
}
