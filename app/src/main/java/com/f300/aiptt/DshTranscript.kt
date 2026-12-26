package com.f300.aiptt

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** R165: one sanitized text message returned by the read-only DSH host transcript endpoint. */
internal data class HostTranscriptMessage(val role: String, val text: String, val time: Long)

internal data class HostTranscript(
    val ok: Boolean,
    val sessionId: String = "",
    val title: String = "",
    val messages: List<HostTranscriptMessage> = emptyList(),
    val truncated: Boolean = false,
    val total: Int = 0,
    val returned: Int = 0,
    val start: Int = 0,
    val end: Int = 0,
    val hasOlder: Boolean = false,
    val hasNewer: Boolean = false,
    val filter: String = "all",
    val errorCode: String = "",
    val errorMessage: String = "",
)

internal object HostTranscriptJson {
    private fun clean(value: String?): String = value.orEmpty().trim()
    private fun shortId(id: String): String = if (id.length <= 12) id else id.take(8) + "…"

    fun parse(text: String): HostTranscript = try {
        val root = JSONObject(text)
        if (root.optString("status") != "ok") {
            val error = root.optJSONObject("error")
            HostTranscript(
                ok = false,
                errorCode = clean(error?.optString("code")),
                errorMessage = clean(error?.optString("message")).ifEmpty { "DSH 未返回原因。" },
            )
        } else {
            val sid = clean(root.optString("sessionId"))
            val list = mutableListOf<HostTranscriptMessage>()
            val array: JSONArray = root.optJSONArray("messages") ?: JSONArray()
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val role = clean(item.optString("role"))
                val body = item.optString("text")
                if ((role != "user" && role != "assistant") || body.isEmpty()) continue
                list.add(HostTranscriptMessage(role, body, item.optLong("time", 0L).coerceAtLeast(0L)))
            }
            val returned = list.size
            val total = root.optInt("total", returned).coerceAtLeast(returned)
            val start = root.optInt("start", (total - returned).coerceAtLeast(0)).coerceIn(0, total)
            val end = root.optInt("end", start + returned).coerceIn(start, total)
            HostTranscript(
                ok = true,
                sessionId = sid,
                title = clean(root.optString("title")).ifEmpty { "会话 ${shortId(sid)}" },
                messages = list,
                truncated = root.optBoolean("truncated", total > returned),
                total = total,
                returned = returned,
                start = start,
                end = end,
                hasOlder = root.optBoolean("hasOlder", start > 0),
                hasNewer = root.optBoolean("hasNewer", end < total),
                filter = clean(root.optString("filter")).takeIf { it == "user" || it == "assistant" } ?: "all",
            )
        }
    } catch (_: Throwable) {
        HostTranscript(ok = false, errorCode = "bad_response", errorMessage = "DSH 会话记录响应无法解析。")
    }

    fun errorResponse(text: String, fallbackCode: String, fallbackMessage: String): HostTranscript = try {
        val root = JSONObject(text)
        val error = root.optJSONObject("error")
        val code = clean(error?.optString("code"))
        val message = clean(error?.optString("message"))
        HostTranscript(
            ok = false,
            errorCode = code.ifBlank { fallbackCode },
            errorMessage = message.ifBlank { fallbackMessage },
        )
    } catch (_: Throwable) {
        HostTranscript(ok = false, errorCode = fallbackCode, errorMessage = fallbackMessage)
    }
}

internal object HostTranscriptFormat {
    private val dateFormat = ThreadLocal.withInitial { SimpleDateFormat("MM-dd HH:mm", Locale.US) }
    private const val MIN_EPOCH_MS = 946_684_800_000L // 2000-01-01
    private const val MAX_EPOCH_MS = 4_102_444_800_000L // 2100-01-01

    fun roleLabel(role: String): String = when (role) {
        "user" -> "你 · 主机消息"
        "assistant" -> "DSH · 回复"
        else -> "会话消息"
    }

    /** R171: wording for the explicit per-message copy acknowledgement; never includes body text. */
    fun copyConfirmation(message: HostTranscriptMessage): String {
        val who = if (message.role == "assistant") "DSH 回复" else "你的主机消息"
        return "已复制${who}正文（${message.text.length} 字符）到剪贴板"
    }

    fun filterLabel(filter: String): String = when (filter) {
        "user" -> "只看你 · 用户消息"
        "assistant" -> "只看 DSH 回复"
        else -> "全部消息"
    }

    /** DSH events use epoch millis; small fixture values may be seconds. Unknown/out-of-range omits time. */
    fun timestamp(time: Long): String {
        if (time <= 0L) return ""
        val epochMs = if (time < 100_000_000_000L) time * 1000L else time
        if (epochMs !in MIN_EPOCH_MS until MAX_EPOCH_MS) return ""
        return dateFormat.get()?.format(Date(epochMs)).orEmpty()
    }

    fun summary(transcript: HostTranscript): String {
        val base = if (transcript.truncated || transcript.total > transcript.returned) {
            val omitted = (transcript.total - transcript.returned).coerceAtLeast(0)
            "只读 · 已加载最近 ${transcript.returned} 条，共 ${transcript.total} 条 · 更早的 ${if (transcript.start > 0) transcript.start else omitted} 条未加载"
        } else {
            "只读 · 共 ${transcript.returned} 条文字消息 · 已加载全部"
        }
        return base
    }

    fun footer(transcript: HostTranscript): String =
        if (transcript.hasOlder || transcript.start > 0) {
            "已加载最近 ${transcript.returned} 条消息；更早的 ${transcript.start} 条未加载。"
        } else {
            "已加载全部 ${transcript.returned} 条消息。"
        }

    /**
     * R168: prepend one older page only when it exactly meets the current oldest index.
     * Returns null for malformed/out-of-order/non-OK pages so callers keep the existing list.
     */
    fun prependOlder(current: HostTranscript, older: HostTranscript): HostTranscript? {
        if (!current.ok || !older.ok || older.messages.isEmpty()) return null
        if (current.start <= 0 || older.start >= current.start || older.end != current.start) return null
        if (older.messages.size != older.returned || older.returned != older.end - older.start) return null
        if (older.total != current.total || current.sessionId != older.sessionId) return null
        if (current.filter != older.filter) return null
        val merged = older.messages + current.messages
        return current.copy(
            title = current.title.ifBlank { older.title },
            messages = merged,
            truncated = older.start > 0,
            returned = merged.size,
            start = older.start,
            hasOlder = older.start > 0,
            hasNewer = current.hasNewer,
            end = current.end,
        )
    }
}
