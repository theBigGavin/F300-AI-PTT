package com.f300.aiptt

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

private typealias LayoutParams = ViewGroup.LayoutParams

class VoiceUi(private val activity: Activity, private val listener: Listener) {
    interface Listener {
        fun onPttDown()
        fun onPttUp()
        fun onPrimary()
        fun onSecondary()
        fun onSecondaryLong()
        fun onSelectSegment(index: Int)
        fun onDeleteSelected()
        fun onAppendSegment()
        fun onRerecordAll()
        fun onUndo()
    }

    private val background = Color.parseColor("#0B1211")
    private val surface = Color.parseColor("#141E1C")
    private val raised = Color.parseColor("#1B2926")
    private val accent = Color.parseColor("#70E1BC")
    private val accentDark = Color.parseColor("#173D34")
    private val primaryText = Color.parseColor("#F2F7F5")
    private val secondaryText = Color.parseColor("#9BAFAA")
    private val warning = Color.parseColor("#F4C77A")
    private val error = Color.parseColor("#FF8E86")

    private lateinit var statusTitle: TextView
    private lateinit var statusDetail: TextView
    private lateinit var pulse: PulseView
    private lateinit var content: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var primaryButton: TextView
    private lateinit var secondaryButton: TextView
    private lateinit var recordButton: LinearLayout
    private lateinit var recordTitle: TextView
    private lateinit var recordSubtitle: TextView
    val view: View

    init {
        view = buildRoot()
    }

    private fun buildRoot(): View {
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(this@VoiceUi.background)
            setPadding(dp(18), dp(14), dp(18), dp(14))
        }
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(2), 0, 0, dp(10))
        }
        header.addView(text("声谈", 25, primaryText, true))
        header.addView(text("F300  ·  离线语音  ·  确认后才发送", 12, secondaryText).apply {
            setPadding(0, dp(2), 0, 0)
        })
        root.addView(header, linear(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val statusCard = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(surface, 22)
            setPadding(dp(14), dp(12), dp(16), dp(12))
        }
        pulse = PulseView(activity)
        statusCard.addView(pulse, LinearLayout.LayoutParams(dp(66), dp(66)))
        val statusCopy = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), 0, 0, 0)
        }
        statusTitle = text("正在准备", 21, primaryText, true)
        statusDetail = text("首次启动需要加载离线模型", 13, secondaryText).apply {
            setPadding(0, dp(5), 0, 0)
        }
        statusCopy.addView(statusTitle)
        statusCopy.addView(statusDetail)
        statusCard.addView(statusCopy, linear(0, LayoutParams.WRAP_CONTENT, 1f))
        root.addView(statusCard, linear(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        scroll = ScrollView(activity).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            setPadding(0, dp(12), 0, dp(8))
        }
        content = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, linear(LayoutParams.MATCH_PARENT, 0, 1f))

        val actions = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        secondaryButton = actionButton("B · 返回", false)
        secondaryButton.setOnClickListener { listener.onSecondary() }
        secondaryButton.setOnLongClickListener {
            listener.onSecondaryLong()
            true
        }
        primaryButton = actionButton("A · 确认", true)
        primaryButton.setOnClickListener { listener.onPrimary() }
        actions.addView(secondaryButton, linear(0, dp(54), 1f).apply { marginEnd = dp(8) })
        actions.addView(primaryButton, linear(0, dp(54), 1f).apply { marginStart = dp(8) })
        root.addView(actions)

        recordButton = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = ripple(accentDark, accent, 22)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            isEnabled = false
            setOnTouchListener { view, event ->
                if (!view.isEnabled) return@setOnTouchListener true
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        view.parent.requestDisallowInterceptTouchEvent(true)
                        view.isPressed = true
                        listener.onPttDown()
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        view.isPressed = false
                        listener.onPttUp()
                    }
                }
                true
            }
        }
        val recordIcon = PulseView(activity).apply {
            setState(accent, false)
        }
        recordButton.addView(recordIcon, LinearLayout.LayoutParams(dp(48), dp(48)))
        val recordCopy = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(12), 0, 0, 0)
        }
        recordTitle = text("按住说话", 19, primaryText, true)
        recordSubtitle = text("松开识别  ·  不会自动发送", 12, secondaryText)
        recordCopy.addView(recordTitle)
        recordCopy.addView(recordSubtitle)
        recordButton.addView(recordCopy)
        root.addView(recordButton, linear(LayoutParams.MATCH_PARENT, dp(76)).apply { topMargin = dp(10) })
        return root
    }

    fun setStatus(title: String, detail: String, tone: String = "normal", animate: Boolean = false) {
        statusTitle.text = title
        statusDetail.text = detail
        val color = when (tone) {
            "warning" -> warning
            "error" -> error
            else -> accent
        }
        statusTitle.setTextColor(if (tone == "error") error else primaryText)
        pulse.setState(color, animate)
    }

    fun setActions(primary: String, primaryEnabled: Boolean, secondary: String, secondaryEnabled: Boolean = true) {
        primaryButton.text = primary
        primaryButton.isEnabled = primaryEnabled
        primaryButton.alpha = if (primaryEnabled) 1f else 0.38f
        secondaryButton.text = secondary
        secondaryButton.isEnabled = secondaryEnabled
        secondaryButton.alpha = if (secondaryEnabled) 1f else 0.38f
    }

    fun setRecording(recording: Boolean) {
        recordTitle.text = if (recording) "正在聆听…" else "按住说话"
        recordSubtitle.text = if (recording) "松开结束，最长 60 秒" else "松开识别  ·  不会自动发送"
        recordButton.background = ripple(if (recording) Color.parseColor("#56302E") else accentDark, if (recording) error else accent, 22)
        pulse.setState(if (recording) error else accent, recording)
    }

    fun setRecordEnabled(enabled: Boolean, reason: String = "松开识别  ·  不会自动发送") {
        recordButton.isEnabled = enabled
        recordButton.alpha = if (enabled) 1f else 0.45f
        recordSubtitle.text = reason
    }

    fun showLoading(message: String) {
        replaceContent()
        addHero("本地语音引擎", message, "ASR + TTS 均在本机运行")
        setActions("正在初始化", false, "请稍候", false)
        setRecordEnabled(false, "模型加载完成后可用")
    }

    fun showHome(messages: List<ChatMessage>, notice: String = "") {
        replaceContent()
        if (notice.isNotBlank()) addNotice(notice, error)
        if (messages.isEmpty()) {
            addHero("从一个问题开始", "按住下方区域或 PTT 说话。识别后会先形成草稿，由你检查并确认。", "无需输入法")
        } else {
            addLabel("最近对话")
            messages.takeLast(10).forEach { message ->
                addMessage(message.role == "user", message.content)
            }
            addHint("新录音会先生成草稿，不会打断历史记录。")
        }
        setActions("A · 重播回答", messages.any { it.role == "assistant" }, "B · 新建对话", messages.isNotEmpty())
        setRecordEnabled(true)
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    fun showDraft(draft: Draft, canUndo: Boolean, notice: String = "") {
        replaceContent()
        addNotice("草稿尚未发送  ·  请检查识别内容", warning)
        if (notice.isNotBlank()) addNotice(notice, accent)
        addLabel("你的草稿")
        draft.segments.forEachIndexed { index, segment -> addSegment(index, segment, false, false) }
        addHint("A 确认发送  ·  B 语音修改  ·  长按 B 放弃")
        if (canUndo) addInlineAction("撤销上次修改") { listener.onUndo() }
        setActions("A · 确认发送", !draft.isBlank(), "B · 修改草稿")
        setRecordEnabled(true, "按住 PTT 可全部重说")
    }

    fun showEdit(draft: Draft, selected: Int, canUndo: Boolean) {
        replaceContent()
        addNotice("语音编辑模式  ·  点选一段后重说", accent)
        addLabel("选择要修改的片段")
        draft.segments.forEachIndexed { index, segment ->
            addSegment(index, segment, true, index == selected)
        }
        val grid = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        grid.addView(inlineButton("追加一段") { listener.onAppendSegment() }, linear(0, dp(48), 1f).apply { marginEnd = dp(5) })
        grid.addView(inlineButton("删除选中") { listener.onDeleteSelected() }, linear(0, dp(48), 1f).apply { marginStart = dp(5) })
        content.addView(grid, linear(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        addInlineAction("全部重说") { listener.onRerecordAll() }
        if (canUndo) addInlineAction("撤销上次修改") { listener.onUndo() }
        addHint(if (selected >= 0) "已选第 ${selected + 1} 段；按住 PTT 说出替换内容。" else "也可以直接追加；任何修改都会先显示预览。")
        setActions("A · 完成修改", true, "B · 返回草稿")
        setRecordEnabled(true, if (selected >= 0) "按住说话，替换选中段" else "按住说话，追加一段")
    }

    fun showPreview(preview: DraftPreview) {
        replaceContent()
        addNotice("修改预览  ·  原稿尚未改变", warning)
        addLabel(preview.title)
        addTextCard("修改前", preview.before.text().ifBlank { "（空）" }, false)
        addTextCard("修改后", preview.after.text().ifBlank { "（空，将清空草稿）" }, true)
        addHint("A 应用修改  ·  B 取消并保留原稿")
        setActions("A · 应用修改", true, "B · 取消修改")
        setRecordEnabled(false, "请先确认或取消本次修改")
    }

    fun showConfirm(title: String, message: String, confirm: String) {
        replaceContent()
        addHero(title, message, "此操作需要明确确认")
        setActions(confirm, true, "B · 保留并返回")
        setRecordEnabled(false, "请先处理当前确认")
    }

    private fun replaceContent() {
        content.removeAllViews()
    }

    private fun addLabel(value: String) {
        content.addView(text(value, 13, secondaryText, true).apply {
            setPadding(dp(4), dp(4), 0, dp(8))
        })
    }

    private fun addHero(title: String, body: String, foot: String) {
        val card = card(surface, 20)
        card.addView(text(title, 21, primaryText, true))
        card.addView(text(body, 17, primaryText).apply {
            setLineSpacing(0f, 1.18f)
            setPadding(0, dp(12), 0, dp(12))
        })
        card.addView(text(foot, 12, accent, true))
        content.addView(card, cardParams())
    }

    private fun addMessage(isUser: Boolean, value: String) {
        addTextCard(if (isUser) "你" else "AI", value, !isUser)
    }

    private fun addTextCard(label: String, value: String, highlighted: Boolean) {
        val card = card(if (highlighted) raised else surface, 18)
        card.addView(text(label, 12, if (highlighted) accent else secondaryText, true))
        card.addView(text(value, 17, primaryText).apply {
            setLineSpacing(0f, 1.15f)
            setPadding(0, dp(6), 0, 0)
        })
        content.addView(card, cardParams())
    }

    private fun addSegment(index: Int, value: String, clickable: Boolean, selected: Boolean) {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            background = ripple(if (selected) accentDark else surface, if (selected) accent else secondaryText, 16)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            if (clickable) {
                isClickable = true
                setOnClickListener { listener.onSelectSegment(index) }
            }
        }
        row.addView(text("%02d".format(index + 1), 13, if (selected) accent else secondaryText, true).apply {
            setPadding(0, dp(3), dp(12), 0)
        })
        row.addView(text(value, 17, primaryText).apply { setLineSpacing(0f, 1.12f) }, linear(0, LayoutParams.WRAP_CONTENT, 1f))
        content.addView(row, cardParams())
    }

    private fun addNotice(value: String, color: Int) {
        content.addView(text(value, 13, color, true).apply {
            background = rounded(raised, 12, color)
            setPadding(dp(12), dp(9), dp(12), dp(9))
        }, cardParams())
    }

    private fun addHint(value: String) {
        content.addView(text(value, 13, secondaryText).apply {
            setPadding(dp(5), dp(10), dp(5), dp(6))
            setLineSpacing(0f, 1.12f)
        })
    }

    private fun addInlineAction(value: String, action: () -> Unit) {
        content.addView(inlineButton(value, action), linear(LayoutParams.MATCH_PARENT, dp(46)).apply { topMargin = dp(7) })
    }

    private fun inlineButton(value: String, action: () -> Unit): TextView = text(value, 14, accent, true).apply {
        gravity = Gravity.CENTER
        background = ripple(raised, accent, 14)
        setOnClickListener { action() }
    }

    private fun actionButton(value: String, primary: Boolean): TextView = text(value, 15, if (primary) background else primaryText, true).apply {
        gravity = Gravity.CENTER
        background = ripple(if (primary) accent else raised, if (primary) Color.WHITE else secondaryText, 16)
    }

    private fun card(color: Int, radius: Int): LinearLayout = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(color, radius)
        setPadding(dp(15), dp(13), dp(15), dp(13))
    }

    private fun cardParams(): LinearLayout.LayoutParams = linear(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
        bottomMargin = dp(8)
    }

    private fun text(value: String, size: Int, color: Int, medium: Boolean = false): TextView = TextView(activity).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(color)
        typeface = Typeface.create(if (medium) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
        includeFontPadding = false
    }

    private fun rounded(color: Int, radiusDp: Int, stroke: Int? = null): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
        if (stroke != null) setStroke(dp(1), withAlpha(stroke, 65))
    }

    private fun ripple(color: Int, rippleColor: Int, radiusDp: Int): RippleDrawable {
        val shape = rounded(color, radiusDp)
        return RippleDrawable(ColorStateList.valueOf(withAlpha(rippleColor, 45)), shape, rounded(Color.WHITE, radiusDp))
    }

    private fun withAlpha(color: Int, alpha: Int): Int = Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
    private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density).toInt()
    private fun linear(width: Int, height: Int, weight: Float = 0f): LinearLayout.LayoutParams = LinearLayout.LayoutParams(width, height, weight)

}
