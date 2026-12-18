package com.f300.aiptt

import android.app.Activity
import android.content.res.ColorStateList
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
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

class VoiceUi(
    private val activity: Activity,
    private val listener: Listener,
    private val agentProvider: (Boolean) -> AgentLinkState = { AgentLinkState.UNCONFIGURED },
) {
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
        fun onShowSettings()
    }

    private val kit = UiKit(activity)
    private val background = kit.background
    private val surface = kit.surface
    private val raised = kit.raised
    private val floating = kit.floating
    private val accent = kit.accent
    private val accentDark = kit.accentDark
    private val primaryText = kit.primaryText
    private val secondaryText = kit.secondaryText
    private val warning = kit.warning
    private val error = kit.error

    private lateinit var statusTitle: TextView
    private lateinit var statusDetail: TextView
    private lateinit var statusCard: LinearLayout
    private lateinit var modeBadge: TextView
    private lateinit var pulse: PulseView
    private lateinit var content: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var conversationActions: LinearLayout
    private lateinit var composer: EditText
    private lateinit var undoButton: TextView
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
    private lateinit var startupStages: TextView
    private lateinit var keyGuideOverlay: View
    private lateinit var statusBar: AppStatusBar
    private var recording = false
    private var recognizing = false
    private var sending = false
    private var speaking = false
    private var confirming = false
    private var canUndo = false
    val view: View
    private val statusBarHeight: Int get() = dp(AppStatusBar.HEIGHT_DP)

    init {
        view = buildRoot()
        applyFontScale()
        updateFullScreenFlags()
    }

    fun applyFontScale() {
        FontScale.apply(view, AppPreferences.font(activity).scale)
    }

    private fun buildRoot(): View {
        statusBar = AppStatusBar(activity, kit.palette, agentProvider)
        val statusBarHeight = dp(AppStatusBar.HEIGHT_DP)
        val mainContent = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), statusBarHeight + dp(4), dp(16), dp(10))
        }
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), 0, 0, dp(6))
        }
        val brand = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val brandTitle = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        brandTitle.addView(text("声谈", 24, primaryText, true))
        modeBadge = text("本机测试模式", 11, warning, true).apply {
            gravity = Gravity.CENTER
            background = rounded(floating, AppShape.BADGE, warning)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            visibility = View.GONE
            tag = "test-mode-badge"
        }
        brandTitle.addView(modeBadge, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(8)
        })
        brand.addView(brandTitle)
        brand.addView(text("离线语音  ·  确认后发送", 12, secondaryText).apply {
            setPadding(0, dp(3), 0, 0)
        })
        header.addView(brand, linear(0, LayoutParams.WRAP_CONTENT, 1f))
        header.addView(text("按键", AppTokens.HEADER_ACTION_TEXT_SP, primaryText, true).apply {
            gravity = Gravity.CENTER
            background = ripple(floating, primaryText, AppShape.CONTROL)
            elevation = dp(1).toFloat()
            tag = "header-keys-button"
            setOnClickListener { listener.onShowKeyGuide() }
        }, linear(dp(AppTokens.HEADER_ACTION_WIDTH_DP), dp(AppTokens.TOUCH_MIN_DP)).apply {
            marginStart = dp(AppTokens.HEADER_ACTION_GAP_DP)
        })
        header.addView(text("设置", AppTokens.HEADER_ACTION_TEXT_SP, primaryText, true).apply {
            gravity = Gravity.CENTER
            background = ripple(floating, primaryText, AppShape.CONTROL)
            elevation = dp(1).toFloat()
            tag = "header-settings-button"
            setOnClickListener { listener.onShowSettings() }
        }, linear(dp(AppTokens.HEADER_ACTION_WIDTH_DP), dp(AppTokens.TOUCH_MIN_DP)).apply {
            marginStart = dp(AppTokens.HEADER_ACTION_GAP_DP)
        })
        mainContent.addView(header, linear(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        statusCard = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(floating, AppShape.CONTROL)
            elevation = dp(1).toFloat()
            setPadding(dp(10), dp(4), dp(12), dp(4))
            tag = "voice-status-card"
        }
        pulse = PulseView(activity, kit.palette)
        statusCard.addView(pulse, LinearLayout.LayoutParams(dp(30), dp(30)))
        val statusCopy = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, 0, 0)
        }
        statusTitle = text("正在准备", 15, primaryText, true)
        statusDetail = text("首次启动需要加载离线模型", 11, secondaryText).apply {
            setPadding(0, dp(2), 0, 0)
        }
        statusCopy.addView(statusTitle)
        statusCopy.addView(statusDetail)
        statusCard.addView(statusCopy, linear(0, LayoutParams.WRAP_CONTENT, 1f))
        mainContent.addView(statusCard, linear(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        scroll = ScrollView(activity).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            setPadding(0, dp(8), 0, dp(6))
        }
        content = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        mainContent.addView(scroll, linear(LayoutParams.MATCH_PARENT, 0, 1f))
        conversationActions = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        mainContent.addView(conversationActions, linear(LayoutParams.MATCH_PARENT, dp(40)).apply { bottomMargin = dp(6) })
        mainContent.addView(buildComposer(), linear(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        startupOverlay = buildStartupOverlay()
        keyGuideOverlay = buildKeyGuideOverlay()
        recordingOverlay = buildRecordingOverlay()
        return FrameLayout(activity).apply {
            background = kit.gradientBackground()
            addView(mainContent, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            addView(startupOverlay, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            addView(keyGuideOverlay, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            addView(recordingOverlay, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            addView(statusBar, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(AppStatusBar.HEIGHT_DP), Gravity.TOP))
        }
    }

    private fun buildStartupOverlay(): View {
        val overlay = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = kit.gradientBackground()
            setPadding(dp(28), statusBarHeight + dp(12), dp(28), dp(28))
            visibility = View.GONE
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
        overlay.addView(PulseView(activity, kit.palette).apply { setState(accent, true) }, linear(dp(82), dp(82)).apply { topMargin = dp(48) })
        startupTitle = text("检查麦克风权限", 23, primaryText, true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(28), 0, 0)
        }
        overlay.addView(startupTitle)
        startupDetail = text("步骤 1/3 · 随后并行准备识别与播报", 14, secondaryText).apply {
            gravity = Gravity.CENTER
            setLineSpacing(dp(3).toFloat(), 1f)
            setPadding(0, dp(10), 0, 0)
        }
        overlay.addView(startupDetail)
        startupProgress = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            tag = "startup-progress"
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
        startupStages = text("权限检查中 · 中文识别等待 · 离线播报等待", 12, accent, true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(15), 0, 0)
        }
        overlay.addView(startupStages)
        overlay.addView(text("模型加载需要一些时间，请保持应用在前台。\n无需联网，也不会上传语音。", 13, secondaryText).apply {
            gravity = Gravity.CENTER
            setLineSpacing(dp(5).toFloat(), 1f)
            setPadding(0, dp(48), 0, 0)
        })
        return overlay
    }

    private fun buildKeyGuideOverlay(): View {
        val page = AppPage(
            activity = activity,
            kit = kit,
            title = "按键说明",
            onBack = { listener.onDismissKeyGuide() },
            agentProvider = agentProvider,
        )
        val overlay = page.root.apply {
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            tag = "key-guide-overlay"
            setOnTouchListener { _, _ -> true }
        }
        val scroll = ScrollView(activity).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            tag = "key-guide-scroll"
            setPadding(dp(AppTokens.PAGE_PADDING_H_DP), dp(4), dp(AppTokens.PAGE_PADDING_H_DP), dp(AppTokens.PAGE_PADDING_BOTTOM_DP))
        }
        val body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        body.addView(text("按屏幕朝向拿稳设备", 12, accent, true))
        body.addView(text("先找到这六个键", 25, primaryText, true).apply { setPadding(0, dp(7), 0, 0) })
        body.addView(text("编号对应机身位置；语音先进入草稿，确认后才发送。", 14, secondaryText).apply {
            setLineSpacing(dp(3).toFloat(), 1f)
            setPadding(0, dp(6), 0, 0)
        })
        body.addView(KeyGuideView(activity, kit.palette), linear(LayoutParams.MATCH_PARENT, dp(246)).apply { topMargin = dp(4) })

        val guideCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(surface, AppShape.CARD)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        guideCard.addView(text("对话三键  ·  机身左侧", 11, accent, true))
        guideCard.addView(text("PTT  按住说话，松开写入草稿", 15, primaryText, true).apply { setPadding(0, dp(9), 0, 0) })
        guideCard.addView(text("A  删除选中文字；无选区时逐字删除", 14, secondaryText).apply { setPadding(0, dp(9), 0, 0) })
        guideCard.addView(text("B  发送当前草稿", 14, secondaryText).apply { setPadding(0, dp(9), 0, 0) })
        guideCard.addView(text("系统按键  ·  音量＋／－在右侧，电源在顶部", 12, secondaryText).apply {
            setLineSpacing(dp(3).toFloat(), 1f)
            setPadding(0, dp(13), 0, 0)
        })
        body.addView(guideCard, linear(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })

        body.addView(text("识别结果可修改、删除或撤销，不会直接发送。", 13, accent).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(4))
        })
        body.addView(text("以后可点右上角“按键”再次查看", 12, secondaryText).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(2), 0, dp(4))
        })
        scroll.addView(body, ViewGroup.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        overlay.addView(scroll, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        return overlay
    }

    private fun buildRecordingOverlay(): View {
        val overlay = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(this@VoiceUi.background)
            setPadding(dp(22), statusBarHeight + dp(6), dp(22), dp(18))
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
        topLine.addView(kit.icon(IconFont.RECORD_DOT, 9, accent), LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dp(6)
        })
        topLine.addView(text("离线识别", 13, accent, true), linear(0, LayoutParams.WRAP_CONTENT, 1f))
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

        recordingWaveform = WaveformView(activity, kit.palette).apply { tag = "recording-waveform" }
        overlay.addView(recordingWaveform, linear(LayoutParams.MATCH_PARENT, dp(112)).apply {
            topMargin = dp(18)
            bottomMargin = dp(18)
        })

        val transcriptCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(surface, AppShape.CARD)
            setPadding(dp(17), dp(15), dp(17), dp(15))
        }
        transcriptCard.addView(text("实时文字", 12, accent, true))
        recordingPartialScroll = ScrollView(activity).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }
        recordingPartial = text("正在等待声音…", 22, secondaryText).apply {
            gravity = Gravity.START or Gravity.TOP
            setLineSpacing(dp(5).toFloat(), 1f)
            setSingleLine(false)
            setHorizontallyScrolling(false)
            maxLines = Int.MAX_VALUE
            breakStrategy = android.os.Build.VERSION.SDK_INT.let { if (it >= 23) android.text.Layout.BREAK_STRATEGY_HIGH_QUALITY else 0 }
            hyphenationFrequency = if (android.os.Build.VERSION.SDK_INT >= 23) android.text.Layout.HYPHENATION_FREQUENCY_NONE else 0
            tag = "recording-partial-text"
        }
        recordingPartialScroll.addView(recordingPartial, ViewGroup.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        transcriptCard.addView(recordingPartialScroll, linear(LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(10) })
        overlay.addView(transcriptCard, linear(LayoutParams.MATCH_PARENT, 0, 1f))

        recordingSafety = text("仅预览，不会自动发送", 13, primaryText, true).apply {
            gravity = Gravity.CENTER
            background = rounded(accentDark, AppShape.LARGE)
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
        val card = card(surface, AppShape.CARD).apply {
            // Extra top/side inset keeps the draft caption clear of the rounded corners.
            setPadding(dp(14), dp(10), dp(14), dp(9))
            tag = "composer-card"
        }
        val caption = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        caption.addView(text("草稿  ·  A 删除  ·  B 发送", 12, secondaryText, true), linear(0, LayoutParams.WRAP_CONTENT, 1f))
        undoButton = text("撤销", 13, primaryText, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(3), dp(4), dp(3))
            visibility = View.GONE
            setOnClickListener { listener.onUndo() }
        }
        caption.addView(undoButton)
        card.addView(caption)

        composer = EditText(activity).apply {
            textSize = 17f
            setTextColor(primaryText)
            setHintTextColor(secondaryText)
            hint = "按住左侧 PTT 说话"
            gravity = Gravity.TOP or Gravity.START
            minHeight = dp(44)
            maxHeight = dp(124)
            minLines = 1
            maxLines = 4
            setPadding(dp(11), dp(8), dp(11), dp(8))
            background = rounded(this@VoiceUi.background, AppShape.FIELD)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            showSoftInputOnFocus = false
            isCursorVisible = true
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(value: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(value: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(value: Editable?) = updateActionStates()
            })
        }
        card.addView(composer, linear(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(5) })

        return card
    }

    fun showStartup(progress: Int, title: String, detail: String, stages: String) {
        startupTitle.text = title
        startupTitle.setTextColor(primaryText)
        startupDetail.text = detail
        startupStages.text = stages
        // Native model loaders expose completion, not trustworthy per-file percentages.
        // Keep the bar moving during a stage and reserve 100% for actual completion.
        startupProgress.isIndeterminate = progress < 100
        startupProgress.progress = progress.coerceIn(0, 100)
        startupProgress.progressTintList = ColorStateList.valueOf(accent)
        startupProgress.contentDescription = detail
        startupOverlay.visibility = View.VISIBLE
        startupOverlay.bringToFront()
        statusBar.bringToFront()
        updateFullScreenFlags()
    }

    fun showStartupError(title: String, detail: String) {
        startupTitle.text = title
        startupTitle.setTextColor(error)
        startupDetail.text = detail
        startupProgress.isIndeterminate = false
        startupProgress.progress = 0
        startupProgress.progressTintList = ColorStateList.valueOf(error)
        startupProgress.contentDescription = "$title：$detail"
        startupOverlay.visibility = View.VISIBLE
        startupOverlay.bringToFront()
        statusBar.bringToFront()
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
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        if (startupOverlay.visibility == View.VISIBLE || keyGuideOverlay.visibility == View.VISIBLE || recordingOverlay.visibility == View.VISIBLE) {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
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
        // The ready state is already obvious from the enabled composer and Agent strip;
        // keep the banner only for active work, warnings and recoverable errors.
        statusCard.visibility = if (tone == "normal" && !animate && title == "可以说话") View.GONE else View.VISIBLE
        refreshStatusBar()
    }

    fun refreshStatusBar() {
        if (::statusBar.isInitialized) statusBar.refreshNow()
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
        statusBar.bringToFront()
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
        applyFontScale()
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
        applyFontScale()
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
        val busy = recording || recognizing || sending || confirming
        undoButton.visibility = if (canUndo && !busy) View.VISIBLE else View.GONE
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
        val button = text(value, 13, primaryText, true).apply {
            gravity = Gravity.CENTER
            background = ripple(floating, primaryText, AppShape.CONTROL)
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
            background = rounded(if (isUser) accentDark else floating, AppShape.BUBBLE)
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
            background = rounded(floating, AppShape.NOTICE, color)
            setPadding(dp(12), dp(9), dp(12), dp(9))
        }, linear(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })
    }

    private fun addInlineAction(value: String, color: Int = primaryText, action: () -> Unit) {
        content.addView(text(value, 14, color, true).apply {
            gravity = Gravity.CENTER
            background = ripple(floating, if (color == primaryText) primaryText else color, AppShape.CONTROL)
            setOnClickListener { action() }
        }, linear(LayoutParams.MATCH_PARENT, dp(44)).apply { topMargin = dp(6) })
    }

    private fun card(color: Int, radius: Int): LinearLayout = kit.card(color, radius)

    private fun text(value: String, size: Int, color: Int, medium: Boolean = false): TextView =
        kit.text(value, size, color, medium)

    private fun rounded(color: Int, radiusDp: Int, stroke: Int? = null) = kit.rounded(color, radiusDp, stroke)

    private fun ripple(color: Int, rippleColor: Int, radiusDp: Int) = kit.ripple(color, rippleColor, radiusDp)

    private fun dp(value: Int): Int = kit.dp(value)
    private fun linear(width: Int, height: Int, weight: Float = 0f): LinearLayout.LayoutParams = kit.linear(width, height, weight)
}
