package com.f300.aiptt

import android.app.Activity
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.text.SpannableString
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Native TE main screen and official ShengTan shell. Assistant replies inside [thread] are
 * rendered by TeA2uiRenderer from A2UI surfaces, while the user bubble, voice draft and hardware
 * keys stay fixed app code. No Agent-supplied view or script is executed here.
 */
internal class TeMainScreen(
    private val activity: Activity,
    private val listener: Listener,
    private val store: A2uiStore,
    private val palette: TePalette = TePalettes.putty,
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
        /** Replays one specific plain-text reply card (VoiceReply cards use their own play bar). */
        fun onReplayText(text: String) { onReplay() }
        fun onNewChat()
        /** Cancels the in-flight AI turn from the on-screen send-cancel action. */
        fun onCancelSend() {}
        /**
         * Reverts the last draft edit. Hosts without an undo history (e.g. the debug preview)
         * keep the no-op default; [MainActivity] overrides it and drives [setUndoAvailable].
         */
        fun onUndo() {}
        fun onSurfaceAction(surfaceId: String, event: A2uiEvent)
        /** R144-R147: goal operations are driven by the on-screen toast command menu. */
        fun onGoalAction(action: String) {}
        fun onGoalMenu() {}
        fun onGoalVoiceHint() {}
        /** R149: voice message queue + immediate interject (tap only; no IME, no voice command). */
        fun onInterject() {}
        fun onQueueMenu() {}
    }

    val root: LinearLayout = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(palette.pageTop, palette.pageBottom))
    }
    private val thread = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(8), dp(18), 0) }
    private val threadScroll = ScrollView(activity).apply {
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        isFillViewport = true
    }
    private val draftView = TeDraftView(activity, palette)
    private lateinit var draftScroll: TeDraftScrollView
    private val agentView = TextView(activity)
    private val goalStatusView = TextView(activity)
    private val goalButtonsRow = LinearLayout(activity)
    private lateinit var goalAction: TePixelIconView
    private var goalExpanded = false
    private var goalBarState: GoalState? = null
    private var goalBarLive: Boolean = true
    private val noticeView = TextView(activity)
    private val queueView = TextView(activity)
    private val emptyView = TextView(activity)
    private lateinit var undoButton: View
    private lateinit var newChatAction: View
    private lateinit var cancelSendAction: View
    private lateinit var interjectAction: View
    private lateinit var actionsRow: View
    private var voicePlayback: TeA2uiRenderer.PlaybackBinding? = null
    private lateinit var asrBadge: TextView
    private lateinit var ttsBadge: TextView
    private lateinit var batteryText: TextView
    private lateinit var wifiIcon: TePixelIconView
    private lateinit var signalIcon: TePixelIconView
    private lateinit var batteryIcon: TePixelIconView
    private lateinit var clockView: TextView
    private val surfaceTimes = HashMap<String, Long>()
    private val surfaceMeta = HashMap<String, String>()
    private val renderer = TeA2uiRenderer(
        activity, store, palette,
        onAction = { id, event -> listener.onSurfaceAction(id, event) },
        onStateChanged = { renderSurfaces() },
        timeForSurface = { id -> surfaceTimes[id] ?: 0L },
    )
    private val renderedSurfaces = LinkedHashMap<String, View>()
    private val renderedRevisions = HashMap<String, Long>()
    private var pendingReplyView: View? = null
    private var pendingTitleView: TextView? = null
    private var pendingDetailView: TextView? = null
    private var pendingSteps: List<String> = emptyList()

    /** Composer authority: same pure editing semantics as the original IM shell. */
    private var composer = ComposerState()

    init {
        renderer.onVoiceCard = { binding ->
            // Only the newest VoiceReply owns the live meter; an older card must not stay SPEAKING.
            voicePlayback?.stopPlayingVisual()
            voicePlayback = binding
        }
        root.addView(statusBar())
        root.addView(header())
        root.addView(agentLine())
        threadScroll.addView(thread, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(threadScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        queueView.apply {
            textSize = 11.5f
            setTextColor(palette.onPage)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            background = rounded(palette.card, TeTokens.R_KEY, palette.cardStroke)
            setPadding(dp(11), dp(7), dp(11), dp(7))
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            setOnClickListener { listener.onQueueMenu() }
        }
        root.addView(queueView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = dp(18); rightMargin = dp(18); bottomMargin = dp(4)
        })
        root.addView(actions())
        noticeView.apply {
            textSize = 12.5f; setTextColor(palette.noticeInk); gravity = Gravity.CENTER_VERTICAL
            background = rounded(palette.noticeBg, TeTokens.R_CARD); setPadding(dp(11), dp(7), dp(11), dp(7))
            visibility = View.GONE
            // Notices (sending/cancel/undo/errors) are announced without moving focus.
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        root.addView(noticeView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = dp(18); rightMargin = dp(18); bottomMargin = dp(8)
        })
        root.addView(draftDock(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = dp(12); rightMargin = dp(12); bottomMargin = dp(8)
        })
        emptyView.apply {
            text = "按住左侧 PTT 说话\n松开后文字写入草稿，核对后按 B 发送。\n语音不会自动发送，也不会离开本机。"
            textSize = 16f; setTextColor(palette.onPageSoft); setLineSpacing(dp(4).toFloat(), 1f)
            background = rounded(palette.card, TeTokens.R_CARD, palette.cardStroke)
            setPadding(dp(15), dp(14), dp(15), dp(15))
            tag = "empty"
        }
        thread.addView(emptyView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        renderDraft()
        refreshSystemStatus()
    }

    fun clearThread() {
        thread.removeAllViews()
        pendingReplyView = null
        pendingTitleView = null
        pendingDetailView = null
        pendingSteps = emptyList()
        voicePlayback = null
        renderedSurfaces.clear()
        renderedRevisions.clear()
        surfaceTimes.clear()
        surfaceMeta.clear()
        thread.addView(emptyView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
    }

    /** Associates A2UI cards created by one assistant message with its arrival time. */
    fun setSurfaceTimes(surfaceIds: List<String>, timeMs: Long, meta: String = "") {
        for (id in surfaceIds) {
            if (id.isBlank()) continue
            if (timeMs > 0L) surfaceTimes[id] = timeMs
            if (meta.isNotBlank()) surfaceMeta[id] = meta
        }
    }

    fun addUserMessage(text: String, timeMs: Long = 0L) {
        thread.removeView(emptyView)
        val timeLabel = MessageClock.format(timeMs)
        val bubble = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(palette.onPage, TeTokens.R_CARD)
            setPadding(dp(15), dp(9), dp(15), dp(8))
            tag = "user"
            addView(TextView(activity).apply {
                this.text = text; textSize = 22f; setTextColor(palette.card)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setLineSpacing(dp(2).toFloat(), 1f)
            })
            if (timeLabel.isNotEmpty()) addView(mono(timeLabel, 9, palette.onDockSoft, true).apply {
                gravity = Gravity.END; setPadding(0, dp(4), 0, 0)
                contentDescription = "消息时间 $timeLabel"
            })
        }
        thread.addView(bubble, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.END; bottomMargin = dp(12); leftMargin = dp(48)
        })
        scrollToLatest()
    }

    /**
     * Synchronises the thread with the A2UiStore: new surfaces are appended, changed surfaces
     * (cross-turn updateComponents/updateDataModel/local ChoicePicker writes) are re-rendered in
     * place, and deleted surfaces are removed. Existing order keeps the interleaving of user
     * bubbles and assistant cards across turns.
     */
    fun renderSurfaces() {
        val liveIds = store.surfaces().map { it.id }.toSet()
        for (id in renderedSurfaces.keys.toList()) {
            if (id !in liveIds) {
                renderedSurfaces.remove(id)?.let { thread.removeView(it) }
                renderedRevisions.remove(id)
            }
        }
        for (surface in store.surfaces()) {
            val existing = renderedSurfaces[surface.id]
            if (existing != null && renderedRevisions[surface.id] == surface.revision) continue
            val root = surface.components["root"]
            // R142: every assistant reply uses the same simple bubble. VoiceReply is still an
            // A2UI surface (its text/label/meta come from the A2UI component), but it is drawn as
            // a simple Markdown bubble with a visible "A2UI · VoiceReply" tag and replay footer
            // instead of the old fancy mic/waveform card. Other A2UI surfaces (DraftProposal,
            // ChoicePicker, Button/Row/Column/List) keep their native interactive rendering.
            val view = if (root != null && root.optString("component") == "VoiceReply") {
                voiceReplySimpleBubble(surface.id, root)
            } else {
                renderer.render(surface.id) ?: continue
            }
            view.tag = "a2ui"
            val params = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) }
            if (existing == null) {
                thread.removeView(emptyView)
                thread.addView(view, params)
            } else {
                val index = thread.indexOfChild(existing)
                thread.removeView(existing)
                if (index in 0 until thread.childCount) thread.addView(view, index, params) else thread.addView(view, params)
            }
            renderedSurfaces[surface.id] = view
            renderedRevisions[surface.id] = surface.revision
        }
        if (thread.childCount == 0) {
            thread.addView(emptyView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        }
        scrollToLatest()
    }

    /** A2UI VoiceReply rendered in the same simple Markdown bubble as plain assistant replies. */
    private fun voiceReplySimpleBubble(surfaceId: String, root: org.json.JSONObject): View {
        val markdown = store.text(surfaceId, root)
        val metaLabel = store.text(surfaceId, root, "meta")
        val label = store.text(surfaceId, root, "label").ifBlank { "声谈" }
        val badge = buildString {
            append("A2UI · VoiceReply")
            if (metaLabel.isNotBlank()) append(" · ").append(metaLabel)
        }
        return assistantBubble(
            markdown = markdown,
            timeMs = surfaceTimes[surfaceId] ?: 0L,
            meta = surfaceMeta[surfaceId].orEmpty(),
            a2uiBadge = badge,
        speechText = MarkdownFormatter.plainText(markdown),
        replayHint = "▶ 点按重播 · $label",
        // renderSurfaces() owns attaching this view. assistantBubble's normal plain-reply path
        // attaches itself; adding the returned card a second time crashes with
        // "The specified child already has a parent" when a persisted VoiceReply is restored.
        attach = false,
        )
    }

    /**
     * R142: one simple assistant bubble for every reply (A2UI VoiceReply or plain/legacy text).
     * Body is rendered with [MarkdownFormatter]; footer carries replay, optional A2UI badge,
     * client-observed turn duration and the message time. [meta] is app-produced JSON (never model
     * output) and may be blank for legacy history.
     */
    private fun assistantBubble(
        markdown: String,
        timeMs: Long,
        meta: String = "",
        a2uiBadge: String = "",
        speechText: String = "",
        replayHint: String = "▶ 点按重播",
        attach: Boolean = true,
    ): View {
        if (attach) thread.removeView(emptyView)
        val timeLabel = MessageClock.format(timeMs)
        val durationMs = try { org.json.JSONObject(meta.ifBlank { "{}" }).optLong("durationMs", 0L) } catch (_: Throwable) { 0L }
        val traceLines = ArrayList<String>()
        try {
            val arr = org.json.JSONObject(meta.ifBlank { "{}" }).optJSONArray("trace")
            if (arr != null) for (i in 0 until minOf(arr.length(), 20)) arr.optString(i).takeIf { it.isNotBlank() }?.let { traceLines.add(it) }
        } catch (_: Throwable) {
        }
        val spoken = speechText.ifBlank { MarkdownFormatter.plainText(markdown) }
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(palette.card, TeTokens.R_CARD, palette.cardStroke)
            setPadding(dp(14), dp(12), dp(14), dp(10))
            tag = if (a2uiBadge.isNotBlank()) "a2ui-voice" else "plain-assistant"
            isClickable = true
            isFocusable = true
            contentDescription = buildString {
                append("助手回复")
                if (a2uiBadge.isNotBlank()) append("，").append(a2uiBadge)
                if (durationMs > 0L) append("，用时 ").append(formatDuration(durationMs))
                append("：").append(spoken.take(1600))
                append("。点按重播")
            }
            setOnClickListener { listener.onReplayText(spoken) }
            if (a2uiBadge.isNotBlank()) {
                addView(mono(a2uiBadge, 9, palette.tealInk, true).apply {
                    setPadding(0, 0, 0, dp(5))
                    contentDescription = "A2UI 组件 $a2uiBadge"
                })
            }
            addView(TextView(activity).apply {
                text = MarkdownFormatter.render(markdown, palette)
                textSize = 19.5f; setTextColor(palette.onCard)
                setLineSpacing(dp(3).toFloat(), 1.05f)
            })
            if (traceLines.isNotEmpty()) {
                addView(LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(0, dp(7), 0, 0)
                    addView(mono("过程", 9, palette.muted, true))
                    traceLines.takeLast(8).forEach { line ->
                        addView(mono(line, 10, palette.onPageSoft).apply { setPadding(0, dp(2), 0, 0) })
                    }
                })
            }
            addView(LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(8), 0, 0)
                addView(mono(replayHint, 9, palette.tealInk, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                if (durationMs > 0L) addView(mono("用时 ${formatDuration(durationMs)}", 9, palette.muted, true).apply {
                    setPadding(0, 0, dp(8), 0)
                    contentDescription = "用时 ${formatDuration(durationMs)}"
                })
                if (timeLabel.isNotEmpty()) addView(mono(timeLabel, 9, palette.muted, true).apply {
                    contentDescription = "消息时间 $timeLabel"
                })
            })
        }
        if (attach) {
            thread.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) })
            scrollToLatest()
        }
        return card
    }

    private fun formatDuration(ms: Long): String {
        val seconds = ms / 1000.0
        return if (seconds < 10.0) String.format(java.util.Locale.US, "%.1f 秒", seconds) else "${Math.round(seconds)} 秒"
    }

    /** Plain-text assistant replies (legacy/local models) remain readable without A2UI. */
    fun addPlainAssistantReply(text: String, timeMs: Long = 0L, meta: String = "") {
        assistantBubble(markdown = text, timeMs = timeMs, meta = meta)
    }

    /**
     * Immediately after the user confirms a send, the message bubble is already in the thread.
     * This lightweight inline placeholder confirms the turn is in flight while the Agent works;
     * it is replaced by the real reply (or removed on cancel/failure).
     */
    fun showPendingReply(text: String = "已发送，Agent 正在处理…") {
        clearPendingReply()
        thread.removeView(emptyView)
        pendingSteps = emptyList()
        val title = txt(text, 15, palette.onPage, true)
        val detail = txt("已等待 0 秒 · 可按 B 或点「取消发送」", 12, palette.onPageSoft).apply {
            setPadding(0, dp(5), 0, 0)
            setLineSpacing(dp(2).toFloat(), 1.05f)
        }
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(palette.card, TeTokens.R_CARD, palette.cardStroke)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            tag = "pending-assistant"
            contentDescription = text
            addView(title)
            addView(detail)
        }
        pendingReplyView = card
        pendingTitleView = title
        pendingDetailView = detail
        thread.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) })
        scrollToLatest()
    }

    /**
     * R142: updates the pending bubble every second with elapsed time and (when the host supplies
     * them) latest activity lines such as "思考中…", "执行命令：…", "工具返回（1.2 秒）".
     * The bridge currently returns only the final reply, so today this shows elapsed time; the
     * signature is ready for the progress stream without changing the UI again.
     */
    fun updatePendingProgress(elapsedSec: Long, steps: List<String> = emptyList()) {
        val detail = pendingDetailView ?: return
        if (steps.isNotEmpty()) pendingSteps = steps
        val lines = pendingSteps
        val text = buildString {
            append("已等待 ").append(elapsedSec).append(" 秒")
            if (lines.isEmpty()) append(" · 可按 B 或点「取消发送」")
            else {
                append(" · 可按 B 或点「取消发送」\n")
                append(lines.takeLast(8).joinToString("\n"))
            }
        }
        detail.text = text
        detail.contentDescription = text
        pendingReplyView?.contentDescription = "${pendingTitleView?.text?.toString().orEmpty()}；$text"
    }

    fun clearPendingReply() {
        pendingReplyView?.let { thread.removeView(it) }
        pendingReplyView = null
        pendingTitleView = null
        pendingDetailView = null
        pendingSteps = emptyList()
        if (thread.childCount == 0) {
            thread.addView(emptyView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        }
    }

    private fun scrollToLatest() {
        threadScroll.post { threadScroll.fullScroll(View.FOCUS_DOWN) }
    }

    // ---- R144: voice-first goal bar ---------------------------------------------------------

    private fun goalBarView(): View = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(palette.inset, 14, palette.cardStroke)
        setPadding(dp(11), dp(5), dp(11), dp(5))
        tag = "goal-bar"
        goalStatusView.apply {
            text = "◎ 目标 · 未启动 · 点按展开 ▾"
            textSize = 12f
            setTextColor(palette.onPage)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            minHeight = dp(32)
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            contentDescription = "目标模式状态"
            setOnClickListener {
                goalExpanded = !goalExpanded
                applyGoalView()
            }
        }
        addView(goalStatusView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        goalButtonsRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, 0)
            visibility = View.GONE
        }
        addView(goalButtonsRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = dp(18); rightMargin = dp(18); bottomMargin = dp(4)
        }
    }

    private fun goalButton(label: String, primary: Boolean = false, action: String): TextView = TextView(activity).apply {
        text = label
        textSize = 12.5f
        setTextColor(if (primary) palette.inkOnSignal else palette.onCard)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        gravity = Gravity.CENTER
        minHeight = dp(42)
        setPadding(dp(6), dp(6), dp(6), dp(6))
        background = if (primary) pressed(palette.orangeHi, palette.orange, TeTokens.R_KEY, palette.orangeLo)
        else pressed(palette.card, palette.inset, TeTokens.R_KEY, palette.cardStroke)
        isClickable = true
        isFocusable = true
        contentDescription = label
        setOnClickListener { listener.onGoalAction(action) }
    }

    private fun rebuildGoalButtons(state: GoalState?, live: Boolean) {
        goalButtonsRow.removeAllViews()
        fun add(label: String, primary: Boolean, action: String, weight: Float = 1f) {
            goalButtonsRow.addView(goalButton(label, primary, action), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight).apply {
                if (goalButtonsRow.childCount > 0) marginStart = dp(6)
            })
        }
        if (!live) {
            add("刷新目标状态", false, "status", 1f)
            return
        }
        when (state?.phase) {
            "active" -> { add("暂停", true, "pause"); add("完成", false, "complete"); add("清除", false, "clear") }
            "paused" -> { add("继续", true, "resume"); add("完成", false, "complete"); add("清除", false, "clear") }
            "complete", "blocked" -> { add("清除", false, "clear"); add("刷新", false, "status") }
            else -> { add("语音启动目标", true, "voice_hint", 1.6f); add("刷新", false, "status", 0.8f) }
        }
    }

    /**
     * R144: renders the current DSH goal state (null = no goal) and live-session availability.
     * The bar is the no-IME control surface: tap 暂停/继续/完成/清除, or speak "启动目标，…".
     */
    fun setGoalState(state: GoalState?, live: Boolean, message: String = "", expanded: Boolean? = null) {
        goalBarState = state
        goalBarLive = live
        if (expanded != null) goalExpanded = expanded
        applyGoalView()
    }

    /**
     * R146: the goal component is a slim single-line chip by default and only expands its action
     * buttons on tap; it auto-collapses after every handled action (and when a goal completes or is
     * cleared) so the reading area is not covered. Voice commands still work while collapsed.
     */
    private fun applyGoalView() {
        val state = goalBarState
        val live = goalBarLive
        if (!::goalAction.isInitialized) return
        goalAction.contentDescription = when {
            !live -> "目标模式：当前会话未实时运行；点按打开指令菜单"
            state == null -> "目标模式：未启动；点按打开指令菜单"
            else -> "目标模式：${state.phaseLabel}，第 ${state.roundsStarted}/${state.maxGoalRounds} 轮，${state.objective}；点按打开指令菜单"
        }
        when {
            live && state?.phase == "active" -> {
                goalAction.setIcon("chip", palette.inkOnSignal)
                goalAction.background = pressed(palette.tealHi, palette.teal, TeTokens.R_CARD, palette.insetStroke, palette.insetStroke)
            }
            live && state?.phase == "paused" -> {
                goalAction.setIcon("chip", palette.inkOnSignal)
                goalAction.background = pressed(palette.orangeHi, palette.orange, TeTokens.R_CARD, palette.orangeLo, palette.orangeLo)
            }
            live && state?.phase == "blocked" -> {
                goalAction.setIcon("chip", palette.danger)
                goalAction.background = pressed(palette.card, palette.inset, TeTokens.R_CARD, palette.cardStroke, palette.cardStroke)
            }
            else -> {
                goalAction.setIcon("chip", palette.onPageSoft)
                goalAction.background = pressed(palette.card, palette.inset, TeTokens.R_CARD, palette.cardStroke, palette.cardStroke)
            }
        }
    }

    // ---- wall clock in the status strip -----------------------------------------------------
    private val clockHandler = Handler(Looper.getMainLooper())
    private val clockTick = object : Runnable {
        override fun run() {
            refreshClock()
            scheduleClock()
        }
    }

    private fun scheduleClock() {
        clockHandler.removeCallbacks(clockTick)
        clockHandler.postDelayed(clockTick, 60_000L - (System.currentTimeMillis() % 60_000L) + 100L)
    }

    private fun refreshClock() {
        if (!::clockView.isInitialized) return
        clockView.text = StatusClock.format(System.currentTimeMillis())
    }

    /** Called from Activity.onResume so the status-bar clock is visible and updates each minute. */
    fun startClock() {
        clockHandler.removeCallbacks(clockTick)
        refreshClock()
        scheduleClock()
    }

    fun stopClock() {
        clockHandler.removeCallbacks(clockTick)
    }

    fun setNotice(message: String, announce: Boolean = true) {
        if (message.isBlank()) {
            noticeView.visibility = View.GONE
        } else {
            // Per-second elapsed updates must not make TalkBack read the whole notice every
            // second; only state transitions (start, cancel, error, success) are announced.
            noticeView.accessibilityLiveRegion = if (announce) View.ACCESSIBILITY_LIVE_REGION_POLITE else View.ACCESSIBILITY_LIVE_REGION_NONE
            noticeView.text = message
            noticeView.visibility = View.VISIBLE
        }
    }

    /**
     * The dock's undo entry only exists while the host can actually restore a draft snapshot.
     * Called from every MainActivity.render(), so delete / voice edits / A2UI writes / undo /
     * new chat / restored conversations all share one source of truth (the undo stack).
     */
    fun setUndoAvailable(enabled: Boolean) {
        if (!::undoButton.isInitialized) return
        val target = if (enabled) View.VISIBLE else View.GONE
        if (undoButton.visibility != target) undoButton.visibility = target
    }

    /** Compatibility entry used by the native preview. */
    fun setDraft(text: String) {
        restoreComposer(ComposerState(text, text.length, text.length))
    }

    fun composerSnapshot(): ComposerState = composer.copy()

    fun applyRecognizedText(rawText: String, selection: ComposerSelection): Boolean {
        val edit = ComposerText.insert(
            composer.copy(selectionStart = selection.start, selectionEnd = selection.end),
            rawText,
        )
        if (!edit.changed) return false
        restoreComposer(edit.state)
        return true
    }

    fun deleteBackward(): Boolean {
        val edit = ComposerText.deleteBackward(composer)
        if (!edit.changed) return false
        restoreComposer(edit.state)
        return true
    }

    fun restoreComposer(state: ComposerState) {
        val start = state.selectionStart.coerceIn(0, state.text.length)
        val end = state.selectionEnd.coerceIn(0, state.text.length)
        composer = ComposerState(state.text, start, end)
        renderDraft()
    }

    fun clearComposer() = restoreComposer(ComposerState())

    fun setCurrentAgent(name: String, id: String) {
        agentView.text = "● $name  $id  ▾"
        // The visual dots/arrow are not meaningful to TalkBack; expose the current Agent name.
        agentView.contentDescription = "切换当前 Agent，当前 $name $id"
    }

    /** TE status strip: ASR input uses orange, TTS output uses teal; idle is neutral. */
    fun setServiceState(asr: String, tts: String) {
        if (!::asrBadge.isInitialized) return
        styleBadge(asrBadge, "ASR", asr, active = asr == "LISTEN" || asr == "DECODE", color = palette.orangeHi)
        styleBadge(ttsBadge, "TTS", tts, active = tts == "SPEAK", color = palette.tealHi)
    }

    fun refreshSystemStatus() {
        if (!::batteryText.isInitialized) return
        val context = activity.applicationContext
        val battery = try { context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) } catch (_: Exception) { null }
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val percent = StatusLevels.batteryPercent(level, scale)
        batteryText.text = if (level < 0) "--%" else "$percent%"
        val charging = battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) == BatteryManager.BATTERY_STATUS_CHARGING
        batteryIcon.setIcon("battery", if (charging) palette.orange else palette.onPage)
        val connected = try {
            @Suppress("DEPRECATION")
            val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
            @Suppress("DEPRECATION")
            cm?.activeNetworkInfo?.isConnected == true
        } catch (_: Throwable) { false }
        wifiIcon.setIcon("wifi", if (connected) palette.onPage else palette.muted)
        signalIcon.setIcon("signal", if (connected) palette.onPage else palette.muted)
    }

    private fun styleBadge(view: TextView, name: String, state: String, active: Boolean, color: Int) {
        view.text = "$name ● $state"
        view.setTextColor(if (active) palette.inkOnSignal else palette.muted)
        view.background = if (active) rounded(color, TeTokens.R_TAG) else null
    }

    private fun renderDraft() {
        val text = composer.text
        draftView.caret = -1
        if (text.isEmpty()) {
            draftView.text = "按住左侧 PTT 说话"
            draftView.setTextColor(palette.onDockSoft)
            draftView.contentDescription = "草稿输入框，当前为空。按住左侧 PTT 说话，松开后文字写入草稿"
            if (::draftScroll.isInitialized) draftScroll.post { draftScroll.scrollTo(0, 0) }
            return
        }
        val start = minOf(composer.selectionStart, composer.selectionEnd).coerceIn(0, text.length)
        val end = maxOf(composer.selectionStart, composer.selectionEnd).coerceIn(0, text.length)
        // Read the actual draft instead of the generic static hint; include caret/selection context.
        draftView.contentDescription = buildString {
            append("草稿输入框：")
            append(text)
            if (end > start) append("；已选中第 ${start + 1} 到第 $end 个字符")
            else append("；光标在第 ${start + 1} 个字符位置")
        }
        val styled = SpannableString(text)
        if (end > start) {
            styled.setSpan(BackgroundColorSpan((palette.teal and 0x00FFFFFF) or 0x66000000), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        draftView.text = styled
        draftView.setTextColor(palette.onDock)
        draftView.caret = composer.selectionEnd.coerceIn(0, text.length)
        draftView.invalidate()
        ensureDraftCaretVisible()
    }

    /** Keeps the caret/selection end visible inside the capped draft scroll viewport. */
    private fun ensureDraftCaretVisible() {
        if (!::draftScroll.isInitialized) return
        draftScroll.post {
            val layout = draftView.layout ?: return@post
            val viewport = (draftScroll.height - draftScroll.paddingTop - draftScroll.paddingBottom).coerceAtLeast(1)
            val content = layout.height + draftView.totalPaddingTop + draftView.totalPaddingBottom
            if (content <= viewport) {
                draftScroll.scrollTo(0, 0)
                return@post
            }
            val caret = draftView.caret.coerceIn(0, draftView.length())
            val line = layout.getLineForOffset(caret)
            val lineTop = layout.getLineTop(line) + draftView.totalPaddingTop
            val lineBottom = layout.getLineBottom(line) + draftView.totalPaddingTop
            val current = draftScroll.scrollY
            val target = when {
                lineTop < current -> lineTop
                lineBottom > current + viewport -> lineBottom - viewport
                else -> current
            }
            draftScroll.scrollTo(0, target.coerceIn(0, (content - viewport).coerceAtLeast(0)))
        }
    }

    private fun offsetAt(x: Float, y: Float): Int {
        val layout = draftView.layout ?: return composer.text.length
        val tx = (x - draftView.totalPaddingLeft).coerceAtLeast(0f)
        val ty = (y - draftView.totalPaddingTop).toInt().coerceIn(0, (layout.height - 1).coerceAtLeast(0))
        val line = layout.getLineForVertical(ty)
        return layout.getOffsetForHorizontal(line, tx).coerceIn(0, composer.text.length)
    }

    private fun statusBar(): View = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), dp(5), dp(12), dp(3))
        addView(mono("F300 // 声谈", 9, palette.onPageSoft, true))
        asrBadge = mono("ASR ● IDLE", 9, palette.muted, true).apply { setPadding(dp(4), dp(2), dp(4), dp(2)) }
        addView(asrBadge)
        ttsBadge = mono("TTS ● IDLE", 9, palette.muted, true).apply { setPadding(dp(4), dp(2), dp(4), dp(2)) }
        addView(ttsBadge)
        clockView = mono("--:--", 9, palette.onPage, true).apply {
            setPadding(dp(8), dp(2), dp(4), dp(2))
            contentDescription = "当前时间"
        }
        addView(clockView)
        addView(View(activity), LinearLayout.LayoutParams(0, 1, 1f))
        wifiIcon = icon("wifi", 15, palette.onPage); addView(wifiIcon)
        addView(mono("4G", 9, palette.onPageSoft).apply { setPadding(dp(2), 0, dp(2), 0) })
        signalIcon = icon("signal", 15, palette.onPage); addView(signalIcon)
        batteryIcon = icon("battery", 16, palette.onPage); addView(batteryIcon)
        batteryText = mono("--%", 9, palette.onPage, true).apply { setPadding(dp(2), 0, 0, 0) }
        addView(batteryText)
    }

    private fun header(): View = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(18), dp(4), dp(18), dp(10))
        addView(TePixelIconView(activity).apply {
            setIcon("mic", palette.inkOnSignal); background = rounded(palette.orange, TeTokens.R_CARD); setPadding(dp(10), dp(10), dp(10), dp(10))
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        addView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(10), 0, 0, 0)
            addView(txt("声谈", 31, palette.onPage, true))
            addView(mono("OFFLINE VOICE / F300 · v${BuildConfig.VERSION_NAME} / BUILD ${BuildConfig.VERSION_CODE}", 9, palette.muted, true).apply { setPadding(0, dp(4), 0, 0) })
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(hardKey("keys", palette.card, palette.onPage) { listener.onKeysClick() })
        addView(hardKey("sliders", palette.tealHi, palette.inkOnSignal) { listener.onSettingsClick() }.apply { (layoutParams as? LinearLayout.LayoutParams)?.marginStart = dp(8) })
    }

    private fun agentLine(): View = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(18), 0, dp(18), dp(8))
        addView(mono("CH.01", 9, palette.card, true).apply {
            background = rounded(palette.onPage, TeTokens.R_TAG); setPadding(dp(6), dp(4), dp(6), dp(4))
        })
        // Compact 48dp icon-only "new chat" lives in the agent row instead of a full-width bottom
        // button, so conversation reading space is not spent on a secondary action.
        newChatAction = TePixelIconView(activity).apply {
            setIcon("plus", palette.inkOnSignal)
            background = pressed(palette.tealHi, palette.teal, TeTokens.R_CARD, palette.insetStroke, palette.insetStroke)
            setPadding(dp(11), dp(11), dp(11), dp(11))
            contentDescription = "新建对话"
            setOnClickListener { listener.onNewChat() }
        }
        addView(newChatAction, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(6) })
        // R147: goal mode is one icon button in the agent row — no row, no text chip, no reserved
        // height. Tap opens the ShengTan toast command menu; colour shows active (teal) / paused.
        goalAction = TePixelIconView(activity).apply {
            setIcon("chip", palette.onPageSoft)
            background = pressed(palette.card, palette.inset, TeTokens.R_CARD, palette.cardStroke, palette.cardStroke)
            setPadding(dp(11), dp(11), dp(11), dp(11))
            contentDescription = "目标模式：未启动；点按打开指令菜单"
            setOnClickListener { listener.onGoalMenu() }
        }
        addView(goalAction, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(6) })
        addView(View(activity), LinearLayout.LayoutParams(0, 1, 1f))
        addView(agentView.apply {
            textSize = 11f; setTextColor(palette.onPage); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            // 48dp minimum touch target (was a 22.7dp text pill).
            minHeight = dp(48); minWidth = dp(48); gravity = Gravity.CENTER_VERTICAL
            background = pressed(palette.card, palette.inset, TeTokens.R_KEY, palette.onPageSoft, palette.onPageSoft); setPadding(dp(10), 0, dp(10), 0)
            contentDescription = "切换当前 Agent"
            setOnClickListener { listener.onAgentClick() }
        })
    }

    private fun actions(): View = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL; setPadding(dp(18), dp(2), dp(18), dp(8))
        // The idle action row is gone: replay lives on each reply card and new chat is the compact
        // icon in the agent row. Only the in-flight cancel CTA occupies this row while waiting.
        visibility = View.GONE
        actionsRow = this
        interjectAction = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            background = pressed(palette.orangeHi, palette.orange, TeTokens.R_CARD, palette.orangeLo, palette.orangeLo)
            addView(TePixelIconView(activity).apply { setIcon("send", palette.inkOnSignal); layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)) })
            addView(txt("立即插话", 15, palette.inkOnSignal, true).apply { setPadding(dp(6), 0, 0, 0) })
            contentDescription = "立即插话：打断当前回复并马上发送草稿或队列首条"
            isClickable = true; isFocusable = true
            setOnClickListener { listener.onInterject() }
        }
        addView(interjectAction, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(8) })
        cancelSendAction = actionButton("stop", palette.danger, "取消发送") { listener.onCancelSend() }.apply { visibility = View.GONE }
        addView(cancelSendAction, LinearLayout.LayoutParams(0, dp(48), 1f))
    }

    /** Shows the full-width cancel CTA only while an AI turn is in flight; idle reading stays clean. */
    fun setSending(active: Boolean) {
        if (!::actionsRow.isInitialized || !::cancelSendAction.isInitialized) return
        actionsRow.visibility = if (active) View.VISIBLE else View.GONE
        cancelSendAction.visibility = if (active) View.VISIBLE else View.GONE
        if (::interjectAction.isInitialized) interjectAction.visibility = if (active) View.VISIBLE else View.GONE
        if (::newChatAction.isInitialized) {
            newChatAction.isEnabled = !active
            newChatAction.alpha = if (active) 0.45f else 1f
        }
    }

    /** R149: shows queued voice messages above the action row; tap opens the queue toast menu. */
    fun setQueue(items: List<String>) {
        if (items.isEmpty()) {
            queueView.visibility = View.GONE
            queueView.text = ""
            queueView.contentDescription = "没有排队消息"
        } else {
            val preview = items.joinToString("  ·  ") { item -> if (item.length > 16) item.take(15) + "…" else item }
            queueView.text = "排队中 ${items.size} 条：$preview  ▸"
            queueView.contentDescription = "排队中 ${items.size} 条：${items.joinToString("；")}；点按打开队列菜单，可立即插话或清空队列"
            queueView.visibility = View.VISIBLE
        }
    }

    /** Playback state is rendered on the VoiceReply cards' own play/stop bar (see PlaybackBinding). */
    fun setSpeaking(active: Boolean) {
        // Retained for callers; the old bottom replay button no longer exists.
    }

    /** Live playback telemetry from SpeechPlayer: real waveform, elapsed/total time and progress. */
    fun setPlayback(playing: Boolean, playedMs: Long, totalMs: Long, level: Float) {
        voicePlayback?.update(playing, playedMs, totalMs, level)
    }

    private fun actionButton(iconName: String, color: Int, label: String, click: () -> Unit): LinearLayout = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
        background = pressed(palette.card, palette.inset, TeTokens.R_CARD, palette.cardStroke, palette.cardStroke)
        addView(TePixelIconView(activity).apply { setIcon(iconName, color); layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)) })
        addView(txt(label, 15, palette.onCard, true).apply { setPadding(dp(6), 0, 0, 0) })
        contentDescription = label
        setOnClickListener { click() }
    }

    private fun draftDock(): View = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL; background = rounded(palette.dock, TeTokens.R_CARD, palette.dockStroke)
        setPadding(dp(13), dp(9), dp(13), dp(9))
        addView(LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(mono("DRAFT // 草稿", 10, palette.onDock, true).apply { gravity = Gravity.CENTER_VERTICAL }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(mono("B SEND · A DEL", 9, palette.onDockSoft).apply { gravity = Gravity.CENTER_VERTICAL })
            undoButton = undoEntry().also {
                addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)).apply { marginStart = dp(8) })
            }
        })
        // The draft lives inside a capped ScrollView: it grows line by line, then scrolls with a
        // permanently visible teal thumb (fadeScrollbars disabled). Vertical drags over overflowing
        // text are handled by the ScrollView; horizontal drags still select text in TeDraftView.
        draftScroll = TeDraftScrollView(activity, palette.tealHi, (palette.onDockSoft and 0x00FFFFFF) or 0x40000000).apply {
            maxHeightPx = dp(160)
            isFillViewport = false
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            background = rounded(palette.dockField, TeTokens.R_CARD)
            minimumHeight = dp(48)
            addView(draftView, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        draftView.apply {
            textSize = 21f; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); setLineSpacing(dp(3).toFloat(), 1f)
            setPadding(dp(12), dp(11), dp(17), dp(11))
            includeFontPadding = false
            isSingleLine = false
            minHeight = dp(48)
            isVerticalScrollBarEnabled = false
            contentDescription = "草稿输入框，点按移动光标，拖动框选文字；内容超过四行时右侧有滚动条，可上下拖动查看"
            setOnTouchListener { _, event ->
                if (composer.text.isEmpty()) return@setOnTouchListener true
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        val anchor = offsetAt(event.x, event.y)
                        composer = ComposerState(composer.text, anchor, anchor)
                        draftView.anchor = anchor
                        draftView.invalidate()
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val focus = offsetAt(event.x, event.y)
                        val anchor = draftView.anchor.coerceIn(0, composer.text.length)
                        composer = ComposerState(composer.text, anchor, focus)
                        renderDraft()
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> true
                    else -> false
                }
            }
        }
        addView(draftScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(7) })
    }

    /**
     * Small "撤销" capsule that sits in the dock title row to the right of "B SEND · A DEL".
     * It is 48dp tall (and ~66dp wide at 13sp) so the touch target stays comfortable on the
     * 480x800 panel without adding another row or restoring the old PTT/B/A keycaps. GONE until
     * the host reports an undoable edit, so the idle dock keeps its original height.
     */
    private fun undoEntry(): View = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
        background = pressed(palette.orangeHi, palette.orange, TeTokens.R_ROUND)
        setPadding(dp(11), 0, dp(12), 0)
        addView(TePixelIconView(activity).apply {
            setIcon("back", palette.inkOnSignal)
            layoutParams = LinearLayout.LayoutParams(dp(14), dp(14))
        })
        addView(txt("撤销", 13, palette.inkOnSignal, true).apply { setPadding(dp(4), 0, 0, 0) })
        contentDescription = "撤销上一步"
        isFocusable = true
        visibility = View.GONE
        setOnClickListener { listener.onUndo() }
    }

    private fun hardKey(iconName: String, color: Int, tint: Int, click: () -> Unit): View = TePixelIconView(activity).apply {
    val pressColor = if (color == palette.tealHi) palette.teal else palette.inset
    setIcon(iconName, tint); background = pressed(color, pressColor, TeTokens.R_CARD, palette.insetStroke, palette.insetStroke); setPadding(dp(11), dp(11), dp(11), dp(11))
        contentDescription = if (iconName == "keys") "按键说明" else "设置"
        setOnClickListener { click() }
}.also { it.layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)) }

    private fun icon(name: String, sizeDp: Int, color: Int): TePixelIconView = TePixelIconView(activity).apply {
        setIcon(name, color); layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    }
    private fun txt(value: String, sp: Int, color: Int, medium: Boolean = false): TextView = TextView(activity).apply {
        text = value; textSize = sp.toFloat(); setTextColor(color); includeFontPadding = false
        typeface = Typeface.create(if (medium) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
    }
    private fun mono(value: String, sp: Int, color: Int, medium: Boolean = false): TextView = txt(value, sp, color, medium).apply {
        typeface = Typeface.create(if (medium) "monospace" else "monospace", if (medium) Typeface.BOLD else Typeface.NORMAL)
    }
    private fun rounded(color: Int, radiusDp: Int, stroke: Int? = null): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE; setColor(color); cornerRadius = dp(radiusDp).toFloat(); if (stroke != null) setStroke(dp(1), stroke)
    }
    private fun pressed(normal: Int, pressed: Int, radiusDp: Int, normalStroke: Int? = null, pressedStroke: Int? = null): StateListDrawable =
        StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), rounded(pressed, radiusDp, pressedStroke))
            addState(intArrayOf(), rounded(normal, radiusDp, normalStroke))
        }
    private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density).toInt()
}
