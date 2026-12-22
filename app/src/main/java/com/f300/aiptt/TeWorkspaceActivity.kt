package com.f300.aiptt

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Phase C: native DSH Workspace & Sessions browser.
 *
 * Lists DSH workspaces (select one for new sessions, create a new workspace with a prefilled
 * directory), lists the sessions attached to the selected workspace, loads a chosen session's
 * read-only transcript into the main conversation view (the next voice turn then resumes that DSH
 * session), and can start a fresh session in the selected workspace.
 */
class TeWorkspaceActivity : Activity() {
    private lateinit var runtime: TeAgentRuntime
    private lateinit var sessionStore: AgentSessionStore
    private lateinit var ui: TeUiKit
    private lateinit var palette: TePalette
    private lateinit var rootView: LinearLayout
    private lateinit var content: LinearLayout
    private lateinit var scrollView: ScrollView
    private val handler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private val client = DshWorkspaceClient()
    private var agent: AgentRecord? = null
    private var workspaces: List<DshWorkspace> = emptyList()
    private var selectedWorkspaceId: String = ""
    private var sessions: List<DshSession> = emptyList()
    private var loading = false
    private var busy = false
    private var errorText = ""
    private var generation = 0
    private var reloadOnResume = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        palette = TePalettes.of(this)
        ui = TeUiKit(this, palette)
        runtime = TeAgentRuntime.shared(applicationContext)
        sessionStore = AgentSessionStore(this)
        rootView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ui.pageBackground()
            tag = "te-workspace"
        }
        rootView.addView(ui.header("工作区与会话", "DSH WORKSPACE / SESSIONS", "", onBack = { finish() }))
        rootView.addView(ui.txt("为声谈选择 DSH 工作区，或载入已有会话继续对话。", 12.5f, palette.onPageSoft, true).apply {
            setPadding(ui.dp(18), 0, ui.dp(18), ui.dp(8))
        })
        scrollView = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(16), 0, ui.dp(16), ui.dp(18))
        }
        scrollView.addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        rootView.addView(scrollView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(rootView)
        FontScale.apply(rootView, AppPreferences.font(this).scale)
    }

    override fun onResume() {
        super.onResume()
        if (!::rootView.isInitialized) return
        if (reloadOnResume || (agent == null && runtime.current() != null)) load()
    }

    override fun onPause() {
        super.onPause()
    }

    override fun onDestroy() {
        generation++
        handler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
        super.onDestroy()
    }

    private fun load() {
        val current = runtime.current()
        agent = current
        if (current == null) {
            workspaces = emptyList()
            sessions = emptyList()
            selectedWorkspaceId = ""
            loading = false
            errorText = ""
            render()
            return
        }
        val ticket = ++generation
        loading = true
        busy = false
        errorText = ""
        render()
        executor.execute {
            try {
                val listed = client.listWorkspaces(current)
                var selected = sessionStore.workspaceId(current.agentId)
                if (listed.workspaces.none { it.id == selected }) {
                    selected = listed.workspaces.firstOrNull { it.isDefault }?.id ?: listed.workspaces.firstOrNull()?.id.orEmpty()
                }
                val loadedSessions = if (selected.isBlank()) emptyList() else client.listSessions(current, selected)
                handler.post {
                    if (isDestroyed || ticket != generation) return@post
                    workspaces = listed.workspaces
                    selectedWorkspaceId = selected
                    sessions = loadedSessions
                    loading = false
                    render()
                }
            } catch (error: Throwable) {
                handler.post {
                    if (isDestroyed || ticket != generation) return@post
                    loading = false
                    errorText = readable(error)
                    render()
                }
            }
        }
    }

    private fun reloadSessions(current: AgentRecord, workspaceId: String, ticket: Int) {
        executor.execute {
            try {
                val loaded = client.listSessions(current, workspaceId)
                handler.post {
                    if (isDestroyed || ticket != generation) return@post
                    busy = false
                    sessions = loaded
                    errorText = ""
                    render()
                }
            } catch (error: Throwable) {
                handler.post {
                    if (isDestroyed || ticket != generation) return@post
                    busy = false
                    errorText = readable(error)
                    render()
                }
            }
        }
    }

    private fun selectWorkspace(workspace: DshWorkspace) {
        val current = agent ?: return
        if (busy || workspace.id == selectedWorkspaceId) return
        sessionStore.saveWorkspace(current.agentId, workspace.id)
        sessionStore.clearSession(current.agentId)
        selectedWorkspaceId = workspace.id
        sessions = emptyList()
        busy = true
        errorText = ""
        render()
        val ticket = ++generation
        reloadSessions(current, workspace.id, ticket)
    }

    private fun newSession() {
        val current = agent ?: return
        if (busy) return
        sessionStore.clearSession(current.agentId)
        if (selectedWorkspaceId.isNotBlank()) sessionStore.saveWorkspace(current.agentId, selectedWorkspaceId)
        ConversationStore(applicationContext).clear()
        sessionStore.requestConversationReload()
        Toast.makeText(this, "已新建会话；返回主界面后开始新的对话。", Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun confirmSelectSession(session: DshSession) {
        val current = agent ?: return
        if (busy) return
        val local = ConversationStore(applicationContext).messages()
        if (local.isEmpty()) {
            selectSession(current, session)
            return
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("载入会话「${session.title.take(28)}」？")
            .setMessage("主界面的当前对话将替换为该会话的历史记录（最多 20 条）。DSH 中原有会话只读，不会被修改；下一条语音会继续此会话。")
            .setPositiveButton("载入") { _, _ -> selectSession(current, session) }
            .setNegativeButton("取消", null)
            .create()
        dialog.show()
        TeDialogs.scale(dialog, this)
    }

    private fun selectSession(current: AgentRecord, session: DshSession) {
        if (busy) return
        busy = true
        errorText = ""
        render()
        executor.execute {
            try {
                val transcript = client.fetchTranscript(current, session.id)
                if (transcript.messages.isEmpty()) {
                    // Image/tool-only or unfinished sessions have no user/assistant text to show;
                    // do not wipe the current local conversation for an empty screen.
                    handler.post {
                        if (isDestroyed) return@post
                        busy = false
                        errorText = "该会话暂无可显示的文字记录（可能只有图片、工具调用或尚未产生回复）；当前对话未被替换。"
                        render()
                        scrollView.post { scrollView.fullScroll(View.FOCUS_UP) }
                    }
                    return@execute
                }
                val store = ConversationStore(applicationContext)
                store.clear()
                for (message in transcript.messages) store.append(message)
                sessionStore.saveSession(current.agentId, session.id)
                if (selectedWorkspaceId.isNotBlank()) sessionStore.saveWorkspace(current.agentId, selectedWorkspaceId)
                sessionStore.requestConversationReload()
                handler.post {
                    if (isDestroyed) return@post
                    busy = false
                    Toast.makeText(this, "已载入会话；返回主界面查看或继续对话。", Toast.LENGTH_SHORT).show()
                    finish()
                }
            } catch (error: Throwable) {
                handler.post {
                    if (isDestroyed) return@post
                    busy = false
                    errorText = "载入会话失败：${readable(error)}"
                    render()
                    scrollView.post { scrollView.fullScroll(View.FOCUS_UP) }
                }
            }
        }
    }

    private fun showNewWorkspaceDialog() {
        val current = agent ?: return
        if (busy) return
        val stamp = SimpleDateFormat("MMdd-HHmm", Locale.US).format(Date())
        val defaultName = "新工作区 " + SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date())
        val defaultPath = "~/Documents/声谈-$stamp"
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(20), ui.dp(8), ui.dp(20), ui.dp(4))
        }
        form.addView(ui.txt("工作区名称", 12, palette.onPageSoft, true))
        val nameInput = EditText(this).apply {
            setText(defaultName); setSingleLine(true); inputType = InputType.TYPE_CLASS_TEXT
            setTextColor(palette.onPage); setHintTextColor(palette.muted); textSize = 16f
        }
        form.addView(nameInput, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        form.addView(ui.txt("工作区目录（绝对路径或 ~/…）", 12, palette.onPageSoft, true).apply { setPadding(0, ui.dp(10), 0, 0) })
        val pathInput = EditText(this).apply {
            setText(defaultPath); setSingleLine(true); inputType = InputType.TYPE_CLASS_TEXT
            setTextColor(palette.onPage); setHintTextColor(palette.muted); textSize = 16f
        }
        form.addView(pathInput, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        form.addView(ui.txt("目录不存在会自动创建并登记为 DSH 工作区；名称留空则使用目录名。", 11, palette.muted).apply { setPadding(0, ui.dp(7), 0, 0) })
        val dialog = AlertDialog.Builder(this)
            .setTitle("新建工作区")
            .setView(form)
            .setPositiveButton("创建", null)
            .setNegativeButton("取消", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (busy) return@setOnClickListener
                val path = pathInput.text.toString().trim()
                if (path.isEmpty()) {
                    Toast.makeText(this, "请填写工作区目录。", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val title = nameInput.text.toString().trim()
                dialog.dismiss()
                createWorkspace(current, path, title)
            }
        }
        dialog.show()
        TeDialogs.scale(dialog, this)
    }

    private fun createWorkspace(current: AgentRecord, path: String, title: String) {
        busy = true
        errorText = ""
        render()
        executor.execute {
            try {
                val created = client.createWorkspace(current, path, title)
                sessionStore.saveWorkspace(current.agentId, created.id)
                sessionStore.clearSession(current.agentId)
                handler.post {
                    if (isDestroyed) return@post
                    busy = false
                    Toast.makeText(this, "已创建工作区「${created.title}」并设为当前工作区。", Toast.LENGTH_SHORT).show()
                    load()
                }
            } catch (error: Throwable) {
                handler.post {
                    if (isDestroyed) return@post
                    busy = false
                    errorText = "新建工作区失败：${readable(error)}"
                    render()
                }
            }
        }
    }

    private fun render() {
        if (!::content.isInitialized) return
        content.removeAllViews()
        val current = agent
        if (current == null) {
            content.addView(infoCard("尚未绑定 DSH Agent", "请先在 Agents 页绑定桌面 Agent，再选择工作区与会话。语音识别与播报仍在本机离线完成。"))
            FontScale.apply(rootView, AppPreferences.font(this).scale)
            return
        }
        val busyText = ui.txt(if (busy) "正在处理…" else "", 11.5f, palette.tealInk, true).apply {
            gravity = Gravity.CENTER; setPadding(0, ui.dp(2), 0, ui.dp(6))
            visibility = if (busy) View.VISIBLE else View.GONE
        }
        content.addView(busyText)
        if (loading && workspaces.isEmpty()) {
            content.addView(infoCard("正在读取工作区与会话…", "通过当前 Agent 的隧道访问 DSH 桥接插件。"))
            FontScale.apply(rootView, AppPreferences.font(this).scale)
            return
        }
        if (errorText.isNotBlank() && workspaces.isEmpty()) {
            content.addView(errorCard(errorText))
            content.addView(actionButton("重试", "back", primary = false) { load() }, buttonParams())
            FontScale.apply(rootView, AppPreferences.font(this).scale)
            return
        }
        if (errorText.isNotBlank()) content.addView(errorCard(errorText))

        content.addView(sectionTitle("工作区", "选择后，新会话将创建在该工作区；已有会话保持原工作区"))
        if (workspaces.isEmpty()) {
            content.addView(infoCard("没有可用的 DSH 工作区", "点下方「新建工作区」创建默认目录，或在 DSH 中添加工作区后重试。"))
        } else {
            workspaces.forEachIndexed { index, workspace ->
                content.addView(workspaceCard(workspace), cardParams(if (index == 0) ui.dp(8) else ui.dp(7)))
            }
        }
        content.addView(actionButton("新建工作区", "plus", primary = false) { showNewWorkspaceDialog() }, buttonParams())

        content.addView(sectionTitle("会话", "最多显示 50 条；点按载入历史并继续此 DSH 会话", topMargin = ui.dp(16)))
        content.addView(actionButton("新建会话", "plus", primary = true) { newSession() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(48)).apply { topMargin = ui.dp(2) })
        if (sessions.isEmpty()) {
            content.addView(infoCard("这个工作区还没有会话", "在声谈主界面开始一段新对话，它就会出现在这里；也可以点上方「新建会话」清空当前对话，下一条语音会在此工作区新建 DSH 会话。"), cardParams(ui.dp(8)))
        } else {
            val currentSession = sessionStore.sessionId(current.agentId)
            sessions.forEachIndexed { index, session ->
                content.addView(sessionCard(session, session.id == currentSession), cardParams(if (index == 0) ui.dp(8) else ui.dp(7)))
            }
        }
        content.addView(ui.txt("说明：载入会话会把该会话最近最多 20 条用户/助手文本替换到主界面当前对话；不包含工具输出与系统提示。DSH 中的会话不会被修改或删除。", 11.5f, palette.muted).apply {
            setLineSpacing(ui.dp(2).toFloat(), 1f); setPadding(ui.dp(4), ui.dp(14), ui.dp(4), ui.dp(6))
        })
        FontScale.apply(rootView, AppPreferences.font(this).scale)
    }

    private fun sectionTitle(title: String, hint: String, topMargin: Int = ui.dp(4)): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(ui.dp(3), topMargin, ui.dp(3), ui.dp(3))
        addView(ui.txt(title, 20, palette.onPage, true))
        addView(ui.txt(hint, 11.5f, palette.muted).apply { setPadding(0, ui.dp(3), 0, 0) })
    }

    private fun workspaceCard(workspace: DshWorkspace): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val selected = workspace.id == selectedWorkspaceId
        background = ui.pressed(if (selected) palette.dock else palette.card, palette.inset, TeTokens.R_CARD, if (selected) palette.dockStroke else palette.cardStroke)
        setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12))
        isClickable = true; isFocusable = true
        contentDescription = "工作区 ${workspace.title}，${workspace.sessionCount} 个会话${if (selected) "，当前选择" else ""}"
        addView(LinearLayout(this@TeWorkspaceActivity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(ui.txt(workspace.title, 18, if (selected) palette.onDock else palette.onCard, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (selected) addView(ui.mono("当前", 9, palette.inkOnSignal, true).apply {
                background = ui.rounded(palette.teal, 4); setPadding(ui.dp(7), ui.dp(3), ui.dp(7), ui.dp(3))
            })
            if (workspace.isDefault) addView(ui.mono("默认", 9, palette.muted, true).apply { setPadding(ui.dp(7), 0, 0, 0) })
        })
        addView(ui.mono(workspace.path, 10, if (selected) palette.onDockSoft else palette.muted, true).apply {
            setPadding(0, ui.dp(6), 0, 0); setLineSpacing(ui.dp(2).toFloat(), 1f); maxLines = 2
        })
        addView(ui.txt("${workspace.sessionCount} 个会话　·　点按设为当前工作区并新建会话", 11.5f, if (selected) palette.onDockSoft else palette.onCardSoft).apply {
            setPadding(0, ui.dp(6), 0, 0)
        })
        setOnClickListener { selectWorkspace(workspace) }
    }

    private fun sessionCard(session: DshSession, current: Boolean): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = ui.pressed(if (current) palette.dock else palette.card, palette.inset, TeTokens.R_CARD, if (current) palette.dockStroke else palette.cardStroke)
        setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12))
        isClickable = true; isFocusable = true
        contentDescription = "会话 ${session.title}，${if (current) "当前会话" else "点按载入并继续"}"
        addView(LinearLayout(this@TeWorkspaceActivity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(ui.txt(session.title, 17, if (current) palette.onDock else palette.onCard, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (current) addView(ui.mono("当前", 9, palette.inkOnSignal, true).apply {
                background = ui.rounded(palette.orange, 4); setPadding(ui.dp(7), ui.dp(3), ui.dp(7), ui.dp(3))
            })
        })
        addView(ui.mono("${timeLabel(session)}　·　${session.id.takeLast(8)}", 9, if (current) palette.onDockSoft else palette.muted, true).apply {
            setPadding(0, ui.dp(6), 0, 0)
        })
        addView(ui.txt(if (current) "当前会话 · 点按重新载入历史" else "点按载入历史并继续此会话", 11.5f, if (current) palette.onDockSoft else palette.onCardSoft).apply {
            setPadding(0, ui.dp(5), 0, 0)
        })
        setOnClickListener { confirmSelectSession(session) }
    }

    private fun infoCard(title: String, body: String): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = ui.rounded(palette.card, TeTokens.R_CARD, palette.cardStroke)
        setPadding(ui.dp(15), ui.dp(14), ui.dp(15), ui.dp(14))
        addView(ui.txt(title, 18, palette.onCard, true))
        addView(ui.txt(body, 13f, palette.onCardSoft).apply {
            setLineSpacing(ui.dp(3).toFloat(), 1f); setPadding(0, ui.dp(7), 0, 0)
        })
    }

    private fun errorCard(message: String): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = ui.rounded(palette.card, TeTokens.R_CARD, palette.danger)
        setPadding(ui.dp(15), ui.dp(13), ui.dp(15), ui.dp(13))
        addView(ui.txt("无法读取工作区/会话", 17, palette.danger, true))
        addView(ui.txt(message, 12.5f, palette.onCardSoft).apply {
            setLineSpacing(ui.dp(2).toFloat(), 1f); setPadding(0, ui.dp(6), 0, 0)
        })
    }

    private fun actionButton(label: String, iconName: String, primary: Boolean, click: () -> Unit): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
        background = if (primary) ui.pressed(palette.orangeHi, palette.orange, TeTokens.R_CARD, palette.orangeLo)
        else ui.pressed(palette.card, palette.inset, TeTokens.R_CARD, palette.cardStroke)
        val tint = if (primary) palette.inkOnSignal else palette.onCard
        isClickable = true; isFocusable = true; contentDescription = label; minimumHeight = ui.dp(48)
        addView(ui.icon(iconName, 17, tint))
        addView(ui.txt(label, 15.5f, tint, true).apply { setPadding(ui.dp(8), 0, 0, 0) })
        setOnClickListener { click() }
    }

    private fun cardParams(top: Int) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = top }
    private fun buttonParams() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(50)).apply { topMargin = ui.dp(10) }

    private fun timeLabel(session: DshSession): String {
        val ms = if (session.updatedAt > 0L) session.updatedAt else session.createdAt
        if (ms <= 0L) return "时间未知"
        return SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(ms))
    }

    private fun readable(error: Throwable): String {
        val message = error.message ?: error.javaClass.simpleName
        return if (message.startsWith("HTTP 404")) {
            "当前 DSH 桥接进程仍是旧版，不支持工作区/会话接口。请重载或重启 DSH 插件后再试；语音对话本身不受影响。"
        } else {
            message.take(180)
        }
    }
}
