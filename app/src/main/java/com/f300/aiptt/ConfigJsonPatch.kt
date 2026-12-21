package com.f300.aiptt

import org.json.JSONObject

/** Pure JSON patch helpers for operator settings stored in the private config.json. */
internal object ConfigJsonPatch {
    /**
     * Returns pretty-printed JSON with `fillerEnabled` set while preserving every other field.
     * A missing/blank file starts a new object; invalid JSON returns null so callers never
     * overwrite a corrupt config with a partial one.
     */
    fun withFillerEnabled(raw: String?, enabled: Boolean): String? {
        return try {
            val text = raw?.trim()?.removePrefix("\uFEFF").orEmpty()
            val root = if (text.isEmpty()) JSONObject() else JSONObject(text)
            root.put("fillerEnabled", enabled)
            root.toString(2)
        } catch (_: Throwable) {
            null
        }
    }
}
