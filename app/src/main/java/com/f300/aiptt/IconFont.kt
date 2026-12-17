package com.f300.aiptt

import android.content.Context
import android.graphics.Typeface

/** Material Icons Round glyph map. One bundled icon font is shared by every UI surface. */
internal object IconFont {
    const val ASSET_PATH = "fonts/app_icons.otf"
    const val ARROW_BACK = "\ue5c4"
    const val MIC = "\ue029"
    const val RECORD_DOT = "\ue061"
    const val CHECK = "\ue5ca"
    const val WIFI_OFF = "\ue648"
    const val WIFI_0 = "\uf0b0"
    const val WIFI_1 = "\ue4ca"
    const val WIFI_2 = "\ue4d9"
    const val WIFI_3 = "\uebe1"
    const val WIFI_4 = "\ue63e"
    const val CELLULAR_OFF = "\ue1cf"
    const val CELLULAR_1 = "\uebdf"
    const val CELLULAR_2 = "\uebe3"
    const val CELLULAR_3 = "\ue202"
    const val CELLULAR_4 = "\ue1c8"
    const val BATTERY_ALERT = "\ue19c"
    const val BATTERY_LOW = "\uebe0"
    const val BATTERY_MEDIUM = "\uebe2"
    const val BATTERY_HIGH = "\uebd2"
    const val BATTERY_FULL = "\ue1a4"
    const val BATTERY_CHARGING = "\ue1a3"

    fun typeface(context: Context): Typeface = Typeface.createFromAsset(context.assets, ASSET_PATH)

    fun wifiGlyph(connected: Boolean, rssiDbm: Int): String = when {
        !connected -> WIFI_OFF
        StatusLevels.wifiBars(rssiDbm) <= 0 -> WIFI_0
        StatusLevels.wifiBars(rssiDbm) == 1 -> WIFI_1
        StatusLevels.wifiBars(rssiDbm) == 2 -> WIFI_2
        StatusLevels.wifiBars(rssiDbm) == 3 -> WIFI_3
        else -> WIFI_4
    }

    fun cellularGlyph(level: Int): String = when (level.coerceIn(0, 4)) {
        0 -> CELLULAR_OFF
        1 -> CELLULAR_1
        2 -> CELLULAR_2
        3 -> CELLULAR_3
        else -> CELLULAR_4
    }

    fun batteryGlyph(percent: Int, charging: Boolean): String = when {
        charging -> BATTERY_CHARGING
        percent <= 10 -> BATTERY_ALERT
        percent <= 30 -> BATTERY_LOW
        percent <= 55 -> BATTERY_MEDIUM
        percent <= 80 -> BATTERY_HIGH
        else -> BATTERY_FULL
    }
}
