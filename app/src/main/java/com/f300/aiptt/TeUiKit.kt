package com.f300.aiptt

import android.app.Activity
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/** Shared native view primitives for migrated TE subpages (settings, keys, agents, pair). */
internal class TeUiKit(private val activity: Activity, val palette: TePalette) {
    fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density).toInt()

    fun pageBackground(): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(palette.pageTop, palette.pageBottom))

    fun txt(value: String, sp: Int, color: Int, medium: Boolean = false): TextView = TextView(activity).apply {
        text = value; textSize = sp.toFloat(); setTextColor(color); includeFontPadding = false
        typeface = Typeface.create(if (medium) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
    }

    fun txt(value: String, sp: Float, color: Int, medium: Boolean = false): TextView = TextView(activity).apply {
        text = value; textSize = sp; setTextColor(color); includeFontPadding = false
        typeface = Typeface.create(if (medium) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
    }

    fun txt(value: CharSequence, sp: Float, color: Int, medium: Boolean = false): TextView = TextView(activity).apply {
        text = value; textSize = sp; setTextColor(color); includeFontPadding = false
        typeface = Typeface.create(if (medium) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
    }

    fun mono(value: String, sp: Int, color: Int, bold: Boolean = false): TextView = TextView(activity).apply {
        text = value; textSize = sp.toFloat(); setTextColor(color); includeFontPadding = false
        typeface = Typeface.create("monospace", if (bold) Typeface.BOLD else Typeface.NORMAL)
    }

    fun rounded(color: Int, radiusDp: Int, stroke: Int? = null, strokeDp: Int = 1): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE; setColor(color); cornerRadius = dp(radiusDp).toFloat()
        if (stroke != null) setStroke(dp(strokeDp), stroke)
    }

    fun pressed(normal: Int, pressed: Int, radiusDp: Int, stroke: Int? = null): StateListDrawable = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed), rounded(pressed, radiusDp, stroke))
        addState(intArrayOf(), rounded(normal, radiusDp, stroke))
    }

    fun icon(name: String, sizeDp: Int, color: Int): TePixelIconView = TePixelIconView(activity).apply {
        setIcon(name, color)
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    }

    fun hardKey(iconName: String, color: Int, tint: Int, description: String, click: () -> Unit): View = TePixelIconView(activity).apply {
        setIcon(iconName, tint)
        background = pressed(color, palette.inset, TeTokens.R_CARD, palette.cardStroke)
        setPadding(dp(11), dp(11), dp(11), dp(11))
        contentDescription = description
        setOnClickListener { click() }
    // 48dp minimum touch target for header keys (was 46dp).
    layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
    }

    /**
     * Page bar matching the TE subpage prototypes. Optional [action] adds the teal hardware
     * plus key used by the Agent list; [leadingAction] is used by scan results.
     */
    fun header(
        title: String,
        subtitle: String,
        meta: String = "",
        onBack: (() -> Unit)? = null,
        actionIcon: String? = null,
        actionDescription: String = "",
        onAction: (() -> Unit)? = null,
    ): View = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16), dp(12), dp(16), dp(10))
        if (onBack != null) {
            addView(hardKey("back", palette.card, palette.onPage, "返回", onBack))
            addView(View(activity), LinearLayout.LayoutParams(dp(11), 1))
        }
        addView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(txt(title, 28, palette.onPage, true))
            addView(mono(subtitle, 9, palette.muted, true).apply { setPadding(0, dp(3), 0, 0) })
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (meta.isNotBlank()) {
            addView(mono(meta, 9, palette.muted, true))
        }
        if (actionIcon != null && onAction != null) {
            addView(hardKey(actionIcon, palette.tealHi, palette.inkOnSignal, actionDescription, onAction))
        }
    }

    fun textButton(label: String, primary: Boolean = false, onClick: () -> Unit): TextView =
        txt(label, 15, if (primary) palette.inkOnSignal else palette.onCard, true).apply {
            gravity = Gravity.CENTER
            background = if (primary) pressed(palette.orangeHi, palette.orange, TeTokens.R_CARD, palette.orangeLo)
            else pressed(palette.card, palette.inset, TeTokens.R_CARD, palette.cardStroke)
            setPadding(dp(12), 0, dp(12), 0)
            setOnClickListener { onClick() }
        }

    /**
     * R145: ShengTan-styled single-line input field (paper inset, rounded stroke, explicit text
     * colours). Used in app-owned dialogs/forms instead of the default system EditText chrome.
     */
    fun input(initial: String = "", hint: String = "", inputType: Int = 1, password: Boolean = false): EditText =
        EditText(activity).apply {
            setText(initial)
            this.hint = hint
            this.inputType = inputType
            setSingleLine(true)
            setTextColor(palette.onCard)
            setHintTextColor(palette.muted)
            textSize = 16f
            setPadding(dp(14), dp(12), dp(14), dp(12))
            minHeight = dp(48)
            background = rounded(palette.inset, TeTokens.R_KEY, palette.insetStroke, 1)
        }
}
