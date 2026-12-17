package com.f300.aiptt

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.ConnectivityManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class SettingsActivity : Activity() {
    private lateinit var kit: UiKit
    private lateinit var root: LinearLayout
    private lateinit var sections: LinearLayout
    private lateinit var networkStatus: TextView
    private lateinit var networkDetail: TextView
    private lateinit var themeOptions: LinearLayout
    private lateinit var fontOptions: LinearLayout
    private lateinit var previewButton: TextView
    private lateinit var previewStatus: TextView
    private lateinit var kioskStatus: TextView
    private lateinit var kioskDetail: TextView
    private lateinit var kioskButton: TextView
    private val handler = Handler(Looper.getMainLooper())
    private val previewPlayer = SpeechPlayer()
    private val previewExecutor = VoiceThreads.single("f300-voice-preview", Process.THREAD_PRIORITY_FOREGROUND)
    private var previewEngine: VoiceEngine? = null
    private var previewBusy = false
    private var previewGeneration = 0
    private val kioskStateRefresh = object : Runnable {
        override fun run() {
            if (isDestroyed) return
            renderKioskState()
            if (AppPreferences.kioskEnabled(this@SettingsActivity) && !KioskController.isActive(this@SettingsActivity)) {
                handler.postDelayed(this, 250)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppPreferences.provisionDedicatedKiosk(this)
        VoiceResidentService.sync(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        kit = UiKit(this)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(kit.background)
            setPadding(kit.dp(16), kit.dp(14), kit.dp(16), kit.dp(12))
            tag = "settings-root"
        }
        root.addView(buildHeader())
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }
        sections = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(sections, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, kit.linear(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        buildThemeSection()
        buildNetworkSection()
        buildKioskSection()
        buildFontSection()
        buildSpeechSection()
        sections.addView(kit.text("设置仅保存在本机。语音仍离线识别，AI 接口配置方式不变。", 12, kit.secondaryText).apply {
            gravity = Gravity.CENTER
            setLineSpacing(kit.dp(3).toFloat(), 1f)
            setPadding(kit.dp(12), kit.dp(18), kit.dp(12), kit.dp(8))
        })
        setContentView(root)
        FontScale.apply(root, AppPreferences.font(this).scale)
    }

    override fun onResume() {
        super.onResume()
        if (::root.isInitialized) {
            updateNetworkStatus()
            renderKioskState()
            FontScale.apply(root, AppPreferences.font(this).scale)
        }
        if (AppPreferences.kioskEnabled(this)) {
            KioskController.enter(this)
            scheduleKioskStateRefresh()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) KioskController.applySystemUi(this, AppPreferences.kioskEnabled(this))
    }

    private fun buildHeader(): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, 0, 0, kit.dp(12))
        addView(kit.text("‹  返回", 16, kit.accent, true).apply {
            gravity = Gravity.CENTER
            background = kit.ripple(kit.raised, kit.accent, 13)
            setOnClickListener { finish() }
        }, kit.linear(kit.dp(86), kit.dp(48)))
        addView(kit.text("设置", 25, kit.primaryText, true).apply {
            setPadding(kit.dp(17), 0, 0, 0)
        }, kit.linear(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(kit.text("声谈", 12, kit.secondaryText))
    }

    private fun buildThemeSection() {
        val card = section("外观配色", "暖白瓷韵 / 深黑星夜，全界面同步切换", "settings-theme")
        themeOptions = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        card.addView(themeOptions, kit.linear(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = kit.dp(10) })
        sections.addView(card, sectionParams())
        renderThemeOptions()
    }

    private fun buildNetworkSection() {
        val card = section("网络连接", "WiFi 密码只在系统设置中输入", "settings-network")
        networkStatus = kit.text("正在检查网络", 19, kit.primaryText, true)
        networkDetail = kit.text("对话请求需要网络；语音识别和播报不联网。", 13, kit.secondaryText).apply {
            setLineSpacing(kit.dp(3).toFloat(), 1f)
            setPadding(0, kit.dp(8), 0, kit.dp(12))
        }
        card.addView(networkStatus)
        card.addView(networkDetail)
        card.addView(kit.action("配置 WiFi") { openWifiSettings() }, kit.linear(ViewGroup.LayoutParams.MATCH_PARENT, kit.dp(48)))
        sections.addView(card, sectionParams())
    }

    private fun buildKioskSection() {
        val card = section("Kiosk 模式", "锁定声谈单应用；保留设置、WiFi、ADB 与 Root", "settings-kiosk")
        kioskStatus = kit.text("当前未开启", 18, kit.primaryText, true)
        kioskDetail = kit.text("", 13, kit.secondaryText).apply {
            setLineSpacing(kit.dp(3).toFloat(), 1f)
            setPadding(0, kit.dp(8), 0, kit.dp(12))
        }
        kioskButton = kit.action("开启 Kiosk") { toggleKiosk() }
        card.addView(kioskStatus)
        card.addView(kioskDetail)
        card.addView(kioskButton, kit.linear(ViewGroup.LayoutParams.MATCH_PARENT, kit.dp(48)))
        card.addView(kit.text("恢复方法：设置 → Kiosk 模式 → 退出 Kiosk。", 12, kit.accent).apply {
            gravity = Gravity.CENTER
            setPadding(0, kit.dp(10), 0, 0)
        })
        sections.addView(card, sectionParams())
        renderKioskState()
    }

    private fun buildFontSection() {
        val card = section("字体大小", "立即预览，返回对话后继续生效", "settings-font")
        fontOptions = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        card.addView(fontOptions, kit.linear(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = kit.dp(10) })
        sections.addView(card, sectionParams())
        renderFontOptions()
    }

    private fun buildSpeechSection() {
        val card = section("离线播报", "Matcha 中英同引擎 · 固定自然音色", "settings-voice")
        previewButton = kit.action("试听中英混读") { togglePreview() }
        card.addView(previewButton, kit.linear(ViewGroup.LayoutParams.MATCH_PARENT, kit.dp(48)).apply { topMargin = kit.dp(12) })
        previewStatus = kit.text("首次试听需要加载播报模型，请稍候。", 12, kit.secondaryText).apply {
            gravity = Gravity.CENTER
            setLineSpacing(kit.dp(2).toFloat(), 1f)
            setPadding(0, kit.dp(10), 0, 0)
        }
        card.addView(previewStatus)
        sections.addView(card, sectionParams())
    }

    private fun section(title: String, subtitle: String, tagValue: String): LinearLayout = kit.card().apply {
        tag = tagValue
        addView(kit.text(title, 19, kit.primaryText, true))
        addView(kit.text(subtitle, 12, kit.secondaryText).apply { setPadding(0, kit.dp(6), 0, 0) })
    }

    private fun sectionParams(): LinearLayout.LayoutParams =
        kit.linear(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = kit.dp(12) }

    private data class Choice(val id: String, val label: String, val selected: Boolean, val action: () -> Unit)

    private fun renderThemeOptions() {
        val selected = AppPreferences.theme(this)
        renderChoices(themeOptions, AppThemeMode.values().map { option ->
            Choice(option.id, option.label, option.id == selected.id) {
                if (selected != option) {
                    stopPreview("配色已切换。")
                    AppPreferences.setTheme(this, option)
                    recreate()
                }
            }
        })
    }

    private fun renderFontOptions() {
        val selected = AppPreferences.font(this).id
        renderChoices(fontOptions, SettingsOptions.fonts.map { option ->
            Choice(option.id, option.label, option.id == selected) {
                AppPreferences.setFont(this, option)
                renderFontOptions()
                FontScale.apply(root, option.scale)
            }
        })
    }

    private fun renderChoices(container: LinearLayout, choices: List<Choice>) {
        container.removeAllViews()
        choices.chunked(2).forEach { rowChoices ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            rowChoices.forEach { choice ->
                row.addView(kit.action(
                    if (choice.selected) "✓  ${choice.label}" else choice.label,
                    selected = choice.selected,
                ) { choice.action() }, kit.linear(0, kit.dp(48), 1f).apply {
                    marginEnd = kit.dp(8)
                    bottomMargin = kit.dp(8)
                })
            }
            if (rowChoices.size == 1) row.addView(View(this), kit.linear(0, 1, 1f))
            container.addView(row)
        }
    }

    private fun toggleKiosk() {
        if (AppPreferences.kioskEnabled(this)) {
            AppPreferences.setKioskEnabled(this, false)
            KioskController.exit(this)
        } else {
            AppPreferences.setKioskEnabled(this, true)
            try {
                KioskController.enter(this)
            } catch (error: Throwable) {
                AppPreferences.setKioskEnabled(this, false)
                KioskController.exit(this)
                kioskStatus.text = "开启失败"
                kioskStatus.setTextColor(kit.error)
                kioskDetail.text = error.message ?: "系统不允许锁定当前应用"
                kioskButton.text = "开启 Kiosk"
                return
            }
        }
        VoiceResidentService.sync(this)
        scheduleKioskStateRefresh()
    }

    private fun scheduleKioskStateRefresh() {
        handler.removeCallbacks(kioskStateRefresh)
        handler.post(kioskStateRefresh)
    }

    private fun renderKioskState() {
        if (!::kioskButton.isInitialized) return
        val enabled = AppPreferences.kioskEnabled(this)
        val active = KioskController.isActive(this)
        kioskStatus.text = when {
            enabled && active -> "Kiosk 正在运行"
            enabled && KioskController.isDeviceOwner(this) -> "正在启用系统级锁定"
            enabled -> "等待系统确认屏幕固定"
            else -> "当前未开启"
        }
        kioskStatus.setTextColor(if (enabled) kit.accent else kit.primaryText)
        kioskDetail.text = when {
            enabled && BuildConfig.KIOSK_DEFAULT && KioskController.isDeviceOwner(this) -> "系统级单应用锁定正在运行；语音服务常驻，开机与异常退出后自动恢复。"
            enabled && BuildConfig.KIOSK_DEFAULT -> "尚未取得设备管理员授权；请使用专用包完成授权，避免仅使用可退出的屏幕固定。"
            enabled && KioskController.isDeviceOwner(this) -> "已锁定声谈。可进入系统 WiFi；点下方按钮即可恢复普通模式。"
            enabled -> "系统可能要求确认屏幕固定。退出入口始终保留在本页。"
            BuildConfig.KIOSK_DEFAULT -> "已退出单应用限制。Home 仍是声谈；恢复 Launcher 和导航栏请使用包内恢复脚本。"
            KioskController.isDeviceOwner(this) -> "设备管理员已授权；开启后无需确认。ADB、Root 与开发连接不受影响。"
            else -> "未授予设备管理员时，使用 Android 原生屏幕固定；不会因此清除设备数据。"
        }
        kioskButton.text = if (enabled) "退出 Kiosk" else "开启 Kiosk"
        kioskButton.setTextColor(if (enabled) kit.warning else kit.accent)
    }

    private fun updateNetworkStatus() {
        val manager = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        val active = manager.activeNetworkInfo
        val connected = active?.isConnected == true
        networkStatus.text = when {
            connected && active?.type == ConnectivityManager.TYPE_WIFI -> "WiFi 已连接"
            connected && active?.type == ConnectivityManager.TYPE_MOBILE -> "移动网络已连接"
            connected -> "网络已连接"
            else -> "当前未连接网络"
        }
        networkStatus.setTextColor(if (connected) kit.accent else kit.warning)
        networkDetail.text = if (connected) {
            "可以发送 AI 对话请求。语音识别与播报仍在本机完成。"
        } else {
            "点下方按钮选择 WiFi；离线识别仍可使用，AI 对话需联网。"
        }
    }

    private fun openWifiSettings() {
        try {
            startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
        } catch (_: ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun togglePreview() {
        if (previewBusy) {
            stopPreview("已停止试听。")
            return
        }
        val ticket = ++previewGeneration
        previewBusy = true
        previewButton.text = "停止试听"
        previewStatus.text = "正在准备 Matcha 离线播报…"
        previewExecutor.execute {
            try {
                val engine = previewEngine ?: VoiceEngine(applicationContext).also { previewEngine = it }
                if (ticket != previewGeneration || isDestroyed) return@execute
                previewPlayer.speak(
                    engine.ensureTts(),
                    "你好，我是声谈。This is Matcha natural offline speech.",
                    { _ -> handler.post { finishPreview(ticket, "试听完成。中英混读由同一离线引擎生成。") } },
                    { message -> handler.post { finishPreview(ticket, "试听失败：$message", true) } },
                )
            } catch (error: Throwable) {
                handler.post { finishPreview(ticket, "试听失败：${error.message ?: "无法加载播报模型"}", true) }
            }
        }
    }

    private fun finishPreview(ticket: Int, message: String, failed: Boolean = false) {
        if (isDestroyed || ticket != previewGeneration) return
        previewBusy = false
        previewButton.text = "试听中英混读"
        previewStatus.text = message
        previewStatus.setTextColor(if (failed) kit.error else kit.secondaryText)
    }

    private fun stopPreview(message: String) {
        previewGeneration++
        previewPlayer.stop()
        previewBusy = false
        if (::previewButton.isInitialized) previewButton.text = "试听中英混读"
        if (::previewStatus.isInitialized) {
            previewStatus.text = message
            previewStatus.setTextColor(kit.secondaryText)
        }
    }

    override fun onDestroy() {
        previewGeneration++
        previewPlayer.release()
        previewExecutor.execute { previewEngine?.release() }
        previewExecutor.shutdown()
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
