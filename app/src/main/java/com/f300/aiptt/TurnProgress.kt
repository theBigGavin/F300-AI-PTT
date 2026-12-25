package com.f300.aiptt

import org.json.JSONObject

/**
 * R143: snapshot of a running/finished DSH turn as reported by the bridge
 * `GET /shengtan/progress?turnId=…`. Pure parsing/formatting so it is JVM-testable.
 */
internal data class TurnProgressStep(
    val kind: String,
    val label: String,
    val detail: String = "",
    val at: Long = 0L,
    val durationMs: Long = 0L,
) {
    /** One compact line for the pending bubble / trace summary. */
    fun displayLine(): String = when (kind) {
        "thinking" -> if (detail.isBlank()) "思考中…" else "思考：$detail"
        "tool_call" -> "执行：$label" + if (detail.isNotBlank()) " · $detail" else ""
        "tool_result" -> "返回：$label" + if (detail.isNotBlank()) " · $detail" else ""
        else -> label.ifBlank { detail }
    }
}

internal data class TurnProgress(
    val status: String,
    val phase: String,
    val elapsedMs: Long,
    val toolCalls: Int,
    val steps: List<TurnProgressStep>,
    val thinking: String = "",
) {
    /** Newest steps first kept to [limit]; the pending bubble shows the most recent activity. */
    fun lines(limit: Int = 8): List<String> =
        steps.filter { it.kind != "status" || it.label.isNotBlank() }.map { it.displayLine() }.filter { it.isNotBlank() }.takeLast(limit)

    companion object {
        fun fromJson(text: String): TurnProgress? {
            return try {
            val root = JSONObject(text)
            val turn = root.optJSONObject("turn") ?: return null
            val stepsArray = turn.optJSONArray("steps")
            val steps = ArrayList<TurnProgressStep>()
            if (stepsArray != null) {
                for (i in 0 until minOf(stepsArray.length(), 40)) {
                    val item = stepsArray.optJSONObject(i) ?: continue
                    steps.add(
                        TurnProgressStep(
                            kind = item.optString("kind"),
                            label = item.optString("label"),
                            detail = item.optString("detail"),
                            at = item.optLong("at", 0L),
                            durationMs = item.optLong("durationMs", 0L),
                        ),
                    )
                }
            }
            TurnProgress(
                status = turn.optString("status", "running"),
                phase = turn.optString("phase", "thinking"),
                elapsedMs = turn.optLong("elapsedMs", 0L),
                toolCalls = turn.optInt("toolCalls", 0),
                steps = steps,
                thinking = turn.optString("thinking", ""),
            )
            } catch (_: Throwable) {
                null
            }
        }
    }
}
