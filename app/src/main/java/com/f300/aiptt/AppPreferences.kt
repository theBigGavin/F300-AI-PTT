package com.f300.aiptt

import android.content.Context

/** Single persistence boundary for user-facing settings. */
internal object AppPreferences {
    private const val FILE = "ui"
    private const val FONT_SCALE = "font_scale"
    private const val THEME = "theme"
    private const val KIOSK = "kiosk_enabled"
    private const val KIOSK_PROVISIONED = "kiosk_provisioned"
    private const val TTS_LED = "tts_led_reactive"

    /** Enable the dedicated build once, including when upgrading from the development build. */
    fun provisionDedicatedKiosk(context: Context) {
        if (!BuildConfig.KIOSK_DEFAULT) return
        val preferences = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        if (preferences.getBoolean(KIOSK_PROVISIONED, false)) return
        preferences.edit()
            .putBoolean(KIOSK, true)
            .putBoolean(KIOSK_PROVISIONED, true)
            .apply()
    }

    fun theme(context: Context): AppThemeMode = AppThemeMode.fromId(
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(THEME, AppThemeMode.LIGHT.id)
    )

    fun setTheme(context: Context, mode: AppThemeMode) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putString(THEME, AppThemeMode.fromId(mode.id).id).apply()
    }

    fun kioskEnabled(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KIOSK, BuildConfig.KIOSK_DEFAULT)

    fun setKioskEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KIOSK, enabled).apply()
    }

    fun font(context: Context): FontScaleOption = SettingsOptions.font(
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(FONT_SCALE, SettingsOptions.DEFAULT_FONT_ID)
    )

    fun setFont(context: Context, option: FontScaleOption) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putString(FONT_SCALE, SettingsOptions.font(option.id).id).apply()
    }

    /** TTS-reactive full-colour RGB LED (default on; requires the F300 kiosk LED helper daemon). */
    fun ttsLedReactive(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(TTS_LED, true)

    fun setTtsLedReactive(context: Context, enabled: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(TTS_LED, enabled).apply()
    }

}
