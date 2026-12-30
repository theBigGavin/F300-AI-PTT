package com.f300.aiptt

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.os.UserManager
import android.util.Log
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.FrameLayout
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * Official ShengTan launcher. It renders the native TE shell ([TeMainScreen]) and drives the
 * resident offline ASR/TTS services. Only a confirmed B-key draft leaves the device; voice never
 * auto-sends. Replies from a bound Agent are parsed as a2ui/1 and rendered as native surfaces.
 */
/** After two minutes the ticker switches from "processing" to an explicit still-working hint. */
private const val LONG_TURN_HINT_SECONDS = 120L

class MainActivity : Activity(), TeMainScreen.Listener {
    private lateinit var screen: TeMainScreen
    private lateinit var recordingOverlay: TeRecordingOverlay
    private lateinit var runtime: TeAgentRuntime
    private val a2uiStore = A2uiStore()
    private lateinit var store: ConversationStore
    private lateinit var sessionStore: AgentSessionStore
    private lateinit var config: AppConfig
    private val recorder = PttRecorder()
    private val player = SpeechPlayer()
    private val aiClient = OpenAiClient()
    private val officialClient = DshOfficialSessionClient()
    private val officialVoice = DshOfficialVoiceTurn(officialClient)
    // R196: desktop-originated official turns are shown only. This listener never calls speak().
    private val officialDisplayListener: (DshOfficialVisibleTurn) -> Unit = { turn ->
        handler.post {
            if (isDestroyed || isFinishing) return@post
            // Own official voice turn is already rendered optimistically and answered on screen.
            // Suppress the parallel observer copy while this app is recording/recognizing/sending.
            if (sending || recording || recognizing) return@post
            val role = if (turn.role == "assistant") "assistant" else "user"
            val official = DshOfficialVisibleTurn(turn.seq, turn.time, role, turn.text)
            store.append(ChatMessage(role, turn.text, if (turn.time > 0L) turn.time else System.currentTimeMillis()))
            if (role == "user") screen.addUserMessage(turn.text, official.time)
            else screen.addPlainAssistantReply(turn.text, official.time, "")
            notice = "已同步桌面新消息（仅展示，不自动朗读）"
            AgentLinkTracker.markOnline()
            setIdleStatus()
            render()
        }
    }
    /** R182: in-process instrumentation can route only its isolated test turns to a loopback server. */
    private var directAiForTest = false
    private val asrExecutor = VoiceThreads.single("f300-asr", Process.THREAD_PRIORITY_FOREGROUND)
    private val ttsExecutor = VoiceThreads.single("f300-tts-loader", Process.THREAD_PRIORITY_FOREGROUND)
    private val aiExecutor = VoiceThreads.single("f300-ai-network", Process.THREAD_PRIORITY_BACKGROUND)
    private val progressExecutor = VoiceThreads.single("f300-ai-progress", Process.THREAD_PRIORITY_BACKGROUND)
    private val goalExecutor = VoiceThreads.single("f300-goal", Process.THREAD_PRIORITY_BACKGROUND)
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var asrClient: AsrClient
    private lateinit var ttsClient: TtsClient

    private var engineReady = false
    private var asrReady = false
    private var ttsReady = false
    private var waitingForUserUnlock = false
    private var unlockReceiver: BroadcastReceiver? = null
    private var currentTheme: AppThemeMode? = null
    private var startupStartedAt = 0L
    private var recording = false
    private var recognizing = false
    private var sending = false
    /** R149: voice messages spoken while a reply is in flight; sent in order after the current turn. */
    private val pendingQueue = mutableListOf<String>()
    private var interjecting = false
    private var sendNoticeTarget = ""
    private var sendStartedAt = 0L
    private var activeTurnId = ""
    private var progressConfig: AppConfig? = null
    private var progressFetching = false
    private val progressTicker = object : Runnable {
        override fun run() {
            if (isDestroyed || !sending) return
            val turnId = activeTurnId
            val cfg = progressConfig
            if (turnId.isNotBlank() && cfg != null && !progressFetching) {
                progressFetching = true
                val ticket = requestTicket
                progressExecutor.execute {
                    val snapshot = aiClient.fetchProgress(cfg, turnId)
                    handler.post {
                        progressFetching = false
                        if (isDestroyed || ticket != requestTicket || !sending) return@post
                        if (snapshot != null) {
                            val seconds = ((SystemClock.elapsedRealtime() - sendStartedAt) / 1000L).coerceAtLeast(0L)
                            screen.updatePendingProgress(seconds, snapshot.lines())
                        }
                    }
                }
            }
            handler.postDelayed(this, 500L)
        }
    }
    private var goalState: GoalState? = null
    private var goalLive: Boolean = true
    private var goalBusy = false
    private var goalPolling = false
    private val goalTicker = object : Runnable {
        override fun run() {
            if (isDestroyed) return
            if (!goalBusy && !goalPolling && ::runtime.isInitialized && ::config.isInitialized) {
                val agent = runtime.current()
                if (agent != null) {
                    val sid = sessionStore.sessionId(agent.agentId)
                    if (sid.isNotBlank()) {
                        goalPolling = true
                        val cfg = config.copy(
                            baseUrl = agent.apiBaseUrl, apiKey = agent.apiToken,
                            model = agent.defaultModel.ifBlank { "dsh-a2ui" }, testMode = false, loadError = null,
                        )
                        goalExecutor.execute {
                            val resp = aiClient.fetchGoal(cfg, sid)
                            handler.post {
                                goalPolling = false
                                if (isDestroyed) return@post
                                if (resp.ok) {
                                    goalState = resp.goal
                                    goalLive = resp.live
                                    val g = goalState
                                    screen.setGoalState(goalState, goalLive, "", expanded = if (g == null || g.phase == "complete" || g.phase == "blocked") false else null)
                                }
                            }
                        }
                    }
                }
            }
            handler.postDelayed(this, 2500L)
        }
    }
    private val sendTicker = object : Runnable {
        override fun run() {
            if (isDestroyed || !sending) return
            val seconds = ((SystemClock.elapsedRealtime() - sendStartedAt) / 1000L).coerceAtLeast(0L)
            // Update the visible elapsed time without a full re-render and without TalkBack
            // announcing every tick; start/cancel/result transitions still announce.
            val status = if (seconds >= LONG_TURN_HINT_SECONDS) {
                "已发送给 $sendNoticeTarget，Agent 仍在处理…已等待 ${seconds} 秒（可继续等待，或按 B/点「取消发送」）"
            } else {
                "已发送给 $sendNoticeTarget，Agent 正在处理…已等待 ${seconds} 秒（可按 B 或点「取消发送」）"
            }
            screen.setNotice(status, announce = false)
            screen.updatePendingProgress(seconds)
            handler.postDelayed(this, 1000L)
        }
    }
    private var speaking = false
    private var lastSpeechText = ""
    private var lastPlaybackPlayedMs = 0L
    private var lastPlaybackTotalMs = 0L
    private var lastPlaybackLogSecond = -1L
    private lateinit var ttsLed: TtsLedController
    private var newChatConfirming = false
    private var confirmDialog: TeDialog? = null
    private var recordingStartedAt = 0L
    private var recordingSelection = ComposerSelection(0, 0)
    private var requestTicket = 0
    private var recognitionTicket = 0
    private var speechTicket = 0
    private var notice = ""
    private var lastActionAt = 0L
    private var lastPttKeyAt = 0L
    private val undoStack = mutableListOf<ComposerState>()
    /** Active auto-repeat while the physical A (delete) key is held; null when idle. */
    private var deleteRepeatRunnable: Runnable? = null
    private var deleteBurstUndoPushed = false
    private var deleteBurstStep = 0
    @Volatile private var activeCapture: CaptureSession? = null

    private class CaptureSession(
        val selection: ComposerSelection,
        val ticket: Int,
        val base: ComposerState,
    ) {
        @Volatile var capturing = false
        @Volatile var provisional = false
        var audioMs = 0L
        var lastPreviewedAudioMs = 0L
        var hasPreviewed = false
        var lastPartialDecodeAt = 0L
        var lastLiveText = ""
        var liveRevisions = 0
    }

    private val stopLongRecording = Runnable { if (recording) onPttUp() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val userUnlocked = getSystemService(UserManager::class.java).isUserUnlocked
        if (DirectBootSplash.shouldWaitForUnlock(BuildConfig.KIOSK_DEFAULT, userUnlocked)) {
            waitingForUserUnlock = true
            DirectBootSplash.show(this)
            unlockReceiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (intent.action == Intent.ACTION_USER_UNLOCKED &&
                        getSystemService(UserManager::class.java).isUserUnlocked
                    ) recreate()
                }
            }
            registerReceiver(unlockReceiver, IntentFilter(Intent.ACTION_USER_UNLOCKED))
            return
        }
        AppPreferences.provisionDedicatedKiosk(this)
        VoiceResidentService.mainActivityAlive = true
        VoiceResidentService.sync(this)
        store = ConversationStore(this)
        sessionStore = AgentSessionStore(this)
        config = AppConfig.load(this)
        AgentLinkTracker.syncConfig(config)
        runtime = TeAgentRuntime.shared(applicationContext)
        asrClient = AsrClient(applicationContext)
        ttsClient = TtsClient(applicationContext)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        startupStartedAt = SystemClock.elapsedRealtime()
        currentTheme = AppPreferences.theme(this)
        val palette = TePalettes.of(this)
        screen = TeMainScreen(this, this, a2uiStore, palette)
        ttsLed = TtsLedController(File(filesDir, TtsLedController.STATE_FILE), { AppPreferences.ttsLedReactive(this) })
        ttsLed.idle()
        player.onPlaybackProgress = { playedMs, totalMs, rms ->
            ttsLed.onProgress(rms)
            handler.post {
                if (!isDestroyed && speaking) {
                    lastPlaybackPlayedMs = playedMs
                    if (totalMs > lastPlaybackTotalMs) lastPlaybackTotalMs = totalMs
                    val second = playedMs / 1000L
                    if (second != lastPlaybackLogSecond) {
                        lastPlaybackLogSecond = second
                        Log.i("F300Playback", "playedMs=$playedMs totalMs=$totalMs rms=${String.format(Locale.US, "%.3f", rms)}")
                    }
                    screen.setPlayback(true, playedMs, lastPlaybackTotalMs, rms)
                }
            }
        }
        recordingOverlay = TeRecordingOverlay(this)
        val host = FrameLayout(this).apply {
            addView(screen.root, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            addView(recordingOverlay, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }
        setContentView(host)
        savedInstanceState?.let { state ->
            if (state.containsKey("te_draft")) {
                screen.restoreComposer(ComposerState(state.getString("te_draft").orEmpty(), state.getInt("te_draft_start", 0), state.getInt("te_draft_end", 0)))
            }
        }
        restoreConversation()
        runtime.current()?.let { VoiceResidentService.refreshOfficialSync(this) }
        setIdleStatus()
        updateAgentLabel()
        screen.refreshSystemStatus()
        render()

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            initializeVoiceEngine()
        } else {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_MICROPHONE)
        }
    }

    override fun onResume() {
        super.onResume()
        if (waitingForUserUnlock) return
        if (::config.isInitialized) {
            config = AppConfig.load(this)
            AgentLinkTracker.syncConfig(config)
        }
        if (::screen.isInitialized) {
            if (AppPreferences.theme(this) != currentTheme && !recording && !recognizing && !sending) {
                recreate()
                return
            }
        runtime = TeAgentRuntime.shared(applicationContext)
        DshOfficialInbox.register(officialDisplayListener)
        runtime.current()?.let { if (sessionStore.sessionId(it.agentId).isNotBlank()) VoiceResidentService.refreshOfficialSync(this) }
        updateAgentLabel()
            screen.refreshSystemStatus()
            screen.startClock()
            if (!speaking) ttsLed.idle()
            if (sessionStore.consumeConversationReload() && !sending) {
                // Workspace/Session screen loaded a DSH transcript or started a fresh session.
                if (speaking) stopSpeaking()
                screen.setSending(false)
                screen.clearComposer()
                undoStack.clear()
                pendingQueue.clear()
                refreshQueueUi()
                restoreConversation()
                notice = if (store.messages().isEmpty()) "已新建会话。" else "已切换会话，已载入 ${store.messages().size} 条历史记录。"
                setIdleStatus()
                render()
            } else if (engineReady && !recording && !recognizing && !sending && !speaking) {
                setIdleStatus()
                render()
            }
        }
        // Keep the off-device anchor current on every foreground/resume, even if Settings was not
        // opened since the last audit event (MDM/ops pull audit-anchor.json without root).
        exportAuditAnchor()
        if (AppPreferences.kioskEnabled(this)) KioskController.enter(this)
        // R144: keep the voice-first goal bar in sync with the live DSH goal.
        handler.removeCallbacks(goalTicker)
        handler.post(goalTicker)
    }

    /** Best-effort refresh of audit-anchor.json from the same verification used by Settings. */
    private fun exportAuditAnchor() {
        runCatching {
            val result = KioskAuditLog.verify(
                File(filesDir, KioskAuditLog.FILE_NAME),
                File(filesDir, KioskAuditLog.CHAIN_FILE),
                signer = AndroidKeyStoreAuditSigner,
                requireMac = AndroidKeyStoreAuditSigner.hasKey(),
            )
            val dir = getExternalFilesDir(null) ?: filesDir
            val exportedAt = System.currentTimeMillis()
            KioskAuditAnchor.writeExport(File(dir, KioskAuditAnchor.EXPORT_FILE_NAME), result, exportedAt)
            // Optional remote reporting to a management endpoint (HTTPS, or loopback HTTP for tests).
            // Best-effort on a short-lived daemon thread; never blocks the UI or the local export.
            val reportUrl = if (::config.isInitialized) config.auditAnchorUrl else ""
            val reportCaPem = if (::config.isInitialized) config.auditAnchorCaPem else ""
            if (AuditAnchorReporter.isActive(reportUrl, reportCaPem)) {
                val json = KioskAuditAnchor.exportJson(result, exportedAt)
                val reportToken = if (::config.isInitialized) config.auditAnchorToken else ""
                val appContext = applicationContext
                Thread({
                    // A fresh anchor supersedes any older pending one; attempt it now and, if it
                    // still fails, keep it in the durable outbox and let JobScheduler retry later.
                    val outcome = AuditAnchorReporter.postDetailed(reportUrl, json, reportToken, reportCaPem)
                    val attemptedAt = System.currentTimeMillis()
                    if (outcome.ok) {
                        AuditAnchorOutbox.clear(appContext)
                        AuditAnchorOutbox.cancelRetry(appContext)
                        AuditAnchorReportStatusStore.write(
                            appContext,
                            AuditAnchorReportStatus.fromOutcome(
                                outcome, exportedAt, attemptedAt, pendingRetained = false, retryAttempt = 0,
                            ),
                        )
                    } else {
                        val pendingSaved = AuditAnchorOutbox.save(appContext, json)
                        AuditAnchorOutbox.scheduleRetry(appContext)
                        AuditAnchorReportStatusStore.write(
                            appContext,
                            AuditAnchorReportStatus.fromOutcome(
                                outcome, exportedAt, attemptedAt, pendingRetained = pendingSaved, retryAttempt = 0,
                            ),
                        )
                    }
                }, "f300-audit-anchor-report").apply { isDaemon = true }.start()
            } else if (::config.isInitialized && config.loadError == null) {
                // Reporting explicitly disabled/removed in a valid config: drop any stale pending anchor.
                AuditAnchorOutbox.clear(applicationContext)
                AuditAnchorOutbox.cancelRetry(applicationContext)
                AuditAnchorReportStatusStore.clear(applicationContext)
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) stopDeleteKeyRepeat()
        if (hasFocus && ::config.isInitialized) KioskController.applySystemUi(this, AppPreferences.kioskEnabled(this))
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::screen.isInitialized) {
            val snapshot = screen.composerSnapshot()
            outState.putString("te_draft", snapshot.text)
            outState.putInt("te_draft_start", snapshot.selectionStart)
            outState.putInt("te_draft_end", snapshot.selectionEnd)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_MICROPHONE) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                initializeVoiceEngine()
            } else {
                showError("需要麦克风权限：请在系统设置中允许麦克风权限，然后重新打开声谈。")
            }
        }
    }

    private fun initializeVoiceEngine() {
        asrExecutor.execute {
            var loading = "中文识别"
            try {
                awaitService("ASR") { asrClient.status() }
                Log.i("F300Startup", "ASR ready in ${SystemClock.elapsedRealtime() - startupStartedAt} ms")
                // Voice input becomes usable as soon as ASR is ready; TTS may still be warming up
                // in parallel. The TTS badge shows WARM and its first reply waits for the service.
                handler.post {
                    if (isDestroyed) return@post
                    asrReady = true
                    setIdleStatus()
                    render()
                }
                loading = "离线播报"
                awaitService("TTS") { ttsClient.status() }
                Log.i("F300Startup", "TTS ready in ${SystemClock.elapsedRealtime() - startupStartedAt} ms")
                handler.post {
                    if (isDestroyed) return@post
                    Log.i("F300Startup", "ASR and TTS ready in ${SystemClock.elapsedRealtime() - startupStartedAt} ms")
                    ttsReady = true
                    engineReady = true
                    setIdleStatus()
                    render()
                    val preferences = getSharedPreferences("ui", MODE_PRIVATE)
                    if (!preferences.getBoolean("onboarding_seen", false)) {
                        preferences.edit().putBoolean("onboarding_seen", true).apply()
                        startActivity(Intent(this, TeKeyGuideActivity::class.java))
                    }
                }
            } catch (error: Throwable) {
                handler.post {
                    if (isDestroyed) return@post
                    engineReady = false
                    if (loading == "中文识别") asrReady = false else ttsReady = false
                    setIdleStatus()
                    showError("${loading}准备失败：${readableError(error)}")
                }
            }
        }
    }

    private fun awaitService(name: String, status: () -> String) {
        val deadline = SystemClock.elapsedRealtime() + 240_000
        while (true) {
            val value = status()
            if (value == "ready") return
            if (value.contains("失败")) throw IllegalStateException(value)
            if (SystemClock.elapsedRealtime() > deadline) throw IllegalStateException("$name 服务启动超时：$value")
            Thread.sleep(150)
        }
    }

    private fun updateAgentLabel() {
        if (!::screen.isInitialized || !::runtime.isInitialized) return
        val agent = runtime.current()
        when {
            agent != null -> screen.setCurrentAgent(agent.name, agent.agentId)
            config.testMode -> screen.setCurrentAgent("本机测试", "LOCAL-01")
            else -> screen.setCurrentAgent("未绑定 Agent", "—")
        }
    }

    // ---------- TeMainScreen.Listener ----------

    override fun onAgentClick() {
        if (recording || recognizing || sending || newChatConfirming) {
            notice = "录音、识别或发送过程中不能切换 Agent。"
            render()
            return
        }
        if (speaking) stopSpeaking()
        startActivity(Intent(this, TeAgentsActivity::class.java))
    }

    override fun onKeysClick() {
        if (recording || recognizing || sending || newChatConfirming) return
        if (speaking) stopSpeaking()
        startActivity(Intent(this, TeKeyGuideActivity::class.java))
    }

    override fun onSettingsClick() {
        if (recording || recognizing || sending || newChatConfirming) return
        if (speaking) stopSpeaking()
        startActivity(Intent(this, TeSettingsActivity::class.java))
    }

    override fun onReplay() {
        if (recording || recognizing || sending || newChatConfirming) return
        if (speaking) {
            stopSpeaking()
            notice = "已停止播报。"
            setIdleStatus()
            render()
            return
        }
        val reply = lastReplySpeech()
        if (reply.isBlank()) {
            showError("还没有可以重播的回答。")
            return
        }
        notice = ""
        speak(reply)
    }

    override fun onReplayText(text: String) {
        if (recording || recognizing || sending || newChatConfirming) return
        if (speaking) {
            stopSpeaking()
            notice = "已停止播报。"
            setIdleStatus()
            render()
            return
        }
        if (text.isBlank()) {
            showError("没有可以重播的内容。")
            return
        }
        notice = ""
        speak(text)
    }

    override fun onCancelSend() {
        cancelPendingSend()
    }

    override fun onNewChat() {
        if (recording || recognizing || sending || newChatConfirming) return
        if (store.messages().isEmpty() && screen.composerSnapshot().text.isBlank()) {
            notice = "当前已经是新对话。"
            render()
            return
        }
        if (speaking) stopSpeaking()
        newChatConfirming = true
        confirmDialog = TeDialogs.confirm(
            this,
            title = "开始新对话？",
            message = "现有对话记录与 A2UI 卡片会被清空，下方草稿也会一并放弃。语音模型不受影响。",
            positive = "确认新建",
            negative = "保留当前对话",
            onPositive = { confirmNewChat() },
            onDismiss = { if (newChatConfirming) cancelNewChat() },
        )
    }

    private fun confirmNewChat() {
        val dialog = confirmDialog
        confirmDialog = null
        newChatConfirming = false
        if (dialog != null && dialog.isShowing) dialog.dismiss()
        stopSpeaking()
        aiClient.cancel()
        requestTicket++
        handler.removeCallbacks(sendTicker)
        handler.removeCallbacks(progressTicker)
        activeTurnId = ""
        progressConfig = null
        progressFetching = false
        sending = false
        screen.setSending(false)
        if (::config.isInitialized && !config.testMode) AgentLinkTracker.markIdle()
        runtime.current()?.let { sessionStore.clearSession(it.agentId) }
        store.clear()
        a2uiStore.removeAll()
        screen.clearThread()
        screen.clearComposer()
        undoStack.clear()
        pendingQueue.clear()
        refreshQueueUi()
        notice = "已新建对话。"
        setIdleStatus()
        render()
    }

    private fun cancelNewChat() {
        val dialog = confirmDialog
        confirmDialog = null
        if (dialog != null && dialog.isShowing) dialog.dismiss()
        newChatConfirming = false
        setIdleStatus()
        render()
    }

    override fun onSurfaceAction(surfaceId: String, event: A2uiEvent) {
        when (event.name) {
            "replay_reply" -> {
                if (recording || recognizing || sending) return
                if (speaking) {
                    stopSpeaking()
                    notice = "已停止播报。"
                    setIdleStatus()
                    render()
                    return
                }
                val root = a2uiStore.surface(surfaceId)?.components?.get("root")
                val reply = if (root != null && root.optString("component") == "VoiceReply") a2uiStore.text(surfaceId, root) else ""
                val spoken = reply.ifBlank { lastReplySpeech() }
                if (spoken.isBlank()) showError("没有可以重播的内容。") else { notice = ""; speak(spoken) }
            }
            "insert_draft" -> {
                if (recording || recognizing || sending || newChatConfirming) return
                val root = a2uiStore.surface(surfaceId)?.components?.get("root") ?: return
                if (root.optString("component") != "DraftProposal") return
                val proposal = a2uiStore.text(surfaceId, root).trim()
                if (proposal.isEmpty()) return
                val before = screen.composerSnapshot()
                val mode = event.context["mode"]?.toString().orEmpty()
                val replacing = mode == "replace"
                val selectionCollapsed = before.selectionStart == before.selectionEnd
                val range = if (replacing) {
                    // A collapsed caret means the Agent button replaces the whole draft. The
                    // replacement still happens (button semantics unchanged), but it is always
                    // paired with an undo snapshot and an explicit notice below.
                    if (selectionCollapsed) ComposerSelection(0, before.text.length) else ComposerSelection(before.selectionStart, before.selectionEnd)
                } else {
                    ComposerSelection(before.text.length, before.text.length)
                }
                val changed = screen.applyRecognizedText(proposal, range)
                if (changed) {
                    // `before` was captured prior to the write, so the dock's undo entry restores
                    // the overwritten draft, its caret and its selection. Nothing here sends.
                    undoStack.add(before)
                    notice = when {
                        replacing && selectionCollapsed -> "已替换整段草稿（可撤销），尚未发送；核对后按 B 发送。"
                        replacing -> "已替换选中的草稿文字（可撤销），尚未发送；核对后按 B 发送。"
                        else -> "草稿建议已写入输入框（可撤销），尚未发送；核对后按 B 发送。"
                    }
                    setIdleStatus()
                    render()
                }
            }
            // Agent surfaces can only suggest drafts. Unknown events, including any send request, are ignored.
        }
    }

    // ---------- PTT / recognition ----------

    override fun onPttDown() {
        if (activeCapture != null || recording || recognizing || newChatConfirming || interjecting) return
        if (!asrReady) {
            notice = when {
                checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED -> "需要麦克风权限后才能录音。"
                !asrClient.isReady() -> "离线识别服务正在预热，请稍候再按住 PTT。"
                else -> "离线识别服务即将就绪，请稍候再按住 PTT。"
            }
            render()
            return
        }
        if (speaking) stopSpeaking()
        notice = ""
        val draft = screen.composerSnapshot()
        recordingSelection = ComposerSelection(draft.selectionStart, draft.selectionEnd)
        try { asrClient.reset() } catch (error: Throwable) { showError("离线识别服务不可用：${readableError(error)}"); return }
        val capture = CaptureSession(recordingSelection, ++recognitionTicket, draft)
        activeCapture = capture
        val started = recorder.start({ message ->
            handler.post { if (activeCapture === capture) failCapture(capture, message) }
        }, { samples, level ->
            handler.post {
                if (!isDestroyed && recording && activeCapture === capture) recordingOverlay.updateLevel(level)
            }
            if (isDestroyed || activeCapture !== capture) return@start
            asrExecutor.execute {
                try {
                    if (activeCapture !== capture || isDestroyed) return@execute
                    asrClient.append(samples)
                    capture.audioMs += samples.size * 1000L / PttRecorder.SAMPLE_RATE
                    val now = SystemClock.elapsedRealtime()
                    if (capture.capturing && AsrPreviewPacing.shouldStartPreview(
                            audioMs = capture.audioMs,
                            lastDecodedAudioMs = capture.lastPreviewedAudioMs,
                            sinceLastDecodeMs = now - capture.lastPartialDecodeAt,
                            hasPreviewed = capture.hasPreviewed,
                        )) {
                        val partialRequestedAt = SystemClock.elapsedRealtime()
                        val partial = asrClient.decode(false)
                        val completedAt = SystemClock.elapsedRealtime()
                        capture.lastPartialDecodeAt = completedAt
                        capture.lastPreviewedAudioMs = capture.audioMs
                        capture.hasPreviewed = true
                        Log.i("F300AsrPerf", "partial request t=${partialRequestedAt - recordingStartedAt}ms audioMs=${capture.audioMs} returned t=${completedAt - recordingStartedAt}ms rpcMs=${completedAt - partialRequestedAt}ms chars=${partial.length}")
                        if (partial.isNotBlank()) {
                            val liveText = partial.trim()
                            handler.post {
                                if (isDestroyed || activeCapture !== capture) return@post
                                if (!recording && !recognizing) return@post
                                val changed = liveText != capture.lastLiveText
                                if (changed) {
                                    capture.lastLiveText = liveText
                                    capture.liveRevisions++
                                }
                                recordingOverlay.updatePartialText(liveText)
                                if (recording && capture.capturing) {
                                    // Mirror every partial (including corrections) into the draft behind the
                                    // overlay, always re-applying from the pre-capture snapshot so a later,
                                    // shorter/corrected hypothesis replaces earlier provisional text.
                                    screen.restoreComposer(capture.base)
                                    screen.applyRecognizedText(liveText, capture.selection)
                                    capture.provisional = true
                                }
                                Log.i("F300AsrPerf", "partialUi t=${SystemClock.elapsedRealtime() - recordingStartedAt}ms chars=${liveText.length} changed=$changed revisions=${capture.liveRevisions} overlay=true draftMirror=${recording && capture.capturing}")
                            }
                        }
                    }
                } catch (error: Throwable) {
                    handler.post {
                        if (!isDestroyed && activeCapture === capture) failCapture(capture, "离线识别失败：${readableError(error)}")
                    }
                }
            }
        })
        if (!started) return
        capture.capturing = true
        recording = true
        recordingStartedAt = SystemClock.elapsedRealtime()
        recordingOverlay.showRecording()
        screen.setNotice("")
        setIdleStatus()
        handler.postDelayed(stopLongRecording, 60_000)
    }

    override fun onPttUp() {
        if (!recording) return
        val capture = activeCapture ?: return
        recording = false
        capture.capturing = false
        handler.removeCallbacks(stopLongRecording)
        val elapsed = SystemClock.elapsedRealtime() - recordingStartedAt
        Log.i("F300AsrPerf", "pttUp elapsedMs=$elapsed")
        val samples = recorder.stop()
        if (elapsed < 350 || samples.size < PttRecorder.SAMPLE_RATE / 3) {
            activeCapture = null
            recognitionTicket++
            recordingOverlay.hideRecording()
            if (capture.provisional) {
                capture.provisional = false
                screen.restoreComposer(capture.base)
            }
            notice = "录音太短，原草稿已保留。请按住 PTT 说话后再松开。"
            setIdleStatus()
            render()
            return
        }
        recognizing = true
        recordingOverlay.showFinalizing()
        setIdleStatus()
        asrExecutor.execute {
            try {
                if (activeCapture !== capture || isDestroyed) return@execute
                val finalRequestedAt = SystemClock.elapsedRealtime()
                val text = asrClient.decode(true)
                val finalReturnedAt = SystemClock.elapsedRealtime()
                Log.i("F300AsrPerf", "final rpc start=${finalRequestedAt - recordingStartedAt}ms return=${finalReturnedAt - recordingStartedAt}ms rpcMs=${finalReturnedAt - finalRequestedAt}ms chars=${text.length}")
                handler.post {
                    if (isDestroyed || capture.ticket != recognitionTicket || activeCapture !== capture) return@post
                    recognizing = false
                    activeCapture = null
                    recordingOverlay.hideRecording()
                    // Discard any provisional live draft and apply the final (punctuation-corrected)
                    // result exactly once from the pre-capture snapshot; only this final state enters undo.
                    capture.provisional = false
                    screen.restoreComposer(capture.base)
                val displayText = SpokenNumberFormatter.normalizeForDisplay(text)
                acceptRecognizedText(displayText, capture.selection)
                    Log.i("F300AsrPerf", "final uiApplied t=${SystemClock.elapsedRealtime() - recordingStartedAt}ms")
                }
            } catch (error: Throwable) {
                handler.post {
                    if (isDestroyed || capture.ticket != recognitionTicket || activeCapture !== capture) return@post
                    recognizing = false
                    activeCapture = null
                    recordingOverlay.hideRecording()
                    if (capture.provisional) {
                        capture.provisional = false
                        screen.restoreComposer(capture.base)
                    }
                    showError("离线识别失败：${readableError(error)}")
                }
            }
        }
    }

    override fun onDelete() {
        if (sending) {
            notice = "正在等待回复，暂时不能修改草稿；可按 B 或点「取消发送」，或等回复到达后继续编辑。"
            render()
            return
        }
        if (!acceptAction()) return
        val before = screen.composerSnapshot()
        if (screen.deleteBackward()) {
            undoStack.add(before)
            notice = DeleteRepeatPolicy.NOTICE_FIRST
            setIdleStatus()
            render()
        }
    }

    /**
     * Physical A key pressed: delete once immediately and, if the key stays held, keep deleting at
     * [DeleteRepeatPolicy.INTERVAL_MS] after [DeleteRepeatPolicy.INITIAL_DELAY_MS]. The whole hold is
     * one undo step. OS-generated repeat DOWN events are ignored because this timer owns the cadence.
     */
    private fun startDeleteKeyRepeat() {
        stopDeleteKeyRepeat()
        if (!DeleteRepeatPolicy.burstAllowed(recording, recognizing, sending, newChatConfirming)) {
            if (sending) {
                notice = "正在等待回复，暂时不能修改草稿；可按 B 或点「取消发送」，或等回复到达后继续编辑。"
                render()
            }
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (now - lastActionAt < 350) return
        lastActionAt = now
        deleteBurstUndoPushed = false
        deleteBurstStep = 0
        if (!performDeleteRepeatStep()) return
        val runnable = object : Runnable {
            override fun run() {
                if (deleteRepeatRunnable !== this) return
                if (isDestroyed || !DeleteRepeatPolicy.burstAllowed(recording, recognizing, sending, newChatConfirming)) {
                    deleteRepeatRunnable = null
                    return
                }
                if (performDeleteRepeatStep()) {
                    handler.postDelayed(this, DeleteRepeatPolicy.INTERVAL_MS)
                } else {
                    deleteRepeatRunnable = null
                }
            }
        }
        deleteRepeatRunnable = runnable
        handler.postDelayed(runnable, DeleteRepeatPolicy.INITIAL_DELAY_MS)
    }

    /** One delete step of an A-key press/hold; returns false when the draft cannot be deleted further. */
    private fun performDeleteRepeatStep(): Boolean {
        val before = screen.composerSnapshot()
        if (!screen.deleteBackward()) return false
        if (DeleteRepeatPolicy.shouldPushUndo(deleteBurstUndoPushed)) {
            undoStack.add(before)
            deleteBurstUndoPushed = true
        }
        deleteBurstStep++
        notice = DeleteRepeatPolicy.noticeAfter(deleteBurstStep)
        setIdleStatus()
        render()
        return true
    }

    /** Stops the A-key auto-repeat (key released, focus lost, paused or destroyed). */
    private fun stopDeleteKeyRepeat() {
        deleteRepeatRunnable?.let { handler.removeCallbacks(it) }
        deleteRepeatRunnable = null
    }

    override fun onSend() {
        if (sending) {
            val queued = screen.composerSnapshot().text.trim()
            if (queued.isNotBlank()) {
                enqueueDraft(queued)
                return
            }
            // R193: hardware/send key must never cancel an in-flight official or legacy turn.
            // Repeated key-up/bounce was previously interpreted as cancellation, making a
            // successfully submitted voice prompt look lost. Cancellation is explicit via the
            // app-drawn cancel control (onCancelSend).
            notice = "正在等待回复；发送键不会取消。如需取消，请点屏幕上的「取消发送」。"
            render()
            return
        }
        if (!acceptAction()) return
        sendConfirmedDraft()
    }

    /**
     * Undo remains the inverse of voice edits, A-delete and A2UI insert_draft writes. It is
     * reachable from the real "撤销上一步" capsule in the TE draft dock (and still directly for
     * on-device verification); each call restores the previous draft, caret and selection.
     */
    override fun onUndo() {
        if (!acceptAction() || undoStack.isEmpty()) return
        val previous = undoStack.removeAt(undoStack.lastIndex)
        screen.restoreComposer(previous)
        notice = "已撤销上一步，草稿仍未发送。"
        setIdleStatus()
        render()
    }

    /** Single recognition entry shared by the real microphone flow and on-device verification. */
    // Public (not internal) so the release-signed instrumentation APK, compiled against the
    // debug variant, resolves the same JVM names on a release target. These are in-process
    // hooks only; they are not exported through any Binder/Intent surface.
    fun composerSnapshot(): ComposerState = screen.composerSnapshot()

    fun selectDraft(start: Int, end: Int) {
        screen.restoreComposer(screen.composerSnapshot().copy(selectionStart = start, selectionEnd = end))
    }

    fun cancelSpeechForTest() {
        stopSpeaking()
    }

    /** R182: keep an instrumented slow-backend test independent from any bound desktop Agent. */
    fun useDirectAiForTest() {
        directAiForTest = true
    }

    fun isEngineReadyForTest(): Boolean = engineReady

    fun isSpeakingForTest(): Boolean = speaking

    fun isSendingForTest(): Boolean = sending

    fun speakForTest(text: String) { speak(text) }

    fun lastRequestedSpeechForTest(): String = lastSpeechText

    fun isRecordingOverlayShowingForTest(): Boolean = ::recordingOverlay.isInitialized && recordingOverlay.isShowing()

    fun acceptRecognizedText(
        text: String,
        selection: ComposerSelection = screen.composerSnapshot().let { ComposerSelection(it.selectionStart, it.selectionEnd) },
    ) {
        if (text.isBlank()) {
            notice = "没有听清有效内容，原草稿未改变。请靠近麦克风重试。"
        } else {
            val before = screen.composerSnapshot()
            if (screen.applyRecognizedText(text, selection)) {
                undoStack.add(before)
                notice = if (selection.isCollapsed) "已插入光标位置；核对后按 B 发送。" else "已替换选中文字；核对后按 B 发送。"
            }
        }
        setIdleStatus()
        render()
    }

    private fun failCapture(capture: CaptureSession, message: String) {
        capture.capturing = false
        if (capture.provisional) {
            capture.provisional = false
            screen.restoreComposer(capture.base)
        }
        activeCapture = null
        recognitionTicket++
        recording = false
        recognizing = false
        handler.removeCallbacks(stopLongRecording)
        try { recorder.stop() } catch (_: Throwable) {}
        recordingOverlay.hideRecording()
        showError(message)
    }

    private fun cancelActiveCapture() {
        val capture = activeCapture
        capture?.capturing = false
        if (capture != null && capture.provisional) {
            capture.provisional = false
            screen.restoreComposer(capture.base)
        }
        activeCapture = null
        if (capture != null) recognitionTicket++
        handler.removeCallbacks(stopLongRecording)
        if (recording) try { recorder.stop() } catch (_: Throwable) {}
        recording = false
        recognizing = false
        if (::recordingOverlay.isInitialized) recordingOverlay.hideRecording()
    }

    // ---------- sending / offline playback ----------

    /** B during an in-flight AI turn cancels it; the draft was not cleared yet and is preserved. */
    private fun cancelPendingSend() {
        if (!sending) return
        aiClient.cancel()
        requestTicket++
        handler.removeCallbacks(sendTicker)
        sending = false
        screen.setSending(false)
        screen.clearPendingReply()
        if (::config.isInitialized) AgentLinkTracker.markIdle()
        notice = if (pendingQueue.isEmpty()) "已取消等待；消息已保留在对话中。可重新口述或继续，Agent 可能已收到请求。"
        else "已取消等待；队列中还有 ${pendingQueue.size} 条，点「立即插话」可马上发送首条。"
        setIdleStatus()
        render()
    }

    /**
     * R147: commands are tap-driven. The goal icon in the agent row opens this ShengTan toast
     * menu (floating card); options are 暂停/继续/完成/清除/新建目标/刷新. No voice-first command
     * interception and no TTS for control confirmations — feedback is a ShengTan toast + icon state.
     */
    override fun onGoalMenu() {
        if (goalBusy) {
            TeToast.show(this, "正在处理上一个目标操作，请稍候…")
            return
        }
        if (sending || recording || recognizing || newChatConfirming || goalPolling) {
            TeToast.show(this, "当前正在对话，请稍候再打开目标菜单。")
            return
        }
        val state = goalState
        val live = goalLive
        val draft = screen.composerSnapshot().text.trim()
        val title = when {
            !live -> "目标 · 会话未实时运行"
            state == null -> "目标 · 未启动"
            else -> "目标 · ${state.phaseLabel} · 第 ${state.roundsStarted}/${state.maxGoalRounds} 轮"
        }
        val detail = when {
            !live -> "先进行一次语音对话，建立实时会话后才能控制目标。"
            state == null -> "启动后 DSH 会按轮次自动推进，最多 256 轮。"
            state.blockedReason.isNotBlank() -> "目标：${state.objective} · 阻塞：${state.blockedReason}"
            else -> "目标：${state.objective}"
        }
        val menu = TeMenu(this, title, detail)
        fun add(label: String, hint: String = "", primary: Boolean = false, destructive: Boolean = false, action: String) {
            menu.option(label, hint, primary, destructive) {
                menu.dismiss()
                runGoalControl(action)
            }
        }
        when {
            !live -> add("刷新目标状态", "重新读取 DSH 目标", primary = true, action = "status")
            state == null -> {
                val draftUsable = draft.length in 2..2000
                if (draftUsable) menu.option("以当前草稿启动目标", draft.take(48), primary = true) {
                    menu.dismiss()
                    runGoalControl("start", draft)
                }
                menu.option("新建目标…", "填写目标内容，最多 2000 字", primary = !draftUsable) {
                    menu.dismiss()
                    showGoalStartDialog(draft)
                }
                add("刷新目标状态", "重新读取 DSH 目标", action = "status")
            }
            state.phase == "active" -> {
                add("暂停目标", "暂停自动推进，保留当前进度", primary = true, action = "pause")
                add("完成目标", "标记目标已完成", action = "complete")
                add("清除目标", "移除目标（不可恢复）", destructive = true, action = "clear")
                add("刷新状态", "重新读取 DSH 目标", action = "status")
            }
            state.phase == "paused" -> {
                add("继续目标", "恢复自动推进", primary = true, action = "resume")
                add("完成目标", "标记目标已完成", action = "complete")
                add("清除目标", "移除目标（不可恢复）", destructive = true, action = "clear")
                add("刷新状态", "重新读取 DSH 目标", action = "status")
            }
            state.phase == "complete" || state.phase == "blocked" -> {
                menu.option("新建目标…", "当前目标已结束，可启动新目标", primary = true) {
                    menu.dismiss()
                    showGoalStartDialog("")
                }
                add("清除目标", "移除目标（不可恢复）", destructive = true, action = "clear")
                add("刷新状态", "重新读取 DSH 目标", action = "status")
            }
            else -> add("刷新目标状态", "重新读取 DSH 目标", primary = true, action = "status")
        }
        menu.option("关闭", "", primary = false, destructive = false) { menu.dismiss() }
        menu.show()
    }

    private fun showGoalStartDialog(prefill: String) {
        val initial = if (prefill.length in 2..2000) prefill else ""
        TeDialogs.input(
            activity = this,
            title = "新建目标",
            message = "目标会由 DSH 按轮次自动推进，最多 256 轮；完成后目标图标会恢复常态。",
            initial = initial,
            hint = "例如：解决生产就绪度问题",
            inputType = android.text.InputType.TYPE_CLASS_TEXT,
            positive = "启动目标",
            validate = { value ->
                val t = value.trim()
                when {
                    t.length < 2 -> "请填写目标内容（至少 2 个字）。"
                    t.length > 2000 -> "目标内容过长（最多 2000 字）。"
                    else -> null
                }
            },
            onPositive = { value -> runGoalControl("start", value.trim()) },
        )
    }

    /** R147: one menu row -> bridge goal action; feedback is a ShengTan toast, never TTS. */
    override fun onGoalAction(action: String) {
        runGoalControl(action)
    }

    override fun onGoalVoiceHint() {
        onGoalMenu()
    }

    private fun runGoalControl(action: String, objective: String = "") {
        if (goalBusy) { TeToast.show(this, "正在处理上一个目标操作，请稍候…"); return }
        if (sending || recording || recognizing || newChatConfirming) {
            TeToast.show(this, "当前正在对话，请稍候再操作目标。")
            return
        }
        val agent = runtime.current()
        if (agent == null) {
            TeToast.show(this, "尚未绑定 Agent，无法控制目标。")
            return
        }
        val sid = sessionStore.sessionId(agent.agentId)
        if (sid.isBlank()) {
            TeToast.show(this, "当前会话尚未建立，请先进行一次语音对话。", 3200L)
            return
        }
        val cfg = config.copy(
            baseUrl = agent.apiBaseUrl, apiKey = agent.apiToken,
            model = agent.defaultModel.ifBlank { "dsh-a2ui" }, testMode = false, loadError = null,
        )
        goalBusy = true
        notice = when (action) {
            "start" -> "正在启动目标…"
            "pause" -> "正在暂停目标…"
            "resume" -> "正在继续目标…"
            "complete" -> "正在完成目标…"
            "clear" -> "正在清除目标…"
            else -> "正在刷新目标状态…"
        }
        render()
        goalExecutor.execute {
            val resp = aiClient.controlGoal(cfg, sid, action, objective, 256)
            handler.post {
                goalBusy = false
                if (isDestroyed) return@post
                if (resp.ok) {
                    goalState = resp.goal
                    goalLive = resp.live
                    screen.setGoalState(goalState, goalLive)
                    notice = ""
                    TeToast.show(this, resp.message.ifBlank { "目标状态已更新。" }, 3200L)
                } else {
                    screen.setGoalState(goalState, goalLive)
                    notice = ""
                    TeToast.show(this, "目标操作失败：${resp.errorMessage.ifBlank { "请稍后重试。" }}", 3800L)
                }
                setIdleStatus()
                render()
            }
        }
    }

    /** R149: puts a spoken/edited draft into the per-session voice queue without cancelling the reply. */
    private fun enqueueDraft(text: String) {
        if (text.isBlank()) return
        if (pendingQueue.size >= 8) {
            TeToast.show(this, "队列最多 8 条，请等当前回复完成或点「立即插话」。", 3200L)
            return
        }
        pendingQueue.add(text.trim())
        screen.clearComposer()
        undoStack.clear()
        refreshQueueUi()
        notice = "已排队第 ${pendingQueue.size} 条；当前回复完成后自动发送。点「立即插话」可马上打断当前回复。"
        render()
        TeToast.show(this, "已排队 ${pendingQueue.size} 条：${text.trim().take(20)}", 2600L)
    }

    private fun refreshQueueUi() {
        if (::screen.isInitialized) screen.setQueue(pendingQueue.toList())
    }

    private fun dispatchNextQueued(delayMs: Long = 0L) {
        if (pendingQueue.isEmpty() || sending || recording || recognizing || interjecting || newChatConfirming || goalBusy) return
        val next = pendingQueue.removeAt(0)
        refreshQueueUi()
        val start = Runnable {
            if (pendingQueue.isNotEmpty() || next.isNotBlank()) {
                sendConfirmedDraft(queuedText = next)
            }
        }
        if (delayMs > 0L) handler.postDelayed(start, delayMs) else handler.post(start)
    }

    override fun onInterject() {
        if (interjecting) return
        if (!sending) {
            dispatchNextQueued()
            return
        }
        if (recording || recognizing) {
            TeToast.show(this, "正在识别你的语音，说完后再点「立即插话」。", 2800L)
            return
        }
        val draft = screen.composerSnapshot().text.trim()
        val next = when {
            draft.isNotBlank() -> {
                screen.clearComposer()
                undoStack.clear()
                draft
            }
            pendingQueue.isNotEmpty() -> pendingQueue.removeAt(0)
            else -> {
                TeToast.show(this, "先按住 PTT 说一句（或让队列里有消息），再点「立即插话」。", 3200L)
                return
            }
        }
        refreshQueueUi()
        interjecting = true
        aiClient.cancel()
        requestTicket++
        handler.removeCallbacks(sendTicker)
        handler.removeCallbacks(progressTicker)
        handler.removeCallbacks(progressTicker)
        activeTurnId = ""
        progressConfig = null
        progressFetching = false
        sending = false
        screen.setSending(false)
        screen.clearPendingReply()
        if (::config.isInitialized) AgentLinkTracker.markIdle()
        notice = "已打断上一轮；正在发送你的插话…"
        setIdleStatus()
        render()
        TeToast.show(this, "已打断上一轮，正在发送你的插话…", 2400L)
        handler.postDelayed({
            interjecting = false
            if (!isDestroyed) sendConfirmedDraft(queuedText = next)
        }, 420L)
    }

    override fun onQueueMenu() {
        if (pendingQueue.isEmpty()) return
        val menu = TeMenu(this, "语音队列 · ${pendingQueue.size} 条", pendingQueue.joinToString("；") { it.take(30) })
        menu.option("立即插话并发送首条", pendingQueue.first().take(36), primary = true) {
            menu.dismiss()
            onInterject()
        }
        menu.option("清空队列", "丢弃 ${pendingQueue.size} 条排队消息", destructive = true) {
            menu.dismiss()
            pendingQueue.clear()
            refreshQueueUi()
            TeToast.show(this, "已清空队列", 2200L)
        }
        menu.option("关闭", "", primary = false, destructive = false) { menu.dismiss() }
        menu.show()
    }

    private fun sendConfirmedDraft(queuedText: String? = null) {
        val fromQueue = queuedText != null
        val text = (queuedText ?: screen.composerSnapshot().text).trim()
        if (text.isBlank() || sending || recognizing || recording || newChatConfirming) return
        config = AppConfig.load(this)
        AgentLinkTracker.syncConfig(config)
        val agent = if (directAiForTest) null else runtime.current()
        if (agent == null && !config.isAiConfigured) {
            showError("尚未配置 AI 接口，也未绑定 Agent。草稿已保留；可先绑定 DSH Agent 或使用本机测试模式。")
            return
        }
        if (goalBusy) {
            notice = "正在处理目标控制，请稍候…"
            render()
            return
        }
        // R147: no voice-first command interception. Goal/command operations are tap-driven via
        // the toast menu opened from the goal icon; spoken text always goes to normal conversation.
        val history = store.messages()
        val ticket = ++requestTicket
        sending = true
        notice = ""
        if (agent == null && !config.testMode) AgentLinkTracker.markConnecting()
        else if (agent != null) AgentLinkTracker.markConnecting()
        val targetName = agent?.name?.takeIf { it.isNotBlank() } ?: if (config.testMode) "本机测试" else "AI 接口"
        sendNoticeTarget = targetName
        sendStartedAt = SystemClock.elapsedRealtime()
        val turnId = "turn-" + java.util.UUID.randomUUID().toString()
        var sessionWasReset = false
        activeTurnId = turnId
        progressConfig = agent?.let {
            config.copy(
                baseUrl = it.apiBaseUrl, apiKey = it.apiToken, model = it.defaultModel.ifBlank { "dsh-a2ui" },
                testMode = false, loadError = null,
            )
        }
        progressFetching = false
        handler.removeCallbacks(sendTicker)
        handler.removeCallbacks(progressTicker)
        notice = "已发送给 $targetName，Agent 正在处理…已等待 0 秒（可按 B 或点「取消发送」）"
        // Optimistic confirmation: the user message is accepted and shown in the conversation
        // immediately; only the Agent reply is awaited. The draft is cleared now (not after the
        // reply), so a slow Agent turn never leaves the confirmed message sitting in the composer.
        val sentAt = System.currentTimeMillis()
        store.append(ChatMessage("user", text, sentAt))
        screen.addUserMessage(text, sentAt)
        if (!fromQueue) {
            screen.clearComposer()
            undoStack.clear()
        }
        screen.showPendingReply("已发送，$targetName 正在处理…")
        screen.setSending(true)
        setIdleStatus()
        render()
        handler.postDelayed(sendTicker, 1000L)
        if (agent != null) handler.postDelayed(progressTicker, 600L)
        aiExecutor.execute {
            try {
                val reply = if (agent != null) {
                    val agentConfig = config.copy(
                        baseUrl = agent.apiBaseUrl, apiKey = agent.apiToken, model = agent.defaultModel.ifBlank { "dsh-a2ui" },
                        testMode = false, loadError = null,
                    )
                    val storedSession = sessionStore.sessionId(agent.agentId)
                    if (storedSession.isBlank()) {
                        throw java.io.IOException("尚未选择当前桌面会话。请先在「工作区与会话」中载入实时会话；官方客户端不会私建替代会话。")
                    }
                    // R191: agent-bound voice turns use DSH's official follow/prompt path.
                    val officialResult = officialVoice.execute(agentConfig, storedSession, text)
                    if (!officialResult.ok) throw java.io.IOException(officialResult.errorMessage)
                    officialResult.reply
                } else {
                    aiClient.chat(config, history, text)
                }
                val finalProgress = if (agent != null) aiClient.fetchProgress(progressConfig ?: config, turnId) else null
                val traceLines = finalProgress?.lines(12).orEmpty()
                handler.post {
                    if (isDestroyed || ticket != requestTicket) return@post
                    handler.removeCallbacks(sendTicker)
                    handler.removeCallbacks(progressTicker)
                    activeTurnId = ""
                    progressConfig = null
                    progressFetching = false
                    sending = false
                    screen.setSending(false)
                    screen.clearPendingReply()
                    if (agent == null && !config.testMode) AgentLinkTracker.markOnline() else AgentLinkTracker.markOnline()
                    val replyAt = System.currentTimeMillis()
                    val durationMs = (SystemClock.elapsedRealtime() - sendStartedAt).coerceAtLeast(0L)
                    val parsed = A2uiReplyParser.parse(reply)
                    val metaObj = org.json.JSONObject().put("durationMs", durationMs).put("a2ui", parsed.structured)
                    if (traceLines.isNotEmpty()) {
                        metaObj.put("trace", org.json.JSONArray().apply { traceLines.forEach { put(it) } })
                    }
                    val meta = metaObj.toString()
                    store.append(ChatMessage("assistant", reply, replyAt, meta))
                    if (parsed.structured) {
                        val surfaceIds = A2uiReplyParser.createdSurfaceIds(parsed)
                        if (A2uiReplyParser.apply(a2uiStore, parsed)) {
                            screen.setSurfaceTimes(surfaceIds, replyAt, meta)
                        } else {
                            screen.addPlainAssistantReply(parsed.plainText.ifBlank { parsed.speechText.ifBlank { reply } }, replyAt, meta)
                        }
                    } else {
                        screen.addPlainAssistantReply(parsed.plainText.ifBlank { reply }, replyAt, meta)
                    }
                    setIdleStatus()
                    render()
                    if (sessionWasReset) {
                        TeToast.show(this, "原会话无法继续，主机已新建会话；这条回复属于新会话。下一条语音将继续新会话。", 5200L)
                    }
                    val speech = if (parsed.structured) parsed.speechText else parsed.plainText
                    if (speech.isNotBlank()) speak(speech)
                    // R149: after a completed turn, automatically send the next queued voice message.
                    dispatchNextQueued(300L)
                }
            } catch (error: Throwable) {
                handler.post {
                    if (isDestroyed || ticket != requestTicket) return@post
                    handler.removeCallbacks(sendTicker)
                    handler.removeCallbacks(progressTicker)
                    activeTurnId = ""
                    progressConfig = null
                    progressFetching = false
                    sending = false
                    screen.setSending(false)
                    screen.clearPendingReply()
                    if (agent == null && !config.testMode) AgentLinkTracker.markFailed()
                    showError("未收到 Agent 回复（消息已保留在对话中）：${readableError(error)}")
                }
            }
        }
    }

    private fun lastReplySpeech(): String {
        val raw = store.lastReply()
        if (raw.isBlank()) return ""
        val parsed = A2uiReplyParser.parse(raw)
        return if (parsed.structured) parsed.speechText else parsed.plainText
    }

    private fun speak(text: String) {
        if (text.isBlank()) return
        if (speaking) {
            // A new reply arriving while the previous one is still playing replaces it instead of
            // being silently dropped. Bump the ticket first so the old completion callback is ignored.
            speechTicket++
            player.stop()
        }
        lastSpeechText = text
        speaking = true
        lastPlaybackPlayedMs = 0L
        lastPlaybackTotalMs = 0L
        lastPlaybackLogSecond = -1L
        ttsLed.start()
        screen.setSpeaking(true)
        screen.setPlayback(true, 0L, 0L, 0f)
        val ticket = ++speechTicket
        setIdleStatus()
        ttsExecutor.execute {
            if (isDestroyed || ticket != speechTicket) return@execute
            player.speak(
                ttsClient,
                text,
                {
                    handler.post speechDone@{
                        if (isDestroyed || ticket != speechTicket) return@speechDone
                        speaking = false
                        ttsLed.idle()
                        val total = lastPlaybackTotalMs
                        screen.setSpeaking(false)
                        screen.setPlayback(false, total, total, 0f)
                        setIdleStatus()
                        render()
                    }
                },
                { message ->
                    handler.post speechError@{
                        if (isDestroyed || ticket != speechTicket) return@speechError
                        speaking = false
                        ttsLed.idle()
                        screen.setSpeaking(false)
                        screen.setPlayback(false, lastPlaybackPlayedMs, lastPlaybackTotalMs, 0f)
                        showError("离线播报失败：$message")
                    }
                },
            )
        }
    }

    private fun stopSpeaking() {
        speechTicket++
        player.stop()
        speaking = false
        if (::ttsLed.isInitialized) ttsLed.idle()
        if (::screen.isInitialized) {
            screen.setSpeaking(false)
            screen.setPlayback(false, lastPlaybackPlayedMs, lastPlaybackTotalMs, 0f)
        }
        setIdleStatus()
    }

    private fun setIdleStatus() {
        if (!::screen.isInitialized) return
        val asr = when {
            recognizing -> "DECODE"
            recording -> "LISTEN"
            !asrReady -> "WARM"
            else -> "IDLE"
        }
        val tts = when {
            speaking -> "SPEAK"
            !ttsReady -> "WARM"
            else -> "IDLE"
        }
        screen.setServiceState(asr, tts)
        screen.refreshSystemStatus()
    }

    private fun render() {
        if (!::screen.isInitialized) return
        screen.setNotice(notice)
        notice = ""
        // Single sync point for the dock's undo entry: every undoStack mutation ends in render().
        screen.setUndoAvailable(undoStack.isNotEmpty())
        screen.renderSurfaces()
        FontScale.apply(screen.root, AppPreferences.font(this).scale)
    }

    private fun restoreConversation() {
        screen.clearThread()
        a2uiStore.removeAll()
        for (message in store.messages()) {
            if (message.role == "user") {
                screen.addUserMessage(message.content, message.time)
            } else {
                val parsed = A2uiReplyParser.parse(message.content)
                if (parsed.structured && A2uiReplyParser.apply(a2uiStore, parsed)) {
                    screen.setSurfaceTimes(A2uiReplyParser.createdSurfaceIds(parsed), message.time, message.meta)
                    screen.renderSurfaces()
                } else {
                    screen.addPlainAssistantReply(parsed.plainText.ifBlank { message.content }, message.time, message.meta)
                }
            }
        }
        screen.renderSurfaces()
    }

    private fun showError(message: String) {
        notice = message.take(260)
        setIdleStatus()
        render()
    }

    private fun readableError(error: Throwable): String = (error.message ?: error.javaClass.simpleName).take(220)

    private fun acceptAction(): Boolean {
        if (recording || recognizing || sending || newChatConfirming) return false
        val now = SystemClock.elapsedRealtime()
        if (now - lastActionAt < 350) return false
        lastActionAt = now
        return true
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!::config.isInitialized) return super.dispatchKeyEvent(event)
        Log.i(
            "F300Keys",
            "action=${event.action} key=${event.keyCode} scan=${event.scanCode} " +
                "device=${event.deviceId} configuredPtt=${config.pttKey} recording=$recording",
        )
        when (event.keyCode) {
            config.pttKey -> {
                lastPttKeyAt = SystemClock.elapsedRealtime()
                when (event.action) {
                    KeyEvent.ACTION_DOWN -> if (event.repeatCount == 0) onPttDown()
                    KeyEvent.ACTION_UP -> onPttUp()
                }
                return true
            }
            config.confirmKey -> {
                when (event.action) {
                    KeyEvent.ACTION_DOWN -> if (event.repeatCount == 0) startDeleteKeyRepeat()
                    KeyEvent.ACTION_UP -> stopDeleteKeyRepeat()
                }
                return true
            }
            config.editKey -> {
                if (event.action == KeyEvent.ACTION_UP) onSend()
                return true
            }
            KeyEvent.KEYCODE_BACK -> {
                if (AppPreferences.kioskEnabled(this)) {
                    if (event.action == KeyEvent.ACTION_UP) {
                        notice = "Kiosk 正在运行；可从右上角设置进入并退出。"
                        render()
                    }
                    return true
                }
                val recentVirtualPttFallback = event.deviceId < 0 &&
                    SystemClock.elapsedRealtime() - lastPttKeyAt < 1500
                if (recording || activeCapture != null || recentVirtualPttFallback) {
                    Log.w("F300Keys", "Consumed BACK during PTT capture window")
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onPause() {
        stopDeleteKeyRepeat()
        handler.removeCallbacks(goalTicker)
        if (::screen.isInitialized) screen.stopClock()
        if (!waitingForUserUnlock && ::recordingOverlay.isInitialized) cancelActiveCapture()
        super.onPause()
    }

    override fun onDestroy() {
        DshOfficialInbox.unregister(officialDisplayListener)
        stopDeleteKeyRepeat()
        unlockReceiver?.let { unregisterReceiver(it) }
        unlockReceiver = null
        if (waitingForUserUnlock) {
            if (::ttsLed.isInitialized) ttsLed.release()
            player.release()
            handler.removeCallbacksAndMessages(null)
            ttsExecutor.shutdownNow()
            asrExecutor.shutdownNow()
            aiExecutor.shutdownNow()
            progressExecutor.shutdownNow()
            goalExecutor.shutdownNow()
            super.onDestroy()
            return
        }
        VoiceResidentService.mainActivityAlive = false
        if (isTaskRoot && !isChangingConfigurations && AppPreferences.kioskEnabled(this)) VoiceResidentService.recover(this)
        cancelActiveCapture()
        requestTicket++
        recognitionTicket++
        speechTicket++
        aiClient.cancel()
        officialVoice.cancel()
        if (::ttsLed.isInitialized) ttsLed.release()
        player.release()
        handler.removeCallbacksAndMessages(null)
        ttsExecutor.shutdownNow()
        if (::ttsClient.isInitialized) ttsClient.close()
        if (::asrClient.isInitialized) asrClient.close()
        asrExecutor.shutdown()
        aiExecutor.shutdownNow()
        progressExecutor.shutdownNow()
        goalExecutor.shutdownNow()
        super.onDestroy()
    }

    companion object { private const val REQUEST_MICROPHONE = 41 }
}
