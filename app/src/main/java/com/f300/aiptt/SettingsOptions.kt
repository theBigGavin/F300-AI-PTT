package com.f300.aiptt

internal data class FontScaleOption(val id: String, val scale: Float, val label: String)

/** Pure option definitions and fallback rules, independently testable without Android runtime. */
internal object SettingsOptions {
    const val DEFAULT_FONT_ID = "standard"

    val fonts = listOf(
        FontScaleOption("compact", 0.92f, "紧凑"),
        FontScaleOption(DEFAULT_FONT_ID, 1.00f, "标准"),
        FontScaleOption("large", 1.16f, "大字"),
        FontScaleOption("xlarge", 1.32f, "特大"),
    )

    fun font(id: String?): FontScaleOption = fonts.firstOrNull { it.id == id }
        ?: fonts.first { it.id == DEFAULT_FONT_ID }
}
