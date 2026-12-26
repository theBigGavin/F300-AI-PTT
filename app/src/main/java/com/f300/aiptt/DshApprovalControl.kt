package com.f300.aiptt

import org.json.JSONArray
import org.json.JSONObject

/** R172: one pending tool approval broadcast by DSH's official gateway events channel. */
internal data class DshPendingApproval(val eventId: String, val toolName: String, val callId: String, val reason: String, val receivedAt: Long)

internal data class DshApprovalList(
    val ok: Boolean,
    val channelReady: Boolean = false,
    val pending: List<DshPendingApproval> = emptyList(),
    val message: String = "",
    val errorCode: String = "",
    val errorMessage: String = "",
)

internal data class DshApprovalDecisionResult(
    val ok: Boolean,
    val confirmed: Boolean = false,
    val decision: String = "",
    val message: String = "",
    val errorCode: String = "",
    val errorMessage: String = "",
)

internal object DshApprovalJson {
    private fun clean(value: String?): String = value.orEmpty().trim()
    private fun err(root: JSONObject): Pair<String, String> {
        val error = root.optJSONObject("error")
        return clean(error?.optString("code")) to clean(error?.optString("message")).ifEmpty { "DSH 未返回原因。" }
    }

    fun parseList(text: String): DshApprovalList = try {
        val root = JSONObject(text)
        if (root.optString("status") != "ok") {
            val (code, msg) = err(root)
            DshApprovalList(ok = false, errorCode = code, errorMessage = msg)
        } else {
            val items = mutableListOf<DshPendingApproval>()
            val arr: JSONArray = root.optJSONArray("pending") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val eventId = clean(o.optString("eventId"))
                val tool = clean(o.optString("toolName"))
                if (eventId.isEmpty() || tool.isEmpty()) continue
                items.add(DshPendingApproval(eventId, tool, clean(o.optString("callId")), clean(o.optString("reason")), o.optLong("receivedAt", 0L)))
            }
            DshApprovalList(ok = true, channelReady = root.optBoolean("channelReady", false), pending = items, message = clean(root.optString("message")))
        }
    } catch (_: Throwable) {
        DshApprovalList(ok = false, errorCode = "bad_response", errorMessage = "DSH 审批待办响应无法解析。")
    }

    fun parseDecision(text: String): DshApprovalDecisionResult = try {
        val root = JSONObject(text)
        if (root.optString("status") == "ok" && root.optBoolean("confirmed", false)) {
            DshApprovalDecisionResult(ok = true, confirmed = true, decision = clean(root.optString("decision")), message = clean(root.optString("message")))
        } else {
            val (code, msg) = err(root)
            DshApprovalDecisionResult(ok = false, decision = clean(root.optString("decision")), errorCode = code, errorMessage = msg, message = clean(root.optString("message")))
        }
    } catch (_: Throwable) {
        DshApprovalDecisionResult(ok = false, errorCode = "bad_response", errorMessage = "DSH 审批应答结果无法解析。")
    }

    fun errorList(text: String, fallbackCode: String, fallbackMessage: String): DshApprovalList = try {
        val (code, msg) = err(JSONObject(text))
        DshApprovalList(ok = false, errorCode = code.ifBlank { fallbackCode }, errorMessage = msg.takeUnless { it == "DSH 未返回原因。" }.orEmpty().ifBlank { fallbackMessage })
    } catch (_: Throwable) {
        DshApprovalList(ok = false, errorCode = fallbackCode, errorMessage = fallbackMessage)
    }

    fun errorDecision(text: String, fallbackCode: String, fallbackMessage: String): DshApprovalDecisionResult = try {
        val (code, msg) = err(JSONObject(text))
        DshApprovalDecisionResult(ok = false, errorCode = code.ifBlank { fallbackCode }, errorMessage = msg.takeUnless { it == "DSH 未返回原因。" }.orEmpty().ifBlank { fallbackMessage })
    } catch (_: Throwable) {
        DshApprovalDecisionResult(ok = false, errorCode = fallbackCode, errorMessage = fallbackMessage)
    }
}

internal object DshApprovalFormat {
    fun menuLabel(item: DshPendingApproval): String = "工具：${item.toolName}"
    fun reason(item: DshPendingApproval): String = item.reason.ifBlank { "主机未提供审批说明" }
    fun allowMessage(item: DshPendingApproval): String =
        "工具：${item.toolName}\n说明：${reason(item)}\n\n「允许一次」只批准这一次具体工具调用，不是永久放行，也不会更改权限预设。桌面与其他客户端会同时收到待办，任意一端先答生效，其余客户端自动撤卡。"
    fun rejectMessage(item: DshPendingApproval): String =
        "工具：${item.toolName}\n说明：${reason(item)}\n\n拒绝后此次调用不会执行。DSH 会话继续处理该工具结果；不会更改权限预设。"
}
