package com.f300.aiptt

import org.json.JSONObject

/** R163: per-live-session DSH model choice (`agent.model`), independent of the deployment default. */
internal data class DshSessionModelResponse(
    val ok: Boolean,
    val live: Boolean = false,
    val selection: DshModelSelection? = null,
    val previous: DshModelSelection? = null,
    val changed: Boolean = false,
    val message: String = "",
    val errorCode: String = "",
    val errorMessage: String = "",
)

internal object DshSessionModelJson {
    private fun clean(value: String?): String = value.orEmpty().trim()

    private fun selection(obj: JSONObject?): DshModelSelection? {
        if (obj == null) return null
        val provider = clean(obj.optString("provider"))
        val model = clean(obj.optString("model"))
        if (provider.isEmpty() || model.isEmpty()) return null
        return DshModelSelection(provider, model, clean(obj.optString("reasoningEffort")))
    }

    private fun errorFrom(root: JSONObject): DshSessionModelResponse {
        val error = root.optJSONObject("error")
        return DshSessionModelResponse(
            ok = false,
            live = root.optBoolean("live", false),
            selection = selection(root.optJSONObject("selection")),
            previous = selection(root.optJSONObject("previous")),
            errorCode = clean(error?.optString("code")),
            errorMessage = clean(error?.optString("message")).ifEmpty {
                clean(root.optString("message")).ifEmpty { "DSH 未返回原因。" }
            },
        )
    }

    fun parse(text: String): DshSessionModelResponse = try {
        val root = JSONObject(text)
        if (root.optString("status") != "ok") {
            errorFrom(root)
        } else {
            DshSessionModelResponse(
                ok = true,
                live = root.optBoolean("live", false),
                selection = selection(root.optJSONObject("selection")),
                previous = selection(root.optJSONObject("previous")),
                changed = root.optBoolean("changed", false),
                message = clean(root.optString("message")),
            )
        }
    } catch (_: Throwable) {
        DshSessionModelResponse(ok = false, errorCode = "bad_response", errorMessage = "DSH 会话模型响应无法解析。")
    }

    fun errorResponse(text: String, fallbackCode: String, fallbackMessage: String): DshSessionModelResponse = try {
        val parsed = errorFrom(JSONObject(text))
        parsed.copy(
            errorCode = parsed.errorCode.ifBlank { fallbackCode },
            errorMessage = parsed.errorMessage.takeUnless { it == "DSH 未返回原因。" }.orEmpty().ifBlank { fallbackMessage },
        )
    } catch (_: Throwable) {
        DshSessionModelResponse(ok = false, errorCode = fallbackCode, errorMessage = fallbackMessage)
    }
}

/** Friendly label using the already-loaded catalog when available; raw ids are the fallback. */
internal fun DshModelSelection.sessionLabel(catalog: DshModelCatalog?): String {
    val choice = catalog?.find(provider, model)
    val providerLabel = choice?.providerName?.ifBlank { provider } ?: provider
    val modelLabel = choice?.label ?: model
    if (reasoningEffort.isBlank()) return "$providerLabel / $modelLabel"
    val effortLabel = choice?.effort(reasoningEffort)?.label ?: reasoningEffort
    return "$providerLabel / $modelLabel · 推理 $effortLabel"
}
