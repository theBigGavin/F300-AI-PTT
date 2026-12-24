package com.f300.aiptt

import android.app.Activity
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** TE-native hardware key guide, also used as the first-run confirmation-before-send lesson. */
class TeKeyGuideActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val palette = TePalettes.of(this)
        val ui = TeUiKit(this, palette)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ui.pageBackground()
            tag = "te-key-guide"
        }
        root.addView(ui.header("按键说明", "F300 HARDWARE KEY MAP", "06 KEYS / 03 GROUPS", onBack = { finish() }))
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val map = TeKeyMapView(this, palette)
        content.addView(map, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(292)))
        val legends = listOf(
            Legend("1", palette.orange, TeTokens.INK, "PTT", "按住说话，松开写入草稿。", " 只在按住时采集；松开后仍可修改或撤销。"),
            Legend("2", palette.teal, TeTokens.INK, "B · 中键", "发送。", " 发送当前草稿；语音和识别结果永远不会自动触发。"),
            Legend("3", palette.yellow, TeTokens.INK, "A · 下键", "删除。", " 有选区删除选中文字；无选区删除光标前一个字。长按可连续删除，一次撤销恢复整段。"),
            Legend("4", 0xFFE6E2D8.toInt(), TeTokens.INK, "VOL ＋ / －", "音量。", " 播报时调节媒体音量；也可在设置里试听。"),
            Legend("5", palette.dock, palette.onDock, "POWER", "电源键。", " 短按锁屏 / 唤醒；长按由系统管理电源。"),
        )
        legends.forEachIndexed { index, item ->
            content.addView(legendRow(ui, palette, item), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = if (index == 0) ui.dp(10) else ui.dp(7)
            })
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true; isVerticalScrollBarEnabled = false
            setPadding(ui.dp(16), 0, ui.dp(16), ui.dp(12))
        }
        scroll.addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        FontScale.apply(root, AppPreferences.font(this).scale)
        setContentView(root)
    }

    private data class Legend(val number: String, val color: Int, val tint: Int, val key: String, val lead: String, val rest: String)

    private fun legendRow(ui: TeUiKit, p: TePalette, item: Legend): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        background = ui.rounded(p.card, TeTokens.R_CARD, p.cardStroke)
        setPadding(ui.dp(9), ui.dp(8), ui.dp(10), ui.dp(8))
        addView(ui.txt(item.number, 11, item.tint, true).apply {
            gravity = Gravity.CENTER
            background = ui.rounded(item.color, TeTokens.R_ROUND, if (item.number == "4") p.cardStroke else null)
        }, LinearLayout.LayoutParams(ui.dp(23), ui.dp(23)))
        addView(ui.txt(item.key, 11, p.onCard, true).apply {
            gravity = Gravity.CENTER_VERTICAL
            minWidth = ui.dp(64)
        }, LinearLayout.LayoutParams(ui.dp(64), ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = ui.dp(8); marginEnd = ui.dp(4) })
        val text = SpannableString(item.lead + item.rest)
        text.setSpan(StyleSpan(Typeface.BOLD), 0, item.lead.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        addView(ui.txt(text as CharSequence, 12.5f, p.onCard).apply { setLineSpacing(ui.dp(2).toFloat(), 1f) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }
}

/** Schematic drawn with native Canvas paths; no bitmap or WebView is involved. */
private class TeKeyMapView(context: Activity, private val palette: TePalette) : View(context) {
    private val d = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private fun dp(v: Float): Float = v * d

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat(); val h = height.toFloat()
        val pad = dp(1f)
        fill.color = 0xFF1A1D19.toInt(); fill.style = Paint.Style.FILL
        canvas.drawRoundRect(RectF(pad, pad, w - pad, h - pad), dp(8f), dp(8f), fill)
        text.typeface = Typeface.create("monospace", Typeface.BOLD)
        text.textSize = dp(8f); text.color = 0xFF9BA294.toInt(); text.textAlign = Paint.Align.LEFT
        canvas.drawText("SCHEMATIC / FRONT VIEW", dp(15f), dp(22f), text)
        text.color = palette.orangeHi; text.textAlign = Paint.Align.RIGHT
        canvas.drawText("声谈 · F300", w - dp(15f), dp(22f), text)

        val cx = w / 2f
        val body = RectF(cx - dp(96f), dp(46f), cx + dp(96f), dp(278f))
        fill.color = 0xFF0C0E0C.toInt(); canvas.drawRoundRect(RectF(body.left - dp(2f), body.top + dp(5f), body.right + dp(2f), body.bottom + dp(5f)), dp(28f), dp(28f), fill)
        fill.color = palette.card; fill.style = Paint.Style.FILL
        canvas.drawRoundRect(body, dp(28f), dp(28f), fill)
        fill.color = palette.cardStroke
        canvas.drawRoundRect(body, dp(28f), dp(28f), stroke(palette.insetStroke, 1.2f))

        // Dark glass screen with the orange brand tile and wordmark.
        val screen = RectF(cx - dp(74f), dp(69f), cx + dp(74f), dp(173f))
        fill.color = 0xFF1A1D19.toInt(); canvas.drawRoundRect(screen, dp(10f), dp(10f), fill)
        val logo = RectF(cx - dp(19f), dp(81f), cx + dp(19f), dp(119f))
        fill.color = palette.orange; canvas.drawRoundRect(logo, dp(7f), dp(7f), fill)
        drawPixelIcon(canvas, TeIcons.mic, cx - dp(10f), dp(90f), dp(20f), palette.inkOnSignal)
        text.color = palette.onDock; text.textSize = dp(19f); text.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); text.textAlign = Paint.Align.CENTER
        canvas.drawText("声谈", cx, dp(145f), text)
        val wave = intArrayOf(4, 10, 7, 13, 8, 11, 5, 9, 4)
        val colors = intArrayOf(palette.orangeHi, palette.teal, palette.yellow, palette.teal)
        val startX = cx - dp(24f)
        for (i in wave.indices) {
            val x = startX + i * dp(6f)
            fill.color = colors[i % colors.size]
            canvas.drawRoundRect(RectF(x, dp(164f) - dp(wave[i].toFloat() / 2f), x + dp(3.2f), dp(164f) + dp(wave[i].toFloat() / 2f)), dp(1.6f), dp(1.6f), fill)
        }
        // Speaker slot and chin.
        fill.color = 0xFFB8B6AD.toInt()
        canvas.drawRoundRect(RectF(cx - dp(26f), dp(250f), cx + dp(26f), dp(254f)), dp(2f), dp(2f), fill)

        // Hardware keys sit on the physical sides of the F300 body.
        key(canvas, RectF(body.left - dp(14f), dp(111f), body.left + dp(5f), dp(159f)), palette.orange, "PTT", palette.inkOnSignal, 8f, vertical = true)
        key(canvas, RectF(body.left - dp(12f), dp(164f), body.left + dp(5f), dp(198f)), palette.teal, "B", palette.inkOnSignal, 7f, vertical = true)
        key(canvas, RectF(body.left - dp(12f), dp(207f), body.left + dp(5f), dp(242f)), palette.yellow, "A", palette.inkOnSignal, 7f, vertical = true)
        // The volume symbols sit on the palette.card keycaps. In GRAPHITE those keycaps are dark,
        // so inkOnSignal (dark ink) was invisible (~1.17:1); onCard is cream there and dark ink in
        // PUTTY, keeping both themes readable.
        key(canvas, RectF(body.right - dp(5f), dp(128f), body.right + dp(14f), dp(164f)), palette.card, "＋", palette.onCard, 7f, vertical = false)
        key(canvas, RectF(body.right - dp(5f), dp(169f), body.right + dp(14f), dp(205f)), palette.card, "－", palette.onCard, 7f, vertical = false)
        key(canvas, RectF(cx - dp(17f), dp(36f), cx + dp(17f), dp(55f)), palette.dock, "PWR", palette.onDock, 6f, vertical = false)

        callout(canvas, body.left - dp(27f), dp(135f), "1", palette.orange, palette.inkOnSignal)
        callout(canvas, body.left - dp(27f), dp(181f), "2", palette.teal, palette.inkOnSignal)
        callout(canvas, body.left - dp(27f), dp(224f), "3", palette.yellow, palette.inkOnSignal)
        callout(canvas, body.right + dp(28f), dp(173f), "4", 0xFFE6E2D8.toInt(), palette.inkOnSignal)
        callout(canvas, cx + dp(44f), dp(38f), "5", palette.dock, palette.onDock)
    }

    private fun stroke(color: Int, widthDp: Float): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; this.color = color; strokeWidth = dp(widthDp)
    }

    private fun key(canvas: Canvas, rect: RectF, color: Int, label: String, tint: Int, radius: Float, vertical: Boolean) {
        fill.color = 0x55000000; canvas.drawRoundRect(RectF(rect.left, rect.top + dp(2f), rect.right, rect.bottom + dp(2f)), dp(radius), dp(radius), fill)
        fill.color = color; canvas.drawRoundRect(rect, dp(radius), dp(radius), fill)
        text.color = tint; text.textAlign = Paint.Align.CENTER; text.typeface = Typeface.create("monospace", Typeface.BOLD)
        text.textSize = if (label == "PWR") dp(5.6f) else if (label.length >= 3) dp(8f) else dp(11f)
        if (vertical && label.length >= 3) {
            canvas.save(); canvas.rotate(-90f, rect.centerX(), rect.centerY())
            canvas.drawText(label, rect.centerX(), rect.centerY() + text.textSize * 0.36f, text)
            canvas.restore()
        } else if (vertical) {
            canvas.drawText(label, rect.left + (rect.width() - dp(1f)) / 2f, rect.centerY() + text.textSize * 0.36f, text)
        } else {
            canvas.drawText(label, rect.centerX(), rect.centerY() + text.textSize * 0.36f, text)
        }
    }

    private fun callout(canvas: Canvas, x: Float, y: Float, value: String, color: Int, tint: Int) {
        val r = dp(9f)
        fill.color = color; canvas.drawCircle(x, y, r, fill)
        text.color = tint; text.textAlign = Paint.Align.CENTER; text.typeface = Typeface.create("monospace", Typeface.BOLD); text.textSize = dp(8.5f)
        canvas.drawText(value, x, y + dp(3f), text)
    }

    private fun drawPixelIcon(canvas: Canvas, rows: Array<String>, left: Float, top: Float, size: Float, color: Int) {
        val cell = size / 12f
        fill.color = color; fill.style = Paint.Style.FILL
        for (y in rows.indices) for (x in rows[y].indices) {
            if (rows[y][x] == '#') canvas.drawRect(left + x * cell, top + y * cell, left + (x + 1) * cell, top + (y + 1) * cell, fill)
        }
    }
}
