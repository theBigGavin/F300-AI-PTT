package com.f300.aiptt

import org.json.JSONArray
import org.json.JSONObject

/** R189: pure projection of official DSH session/follow frames relayed by the bridge. */
internal data class DshOfficialRecord(val seq: Long, val type: String, val time: Long, val data: JSONObject)
internal data class DshOfficialVisibleTurn(val seq: Long, val time: Long, val role: String, val text: String)
internal data class DshOfficialSnapshot(val headerId: String, val cursor: Long, val hasMore: Boolean, val records: List<DshOfficialRecord>, val projections: JSONObject, val assistantStream: JSONObject)
internal data class DshOfficialDelta(val frameType: String, val record: DshOfficialRecord?, val raw: JSONObject)

internal object DshOfficialProtocol {
    private fun obj(value: Any?): JSONObject? = value as? JSONObject
    private fun record(value: JSONObject?): DshOfficialRecord? {
        if (value == null) return null
        val event = obj(value.opt("event")) ?: return null
        val type = event.optString("type")
        val seq = event.optLong("seq", -1L)
        if (type.isBlank() || seq < 0L) return null
        return DshOfficialRecord(seq, type, event.optLong("time", 0L), obj(event.opt("data")) ?: JSONObject())
    }

    /** Parse one NDJSON line emitted by /shengtan/official/events without interpreting content. */
    fun parseRelayLine(line: String): Pair<DshOfficialSnapshot?, DshOfficialDelta?>? {
        val root = try { JSONObject(line) } catch (_: Throwable) { return null }
        if (root.optString("official") != "session/follow") return null
        if (root.has("error")) return null
        val frame = obj(root.opt("frame")) ?: return null
        return when (frame.optString("type")) {
            "snapshot" -> {
                val list = ArrayList<DshOfficialRecord>()
                val arr = frame.optJSONArray("records") ?: JSONArray()
                for (i in 0 until arr.length()) record(obj(arr.opt(i)))?.let { list.add(it) }
                val snap = DshOfficialSnapshot(
                    obj(frame.opt("header"))?.optString("id").orEmpty(), frame.optLong("cursor", -1L), frame.optBoolean("hasMore", false),
                    list, obj(frame.opt("projections")) ?: JSONObject(), obj(frame.opt("assistantStream")) ?: JSONObject(),
                )
                snap to null
            }
            "event" -> null to DshOfficialDelta("event", record(frame), frame)
            "assistant-stream" -> null to DshOfficialDelta("assistant-stream", null, frame)
            else -> null to DshOfficialDelta("unknown", null, frame)
        }
    }

    private fun texts(content: JSONArray?): String {
        if (content == null) return ""
        val out = StringBuilder()
        for (i in 0 until content.length()) {
            val block = obj(content.opt(i)) ?: continue
            if (block.optString("type") == "text") out.append(block.optString("text"))
        }
        return out.toString()
    }

    /**
     * Only user/assistant text for voice display. System prompts, reasoning, tool calls/results,
     * attempts and UI-only projections intentionally never enter this projection.
     */
    fun visible(records: List<DshOfficialRecord>): List<DshOfficialVisibleTurn> = records.mapNotNull { r ->
        when (r.type) {
            // Human/desktop/voice inputs are source.kind=="user". Goal-round injections and
            // time-context wrappers also use role user but are host plumbing, never chat bubbles.
            "user/message" -> obj(r.data.opt("source"))?.takeIf { it.optString("kind") == "user" }?.let { texts(r.data.optJSONArray("content")).takeIf { text -> text.isNotBlank() }?.let { text -> DshOfficialVisibleTurn(r.seq, r.time, "user", text) } }
            "assistant/message" -> {
                val message = obj(r.data.opt("message"))
                texts(message?.optJSONArray("content")).takeIf { it.isNotBlank() && message?.optString("role") == "assistant" }?.let { DshOfficialVisibleTurn(r.seq, r.time, "assistant", it) }
            }
            else -> null
        }
    }
}
