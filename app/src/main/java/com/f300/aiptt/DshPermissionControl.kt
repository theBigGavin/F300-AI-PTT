package com.f300.aiptt

import org.json.JSONArray
import org.json.JSONObject

/** R160: one permission preset offered by the live DSH process catalog. */
internal data class DshPermissionOption(
    val value: String,
    val name: String = "",
    val description: String = "",
    val sandbox: String = "",
    val approval: String = "",
)

/**
 * GET /shengtan/permissions or POST /shengtan/permission response. On a failed switch
 * [currentValue], [currentOption] and [options] may still be populated so the F300 can
 * display the host's actual state instead of pretending the old value is still active.
 */
internal data class DshPermissionState(
    val ok: Boolean,
    val live: Boolean = false,
    val available: Boolean = true,
    val currentValue: String = "",
    val currentOption: DshPermissionOption? = null,
    val options: List<DshPermissionOption> = emptyList(),
    val defaultPreset: String = "",
    val requested: String = "",
    val changed: Boolean = false,
    val message: String = "",
    val errorCode: String = "",
    val errorMessage: String = "",
)

/** Chinese labels and policy summaries for DSH's stable permission preset values. */
internal object DshPermissionFormat {
    private fun sandboxLabel(sandbox: String, value: String): String = when {
        sandbox == "read-only" -> "只读沙箱"
        sandbox == "workspace-write" -> "仅工作区可写"
        sandbox == "danger-full-access" -> "完全文件访问"
        sandbox.isNotBlank() -> sandbox
        value == "read-only" -> "只读沙箱"
        value == "workspace-write" -> "仅工作区可写"
        value == "danger-full-access" -> "完全文件访问"
        else -> ""
    }

    private fun approvalLabel(approval: String, value: String): String = when {
        approval == "ask" -> "敏感操作需审批"
        approval == "never" -> "无需审批"
        approval.isNotBlank() -> "审批策略 $approval"
        value == "read-only" || value == "workspace-write" -> "敏感操作需审批"
        value == "danger-full-access" -> "无需审批"
        else -> ""
    }

    fun label(value: String, option: DshPermissionOption? = null): String = when (value) {
        "read-only" -> "只读模式"
        "workspace-write" -> "工作区可写"
        "danger-full-access" -> "完全访问（高风险）"
        "auto" -> "自动审查"
        "custom" -> "自定义权限"
        else -> option?.name?.takeIf { it.isNotBlank() } ?: value.ifBlank { "未知权限" }
    }

    fun policy(value: String, option: DshPermissionOption? = null): String {
        if (value == "custom") return "当前有效值未匹配任何预设"
        if (value == "auto") return "由 DSH 自动审查当前会话操作"
        val parts = mutableListOf<String>()
        val sandbox = sandboxLabel(option?.sandbox.orEmpty(), value)
        val approval = approvalLabel(option?.approval.orEmpty(), value)
        if (sandbox.isNotBlank()) parts.add(sandbox)
        if (approval.isNotBlank()) parts.add(approval)
        if (value == "danger-full-access") parts.add("高风险")
        return parts.joinToString(" · ").ifBlank {
            option?.description?.takeIf { it.isNotBlank() } ?: option?.name?.takeIf { it.isNotBlank() } ?: value
        }
    }

    fun menuHint(option: DshPermissionOption): String = policy(option.value, option)

    /** Compact current-state line for the 11sp settings row (two lines max on 480×800). */
    fun rowLine(state: DshPermissionState): String {
        if (!state.live) return "当前会话未实时运行 · 无法读取或切换权限"
        val value = state.currentValue
        return when (value) {
            "read-only" -> "当前：只读模式 · 敏感操作需审批"
            "workspace-write" -> "当前：工作区可写 · 越界操作需审批"
            "danger-full-access" -> "当前：完全访问（高风险） · 无需审批"
            "auto" -> "当前：自动审查 · 仅当前实时会话可用"
            "custom" -> "当前：自定义权限 · 未匹配任何预设"
            else -> "当前：${label(value, state.currentOption)}${policy(value, state.currentOption).let { if (it.isBlank()) "" else " · $it" }}"
        }
    }

    fun isHighRisk(value: String): Boolean = value == "danger-full-access"
}

internal object DshPermissionJson {
    private fun clean(value: String?): String = value.orEmpty().trim()

    private fun parseOption(obj: JSONObject?): DshPermissionOption? {
        if (obj == null) return null
        val value = clean(obj.optString("value"))
        if (value.isEmpty()) return null
        return DshPermissionOption(
            value = value,
            name = clean(obj.optString("name")),
            description = clean(obj.optString("description")),
            sandbox = clean(obj.optString("sandbox")),
            approval = clean(obj.optString("approval")),
        )
    }

    private fun parseOptions(array: JSONArray?): List<DshPermissionOption> {
        if (array == null) return emptyList()
        val out = mutableListOf<DshPermissionOption>()
        for (index in 0 until array.length()) {
            parseOption(array.optJSONObject(index))?.let { out.add(it) }
        }
        return out
    }

    private fun errorFrom(root: JSONObject): DshPermissionState {
        val error = root.optJSONObject("error")
        return DshPermissionState(
            ok = false,
            live = root.optBoolean("live", false),
            available = root.optBoolean("available", root.has("options")),
            currentValue = clean(root.optString("currentValue")),
            currentOption = parseOption(root.optJSONObject("currentOption")),
            options = parseOptions(root.optJSONArray("options")),
            requested = clean(root.optString("requested")),
            defaultPreset = clean(root.optString("defaultPreset")),
            errorCode = clean(error?.optString("code")),
            errorMessage = clean(error?.optString("message")).ifEmpty {
                clean(root.optString("message")).ifEmpty { "DSH 未返回原因。" }
            },
        )
    }

    fun parse(text: String): DshPermissionState = try {
        val root = JSONObject(text)
        if (root.optString("status") != "ok") {
            errorFrom(root)
        } else {
            val live = root.optBoolean("live", false)
            val currentValue = clean(root.optString("currentValue"))
            val currentOption = parseOption(root.optJSONObject("currentOption"))
            val options = parseOptions(root.optJSONArray("options"))
            if (live && currentValue.isEmpty()) {
                DshPermissionState(ok = false, live = true, errorCode = "bad_response", errorMessage = "DSH 权限响应缺少当前预设。")
            } else {
                DshPermissionState(
                    ok = true,
                    live = live,
                    available = root.optBoolean("available", true),
                    currentValue = currentValue,
                    currentOption = currentOption,
                    options = options,
                    defaultPreset = clean(root.optString("defaultPreset")),
                    requested = clean(root.optString("requested")),
                    changed = root.optBoolean("changed", false),
                    message = clean(root.optString("message")),
                )
            }
        }
    } catch (_: Throwable) {
        DshPermissionState(ok = false, errorCode = "bad_response", errorMessage = "DSH 权限预设响应无法解析。")
    }

    fun errorResponse(text: String, fallbackCode: String, fallbackMessage: String): DshPermissionState = try {
        val parsed = parse(text)
        if (parsed.ok) DshPermissionState(ok = false, errorCode = fallbackCode, errorMessage = fallbackMessage)
        else parsed.copy(
            errorCode = parsed.errorCode.ifBlank { fallbackCode },
            errorMessage = parsed.errorMessage.takeUnless { it == "DSH 未返回原因。" }.orEmpty().ifBlank { fallbackMessage },
        )
    } catch (_: Throwable) {
        DshPermissionState(ok = false, errorCode = fallbackCode, errorMessage = fallbackMessage)
    }
}
