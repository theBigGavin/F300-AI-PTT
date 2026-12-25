package com.f300.aiptt

import org.json.JSONObject
import java.util.Locale

/** R159: detached DSH token/context measurements. Any field may be absent before it is recorded. */
internal data class DshContextPressure(
    val pressureTokens: Long? = null,
    val projectedTokens: Long? = null,
    val contextWindow: Long? = null,
    val surfaceTokens: Long? = null,
    val nodes: Int? = null,
) {
    /** Current surface estimate is preferred; latest logged provider usage is the fallback. */
    val usedTokens: Long? get() = surfaceTokens ?: pressureTokens

    val percent: Double?
        get() {
            val used = usedTokens ?: return null
            val window = contextWindow?.takeIf { it > 0 } ?: return null
            return used.toDouble() * 100.0 / window.toDouble()
        }
}

internal data class DshContextStatus(
    val ok: Boolean,
    val live: Boolean = true,
    val available: Boolean = false,
    val canCompact: Boolean = false,
    val pressure: DshContextPressure? = null,
    val message: String = "",
    val errorCode: String = "",
    val errorMessage: String = "",
)

internal data class DshCompactionStats(
    val shadowedTokenCount: Long = 0L,
    val shadowedMessages: Int? = null,
    val startSeq: Long? = null,
    val endSeq: Long? = null,
    val summarySeq: Long? = null,
)

internal data class DshCompactResponse(
    val ok: Boolean,
    val live: Boolean = false,
    val compacted: Boolean = false,
    val elapsedMs: Long = 0L,
    val before: DshContextPressure? = null,
    val after: DshContextPressure? = null,
    val result: DshCompactionStats? = null,
    val message: String = "",
    val errorCode: String = "",
    val errorMessage: String = "",
)

/** Formatting helpers shared by the settings row and the context toast menu. */
internal object DshContextFormat {
    fun tokens(value: Long): String {
        if (value < 10_000L) return String.format(Locale.US, "%,d", value)
        val wan = value / 10_000.0
        val text = String.format(Locale.US, "%.1f", wan).removeSuffix(".0")
        return "$text 万"
    }

    fun tokensWithUnit(value: Long): String = "${tokens(value)} tokens"

    fun percent(value: Double?): String? = value?.let { String.format(Locale.US, "%.1f%%", it) }

    fun usageLine(pressure: DshContextPressure?): String {
        val p = pressure ?: return "占用未知"
        val used = p.usedTokens ?: p.projectedTokens ?: return "占用尚未记录"
        val usedText = tokensWithUnit(used)
        val window = p.contextWindow?.takeIf { it > 0 }
        val head = if (window != null) {
            val pct = percent(p.percent)?.let { "（$it）" }.orEmpty()
            "$usedText / ${tokensWithUnit(window)}$pct"
        } else {
            usedText
        }
        val nodes = p.nodes?.let { " · $it 个上下文节点" }.orEmpty()
        return head + nodes
    }

    /** Compact single/two-line summary for the 11sp settings row on the 480×800 F300. */
    fun rowLine(pressure: DshContextPressure?): String {
        val p = pressure ?: return "占用未知"
        val used = p.usedTokens ?: p.projectedTokens ?: return "占用尚未记录"
        val window = p.contextWindow?.takeIf { it > 0 }
        val usage = if (window != null) {
            val pct = percent(p.percent)?.let { "（$it）" }.orEmpty()
            "${tokens(used)} / ${tokens(window)} tokens$pct"
        } else {
            tokensWithUnit(used)
        }
        val nodes = p.nodes?.let { " · $it 节点" }.orEmpty()
        return "已用 $usage$nodes"
    }

    fun menuHeading(pressure: DshContextPressure?): String {
        val p = pressure ?: return "上下文 · 占用未知"
        val pct = percent(p.percent)
        return if (pct != null) "上下文 · 已用 $pct" else "上下文 · ${usageLine(p).take(18)}"
    }
}

internal object DshContextJson {
    private fun clean(value: String?): String = value.orEmpty().trim()

    private fun nullableLong(obj: JSONObject?, key: String): Long? {
        if (obj == null || !obj.has(key) || obj.isNull(key)) return null
        val value = obj.optLong(key, Long.MIN_VALUE)
        return if (value == Long.MIN_VALUE) null else value.coerceAtLeast(0L)
    }

    private fun nullableInt(obj: JSONObject?, key: String): Int? {
        if (obj == null || !obj.has(key) || obj.isNull(key)) return null
        val value = obj.optLong(key, Long.MIN_VALUE)
        return if (value == Long.MIN_VALUE) null else value.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    }

    private fun pressure(obj: JSONObject?): DshContextPressure? {
        if (obj == null) return null
        return DshContextPressure(
            pressureTokens = nullableLong(obj, "pressureTokens"),
            projectedTokens = nullableLong(obj, "projectedTokens"),
            contextWindow = nullableLong(obj, "contextWindow"),
            surfaceTokens = nullableLong(obj, "surfaceTokens"),
            nodes = nullableInt(obj, "nodes"),
        )
    }

    /** Compaction snapshots are `{available, pressure}`; tolerate a bare pressure object too. */
    private fun snapshot(obj: JSONObject?): DshContextPressure? {
        if (obj == null) return null
        return if (obj.has("pressure")) pressure(obj.optJSONObject("pressure")) else pressure(obj)
    }

    private fun errorFrom(root: JSONObject): DshContextStatus {
        val error = root.optJSONObject("error")
        return DshContextStatus(
            ok = false,
            errorCode = clean(error?.optString("code")),
            errorMessage = clean(error?.optString("message")).ifEmpty {
                clean(root.optString("message")).ifEmpty { "DSH 未返回原因。" }
            },
        )
    }

    fun parseStatus(text: String): DshContextStatus = try {
        val root = JSONObject(text)
        if (root.optString("status") != "ok") {
            errorFrom(root)
        } else {
            val available = root.optBoolean("available", false)
            val rawPressure = pressure(root.optJSONObject("pressure"))
            DshContextStatus(
                ok = true,
                live = root.optBoolean("live", true),
                available = available,
                canCompact = root.optBoolean("canCompact", false),
                pressure = if (available) rawPressure else null,
                message = clean(root.optString("message")),
            )
        }
    } catch (_: Throwable) {
        DshContextStatus(ok = false, errorCode = "bad_response", errorMessage = "DSH 上下文占用响应无法解析。")
    }

    private fun compactError(root: JSONObject): DshCompactResponse {
        val error = root.optJSONObject("error")
        return DshCompactResponse(
            ok = false,
            live = root.optBoolean("live", false),
            elapsedMs = nullableLong(root, "elapsedMs") ?: 0L,
            before = snapshot(root.optJSONObject("before")),
            after = snapshot(root.optJSONObject("after")),
            errorCode = clean(error?.optString("code")),
            errorMessage = clean(error?.optString("message")).ifEmpty {
                clean(root.optString("message")).ifEmpty { "DSH 未返回原因。" }
            },
        )
    }

    fun parseCompact(text: String): DshCompactResponse = try {
        val root = JSONObject(text)
        if (root.optString("status") != "ok") {
            compactError(root)
        } else {
            val compacted = root.optBoolean("compacted", false)
            val result = root.optJSONObject("result")
            val stats = if (result == null) null else DshCompactionStats(
                shadowedTokenCount = nullableLong(result, "shadowedTokenCount") ?: 0L,
                shadowedMessages = nullableInt(result, "shadowedMessages"),
                startSeq = nullableLong(result, "startSeq"),
                endSeq = nullableLong(result, "endSeq"),
                summarySeq = nullableLong(result, "summarySeq"),
            )
            val before = snapshot(root.optJSONObject("before"))
            val after = snapshot(root.optJSONObject("after"))
            if (compacted && stats == null) {
                DshCompactResponse(ok = false, errorCode = "bad_response", errorMessage = "DSH 压缩响应缺少结果统计。")
            } else if (compacted && after == null) {
                DshCompactResponse(ok = false, errorCode = "bad_response", errorMessage = "DSH 压缩响应缺少压缩后的上下文状态。")
            } else {
                DshCompactResponse(
                    ok = true,
                    live = root.optBoolean("live", true),
                    compacted = compacted,
                    elapsedMs = nullableLong(root, "elapsedMs") ?: 0L,
                    before = before,
                    after = after,
                    result = stats,
                    message = clean(root.optString("message")),
                )
            }
        }
    } catch (_: Throwable) {
        DshCompactResponse(ok = false, errorCode = "bad_response", errorMessage = "DSH 上下文压缩响应无法解析。")
    }

    fun errorResponse(text: String, fallbackCode: String, fallbackMessage: String): DshCompactResponse = try {
        val parsed = compactError(JSONObject(text))
        DshCompactResponse(
            ok = false,
            live = parsed.live,
            elapsedMs = parsed.elapsedMs,
            before = parsed.before,
            after = parsed.after,
            errorCode = parsed.errorCode.ifBlank { fallbackCode },
            errorMessage = parsed.errorMessage.takeUnless { it == "DSH 未返回原因。" }.orEmpty().ifBlank { fallbackMessage },
        )
    } catch (_: Throwable) {
        DshCompactResponse(ok = false, errorCode = fallbackCode, errorMessage = fallbackMessage)
    }
}
