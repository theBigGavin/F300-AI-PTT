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
    private const val MAX_MESSAGES = 32

    fun parse(content: String): ParsedAgentReply {
        val trimmed = content.trim()
        if (!(trimmed.startsWith("{") && trimmed.endsWith("}"))) return plain(trimmed)
        return try {
            val envelope = JSONObject(trimmed)
            if (envelope.optString("f300") != FORMAT) return plain(trimmed)
            val array = envelope.optJSONArray("messages") ?: return plain(trimmed)
            if (array.length() > MAX_MESSAGES) return plain(trimmed)
            val messages = ArrayList<JSONObject>()
            for (i in 0 until array.length()) array.optJSONObject(i)?.let { messages.add(it) }
            if (messages.isEmpty() || !messages.any { isSupported(it) }) return plain(trimmed)
            // The spoken text of a VoiceReply is bound to the text actually displayed on screen so
            // an agent cannot show one sentence and have the device read a different one aloud.
            // DraftProposal keeps the agent-provided speech (or the deterministic draft fallback).
            val voiceDisplay = displayedVoiceReplyText(messages)
            val explicitSpeech = envelope.optString("speak").takeIf { it.isNotBlank() }
            val speak = if (explicitSpeech != null) voiceDisplay ?: explicitSpeech else fallbackSpeech(messages)
            ParsedAgentReply(speak, "", messages, true)
        } catch (_: Throwable) {
            plain(trimmed)
        }
    }

    /** Applies all supported messages atomically; invalid envelopes leave the store untouched. */
    fun apply(store: A2uiStore, reply: ParsedAgentReply): Boolean {
        if (!reply.structured) return false
        // Apply transactionally against the real store so updateComponents/updateDataModel/
        // deleteSurface can refer to surfaces created by earlier replies. applyAll restores the
        // pre-call snapshot when any message is invalid.
        return store.applyAll(reply.a2uiMessages)
    }

    /** Surface ids created by this reply (used to attach the arrival timestamp to its cards). */
    fun createdSurfaceIds(reply: ParsedAgentReply): List<String> {
        if (!reply.structured) return emptyList()
        val ids = ArrayList<String>()
        for (message in reply.a2uiMessages) {
            val id = message.optJSONObject("createSurface")?.optString("surfaceId").orEmpty()
            if (id.isNotBlank()) ids.add(id)
        }
        return ids
    }

    private fun isSupported(message: JSONObject): Boolean =
        message.has("createSurface") || message.has("updateComponents") ||
            message.has("updateDataModel") || message.has("deleteSurface")

    private fun displayedVoiceReplyText(messages: List<JSONObject>): String? {
        var spoken: String? = null
        for (message in messages) {
            val components = message.optJSONObject("createSurface")?.optJSONArray("components")
                ?: message.optJSONObject("updateComponents")?.optJSONArray("components") ?: continue
            for (i in 0 until components.length()) {
                val c = components.optJSONObject(i) ?: continue
                if (c.optString("component") != "VoiceReply") continue
                val text = c.optString("text").trim()
                if (text.isNotBlank()) spoken = text
            }
        }
        return spoken
    }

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
