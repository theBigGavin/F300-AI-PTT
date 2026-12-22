package com.f300.aiptt

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.Executors

/** TE-native multi-Agent list backed by the same persisted TeAgentRuntime as scanning. */
class TeAgentsActivity : Activity() {
    private lateinit var runtime: TeAgentRuntime
    private lateinit var palette: TePalette
    private lateinit var ui: TeUiKit
    private lateinit var content: LinearLayout
    private lateinit var rootView: LinearLayout
    private lateinit var summary: TextView
    private lateinit var defaultLabel: TextView
    private val handler = Handler(Looper.getMainLooper())
    private val probeExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "f300-agent-probe").apply { isDaemon = true } }
    @Volatile private var probing = false
    private var online = emptySet<String>()
    private var tunnelPhase = "STOPPED"
    private var tunnelDetail = ""

    private val refresh = object : Runnable {
        override fun run() {
            if (!isDestroyed) {
                refreshStatuses()
                handler.postDelayed(this, 900L)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runtime = TeAgentRuntime.shared(applicationContext)
        palette = TePalettes.of(this)
        ui = TeUiKit(this, palette)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = ui.pageBackground(); tag = "te-agents"
        }
        rootView = root
        root.addView(ui.header("Agents", "MULTI-AGENT / BOUND DEVICES", "", onBack = { finish() },
            actionIcon = "plus", actionDescription = "绑定新 Agent", onAction = { openScanner() }))
        val meta = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(ui.dp(17), ui.dp(2), ui.dp(16), ui.dp(10))
        }
        summary = ui.txt("", 12, palette.onPageSoft, true)
        meta.addView(summary, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        defaultLabel = ui.mono("", 9, palette.muted, true)
        meta.addView(defaultLabel)
        root.addView(meta)
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(16), 0, ui.dp(16), ui.dp(16))
        }
        scroll.addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        FontScale.apply(rootView, AppPreferences.font(this).scale)
        renderList()
    }

    override fun onResume() {
        super.onResume()
        renderList()
        handler.removeCallbacks(refresh)
        handler.post(refresh)
    }

    override fun onPause() {
        handler.removeCallbacks(refresh)
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        probeExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun openScanner() {
        startActivity(Intent(this, TeScanActivity::class.java))
    }

    private fun refreshStatuses() {
        if (probing) return
        probing = true
        val snapshot = runtime.list()
        probeExecutor.execute {
            val state = runtime.frpState()
            val reachable = HashSet<String>()
            if (state.phase == "RUNNING") {
                // A local visitor port can accept TCP even when frps/host frpc/bridge are down.
                // Only report online when the DSH bridge answers /health through the tunnel.
                for (agent in snapshot) if (AgentHealthProbe.check(agent.bindPort, 700)) reachable.add(agent.agentId)
            }
            handler.post {
                probing = false
                if (isDestroyed) return@post
                val changed = online != reachable || tunnelPhase != state.phase || tunnelDetail != state.detail
                online = reachable
                tunnelPhase = state.phase
                tunnelDetail = state.detail
                if (changed) renderList()
            }
        }
    }

    private fun renderList() {
        if (!::content.isInitialized) return
        val agents = runtime.list()
        val current = runtime.current()
        summary.text = "${agents.size} 个已绑定 Agent　·　${online.size} 个在线"
        defaultLabel.text = "DEFAULT: ${current?.agentId ?: "LOCAL-01"}"
        content.removeAllViews()
        if (agents.isEmpty()) {
            content.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = ui.rounded(palette.card, TeTokens.R_CARD, palette.cardStroke)
                setPadding(ui.dp(16), ui.dp(15), ui.dp(16), ui.dp(16))
                addView(ui.txt("尚未绑定 Agent", 19, palette.onCard, true))
                addView(ui.txt("绑定后，声谈只访问本机 127.0.0.1 的 frp visitor 端口；语音识别与播报仍在本机离线完成。", 13.5f, palette.onCardSoft).apply {
                    setLineSpacing(ui.dp(3).toFloat(), 1f); setPadding(0, ui.dp(8), 0, 0)
                })
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        agents.forEachIndexed { index, agent ->
            val active = agent.agentId == current?.agentId
            val card = agentCard(agent, active, index)
            card.setOnClickListener {
                if (runtime.select(agent.agentId)) {
                    online = emptySet()
                    renderList()
                    refreshStatuses()
                }
            }
            card.setOnLongClickListener {
                showAgentMenu(agent)
                true
            }
            content.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = if (index == 0 && agents.isEmpty()) 0 else if (index == 0) 0 else ui.dp(8)
            })
        }
        content.addView(bindButton(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(50)).apply {
            topMargin = ui.dp(12)
        })
        if (current != null) {
            content.addView(workspaceButton(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(50)).apply {
                topMargin = ui.dp(9)
            })
        }
        content.addView(ui.txt("点按卡片切换当前 Agent · 下一条回复由新 Agent 生成 · 长按解绑/重命名", 11.5f, palette.muted).apply {
            gravity = Gravity.CENTER; setPadding(ui.dp(4), ui.dp(12), ui.dp(4), ui.dp(8))
        })
        FontScale.apply(rootView, AppPreferences.font(this).scale)
    }

    private fun agentCard(agent: AgentRecord, active: Boolean, index: Int): LinearLayout {
        val on = agent.agentId in online
        val bg = if (active) palette.dockStroke else palette.card
        val stroke = if (active) palette.dockStroke else palette.cardStroke
        val nameColor = if (active) palette.onDock else palette.onCard
        val soft = if (active) palette.onDockSoft else palette.cardStroke.let { palette.muted }
        val iconColor = when (index % 3) { 0 -> palette.orange; 1 -> palette.teal; else -> palette.yellow }
        val iconName = when (index % 3) { 0 -> "mic"; 1 -> "chip"; else -> "agent" }
        val status = when {
            on -> "在线 · 隧道与 DSH 桥健康"
            tunnelPhase == "RUNNING" -> "等待对端在线 · frpc 已登录"
            tunnelPhase == "STARTING" -> "连接中 · $tunnelDetail"
            tunnelPhase == "RESTARTING" -> "重连中 · $tunnelDetail"
            tunnelPhase == "ERROR" -> "离线 · $tunnelDetail"
            else -> "离线 · 内置 frpc 尚未启动"
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = ui.rounded(bg, TeTokens.R_CARD, stroke)
            setPadding(ui.dp(12), ui.dp(13), ui.dp(10), ui.dp(13))
            isClickable = true; isLongClickable = true
            contentDescription = "Agent ${agent.name} ${agent.agentId}${if (active) " 当前" else ""}，$status"
            addView(TePixelIconView(this@TeAgentsActivity).apply {
                setIcon(iconName, palette.inkOnSignal); background = ui.rounded(iconColor, TeTokens.R_CARD)
                setPadding(ui.dp(11), ui.dp(11), ui.dp(11), ui.dp(11))
            }, LinearLayout.LayoutParams(ui.dp(46), ui.dp(46)).apply { marginEnd = ui.dp(12) })
            addView(LinearLayout(this@TeAgentsActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(LinearLayout(this@TeAgentsActivity).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    addView(ui.txt(agent.name, 19, nameColor, true))
                    if (active) addView(ui.mono("当前", 9, palette.inkOnSignal, true).apply {
                        setPadding(ui.dp(6), ui.dp(2), ui.dp(6), ui.dp(2))
                        background = ui.rounded(palette.orangeHi, TeTokens.R_TAG)
                    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = ui.dp(7) })
                })
                addView(ui.mono("${agent.agentId} / FRP-STCP / 127.0.0.1:${agent.bindPort}", 9.5f.toInt(), soft, true).apply { setPadding(0, ui.dp(6), 0, 0) })
                addView(ui.txt("● $status", 12, if (on) (if (active) palette.teal else palette.tealInk) else soft, true).apply { setPadding(0, ui.dp(5), 0, 0) })
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(ui.icon("back", 16, if (active) palette.onDockSoft else palette.muted))
        }
    }

    private fun bindButton(): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
        background = ui.pressed(palette.orangeHi, palette.orange, TeTokens.R_CARD, palette.orangeLo)
        isClickable = true; contentDescription = "绑定新 Agent"
        addView(ui.icon("link", 18, palette.inkOnSignal))
        addView(ui.txt("绑定新 Agent", 16, palette.inkOnSignal, true).apply { setPadding(ui.dp(8), 0, 0, 0) })
        setOnClickListener { openScanner() }
    }

    private fun workspaceButton(): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
        background = ui.pressed(palette.tealHi, palette.teal, TeTokens.R_CARD, palette.insetStroke)
        isClickable = true; isFocusable = true; minimumHeight = ui.dp(48); contentDescription = "工作区与会话"
        addView(ui.icon("agent", 18, palette.inkOnSignal))
        addView(ui.txt("工作区与会话", 16, palette.inkOnSignal, true).apply { setPadding(ui.dp(8), 0, 0, 0) })
        setOnClickListener { startActivity(Intent(this@TeAgentsActivity, TeWorkspaceActivity::class.java)) }
    }

    private fun showAgentMenu(agent: AgentRecord) {
        val dialog = AlertDialog.Builder(this)
            .setTitle(agent.name)
            .setItems(arrayOf("重命名", "解绑")) { _, which ->
                if (which == 0) showRename(agent) else confirmUnbind(agent)
            }
            .setNegativeButton("取消", null)
            .create()
        dialog.show()
        TeDialogs.scale(dialog, this)
    }

    private fun showRename(agent: AgentRecord) {
        val input = EditText(this).apply {
            setText(agent.name); setSelection(agent.name.length); setSingleLine(true)
            contentDescription = "Agent 名称"
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("重命名 Agent")
            .setView(input)
            .setPositiveButton("保存") { _, _ ->
                if (!runtime.rename(agent.agentId, input.text.toString())) {
                    val invalid = AlertDialog.Builder(this).setTitle("名称无效").setMessage("请输入 1–40 个字符的名称。").setPositiveButton("好", null).create()
                    invalid.show()
                    TeDialogs.scale(invalid, this)
                }
                renderList()
            }
            .setNegativeButton("取消", null)
            .create()
        dialog.show()
        TeDialogs.scale(dialog, this)
    }

    private fun confirmUnbind(agent: AgentRecord) {
        val dialog = AlertDialog.Builder(this)
            .setTitle("解绑 ${agent.name}？")
            .setMessage("将从本机移除配对信息与 frp visitor；Agent 端仍需自行撤销密钥。")
            .setPositiveButton("解绑") { _, _ ->
                runtime.unbind(agent.agentId)
                online = emptySet()
                renderList()
                refreshStatuses()
            }
            .setNegativeButton("取消", null)
            .create()
        dialog.show()
        TeDialogs.scale(dialog, this)
    }
}
