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
    private var hostItems: List<HostAttachment> = emptyList()
    private var hostItemsLoaded = false
    private var hostError = ""
    private var attachmentBusyId: String? = null
    private var previewBusyId: String? = null
    private var previewDialog: TeImagePreview? = null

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
            contentDescription = "刷新存储统计与主机附件"
            setOnClickListener {
                if (!busy && attachmentBusyId == null && previewBusyId == null) {
                    render()
                    refreshHostStorage()
                }
            }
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
        content.addView(ui.txt("DSH 主机附件库", 15f, palette.onCard, true).apply { setPadding(ui.dp(2), ui.dp(18), 0, ui.dp(6)) })
        content.addView(ui.txt(hostText, 12f, palette.onCardSoft).apply {
            setLineSpacing(ui.dp(2).toFloat(), 1.12f)
            background = ui.rounded(palette.card, 14, palette.cardStroke)
            setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        if (hostItemsLoaded) {
            if (hostItems.isNotEmpty()) {
                content.addView(ui.txt("最近 ${hostItems.size} 个图片对象 · 点按图片信息在声谈内预览；「保存」下载到本机会话附件", 12f, palette.onPageSoft, true).apply {
                    setPadding(ui.dp(2), ui.dp(12), 0, ui.dp(4))
                })
                hostItems.forEachIndexed { index, item ->
                    content.addView(
                        hostAttachmentRow(index, item),
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(6) },
                    )
                }
            } else if (hostError.isNotBlank()) {
                content.addView(ui.txt("附件列表读取失败：$hostError", 12f, palette.danger).apply {
                    setPadding(ui.dp(4), ui.dp(10), ui.dp(4), 0)
                    setLineSpacing(ui.dp(2).toFloat(), 1.1f)
                })
            } else {
                content.addView(ui.txt("主机附件库当前没有可浏览的图片对象。", 12f, palette.muted).apply {
                    setPadding(ui.dp(4), ui.dp(10), ui.dp(4), 0)
                })
            }
        }
        content.addView(ui.txt("关于 DSH 附件", 13f, palette.onPage, true).apply { setPadding(ui.dp(2), ui.dp(18), 0, ui.dp(6)) })
        content.addView(ui.txt(
            "DSH 发来的图片保存在主机附件库，由主机 DSH 管理；声谈只读取元数据，不会删除或改写主机对象。点按图片信息可在声谈内预览（仅预览不会自动保存）；点「保存」会把所选对象下载到 F300 私有「会话附件」，校验 SHA-256 一致后才落盘；上方「会话附件」会显示占用并可一键清理本机副本，不影响主机会话。\n\n当前支持主机 PNG/JPEG/GIF/WebP 图片对象的列表、屏内预览与按需保存、本地清理。预览可双指缩放、双击放大或还原、单指拖动查看，也可点「缩小 / 放大 / 旋转 / 还原」按钮（最大 6 倍，旋转每次 90°）；仍不支持分享、保存到相册或外部打开，对话气泡内附件卡片与通用文件引用仍待后续版本接入。\n\n对话记录、已绑定 Agent、审计链、私有配置与退出 PIN 策略不会被存储管理删除；如需清除本地对话记录，请使用主界面的「新建对话」。",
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

    /** R161: one read-only host image object with an explicit tap-to-save local copy action. */
    private fun hostAttachmentRow(index: Int, item: HostAttachment): View {
        val saved = StorageManager.hasAttachmentCopy(this, item.id, item.mediaType)
        val saving = attachmentBusyId == item.id
        val previewing = previewBusyId == item.id
        val enabled = !saved && !saving && attachmentBusyId == null && previewBusyId == null && !busy
        val previewEnabled = item.isImage && !previewing && attachmentBusyId == null && previewBusyId == null && !busy
        val title = DshAttachmentFormat.title(index, item)
        val detail = DshAttachmentFormat.detail(item)
        val label = when {
            saving -> "保存中…"
            saved -> "已保存"
            else -> "保存"
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = ui.rounded(palette.card, 14, palette.cardStroke)
            setPadding(ui.dp(12), ui.dp(9), ui.dp(9), ui.dp(9))
            val info = LinearLayout(this@TeStorageActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = ui.dp(48)
                addView(ui.txt(title, 14f, palette.onCard, true).apply { maxLines = 1 })
                addView(ui.txt(detail, 11.5f, palette.onCardSoft, true).apply { setPadding(0, ui.dp(3), 0, 0); maxLines = 1 })
                addView(ui.mono(
                    if (previewing) "正在载入预览…" else if (item.isImage) "SHA-256 ${item.id.take(12)}… · 点按预览" else "SHA-256 ${item.id.take(12)}…",
                    9, if (previewEnabled) palette.orangeInk else palette.muted, true,
                ).apply { setPadding(0, ui.dp(3), 0, 0); maxLines = 1 })
                contentDescription = if (item.isImage) "$title，$detail，点按在声谈内预览" else "$title，$detail"
                setOnClickListener { if (previewEnabled) previewHostAttachment(index, item) }
                // setOnClickListener makes a view clickable even when loading/busy; restore the state.
                isClickable = previewEnabled
                isFocusable = previewEnabled
            }
            addView(info, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(ui.txt(label, 12.5f, if (enabled) palette.inkOnSignal else palette.muted, true).apply {
                gravity = Gravity.CENTER
                minimumHeight = ui.dp(48)
                minimumWidth = ui.dp(64)
                setPadding(ui.dp(10), 0, ui.dp(10), 0)
                background = when {
                    saved -> ui.rounded(palette.inset, TeTokens.R_KEY, palette.cardStroke)
                    enabled -> ui.pressed(palette.orangeHi, palette.orange, TeTokens.R_KEY, palette.orangeLo)
                    else -> ui.rounded(palette.inset, TeTokens.R_KEY, palette.cardStroke)
                }
                alpha = if (enabled || saved || saving) 1f else 0.5f
                contentDescription = when {
                    saved -> "$title 已保存到本机会话附件"
                    saving -> "正在保存$title"
                    else -> "保存$title 到本机会话附件，$detail"
                }
                setOnClickListener { if (enabled) saveHostAttachment(item) }
                // setOnClickListener marks the view clickable; keep state buttons non-actionable.
                isClickable = enabled
                isFocusable = enabled
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ui.dp(48)).apply { marginStart = ui.dp(8) })
        }
    }

    /** Downloads only after an explicit tap, verifies SHA-256 in OpenAiClient, then writes atomically. */
    private fun saveHostAttachment(item: HostAttachment) {
        if (attachmentBusyId != null) {
            TeToast.show(this, "正在保存上一个附件，请稍候…")
            return
        }
        if (previewBusyId != null) {
            TeToast.show(this, "正在载入附件预览，请稍候…")
            return
        }
        if (busy) {
            TeToast.show(this, "正在清理存储，请稍候…")
            return
        }
        val agent = TeAgentRuntime.shared(applicationContext).current()
        val config = AppConfig.load(this)
        if (agent == null) {
            TeToast.show(this, "尚未绑定 DSH Agent，无法下载附件。", 3000L)
            return
        }
        val cfg = config.copy(
            baseUrl = agent.apiBaseUrl, apiKey = agent.apiToken,
            model = agent.defaultModel.ifBlank { "dsh-a2ui" }, testMode = false, loadError = null,
        )
        attachmentBusyId = item.id
        render()
        TeToast.show(this, "正在下载并校验 ${item.id.take(12)}…", 2600L)
        Thread {
            val download = client.downloadHostAttachment(cfg, item.id)
            var savedName = ""
            var error = ""
            if (download.ok) {
                try {
                    savedName = StorageManager.saveAttachmentCopy(applicationContext, item.id, download.bytes, download.mediaType).name
                } catch (failure: Throwable) {
                    error = failure.message?.take(100).orEmpty().ifBlank { "本机存储不可用" }
                }
            } else {
                error = download.errorMessage.ifBlank { "下载失败，请稍后重试。" }
            }
            handler.post {
                if (isDestroyed) return@post
                attachmentBusyId = null
                render()
                if (error.isBlank()) {
                    TeToast.show(this, "已保存 $savedName（${formatStorageBytes(download.bytes.size.toLong())}）到会话附件", 3800L)
                } else {
                    TeToast.show(this, "附件未保存：$error", 4400L)
                }
            }
        }.start()
    }

    /**
     * R162: preview inside ShengTan only. A saved item is decoded from its private local copy;
     * otherwise the verified host object is fetched to memory for preview and NOT auto-saved.
     */
    private fun previewHostAttachment(index: Int, item: HostAttachment) {
        if (!item.isImage) {
            TeToast.show(this, "当前仅支持图片对象预览。", 2600L)
            return
        }
        if (attachmentBusyId != null || previewBusyId != null || busy) {
            TeToast.show(this, "正在处理附件，请稍候…")
            return
        }
        val saved = StorageManager.hasAttachmentCopy(this, item.id, item.mediaType)
        var cfg: AppConfig? = null
        if (!saved) {
            val agent = TeAgentRuntime.shared(applicationContext).current()
            val config = AppConfig.load(this)
            if (agent == null) {
                TeToast.show(this, "尚未绑定 DSH Agent，无法载入主机附件预览。", 3200L)
                return
            }
            cfg = config.copy(
                baseUrl = agent.apiBaseUrl, apiKey = agent.apiToken,
                model = agent.defaultModel.ifBlank { "dsh-a2ui" }, testMode = false, loadError = null,
            )
        }
        previewBusyId = item.id
        render()
        TeToast.show(this, if (saved) "正在打开本机会话附件预览…" else "正在载入主机图片预览（仅预览，不自动保存）…", 2600L)
        Thread {
            var bytes: ByteArray? = null
            var error = ""
            if (saved) {
                val file = StorageManager.attachmentTarget(StorageManager.attachmentsDir(applicationContext), item.id, item.mediaType)
                try {
                    if (file != null && file.isFile) bytes = file.readBytes() else error = "本机副本不存在，请重新保存。"
                } catch (_: Throwable) {
                    error = "无法读取本机附件副本。"
                }
            } else {
                val download = client.downloadHostAttachment(cfg!!, item.id)
                if (download.ok) bytes = download.bytes else error = download.errorMessage.ifBlank { "下载预览失败。" }
            }
            val bitmap = bytes?.let { AttachmentImageDecoder.decode(it) }
            if (bytes != null && bitmap == null) error = "图片解码失败，可能格式不受支持或文件已损坏。"
            handler.post {
                if (isDestroyed) return@post
                previewBusyId = null
                render()
                if (bitmap == null) {
                    TeToast.show(this, "无法预览：${error.ifBlank { "图片解码失败。" }}", 3600L)
                    return@post
                }
                val source = if (saved) "本机副本" else "主机对象 · 仅预览，未保存到本机"
                try {
                    previewDialog?.dismiss()
                    previewDialog = TeImagePreview(
                        this,
                        DshAttachmentFormat.title(index, item),
                        "${DshAttachmentFormat.detail(item)} · $source",
                        bitmap,
                    ).also { it.show() }
                } catch (_: Throwable) {
                    TeToast.show(this, "无法打开图片预览，请稍后重试。", 3000L)
                }
            }
        }.start()
    }

    private fun confirmClean(c: StorageCategory) {
        if (busy) return
        if (attachmentBusyId != null || previewBusyId != null) {
            TeToast.show(this, "正在保存附件副本，请稍候再清理。", 3000L)
            return
        }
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

    /**
     * R153/R161: read host library usage and the recent image objects. The host store is always
     * read-only from F300; only an explicit row tap downloads and saves a verified local copy.
     */
    private fun refreshHostStorage() {
        if (hostLoading) return
        val agent = TeAgentRuntime.shared(applicationContext).current()
        val config = AppConfig.load(this)
        if (agent == null) {
            hostText = "尚未绑定 DSH Agent，无法读取主机附件库。绑定后返回本页会自动刷新。"
            hostItems = emptyList()
            hostItemsLoaded = true
            hostError = ""
            render()
            return
        }
        hostLoading = true
        val cfg = config.copy(
            baseUrl = agent.apiBaseUrl, apiKey = agent.apiToken,
            model = agent.defaultModel.ifBlank { "dsh-a2ui" }, testMode = false, loadError = null,
        )
        Thread {
            val stats = client.fetchHostStorage(cfg)
            val listed = client.fetchHostAttachments(cfg, limit = HOST_ATTACHMENT_LIMIT)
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
                hostItemsLoaded = true
                if (listed.ok) {
                    hostItems = listed.items
                    hostError = ""
                } else {
                    hostItems = emptyList()
                    hostError = listed.errorMessage.ifBlank { "请稍后重试。" }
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

    override fun onDestroy() {
        try { previewDialog?.dismiss() } catch (_: Throwable) { /* window already gone */ }
        previewDialog = null
        super.onDestroy()
    }

    private companion object {
        const val HOST_ATTACHMENT_LIMIT = 8
    }
}
