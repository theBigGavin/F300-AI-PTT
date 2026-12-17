package com.f300.aiptt

import android.app.Activity
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView

/** Storage-free Home UI shown before credential-encrypted data becomes available. */
internal object DirectBootSplash {
    fun shouldWaitForUnlock(kioskBuild: Boolean, userUnlocked: Boolean): Boolean =
        kioskBuild && !userUnlocked

    fun show(activity: Activity) {
        val palette = ThemePalettes.dark
        val density = activity.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        fun text(value: String, size: Float, color: Int) = TextView(activity).apply {
            text = value
            textSize = size
            setTextColor(color)
            gravity = Gravity.CENTER
        }

        KioskController.applySystemUi(activity, true)
        activity.window.statusBarColor = palette.background
        activity.window.navigationBarColor = palette.background
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(palette.background)
            setPadding(dp(28), dp(28), dp(28), dp(28))
        }
        content.addView(ImageView(activity).apply {
            setImageResource(R.drawable.ic_launcher)
            contentDescription = "声谈"
        }, LinearLayout.LayoutParams(dp(92), dp(92)).apply { bottomMargin = dp(18) })
        content.addView(text("声谈", 34f, palette.primaryText))
        content.addView(text("正在安全启动", 17f, palette.accent), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(14) })
        content.addView(ProgressBar(activity).apply {
            isIndeterminate = true
            indeterminateTintList = ColorStateList.valueOf(palette.accent)
        }, LinearLayout.LayoutParams(dp(130), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(24)
        })
        content.addView(text("离线语音 · 本机处理", 13f, palette.secondaryText), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(18) })
        activity.setContentView(content)
    }
}
