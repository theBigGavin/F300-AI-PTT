package com.f300.aiptt

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject

/**
 * Native renderer for the ShengTan Voice Surface Catalog.
 * A2UI decides which catalog component and text to draw; this class only maps validated components
 * to native Android views. No HTML/WebView/script from an Agent is executed.
 */
internal class TeA2uiRenderer(
    private val activity: Activity,
    private val store: A2uiStore,
    private val palette: TePalette = TePalettes.putty,
    private val onAction: (surfaceId: String, event: A2uiEvent) -> Unit,
    private val onStateChanged: () -> Unit = {},
) {
    private companion object {
        const val MAX_DEPTH = 12
        const val MAX_CHILDREN = 32
    }

    fun render(surfaceId: String): View? {
        val surface = store.surface(surfaceId) ?: return null
        val root = surface.components["root"] ?: return null
        return component(surfaceId, root, 0)
    }

    private fun component(surfaceId: String, c: JSONObject, depth: Int): View {
        if (depth > MAX_DEPTH) return txt("…", 14, palette.onPageSoft)
        return when (c.optString("component")) {
            "VoiceReply" -> voiceReply(surfaceId, c)
            "DraftProposal" -> draftProposal(surfaceId, c)
            "Button" -> button(surfaceId, c)
            "ChoicePicker" -> choicePicker(surfaceId, c)
            "Row" -> container(surfaceId, c, LinearLayout.HORIZONTAL, depth)
            "Column" -> container(surfaceId, c, LinearLayout.VERTICAL, depth)
            "List" -> container(surfaceId, c, if (c.optString("direction") == "horizontal") LinearLayout.HORIZONTAL else LinearLayout.VERTICAL, depth)
            else -> txt(store.text(surfaceId, c), 15, palette.onPageSoft)
        }
    }

    private fun container(surfaceId: String, c: JSONObject, orientation: Int, depth: Int): LinearLayout =
        LinearLayout(activity).apply {
            this.orientation = orientation
            val ids = c.optJSONArray("children")
            if (ids != null) for (i in 0 until minOf(ids.length(), MAX_CHILDREN)) {
                val child = store.surface(surfaceId)?.components?.get(ids.optString(i)) ?: continue
                val view = component(surfaceId, child, depth + 1)
                val isButton = child.optString("component") == "Button"
                val params = when {
                    isButton && orientation == LinearLayout.HORIZONTAL ->
                        LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(8) }
                    isButton -> LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)).apply { topMargin = dp(8) }
                    orientation == LinearLayout.HORIZONTAL ->
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8) }
                    else -> LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) }
                }
                addView(view, params)
            }
        }

    private fun button(surfaceId: String, c: JSONObject): TextView {
        val primary = c.optString("variant") == "primary"
        val child = store.surface(surfaceId)?.components?.get(c.optString("child"))
        val label = if (child != null) store.text(surfaceId, child) else ""
        if (label.isBlank()) return txt("", 15, palette.onPageSoft)
        val event = store.event(surfaceId, c.optJSONObject("action"))
        return txt(label, 15, if (primary) palette.inkOnSignal else palette.onCard, true).apply {
            gravity = Gravity.CENTER
            // No fixed width/weight here: the parent decides (full-width in Column, weighted in Row,
            // wrap in action rows). A bare 0-width weighted button inside a Column was invisible.
            minWidth = dp(48); minHeight = dp(48)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = if (primary) pressed(palette.orangeHi, palette.orange, TeTokens.R_KEY) else pressed(palette.inset, palette.cardStroke, TeTokens.R_KEY)
            setOnClickListener { if (event != null) onAction(surfaceId, event) }
            isClickable = true
            isFocusable = true
            contentDescription = label
        }
    }

    /** Lightweight native ChoicePicker: chips bound to the data model, single or multi-select. */
    private fun choicePicker(surfaceId: String, c: JSONObject): View {
        val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(2), 0, dp(2)) }
        val options = c.optJSONArray("options") ?: return row
        val valueProp = c.opt("value")
        val boundPath = (valueProp as? JSONObject)?.optString("@path").orEmpty()
        val multiple = c.optBoolean("multipleSelection", false)
        val current = store.resolve(surfaceId, valueProp)
        val selectedValues: Set<String> = A2uiSelection.read(current)
        for (i in 0 until minOf(options.length(), MAX_CHILDREN)) {
            val option = options.opt(i)
            val value = when (option) {
                is JSONObject -> option.optString("value").ifBlank { option.optString("label") }
                else -> option?.toString().orEmpty()
            }
            val label = if (option is JSONObject) option.optString("label").ifBlank { value } else value
            val selected = value in selectedValues
            row.addView(txt(label, 14, if (selected) palette.inkOnSignal else palette.onCardSoft, selected).apply {
                gravity = Gravity.CENTER; setPadding(dp(12), 0, dp(12), 0)
                minHeight = dp(48); minWidth = dp(48)
                background = if (selected) rounded(palette.orangeHi, TeTokens.R_KEY, palette.orangeLo) else rounded(palette.inset, TeTokens.R_KEY, palette.cardStroke)
                isClickable = true
                isFocusable = true
                contentDescription = if (selected) "$label，已选中" else label
                setOnClickListener {
                    // Re-read the live value at click time: several rapid selections must not build
                    // on the stale selection captured when the chips were inflated.
                    val live = store.resolve(surfaceId, valueProp)
                    val next = A2uiSelection.next(live, value, multiple)
                    if (boundPath.isNotBlank()) store.setData(surfaceId, boundPath, next)
                    store.event(surfaceId, c.optJSONObject("action"))?.let { onAction(surfaceId, it) }
                    if (boundPath.isNotBlank()) row.post { onStateChanged() }
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)).apply { marginEnd = dp(8) })
        }
        return row
    }

    private fun voiceReply(surfaceId: String, c: JSONObject): View {
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(palette.card, TeTokens.R_CARD, palette.cardStroke)
            elevation = dp(3).toFloat()
            setPadding(dp(14), dp(13), dp(14), dp(14))
        }
        val head = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(TePixelIconView(activity).apply {
            setIcon("mic", palette.inkOnSignal); background = rounded(palette.orange, TeTokens.R_KEY)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
        })
        head.addView(txt(store.text(surfaceId, c, "label").ifBlank { "声谈" }, 20, palette.onCard, true).apply {
            setPadding(dp(9), 0, dp(8), 0)
        })
        val meta = store.text(surfaceId, c, "meta").ifBlank { "本机 · 离线回复" }
        head.addView(txt(meta, 9, palette.onCardSoft, true).apply {
            setPadding(dp(6), dp(4), dp(6), dp(4)); background = rounded(palette.inset, TeTokens.R_TAG); typeface = Typeface.MONOSPACE
        })
        card.addView(head)
        card.addView(txt(store.text(surfaceId, c), 22, palette.onCard).apply {
            setLineSpacing(dp(3).toFloat(), 1f); setPadding(0, dp(10), 0, 0)
        })
        val play = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = rounded(palette.inset, TeTokens.R_CARD, palette.insetStroke)
            setPadding(dp(6), dp(6), dp(10), dp(6))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50)).apply { topMargin = dp(10) }
            setOnClickListener {
                store.event(surfaceId, c.optJSONObject("playAction"))?.let { onAction(surfaceId, it) }
            }
        }
        play.addView(TePixelIconView(activity).apply {
            val playing = store.resolve(surfaceId, c.opt("playing")) == true
            setIcon(if (playing) "pause" else "play", palette.inkOnSignal)
            background = rounded(palette.orange, TeTokens.R_KEY); setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38))
        })
        val wave = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, dp(28), 1f).apply { marginStart = dp(9); marginEnd = dp(8) }
        }
        val heights = intArrayOf(8, 18, 12, 24, 10, 20, 14, 26, 16, 10, 22, 14, 8, 18, 12, 24, 10, 16, 8, 12)
        heights.forEachIndexed { i, h ->
            wave.addView(View(activity).apply {
                background = rounded(if (i % 4 == 1) palette.orange else if (i % 4 == 3) palette.teal else palette.onCard, 1)
                layoutParams = LinearLayout.LayoutParams(dp(3), dp(h)).apply { marginEnd = dp(2) }
            })
        }
        play.addView(wave)
        play.addView(txt(store.text(surfaceId, c, "duration").ifBlank { "0:00" }, 11, palette.onCard, true).apply { typeface = Typeface.MONOSPACE })
        play.addView(txt(if (store.resolve(surfaceId, c.opt("playing")) == true) "SPEAKING" else store.text(surfaceId, c, "playLabel").ifBlank { "REPLAY" }, 9, palette.onCard, true).apply {
            typeface = Typeface.MONOSPACE; setPadding(dp(7), 0, 0, 0)
        })
        card.addView(play)
        val actions = c.optJSONArray("actions")
        if (actions != null && actions.length() > 0) {
            val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(10), 0, 0) }
            for (i in 0 until actions.length()) {
                val child = store.surface(surfaceId)?.components?.get(actions.optString(i)) ?: continue
                row.addView(component(surfaceId, child, 1))
            }
            card.addView(row)
        }
        return card
    }

    private fun draftProposal(surfaceId: String, c: JSONObject): View {
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(palette.draftProposalBg, TeTokens.R_CARD, palette.draftProposalStroke)
            elevation = dp(3).toFloat(); setPadding(dp(14), dp(13), dp(14), dp(14))
        }
        val head = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(TePixelIconView(activity).apply {
            setIcon("edit", palette.inkOnSignal); background = rounded(palette.orange, TeTokens.R_KEY)
            setPadding(dp(8), dp(8), dp(8), dp(8)); layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
        })
        val titles = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(9), 0, 0, 0) }
        titles.addView(txt(store.text(surfaceId, c, "title").ifBlank { "草稿建议" }, 16, palette.draftProposalTitle, true))
        val note = store.text(surfaceId, c, "note")
        if (note.isNotBlank()) titles.addView(txt(note, 11, palette.draftProposalNote).apply { setPadding(0, dp(3), 0, 0) })
        head.addView(titles)
        card.addView(head)
        card.addView(txt(store.text(surfaceId, c), 22, palette.draftProposalText).apply {
            background = rounded(palette.draftProposalField, TeTokens.R_CARD); setPadding(dp(14), dp(11), dp(14), dp(12))
            setLineSpacing(dp(3).toFloat(), 1f)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(11) }
        })
        val actions = c.optJSONArray("actions")
        if (actions != null && actions.length() > 0) {
            val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(10), 0, 0) }
            for (i in 0 until actions.length()) {
                val child = store.surface(surfaceId)?.components?.get(actions.optString(i)) ?: continue
                row.addView(component(surfaceId, child, 1))
            }
            card.addView(row)
        }
        return card
    }

    private fun txt(value: String, sp: Int, color: Int, medium: Boolean = false): TextView = TextView(activity).apply {
        text = value; textSize = sp.toFloat(); setTextColor(color)
        typeface = Typeface.create(if (medium) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
        setLineSpacing(0f, 1.15f)
    }

    private fun rounded(color: Int, radiusDp: Int, stroke: Int? = null): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE; setColor(color); cornerRadius = dp(radiusDp).toFloat()
        if (stroke != null) setStroke(dp(1), stroke)
    }

    private fun pressed(normal: Int, pressed: Int, radiusDp: Int): android.graphics.drawable.StateListDrawable =
        android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), rounded(pressed, radiusDp))
            addState(intArrayOf(), rounded(normal, radiusDp))
        }

    private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density).toInt()
}
