package com.f300.aiptt

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView

/** Shared visual primitives for every native screen; avoids divergent settings/chat styling. */
internal class UiKit(private val activity: Activity) {
    val mode = AppPreferences.theme(activity)
    val palette = ThemePalettes.of(mode)
    val background = palette.background
    val surface = palette.surface
    val raised = palette.raised
    val accent = palette.accent
    val accentDark = palette.accentDark
    val primaryText = palette.primaryText
    val secondaryText = palette.secondaryText
    val warning = palette.warning
    val error = palette.error

    init {
        // F300's Android 7 navigation icons are light; retain a dark bar in the light theme.
        activity.window.navigationBarColor = if (mode == AppThemeMode.LIGHT) primaryText else background
        activity.window.statusBarColor = background
    }

    fun text(value: String, size: Int, color: Int, medium: Boolean = false): TextView = TextView(activity).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(color)
        typeface = Typeface.create(if (medium) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
        includeFontPadding = false
    }

    fun card(color: Int = surface, radius: Int = 20): LinearLayout = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(color, radius)
        setPadding(dp(15), dp(13), dp(15), dp(13))
    }

    fun rounded(color: Int, radiusDp: Int, stroke: Int? = null): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
        if (stroke != null) setStroke(dp(1), withAlpha(stroke, 65))
    }

    fun ripple(color: Int, rippleColor: Int, radiusDp: Int): RippleDrawable {
        val shape = rounded(color, radiusDp)
        return RippleDrawable(ColorStateList.valueOf(withAlpha(rippleColor, 45)), shape, rounded(Color.WHITE, radiusDp))
    }

    fun action(value: String, color: Int = accent, selected: Boolean = false, onClick: () -> Unit): TextView =
        text(value, 14, if (selected) palette.onAccent else color, true).apply {
            gravity = Gravity.CENTER
            background = ripple(if (selected) accent else raised, color, 13)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setOnClickListener { onClick() }
        }

    fun withAlpha(color: Int, alpha: Int): Int = Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
    fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density).toInt()
    fun linear(width: Int, height: Int, weight: Float = 0f): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(width, height, weight)
}
