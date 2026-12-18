package com.f300.aiptt

import android.app.Activity
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Native TE main screen. This is the app shell; assistant replies inside [thread] are rendered
 * by TeA2uiRenderer from A2UI surfaces, while user text/draft stay fixed app code.
 */
internal class TeMainScreen(
    private val activity: Activity,
    private val listener: Listener,
    private val store: A2uiStore,
) {
    interface Listener {
        fun onAgentClick()
        fun onKeysClick()
        fun onSettingsClick()
        fun onPttDown()
        fun onPttUp()
        fun onDelete()
        fun onSend()
        fun onReplay()
        fun onNewChat()
        fun onSurfaceAction(surfaceId: String, event: A2uiEvent)
    }

    val root: LinearLayout = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(TeTokens.PUTTY_LIGHT, TeTokens.PUTTY_DEEP))
    }
    private val thread = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(8), dp(18), 0) }
    private val draftView = TextView(activity)
    private val agentView = TextView(activity)
    private val renderer = TeA2uiRenderer(activity, store) { id, event -> listener.onSurfaceAction(id, event) }

    init {
        root.addView(statusBar())
        root.addView(header())
        root.addView(agentLine())
        root.addView(thread, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(actions())
        root.addView(draftDock())
    }

    fun clearThread() = thread.removeAllViews()

    fun addUserMessage(text: String) {
        thread.addView(TextView(activity).apply {
            this.text = text; textSize = 22f; setTextColor(TeTokens.CREAM); setBackgroundColor(TeTokens.INK)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(15), dp(9), dp(15), dp(10)); setLineSpacing(dp(2).toFloat(), 1f)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.END; bottomMargin = dp(12); leftMargin = dp(48)
        })
    }

    /** Rebuilds A2UI surfaces in order and keeps plain user text untouched. */
    fun renderSurfaces() {
        for (i in thread.childCount - 1 downTo 0) {
            val child = thread.getChildAt(i)
            if (child.tag == "a2ui") thread.removeViewAt(i)
        }
        for (surface in store.surfaces()) {
            val view = renderer.render(surface.id) ?: continue
            view.tag = "a2ui"
            thread.addView(view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) })
        }
    }

    fun setDraft(text: String) {
        draftView.text = text.ifBlank { "按住左侧 PTT 说话" }
        draftView.setTextColor(if (text.isBlank()) TeTokens.CREAM_DIM else TeTokens.CREAM)
    }

    fun setCurrentAgent(name: String, id: String) { agentView.text = "● $name  $id  ▾" }

    private fun statusBar(): View = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16), dp(6), dp(16), dp(4))
        addView(mono("F300 // 声谈", 9, TeTokens.INK_SOFT).apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) })
        addView(mono("WIFI", 9, TeTokens.INK_SOFT).apply { setPadding(dp(6), 0, dp(6), 0) })
        addView(icon("signal", 16, TeTokens.INK)); addView(mono("4G", 9, TeTokens.INK_SOFT).apply { setPadding(dp(3), 0, dp(6), 0) })
        addView(icon("battery", 17, TeTokens.INK)); addView(mono("84%", 9, TeTokens.INK, true).apply { setPadding(dp(3), 0, 0, 0) })
    }

    private fun header(): View = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(18), dp(4), dp(18), dp(10))
        addView(TePixelIconView(activity).apply {
            setIcon("mic", TeTokens.INK); background = rounded(TeTokens.ORANGE_HI, TeTokens.R_CARD); setPadding(dp(10), dp(10), dp(10), dp(10))
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        addView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(10), 0, 0, 0)
            addView(txt("声谈", 31, TeTokens.INK, true))
            addView(mono("OFFLINE VOICE / F300 / REV 3.16", 9, TeTokens.MUTED, true).apply { setPadding(0, dp(4), 0, 0) })
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(hardKey("keys", TeTokens.CREAM, TeTokens.INK) { listener.onKeysClick() })
        addView(hardKey("sliders", TeTokens.TEAL_HI, TeTokens.INK) { listener.onSettingsClick() }.apply { (layoutParams as? LinearLayout.LayoutParams)?.marginStart = dp(8) })
    }

    private fun agentLine(): View = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(18), 0, dp(18), dp(8))
        addView(mono("CH.01", 9, TeTokens.CREAM, true).apply {
            background = rounded(TeTokens.INK, TeTokens.R_TAG); setPadding(dp(6), dp(4), dp(6), dp(4))
        })
        addView(txt("当前对话", 11, TeTokens.INK_SOFT, true).apply { setPadding(dp(8), 0, 0, 0) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(agentView.apply {
            textSize = 11f; setTextColor(TeTokens.INK); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            background = rounded(TeTokens.CREAM, TeTokens.R_KEY, TeTokens.PUTTY_DEEP); setPadding(dp(8), dp(5), dp(8), dp(5))
            setOnClickListener { listener.onAgentClick() }
        })
    }

    private fun actions(): View = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL; setPadding(dp(18), dp(2), dp(18), dp(8))
        addView(actionButton("play", TeTokens.ORANGE, "重播") { listener.onReplay() }, LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginEnd = dp(8) })
        addView(actionButton("plus", TeTokens.TEAL, "新建对话") { listener.onNewChat() }, LinearLayout.LayoutParams(0, dp(40), 1f))
    }

    private fun actionButton(iconName: String, color: Int, label: String, click: () -> Unit): View = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; background = rounded(TeTokens.CREAM, TeTokens.R_CARD, TeTokens.CREAM_DIM)
        addView(TePixelIconView(activity).apply { setIcon(iconName, color); layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)) })
        addView(txt(label, 15, TeTokens.INK, true).apply { setPadding(dp(6), 0, 0, 0) })
        setOnClickListener { click() }
    }

    private fun draftDock(): View = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL; background = rounded(TeTokens.GRAPHITE_2, TeTokens.R_CARD, TeTokens.GRAPHITE)
        setPadding(dp(13), dp(9), dp(13), dp(9))
        (layoutParams as? LinearLayout.LayoutParams)?.let { it.leftMargin = dp(12); it.rightMargin = dp(12); it.bottomMargin = dp(8) }
        addView(LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(mono("DRAFT // 草稿", 10, TeTokens.CREAM, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(mono("B SEND · A DEL", 9, TeTokens.CREAM_DIM))
        })
        draftView.apply {
            textSize = 21f; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); setLineSpacing(dp(2).toFloat(), 1f)
            setBackground(rounded(TeTokens.GRAPHITE, TeTokens.R_CARD)); setPadding(dp(12), dp(11), dp(12), dp(11))
            setOnClickListener { listener.onPttDown() }
        }.also { addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)).apply { topMargin = dp(7) }) }
        addView(LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(7), 0, 0)
            addView(keycap("PTT", TeTokens.ORANGE_HI, TeTokens.INK) { listener.onPttDown() })
            addView(keycap("B", TeTokens.TEAL_HI, TeTokens.INK) { listener.onSend() }.apply { (layoutParams as? LinearLayout.LayoutParams)?.marginStart = dp(7) })
            addView(keycap("A", TeTokens.YELLOW_HI, TeTokens.INK) { listener.onDelete() }.apply { (layoutParams as? LinearLayout.LayoutParams)?.marginStart = dp(7) })
        })
    }

    private fun hardKey(iconName: String, color: Int, tint: Int, click: () -> Unit): View = TePixelIconView(activity).apply {
        setIcon(iconName, tint); background = rounded(color, TeTokens.R_CARD, TeTokens.PUTTY_DEEP); setPadding(dp(11), dp(11), dp(11), dp(11)); setOnClickListener { click() }
    }.also { it.layoutParams = LinearLayout.LayoutParams(dp(46), dp(46)) }

    private fun keycap(label: String, color: Int, tint: Int, click: () -> Unit): TextView = mono(label, 10, tint, true).apply {
        gravity = Gravity.CENTER; background = rounded(color, TeTokens.R_KEY, TeTokens.INK); setPadding(dp(10), 0, dp(10), 0)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(25)); setOnClickListener { click() }
    }

    private fun icon(name: String, sizeDp: Int, color: Int): TePixelIconView = TePixelIconView(activity).apply {
        setIcon(name, color); layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    }
    private fun txt(value: String, sp: Int, color: Int, medium: Boolean = false): TextView = TextView(activity).apply {
        text = value; textSize = sp.toFloat(); setTextColor(color); includeFontPadding = false
        typeface = Typeface.create(if (medium) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
    }
    private fun mono(value: String, sp: Int, color: Int, medium: Boolean = false): TextView = txt(value, sp, color, medium).apply { typeface = Typeface.create(if (medium) "monospace" else "monospace", Typeface.NORMAL) }
    private fun rounded(color: Int, radiusDp: Int, stroke: Int? = null): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE; setColor(color); cornerRadius = dp(radiusDp).toFloat(); if (stroke != null) setStroke(dp(1), stroke)
    }
    private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density).toInt()
}
