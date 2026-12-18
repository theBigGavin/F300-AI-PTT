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
    /** Controls and bubbles placed directly on the gradient background. */
    val floating: Int,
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
        background = 0xFFB9D8F3.toInt(),
        backgroundEnd = 0xFFC2EEDD.toInt(),
        surface = 0xFFFFFFFF.toInt(),
        raised = 0xFFD8E6F5.toInt(),
        floating = 0xFFFFFFFF.toInt(),
        accent = 0xFF0A54B8.toInt(),
        accentDark = 0xFF8FB6F6.toInt(),
        onAccent = 0xFFFFFFFF.toInt(),
        primaryText = 0xFF162334.toInt(),
        secondaryText = 0xFF42576D.toInt(),
        warning = 0xFF8A4B08.toInt(),
        error = 0xFFB4231D.toInt(),
        outline = 0xFF7894B3.toInt(),
        divider = 0xFFD2E1F0.toInt(),
    )

    val dark = ThemePalette(
        background = 0xFF070E1A.toInt(),
        backgroundEnd = 0xFF0B1822.toInt(),
        surface = 0xFF1B283B.toInt(),
        raised = 0xFF2C3D56.toInt(),
        floating = 0xFF2C3D56.toInt(),
        accent = 0xFF9CCBFF.toInt(),
        accentDark = 0xFF234B7A.toInt(),
        onAccent = 0xFF061A33.toInt(),
        primaryText = 0xFFF3F8FF.toInt(),
        secondaryText = 0xFFB8C8DC.toInt(),
        warning = 0xFFFFD08A.toInt(),
        error = 0xFFFFB4AB.toInt(),
        outline = 0xFF7B92AE.toInt(),
        divider = 0xFF32445E.toInt(),
    )

    fun of(mode: AppThemeMode): ThemePalette = if (mode == AppThemeMode.LIGHT) light else dark
}
