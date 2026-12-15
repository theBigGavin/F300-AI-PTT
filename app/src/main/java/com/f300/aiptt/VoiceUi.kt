package com.f300.aiptt

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.view.WindowManager

private typealias LayoutParams = ViewGroup.LayoutParams

class VoiceUi(private val activity: Activity, private val listener: Listener) {
    interface Listener {
        fun onPttDown()
        fun onPttUp()
        fun onDelete()
        fun onSend()
        fun onUndo()
        fun onReplayLast()
        fun onNewChat()
        fun onConfirmNewChat()
        fun onCancelNewChat()
        fun onCancelSending()
        fun onStopSpeaking()
        fun onShowKeyGuide()
        fun onDismissKeyGuide()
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
    private lateinit var modeBadge: TextView
    private lateinit var pulse: PulseView
    private lateinit var content: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var conversationActions: LinearLayout
    private lateinit var composer: EditText
    private lateinit var undoButton: TextView
    private lateinit var deleteButton: TextView
    private lateinit var sendButton: TextView
    private lateinit var recordButton: LinearLayout
    private lateinit var recordTitle: TextView
    private lateinit var recordSubtitle: TextView
    private lateinit var recordingOverlay: View
    private lateinit var recordingTitle: TextView
    private lateinit var recordingDetail: TextView
    private lateinit var recordingPartial: TextView
    private lateinit var recordingPartialScroll: ScrollView
    private lateinit var recordingSafety: TextView
    private lateinit var recordingWaveform: WaveformView
    private lateinit var startupOverlay: View
    private lateinit var startupTitle: TextView
    private lateinit var startupDetail: TextView
    private lateinit var startupProgress: ProgressBar
    private lateinit var keyGuideOverlay: View
    private var recording = false
    private var recognizing = false
    private var sending = false
    private var speaking = false
    private var confirming = false
    private var canUndo = false
    val view: View

    init {
        view = buildRoot()
    }

    private fun buildRoot(): View {
        val mainContent = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(this@VoiceUi.background)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), 0, 0, dp(9))
        }
        val brand = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        brand.addView(text("声谈", 24, primaryText, true))
        brand.addView(text("离线语音  ·  确认后发送", 12, secondaryText).apply {
            setPadding(0, dp(3), 0, 0)
        })
        header.addView(brand, linear(0, LayoutParams.WRAP_CONTENT, 1f))
        modeBadge = text("本机测试模式", 11, warning, true).apply {
            gravity = Gravity.CENTER
            background = rounded(raised, 12, warning)
            setPadding(dp(9), dp(6), dp(9), dp(6))
            visibility = View.GONE
        }
        header.addView(modeBadge)
        header.addView(text("按键", 12, accent, true).apply {
            gravity = Gravity.CENTER
            background = ripple(raised, accent, 12)
            setPadding(dp(11), dp(7), dp(11), dp(7))
            setOnClickListener { listener.onShowKeyGuide() }
        }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = dp(7) })
        mainContent.addView(header, linear(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val statusCard = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(surface, 17)
            setPadding(dp(12), dp(7), dp(14), dp(7))
        }
        pulse = PulseView(activity)
        statusCard.addView(pulse, LinearLayout.LayoutParams(dp(38), dp(38)))
        val statusCopy = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), 0, 0, 0)
        }
        statusTitle = text("正在准备", 16, primaryText, true)
        statusDetail = text("首次启动需要加载离线模型", 12, secondaryText).apply {
            setPadding(0, dp(3), 0, 0)
        }
        statusCopy.addView(statusTitle)
        statusCopy.addView(statusDetail)
        statusCard.addView(statusCopy, linear(0, LayoutParams.WRAP_CONTENT, 1f))
        mainContent.addView(statusCard, linear(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        scroll = ScrollView(activity).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            setPadding(0, dp(10), 0, dp(8))
        }
        content = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        mainContent.addView(scroll, linear(LayoutParams.MATCH_PARENT, 0, 1f))
        conversationActions = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        mainContent.addView(conversationActions, linear(LayoutParams.MATCH_PARENT, dp(40)).apply { bottomMargin = dp(7) })
        mainContent.addView(buildComposer(), linear(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        mainContent.addView(buildRecordButton(), linear(LayoutParams.MATCH_PARENT, dp(62)).apply { topMargin = dp(9) })

        startupOverlay = buildStartupOverlay()
        keyGuideOverlay = buildKeyGuideOverlay()
        recordingOverlay = buildRecordingOverlay()
        return FrameLayout(activity).apply {
            setBackgroundColor(this@VoiceUi.background)
            addView(mainContent, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            addView(startupOverlay, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            addView(keyGuideOverlay, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            addView(recordingOverlay, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }
    }

    private fun buildStartupOverlay(): View {
        val overlay = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(this@VoiceUi.background)
            setPadding(dp(28), dp(38), dp(28), dp(28))
            visibility = View.VISIBLE
            isClickable = true
            isFocusable = true
            tag = "startup-overlay"
            setOnTouchListener { _, _ -> true }
        }
        overlay.addView(text("声谈", 32, primaryText, true).apply { gravity = Gravity.CENTER })
        overlay.addView(text("F300 离线语音助手", 14, secondaryText).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, 0)
        })
        overlay.addView(PulseView(activity).apply { setState(accent, true) }, linear(dp(82), dp(82)).apply { topMargin = dp(48) })
        startupTitle = text("检查麦克风权限", 23, primaryText, true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(28), 0, 0)
        }
        overlay.addView(startupTitle)
        startupDetail = text("步骤 1/3 · 语音只在本机识别", 14, secondaryText).apply {
            gravity = Gravity.CENTER
            setLineSpacing(dp(3).toFloat(), 1f)
            setPadding(0, dp(10), 0, 0)
        }
        overlay.addView(startupDetail)
        startupProgress = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 10
            progressTintList = ColorStateList.valueOf(accent)
            progressBackgroundTintList = ColorStateList.valueOf(raised)
        }
        overlay.addView(startupProgress, linear(LayoutParams.MATCH_PARENT, dp(6)).apply {
            topMargin = dp(34)
            leftMargin = dp(12)
            rightMargin = dp(12)
        })
        overlay.addView(text("权限检查   →   中文识别   →   进入对话", 12, accent, true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(15), 0, 0)
        })
        overlay.addView(text("模型加载需要一些时间，请保持应用在前台。\n无需联网，也不会上传语音。", 13, secondaryText).apply {
            gravity = Gravity.CENTER
            setLineSpacing(dp(5).toFloat(), 1f)
            setPadding(0, dp(48), 0, 0)
        })
        return overlay
    }

    private fun buildKeyGuideOverlay(): View {
        val overlay = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B1211"))
            setPadding(dp(24), dp(26), dp(24), dp(22))
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            tag = "key-guide-overlay"
            setOnTouchListener { _, _ -> true }
        }
        overlay.addView(text("快速上手", 12, accent, true))
        overlay.addView(text("先认识三个按键", 26, primaryText, true).apply { setPadding(0, dp(8), 0, 0) })
        overlay.addView(text("按键都在机身右侧。语音先进入草稿，确认后才发送。", 14, secondaryText).apply {
            setLineSpacing(dp(3).toFloat(), 1f)
            setPadding(0, dp(8), 0, 0)
        })
        overlay.addView(KeyGuideView(activity), linear(LayoutParams.MATCH_PARENT, dp(180)).apply { topMargin = dp(12) })

        val guideCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(surface, 18)
            setPadding(dp(16), dp(13), dp(16), dp(13))
        }
        guideCard.addView(text("PTT  按住说话，松开写入草稿", 15, primaryText, true))
        guideCard.addView(text("A  删除选中文字；无选区时逐字删除", 14, secondaryText).apply { setPadding(0, dp(12), 0, 0) })
        guideCard.addView(text("B  发送当前草稿", 14, secondaryText).apply { setPadding(0, dp(9), 0, 0) })
        guideCard.addView(text("触屏  移动光标、框选文字或撤销", 14, secondaryText).apply { setPadding(0, dp(9), 0, 0) })
        overlay.addView(guideCard, linear(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })

        overlay.addView(text("误识别也不用直接发送，可先修改或撤销。", 13, accent).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(18), 0, 0)
        })
        overlay.addView(text("知道了，开始使用", 16, background, true).apply {
            gravity = Gravity.CENTER
            background = ripple(accent, Color.WHITE, 16)
            setOnClickListener { listener.onDismissKeyGuide() }
        }, linear(LayoutParams.MATCH_PARENT, dp(52)).apply { topMargin = dp(18) })
        overlay.addView(text("以后可点右上角“按键”再次查看", 12, secondaryText).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, 0)
        })
        return overlay
    }

    private fun buildRecordingOverlay(): View {
        val overlay = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#08110F"))
            setPadding(dp(22), dp(22), dp(22), dp(18))
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            tag = "recording-overlay"
            setOnTouchListener { _, _ -> true }
        }
        val topLine = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topLine.addView(text("●  离线识别", 13, accent, true), linear(0, LayoutParams.WRAP_CONTENT, 1f))
        topLine.addView(text("语音不出本机", 11, secondaryText))
        overlay.addView(topLine, linear(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        recordingTitle = text("正在聆听", 26, primaryText, true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(24), 0, 0)
        }
        overlay.addView(recordingTitle)
        recordingDetail = text("松开 PTT 完成录音", 14, secondaryText).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, 0)
        }
        overlay.addView(recordingDetail)

        recordingWaveform = WaveformView(activity).apply { tag = "recording-waveform" }
        overlay.addView(recordingWaveform, linear(LayoutParams.MATCH_PARENT, dp(112)).apply {
            topMargin = dp(18)
            bottomMargin = dp(18)
        })

        val transcriptCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(surface, 20)
            setPadding(dp(17), dp(15), dp(17), dp(15))
        }
        transcriptCard.addView(text("实时文字", 12, accent, true))
        recordingPartialScroll = ScrollView(activity).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }
        recordingPartial = text("正在等待声音…", 22, secondaryText).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setLineSpacing(dp(5).toFloat(), 1f)
        }
        recordingPartialScroll.addView(recordingPartial, ViewGroup.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        transcriptCard.addView(recordingPartialScroll, linear(LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(10) })
        overlay.addView(transcriptCard, linear(LayoutParams.MATCH_PARENT, 0, 1f))

        recordingSafety = text("仅预览，不会自动发送", 13, accent, true).apply {
            gravity = Gravity.CENTER
            background = rounded(accentDark, 16)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        overlay.addView(recordingSafety, linear(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) })
        overlay.addView(text("松开后仍可修改、删除或撤销", 12, secondaryText).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, 0)
        })
        return overlay
    }

    private fun buildComposer(): View {
        val card = card(surface, 20).apply { setPadding(dp(12), dp(10), dp(12), dp(11)) }
        val caption = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        caption.addView(text("草稿  ·  不会自动发送", 12, secondaryText, true), linear(0, LayoutParams.WRAP_CONTENT, 1f))
        undoButton = text("撤销", 13, accent, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(5), dp(4), dp(5))
            visibility = View.GONE
            setOnClickListener { listener.onUndo() }
        }
        caption.addView(undoButton)
        card.addView(caption)

        composer = EditText(activity).apply {
            textSize = 18f
            setTextColor(primaryText)
            setHintTextColor(secondaryText)
            hint = "按住 PTT 说话"
            gravity = Gravity.TOP or Gravity.START
            minHeight = dp(82)
            maxHeight = dp(142)
            minLines = 3
            maxLines = 5
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = rounded(this@VoiceUi.background, 13)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            showSoftInputOnFocus = false
            isCursorVisible = true
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(value: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(value: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(value: Editable?) = updateActionStates()
            })
        }
        card.addView(composer, linear(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(7) })

        val actions = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        deleteButton = actionButton("A · 删除", false).apply { setOnClickListener { listener.onDelete() } }
        sendButton = actionButton("B · 发送", true).apply { setOnClickListener { listener.onSend() } }
        actions.addView(deleteButton, linear(0, dp(48), 1f).apply { marginEnd = dp(5) })
        actions.addView(sendButton, linear(0, dp(48), 1f).apply { marginStart = dp(5) })
        card.addView(actions, linear(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        return card
    }

    private fun buildRecordButton(): View {
        recordButton = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = ripple(accentDark, accent, 20)
            setPadding(dp(14), dp(8), dp(14), dp(8))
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
        val recordIcon = PulseView(activity).apply { setState(accent, false) }
        recordButton.addView(recordIcon, LinearLayout.LayoutParams(dp(36), dp(36)))
        val recordCopy = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(12), 0, 0, 0)
        }
        recordTitle = text("按住说话", 17, primaryText, true)
        recordSubtitle = text("松开识别  ·  插入光标处", 12, secondaryText)
        recordCopy.addView(recordTitle)
        recordCopy.addView(recordSubtitle)
        recordButton.addView(recordCopy)
        return recordButton
    }

    fun showStartup(progress: Int, title: String, detail: String) {
        startupTitle.text = title
        startupTitle.setTextColor(primaryText)
        startupDetail.text = detail
        startupProgress.progress = progress.coerceIn(0, 100)
        startupProgress.progressTintList = ColorStateList.valueOf(accent)
        startupOverlay.visibility = View.VISIBLE
        startupOverlay.bringToFront()
        updateFullScreenFlags()
    }

    fun showStartupError(title: String, detail: String) {
        startupTitle.text = title
        startupTitle.setTextColor(error)
        startupDetail.text = detail
        startupProgress.progress = 0
        startupProgress.progressTintList = ColorStateList.valueOf(error)
        startupOverlay.visibility = View.VISIBLE
        startupOverlay.bringToFront()
        updateFullScreenFlags()
    }

    fun hideStartup() {
        startupOverlay.visibility = View.GONE
        updateFullScreenFlags()
    }

    fun showKeyGuide() {
        keyGuideOverlay.visibility = View.VISIBLE
        keyGuideOverlay.bringToFront()
        updateFullScreenFlags()
    }

    fun hideKeyGuide() {
        keyGuideOverlay.visibility = View.GONE
        updateFullScreenFlags()
    }

    fun isKeyGuideVisible(): Boolean = keyGuideOverlay.visibility == View.VISIBLE

    private fun updateFullScreenFlags() {
        val flags = WindowManager.LayoutParams.FLAG_FULLSCREEN or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        if (startupOverlay.visibility == View.VISIBLE || keyGuideOverlay.visibility == View.VISIBLE || recordingOverlay.visibility == View.VISIBLE) {
            activity.window.addFlags(flags)
        } else {
            activity.window.clearFlags(flags)
        }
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

    fun setTestMode(enabled: Boolean) {
        modeBadge.visibility = if (enabled) View.VISIBLE else View.GONE
    }

    fun setBusy(recognizing: Boolean, sending: Boolean, speaking: Boolean) {
        this.recognizing = recognizing
        this.sending = sending
        this.speaking = speaking
        updateActionStates()
    }

    fun setRecording(recording: Boolean) {
        this.recording = recording
        recordTitle.text = if (recording) "正在聆听…" else "按住说话"
        recordSubtitle.text = if (recording) "松开识别  ·  最长 60 秒" else "松开识别  ·  插入光标处"
        recordButton.background = ripple(if (recording) Color.parseColor("#56302E") else accentDark, if (recording) error else accent, 20)
        pulse.setState(if (recording) error else accent, recording)
        updateActionStates()
    }

    fun showRecordingOverlay() {
        recordingTitle.text = "正在聆听"
        recordingDetail.text = "松开 PTT 完成录音"
        recordingPartial.text = "正在等待声音…"
        recordingPartial.setTextColor(secondaryText)
        recordingSafety.text = "仅预览，不会自动发送"
        recordingWaveform.reset()
        recordingOverlay.visibility = View.VISIBLE
        recordingOverlay.bringToFront()
        updateFullScreenFlags()
    }

    fun updateRecordingLevel(level: Float) {
        if (recordingOverlay.visibility == View.VISIBLE) recordingWaveform.pushLevel(level)
    }

    fun updatePartialText(value: String) {
        if (recordingOverlay.visibility != View.VISIBLE) return
        recordingPartial.text = value.ifBlank { "正在等待声音…" }
        recordingPartial.setTextColor(if (value.isBlank()) secondaryText else primaryText)
        recordingPartialScroll.post { recordingPartialScroll.fullScroll(View.FOCUS_DOWN) }
    }

    fun showFinalizing() {
        recordingTitle.text = "正在整理文字"
        recordingDetail.text = "录音已完成，请稍候"
        recordingSafety.text = "整理完成后回到草稿框 · 不会自动发送"
        recordingWaveform.reset()
    }

    fun hideRecordingOverlay() {
        recordingOverlay.visibility = View.GONE
        recordingWaveform.reset()
        updateFullScreenFlags()
    }

    fun setRecordEnabled(enabled: Boolean, reason: String = "松开识别  ·  插入光标处") {
        recordButton.isEnabled = enabled
        recordButton.alpha = if (enabled) 1f else 0.45f
        if (!recording) recordSubtitle.text = reason
    }

    fun setUndoAvailable(enabled: Boolean) {
        canUndo = enabled
        updateActionStates()
    }

    fun showConversation(messages: List<ChatMessage>, notice: String = "") {
        confirming = false
        replaceContent()
        if (notice.isNotBlank()) addNotice(notice, if (notice.contains("失败") || notice.contains("需要")) error else accent)
        if (messages.isEmpty()) {
            if (composer.text.isBlank()) addHero("开始一段对话", "按住 PTT 说话，文字会进入下方草稿框。", "点按草稿可移动光标或框选文字")
        } else {
            messages.takeLast(20).forEach { message -> addMessage(message.role == "user", message.content) }
        }
        updateConversationActions(messages)
        updateActionStates()
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    fun showNewChatConfirmation() {
        confirming = true
        replaceContent()
        conversationActions.visibility = View.GONE
        addHero("开始新对话？", "现有对话记录会被清空，下方草稿也会一并放弃。", "此操作不会影响离线语音模型")
        addInlineAction("保留当前对话") { listener.onCancelNewChat() }
        addInlineAction("确认新建", error) { listener.onConfirmNewChat() }
        updateActionStates()
        setRecordEnabled(false, "请先确认是否新建对话")
    }

    fun composerSnapshot(): ComposerState {
        val value = composer.text.toString()
        val fallback = value.length
        return ComposerState(
            value,
            composer.selectionStart.let { if (it < 0) fallback else it },
            composer.selectionEnd.let { if (it < 0) fallback else it }
        )
    }

    fun applyRecognizedText(rawText: String, selection: ComposerSelection): Boolean {
        val current = composerSnapshot()
        val edit = ComposerText.insert(current.copy(selectionStart = selection.start, selectionEnd = selection.end), rawText)
        return applyEdit(edit)
    }

    fun deleteBackward(): Boolean = applyEdit(ComposerText.deleteBackward(composerSnapshot()))

    fun restoreComposer(state: ComposerState) {
        composer.setText(state.text)
        val start = state.selectionStart.coerceIn(0, state.text.length)
        val end = state.selectionEnd.coerceIn(0, state.text.length)
        composer.setSelection(start, end)
        composer.requestFocus()
    }

    fun clearComposer() = restoreComposer(ComposerState())

    private fun applyEdit(edit: ComposerEdit): Boolean {
        if (!edit.changed) return false
        restoreComposer(edit.state)
        return true
    }

    private fun updateActionStates() {
        if (!::composer.isInitialized) return
        val hasText = composer.text.isNotEmpty()
        val canEdit = hasText && !recording && !recognizing && !sending && !confirming
        deleteButton.isEnabled = canEdit
        deleteButton.alpha = if (canEdit) 1f else 0.38f
        val canSend = composer.text.toString().isNotBlank() && !recording && !recognizing && !sending && !confirming
        sendButton.text = if (sending) "等待 AI…" else "B · 发送"
        sendButton.isEnabled = canSend
        sendButton.alpha = if (canSend) 1f else 0.38f
        undoButton.visibility = if (canUndo && !confirming) View.VISIBLE else View.GONE
    }

    private fun updateConversationActions(messages: List<ChatMessage>) {
        conversationActions.removeAllViews()
        when {
            sending -> addConversationAction("取消本次请求") { listener.onCancelSending() }
            speaking -> addConversationAction("停止播报") { listener.onStopSpeaking() }
            else -> {
                if (messages.any { it.role == "assistant" }) addConversationAction("重播最近回答") { listener.onReplayLast() }
                if (messages.isNotEmpty()) addConversationAction("新建对话") { listener.onNewChat() }
            }
        }
        conversationActions.visibility = if (conversationActions.childCount > 0) View.VISIBLE else View.GONE
    }

    private fun addConversationAction(value: String, action: () -> Unit) {
        val button = text(value, 13, accent, true).apply {
            gravity = Gravity.CENTER
            background = ripple(raised, accent, 13)
            setOnClickListener { action() }
        }
        conversationActions.addView(button, linear(0, LayoutParams.MATCH_PARENT, 1f).apply {
            if (conversationActions.childCount > 0) marginStart = dp(6)
        })
    }

    private fun replaceContent() {
        content.removeAllViews()
    }

    private fun addHero(title: String, body: String, foot: String) {
        val hero = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(24), dp(18), dp(20))
        }
        hero.addView(text(title, 21, primaryText, true).apply { gravity = Gravity.CENTER })
        hero.addView(text(body, 15, secondaryText).apply {
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.16f)
            setPadding(0, dp(10), 0, dp(8))
        })
        hero.addView(text(foot, 12, accent, true).apply { gravity = Gravity.CENTER })
        content.addView(hero, linear(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun addMessage(isUser: Boolean, value: String) {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = if (isUser) Gravity.END else Gravity.START
        }
        val bubble = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(if (isUser) accentDark else raised, 18)
            setPadding(dp(14), dp(10), dp(14), dp(11))
        }
        bubble.addView(text(if (isUser) "你" else "AI", 11, if (isUser) accent else secondaryText, true))
        bubble.addView(text(value, 17, primaryText).apply {
            maxWidth = dp(328)
            setLineSpacing(0f, 1.14f)
            setPadding(0, dp(4), 0, 0)
        })
        row.addView(bubble, linear(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        content.addView(row, linear(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(9) })
    }

    private fun addNotice(value: String, color: Int) {
        content.addView(text(value, 13, color, true).apply {
            background = rounded(raised, 12, color)
            setPadding(dp(12), dp(9), dp(12), dp(9))
        }, linear(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })
    }

    private fun addInlineAction(value: String, color: Int = accent, action: () -> Unit) {
        content.addView(text(value, 14, color, true).apply {
            gravity = Gravity.CENTER
            background = ripple(raised, color, 14)
            setOnClickListener { action() }
        }, linear(LayoutParams.MATCH_PARENT, dp(44)).apply { topMargin = dp(6) })
    }

    private fun actionButton(value: String, primary: Boolean): TextView = text(value, 15, if (primary) background else primaryText, true).apply {
        gravity = Gravity.CENTER
        background = ripple(if (primary) accent else raised, if (primary) Color.WHITE else secondaryText, 14)
    }

    private fun card(color: Int, radius: Int): LinearLayout = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(color, radius)
        setPadding(dp(15), dp(13), dp(15), dp(13))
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
