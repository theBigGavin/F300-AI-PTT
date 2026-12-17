package com.f300.aiptt

internal enum class AppThemeMode(val id: String, val label: String) {
    LIGHT("light", "瓷韵白"),
    DARK("dark", "星夜黑");

    companion object {
        fun fromId(id: String?): AppThemeMode = values().firstOrNull { it.id == id } ?: DARK
    }
}

internal data class ThemePalette(
    val background: Int,
    val surface: Int,
    val raised: Int,
    val accent: Int,
    val accentDark: Int,
    val onAccent: Int,
    val primaryText: Int,
    val secondaryText: Int,
    val warning: Int,
    val error: Int,
    val outline: Int,
    val divider: Int,
)

internal object ThemePalettes {
    val light = ThemePalette(
        background = 0xFFF3F0E8.toInt(),
        surface = 0xFFFFFCF6.toInt(),
        raised = 0xFFE7E3DA.toInt(),
        accent = 0xFF14745F.toInt(),
        accentDark = 0xFFD7E9E1.toInt(),
        onAccent = 0xFFFFFFFF.toInt(),
        primaryText = 0xFF18221F.toInt(),
        secondaryText = 0xFF5B6964.toInt(),
        warning = 0xFF8A5A12.toInt(),
        error = 0xFFB63B35.toInt(),
        outline = 0xFF82938C.toInt(),
        divider = 0xFFCAD5CF.toInt(),
    )

    val dark = ThemePalette(
        background = 0xFF0B1211.toInt(),
        surface = 0xFF141E1C.toInt(),
        raised = 0xFF1B2926.toInt(),
        accent = 0xFF70E1BC.toInt(),
        accentDark = 0xFF173D34.toInt(),
        onAccent = 0xFF0B1211.toInt(),
        primaryText = 0xFFF2F7F5.toInt(),
        secondaryText = 0xFF9BAFAA.toInt(),
        warning = 0xFFF4C77A.toInt(),
        error = 0xFFFF8E86.toInt(),
        outline = 0xFF506760.toInt(),
        divider = 0xFF29433B.toInt(),
    )

    fun of(mode: AppThemeMode): ThemePalette = if (mode == AppThemeMode.LIGHT) light else dark
}
