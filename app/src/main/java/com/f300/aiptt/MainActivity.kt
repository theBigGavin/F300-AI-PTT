package com.f300.aiptt

import android.Manifest
import android.app.Activity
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
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.atomic.AtomicLong

class MainActivity : Activity(), VoiceUi.Listener {
    private lateinit var ui: VoiceUi
    private lateinit var store: ConversationStore
    private lateinit var config: AppConfig
    private val recorder = PttRecorder()
    private val player = SpeechPlayer()
    private val aiClient = OpenAiClient()
    private val asrExecutor = VoiceThreads.single("f300-asr", Process.THREAD_PRIORITY_FOREGROUND)
    private val ttsExecutor = VoiceThreads.single("f300-tts-loader", Process.THREAD_PRIORITY_FOREGROUND)
    private val aiExecutor = VoiceThreads.single("f300-ai-network", Process.THREAD_PRIORITY_BACKGROUND)
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var asrClient: AsrClient
    private lateinit var ttsClient: TtsClient

    private var engineReady = false
    private var waitingForUserUnlock = false
    private var unlockReceiver: BroadcastReceiver? = null
    private var currentTheme: AppThemeMode? = null
    private var startupStartedAt = 0L
    private var recording = false
    private var recognizing = false
    private var sending = false
    private var speaking = false
    private var newChatConfirming = false
    private var recordingStartedAt = 0L
    private var recordingSelection = ComposerSelection(0, 0)
    private var requestTicket = 0
    private var recognitionTicket = 0
    private var speechTicket = 0
    private var notice = ""
    private var lastActionAt = 0L
    private var lastPttKeyAt = 0L
    private val undoStack = mutableListOf<ComposerState>()
    @Volatile private var activeCapture: CaptureSession? = null

    private class CaptureSession(
        val selection: ComposerSelection,
        val ticket: Int,
    ) {
        @Volatile var capturing = false
        val lastPartialDecodeAt = AtomicLong(0L)
        val lastPartialDecodeMs = AtomicLong(0L)
    }

    private val stopLongRecording = Runnable {
        if (recording) onPttUp()
    }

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
        config = AppConfig.load(this)
        AgentLinkTracker.syncConfig(config)
        asrClient = AsrClient(applicationContext)
        ttsClient = TtsClient(applicationContext)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        startupStartedAt = SystemClock.elapsedRealtime()
        currentTheme = AppPreferences.theme(this)
        ui = VoiceUi(this, this) { networkConnected -> AgentLinkTracker.resolve(config, networkConnected) }
        setContentView(ui.view)
        // Engines are independent boot-time services. The client UI never blocks on model loading.
        ui.hideStartup()
        setIdleStatus()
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
        if (::config.isInitialized) config = AppConfig.load(this)
        if (::config.isInitialized) AgentLinkTracker.syncConfig(config)
        val selectedTheme = AppPreferences.theme(this)
        if (::ui.isInitialized && selectedTheme != currentTheme) {
            val draft = ui.composerSnapshot()
            // Rebuild only native views. The ASR/TTS engines and all conversation state stay alive.
            ui = VoiceUi(this, this) { networkConnected -> AgentLinkTracker.resolve(config, networkConnected) }
            currentTheme = selectedTheme
            setContentView(ui.view)
            ui.hideStartup()
            ui.restoreComposer(draft)
        }
        if (::ui.isInitialized) ui.applyFontScale()
        if (engineReady && !recording && !recognizing && !sending && !speaking) {
            setIdleStatus()
            render()
        }
        if (AppPreferences.kioskEnabled(this)) KioskController.enter(this)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && ::config.isInitialized) {
            KioskController.applySystemUi(this, AppPreferences.kioskEnabled(this))
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_MICROPHONE) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                initializeVoiceEngine()
            } else {
                ui.showStartupError("需要麦克风权限", "请在系统设置中允许麦克风权限，然后重新打开应用。")
                ui.setStatus("需要麦克风权限", "允许后才能使用离线语音识别", "error")
            }
        }
    }

    private fun initializeVoiceEngine() {
        asrExecutor.execute {
            var loading = "中文识别"
            try {
                awaitService("ASR") { asrClient.status() }
                Log.i("F300Startup", "ASR ready in ${SystemClock.elapsedRealtime() - startupStartedAt} ms")
                loading = "离线播报"
                awaitService("TTS") { ttsClient.status() }
                Log.i("F300Startup", "TTS ready in ${SystemClock.elapsedRealtime() - startupStartedAt} ms")
                handler.post {
                    if (isDestroyed) return@post
                    Log.i("F300Startup", "ASR and TTS ready in ${SystemClock.elapsedRealtime() - startupStartedAt} ms")
                    engineReady = true
                    setIdleStatus()
                    render()
                    if (!getSharedPreferences("ui", MODE_PRIVATE).getBoolean("onboarding_seen", false)) {
                        ui.showKeyGuide()
                    }
                }
            } catch (error: Throwable) {
                handler.post {
                    if (isDestroyed) return@post
                    engineReady = false
                    ui.setStatus("离线语音准备失败", readableError(error), "error")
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

    override fun onPttDown() {
        if (ui.isKeyGuideVisible() || activeCapture != null || recording || recognizing || sending || newChatConfirming) return
        if (!engineReady) {
            notice = when {
                checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED -> "需要麦克风权限后才能录音。"
                !asrClient.isReady() -> "离线识别服务正在预热，请稍候再按住 PTT。"
                else -> "离线播报服务正在预热，请稍候再试。"
            }
            render()
            return
        }
        if (speaking) stopSpeaking()
        notice = ""
        recordingSelection = ui.composerSnapshot().let {
            ComposerSelection(it.selectionStart, it.selectionEnd)
        }
        try { asrClient.reset() } catch (error: Throwable) { showError("离线识别服务不可用：${readableError(error)}"); return }
        val capture = CaptureSession(recordingSelection, ++recognitionTicket)
        activeCapture = capture
        val started = recorder.start({ message ->
            handler.post {
                if (activeCapture === capture) failCapture(capture, message)
            }
        }, { samples, level ->
            handler.post {
                if (!isDestroyed && recording && activeCapture === capture) ui.updateRecordingLevel(level)
            }
            if (isDestroyed || activeCapture !== capture) return@start
            asrExecutor.execute {
                try {
                    // Stop only disables previews. Queued chunks still append before the final decode.
                    if (activeCapture !== capture || isDestroyed) return@execute
                    asrClient.append(samples)
                    val now = SystemClock.elapsedRealtime()
                    if (capture.capturing && now - capture.lastPartialDecodeAt.get() >= AsrPreviewPacing.nextIdleMs(capture.lastPartialDecodeMs.get())) {
                        val partial = asrClient.decode(false)
                        // Throttle after completion, not before decoding. Otherwise a slow decode
                        // immediately triggers another full-audio decode from the queued chunks.
                        val completedAt = SystemClock.elapsedRealtime()
                        capture.lastPartialDecodeMs.set(completedAt - now)
                        capture.lastPartialDecodeAt.set(completedAt)
                        handler.post {
                            if (!isDestroyed && recording && capture.capturing && activeCapture === capture) {
                                ui.updatePartialText(partial)
                            }
                        }
                    }
                } catch (error: Throwable) {
                    handler.post {
                        if (!isDestroyed && activeCapture === capture) {
                            failCapture(capture, "离线识别失败：${readableError(error)}")
                        }
                    }
                }
            }
        })
        if (!started) return
        capture.capturing = true
        recording = true
        recordingStartedAt = SystemClock.elapsedRealtime()
        ui.setRecording(true)
        ui.showRecordingOverlay()
        val detail = when {
            ui.composerSnapshot().text.isBlank() -> "松开后识别到草稿框"
            recordingSelection.isCollapsed -> "识别后插入光标位置"
            else -> "识别后替换选中的文字"
        }
        ui.setStatus("正在聆听", detail, "normal", true)
        handler.postDelayed(stopLongRecording, 60_000)
    }

    override fun onPttUp() {
        if (!recording) return
        val capture = activeCapture ?: return
        recording = false
        capture.capturing = false
        handler.removeCallbacks(stopLongRecording)
        val elapsed = SystemClock.elapsedRealtime() - recordingStartedAt
        val samples = recorder.stop()
        ui.setRecording(false)
        if (elapsed < 350 || samples.size < PttRecorder.SAMPLE_RATE / 3) {
            activeCapture = null
            recognitionTicket++
            ui.hideRecordingOverlay()
            notice = "录音太短，原草稿已保留。请按住说话后再松开。"
            setIdleStatus()
            render()
            return
        }
        recognizing = true
        ui.showFinalizing()
        ui.setStatus("正在本机识别", "语音不会上传到网络", "normal", true)
        ui.setBusy(recognizing = true, sending = sending, speaking = speaking)
        asrExecutor.execute {
            try {
                if (activeCapture !== capture || isDestroyed) return@execute
                // This runs after every queued append, so the audio tail is included exactly once.
                val text = asrClient.decode(true)
                handler.post {
                    if (isDestroyed || capture.ticket != recognitionTicket || activeCapture !== capture) return@post
                    recognizing = false
                    activeCapture = null
                    ui.hideRecordingOverlay()
                    acceptRecognizedText(text, capture.selection)
                }
            } catch (error: Throwable) {
                handler.post {
                    if (isDestroyed || capture.ticket != recognitionTicket || activeCapture !== capture) return@post
                    recognizing = false
                    activeCapture = null
                    ui.hideRecordingOverlay()
                    showError("离线识别失败：${readableError(error)}")
                }
            }
        }
    }

    override fun onDelete() {
        if (!acceptAction()) return
        val before = ui.composerSnapshot()
        if (ui.deleteBackward()) {
            undoStack.add(before)
            notice = "已删除；如误删，可点“撤销”恢复。"
            setIdleStatus()
            render()
        }
    }

    override fun onSend() {
        if (!acceptAction()) return
        sendConfirmedDraft()
    }

    override fun onUndo() {
        if (!acceptAction() || undoStack.isEmpty()) return
        val previous = undoStack.removeAt(undoStack.lastIndex)
        ui.restoreComposer(previous)
        notice = "已撤销上一步，草稿仍未发送。"
        setIdleStatus()
        render()
    }

    override fun onReplayLast() {
        val reply = store.lastReply()
        if (reply.isBlank()) {
            showError("还没有可以重播的回答。")
            return
        }
        speak(reply)
    }

    override fun onNewChat() {
        if (recording || recognizing || sending || newChatConfirming) return
        if (store.messages().isEmpty() && ui.composerSnapshot().text.isBlank()) {
            notice = "当前已经是新对话。"
            render()
            return
        }
        newChatConfirming = true
        ui.setStatus("等待确认", "确认前不会删除任何记录", "warning")
        ui.showNewChatConfirmation()
    }

    override fun onConfirmNewChat() {
        newChatConfirming = false
        stopSpeaking()
        aiClient.cancel()
        requestTicket++
        sending = false
        if (::config.isInitialized && !config.testMode) AgentLinkTracker.markIdle()
        store.clear()
        ui.clearComposer()
        undoStack.clear()
        notice = "已新建对话。"
        setIdleStatus()
        render()
    }

    override fun onCancelNewChat() {
        newChatConfirming = false
        setIdleStatus()
        render()
    }

    override fun onCancelSending() {
        cancelSending(true)
    }

    override fun onStopSpeaking() {
        stopSpeaking()
        setIdleStatus()
        render()
    }

    override fun onShowKeyGuide() {
        if (!recording && !recognizing) ui.showKeyGuide()
    }

    override fun onDismissKeyGuide() {
        getSharedPreferences("ui", MODE_PRIVATE).edit().putBoolean("onboarding_seen", true).apply()
        ui.hideKeyGuide()
        setIdleStatus()
        render()
    }

    override fun onShowSettings() {
        if (recording || recognizing || sending || newChatConfirming || ui.isKeyGuideVisible()) return
        stopSpeaking()
        startActivity(Intent(this, SettingsActivity::class.java))
    }

    private fun sendConfirmedDraft() {
        val text = ui.composerSnapshot().text.trim()
        if (text.isBlank() || sending || recognizing || recording || newChatConfirming) return
        config = AppConfig.load(this)
        AgentLinkTracker.syncConfig(config)
        if (!config.isAiConfigured) {
            showError("尚未配置 AI 接口。草稿已保留；可先使用本机测试模式验证完整流程。")
            return
        }
        val history = store.messages()
        val ticket = ++requestTicket
        sending = true
        if (!config.testMode) AgentLinkTracker.markConnecting()
        ui.setStatus("正在等待 AI", "仅发送草稿文字，语音不上传", "normal", true)
        ui.setBusy(recognizing = false, sending = true, speaking = speaking)
        render()
        aiExecutor.execute {
            try {
                val reply = aiClient.chat(config, history, text)
                handler.post {
                    if (isDestroyed || ticket != requestTicket) return@post
                    sending = false
                    if (!config.testMode) AgentLinkTracker.markOnline()
                    store.append(ChatMessage("user", text))
                    store.append(ChatMessage("assistant", reply))
                    ui.clearComposer()
                    undoStack.clear()
                    setIdleStatus()
                    render()
                    speak(reply)
                }
            } catch (error: Throwable) {
                handler.post {
                    if (isDestroyed || ticket != requestTicket) return@post
                    sending = false
                    if (!config.testMode) AgentLinkTracker.markFailed()
                    showError("AI 请求失败，草稿已保留：${readableError(error)}")
                }
            }
        }
    }

    private fun cancelSending(showMessage: Boolean) {
        aiClient.cancel()
        requestTicket++
        sending = false
        if (::config.isInitialized && !config.testMode) AgentLinkTracker.markIdle()
        if (showMessage) notice = "已取消等待，草稿完整保留，没有重复发送。"
        setIdleStatus()
        render()
    }

    private fun speak(text: String) {
        if (text.isBlank() || speaking) return
        speaking = true
        val ticket = ++speechTicket
        ui.setStatus("正在离线播报", "按 PTT 可打断并说话", "normal", true)
        render()
        ttsExecutor.execute {
            if (isDestroyed || ticket != speechTicket) return@execute
            player.speak(
                ttsClient,
                text,
                {
                    handler.post speechDone@{
                        if (isDestroyed || ticket != speechTicket) return@speechDone
                        speaking = false
                        setIdleStatus()
                        render()
                    }
                },
                { message ->
                    handler.post speechError@{
                        if (isDestroyed || ticket != speechTicket) return@speechError
                        speaking = false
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
    }

    /** Single entry point for ASR results; also exercised by the on-device UI test. */
    internal fun acceptRecognizedText(
        text: String,
        selection: ComposerSelection = ui.composerSnapshot().let { ComposerSelection(it.selectionStart, it.selectionEnd) }
    ) {
        if (text.isBlank()) {
            notice = "没有听清有效内容，原草稿未改变。请靠近麦克风重试。"
        } else {
            val before = ui.composerSnapshot()
            if (ui.applyRecognizedText(text, selection)) {
                undoStack.add(before)
                notice = if (selection.isCollapsed) "已插入光标位置；核对后按 B 发送。" else "已替换选中文字；核对后按 B 发送。"
            }
        }
        setIdleStatus()
        render()
    }

    private fun failCapture(capture: CaptureSession, message: String) {
        capture.capturing = false
        activeCapture = null
        recognitionTicket++
        recording = false
        recognizing = false
        handler.removeCallbacks(stopLongRecording)
        recorder.stop()
        ui.setRecording(false)
        ui.hideRecordingOverlay()
        showError(message)
    }

    private fun cancelActiveCapture() {
        val capture = activeCapture
        capture?.capturing = false
        activeCapture = null
        if (capture != null) recognitionTicket++
        handler.removeCallbacks(stopLongRecording)
        if (recording) recorder.stop()
        recording = false
        recognizing = false
        ui.setRecording(false)
        ui.hideRecordingOverlay()
    }

    private fun render() {
        ui.setUndoAvailable(undoStack.isNotEmpty())
        ui.setBusy(recognizing, sending, speaking)
        ui.showConversation(store.messages(), notice)
        notice = ""
    }

    private fun setIdleStatus() {
        ui.setTestMode(config.testMode)
        if (config.loadError != null) {
            ui.setStatus("配置需要修正", config.loadError ?: "配置读取失败", "error")
            return
        }
        ui.setStatus(
            "可以说话",
            if (config.testMode) "离线语音已就绪 · 使用明确标注的测试回复" else if (config.isAiConfigured) "离线语音已就绪 · AI 已配置" else "离线语音已就绪 · AI 尚未配置"
        )
    }

    private fun showError(message: String) {
        notice = message
        ui.setStatus("需要处理", message, "error")
        render()
    }

    private fun readableError(error: Throwable): String {
        val message = error.message ?: error.javaClass.simpleName
        return message.take(220)
    }

    private fun acceptAction(): Boolean {
        if (recording || recognizing || sending || newChatConfirming || ui.isKeyGuideVisible()) return false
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
                "device=${event.deviceId} configuredPtt=${config.pttKey} recording=$recording"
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
                if (event.action == KeyEvent.ACTION_UP) onDelete()
                return true
            }
            config.editKey -> {
                if (event.action == KeyEvent.ACTION_UP) onSend()
                return true
            }
            KeyEvent.KEYCODE_BACK -> {
                if (ui.isKeyGuideVisible()) {
                    if (event.action == KeyEvent.ACTION_UP) onDismissKeyGuide()
                    return true
                }
                if (AppPreferences.kioskEnabled(this)) {
                    if (event.action == KeyEvent.ACTION_UP) {
                        notice = "Kiosk 正在运行；可从右上角“设置”进入并退出。"
                        render()
                    }
                    return true
                }
                val recentVirtualPttFallback = event.deviceId < 0 &&
                    SystemClock.elapsedRealtime() - lastPttKeyAt < 1500
                // Stock firmware intercepts F12 before apps; the device key layout maps scan
                // 88 to F9. Keep the old F12 virtual-BACK fallback guarded during capture;
                // a standalone BACK outside PTT keeps its normal Android behavior.
                if (recording || activeCapture != null || recentVirtualPttFallback) {
                    Log.w("F300Keys", "Consumed BACK during PTT capture window")
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onPause() {
        if (!waitingForUserUnlock && ::ui.isInitialized) cancelActiveCapture()
        super.onPause()
    }

    override fun onDestroy() {
        unlockReceiver?.let { unregisterReceiver(it) }
        unlockReceiver = null
        if (waitingForUserUnlock) {
            player.release()
            handler.removeCallbacksAndMessages(null)
            ttsExecutor.shutdownNow()
            asrExecutor.shutdownNow()
            aiExecutor.shutdownNow()
            super.onDestroy()
            return
        }
        VoiceResidentService.mainActivityAlive = false
        if (isTaskRoot && !isChangingConfigurations && AppPreferences.kioskEnabled(this)) {
            VoiceResidentService.recover(this)
        }
        cancelActiveCapture()
        requestTicket++
        recognitionTicket++
        speechTicket++
        aiClient.cancel()
        player.release()
        handler.removeCallbacksAndMessages(null)
        ttsExecutor.shutdownNow()
        if (::ttsClient.isInitialized) ttsClient.close()
        if (::asrClient.isInitialized) asrClient.close()
        asrExecutor.shutdown()
        aiExecutor.shutdownNow()
        super.onDestroy()
    }

    companion object {
        private const val REQUEST_MICROPHONE = 41
    }
}
