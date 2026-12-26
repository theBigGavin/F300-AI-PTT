package com.f300.aiptt

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.util.Locale

/**
 * TE-native settings page. All controls are wired to the same preferences/services as the legacy
 * page: theme round-trip, Agent management entry, Matcha/Piper preview, network, Kiosk and updates.
 */
class TeSettingsActivity : Activity() {
    private lateinit var ui: TeUiKit
    private lateinit var palette: TePalette
    private lateinit var root: LinearLayout
    private lateinit var runtime: TeAgentRuntime
    private lateinit var themeRow: LinearLayout
    private lateinit var fontRow: LinearLayout
    private lateinit var agentSummary: TextView
    private lateinit var previewButton: LinearLayout
    private lateinit var previewLabel: TextView
    private lateinit var previewStatus: TextView
    private lateinit var fillerSub: TextView
    private lateinit var fillerButton: TextView
    private lateinit var ledSub: TextView
    private lateinit var ledButton: TextView
    private lateinit var networkSub: TextView
    private lateinit var kioskSub: TextView
    private lateinit var kioskButton: TextView
    private lateinit var auditSub: TextView
    private lateinit var updateSub: TextView
    private lateinit var updateButton: TextView
    private lateinit var updateDetail: TextView
    /** R157: DSH model selection row (toast menu driven, no IME). */
    private lateinit var modelSub: TextView
    private lateinit var modelButton: TextView
    /** R163: per-live-session DSH model choice, independent of the global default row above. */
    private lateinit var sessionModelSub: TextView
    private lateinit var sessionModelButton: TextView
    /** R158: DSH Agent Teams switch for the live bound session. */
    private lateinit var teamSub: TextView
    private lateinit var teamButton: TextView
    /** R159: live context usage display + manual compaction via ShengTan toast menu. */
    private lateinit var contextSub: TextView
    private lateinit var contextButton: TextView
    /** R160: per-live-session DSH permission preset selection. */
    private lateinit var permissionSub: TextView
    private lateinit var permissionButton: TextView
    private lateinit var sessionStore: AgentSessionStore
    private lateinit var appUpdater: AppUpdater
    private val handler = Handler(Looper.getMainLooper())
    private val dshExecutor = VoiceThreads.single("f300-dsh-model", Process.THREAD_PRIORITY_BACKGROUND)
    private val aiClient = OpenAiClient()
    private var modelCatalog: DshModelCatalog? = null
    private var modelLoading = false
    private var modelBusy = false
    private var modelError = ""
    private var modelLoadTicket = 0
    private var sessionModelSelection: DshModelSelection? = null
    private var sessionModelLive = true
    private var sessionModelKnown = false
    private var sessionModelLoading = false
    private var sessionModelBusy = false
    private var sessionModelError = ""
    private var sessionModelLoadTicket = 0
    /** R172: pending tool approvals relayed through official DSH gateway events; tap-only decisions. */
    private lateinit var approvalSub: TextView
    private lateinit var approvalButton: TextView
    private var approvals: List<DshPendingApproval> = emptyList()
    private var approvalChannelReady = false
    private var approvalLoading = false
    private var approvalBusy = false
    private var approvalLoaded = false
    private var approvalError = ""
    private var approvalLoadTicket = 0
    /** R175: while settings is foreground, discover pending approvals without a manual refresh tap. */
    private val approvalPoll = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed) return
            if (!approvalBusy && !approvalLoading) loadPendingApprovals()
            handler.removeCallbacks(this)
            handler.postDelayed(this, 2_500L)
        }
    }
    private var teamState: Boolean? = null
    private var teamLive = true
    private var teamPersisted = true
    private var teamLoading = false
    private var teamBusy = false
    private var teamTarget: Boolean? = null
    private var teamError = ""
    private var teamLoadTicket = 0
    private var contextStatus: DshContextStatus? = null
    private var contextLoading = false
    private var contextBusy = false
    private var contextError = ""
    private var contextStartedAt = 0L
    private var contextLoadTicket = 0
    private var permissionState: DshPermissionState? = null
    private var permissionLoading = false
    private var permissionBusy = false
    private var permissionError = ""
    private var permissionLoadTicket = 0
    private val contextBusyTicker = object : Runnable {
        override fun run() {
            if (isDestroyed || !contextBusy || !::contextSub.isInitialized) return
            val seconds = ((SystemClock.elapsedRealtime() - contextStartedAt) / 1000L).coerceAtLeast(0L)
            contextSub.text = "正在压缩上下文…已等待 $seconds 秒（DSH 正在生成摘要，请保持页面打开）"
            handler.postDelayed(this, 1000L)
        }
    }
    private val previewPlayer = SpeechPlayer()
    private lateinit var previewTtsClient: TtsClient
    private lateinit var ttsLed: TtsLedController
    private var previewBusy = false
    private var wrongPinAttempts = 0
    private var pinLockoutUntil = 0L
    private var pinLockoutUntilElapsed = 0L
    private var pinGuardBootCount = -1
    private var previewGeneration = 0
    private var availableManifest: UpdateManifest? = null
    private var downloadedUpdate: File? = null
    private var updateState = UpdateUiState.IDLE
    private var updateStatusLine = ""
    private var updateDetailLine = ""
    private var awaitingInstallerReturn = false
    private var updateError = false
    private var silentInstallInProgress = false
    private var persistedInstallNoticeShown = false
    private var silentInstallStartedWallMs = 0L
    private var silentInstallManifest: UpdateManifest? = null
    private var auditBaseText = ""
    private var auditBaseDescription = ""
    private val positiveTeal: Int
        get() = palette.tealInk

    private enum class UpdateUiState { IDLE, CHECKING, LATEST, AVAILABLE, DOWNLOADING, READY, ERROR_CHECK, ERROR_DOWNLOAD }

    private val kioskRefresh = object : Runnable {
        override fun run() {
            if (isDestroyed) return
            renderKioskState()
            if (AppPreferences.kioskEnabled(this@TeSettingsActivity) && !KioskController.isActive(this@TeSettingsActivity)) handler.postDelayed(this, 250)
        }
    }

    private val silentInstallPoll = object : Runnable {
        override fun run() {
            if (isDestroyed || !silentInstallInProgress) return
            pollSilentInstall()
            if (silentInstallInProgress && !isDestroyed) handler.postDelayed(this, 650)
        }
    }

    // Live refresh of only the remote-reporting line while Settings stays open (R138). Reads the
    // small status file; does not re-verify the audit chain or rewrite audit-anchor.json.
    private val reportStatusRefresh = object : Runnable {
        override fun run() {
            if (isDestroyed || isFinishing) return
            updateAuditReportLine()
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppPreferences.provisionDedicatedKiosk(this)
        VoiceResidentService.sync(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        palette = TePalettes.of(this)
        ui = TeUiKit(this, palette)
        runtime = TeAgentRuntime.shared(applicationContext)
        sessionStore = AgentSessionStore(applicationContext)
        previewTtsClient = TtsClient(applicationContext)
        ttsLed = TtsLedController(File(filesDir, TtsLedController.STATE_FILE), { AppPreferences.ttsLedReactive(this) })
        ttsLed.idle()
        // Voice preview on this page drives the same TTS-reactive RGB rhythm as replies. The LED
        // controller runs on its own daemon thread, so frames keep moving while speak() blocks here.
        previewPlayer.onPlaybackProgress = { _, _, rms -> ttsLed.onProgress(rms) }
        appUpdater = AppUpdater(applicationContext, updateListener)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = ui.pageBackground(); tag = "te-settings"
        }
        root.addView(ui.header("设置", "DEVICE / VOICE / AGENTS", "v${BuildConfig.VERSION_NAME}", onBack = { finish() }))
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; isFillViewport = true }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(ui.dp(14), 0, ui.dp(14), ui.dp(12))
        }
        scroll.addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        content.addView(buildThemeSection(), moduleParams())
        content.addView(buildDshSection(), moduleParams())
        content.addView(buildAgentSection(), moduleParams())
        content.addView(buildSpeechSection(), moduleParams())
        content.addView(buildSystemSection(), moduleParams())
        content.addView(buildFontSection(), moduleParams())
        content.addView(ui.mono("SHENGTAN OS · F300 · BUILT FOR OFFLINE VOICE", 8, palette.muted, true).apply {
            gravity = Gravity.CENTER; setPadding(0, ui.dp(4), 0, ui.dp(12))
        })
        setContentView(root)
        FontScale.apply(root, AppPreferences.font(this).scale)
    }

    override fun onResume() {
        super.onResume()
        if (!::root.isInitialized) return
        updateNetworkStatus()
        renderKioskState()
        renderAgentSummary()
        if (::modelSub.isInitialized && !modelLoading && !modelBusy) loadModelCatalog()
        if (::sessionModelSub.isInitialized && !sessionModelLoading && !sessionModelBusy) loadSessionModel()
        if (::approvalSub.isInitialized && !approvalLoading && !approvalBusy) loadPendingApprovals()
        if (::approvalSub.isInitialized) {
            handler.removeCallbacks(approvalPoll)
            handler.postDelayed(approvalPoll, 2_500L)
        }
        if (::teamSub.isInitialized && !teamLoading && !teamBusy) loadTeamState()
        if (::contextSub.isInitialized) {
            if (contextBusy) {
                handler.removeCallbacks(contextBusyTicker)
                handler.post(contextBusyTicker)
            } else if (!contextLoading) {
                loadContextStatus()
            }
        }
        if (::permissionSub.isInitialized && !permissionLoading && !permissionBusy) loadPermissionState()
        if (AppPreferences.kioskEnabled(this)) {
            KioskController.enter(this)
            scheduleKioskRefresh()
        }
        if (awaitingInstallerReturn) {
            awaitingInstallerReturn = false
            if (updateState == UpdateUiState.READY && downloadedUpdate?.isFile == true) {
                // If installation had succeeded this process would normally have been replaced. Coming
                // back to the same READY state means the installer returned without updating the app
                // (cancelled, or blocked by a vendor whitelist / device policy). Do not keep claiming
                // that the installer is opening.
                refreshUpdateInfo(
                    OtaInstallGuidance.TITLE,
                    OtaInstallGuidance.incompleteMessage(
                        BuildConfig.VERSION_NAME,
                        BuildConfig.VERSION_CODE,
                        Build.MANUFACTURER.orEmpty(),
                        Build.MODEL.orEmpty(),
                        Build.BRAND.orEmpty(),
                    ),
                )
            }
        }
        showPersistedInstallNoticeIfAny()
        resumeSilentInstallIfAny()
        if (silentInstallInProgress) {
            pollSilentInstall()
            if (silentInstallInProgress) {
                handler.removeCallbacks(silentInstallPoll)
                handler.postDelayed(silentInstallPoll, 200)
            }
        }
        handler.removeCallbacks(reportStatusRefresh)
        handler.postDelayed(reportStatusRefresh, 1000L)
    }

    /**
     * A Device Owner install failure kills/restarts the app HOME before the in-activity poll can
     * read the receiver's result. Surface that persisted result once when Settings is opened again,
     * then consume it so it is not shown repeatedly.
     */
    private fun showPersistedInstallNoticeIfAny() {
        if (persistedInstallNoticeShown || silentInstallInProgress || awaitingInstallerReturn) return
        val record = UpdateInstallResultStore.read(this) ?: return
        persistedInstallNoticeShown = true
        UpdateInstallResultStore.clear(this)
        // Any recorded result (SUCCEEDED/PENDING_USER_ACTION/FAILED) ends the in-flight wait.
        UpdateInstallInFlightStore.clear(this)
        val notice = UpdateInstallNotice.forPersisted(record) ?: return
        updateState = UpdateUiState.ERROR_CHECK
        refreshUpdateInfo(notice.title, notice.detail, error = true)
        setUpdateButton(notice.button)
    }

    /**
     * Resumes a silent install that was started before this Settings instance existed (BACK/HOME,
     * process death or activity recreation). If the 90-second window has already elapsed without a
     * PackageInstaller result, surface the same timeout failure the in-activity poll would show;
     * otherwise restore the waiting state and keep polling. A persisted result always wins and is
     * consumed by [showPersistedInstallNoticeIfAny] first.
     */
    private fun resumeSilentInstallIfAny() {
        if (persistedInstallNoticeShown || silentInstallInProgress || awaitingInstallerReturn) return
        if (UpdateInstallResultStore.read(this) != null) return
        val marker = UpdateInstallInFlightStore.read(this) ?: return
        // A successful silent install restarts the app on the target build before the marker is
        // cleaned up. If this build is already at/after the marker's target version, the install
        // completed: clear the stale marker silently instead of showing a false waiting/timeout
        // notice (found in R139's real 38->39 Device Owner update, fixed in R140).
        if (UpdateInstallInFlight.isAlreadyInstalled(marker.versionCode, BuildConfig.VERSION_CODE)) {
            UpdateInstallInFlightStore.clear(this)
            return
        }
        val now = System.currentTimeMillis()
        updateState = UpdateUiState.READY
        if (UpdateInstallInFlight.isTimedOut(marker.startedAtWallMs, now)) {
            UpdateInstallInFlightStore.clear(this)
            showSilentInstallFailure(UpdateInstallInFlight.DETAIL_TIMEOUT)
            return
        }
        silentInstallInProgress = true
        silentInstallStartedWallMs = marker.startedAtWallMs
        silentInstallManifest = null
        refreshUpdateInfo(
            UpdateInstallInFlight.TITLE_INSTALLING,
            UpdateInstallInFlight.installingDetail(marker.versionName, marker.versionCode),
        )
        setUpdateButton(UpdateInstallInFlight.BUTTON_INSTALLING)
        updateButton.isEnabled = false
        updateButton.alpha = 0.5f
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) KioskController.applySystemUi(this, AppPreferences.kioskEnabled(this))
    }

    private fun moduleParams(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ui.dp(9) }

    private fun moduleCard(tagValue: String, index: String, indexColor: Int, title: String, desc: String): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = ui.rounded(palette.card, TeTokens.R_CARD, palette.cardStroke)
        setPadding(ui.dp(12), ui.dp(11), ui.dp(12), ui.dp(11))
        tag = tagValue
        addView(moduleHeader(index, indexColor, title, desc))
    }

    private fun moduleHeader(index: String, indexColor: Int, title: String, desc: String): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        addView(ui.mono(index, 9, palette.inkOnSignal, true).apply {
            gravity = Gravity.CENTER; background = ui.rounded(indexColor, 4)
        }, LinearLayout.LayoutParams(ui.dp(25), ui.dp(25)).apply { marginEnd = ui.dp(10) })
        addView(LinearLayout(this@TeSettingsActivity).apply {
            orientation = LinearLayout.VERTICAL
            addView(ui.txt(title, 18.5f, palette.onCard, true))
            addView(ui.txt(desc, 12, palette.onMutedOrSoft(), false).apply { setPadding(0, ui.dp(3), 0, 0) })
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }

    private fun TePalette.onMutedOrSoft(): Int = muted

    // 01 theme
    private fun buildThemeSection(): LinearLayout = moduleCard("settings-theme", "01", palette.orange, "外观配色", "暖灰 PUTTY / 石墨 GRAPHITE，全界面同步").apply {
        themeRow = LinearLayout(this@TeSettingsActivity).apply { orientation = LinearLayout.HORIZONTAL }
        addView(themeRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(48)).apply { topMargin = ui.dp(10) })
        renderTheme()
    }

    private fun renderTheme() {
        themeRow.removeAllViews()
        val selected = AppPreferences.theme(this)
        val options = listOf(
            Triple(AppThemeMode.LIGHT, "暖灰 PUTTY", TeTokens.PUTTY),
            Triple(AppThemeMode.DARK, "石墨 GRAPHITE", TeTokens.GRAPHITE),
        )
        options.forEachIndexed { index, (mode, label, swatch) ->
            val active = mode == selected
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                background = ui.pressed(if (active) palette.dockStroke else palette.card, if (active) palette.dock else palette.inset, TeTokens.R_CARD, if (active) palette.dockStroke else palette.cardStroke)
                setPadding(ui.dp(10), 0, ui.dp(8), 0)
                isClickable = true; contentDescription = label
                addView(TePixelIconView(this@TeSettingsActivity).apply {
                    setIcon("check", if (active) palette.orangeHi else palette.muted); visibility = if (active) View.VISIBLE else View.INVISIBLE
                    layoutParams = LinearLayout.LayoutParams(ui.dp(14), ui.dp(14)).apply { marginEnd = ui.dp(5) }
                })
                addView(View(this@TeSettingsActivity).apply { background = ui.rounded(swatch, 999, palette.muted) }, LinearLayout.LayoutParams(ui.dp(20), ui.dp(20)).apply { marginEnd = ui.dp(7) })
                addView(ui.mono(label, 11, if (active) palette.onDock else palette.onCard, true).apply { maxLines = 1 })
                setOnClickListener {
                    if (selected != mode) {
                        stopPreview("配色已切换。")
                        AppPreferences.setTheme(this@TeSettingsActivity, mode)
                        recreate()
                    }
                }
            }
            themeRow.addView(row, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { if (index == 0) marginEnd = ui.dp(8) })
        }
    }

    // 02 DSH controls (R157 model; R158 team; R159 context; R160 permissions; future commands join here)
    private fun buildDshSection(): LinearLayout =
        moduleCard("settings-dsh", "02", palette.teal, "DSH 助手", "模型、团队、上下文与权限 · 点按操作，无需输入法").apply {
            val rows = LinearLayout(this@TeSettingsActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, ui.dp(8), 0, 0)
            }
            val model = deviceRow("agent", "模型选择", "正在读取 DSH 模型目录…", "读取中…") { onModelRowClick() }
            modelSub = model.second
            modelButton = model.third
            rows.addView(model.first)
            val sessionModel = deviceRow("sliders", "当前会话模型", "正在读取实时桌面会话的模型…", "读取中…") { onSessionModelMenu() }
            sessionModelSub = sessionModel.second
            sessionModelButton = sessionModel.third
            rows.addView(sessionModel.first)
            val team = deviceRow("link", "智能团队协作", "正在读取实时会话的团队协作开关…", "读取中…") { onTeamToggle() }
            teamSub = team.second
            teamButton = team.third
            rows.addView(team.first)
            val context = deviceRow("chip", "上下文压缩", "正在读取实时上下文占用…", "读取中…") { onContextMenu() }
            contextSub = context.second
            contextButton = context.third
            rows.addView(context.first)
            val permission = deviceRow("lock", "权限设置", "正在读取当前实时会话的权限预设…", "读取中…") { onPermissionMenu() }
            permissionSub = permission.second
            permissionButton = permission.third
            rows.addView(permission.first)
            val transcript = deviceRow("edit", "主机会话记录", "只读查看当前会话最近消息 · 不支持编辑或删除", "查看") {
                startActivity(Intent(this@TeSettingsActivity, TeTranscriptActivity::class.java))
            }
            rows.addView(transcript.first)
            val approvals = deviceRow("lock", "工具审批", "正在读取官方网关的待处理审批…", "读取中…") { onApprovalRowClick() }
            approvalSub = approvals.second
            approvalButton = approvals.third
            rows.addView(approvals.first)
            addView(rows)
        }

    // 03 agents entry
    private fun buildAgentSection(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        background = ui.pressed(palette.card, palette.inset, TeTokens.R_CARD, palette.cardStroke)
        setPadding(ui.dp(12), ui.dp(11), ui.dp(11), ui.dp(11))
        tag = "settings-agent-entry"
        isClickable = true; contentDescription = "Agent 连接"
        addView(TePixelIconView(this@TeSettingsActivity).apply {
            setIcon("agent", palette.inkOnSignal); background = ui.rounded(palette.orange, TeTokens.R_CARD)
            setPadding(ui.dp(10), ui.dp(10), ui.dp(10), ui.dp(10))
        }, LinearLayout.LayoutParams(ui.dp(42), ui.dp(42)).apply { marginEnd = ui.dp(11) })
        addView(LinearLayout(this@TeSettingsActivity).apply {
            orientation = LinearLayout.VERTICAL
            addView(LinearLayout(this@TeSettingsActivity).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                addView(ui.mono("03", 9, palette.inkOnSignal, true).apply { gravity = Gravity.CENTER; background = ui.rounded(palette.teal, 4) }, LinearLayout.LayoutParams(ui.dp(25), ui.dp(22)).apply { marginEnd = ui.dp(8) })
                addView(ui.txt("Agent 连接", 18.5f, palette.onCard, true))
            })
            agentSummary = ui.txt("", 11.5f, palette.onCardSoft, true).apply { setPadding(0, ui.dp(6), 0, 0); maxLines = 2 }
            addView(agentSummary)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(ui.icon("back", 18, palette.muted))
        setOnClickListener { startActivity(Intent(this@TeSettingsActivity, TeAgentsActivity::class.java)) }
    }

    private fun renderAgentSummary() {
        if (!::agentSummary.isInitialized) return
        val agents = runtime.list()
        val current = runtime.current()
        agentSummary.text = if (agents.isEmpty()) {
            "未绑定 · 可扫描 DSH Agent 二维码接入"
        } else {
            agents.take(3).joinToString("   ") { "● ${it.agentId}" } + "   ${agents.size} 已绑定 · 当前 ${current?.name ?: "-"}"
        }
    }

    // R157: DSH default-model selection (all tap-driven; no IME, no system dialog).
    private fun currentDshConfig(): AppConfig? {
        val agent = runtime.current() ?: return null
        return AppConfig.load(this).forDshAgent(agent)
    }

    private fun setModelButton(label: String, enabled: Boolean) {
        if (!::modelButton.isInitialized) return
        modelButton.text = label
        modelButton.isEnabled = enabled
        modelButton.alpha = if (enabled) 1f else 0.5f
        modelButton.setTextColor(palette.onCard)
    }

    private fun loadModelCatalog() {
        if (modelLoading || modelBusy) return
        val cfg = currentDshConfig()
        if (cfg == null) {
            modelCatalog = null
            modelError = "尚未绑定 DSH Agent，绑定后再选择模型。"
            renderModelState()
            return
        }
        modelLoading = true
        modelError = ""
        val ticket = ++modelLoadTicket
        renderModelState()
        dshExecutor.execute {
            val response = aiClient.fetchModelCatalog(cfg)
            handler.post {
                if (isDestroyed || ticket != modelLoadTicket) return@post
                modelLoading = false
                if (response.ok && response.catalog != null) {
                    modelCatalog = response.catalog
                    modelError = ""
                } else {
                    modelCatalog = null
                    modelError = response.errorMessage.ifBlank { "无法读取 DSH 模型目录。" }
                }
                renderModelState()
            }
        }
    }

    private fun renderModelState() {
        if (!::modelSub.isInitialized) return
        val catalog = modelCatalog
        when {
            modelLoading -> {
                modelSub.text = "正在读取 DSH 模型目录…"
                modelSub.setTextColor(palette.muted)
                modelButton.contentDescription = "正在读取 DSH 模型目录"
                setModelButton("读取中…", false)
            }
            modelBusy -> {
                modelSub.text = catalog?.let { "正在切换模型 · ${it.describe()}" } ?: "正在切换模型…"
                modelSub.setTextColor(palette.muted)
                modelButton.contentDescription = "正在切换 DSH 模型"
                setModelButton("切换中…", false)
            }
            catalog != null -> {
                val canSwitch = catalog.writable && catalog.choices.isNotEmpty()
                modelSub.text = when {
                    catalog.pinned -> "当前 ${catalog.describe(catalog.effective)} · 桥接已固定路由，仅可查看"
                    !catalog.writable -> "当前 ${catalog.describe(catalog.effective)} · 当前 DSH 不可写默认模型，仅可查看"
                    catalog.choices.isEmpty() -> "当前 ${catalog.describe(catalog.effective)} · 主机暂无可选模型"
                    else -> "当前 ${catalog.describe(catalog.selection)} · 点按切换，无需输入法"
                }
                modelSub.setTextColor(palette.muted)
                modelButton.contentDescription = "DSH 模型，当前 ${catalog.describe(catalog.effective)}，点按${if (canSwitch) "切换" else "查看"}"
                setModelButton(if (canSwitch) "切换" else "查看", true)
            }
            else -> {
                modelSub.text = "读取失败：$modelError"
                modelSub.setTextColor(palette.danger)
                modelButton.contentDescription = "重试读取 DSH 模型目录"
                setModelButton("重试", true)
            }
        }
    }

    private fun onModelRowClick() {
        if (modelBusy) {
            TeToast.show(this, "正在切换模型，请稍候…")
            return
        }
        if (modelLoading) {
            TeToast.show(this, "正在读取 DSH 模型目录，请稍候…")
            return
        }
        val catalog = modelCatalog
        if (catalog == null) {
            TeToast.show(this, "正在重新读取 DSH 模型目录…")
            loadModelCatalog()
            return
        }
        if (catalog.choices.isEmpty()) {
            val detail = catalog.failures.joinToString("；") { "${it.name}：${it.message.take(48)}" }
                .ifBlank { "主机当前没有可路由的模型。" }
            TeToast.show(this, "暂无可选模型：$detail", 4200L)
            if (catalog.writable) {
                modelCatalog = null
                loadModelCatalog()
            }
            return
        }
        val subtitle = buildString {
            append("当前：").append(catalog.describe(catalog.effective))
            if (!catalog.writable) append(" · 不可切换")
        }
        val menu = TeMenu(this, "选择模型 · ${catalog.choices.size} 个可用", subtitle)
        for (choice in catalog.choices) {
            val current = catalog.isCurrent(choice)
            val hint = buildString {
                append(choice.providerName)
                if (current) {
                    append(" · 当前使用")
                    val effort = choice.effort(catalog.selection?.reasoningEffort.orEmpty())
                    if (effort != null) append("（${effort.label}）")
                } else if (choice.supportsEffort) {
                    append(" · 可选推理强度")
                }
                if (!catalog.writable) append(" · 不可切换")
            }
            menu.option(choice.label, hint, primary = current) {
                menu.dismiss()
                onModelChoice(catalog, choice)
            }
        }
        if (catalog.failures.isNotEmpty()) {
            menu.option("部分提供方暂不可用", catalog.failures.joinToString("、") { it.name }) {
                menu.dismiss()
                val detail = catalog.failures.joinToString("\n") { "${it.name}：${it.message.take(160)}" }
                TeDialogs.alert(this, "部分模型提供方暂不可用", detail)
            }
        }
        menu.option("关闭", "") { menu.dismiss() }
        menu.show()
    }

    private fun onModelChoice(catalog: DshModelCatalog, choice: DshModelChoice) {
        if (modelBusy) {
            TeToast.show(this, "正在切换模型，请稍候…")
            return
        }
        if (!catalog.writable) {
            TeToast.show(this, if (catalog.pinned) "桥接已固定模型路由，无法从声谈切换。" else "当前 DSH 运行环境不可写默认模型。", 3400L)
            return
        }
        if (choice.supportsEffort && (choice.efforts.size > 1 || catalog.isCurrent(choice))) {
            showModelEffortMenu(catalog, choice)
            return
        }
        val effort = if (choice.supportsEffort) {
            choice.defaultEffort.ifBlank { choice.efforts.first().id }
        } else {
            ""
        }
        if (catalog.isCurrent(choice) && (!choice.supportsEffort || catalog.selection?.reasoningEffort == effort)) {
            TeToast.show(this, "当前已在使用：${choice.label}", 2400L)
            return
        }
        performModelSwitch(choice, effort)
    }

    private fun showModelEffortMenu(catalog: DshModelCatalog, choice: DshModelChoice) {
        val currentHere = catalog.isCurrent(choice)
        val currentEffort = catalog.selection?.reasoningEffort.orEmpty()
        val menu = TeMenu(this, "推理强度 · ${choice.label}", "提供方：${choice.providerName}${if (!catalog.writable) " · 不可切换" else ""}")
        for (effort in choice.efforts) {
            val selected = currentHere && currentEffort == effort.id
            val hintParts = mutableListOf<String>()
            if (effort.id == choice.defaultEffort) hintParts.add("模型默认")
            if (effort.description.isNotBlank()) hintParts.add(effort.description.take(32))
            if (selected) hintParts.add("当前使用")
            if (!catalog.writable) hintParts.add("不可切换")
            menu.option(effort.label, hintParts.joinToString(" · ").ifBlank { effort.id }, primary = selected) {
                menu.dismiss()
                if (!catalog.writable) {
                    TeToast.show(this, if (catalog.pinned) "桥接已固定模型路由，无法从声谈切换。" else "当前 DSH 运行环境不可写默认模型。", 3400L)
                } else if (selected) {
                    TeToast.show(this, "当前已在使用：${choice.label} · 推理 ${effort.label}", 2400L)
                } else {
                    performModelSwitch(choice, effort.id)
                }
            }
        }
        menu.option("返回模型列表", "") {
            menu.dismiss()
            onModelRowClick()
        }
        menu.show()
    }

    private fun performModelSwitch(choice: DshModelChoice, effortId: String) {
        if (modelBusy) {
            TeToast.show(this, "正在切换模型，请稍候…")
            return
        }
        if (modelLoading) {
            TeToast.show(this, "正在读取 DSH 模型目录，请稍候…")
            return
        }
        val cfg = currentDshConfig()
        if (cfg == null) {
            TeToast.show(this, "尚未绑定 DSH Agent，无法切换模型。")
            return
        }
        val effort = if (choice.supportsEffort) choice.effort(effortId) else null
        if (choice.supportsEffort && effort == null) {
            TeToast.show(this, "所选推理强度无效，请重新选择。")
            return
        }
        modelBusy = true
        renderModelState()
        TeToast.show(this, "正在切换模型：${choice.label}${effort?.let { "（${it.label}）" }.orEmpty()}…", 2200L)
        dshExecutor.execute {
            val response = aiClient.switchModel(cfg, choice.providerId, choice.id, effort?.id.orEmpty())
            handler.post {
                if (isDestroyed) return@post
                modelBusy = false
                val selection = response.selection
                if (response.ok && selection != null) {
                    val previous = modelCatalog
                    modelCatalog = previous?.withSelection(selection) ?: DshModelCatalog(
                        selection = selection,
                        effective = response.effective ?: selection,
                        writable = response.writable,
                        pinned = response.pinned,
                        readOnly = response.readOnly,
                        groups = listOf(listOf(choice)),
                    )
                    modelError = ""
                    renderModelState()
                    TeToast.show(
                        this,
                        response.message.ifBlank { "已切换模型：${choice.label}。下一次语音对话生效。" },
                        3900L,
                    )
                } else {
                    modelError = response.errorMessage.ifBlank { "请稍后重试。" }
                    renderModelState()
                    TeToast.show(this, "切换模型失败：$modelError", 4400L)
                    if (response.errorCode == "model_not_available" || response.errorCode == "model_save_unconfirmed") {
                        modelCatalog = null
                        loadModelCatalog()
                    }
                }
            }
        }
    }

    // R172: interactive tool approvals shared through official DSH gateway $events.
    private fun renderApprovalState() {
        if (!::approvalSub.isInitialized) return
        approvalSub.setTextColor(palette.muted)
        val (label, enabled) = when {
            approvalBusy -> "提交中…" to false
            approvalLoading -> "读取中…" to false
            !approvalLoaded -> "重试" to true
            !approvalChannelReady -> "不可用" to false
            approvals.isNotEmpty() -> "查看" to true
            else -> "刷新" to true
        }
        approvalSub.text = when {
            approvalLoading -> "正在读取官方网关的待处理审批…"
            approvalBusy -> "正在向 DSH 官方网关提交本次决定…"
            !approvalLoaded -> "读取失败：$approvalError".take(90)
            !approvalChannelReady -> "官方审批通道尚未就绪 · 桌面审批不受影响"
            approvals.isNotEmpty() -> "待处理 ${approvals.size} 项 · 点按允许一次或拒绝，先答生效"
            else -> "当前会话没有待处理审批 · 桌面可同时处理"
        }
        if (approvals.isNotEmpty() && !approvalBusy) approvalSub.setTextColor(palette.danger)
        approvalButton.contentDescription = when {
            approvals.isNotEmpty() -> "工具审批，当前有${approvals.size}项待处理，点按查看"
            else -> "工具审批：${approvalSub.text}"
        }
        setApprovalButton(label, enabled)
    }

    private fun setApprovalButton(label: String, enabled: Boolean) {
        if (!::approvalButton.isInitialized) return
        approvalButton.text = label
        approvalButton.isEnabled = enabled
        approvalButton.alpha = if (enabled) 1f else 0.5f
        approvalButton.setTextColor(palette.onCard)
    }

    private fun loadPendingApprovals() {
        if (approvalLoading || approvalBusy) return
        val agent = runtime.current()
        val sid = agent?.let { sessionStore.sessionId(it.agentId) }.orEmpty()
        val cfg = if (agent != null) AppConfig.load(this).forDshAgent(agent) else null
        if (cfg == null || sid.isBlank()) {
            approvals = emptyList()
            approvalLoaded = true
            approvalChannelReady = false
            approvalError = ""
            renderApprovalState()
            return
        }
        approvalLoading = true
        approvalError = ""
        val ticket = ++approvalLoadTicket
        renderApprovalState()
        dshExecutor.execute {
            val result = aiClient.fetchPendingApprovals(cfg, sid)
            handler.post {
                if (isDestroyed || ticket != approvalLoadTicket) return@post
                approvalLoading = false
                if (result.ok) {
                    approvalLoaded = true
                    approvalChannelReady = result.channelReady
                    approvals = result.pending
                    approvalError = ""
                } else {
                    approvalLoaded = false
                    approvalChannelReady = false
                    approvalError = result.errorMessage.ifBlank { "无法读取审批待办。" }
                }
                renderApprovalState()
            }
        }
    }

    private fun onApprovalRowClick() {
        if (approvalBusy) { TeToast.show(this, "正在提交审批决定，请稍候…"); return }
        if (approvalLoading) { TeToast.show(this, "正在读取审批待办，请稍候…"); return }
        if (!approvalLoaded) { loadPendingApprovals(); return }
        if (!approvalChannelReady) { TeToast.show(this, "官方审批网关通道尚未就绪；请先在桌面处理，F300 稍后刷新。", 3400L); return }
        if (approvals.isEmpty()) { loadPendingApprovals(); TeToast.show(this, "当前绑定会话没有待处理审批，已刷新。", 2400L); return }
        val menu = TeMenu(this, "工具审批 · ${approvals.size} 项待处理", "仅当前会话 · 先答生效，桌面与其他客户端会自动撤卡")
        for (item in approvals) {
            val reason = DshApprovalFormat.reason(item).replace('\n', ' ').take(52)
            menu.option("允许一次 · ${item.toolName}", "仅本次调用，需再确认 · $reason", primary = false) {
                menu.dismiss(); confirmApproval(item, allow = true)
            }
            menu.option("拒绝 · ${item.toolName}", "拒绝此次调用 · $reason", primary = false) {
                menu.dismiss(); confirmApproval(item, allow = false)
            }
        }
        menu.option("刷新状态", "重新读取官方网关待办；不会提交任何决定") { menu.dismiss(); loadPendingApprovals() }
        menu.option("关闭", "不提交任何决定") { menu.dismiss() }
        menu.show()
    }

    private fun confirmApproval(item: DshPendingApproval, allow: Boolean) {
        val title = if (allow) "允许一次工具调用？" else "拒绝此次工具调用？"
        val message = if (allow) DshApprovalFormat.allowMessage(item) else DshApprovalFormat.rejectMessage(item)
        TeDialogs.confirm(this, title = title, message = message,
            positive = if (allow) "允许一次" else "拒绝此次调用", negative = "取消",
            destructive = allow, onPositive = { performApproval(item, if (allow) "allowed-once" else "rejected") })
    }

    private fun performApproval(item: DshPendingApproval, decision: String) {
        if (approvalBusy || approvalLoading) { TeToast.show(this, "正在处理审批，请稍候…"); return }
        val agent = runtime.current()
        val sid = agent?.let { sessionStore.sessionId(it.agentId) }.orEmpty()
        val cfg = if (agent != null) AppConfig.load(this).forDshAgent(agent) else null
        if (cfg == null || sid.isBlank()) { TeToast.show(this, "当前会话绑定不可用，无法提交审批。"); return }
        approvalBusy = true
        renderApprovalState()
        TeToast.show(this, if (decision == "allowed-once") "正在向 DSH 官方网关提交「允许一次」…" else "正在向 DSH 官方网关提交「拒绝此次调用」…", 2600L)
        dshExecutor.execute {
            val result = aiClient.respondToApproval(cfg, sid, item.eventId, decision)
            handler.post {
                if (isDestroyed) return@post
                approvalBusy = false
                if (result.ok && result.confirmed) {
                    approvals = approvals.filterNot { it.eventId == item.eventId }
                    renderApprovalState()
                    TeToast.show(this, result.message.ifBlank { "审批决定已提交 DSH 官方网关。" }, 4400L)
                } else {
                    renderApprovalState()
                    TeToast.show(this, "审批未确认：${result.errorMessage.ifBlank { "请刷新状态。" }}", 5000L)
                }
                loadPendingApprovals()
            }
        }
    }

    // R163: model choice owned by the exact live DSH session. This never calls the global
    // agentDefaultModel save path; the global row above stays independent.
    private fun setSessionModelButton(label: String, enabled: Boolean) {
        if (!::sessionModelButton.isInitialized) return
        sessionModelButton.text = label
        sessionModelButton.isEnabled = enabled
        sessionModelButton.alpha = if (enabled) 1f else 0.5f
        sessionModelButton.setTextColor(palette.onCard)
    }

    private fun loadSessionModel() {
        if (sessionModelLoading || sessionModelBusy) return
        val agent = runtime.current()
        val sid = agent?.let { sessionStore.sessionId(it.agentId) }.orEmpty()
        val cfg = if (agent != null) AppConfig.load(this).forDshAgent(agent) else null
        if (cfg == null || sid.isBlank()) {
            sessionModelSelection = null
            sessionModelKnown = false
            sessionModelLive = false
            sessionModelError = ""
            renderSessionModelState()
            return
        }
        sessionModelLoading = true
        sessionModelError = ""
        val ticket = ++sessionModelLoadTicket
        renderSessionModelState()
        dshExecutor.execute {
            val response = aiClient.fetchSessionModel(cfg, sid)
            handler.post {
                if (isDestroyed || ticket != sessionModelLoadTicket) return@post
                sessionModelLoading = false
                if (response.ok) {
                    sessionModelKnown = true
                    sessionModelLive = response.live
                    sessionModelSelection = if (response.live) response.selection else null
                    sessionModelError = ""
                } else {
                    sessionModelKnown = false
                    sessionModelSelection = null
                    sessionModelError = response.errorMessage.ifBlank { "无法读取当前会话模型。" }
                }
                renderSessionModelState()
            }
        }
    }

    private fun renderSessionModelState() {
        if (!::sessionModelSub.isInitialized) return
        when {
            sessionModelLoading -> {
                sessionModelSub.text = "正在读取实时桌面会话的模型…"
                sessionModelSub.setTextColor(palette.muted)
                sessionModelButton.contentDescription = "正在读取当前会话模型"
                setSessionModelButton("读取中…", false)
            }
            sessionModelBusy -> {
                sessionModelSub.text = "正在切换当前实时会话的模型…"
                sessionModelSub.setTextColor(palette.muted)
                sessionModelButton.contentDescription = "正在切换当前会话模型"
                setSessionModelButton("切换中…", false)
            }
            !sessionModelKnown -> {
                sessionModelSub.text = "读取失败：$sessionModelError"
                sessionModelSub.setTextColor(palette.danger)
                sessionModelButton.contentDescription = "重试读取当前会话模型"
                setSessionModelButton("重试", true)
            }
            !sessionModelLive -> {
                sessionModelSub.text = "当前会话未实时运行 · 先完成一次语音对话后再查看或切换"
                sessionModelSub.setTextColor(palette.muted)
                sessionModelButton.contentDescription = "当前会话模型不可用，会话未实时运行"
                setSessionModelButton("不可用", false)
            }
            sessionModelSelection == null -> {
                sessionModelSub.text = "尚未记录会话模型 · 点按选择（不改全局默认）"
                sessionModelSub.setTextColor(palette.muted)
                sessionModelButton.contentDescription = "选择当前实时会话模型"
                setSessionModelButton("选择", true)
            }
            else -> {
                val label = sessionModelSelection!!.sessionLabel(modelCatalog)
                sessionModelSub.text = "当前会话：$label · 仅影响该会话后续步骤"
                sessionModelSub.setTextColor(palette.muted)
                sessionModelButton.contentDescription = "当前会话模型为 $label，点按打开指令菜单"
                setSessionModelButton("切换", true)
            }
        }
    }

    private fun onSessionModelMenu() {
        if (sessionModelBusy) {
            TeToast.show(this, "正在切换当前会话模型，请稍候…")
            return
        }
        if (sessionModelLoading) {
            TeToast.show(this, "正在读取当前会话模型，请稍候…")
            return
        }
        if (!sessionModelKnown) {
            TeToast.show(this, "正在重新读取当前会话模型…")
            loadSessionModel()
            return
        }
        if (!sessionModelLive) {
            TeToast.show(this, "当前会话未在主机实时运行，先完成一次语音对话后再切换会话模型。", 3600L)
            loadSessionModel()
            return
        }
        val catalog = modelCatalog
        if (catalog == null) {
            TeToast.show(this, "正在读取模型目录，请稍候再试…")
            if (!modelLoading && !modelBusy) loadModelCatalog()
            return
        }
        val selected = sessionModelSelection
        val menu = TeMenu(
            this,
            "会话模型 · ${selected?.sessionLabel(catalog) ?: "尚未记录"}",
            "仅当前实时会话 · 全局默认 ${catalog.describe(catalog.selection)}",
        )
        if (selected == null) {
            menu.option("尚未记录会话模型", "选择后会为当前实时会话写入一个模型选择", primary = false) { menu.dismiss() }
        }
        for (choice in catalog.choices) {
            val current = selected?.matches(choice) == true
            val hint = buildString {
                append(choice.providerName)
                if (current) append(" · 当前会话")
                if (catalog.isCurrent(choice)) append(" · 全局默认")
            }
            menu.option(choice.label, hint, primary = current) {
                menu.dismiss()
                onSessionModelChoice(catalog, choice)
            }
        }
        menu.option("刷新状态", "重新读取当前实时会话与全局默认") {
            menu.dismiss()
            loadSessionModel()
            if (!modelLoading && !modelBusy) loadModelCatalog()
        }
        menu.option("关闭", "") { menu.dismiss() }
        menu.show()
    }

    private fun onSessionModelChoice(catalog: DshModelCatalog, choice: DshModelChoice) {
        if (sessionModelBusy) {
            TeToast.show(this, "正在切换当前会话模型，请稍候…")
            return
        }
        val currentHere = sessionModelSelection?.matches(choice) == true
        if (choice.supportsEffort && (choice.efforts.size > 1 || currentHere)) {
            showSessionModelEffortMenu(choice)
            return
        }
        val effort = if (choice.supportsEffort) choice.defaultEffort.ifBlank { choice.efforts.first().id } else ""
        if (currentHere && sessionModelSelection?.reasoningEffort.orEmpty() == effort) {
            TeToast.show(this, "当前实时会话已在使用：${choice.label}", 2400L)
            return
        }
        performSessionModelSwitch(choice, effort)
    }

    private fun showSessionModelEffortMenu(choice: DshModelChoice) {
        val selected = sessionModelSelection
        val currentHere = selected?.matches(choice) == true
        val menu = TeMenu(this, "会话推理强度 · ${choice.label}", "仅当前实时会话 · 不影响全局默认")
        for (effort in choice.efforts) {
            val active = currentHere && selected?.reasoningEffort == effort.id
            val hints = mutableListOf<String>()
            if (effort.id == choice.defaultEffort) hints.add("模型默认")
            if (effort.description.isNotBlank()) hints.add(effort.description.take(30))
            if (active) hints.add("当前会话")
            menu.option(effort.label, hints.joinToString(" · ").ifBlank { effort.id }, primary = active) {
                menu.dismiss()
                if (active) TeToast.show(this, "当前实时会话已在使用：${choice.label} · 推理 ${effort.label}", 2400L)
                else performSessionModelSwitch(choice, effort.id)
            }
        }
        menu.option("返回会话模型列表", "") {
            menu.dismiss()
            onSessionModelMenu()
        }
        menu.show()
    }

    private fun performSessionModelSwitch(choice: DshModelChoice, effortId: String) {
        if (sessionModelBusy || sessionModelLoading) {
            TeToast.show(this, "正在处理会话模型，请稍候…")
            return
        }
        val agent = runtime.current()
        val sid = agent?.let { sessionStore.sessionId(it.agentId) }.orEmpty()
        val cfg = if (agent != null) AppConfig.load(this).forDshAgent(agent) else null
        if (cfg == null || sid.isBlank()) {
            TeToast.show(this, "当前会话尚未建立，请先进行一次语音对话。", 3400L)
            return
        }
        val effort = if (choice.supportsEffort) choice.effort(effortId) else null
        if (choice.supportsEffort && effort == null) {
            TeToast.show(this, "所选推理强度无效，请重新选择。")
            return
        }
        sessionModelBusy = true
        renderSessionModelState()
        TeToast.show(this, "正在切换当前会话模型：${choice.label}${effort?.let { "（${it.label}）" }.orEmpty()}…", 2400L)
        dshExecutor.execute {
            val response = aiClient.switchSessionModel(cfg, sid, choice.providerId, choice.id, effort?.id.orEmpty())
            handler.post {
                if (isDestroyed) return@post
                sessionModelBusy = false
                val actual = response.selection
                if (response.ok && actual != null) {
                    sessionModelKnown = true
                    sessionModelLive = true
                    sessionModelSelection = actual
                    sessionModelError = ""
                    renderSessionModelState()
                    TeToast.show(this, response.message.ifBlank { "当前实时会话模型已切换。仅影响该会话后续步骤。" }, 4200L)
                } else {
                    sessionModelError = response.errorMessage.ifBlank { "请稍后重试。" }
                    if (actual != null && response.live) {
                        sessionModelKnown = true
                        sessionModelLive = true
                        sessionModelSelection = actual
                        renderSessionModelState()
                        TeToast.show(this, "切换会话模型失败：$sessionModelError", 5000L)
                    } else if (actual != null) {
                        // Error payloads do not always carry `live`; the bridge only includes
                        // `selection` after it actually read a live session.
                        sessionModelKnown = true
                        sessionModelLive = true
                        sessionModelSelection = actual
                        renderSessionModelState()
                        TeToast.show(this, "切换会话模型失败：$sessionModelError", 5000L)
                    } else {
                        renderSessionModelState()
                        TeToast.show(this, "切换会话模型失败：$sessionModelError", 5000L)
                        loadSessionModel()
                    }
                }
            }
        }
    }

    // R158: DSH "使用智能体团队" switch. Tap-only app-drawn row; feedback is TeToast, never TTS.
    private fun setTeamButton(label: String, enabled: Boolean, active: Boolean = false) {
        if (!::teamButton.isInitialized) return
        teamButton.text = label
        teamButton.isEnabled = enabled
        teamButton.alpha = if (enabled) 1f else 0.5f
        teamButton.setTextColor(if (active && enabled) positiveTeal else palette.onCard)
    }

    private fun loadTeamState() {
        if (teamLoading || teamBusy) return
        val agent = runtime.current()
        val sid = agent?.let { sessionStore.sessionId(it.agentId) }.orEmpty()
        val cfg = if (agent != null) AppConfig.load(this).forDshAgent(agent) else null
        if (cfg == null || sid.isBlank()) {
            teamState = null
            teamLive = false
            teamPersisted = true
            teamError = ""
            renderTeamState()
            return
        }
        teamLoading = true
        teamError = ""
        val ticket = ++teamLoadTicket
        renderTeamState()
        dshExecutor.execute {
            val response = aiClient.fetchTeamState(cfg, sid)
            handler.post {
                if (isDestroyed || ticket != teamLoadTicket) return@post
                teamLoading = false
                if (response.ok) {
                    teamLive = response.live
                    if (response.live && response.enabled != null) {
                        teamState = response.enabled
                        teamPersisted = response.persisted
                        teamError = ""
                    } else {
                        teamState = null
                        teamPersisted = true
                        teamError = ""
                    }
                } else {
                    teamLive = true
                    teamState = null
                    teamPersisted = true
                    teamError = response.errorMessage.ifBlank { "无法读取团队协作状态。" }
                }
                renderTeamState()
            }
        }
    }

    private fun renderTeamState() {
        if (!::teamSub.isInitialized) return
        val state = teamState
        when {
            teamLoading -> {
                teamSub.text = "正在读取实时会话的团队协作开关…"
                teamSub.setTextColor(palette.muted)
                teamButton.contentDescription = "正在读取智能团队协作状态"
                setTeamButton("读取中…", false)
            }
            teamBusy -> {
                teamSub.text = "正在${if (teamTarget == true) "开启" else "关闭"}智能团队协作…"
                teamSub.setTextColor(palette.muted)
                teamButton.contentDescription = "正在切换智能团队协作"
                setTeamButton("切换中…", false)
            }
            !teamLive -> {
                teamSub.text = "当前会话未实时运行 · 先在声谈完成一次语音对话后再切换"
                teamSub.setTextColor(palette.muted)
                teamButton.contentDescription = "智能团队协作不可用，当前会话未实时运行"
                setTeamButton("不可用", false)
            }
            state != null && !teamPersisted -> {
                teamSub.text = "已${if (state) "开启" else "关闭"}，但主机暂未确认写入 · 点按重试保存"
                teamSub.setTextColor(palette.danger)
                teamButton.contentDescription = "智能团队协作${if (state) "已开启" else "已关闭"}但未确认持久化，点按重试保存"
                setTeamButton("重试", true)
            }
            state == true -> {
                teamSub.text = "已开启 · 当前实时会话的后续步骤可使用共享任务板与子代理协作"
                teamSub.setTextColor(palette.muted)
                teamButton.contentDescription = "智能团队协作已开启，点按关闭"
                setTeamButton("已开启", true, active = true)
            }
            state == false -> {
                teamSub.text = "已关闭 · 后续步骤不提供团队工具与协作提示，已有任务与子代理保留"
                teamSub.setTextColor(palette.muted)
                teamButton.contentDescription = "智能团队协作已关闭，点按开启"
                setTeamButton("已关闭", true)
            }
            else -> {
                teamSub.text = "读取失败：$teamError"
                teamSub.setTextColor(palette.danger)
                teamButton.contentDescription = "重试读取智能团队协作状态"
                setTeamButton("重试", true)
            }
        }
    }

    private fun onTeamToggle() {
        if (teamBusy) {
            TeToast.show(this, "正在切换智能团队协作，请稍候…")
            return
        }
        if (teamLoading) {
            TeToast.show(this, "正在读取团队协作状态，请稍候…")
            return
        }
        if (!teamLive) {
            TeToast.show(this, "当前会话未在主机实时运行，先在声谈完成一次语音对话后再切换。", 3600L)
            loadTeamState()
            return
        }
        val current = teamState
        if (current == null) {
            TeToast.show(this, "正在重新读取智能团队协作状态…")
            loadTeamState()
            return
        }
        val agent = runtime.current()
        val sid = agent?.let { sessionStore.sessionId(it.agentId) }.orEmpty()
        val cfg = if (agent != null) AppConfig.load(this).forDshAgent(agent) else null
        if (cfg == null || sid.isBlank()) {
            TeToast.show(this, "当前会话尚未建立，请先进行一次语音对话。", 3400L)
            return
        }
        // An unconfirmed flush already took effect in DSH: tapping "重试" must send the same
        // value (DSH flushes again without a duplicate mode event), not flip it back.
        val target = if (!teamPersisted) current else !current
        val wasPersisted = teamPersisted
        teamBusy = true
        teamTarget = target
        renderTeamState()
        TeToast.show(this, "正在${if (target) "开启" else "关闭"}智能团队协作…", 2200L)
        dshExecutor.execute {
            val response = aiClient.setTeamEnabled(cfg, sid, target)
            handler.post {
                if (isDestroyed) return@post
                teamBusy = false
                teamTarget = null
                if (response.ok && response.live && response.enabled != null) {
                    teamLive = true
                    teamState = response.enabled
                    teamPersisted = response.persisted
                    teamError = ""
                    renderTeamState()
                    val fallback = if (response.enabled) "智能团队协作已开启。" else "智能团队协作已关闭。"
                    TeToast.show(this, response.message.ifBlank { fallback }, if (response.persisted) 3800L else 4800L)
                } else {
                    teamPersisted = wasPersisted
                    teamError = response.errorMessage.ifBlank { "请稍后重试。" }
                    renderTeamState()
                    TeToast.show(this, "切换智能团队协作失败：$teamError", 4400L)
                    if (response.errorCode == "team_state_unconfirmed" || response.errorCode == "team_state_unavailable") {
                        teamState = null
                        loadTeamState()
                    }
                }
            }
        }
    }

    // R159: context usage + manual compaction. Read is automatic; the model-backed compaction
    // itself only starts from the app-drawn toast command menu after an explicit tap.
    private fun setContextButton(label: String, enabled: Boolean, highlight: Boolean = false) {
        if (!::contextButton.isInitialized) return
        contextButton.text = label
        contextButton.isEnabled = enabled
        contextButton.alpha = if (enabled) 1f else 0.5f
        contextButton.setTextColor(if (enabled && highlight) positiveTeal else palette.onCard)
    }

    private fun loadContextStatus() {
        if (contextLoading || contextBusy) return
        val agent = runtime.current()
        val sid = agent?.let { sessionStore.sessionId(it.agentId) }.orEmpty()
        val cfg = if (agent != null) AppConfig.load(this).forDshAgent(agent) else null
        if (cfg == null || sid.isBlank()) {
            contextStatus = null
            contextError = ""
            contextLoading = false
            renderContextState()
            return
        }
        contextLoading = true
        contextError = ""
        val ticket = ++contextLoadTicket
        renderContextState()
        dshExecutor.execute {
            val response = aiClient.fetchContextStatus(cfg, sid)
            handler.post {
                if (isDestroyed || ticket != contextLoadTicket) return@post
                contextLoading = false
                if (response.ok) {
                    contextStatus = response
                    contextError = ""
                } else {
                    contextStatus = null
                    contextError = response.errorMessage.ifBlank { "无法读取上下文占用。" }
                }
                renderContextState()
            }
        }
    }

    private fun renderContextState() {
        if (!::contextSub.isInitialized) return
        val status = contextStatus
        when {
            contextLoading -> {
                contextSub.text = "正在读取实时上下文占用…"
                contextSub.setTextColor(palette.muted)
                contextButton.contentDescription = "正在读取上下文占用"
                setContextButton("读取中…", false)
            }
            contextBusy -> {
                val seconds = ((SystemClock.elapsedRealtime() - contextStartedAt) / 1000L).coerceAtLeast(0L)
                contextSub.text = "正在压缩上下文…已等待 $seconds 秒（DSH 正在生成摘要，请保持页面打开）"
                contextSub.setTextColor(palette.muted)
                contextButton.contentDescription = "正在压缩上下文，请稍候"
                setContextButton("压缩中…", false)
            }
            status == null -> {
                val missingSession = runtime.current()?.let { sessionStore.sessionId(it.agentId) }.isNullOrBlank()
                contextSub.text = if (missingSession) "当前会话尚未建立 · 先在声谈完成一次语音对话" else "读取失败：$contextError"
                contextSub.setTextColor(if (missingSession) palette.muted else palette.danger)
                contextButton.contentDescription = "重试读取上下文占用"
                setContextButton(if (missingSession) "不可用" else "重试", !missingSession)
            }
            !status.live -> {
                contextSub.text = "当前会话未实时运行 · 先完成一次语音对话后再查看或压缩"
                contextSub.setTextColor(palette.muted)
                contextButton.contentDescription = "上下文压缩不可用，当前会话未实时运行"
                setContextButton("不可用", false)
            }
            !status.available || status.pressure == null -> {
                contextSub.text = status.message.ifBlank { "当前 DSH 未提供上下文计量服务。" }
                contextSub.setTextColor(palette.danger)
                contextButton.contentDescription = "重试读取上下文占用"
                setContextButton("重试", true)
            }
            else -> {
                val row = DshContextFormat.rowLine(status.pressure)
                contextSub.text = if (status.canCompact) row else "$row · 当前不可手动压缩"
                contextSub.setTextColor(palette.muted)
                contextButton.contentDescription = "上下文压缩，${DshContextFormat.usageLine(status.pressure)}，点按打开指令菜单"
                setContextButton(if (status.canCompact) "压缩" else "查看", true)
            }
        }
    }

    private fun onContextMenu() {
        if (contextBusy) {
            TeToast.show(this, "正在压缩上下文，请稍候…")
            return
        }
        if (contextLoading) {
            TeToast.show(this, "正在读取上下文占用，请稍候…")
            return
        }
        val status = contextStatus
        if (status == null) {
            TeToast.show(this, "正在重新读取实时上下文占用…")
            loadContextStatus()
            return
        }
        if (!status.live) {
            TeToast.show(this, "当前会话未在主机实时运行，先完成一次语音对话后再压缩。", 3600L)
            loadContextStatus()
            return
        }
        val pressure = status.pressure
        if (!status.available || pressure == null) {
            TeToast.show(this, status.message.ifBlank { "无法读取上下文占用，正在重试…" }, 3400L)
            loadContextStatus()
            return
        }
        val menu = TeMenu(this, DshContextFormat.menuHeading(pressure), DshContextFormat.usageLine(pressure))
        if (status.canCompact) {
            menu.option("立即压缩上下文", "较早历史替换为摘要，保留近期内容；原始日志保留", primary = true) {
                menu.dismiss()
                performContextCompaction()
            }
        } else {
            menu.option("当前 DSH 不可手动压缩", "仅显示实时上下文占用", primary = false) {
                menu.dismiss()
                TeToast.show(this, "当前 DSH 未提供手动压缩能力，仅显示占用。", 3200L)
            }
        }
        menu.option("刷新状态", "重新读取实时上下文占用") {
            menu.dismiss()
            loadContextStatus()
        }
        menu.option("关闭", "") { menu.dismiss() }
        menu.show()
    }

    private fun performContextCompaction() {
        if (contextBusy) {
            TeToast.show(this, "正在压缩上下文，请稍候…")
            return
        }
        if (contextLoading) {
            TeToast.show(this, "正在读取上下文占用，请稍候…")
            return
        }
        val agent = runtime.current()
        val sid = agent?.let { sessionStore.sessionId(it.agentId) }.orEmpty()
        val cfg = if (agent != null) AppConfig.load(this).forDshAgent(agent) else null
        if (cfg == null || sid.isBlank()) {
            TeToast.show(this, "当前会话尚未建立，请先进行一次语音对话。", 3400L)
            return
        }
        contextBusy = true
        contextStartedAt = SystemClock.elapsedRealtime()
        handler.removeCallbacks(contextBusyTicker)
        renderContextState()
        handler.post(contextBusyTicker)
        TeToast.show(this, "开始压缩上下文，请保持页面打开…", 2800L)
        dshExecutor.execute {
            val response = aiClient.compactContext(cfg, sid)
            handler.post {
                if (isDestroyed) return@post
                handler.removeCallbacks(contextBusyTicker)
                contextBusy = false
                val current = contextStatus
                if (response.ok && response.compacted) {
                    val after = response.after
                    if (current != null && after != null) {
                        contextStatus = current.copy(
                            pressure = after,
                            message = response.message,
                            errorCode = "",
                            errorMessage = "",
                        )
                    }
                    renderContextState()
                    TeToast.show(
                        this,
                        response.message.ifBlank { "上下文已压缩完成。" },
                        5200L,
                    )
                } else if (response.ok) {
                    val after = response.after
                    if (current != null && after != null) contextStatus = current.copy(pressure = after)
                    renderContextState()
                    TeToast.show(
                        this,
                        response.message.ifBlank { "当前没有可安全压缩的历史，上下文保持不变。" },
                        4400L,
                    )
                } else {
                    contextError = response.errorMessage.ifBlank { "请稍后重试。" }
                    TeToast.show(this, "压缩上下文失败：$contextError", 5200L)
                    loadContextStatus()
                }
            }
        }
    }

    // R160: per-live-session permission presets. The menu is app-drawn and every change requires
    // an explicit ShengTan confirmation dialog; the high-risk preset uses the destructive style.
    private fun setPermissionButton(label: String, enabled: Boolean) {
        if (!::permissionButton.isInitialized) return
        permissionButton.text = label
        permissionButton.isEnabled = enabled
        permissionButton.alpha = if (enabled) 1f else 0.5f
        permissionButton.setTextColor(palette.onCard)
    }

    private fun loadPermissionState() {
        if (permissionLoading || permissionBusy) return
        val agent = runtime.current()
        val sid = agent?.let { sessionStore.sessionId(it.agentId) }.orEmpty()
        val cfg = if (agent != null) AppConfig.load(this).forDshAgent(agent) else null
        if (cfg == null || sid.isBlank()) {
            permissionState = null
            permissionError = ""
            permissionLoading = false
            renderPermissionState()
            return
        }
        permissionLoading = true
        permissionError = ""
        val ticket = ++permissionLoadTicket
        renderPermissionState()
        dshExecutor.execute {
            val response = aiClient.fetchPermissionState(cfg, sid)
            handler.post {
                if (isDestroyed || ticket != permissionLoadTicket) return@post
                permissionLoading = false
                if (response.ok) {
                    permissionState = response
                    permissionError = ""
                } else {
                    permissionState = null
                    permissionError = response.errorMessage.ifBlank { "无法读取权限预设。" }
                }
                renderPermissionState()
            }
        }
    }

    private fun renderPermissionState() {
        if (!::permissionSub.isInitialized) return
        val state = permissionState
        when {
            permissionLoading -> {
                permissionSub.text = "正在读取当前实时会话的权限预设…"
                permissionSub.setTextColor(palette.muted)
                permissionButton.contentDescription = "正在读取权限预设"
                setPermissionButton("读取中…", false)
            }
            permissionBusy -> {
                permissionSub.text = "正在切换权限预设…"
                permissionSub.setTextColor(palette.muted)
                permissionButton.contentDescription = "正在切换权限预设"
                setPermissionButton("切换中…", false)
            }
            state == null -> {
                val missingSession = runtime.current()?.let { sessionStore.sessionId(it.agentId) }.isNullOrBlank()
                permissionSub.text = if (missingSession) "当前会话尚未建立 · 先完成一次语音对话" else "读取失败：$permissionError"
                permissionSub.setTextColor(if (missingSession) palette.muted else palette.danger)
                permissionButton.contentDescription = "重试读取权限预设"
                setPermissionButton(if (missingSession) "不可用" else "重试", !missingSession)
            }
            !state.available || !state.live -> {
                val row = DshPermissionFormat.rowLine(state)
                permissionSub.text = row
                permissionSub.setTextColor(palette.muted)
                permissionButton.contentDescription = "权限设置不可用，当前会话未实时运行"
                setPermissionButton("不可用", false)
            }
            state.options.isEmpty() || state.currentValue.isBlank() -> {
                permissionSub.text = "当前 DSH 未返回可用的权限预设"
                permissionSub.setTextColor(palette.danger)
                permissionButton.contentDescription = "重试读取权限预设"
                setPermissionButton("重试", true)
            }
            else -> {
                val row = DshPermissionFormat.rowLine(state)
                val risky = DshPermissionFormat.isHighRisk(state.currentValue)
                permissionSub.text = row
                permissionSub.setTextColor(if (risky) palette.danger else palette.muted)
                permissionButton.contentDescription = "权限设置，${row.removePrefix("当前：")}，点按打开指令菜单"
                setPermissionButton("调整", true)
            }
        }
    }

    private fun onPermissionMenu() {
        if (permissionBusy) {
            TeToast.show(this, "正在切换权限预设，请稍候…")
            return
        }
        if (permissionLoading) {
            TeToast.show(this, "正在读取权限预设，请稍候…")
            return
        }
        val state = permissionState
        if (state == null) {
            TeToast.show(this, "正在重新读取权限预设…")
            loadPermissionState()
            return
        }
        if (!state.live) {
            TeToast.show(this, "当前会话未在主机实时运行，先完成一次语音对话后再切换权限。", 3600L)
            loadPermissionState()
            return
        }
        if (state.options.isEmpty() || state.currentValue.isBlank()) {
            TeToast.show(this, "当前 DSH 未返回可用的权限预设，正在重试…")
            loadPermissionState()
            return
        }
        val currentLabel = DshPermissionFormat.label(state.currentValue, state.currentOption)
        val menu = TeMenu(
            this,
            "权限 · $currentLabel",
            "仅当前实时会话 · ${DshPermissionFormat.policy(state.currentValue, state.currentOption)}",
        )
        for (option in state.options) {
            val selected = option.value == state.currentValue
            val hint = buildString {
                append(DshPermissionFormat.menuHint(option))
                if (selected) append(" · 当前")
            }
            menu.option(DshPermissionFormat.label(option.value, option), hint, primary = selected) {
                menu.dismiss()
                onPermissionChoice(state, option)
            }
        }
        menu.option("刷新状态", "重新读取当前会话的权限预设") {
            menu.dismiss()
            loadPermissionState()
        }
        menu.option("关闭", "") { menu.dismiss() }
        menu.show()
    }

    private fun onPermissionChoice(state: DshPermissionState, option: DshPermissionOption) {
        if (option.value == state.currentValue) {
            TeToast.show(this, "当前已是权限预设「${DshPermissionFormat.label(option.value, option)}」，无需切换。", 2800L)
            return
        }
        val current = DshPermissionFormat.label(state.currentValue, state.currentOption)
        val target = DshPermissionFormat.label(option.value, option)
        val message = "当前：$current\n切换为：$target\n${DshPermissionFormat.menuHint(option)}\n\n" +
            "仅对当前实时会话生效；切换会写入会话日志，并立即影响后续工具调用。"
        TeDialogs.confirm(
            activity = this,
            title = "切换权限预设？",
            message = message,
            positive = "确认切换",
            negative = "取消",
            destructive = DshPermissionFormat.isHighRisk(option.value),
            onPositive = { performPermissionSwitch(state, option) },
        )
    }

    private fun performPermissionSwitch(state: DshPermissionState, option: DshPermissionOption) {
        if (permissionBusy) {
            TeToast.show(this, "正在切换权限预设，请稍候…")
            return
        }
        if (permissionLoading) {
            TeToast.show(this, "正在读取权限预设，请稍候…")
            return
        }
        val agent = runtime.current()
        val sid = agent?.let { sessionStore.sessionId(it.agentId) }.orEmpty()
        val cfg = if (agent != null) AppConfig.load(this).forDshAgent(agent) else null
        if (cfg == null || sid.isBlank()) {
            TeToast.show(this, "当前会话尚未建立，请先进行一次语音对话。", 3400L)
            return
        }
        permissionBusy = true
        renderPermissionState()
        TeToast.show(this, "正在切换权限预设：${DshPermissionFormat.label(option.value, option)}…", 2400L)
        dshExecutor.execute {
            val response = aiClient.switchPermissionPreset(cfg, sid, option.value)
            handler.post {
                if (isDestroyed) return@post
                permissionBusy = false
                if (response.ok) {
                    permissionState = response
                    permissionError = ""
                    renderPermissionState()
                    TeToast.show(this, response.message.ifBlank { "权限预设已切换。" }, 3800L)
                    return@post
                }
                permissionError = response.errorMessage.ifBlank { "请稍后重试。" }
                val actual = response.currentValue
                if (response.live && actual.isNotBlank()) {
                    // DSH may have partially applied or fully applied a switch before reporting
                    // an error. Display the host's re-read value, never the stale optimistic one.
                    val base = state.options
                    val options = response.options.ifEmpty { base }
                    val actualOption = response.currentOption ?: options.firstOrNull { it.value == actual }
                    permissionState = DshPermissionState(
                        ok = true,
                        live = true,
                        available = true,
                        currentValue = actual,
                        currentOption = actualOption,
                        options = options,
                        defaultPreset = response.defaultPreset.ifBlank { state.defaultPreset },
                    )
                    renderPermissionState()
                } else {
                    permissionState = state
                    renderPermissionState()
                }
                TeToast.show(this, "切换权限失败：$permissionError", 5200L)
                if (response.errorCode == "network" || response.errorCode == "permission_state_unavailable" || response.errorCode == "bad_response") {
                    loadPermissionState()
                }
            }
        }
    }

    // 04 offline speech
    private fun buildSpeechSection(): LinearLayout = moduleCard("settings-voice", "04", palette.yellow, "离线播报", "Matcha 中文 · Piper 英文 · 固定自然音色").apply {
        previewLabel = ui.txt("试听中英混读", 15, palette.inkOnSignal, true)
        previewButton = LinearLayout(this@TeSettingsActivity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            background = ui.pressed(palette.orangeHi, palette.orange, TeTokens.R_CARD, palette.orangeLo)
            setPadding(ui.dp(12), 0, ui.dp(12), 0)
            isClickable = true; contentDescription = "试听中英混读"
            addView(TePixelIconView(this@TeSettingsActivity).apply { setIcon("play", palette.inkOnSignal); layoutParams = LinearLayout.LayoutParams(ui.dp(17), ui.dp(17)) })
            addView(previewLabel.apply { setPadding(ui.dp(8), 0, 0, 0) })
            setOnClickListener { togglePreview() }
        }
        addView(previewButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(48)).apply { topMargin = ui.dp(10) })
        addView(LinearLayout(this@TeSettingsActivity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(8) }
            previewStatus = ui.txt("服务就绪后可直接试听", 11, palette.onPageSoft).apply { maxLines = 2 }
            addView(previewStatus, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(ui.txt("● 中英文自动切换", 11, positiveTeal, true))
        })
        val filler = deviceRow(
            "speaker",
            "思考语气词填充",
            "长回复在合成间隙插入“嗯…让我想一下…”等缓存过渡语；关闭不影响真实语音与字幕",
            "已开启",
        ) { toggleFiller() }
        fillerSub = filler.second
        fillerButton = filler.third
        addView(filler.first, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(8) })
        renderFillerState()
        val led = deviceRow(
            "chip",
            "TTS 彩灯律动",
            "播报时全彩 RGB 指示灯随语音能量与节拍切换色彩（需 Kiosk 刷机包的 LED 守护进程）",
            "已开启",
        ) { toggleLed() }
        ledSub = led.second
        ledButton = led.third
        addView(led.first, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(8) })
        renderLedState()
    }

    private fun renderLedState() {
        if (!::ledButton.isInitialized) return
        val enabled = AppPreferences.ttsLedReactive(this)
        ledButton.text = if (enabled) "已开启" else "已关闭"
        ledButton.setTextColor(if (enabled) positiveTeal else palette.onCard)
        ledSub.setTextColor(palette.muted)
    }

    private fun toggleLed() {
        val next = !AppPreferences.ttsLedReactive(this)
        AppPreferences.setTtsLedReactive(this, next)
        ledButton.text = if (next) "已开启" else "已关闭"
        ledButton.setTextColor(if (next) positiveTeal else palette.onCard)
        ledSub.text = if (next) {
            "已开启：TTS 播报时彩灯随语音能量与节拍切换全彩；下一次播报生效。"
        } else {
            "已关闭：播报时保持原绿色指示灯，不影响语音与字幕；下一次播报生效。"
        }
        ledSub.setTextColor(palette.muted)
        if (::ttsLed.isInitialized) ttsLed.idle()
    }

    private fun renderFillerState() {
        if (!::fillerButton.isInitialized) return
        val enabled = AppConfig.load(this).fillerEnabled
        fillerButton.text = if (enabled) "已开启" else "已关闭"
        fillerButton.setTextColor(if (enabled) positiveTeal else palette.onCard)
        fillerSub.setTextColor(palette.muted)
    }

    private fun toggleFiller() {
        val current = AppConfig.load(this).fillerEnabled
        val next = !current
        if (!AppConfig.setFillerEnabled(this, next)) {
            fillerSub.text = "保存失败：无法写入私有 config.json，填充设置未改变。"
            fillerSub.setTextColor(palette.danger)
            return
        }
        fillerButton.text = if (next) "已开启" else "已关闭"
        fillerButton.setTextColor(if (next) positiveTeal else palette.onCard)
        fillerSub.text = if (next) {
            "已开启：长回复在合成间隙插入缓存过渡语；下一次播报生效。"
        } else {
            "已关闭：不再插入缓存过渡语，真实语音不受影响；下一次播报生效。"
        }
        fillerSub.setTextColor(palette.muted)
    }

    // 04 device/system + 05 font
    private fun buildSystemSection(): LinearLayout = moduleCard("settings-system", "05", palette.orange, "设备与系统", "网络、Kiosk 锁定与软件更新").apply {
        val rows = LinearLayout(this@TeSettingsActivity).apply { orientation = LinearLayout.VERTICAL; setPadding(0, ui.dp(8), 0, 0) }
        val network = deviceRow("wifi", "网络连接", "正在检查网络", "配置 WiFi") { openWifiSettings() }
        networkSub = network.second
        rows.addView(network.first)
        val kiosk = deviceRow("lock", "Kiosk 模式", "DEVICE OWNER · PERSISTENT HOME", "开启 Kiosk") { toggleKiosk() }
        kioskSub = kiosk.second; kioskButton = kiosk.third
        rows.addView(kiosk.first)
        val update = deviceRow("download", "软件更新", "v${BuildConfig.VERSION_NAME} / BUILD ${BuildConfig.VERSION_CODE}", "检查更新") { onUpdateButton() }
        updateSub = update.second; updateButton = update.third
        rows.addView(update.first)
        val storage = deviceRow("chip", "存储管理", "清理会话附件、更新缓存与临时缓存", "打开") {
            startActivity(Intent(this@TeSettingsActivity, TeStorageActivity::class.java))
        }
        rows.addView(storage.first)
        addView(rows)
    auditSub = ui.txt("审计完整性：检查中…", 11f, palette.muted).apply {
        setLineSpacing(ui.dp(2).toFloat(), 1f); setPadding(ui.dp(4), ui.dp(6), ui.dp(4), ui.dp(3)); maxLines = 6
            contentDescription = "Kiosk 审计完整性状态"
        }
        addView(auditSub)
        updateDetail = ui.txt("", 11.5f, palette.onPageSoft).apply {
            setLineSpacing(ui.dp(2).toFloat(), 1f); setPadding(ui.dp(4), ui.dp(7), ui.dp(4), ui.dp(3)); visibility = View.GONE
        }
        addView(updateDetail)
    }

    private fun deviceRow(icon: String, title: String, subtitle: String, action: String, onClick: () -> Unit): Triple<LinearLayout, TextView, TextView> {
        val sub = ui.txt(subtitle, 11, palette.muted, true).apply {
            setPadding(0, ui.dp(3), 0, 0); maxLines = 2
        }
        val button = ui.txt(action, 11.5f, palette.onCard, true).apply {
            gravity = Gravity.CENTER; background = ui.pressed(palette.card, palette.inset, TeTokens.R_KEY, palette.cardStroke)
            setPadding(ui.dp(10), 0, ui.dp(10), 0); isClickable = true
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ui.dp(48)).apply { marginStart = ui.dp(6) }
            setOnClickListener { onClick() }
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, ui.dp(5), 0, ui.dp(5))
            addView(TePixelIconView(this@TeSettingsActivity).apply { setIcon(icon, palette.onCard); layoutParams = LinearLayout.LayoutParams(ui.dp(20), ui.dp(20)).apply { marginEnd = ui.dp(9) } })
            addView(LinearLayout(this@TeSettingsActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(ui.txt(title, 13.5f, palette.onCard, true))
                addView(sub)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(button)
        }
        return Triple(row, sub, button)
    }

    private fun buildFontSection(): LinearLayout = moduleCard("settings-font", "06", palette.teal, "字体大小", "立即预览，返回对话后继续生效").apply {
        fontRow = LinearLayout(this@TeSettingsActivity).apply { orientation = LinearLayout.HORIZONTAL }
        addView(fontRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(48)).apply { topMargin = ui.dp(10) })
        renderFont()
    }

    private fun renderFont() {
        fontRow.removeAllViews()
        val selected = AppPreferences.font(this).id
        SettingsOptions.fonts.forEachIndexed { index, option ->
            val active = option.id == selected
            // Selected chips sit on the dark dock surface, so use the on-dock ink (cream), not
            // inkOnSignal which is dark on dark and made the selected label invisible.
            val chip = ui.txt(option.label, 12, if (active) palette.onDock else palette.onCardSoft, active).apply {
                gravity = Gravity.CENTER; isClickable = true; contentDescription = "字体 ${option.label}"
                background = ui.pressed(if (active) palette.dockStroke else palette.card, if (active) palette.dock else palette.inset, TeTokens.R_KEY, if (active) palette.dockStroke else palette.cardStroke)
                setOnClickListener {
                    AppPreferences.setFont(this@TeSettingsActivity, option)
                    renderFont()
                    FontScale.apply(root, option.scale)
                }
            }
            fontRow.addView(chip, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { if (index < SettingsOptions.fonts.lastIndex) marginEnd = ui.dp(6) })
        }
    }

    private fun toggleKiosk() {
        if (AppPreferences.kioskEnabled(this)) {
            requestKioskExit()
        } else {
            AppPreferences.setKioskEnabled(this, true)
            try {
                KioskController.enter(this)
            } catch (error: Throwable) {
                AppPreferences.setKioskEnabled(this, false)
                KioskController.exit(this)
                kioskSub.text = "开启失败：${error.message ?: "系统不允许锁定当前应用"}"
                kioskSub.setTextColor(palette.danger)
                return
            }
        }
        if (AppPreferences.kioskEnabled(this)) {
            VoiceResidentService.sync(this)
            scheduleKioskRefresh()
        }
    }

    private fun currentBootCount(): Int = try {
        Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, -1)
    } catch (_: Throwable) {
        -1
    }

    private fun resetPinGuard() {
        wrongPinAttempts = 0
        pinLockoutUntil = 0L
        pinLockoutUntilElapsed = 0L
        pinGuardBootCount = -1
        savePinGuard()
    }

    /**
     * Private guard state survives Activity/process restarts so force-stopping cannot reset the
     * cooldown. Within one boot the monotonic elapsed deadline is authoritative, so changing the
     * wall clock cannot shorten the lock; after a reboot any persisted lockout always costs one
     * full 30 s cooldown from the next check, independent of the wall clock (so moving the clock
     * forward before rebooting cannot bypass the lock).
     */
    private fun pinRemainingSeconds(): Int {
        val boot = currentBootCount()
        val sameBoot = pinGuardBootCount == boot
        val hasLock = pinLockoutUntil > 0L || pinLockoutUntilElapsed > 0L
        if (hasLock && (!sameBoot || pinLockoutUntilElapsed <= 0L)) {
            // First check after a reboot (or a legacy guard without a monotonic deadline): re-arm
            // exactly one full cooldown on this boot's monotonic clock and persist it, so the
            // countdown decreases normally and restarting the app within this boot cannot reset
            // it. The wall deadline is kept for diagnostics/audit only; same-boot decisions use
            // the elapsed deadline.
            pinLockoutUntil = System.currentTimeMillis() + KioskExitPolicy.LOCKOUT_SECONDS * 1000L
            pinLockoutUntilElapsed = SystemClock.elapsedRealtime() + KioskExitPolicy.LOCKOUT_SECONDS * 1000L
            pinGuardBootCount = boot
            savePinGuard()
        }
        return KioskExitPolicy.effectiveRemainingSeconds(
            lockoutUntilWallMs = pinLockoutUntil,
            wallNowMs = System.currentTimeMillis(),
            lockoutUntilElapsedMs = pinLockoutUntilElapsed,
            elapsedNowMs = SystemClock.elapsedRealtime(),
            sameBoot = pinGuardBootCount == boot,
        )
    }

    private fun loadPinGuard() {
        val prefs = getSharedPreferences("kiosk_guard", MODE_PRIVATE)
        wrongPinAttempts = prefs.getInt("wrong_attempts", 0).coerceAtLeast(0)
        pinLockoutUntil = prefs.getLong("lockout_until_wall", 0L)
        pinLockoutUntilElapsed = prefs.getLong("lockout_until_elapsed", 0L)
        pinGuardBootCount = prefs.getInt("boot_count", -1)
        if ((pinLockoutUntil > 0L || pinLockoutUntilElapsed > 0L) && pinRemainingSeconds() <= 0) {
            wrongPinAttempts = 0
            pinLockoutUntil = 0L
            pinLockoutUntilElapsed = 0L
            pinGuardBootCount = -1
            savePinGuard()
            audit("lockout_expired", "remaining_s=0 source=open")
        }
    }

    /** Append a non-sensitive Kiosk event to files/kiosk_audit.log (never includes a PIN). */
    private fun audit(event: String, detail: String = "") {
        KioskAuditLog.record(
            File(filesDir, KioskAuditLog.FILE_NAME),
            event,
            detail,
            bootCount = currentBootCount(),
            elapsedMs = SystemClock.elapsedRealtime(),
            chainFile = File(filesDir, KioskAuditLog.CHAIN_FILE),
            signer = AndroidKeyStoreAuditSigner,
        )
        if (::auditSub.isInitialized) renderAuditIntegrity()
    }

    private fun savePinGuard() {
        val editor = getSharedPreferences("kiosk_guard", MODE_PRIVATE).edit()
        if (wrongPinAttempts <= 0 && pinLockoutUntil <= 0L && pinLockoutUntilElapsed <= 0L) editor.clear()
        else editor.putInt("wrong_attempts", wrongPinAttempts)
            .putLong("lockout_until_wall", pinLockoutUntil)
            .putLong("lockout_until_elapsed", pinLockoutUntilElapsed)
            .putInt("boot_count", pinGuardBootCount)
        editor.commit()
    }

    /**
     * Leaving dedicated Kiosk mode is an operator action. Default deny: without a valid
     * kioskExitPin/hash in the private config the UI refuses to leave Kiosk. With a PIN, five
     * consecutive wrong entries trigger a 30-second cooldown persisted in private preferences,
     * so restarting the app does not reset the attempt count or cooldown.
     */
    private fun requestKioskExit() {
        val exitConfig = AppConfig.load(this)
        if (!KioskExitPolicy.hasPin(exitConfig)) {
            resetPinGuard()
            audit("exit_denied", "reason=no_pin")
            TeDialogs.alert(
                this,
                title = "无法退出 Kiosk",
                message = "尚未设置退出 PIN。请先由管理员在私有 config.json 配置 kioskExitPin（4–8 位数字），再返回设置退出 Kiosk。",
            )
            return
        }
        loadPinGuard()
        // R145: ShengTan-owned PIN dialog (paper card + app-styled secure field + inline error).
        val dialog = TeDialog(this, "退出 Kiosk", "请输入 4–8 位管理员 PIN 以解除单应用锁定。连续 5 次错误将锁定 30 秒。")
        val input = ui.input("", "输入退出 PIN", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD, password = true).apply {
            gravity = Gravity.CENTER
            textSize = 22f
            contentDescription = "退出 PIN"
        }
        dialog.setBody(input)
        var positive: TextView? = null
        var lockoutAnnounced = false
        val tick: Runnable = object : Runnable {
            override fun run() {
                val p = positive ?: return
                val remaining = pinRemainingSeconds()
                if (remaining > 0) {
                    p.isEnabled = false
                    p.text = "已锁定（${remaining}s）"
                    p.alpha = 0.55f
                    dialog.setError("尝试次数过多，请 ${remaining} 秒后再试")
                    if (!lockoutAnnounced) {
                        lockoutAnnounced = true
                        audit("lockout_active", "remaining_s=$remaining")
                        input.announceForAccessibility("尝试次数过多，已锁定 ${remaining} 秒，请稍后再试。")
                    }
                    handler.postDelayed(this, 1000)
                } else {
                    val wasLocked = lockoutAnnounced || p.text?.toString()?.startsWith("已锁定") == true
                    resetPinGuard()
                    p.isEnabled = true
                    p.text = "确认退出"
                    p.alpha = 1f
                    dialog.setError(null)
                    if (wasLocked) {
                        lockoutAnnounced = false
                        audit("lockout_expired", "remaining_s=0 source=tick")
                        input.announceForAccessibility("已解除锁定，可以重新输入 PIN。")
                    }
                }
            }
        }
        dialog.addAction("取消", primary = false) { dialog.dismiss() }
        positive = dialog.addAction("确认退出", primary = true) {
            if (pinRemainingSeconds() > 0) return@addAction
            val entered = input.text.toString().trim()
            if (KioskExitPolicy.verifyPin(exitConfig, entered)) {
                resetPinGuard()
                audit("exit_granted", "pin=matched")
                handler.removeCallbacks(tick)
                dialog.dismiss()
                performKioskExit()
            } else {
                wrongPinAttempts++
                val lockSeconds = KioskExitPolicy.lockoutSeconds(wrongPinAttempts)
                input.setText("")
                if (lockSeconds > 0) {
                    pinLockoutUntil = System.currentTimeMillis() + lockSeconds * 1000L
                    pinLockoutUntilElapsed = SystemClock.elapsedRealtime() + lockSeconds * 1000L
                    pinGuardBootCount = currentBootCount()
                    savePinGuard()
                    audit("lockout_start", "seconds=$lockSeconds attempts=$wrongPinAttempts")
                    tick.run()
                } else {
                    savePinGuard()
                    audit("pin_wrong", "attempts=$wrongPinAttempts remaining=${KioskExitPolicy.attemptsRemaining(wrongPinAttempts)}")
                    val message = "PIN 不正确，还可尝试 ${KioskExitPolicy.attemptsRemaining(wrongPinAttempts)} 次"
                    dialog.setError(message)
                    input.announceForAccessibility(message)
                }
            }
        }
        if (pinRemainingSeconds() > 0) tick.run()
        dialog.setOnDismissListener { handler.removeCallbacks(tick) }
        dialog.show()
    }

    private fun performKioskExit() {
        AppPreferences.setKioskEnabled(this, false)
        KioskController.exit(this)
        VoiceResidentService.sync(this)
        scheduleKioskRefresh()
    }

    private fun scheduleKioskRefresh() {
        handler.removeCallbacks(kioskRefresh)
        handler.post(kioskRefresh)
    }

    private fun renderKioskState() {
        if (!::kioskButton.isInitialized) return
        val enabled = AppPreferences.kioskEnabled(this)
        val active = KioskController.isActive(this)
        kioskSub.text = when {
            enabled && active -> "Kiosk 正在运行 · 单应用锁定"
            enabled && KioskController.isDeviceOwner(this) -> "正在启用系统级锁定"
            enabled -> "等待系统确认屏幕固定"
            BuildConfig.KIOSK_DEFAULT -> "已退出限制 · Home 仍为声谈"
            KioskController.isDeviceOwner(this) -> "设备管理员已授权 · 当前未开启"
            else -> "当前未开启 · 使用原生屏幕固定"
        }
        kioskSub.setTextColor(if (enabled) positiveTeal else palette.muted)
        kioskButton.text = if (enabled) "退出 Kiosk" else "开启 Kiosk"
        kioskButton.setTextColor(if (enabled) palette.danger else palette.onCard)
        renderAuditIntegrity()
    }

    /**
     * In-app integrity check: unkeyed hash chain plus (once the Keystore HMAC key exists) every
     * device MAC, verified in constant time. A root attacker who recomputes the SHA-256 chain/head
     * without the non-exportable Keystore key fails here; stripping the MAC metadata is rejected by
     * requireMac once the key exists.
     */
    private fun renderAuditIntegrity() {
        if (!::auditSub.isInitialized) return
        val result = KioskAuditLog.verify(
            File(filesDir, KioskAuditLog.FILE_NAME),
            File(filesDir, KioskAuditLog.CHAIN_FILE),
            signer = AndroidKeyStoreAuditSigner,
            requireMac = AndroidKeyStoreAuditSigner.hasKey(),
        )
        val auditText = KioskAuditAnchor.statusLine(
            result.ok, result.reason, result.chainedLines, result.macProtectedLines, result.macVerified, result.head,
        )
        // The short fingerprint on screen is for out-of-band recording; the full head + MAC start
        // sequence stay available to accessibility/exact comparison without exposing secrets.
        val auditDescription = KioskAuditAnchor.contentDescription(
            result.ok, result.reason, result.head, result.macFromSeq, result.chainedLines, result.macProtectedLines,
        )
        auditBaseText = auditText
        auditBaseDescription = auditDescription
        updateAuditReportLine()
        auditSub.setTextColor(if (result.ok) positiveTeal else palette.danger)
        // Machine-readable anchor for external custody/collection (MDM/adb pull/ticket). Best effort:
        // an unavailable external directory must never break the Settings screen.
        runCatching {
            val dir = getExternalFilesDir(null) ?: filesDir
            KioskAuditAnchor.writeExport(File(dir, KioskAuditAnchor.EXPORT_FILE_NAME), result, System.currentTimeMillis())
        }
    }

    /**
     * Rebuilds the audit row from the last chain verification plus the latest R133 report status
     * file. Called by [renderAuditIntegrity] and once per second while Settings is resumed, so a
     * background JobScheduler retry updating audit-anchor-report-status.json is visible without
     * leaving the page. Never includes token/PEM/URL/anchor body.
     */
    private fun updateAuditReportLine() {
        if (!::auditSub.isInitialized || auditBaseText.isEmpty()) return
        val reportLine = runCatching {
            AuditAnchorReportStatusStore.read(this)?.let { AuditAnchorReportStatus.describe(it) }
        }.getOrNull()
        auditSub.text = if (reportLine != null) "$auditBaseText\n$reportLine" else auditBaseText
        auditSub.contentDescription = if (reportLine != null) "$auditBaseDescription；$reportLine" else auditBaseDescription
    }

    private fun updateNetworkStatus() {
        if (!::networkSub.isInitialized) return
        val manager = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        @Suppress("DEPRECATION")
        val active = manager.activeNetworkInfo
        val connected = active?.isConnected == true
        networkSub.text = when {
            connected && active?.type == ConnectivityManager.TYPE_WIFI -> "WIFI 已连接 · 语音仍在本机离线处理"
            connected && active?.type == ConnectivityManager.TYPE_MOBILE -> "移动网络已连接 · 语音仍在本机离线处理"
            connected -> "网络已连接"
            else -> "当前未连接 · 离线语音仍可使用"
        }
        networkSub.setTextColor(if (connected) positiveTeal else palette.danger)
    }

    private fun openWifiSettings() {
        // R142: use the native in-app WiFi page instead of the stock Android 7 WiFi screen (which
        // is a separate Settings task with no visible back control on the F300 ROM and stranded
        // kiosk users). The page stays inside ShengTan and returns straight to the voice main screen.
        startActivity(Intent(this, TeWifiActivity::class.java))
    }

    private fun togglePreview() {
        if (previewBusy) { stopPreview("已停止试听。"); return }
        val ticket = ++previewGeneration
        previewBusy = true
        previewLabel.text = "停止试听"
        previewStatus.text = "正在准备 Matcha 离线播报…"
        previewStatus.setTextColor(palette.onPageSoft)
        ttsLed.start()
        previewPlayer.speak(
            previewTtsClient,
            "你好，我是声谈。This is Matcha natural offline speech.",
            { _ -> handler.post { finishPreview(ticket, "试听完成。中英混读由同一离线引擎生成。") } },
            { message -> handler.post { finishPreview(ticket, "试听失败：$message", true) } },
        )
    }

    private fun finishPreview(ticket: Int, message: String, failed: Boolean = false) {
        if (isDestroyed || ticket != previewGeneration) return
        ttsLed.idle()
        previewBusy = false
        previewLabel.text = "试听中英混读"
        previewStatus.text = message
        previewStatus.setTextColor(if (failed) palette.danger else palette.onPageSoft)
    }

    private fun stopPreview(message: String) {
        previewGeneration++
        previewPlayer.stop()
        if (::ttsLed.isInitialized) ttsLed.idle()
        previewBusy = false
        if (::previewLabel.isInitialized) previewLabel.text = "试听中英混读"
        if (::previewStatus.isInitialized) {
            previewStatus.text = message
            previewStatus.setTextColor(palette.onPageSoft)
        }
    }

    // ---------- software update (same AppUpdater/security flow as legacy settings) ----------
    private fun refreshUpdateInfo(statusLine: String, detailLine: String, error: Boolean = false) {
        updateStatusLine = statusLine; updateDetailLine = detailLine; updateError = error
        if (isDestroyed || !::updateSub.isInitialized) return
        updateSub.text = statusLine
        updateSub.setTextColor(if (error) palette.danger else palette.muted)
        if (detailLine.isBlank()) updateDetail.visibility = View.GONE else {
            updateDetail.text = detailLine
            updateDetail.setTextColor(if (error) palette.danger else palette.onPageSoft)
            updateDetail.visibility = View.VISIBLE
        }
    }

    private fun setUpdateButton(label: String) {
        updateButton.text = label
        updateButton.isEnabled = true
        updateButton.alpha = 1f
    }

    private val updateListener = object : AppUpdater.Listener {
        override fun onUpdateChecking() {
            if (isDestroyed) return
            updateState = UpdateUiState.CHECKING
            refreshUpdateInfo("正在检查更新…", "正在读取更新清单，请稍候。")
            setUpdateButton("取消检查")
        }

        override fun onUpdateLatest(versionName: String, versionCode: Int) {
            if (isDestroyed) return
            updateState = UpdateUiState.LATEST
            availableManifest = null
            refreshUpdateInfo("已是最新版本 v${BuildConfig.VERSION_NAME}", "当前构建 ${BuildConfig.VERSION_CODE} 已是更新源的最新版本（v$versionName / $versionCode）。")
            setUpdateButton("重新检查")
        }

        override fun onUpdateAvailable(manifest: UpdateManifest) {
            if (isDestroyed) return
            updateState = UpdateUiState.AVAILABLE
            availableManifest = manifest
            downloadedUpdate = null
            refreshUpdateInfo("发现新版本 v${manifest.versionName}", buildString {
                if (manifest.notes.isNotBlank()) append(manifest.notes).append('\n')
                append("版本代码 ${manifest.versionCode} · 安装包 ${megabytes(manifest.size)} MB\n点下方按钮下载并安装，本机数据会保留。")
            })
            setUpdateButton("下载并安装")
        }

        override fun onUpdateProgress(percent: Int?, downloadedBytes: Long, totalBytes: Long) {
            if (isDestroyed || updateState != UpdateUiState.DOWNLOADING) return
            val total = if (totalBytes > 0L) totalBytes else availableManifest?.size ?: 0L
            val detail = if (total > 0L) {
                val value = percent ?: ((downloadedBytes * 100L) / total).toInt().coerceIn(0, 100)
                "已下载 ${megabytes(downloadedBytes)} / ${megabytes(total)} MB（$value%）\n完成后自动校验完整性与版本。"
            } else "已下载 ${megabytes(downloadedBytes)} MB\n完成后自动校验完整性与版本。"
            refreshUpdateInfo("正在下载 v${availableManifest?.versionName.orEmpty()}…", detail)
            setUpdateButton("取消下载")
        }

        override fun onUpdateDownloaded(file: File) {
            if (isDestroyed) return
            updateState = UpdateUiState.READY
            downloadedUpdate = file
            refreshUpdateInfo("更新包已校验", "SHA-256 与版本校验通过；正在打开系统安装界面。安装后重新打开声谈，本机数据会保留。")
            setUpdateButton("再次打开安装")
            openSystemInstaller(file)
        }

        override fun onUpdateCheckFailed(message: String) {
            if (isDestroyed) return
            updateState = UpdateUiState.ERROR_CHECK
            refreshUpdateInfo("暂时无法检查更新", message, error = true)
            setUpdateButton("重新检查")
        }

        override fun onUpdateDownloadFailed(message: String) {
            if (isDestroyed) return
            updateState = UpdateUiState.ERROR_DOWNLOAD
            refreshUpdateInfo("更新下载未完成", message, error = true)
            // A failed download can mean the manifest/APK on the source changed, so offer a fresh
            // manifest check instead of retrying the same possibly-stale manifest forever.
            setUpdateButton("重新检查")
        }
    }

    private fun onUpdateButton() {
        if (silentInstallInProgress) return
        when (updateState) {
            UpdateUiState.CHECKING -> {
                appUpdater.cancel(); updateState = UpdateUiState.IDLE
                refreshUpdateInfo("已取消检查", "尚未获取新版本信息。"); setUpdateButton("检查更新")
            }
            UpdateUiState.DOWNLOADING -> {
                appUpdater.cancel(); updateState = UpdateUiState.AVAILABLE
                refreshUpdateInfo("已取消下载", "更新包尚未安装，可以重新下载。"); setUpdateButton("重新下载")
            }
            UpdateUiState.AVAILABLE -> {
                val manifest = availableManifest ?: return
                updateState = UpdateUiState.DOWNLOADING
                refreshUpdateInfo("正在下载 v${manifest.versionName}…", "正在连接更新源…")
                setUpdateButton("取消下载"); appUpdater.download()
            }
            UpdateUiState.READY -> {
                val file = downloadedUpdate
                if (file != null && file.isFile) openSystemInstaller(file) else startUpdateCheck()
            }
            else -> startUpdateCheck()
        }
    }

    private fun startUpdateCheck() {
        val latest = AppConfig.load(this)
        availableManifest = null; downloadedUpdate = null
        updateState = UpdateUiState.CHECKING
        refreshUpdateInfo("正在检查更新…", if (latest.updateUrl.isBlank()) "正在读取配置…" else "正在连接更新源：${latest.updateUrl}")
        setUpdateButton("取消检查")
        appUpdater.check(latest.updateUrl, BuildConfig.VERSION_CODE)
    }

    private fun openSystemInstaller(file: File) {
        val manifest = availableManifest
        if (manifest != null && DeviceOwnerInstaller.isDeviceOwner(this)) {
            // Clear any previous session result BEFORE committing: the receiver may deliver the
            // new result before start() returns, so clearing afterwards could erase it.
            UpdateInstallResultStore.clear(this)
            val start = DeviceOwnerInstaller.start(this, file, manifest.versionName, manifest.versionCode)
            if (start.started) {
                silentInstallInProgress = true
                silentInstallStartedWallMs = System.currentTimeMillis()
                UpdateInstallInFlightStore.save(this, silentInstallStartedWallMs, manifest.versionName, manifest.versionCode)
                silentInstallManifest = manifest
                refreshUpdateInfo(
                    UpdateInstallInFlight.TITLE_INSTALLING,
                    UpdateInstallInFlight.installingDetail(manifest.versionName, manifest.versionCode),
                )
                setUpdateButton(UpdateInstallInFlight.BUTTON_INSTALLING)
                updateButton.isEnabled = false
                updateButton.alpha = 0.5f
                handler.removeCallbacks(silentInstallPoll)
                handler.postDelayed(silentInstallPoll, 450)
                return
            }
            // The Device Owner path refused this package before creating a session (for example
            // a signer mismatch). Retrying the same file cannot succeed, and falling back to the
            // vendor-gated ACTION_VIEW installer would show a misleading "系统安装未完成 /
            // 厂商白名单" message. Surface the real reason and require a fresh manifest check.
            downloadedUpdate = null
            updateState = UpdateUiState.ERROR_CHECK
            refreshUpdateInfo(UpdateStartFailure.TITLE, UpdateStartFailure.detail(start.reason), error = true)
            setUpdateButton(UpdateStartFailure.BUTTON)
            return
        }
        launchSystemInstaller(file)
    }

    private fun launchSystemInstaller(file: File) {
        try {
            if (!file.isFile) throw IllegalStateException("更新包已不存在")
            KioskController.allowSystemInstaller(this)
            val uri = UpdateFileProvider.uri(packageName)
            val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, UpdateFileProvider.APK_MIME).apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                clipData = ClipData.newUri(contentResolver, "声谈更新包", uri)
            }
            awaitingInstallerReturn = true
            startActivity(intent)
        } catch (error: Exception) {
            awaitingInstallerReturn = false
            updateState = UpdateUiState.READY
            refreshUpdateInfo("更新包已就绪", "无法自动打开系统安装界面：${error.message ?: error.javaClass.simpleName}\n可点右侧按钮重试。", error = true)
            setUpdateButton("再次打开安装")
        }
    }

    private fun pollSilentInstall() {
        if (!silentInstallInProgress || isDestroyed) return
        val record = UpdateInstallResultStore.read(this)
        if (record != null) {
            // The in-activity poll has consumed this result; clear it so reopening Settings does
            // not replay the same notice via showPersistedInstallNoticeIfAny().
            UpdateInstallResultStore.clear(this)
            UpdateInstallInFlightStore.clear(this)
            when (UpdateInstallResult.phaseFor(record.statusCode)) {
                UpdateInstallPhase.SUCCEEDED -> {
                    silentInstallInProgress = false
                    val name = record.versionName.ifBlank { silentInstallManifest?.versionName.orEmpty() }
                    refreshUpdateInfo(
                        "安装成功，正在启动新版…",
                        "系统已安装 v$name（BUILD ${record.versionCode}）。若界面未自动切换，请重新打开声谈；本机数据会保留。",
                    )
                    setUpdateButton("正在启动…")
                    updateButton.isEnabled = false
                    updateButton.alpha = 0.5f
                    return
                }
                UpdateInstallPhase.PENDING_USER_ACTION -> {
                    silentInstallInProgress = false
                    val file = downloadedUpdate
                    if (file != null && file.isFile) {
                        refreshUpdateInfo("需要确认安装", "系统要求手动确认本次安装，正在打开系统安装界面…")
                        launchSystemInstaller(file)
                    } else {
                        showSilentInstallFailure("系统要求手动确认安装，但更新包已不存在，请重新检查更新。")
                    }
                    return
                }
                UpdateInstallPhase.FAILED -> {
                    silentInstallInProgress = false
                    showSilentInstallFailure(
                        UpdateInstallResult.describe(record.statusCode, record.message) +
                            "\n更新包仍保存在本机，可点右侧按钮重新尝试；若仍失败会回退到系统安装界面。",
                    )
                    return
                }
            }
        }
        if (UpdateInstallInFlight.isTimedOut(silentInstallStartedWallMs, System.currentTimeMillis())) {
            silentInstallInProgress = false
            UpdateInstallInFlightStore.clear(this)
            showSilentInstallFailure(UpdateInstallInFlight.DETAIL_TIMEOUT)
        }
    }

    private fun showSilentInstallFailure(message: String) {
        silentInstallInProgress = false
        updateState = UpdateUiState.READY
        refreshUpdateInfo("后台安装未完成", message, error = true)
        setUpdateButton("再次尝试")
    }

    private fun megabytes(bytes: Long): String = String.format(Locale.US, "%.1f", bytes / 1048576.0)

    override fun onPause() {
        handler.removeCallbacks(reportStatusRefresh)
        handler.removeCallbacks(contextBusyTicker)
        handler.removeCallbacks(approvalPoll)
        super.onPause()
    }

    override fun onDestroy() {
        previewGeneration++
        handler.removeCallbacks(approvalPoll)
        if (::ttsLed.isInitialized) ttsLed.release()
        appUpdater.release()
        previewPlayer.release()
        previewTtsClient.close()
        handler.removeCallbacksAndMessages(null)
        modelLoadTicket++
        sessionModelLoadTicket++
        approvalLoadTicket++
        teamLoadTicket++
        contextLoadTicket++
        permissionLoadTicket++
        dshExecutor.shutdownNow()
        super.onDestroy()
    }
}
