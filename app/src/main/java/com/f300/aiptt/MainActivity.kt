package com.f300.aiptt

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.WindowManager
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
    private var voiceEngine: VoiceEngine? = null

    private var engineReady = false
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
        val recognition: VoiceEngine.StreamingRecognition,
        val selection: ComposerSelection,
        val ticket: Int,
    ) {
        @Volatile var capturing = false
        val lastPartialDecodeAt = AtomicLong(0L)
    }

    private val stopLongRecording = Runnable {
        if (recording) onPttUp()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = ConversationStore(this)
        config = AppConfig.load(this)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        startupStartedAt = SystemClock.elapsedRealtime()
        ui = VoiceUi(this, this)
        setContentView(ui.view)
        ui.showStartup(10, "检查麦克风权限", "步骤 1/3 · 语音只在本机识别")
        ui.setStatus("正在准备", "离线模型只在本机运行")

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            initializeVoiceEngine()
        } else {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_MICROPHONE)
        }
    }

    override fun onResume() {
        super.onResume()
        if (::config.isInitialized) config = AppConfig.load(this)
        if (engineReady && !recording && !recognizing && !sending && !speaking) {
            setIdleStatus()
            render()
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
                ui.setRecordEnabled(false, "请在系统设置中允许麦克风权限")
            }
        }
    }

    private fun initializeVoiceEngine() {
        ui.showStartup(35, "加载中文识别模型", "步骤 2/3 · 播报模型将在需要时加载")
        asrExecutor.execute {
            var engine: VoiceEngine? = null
            try {
                val created = VoiceEngine(applicationContext)
                engine = created
                created.initializeAsr()
                voiceEngine = created
                handler.post {
                    if (isDestroyed) return@post
                    Log.i("F300Startup", "ASR ready in ${SystemClock.elapsedRealtime() - startupStartedAt} ms")
                    ui.showStartup(100, "语音识别已就绪", "步骤 3/3 · 正在进入对话")
                    ui.hideStartup()
                    engineReady = true
                    setIdleStatus()
                    render()
                    if (!getSharedPreferences("ui", MODE_PRIVATE).getBoolean("onboarding_seen", false)) {
                        ui.showKeyGuide()
                    }
                }
            } catch (error: Throwable) {
                engine?.release()
                handler.post {
                    if (isDestroyed) return@post
                    engineReady = false
                    ui.showStartupError("离线识别模型加载失败", readableError(error))
                    ui.setStatus("离线模型加载失败", readableError(error), "error")
                    ui.setRecordEnabled(false, "请查看应用日志或重新安装完整模型")
                }
            }
        }
    }

    override fun onPttDown() {
        if (!engineReady || ui.isKeyGuideVisible() || activeCapture != null || recording || recognizing || sending || newChatConfirming) return
        if (speaking) stopSpeaking()
        notice = ""
        recordingSelection = ui.composerSnapshot().let {
            ComposerSelection(it.selectionStart, it.selectionEnd)
        }
        val recognition = voiceEngine?.newStreamingSession() ?: return
        val capture = CaptureSession(recognition, recordingSelection, ++recognitionTicket)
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
                    capture.recognition.append(samples)
                    val now = SystemClock.elapsedRealtime()
                    if (capture.capturing && now - capture.lastPartialDecodeAt.get() >= PARTIAL_DECODE_INTERVAL_MS) {
                        val partial = capture.recognition.decode()
                        // Throttle after completion, not before decoding. Otherwise a slow decode
                        // immediately triggers another full-audio decode from the queued chunks.
                        capture.lastPartialDecodeAt.set(SystemClock.elapsedRealtime())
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
        ui.setRecordEnabled(true, "松开结束，最长 60 秒")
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
        ui.setRecordEnabled(false, "正在识别，原草稿已保留")
        asrExecutor.execute {
            try {
                if (activeCapture !== capture || isDestroyed) return@execute
                // This runs after every queued append, so the audio tail is included exactly once.
                val text = capture.recognition.decode(final = true)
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

    private fun sendConfirmedDraft() {
        val text = ui.composerSnapshot().text.trim()
        if (text.isBlank() || sending || recognizing || recording || newChatConfirming) return
        config = AppConfig.load(this)
        if (!config.isAiConfigured) {
            showError("尚未配置 AI 接口。草稿已保留；可先使用本机测试模式验证完整流程。")
            return
        }
        val history = store.messages()
        val ticket = ++requestTicket
        sending = true
        ui.setStatus("正在等待 AI", "仅发送草稿文字，语音不上传", "normal", true)
        ui.setBusy(recognizing = false, sending = true, speaking = speaking)
        ui.setRecordEnabled(false, "等待 AI 时可取消本次请求")
        render()
        aiExecutor.execute {
            try {
                val reply = aiClient.chat(config, history, text)
                handler.post {
                    if (isDestroyed || ticket != requestTicket) return@post
                    sending = false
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
                    showError("AI 请求失败，草稿已保留：${readableError(error)}")
                }
            }
        }
    }

    private fun cancelSending(showMessage: Boolean) {
        aiClient.cancel()
        requestTicket++
        sending = false
        if (showMessage) notice = "已取消等待，草稿完整保留，没有重复发送。"
        setIdleStatus()
        render()
    }

    private fun speak(text: String) {
        val engine = voiceEngine ?: return
        if (text.isBlank() || speaking) return
        speaking = true
        val ticket = ++speechTicket
        ui.setStatus(
            if (engine.tts == null) "正在准备离线播报" else "正在离线播报",
            if (engine.tts == null) "首次播报需要加载模型，按 PTT 可取消" else "按 PTT 可打断并说话",
            "normal",
            true
        )
        render()
        ttsExecutor.execute {
            try {
                val tts = engine.ensureTts()
                handler.post speechStart@{
                    if (isDestroyed || ticket != speechTicket) return@speechStart
                    ui.setStatus("正在离线播报", "按 PTT 可打断并说话", "normal", true)
                    player.speakMixed(applicationContext, tts, text, {
                        handler.post speechDone@{
                            if (isDestroyed || ticket != speechTicket) return@speechDone
                            speaking = false
                            setIdleStatus()
                            render()
                        }
                    }, { message ->
                        handler.post speechError@{
                            if (isDestroyed || ticket != speechTicket) return@speechError
                            speaking = false
                            showError("离线播报失败：$message")
                        }
                    })
                }
            } catch (error: Throwable) {
                handler.post {
                    if (isDestroyed || ticket != speechTicket) return@post
                    speaking = false
                    showError("离线播报准备失败：${readableError(error)}")
                }
            }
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
        val canRecord = engineReady && !ui.isKeyGuideVisible() && activeCapture == null && !recognizing && !sending && !newChatConfirming
        val reason = when {
            !engineReady -> "离线模型尚未就绪"
            speaking -> "按住可打断播报并录音"
            sending -> "等待 AI 时可取消本次请求"
            recognizing -> "正在识别，原草稿已保留"
            else -> "松开识别  ·  插入光标处"
        }
        ui.setRecordEnabled(canRecord, reason)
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
        cancelActiveCapture()
        super.onPause()
    }

    override fun onDestroy() {
        cancelActiveCapture()
        requestTicket++
        recognitionTicket++
        speechTicket++
        aiClient.cancel()
        player.release()
        handler.removeCallbacksAndMessages(null)
        ttsExecutor.shutdownNow()
        asrExecutor.execute { voiceEngine?.release() }
        asrExecutor.shutdown()
        aiExecutor.shutdownNow()
        super.onDestroy()
    }

    companion object {
        private const val REQUEST_MICROPHONE = 41
        private const val PARTIAL_DECODE_INTERVAL_MS = 1600L
    }
}
