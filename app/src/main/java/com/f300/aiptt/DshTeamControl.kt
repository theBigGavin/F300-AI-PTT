package com.f300.aiptt

import org.json.JSONObject

/**
 * R158: bridge response for DSH's "使用智能体团队" switch on the live root session.
 * [enabled] is null when the host has no live agent (so there is nothing to toggle).
 * [persisted] is false only when DSH appended the selection but could not confirm the flush;
 * the mode is already active and the same request may be retried to confirm persistence.
 */
internal data class DshTeamResponse(
    val ok: Boolean,
    val live: Boolean = true,
    val enabled: Boolean? = null,
    val persisted: Boolean = true,
    val changed: Boolean = false,
    val message: String = "",
    val errorCode: String = "",
    val errorMessage: String = "",
)

internal object DshTeamJson {
    private fun clean(value: String?): String = value.orEmpty().trim()

    private fun errorFrom(root: JSONObject): DshTeamResponse {
        val error = root.optJSONObject("error")
        return DshTeamResponse(
            ok = false,
            errorCode = clean(error?.optString("code")),
            errorMessage = clean(error?.optString("message")).ifEmpty {
                clean(root.optString("message")).ifEmpty { "DSH 未返回原因。" }
            },
        )
    }

    fun parse(text: String): DshTeamResponse = try {
        val root = JSONObject(text)
        if (root.optString("status") != "ok") {
            errorFrom(root)
        } else {
            val live = root.optBoolean("live", true)
            val enabled = if (root.has("enabled") && !root.isNull("enabled")) root.optBoolean("enabled") else null
            if (live && enabled == null) {
                DshTeamResponse(ok = false, errorCode = "bad_response", errorMessage = "DSH 团队协作状态响应缺少开关值。")
            } else {
                DshTeamResponse(
                    ok = true,
                    live = live,
                    enabled = enabled,
                    persisted = root.optBoolean("persisted", true),
                    changed = root.optBoolean("changed", false),
                    message = clean(root.optString("message")),
                )
            }
        }
    } catch (_: Throwable) {
        DshTeamResponse(ok = false, errorCode = "bad_response", errorMessage = "DSH 团队协作状态响应无法解析。")
    }

    fun errorResponse(text: String, fallbackCode: String, fallbackMessage: String): DshTeamResponse = try {
        val parsed = errorFrom(JSONObject(text))
        val message = parsed.errorMessage.takeUnless { it == "DSH 未返回原因。" }.orEmpty().ifBlank { fallbackMessage }
        parsed.copy(errorCode = parsed.errorCode.ifBlank { fallbackCode }, errorMessage = message)
    } catch (_: Throwable) {
        DshTeamResponse(ok = false, errorCode = fallbackCode, errorMessage = fallbackMessage)
    }
}
