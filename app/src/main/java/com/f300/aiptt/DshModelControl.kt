package com.f300.aiptt

import org.json.JSONArray
import org.json.JSONObject

/** One selectable reasoning effort advertised by the DSH model catalog. */
internal data class DshReasoningEffort(
    val id: String,
    val name: String = "",
    val description: String = "",
) {
    val label: String get() = name.ifBlank { id }
}

/** A DSH provider model flattened with its owning provider so the toast menu can switch to it. */
internal data class DshModelChoice(
    val providerId: String,
    val providerName: String,
    val id: String,
    val name: String,
    val description: String = "",
    val efforts: List<DshReasoningEffort> = emptyList(),
    val defaultEffort: String = "",
) {
    val label: String get() = name.ifBlank { id }
    val supportsEffort: Boolean get() = efforts.isNotEmpty()

    fun effort(id: String): DshReasoningEffort? = efforts.firstOrNull { it.id == id }
}

/** DSH's saved default selection: provider + model and an optional reasoning effort. */
internal data class DshModelSelection(
    val provider: String,
    val model: String,
    val reasoningEffort: String = "",
) {
    fun matches(choice: DshModelChoice): Boolean = provider == choice.providerId && model == choice.id
}

internal data class DshModelCatalog(
    val selection: DshModelSelection?,
    val effective: DshModelSelection?,
    val writable: Boolean,
    val pinned: Boolean,
    val readOnly: Boolean,
    val groups: List<List<DshModelChoice>> = emptyList(),
    val failures: List<DshModelFailure> = emptyList(),
) {
    val choices: List<DshModelChoice> get() = groups.flatten()

    fun find(provider: String, model: String): DshModelChoice? =
        choices.firstOrNull { it.providerId == provider && it.id == model }

    fun isCurrent(choice: DshModelChoice): Boolean = selection?.matches(choice) == true

    /** Human-readable "provider / model · (reasoning effort)" for the settings row and menus. */
    fun describe(selection: DshModelSelection? = this.selection): String {
        val value = selection ?: return "DSH 未配置默认模型"
        val choice = find(value.provider, value.model)
        val provider = choice?.providerName?.ifBlank { value.provider } ?: value.provider
        val model = choice?.label ?: value.model
        if (value.reasoningEffort.isBlank()) return "$provider / $model"
        val effort = choice?.effort(value.reasoningEffort)?.label ?: value.reasoningEffort
        return "$provider / $model · 推理 $effort"
    }

    /** Copy after a successful switch; the catalog is unchanged, only the current selection moves. */
    fun withSelection(next: DshModelSelection): DshModelCatalog =
        copy(selection = next, effective = next, writable = true, pinned = false, readOnly = false)
}

internal data class DshModelFailure(val id: String, val name: String, val message: String)

internal data class DshModelResponse(
    val ok: Boolean,
    val catalog: DshModelCatalog? = null,
    val selection: DshModelSelection? = null,
    val effective: DshModelSelection? = null,
    val writable: Boolean = false,
    val pinned: Boolean = false,
    val readOnly: Boolean = false,
    val message: String = "",
    val errorCode: String = "",
    val errorMessage: String = "",
)

/**
 * R157: pure parsing for the bridge's model endpoints. The F300 only displays provider ids,
 * model names, effort names and bridge-authored Chinese messages; no provider secret is parsed.
 */
internal object DshModelJson {
    private fun clean(value: String?): String = value.orEmpty().trim()

    private fun parseSelection(obj: JSONObject?): DshModelSelection? {
        if (obj == null) return null
        val provider = clean(obj.optString("provider"))
        val model = clean(obj.optString("model"))
        if (provider.isEmpty() || model.isEmpty()) return null
        return DshModelSelection(provider, model, clean(obj.optString("reasoningEffort")))
    }

    private fun parseChoice(providerId: String, providerName: String, obj: JSONObject?): DshModelChoice? {
        if (obj == null) return null
        val id = clean(obj.optString("id"))
        if (id.isEmpty()) return null
        val efforts = mutableListOf<DshReasoningEffort>()
        var defaultEffort = ""
        val reasoning = obj.optJSONObject("reasoning")
        val array: JSONArray? = reasoning?.optJSONArray("efforts")
        if (array != null) {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val effortId = clean(item.optString("id"))
                if (effortId.isEmpty()) continue
                efforts.add(
                    DshReasoningEffort(
                        id = effortId,
                        name = clean(item.optString("name")),
                        description = clean(item.optString("description")),
                    ),
                )
            }
            val candidate = clean(reasoning.optString("defaultEffort"))
            if (efforts.any { it.id == candidate }) defaultEffort = candidate
        }
        return DshModelChoice(
            providerId = providerId,
            providerName = providerName,
            id = id,
            name = clean(obj.optString("name")).ifEmpty { id },
            description = clean(obj.optString("description")),
            efforts = efforts,
            defaultEffort = defaultEffort,
        )
    }

    private fun parseCatalog(root: JSONObject): DshModelCatalog? {
        val catalog = root.optJSONObject("catalog") ?: return null
        val groups = mutableListOf<List<DshModelChoice>>()
        val rawGroups = catalog.optJSONArray("groups") ?: JSONArray()
        for (groupIndex in 0 until rawGroups.length()) {
            val group = rawGroups.optJSONObject(groupIndex) ?: continue
            val providerId = clean(group.optString("id"))
            if (providerId.isEmpty()) continue
            val providerName = clean(group.optString("name")).ifEmpty { providerId }
            val choices = mutableListOf<DshModelChoice>()
            val models = group.optJSONArray("models") ?: JSONArray()
            for (modelIndex in 0 until models.length()) {
                parseChoice(providerId, providerName, models.optJSONObject(modelIndex))?.let { choices.add(it) }
            }
            if (choices.isNotEmpty()) groups.add(choices)
        }
        val failures = mutableListOf<DshModelFailure>()
        val rawFailures = catalog.optJSONArray("failures") ?: JSONArray()
        for (index in 0 until rawFailures.length()) {
            val item = rawFailures.optJSONObject(index) ?: continue
            val id = clean(item.optString("id"))
            if (id.isEmpty()) continue
            failures.add(
                DshModelFailure(
                    id = id,
                    name = clean(item.optString("name")).ifEmpty { id },
                    message = clean(item.optString("message")),
                ),
            )
        }
        val writable = root.optBoolean("writable", false)
        return DshModelCatalog(
            selection = parseSelection(root.optJSONObject("selection")),
            effective = parseSelection(root.optJSONObject("effective")) ?: parseSelection(root.optJSONObject("selection")),
            writable = writable,
            pinned = root.optBoolean("pinned", false),
            readOnly = root.optBoolean("readOnly", !writable),
            groups = groups,
            failures = failures,
        )
    }

    private fun failure(root: JSONObject): DshModelResponse {
        val error = root.optJSONObject("error")
        return DshModelResponse(
            ok = false,
            errorCode = clean(error?.optString("code")),
            errorMessage = clean(error?.optString("message")).ifEmpty { clean(root.optString("message")).ifEmpty { "DSH 未返回原因。" } },
        )
    }

    fun parseCatalogResponse(text: String): DshModelResponse = try {
        val root = JSONObject(text)
        if (root.optString("status") == "ok") {
            val catalog = parseCatalog(root)
            if (catalog == null || catalog.selection == null) {
                DshModelResponse(ok = false, errorCode = "bad_response", errorMessage = "DSH 模型目录响应缺少当前模型。")
            } else {
                DshModelResponse(
                    ok = true,
                    catalog = catalog,
                    selection = catalog.selection,
                    effective = catalog.effective,
                    writable = catalog.writable,
                    pinned = catalog.pinned,
                    readOnly = catalog.readOnly,
                    message = clean(root.optString("message")),
                )
            }
        } else {
            failure(root)
        }
    } catch (_: Throwable) {
        DshModelResponse(ok = false, errorCode = "bad_response", errorMessage = "DSH 模型目录响应无法解析。")
    }

    fun parseSwitchResponse(text: String): DshModelResponse = try {
        val root = JSONObject(text)
        if (root.optString("status") == "ok") {
            val selection = parseSelection(root.optJSONObject("selection"))
            if (selection == null) {
                DshModelResponse(ok = false, errorCode = "bad_response", errorMessage = "DSH 未确认切换后的模型。")
            } else {
                DshModelResponse(
                    ok = true,
                    selection = selection,
                    effective = parseSelection(root.optJSONObject("effective")) ?: selection,
                    writable = root.optBoolean("writable", true),
                    pinned = root.optBoolean("pinned", false),
                    readOnly = root.optBoolean("readOnly", false),
                    message = clean(root.optString("message")),
                )
            }
        } else {
            failure(root)
        }
    } catch (_: Throwable) {
        DshModelResponse(ok = false, errorCode = "bad_response", errorMessage = "模型切换响应无法解析。")
    }

    fun errorResponse(text: String, fallbackCode: String, fallbackMessage: String): DshModelResponse = try {
        val root = JSONObject(text)
        val parsed = failure(root)
        if (parsed.errorMessage == "DSH 未返回原因。") DshModelResponse(ok = false, errorCode = fallbackCode, errorMessage = fallbackMessage) else parsed
    } catch (_: Throwable) {
        DshModelResponse(ok = false, errorCode = fallbackCode, errorMessage = fallbackMessage)
    }
}

/** Agent-bound bridge config shared by DSH control calls from native screens. */
internal fun AppConfig.forDshAgent(agent: AgentRecord): AppConfig = copy(
    baseUrl = agent.apiBaseUrl,
    apiKey = agent.apiToken,
    model = agent.defaultModel.ifBlank { "dsh-a2ui" },
    testMode = false,
    loadError = null,
)
