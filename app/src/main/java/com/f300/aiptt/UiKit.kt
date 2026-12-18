package com.f300.aiptt

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.util.TypedValue

/** Shared visual primitives for every native screen; avoids divergent settings/chat styling. */
internal class UiKit(private val activity: Activity) {
    val mode = AppPreferences.theme(activity)
    val palette = ThemePalettes.of(mode)
    val background = palette.background
    val backgroundEnd = palette.backgroundEnd
    val surface = palette.surface
    val raised = palette.raised
    val floating = palette.floating
    val accent = palette.accent
    val accentDark = palette.accentDark
    val primaryText = palette.primaryText
    val secondaryText = palette.secondaryText
    val warning = palette.warning
    val error = palette.error
    val onAccent = palette.onAccent
    private val iconTypeface: Typeface by lazy { IconFont.typeface(activity) }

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

    fun icon(glyph: String, sizeDp: Int, color: Int, description: String = ""): TextView = TextView(activity).apply {
        text = glyph
        typeface = iconTypeface
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, dp(sizeDp).toFloat())
        includeFontPadding = false
        gravity = Gravity.CENTER
        setTag(R.id.icon_glyph, true)
        if (description.isNotBlank()) contentDescription = description
        importantForAccessibility = if (description.isBlank()) View.IMPORTANT_FOR_ACCESSIBILITY_NO else View.IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    fun gradientBackground(): GradientDrawable = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(background, backgroundEnd))

    fun card(color: Int = surface, radius: Int = AppShape.CARD): LinearLayout = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(color, radius)
        setPadding(dp(15), dp(13), dp(15), dp(13))
        elevation = dp(1).toFloat()
    }

    fun rounded(color: Int, radiusDp: Int, stroke: Int? = null): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
        if (stroke != null) setStroke(dp(1), withAlpha(stroke, 65))
    }

    /**
     * Rounded pressed/focused state drawable. Avoids RippleDrawable's rectangular bounds on
     * Android 7 — every state uses the same rounded shape so no square flash can appear.
     */
    fun ripple(color: Int, pressedTint: Int, radiusDp: Int): StateListDrawable = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed), rounded(blend(color, pressedTint, 0.18f), radiusDp))
        addState(intArrayOf(android.R.attr.state_focused), rounded(blend(color, pressedTint, 0.10f), radiusDp))
        addState(intArrayOf(), rounded(color, radiusDp))
    }

    fun action(value: String, color: Int = primaryText, selected: Boolean = false, onClick: () -> Unit): TextView =
        text(value, 14, if (selected) palette.onAccent else color, true).apply {
            gravity = Gravity.CENTER
            background = ripple(if (selected) accent else raised, if (selected) palette.onAccent else color, AppShape.CONTROL)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            setOnClickListener { onClick() }
        }

    fun withAlpha(color: Int, alpha: Int): Int = Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
    private fun blend(base: Int, tint: Int, fraction: Float): Int = Color.rgb(
        (Color.red(base) * (1f - fraction) + Color.red(tint) * fraction).toInt().coerceIn(0, 255),
        (Color.green(base) * (1f - fraction) + Color.green(tint) * fraction).toInt().coerceIn(0, 255),
        (Color.blue(base) * (1f - fraction) + Color.blue(tint) * fraction).toInt().coerceIn(0, 255),
    )
    fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density).toInt()
    fun linear(width: Int, height: Int, weight: Float = 0f): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(width, height, weight)
}
