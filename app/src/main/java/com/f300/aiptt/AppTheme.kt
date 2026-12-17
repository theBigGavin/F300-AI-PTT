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
    val backgroundEnd: Int,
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
        background = 0xFFEAF4FF.toInt(),
        backgroundEnd = 0xFFF0FBF4.toInt(),
        surface = 0xFFFFFFFF.toInt(),
        raised = 0xFFF0F5FB.toInt(),
        accent = 0xFF1667D9.toInt(),
        accentDark = 0xFFDDEBFF.toInt(),
        onAccent = 0xFFFFFFFF.toInt(),
        primaryText = 0xFF1F2A37.toInt(),
        secondaryText = 0xFF68778A.toInt(),
        warning = 0xFF9A5B13.toInt(),
        error = 0xFFC0322B.toInt(),
        outline = 0xFFA7B6C8.toInt(),
        divider = 0xFFE3ECF6.toInt(),
    )

    val dark = ThemePalette(
        background = 0xFF0B1220.toInt(),
        backgroundEnd = 0xFF0E1B24.toInt(),
        surface = 0xFF141D2C.toInt(),
        raised = 0xFF1E2A3D.toInt(),
        accent = 0xFF8FC1FF.toInt(),
        accentDark = 0xFF1B3A63.toInt(),
        onAccent = 0xFF061A33.toInt(),
        primaryText = 0xFFF2F7FF.toInt(),
        secondaryText = 0xFFA7B7CC.toInt(),
        warning = 0xFFF6C177.toInt(),
        error = 0xFFFF9B92.toInt(),
        outline = 0xFF63768F.toInt(),
        divider = 0xFF243247.toInt(),
    )

    fun of(mode: AppThemeMode): ThemePalette = if (mode == AppThemeMode.LIGHT) light else dark
}
