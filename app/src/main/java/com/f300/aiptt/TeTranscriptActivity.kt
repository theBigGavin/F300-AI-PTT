package com.f300.aiptt

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * R165: read-only on-device view of the bound desktop session's sanitized host transcript.
 * The bridge returns only the latest 40 user/assistant text messages (each bounded to 4000
 * chars); no system prompt, reasoning, tool args/results, edit or delete operations exist here.
 * ShengTan-native page, no IME/system controls/TTS, text is never logged or persisted to disk.
 */
class TeTranscriptActivity : Activity() {
    private lateinit var ui: TeUiKit
    private lateinit var palette: TePalette
    private lateinit var content: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var refreshButton: TextView
    private lateinit var jumpOldestButton: TextView
    private lateinit var jumpNewestButton: TextView
    private val handler = Handler(Looper.getMainLooper())
    private val client = OpenAiClient()
    private var loading = false
    private var loadingOlder = false
    private var autoLoadingOlder = false
    private var olderProgressLoaded = 0
    private var olderProgressTotal = 0
    private var olderProgressRemaining = 0
    private val olderControls = mutableListOf<TextView>()
    private val olderStopControls = mutableListOf<TextView>()
    @Volatile
    private var cancelContinuousOlder = false
    private var scrollToNewestOnRender = false
    private var roleFilter = ""
    private val filterButtons = mutableMapOf<String, TextView>()
    private var ticket = 0
    private var transcript: HostTranscript? = null
    private var errorText = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        palette = TePalettes.of(this)
        ui = TeUiKit(this, palette)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(palette.pageTop, palette.pageBottom))
        }
        root.addView(topBar())
        root.addView(filterBar())
        scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(18), ui.dp(4), ui.dp(18), ui.dp(28))
        }
        scroll.addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(bottomNav())
        setContentView(root)
        render()
        load()
    }

    override fun onResume() {
        super.onResume()
        if (::content.isInitialized && transcript == null && !loading) load()
    }

    private fun topBar(): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(ui.dp(18), ui.dp(10), ui.dp(18), ui.dp(8))
        addView(TePixelIconView(this@TeTranscriptActivity).apply {
            setIcon("back", palette.onCard)
            background = ui.pressed(palette.card, palette.inset, TeTokens.R_CARD, palette.cardStroke)
            setPadding(ui.dp(11), ui.dp(11), ui.dp(11), ui.dp(11))
            contentDescription = "返回设置"
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(ui.dp(46), ui.dp(46)))
        addView(ui.txt("会话记录", 25f, palette.onPage, true).apply { setPadding(ui.dp(12), 0, 0, 0) })
        addView(View(this@TeTranscriptActivity), LinearLayout.LayoutParams(0, 1, 1f))
        refreshButton = ui.txt("刷新", 13f, palette.onCard, true).apply {
            gravity = Gravity.CENTER
            minimumHeight = ui.dp(46)
            setPadding(ui.dp(14), 0, ui.dp(14), 0)
            background = ui.pressed(palette.card, palette.inset, TeTokens.R_KEY, palette.cardStroke)
            isClickable = true
            isFocusable = true
            contentDescription = "刷新主机会话记录"
            setOnClickListener { if (!loading && !loadingOlder) load() }
        }
        addView(refreshButton)
    }

    /** R167: always-visible tap-only role scope; no text input, applies to the full sanitized set. */
    private fun filterBar(): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(ui.dp(18), 0, ui.dp(18), ui.dp(8))
        listOf("" to "全部消息", "user" to "只看我", "assistant" to "只看 DSH").forEachIndexed { index, (key, label) ->
            val button = ui.txt(label, 13.5f, palette.onCard, true).apply {
                gravity = Gravity.CENTER
                minimumHeight = ui.dp(46)
                setPadding(0, 0, 0, 0)
                contentDescription = "筛选会话记录：${HostTranscriptFormat.filterLabel(key)}"
                setOnClickListener {
                    if (!loading && !loadingOlder && roleFilter != key) {
                        roleFilter = key
                        load()
                    }
                }
            }
            filterButtons[key] = button
            addView(button, LinearLayout.LayoutParams(0, ui.dp(46), 1f).apply {
                if (index > 0) marginStart = ui.dp(6)
            })
        }
    }

    private fun syncFilterBar(busy: Boolean) {
        for ((key, button) in filterButtons) {
            val selected = roleFilter == key
            button.background = if (selected) ui.pressed(palette.orangeHi, palette.orange, TeTokens.R_KEY, palette.orangeLo)
            else ui.pressed(palette.card, palette.inset, TeTokens.R_KEY, palette.cardStroke)
            button.setTextColor(if (selected) palette.inkOnSignal else palette.onCard)
            button.alpha = if (busy) 0.55f else 1f
            button.isEnabled = !busy
            button.isClickable = !busy
            button.isFocusable = !busy
        }
    }

    /**
     * R169: fixed tap-only navigation for long histories. Loading all older pages leaves the
     * viewport at the newest end; one tap must be enough to reach the oldest loaded message and
     * return. No drag gesture or keyboard shortcut is required.
     */
    private fun bottomNav(): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(ui.dp(18), ui.dp(6), ui.dp(18), ui.dp(10))
        jumpOldestButton = ui.txt("跳到最早已加载", 13.5f, palette.onCard, true).apply {
            gravity = Gravity.CENTER
            minimumHeight = ui.dp(46)
            setPadding(ui.dp(10), 0, ui.dp(10), 0)
            background = ui.pressed(palette.card, palette.inset, TeTokens.R_KEY, palette.cardStroke)
            contentDescription = "跳到已加载消息的最早一条"
            setOnClickListener {
                if (!loading && !loadingOlder) {
                    scroll.post { if (!isDestroyed) scroll.fullScroll(View.FOCUS_UP) }
                }
            }
        }
        jumpNewestButton = ui.txt("回到最新消息", 13.5f, palette.tealInk, true).apply {
            gravity = Gravity.CENTER
            minimumHeight = ui.dp(46)
            setPadding(ui.dp(10), 0, ui.dp(10), 0)
            background = ui.pressed(palette.card, palette.inset, TeTokens.R_KEY, palette.cardStroke)
            contentDescription = "回到最新消息，滚到已加载内容的末尾"
            setOnClickListener {
                if (!loading && !loadingOlder) {
                    scroll.post { if (!isDestroyed) scroll.fullScroll(View.FOCUS_DOWN) }
                }
            }
        }
        addView(jumpOldestButton, LinearLayout.LayoutParams(0, ui.dp(46), 1f))
        addView(jumpNewestButton, LinearLayout.LayoutParams(0, ui.dp(46), 1f).apply { marginStart = ui.dp(6) })
    }

    private fun syncBottomNav(busy: Boolean) {
        if (!::jumpOldestButton.isInitialized || !::jumpNewestButton.isInitialized) return
        for (button in listOf(jumpOldestButton, jumpNewestButton)) {
            button.alpha = if (busy) 0.45f else 1f
            button.isEnabled = !busy
            button.isClickable = !busy
            button.isFocusable = !busy
        }
    }

    private fun render() {
        content.removeAllViews()
        olderControls.clear()
        olderStopControls.clear()
        val busyAny = loading || loadingOlder
        syncFilterBar(busyAny)
        syncBottomNav(busyAny)
        refreshButton.alpha = if (busyAny) 0.45f else 1f
        refreshButton.isEnabled = !busyAny
        val scrollToNewest = scrollToNewestOnRender
        scrollToNewestOnRender = false
        if (loading) {
            content.addView(ui.mono("声谈 // DSH HISTORY", 10, palette.orangeInk, true).apply { setPadding(ui.dp(2), ui.dp(14), 0, ui.dp(8)) })
            content.addView(ui.txt("正在读取主机会话记录…", 17f, palette.onPage, true))
            content.addView(ui.txt("只读取主机会话中最近的用户与助手文字消息；不会读取或显示系统提示、思考过程、工具参数与结果。", 13f, palette.onPageSoft).apply {
                setPadding(0, ui.dp(10), 0, 0)
                setLineSpacing(ui.dp(3).toFloat(), 1.16f)
            })
            return
        }
        val state = transcript
        if (state == null || !state.ok) {
            content.addView(ui.mono("声谈 // DSH HISTORY", 10, palette.orangeInk, true).apply { setPadding(ui.dp(2), ui.dp(14), 0, ui.dp(8)) })
            content.addView(ui.txt("无法读取主机会话记录", 18f, palette.onPage, true))
            content.addView(ui.txt(errorText.ifBlank { "请稍后刷新重试。" }, 13f, palette.danger, true).apply {
                setPadding(0, ui.dp(10), 0, ui.dp(12))
                setLineSpacing(ui.dp(3).toFloat(), 1.16f)
            })
            content.addView(ui.txt("重试", 14f, palette.inkOnSignal, true).apply {
                gravity = Gravity.CENTER
                minimumHeight = ui.dp(48)
                setPadding(ui.dp(28), 0, ui.dp(28), 0)
                background = ui.pressed(palette.orangeHi, palette.orange, TeTokens.R_KEY, palette.orangeLo)
                isClickable = true
                isFocusable = true
                contentDescription = "重试读取主机会话记录"
                setOnClickListener { if (!loading) load() }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ui.dp(48)))
            return
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ui.rounded(palette.card, 14, palette.cardStroke)
            setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12))
            addView(ui.mono("声谈 // 只读会话记录", 10, palette.orangeInk, true))
            addView(ui.txt(state.title, 17f, palette.onCard, true).apply {
                setPadding(0, ui.dp(5), 0, 0)
                setLineSpacing(ui.dp(2).toFloat(), 1.12f)
            })
            val filterPrefix = if (roleFilter.isBlank()) "" else "${HostTranscriptFormat.filterLabel(roleFilter)} · "
            addView(ui.txt(filterPrefix + HostTranscriptFormat.summary(state), 12f, palette.onCardSoft, true).apply {
                setPadding(0, ui.dp(5), 0, 0)
                setLineSpacing(ui.dp(2).toFloat(), 1.12f)
            })
            addView(ui.txt("仅本机只读展示文字消息 · 不含思考/工具内容 · 不支持编辑或删除", 11.5f, palette.muted, true).apply {
                setPadding(0, ui.dp(5), 0, 0)
                setLineSpacing(ui.dp(2).toFloat(), 1.1f)
            })
        }
        content.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(10) })
        if (state.messages.isEmpty()) {
            content.addView(ui.txt(if (roleFilter.isBlank()) "当前会话还没有可显示的用户或助手文字消息。" else "当前筛选「${HostTranscriptFormat.filterLabel(roleFilter)}」下没有可显示的已净化文字消息。", 13f, palette.onPageSoft).apply {
                setPadding(ui.dp(2), ui.dp(18), ui.dp(2), 0)
            })
            return
        }
        if (state.hasOlder || state.start > 0) {
            content.addView(loadOlderControl(state), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(48)).apply { topMargin = ui.dp(8) })
        }
        state.messages.forEach { message -> content.addView(messageCard(message)) }
        content.addView(ui.txt(HostTranscriptFormat.footer(state), 12f, if (state.hasOlder || state.start > 0) palette.muted else palette.tealInk, true).apply {
            gravity = Gravity.CENTER
            setPadding(ui.dp(4), ui.dp(14), ui.dp(4), 0)
            setLineSpacing(ui.dp(2).toFloat(), 1.12f)
            contentDescription = HostTranscriptFormat.footer(state)
        })
        // Newest-first auto-scroll lands at the bottom; keep the older-page action reachable there too.
        if (state.hasOlder || state.start > 0) {
            content.addView(loadOlderControl(state), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(48)).apply { topMargin = ui.dp(8) })
            content.addView(loadAllOlderControl(state), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(48)).apply { topMargin = ui.dp(6) })
        }
        if (scrollToNewest) scroll.post { if (!isDestroyed) scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun loadOlderControl(state: HostTranscript): TextView {
        val canLoadOlder = !loadingOlder && !loading
        val progress = if (loadingOlder && olderProgressTotal > 0) " 已加载 ${olderProgressLoaded}/${olderProgressTotal}" else ""
        val olderLabel = if (loadingOlder) "正在加载更早消息…$progress" else "加载更早消息（还有 ${state.start} 条）"
        return ui.txt(olderLabel, 13.5f, if (canLoadOlder) palette.orangeInk else palette.muted, true).apply {
            gravity = Gravity.CENTER
            minimumHeight = ui.dp(48)
            setPadding(ui.dp(12), 0, ui.dp(12), 0)
            background = ui.pressed(palette.card, palette.inset, TeTokens.R_KEY, palette.cardStroke)
            contentDescription = if (loadingOlder) "正在加载更早的主机会话消息" else "加载更早消息，还有 ${state.start} 条未加载"
            setOnClickListener { if (canLoadOlder) loadOlder() }
            isEnabled = canLoadOlder
            isClickable = canLoadOlder
            isFocusable = canLoadOlder
            alpha = if (canLoadOlder) 1f else 0.52f
            olderControls.add(this)
        }
    }

    /** R168: a second explicit tap action loads older pages back-to-back with live progress. */
    private fun loadAllOlderControl(state: HostTranscript): TextView {
        val canLoadOlder = !loadingOlder && !loading
        val canStop = autoLoadingOlder && !cancelContinuousOlder
        val interactive = canLoadOlder || canStop
        val loaded = if (olderProgressTotal > 0) olderProgressLoaded else state.returned
        val total = if (olderProgressTotal > 0) olderProgressTotal else state.total
        val label = when {
            cancelContinuousOlder -> "正在停止连续加载…"
            autoLoadingOlder -> "停止连续加载（已加载 $loaded/$total）"
            loadingOlder -> "正在加载更早消息…"
            else -> "连续加载全部（还有 ${state.start} 条）"
        }
        return ui.txt(label, 13.5f, if (canStop || cancelContinuousOlder) palette.inkOnSignal else if (canLoadOlder) palette.tealInk else palette.muted, true).apply {
            gravity = Gravity.CENTER
            minimumHeight = ui.dp(48)
            setPadding(ui.dp(12), 0, ui.dp(12), 0)
            background = if (canStop || cancelContinuousOlder) ui.pressed(palette.orangeHi, palette.orange, TeTokens.R_KEY, palette.orangeLo)
            else ui.rounded(palette.card, TeTokens.R_KEY, palette.cardStroke)
            contentDescription = when {
                cancelContinuousOlder -> "正在停止连续加载，已加载 $loaded 共 $total 条"
                autoLoadingOlder -> "停止连续加载，已加载 $loaded 共 $total 条；点击保留已加载页并停止"
                canLoadOlder -> "连续加载全部更早消息，还有 ${state.start} 条未加载"
                else -> "正在加载更早消息，暂不可重复操作"
            }
            setOnClickListener {
                if (canStop) requestStopContinuousOlder()
                else if (canLoadOlder) loadOlder(auto = true)
            }
            isEnabled = interactive
            isClickable = interactive
            isFocusable = interactive
            alpha = if (interactive) 1f else 0.52f
            olderStopControls.add(this)
        }
    }

    /** R170: stop after the in-flight page; previously validated pages are still committed. */
    private fun requestStopContinuousOlder() {
        if (!autoLoadingOlder || cancelContinuousOlder) return
        cancelContinuousOlder = true
        for (button in olderStopControls) {
            button.text = "正在停止连续加载…"
            button.contentDescription = "正在停止连续加载，已请求停止，等待当前页返回"
            button.isEnabled = false
            button.isClickable = false
            button.isFocusable = false
            button.alpha = 0.6f
        }
        TeToast.show(this, "正在停止连续加载；已完成校验的页会保留。", 2600L)
    }

    private fun messageCard(message: HostTranscriptMessage): View {
        val isUser = message.role == "user"
        val accent = if (isUser) palette.orangeInk else palette.tealInk
        val stamp = HostTranscriptFormat.timestamp(message.time)
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = if (isUser) ui.rounded(palette.inset, 14, palette.insetStroke) else ui.rounded(palette.card, 14, palette.cardStroke)
            setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(12))
            isClickable = true
            isFocusable = true
            setOnClickListener { showMessageCopyMenu(message) }
            val meta = LinearLayout(this@TeTranscriptActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(ui.mono(HostTranscriptFormat.roleLabel(message.role), 10, accent, true).apply {
                    letterSpacing = 0.04f
                    contentDescription = if (isUser) "用户消息" else "DSH 回复"
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                if (stamp.isNotBlank()) addView(ui.txt(stamp, 11f, palette.muted, true))
            }
            addView(meta)
            addView(ui.txt(message.text, 14f, palette.onCard).apply {
                setPadding(0, ui.dp(7), 0, 0)
                setLineSpacing(ui.dp(3).toFloat(), 1.16f)
            })
        }.also {
            (it.layoutParams ?: LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)).also { params ->
                (params as LinearLayout.LayoutParams).topMargin = ui.dp(8)
                it.layoutParams = params
            }
        }
    }

    /**
     * R171: explicit tap-only per-message copy. The self-drawn menu warns that clipboard content
     * becomes visible to other apps on paste. Only the original message body is copied; role
     * labels, timestamps, UI state and any other messages are excluded. No automatic copying,
     * TTS, logging of the body, or disk persistence.
     */
    private fun showMessageCopyMenu(message: HostTranscriptMessage) {
        if (loading || loadingOlder) {
            TeToast.show(this, "正在处理会话记录，请稍候…")
            return
        }
        val who = if (message.role == "assistant") "DSH 回复" else "用户消息"
        val menu = TeMenu(this, "消息操作 · $who", "只读正文 ${message.text.length} 字符 · 仅点按后复制，不含角色、时间或其他消息")
        menu.option("复制这条${who}正文", "写入系统剪贴板；其他应用粘贴时可能可见，请留意隐私") {
            menu.dismiss()
            copyMessageBody(message)
        }
        menu.option("关闭", "不写入剪贴板") { menu.dismiss() }
        menu.show()
    }

    private fun copyMessageBody(message: HostTranscriptMessage) {
        try {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("声谈主机会话消息", message.text))
            TeToast.show(this, HostTranscriptFormat.copyConfirmation(message), 3000L)
        } catch (_: Throwable) {
            TeToast.show(this, "复制失败，系统剪贴板暂时不可用。", 3200L)
        }
    }

    private fun load() {
        if (loading) return
        val myTicket = ++ticket
        val agent = TeAgentRuntime.shared(applicationContext).current()
        val sessionId = agent?.let { AgentSessionStore(applicationContext).sessionId(it.agentId) }.orEmpty()
        val cfg = if (agent != null) AppConfig.load(this).forDshAgent(agent) else null
        if (agent == null || cfg == null || sessionId.isBlank()) {
            transcript = null
            errorText = "尚未建立 DSH 会话。请先在声谈主界面进行一次语音对话，再回来查看主机会话记录。"
            loading = false
            render()
            return
        }
        loading = true
        loadingOlder = false
        errorText = ""
        render()
        Thread {
            val result = client.fetchHostTranscript(cfg, sessionId, role = roleFilter)
            handler.post {
                if (isDestroyed || myTicket != ticket) return@post
                loading = false
                if (result.ok) {
                    transcript = result
                    errorText = ""
                    scrollToNewestOnRender = true
                } else {
                    transcript = null
                    errorText = result.errorMessage.ifBlank { "请稍后刷新重试。" }
                    scrollToNewestOnRender = false
                }
                render()
            }
        }.start()
    }

    /**
     * R166/R168: fetch the next older page strictly before the current oldest index and prepend it.
     * With [auto] true the same explicit action walks older pages back-to-back until exhausted,
     * an invalid/mismatched page arrives, or the Activity is destroyed. Progress is shown on the
     * existing app-drawn controls; only the final committed list is re-rendered once at the end.
     */
    private fun loadOlder(auto: Boolean = false) {
        if (loading || loadingOlder) return
        val current = transcript ?: return
        if (!current.ok || !current.hasOlder || current.start <= 0) return
        val myTicket = ticket
        val agent = TeAgentRuntime.shared(applicationContext).current()
        val sessionId = agent?.let { AgentSessionStore(applicationContext).sessionId(it.agentId) }.orEmpty()
        val cfg = if (agent != null) AppConfig.load(this).forDshAgent(agent) else null
        if (agent == null || cfg == null || sessionId.isBlank()) {
            TeToast.show(this, "当前会话绑定不可用，无法加载更早消息。", 3200L)
            return
        }
        val oldY = scroll.scrollY
        val oldHeight = content.height
        loadingOlder = true
        autoLoadingOlder = auto
        cancelContinuousOlder = false
        olderProgressLoaded = 0
        olderProgressTotal = 0
        olderProgressRemaining = current.start
        render()
        Thread {
            var mergedState = current
            var pages = 0
            var failure = ""
            while (mergedState.hasOlder && mergedState.start > 0 && pages < 32 && !cancelContinuousOlder) {
                val result = client.fetchHostTranscript(cfg, sessionId, before = mergedState.start, limit = 40, role = roleFilter)
                if (isDestroyed || myTicket != ticket) break
                val next = if (result.ok) HostTranscriptFormat.prependOlder(mergedState, result) else null
                if (next == null) {
                    failure = if (result.ok) "更早消息分页校验失败，已保留现有记录。" else result.errorMessage.ifBlank { "请稍后重试。" }
                    break
                }
                mergedState = next
                pages++
                if (!auto) break
                val loaded = mergedState.returned
                val total = mergedState.total
                val remaining = mergedState.start
                handler.post {
                    if (isDestroyed || myTicket != ticket || !loadingOlder) return@post
                    if (!autoLoadingOlder || cancelContinuousOlder) return@post
                    olderProgressLoaded = loaded
                    olderProgressTotal = total
                    olderProgressRemaining = remaining
                    for (button in olderControls) {
                        button.text = "正在连续加载… $loaded/$total（更早 $remaining 条）"
                        button.contentDescription = "正在连续加载更早消息，已加载 $loaded 共 $total 条，更早 $remaining 条未加载"
                    }
                    for (button in olderStopControls) {
                        button.text = "停止连续加载（已加载 $loaded/$total）"
                        button.contentDescription = "停止连续加载，已加载 $loaded 共 $total 条；点击保留已加载页并停止"
                    }
                }
            }
            handler.post {
                if (isDestroyed || myTicket != ticket) return@post
                val stoppedByUser = cancelContinuousOlder
                cancelContinuousOlder = false
                loadingOlder = false
                autoLoadingOlder = false
                if (pages > 0) {
                    transcript = mergedState
                    render()
                    scroll.post {
                        if (!isDestroyed) scroll.scrollTo(0, (oldY + (content.height - oldHeight)).coerceAtLeast(0))
                    }
                    val notice = when {
                        failure.isNotBlank() -> "已加载到最近 ${mergedState.returned} 条；继续加载中断：$failure"
                        !mergedState.hasOlder -> if (auto) "已加载全部 ${mergedState.returned} 条消息。" else ""
                        stoppedByUser -> "已停止连续加载，当前已加载最近 ${mergedState.returned} 条；更早 ${mergedState.start} 条未加载。"
                        auto -> "已连续加载 $pages 页，当前已加载最近 ${mergedState.returned} 条；更早 ${mergedState.start} 条未加载。"
                        else -> ""
                    }
                    if (notice.isNotBlank()) TeToast.show(this, notice, 4200L)
                } else {
                    render()
                    scroll.post { if (!isDestroyed) scroll.scrollTo(0, oldY) }
                    TeToast.show(
                        this@TeTranscriptActivity,
                        if (failure.isNotBlank()) "加载更早消息失败：$failure" else "没有更多可加载的更早消息。",
                        3600L,
                    )
                }
            }
        }.start()
    }

    override fun onDestroy() {
        ticket++
        super.onDestroy()
    }
}
