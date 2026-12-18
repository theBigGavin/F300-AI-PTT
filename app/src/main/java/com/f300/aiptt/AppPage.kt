package com.f300.aiptt

import android.app.Activity
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout

/** Shared spacing and control-size tokens. Pages must not invent their own header geometry. */
internal object AppTokens {
    const val PAGE_PADDING_H_DP = 16
    const val PAGE_PADDING_BOTTOM_DP = 12
    const val HEADER_TOP_GAP_DP = 8
    const val HEADER_HEIGHT_DP = 48
    const val BACK_WIDTH_DP = 48
    const val BACK_ICON_DP = 24
    const val PAGE_TITLE_SP = 22
    const val TRAILING_TEXT_SP = 12
    const val HEADER_ACTION_WIDTH_DP = 60
    const val HEADER_ACTION_GAP_DP = 6
    const val HEADER_ACTION_TEXT_SP = 13
    const val TOUCH_MIN_DP = 48
}

/**
 * One page shell for secondary screens: status strip, top gap, and the same back/title/trailing
 * app bar used by both Settings and the in-app key guide.
 */
internal class AppPage(
    private val activity: Activity,
    private val kit: UiKit,
    title: String,
    trailingText: String? = null,
    onBack: () -> Unit,
    agentProvider: ((Boolean) -> AgentLinkState)? = null,
) {
    val statusBar = AppStatusBar(activity, kit.palette, agentProvider)
    val root: LinearLayout = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        background = kit.gradientBackground()
        addView(statusBar, kit.linear(ViewGroup.LayoutParams.MATCH_PARENT, kit.dp(AppStatusBar.HEIGHT_DP)))
        addView(buildHeader(title, trailingText, onBack), kit.linear(ViewGroup.LayoutParams.MATCH_PARENT, kit.dp(AppTokens.HEADER_HEIGHT_DP)).apply {
            topMargin = kit.dp(AppTokens.HEADER_TOP_GAP_DP)
        })
    }

    private fun buildHeader(title: String, trailing: String?, onBack: () -> Unit): View =
        LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(kit.dp(AppTokens.PAGE_PADDING_H_DP), 0, kit.dp(AppTokens.PAGE_PADDING_H_DP), 0)
            addView(kit.icon(IconFont.ARROW_BACK, AppTokens.BACK_ICON_DP, kit.primaryText, "返回").apply {
                background = kit.ripple(kit.floating, kit.primaryText, AppShape.CONTROL)
                elevation = kit.dp(1).toFloat()
                tag = "page-back"
                setOnClickListener { onBack() }
            }, kit.linear(kit.dp(AppTokens.BACK_WIDTH_DP), kit.dp(AppTokens.HEADER_HEIGHT_DP)))
            addView(kit.text(title, AppTokens.PAGE_TITLE_SP, kit.primaryText, true).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(kit.dp(12), 0, kit.dp(8), 0)
                tag = "page-title"
            }, kit.linear(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            if (!trailing.isNullOrBlank()) {
                addView(kit.text(trailing, AppTokens.TRAILING_TEXT_SP, kit.secondaryText).apply {
                    gravity = Gravity.CENTER_VERTICAL or Gravity.END
                    tag = "page-trailing"
                }, kit.linear(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }
        }
}
