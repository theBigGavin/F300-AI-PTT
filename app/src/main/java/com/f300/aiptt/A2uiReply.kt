package com.f300.aiptt

import org.json.JSONArray
import org.json.JSONObject

/**
 * Wire format spoken by ShengTan Agents inside the normal OpenAI-compatible message.content:
 * plain text remains supported; a JSON envelope may carry A2UI messages plus TTS text.
 *
 * {"f300":"a2ui/1","speak":"本机测试回复…","messages":[{"version":"1.0","createSurface":{…}}]}
 */
internal data class ParsedAgentReply(
    val speechText: String,
    val plainText: String,
    val a2uiMessages: List<JSONObject>,
    val structured: Boolean,
)

internal object A2uiReplyParser {
    private const val FORMAT = "a2ui/1"

    fun parse(content: String): ParsedAgentReply {
        val trimmed = content.trim()
        if (!(trimmed.startsWith("{") && trimmed.endsWith("}"))) return plain(trimmed)
        return try {
            val envelope = JSONObject(trimmed)
            if (envelope.optString("f300") != FORMAT) return plain(trimmed)
            val array = envelope.optJSONArray("messages") ?: return plain(trimmed)
            val messages = ArrayList<JSONObject>()
            for (i in 0 until array.length()) array.optJSONObject(i)?.let { messages.add(it) }
            if (messages.isEmpty() || !messages.any { isSupported(it) }) return plain(trimmed)
            val speak = envelope.optString("speak").takeIf { it.isNotBlank() } ?: fallbackSpeech(messages)
            ParsedAgentReply(speak, "", messages, true)
        } catch (_: Throwable) {
            plain(trimmed)
        }
    }

    /** Applies all supported messages atomically; invalid envelopes leave the store untouched. */
    fun apply(store: A2uiStore, reply: ParsedAgentReply): Boolean {
        if (!reply.structured) return false
        val probe = A2uiStore()
        for (message in reply.a2uiMessages) if (!probe.apply(message)) return false
        for (message in reply.a2uiMessages) store.apply(message)
        return true
    }

    private fun isSupported(message: JSONObject): Boolean =
        message.has("createSurface") || message.has("updateComponents") ||
            message.has("updateDataModel") || message.has("deleteSurface")

    /** Prefer agent-provided `speak`; otherwise read VoiceReply/DraftProposal text for local TTS. */
    private fun fallbackSpeech(messages: List<JSONObject>): String {
        val parts = ArrayList<String>()
        for (message in messages) {
            val components = message.optJSONObject("createSurface")?.optJSONArray("components")
                ?: message.optJSONObject("updateComponents")?.optJSONArray("components") ?: continue
            for (i in 0 until components.length()) {
                val c = components.optJSONObject(i) ?: continue
                if (c.optString("component") in setOf("VoiceReply", "DraftProposal")) {
                    val text = c.optString("text").takeIf { it.isNotBlank() } ?: continue
                    if (c.optString("component") == "DraftProposal") parts.add("我拟好了一段草稿：$text")
                    else parts.add(text)
                }
            }
        }
        return parts.joinToString(" ")
    }

    private fun plain(text: String) = ParsedAgentReply(text, text, emptyList(), false)

    fun encode(speak: String, messages: List<JSONObject>): String = JSONObject()
        .put("f300", FORMAT)
        .put("speak", speak)
        .put("messages", JSONArray(messages))
        .toString()
}
