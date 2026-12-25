package com.f300.aiptt

import android.app.Activity
import android.graphics.Typeface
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
 * R148: ShengTan-owned Storage Management screen (settings -> 存储管理). Tap-driven, no IME:
 * shows app storage by category, lets the user clear session-attachment copies, update cache and
 * temp cache with a ShengTan confirmation; conversation/audit/config data are protected.
 */
class TeStorageActivity : Activity() {
    private lateinit var ui: TeUiKit
    private lateinit var palette: TePalette
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var content: LinearLayout
    private var busy = false
    private val client = OpenAiClient()
    private var hostText = "正在读取主机 DSH 附件占用…"
    private var hostLoading = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        palette = TePalettes.of(this)
        ui = TeUiKit(this, palette)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(palette.pageTop, palette.pageBottom))
        }
        root.addView(topBar())
        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(18), ui.dp(4), ui.dp(18), ui.dp(28))
        }
        scroll.addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        render()
        refreshHostStorage()
    }

    override fun onResume() {
        super.onResume()
        if (::content.isInitialized) render()
    }

    private fun topBar(): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(ui.dp(18), ui.dp(10), ui.dp(18), ui.dp(8))
        addView(TePixelIconView(this@TeStorageActivity).apply {
            setIcon("back", palette.onCard)
            background = ui.pressed(palette.card, palette.inset, TeTokens.R_CARD, palette.cardStroke)
            setPadding(ui.dp(11), ui.dp(11), ui.dp(11), ui.dp(11))
            contentDescription = "返回设置"
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(ui.dp(46), ui.dp(46)))
        addView(ui.txt("存储管理", 25f, palette.onPage, true).apply { setPadding(ui.dp(12), 0, 0, 0) })
        addView(View(this@TeStorageActivity), LinearLayout.LayoutParams(0, 1, 1f))
        addView(ui.txt("刷新", 13f, palette.onCard, true).apply {
            gravity = Gravity.CENTER
            minimumHeight = ui.dp(46)
            setPadding(ui.dp(14), 0, ui.dp(14), 0)
            background = ui.pressed(palette.card, palette.inset, TeTokens.R_KEY, palette.cardStroke)
            isClickable = true
            isFocusable = true
            contentDescription = "刷新存储统计"
            setOnClickListener { if (!busy) render() }
        })
    }

    private fun render() {
        if (busy) return
        content.removeAllViews()
        val snapshot = StorageManager.inspect(this)
        content.addView(summaryCard(snapshot), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        content.addView(ui.txt("清理项目", 13f, palette.onPage, true).apply { setPadding(ui.dp(2), ui.dp(16), 0, ui.dp(6)) })
        for (category in snapshot.categories) {
            content.addView(categoryCard(category), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(8) })
        }
        content.addView(ui.txt("DSH 主机附件（只读）", 15f, palette.onCard, true).apply { setPadding(ui.dp(2), ui.dp(18), 0, ui.dp(6)) })
        content.addView(ui.txt(hostText, 12f, palette.onCardSoft).apply {
            setLineSpacing(ui.dp(2).toFloat(), 1.12f)
            background = ui.rounded(palette.card, 14, palette.cardStroke)
            setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        content.addView(ui.txt("关于 DSH 附件", 13f, palette.onPage, true).apply { setPadding(ui.dp(2), ui.dp(18), 0, ui.dp(6)) })
        content.addView(ui.txt(
            "DSH 发来的图片/文件保存在主机的 DSH 附件库，由主机 DSH 管理；声谈下载到 F300 的副本会放在「会话附件」，可在这里一键清理。当前版本声谈仍以文字记录为主，附件卡片/下载/存储统计联动将在后续版本接入。\n\n对话记录、已绑定 Agent、审计链、私有配置与退出 PIN 策略不会被存储管理删除；如需清除本地对话记录，请使用主界面的「新建对话」。",
            12f, palette.onCardSoft,
        ).apply {
            setLineSpacing(ui.dp(2).toFloat(), 1.15f)
            background = ui.rounded(palette.card, 14, palette.cardStroke)
            setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(6) })
    }

    private fun summaryCard(snapshot: StorageSnapshot): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = ui.rounded(palette.card, 18, palette.cardStroke, 2)
        setPadding(ui.dp(18), ui.dp(16), ui.dp(18), ui.dp(16))
        addView(ui.mono("声谈 // STORAGE", 10, palette.orangeInk, true).apply { letterSpacing = 0.08f })
        addView(ui.txt("本机存储占用", 15f, palette.onCard, true).apply { setPadding(0, ui.dp(8), 0, 0) })
        addView(ui.txt(formatStorageBytes(snapshot.totalBytes), 32f, palette.onCard, true).apply { setPadding(0, ui.dp(2), 0, 0) })
        addView(ui.txt("可清理 ${formatStorageBytes(snapshot.cleanableBytes)} · 受保护数据 ${formatStorageBytes((snapshot.totalBytes - snapshot.cleanableBytes).coerceAtLeast(0L))}", 12.5f, palette.onCardSoft).apply { setPadding(0, ui.dp(6), 0, 0) })
    }

    private fun categoryCard(c: StorageCategory): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = ui.rounded(palette.card, 14, palette.cardStroke)
        setPadding(ui.dp(14), ui.dp(10), ui.dp(10), ui.dp(10))
        val text = LinearLayout(this@TeStorageActivity).apply {
            orientation = LinearLayout.VERTICAL
            addView(ui.txt(c.label, 15f, palette.onCard, true))
            addView(ui.txt("${formatStorageBytes(c.bytes)} · ${c.items} 个文件", 11.5f, palette.onCardSoft, true).apply { setPadding(0, ui.dp(3), 0, 0) })
            addView(ui.txt(c.detail, 11f, palette.muted).apply { setPadding(0, ui.dp(3), 0, 0); setLineSpacing(ui.dp(1).toFloat(), 1.05f) })
        }
        addView(text, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (c.cleanable) {
            val cleanable = c.bytes > 0L && c.items > 0
            addView(ui.txt("清理", 13.5f, if (cleanable) palette.inkOnSignal else palette.muted, true).apply {
                gravity = Gravity.CENTER
                minimumHeight = ui.dp(48)
                minimumWidth = ui.dp(64)
                setPadding(ui.dp(10), 0, ui.dp(10), 0)
                background = if (cleanable) ui.pressed(palette.orangeHi, palette.orange, TeTokens.R_KEY, palette.orangeLo)
                else ui.rounded(palette.inset, TeTokens.R_KEY, palette.cardStroke)
                isClickable = cleanable
                isFocusable = true
                contentDescription = if (cleanable) "清理${c.label}" else "${c.label}没有可清理内容"
                setOnClickListener { if (cleanable) confirmClean(c) }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ui.dp(48)).apply { marginStart = ui.dp(8) })
        } else {
            addView(ui.txt("保留", 12f, palette.muted, true).apply { setPadding(ui.dp(10), 0, ui.dp(6), 0) })
        }
    }

    private fun confirmClean(c: StorageCategory) {
        if (busy) return
        TeDialogs.confirm(
            this,
            title = "清理${c.label}？",
            message = "将释放约 ${formatStorageBytes(c.bytes)}（${c.items} 个文件）。${c.detail}。对话记录、审计与配置不受影响。",
            positive = "清理",
            negative = "取消",
            destructive = true,
            onPositive = { performClean(c) },
        )
    }

    /** R153: shows the host DSH attachment library usage (read-only; never deleted from F300). */
    private fun refreshHostStorage() {
        if (hostLoading) return
        val agent = TeAgentRuntime.shared(applicationContext).current()
        val config = AppConfig.load(this)
        if (agent == null) {
            hostText = "尚未绑定 DSH Agent，无法读取主机附件库。绑定后返回本页会自动刷新。"
            return
        }
        hostLoading = true
        val cfg = config.copy(
            baseUrl = agent.apiBaseUrl, apiKey = agent.apiToken,
            model = agent.defaultModel.ifBlank { "dsh-a2ui" }, testMode = false, loadError = null,
        )
        Thread {
            val stats = client.fetchHostStorage(cfg)
            handler.post {
                hostLoading = false
                if (isDestroyed) return@post
                hostText = if (stats == null) {
                    "暂时无法读取主机附件占用（桥接或网络不可用）；主机附件库仍由主机 DSH 管理。"
                } else {
                    val files = stats.optInt("files", 0)
                    val bytes = stats.optLong("bytes", 0L)
                    val tmpFiles = stats.optInt("tmpFiles", 0)
                    val tmpBytes = stats.optLong("tmpBytes", 0L)
                    "主机 DSH 附件库：${formatStorageBytes(bytes)} · $files 个对象\n临时文件：$tmpFiles 个 · ${formatStorageBytes(tmpBytes)}\n由主机 DSH 管理；声谈只读统计，不在此删除，避免破坏其他会话。"
                }
                render()
            }
        }.start()
    }

    private fun performClean(c: StorageCategory) {
        if (busy) return
        busy = true
        Thread {
            val freed = when (c.key) {
                "attachments" -> StorageManager.clearAttachments(applicationContext)
                "updates" -> StorageManager.clearUpdateCache(applicationContext)
                "cache" -> StorageManager.clearTempCache(applicationContext)
                else -> 0L
            }
            handler.post {
                busy = false
                if (isDestroyed) return@post
                render()
                TeToast.show(this, if (freed > 0L) "已清理${c.label}，释放 ${formatStorageBytes(freed)}" else "${c.label}没有可清理内容", 3200L)
            }
        }.start()
    }
}
