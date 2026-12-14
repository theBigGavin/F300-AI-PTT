package com.f300.aiptt

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import java.util.concurrent.Executors

class MainActivity : Activity(), VoiceUi.Listener {
    private enum class ConfirmAction { DISCARD_DRAFT, NEW_CHAT }

    private lateinit var ui: VoiceUi
    private lateinit var store: ConversationStore
    private lateinit var config: AppConfig
    private val session = DraftSession()
    private val recorder = PttRecorder()
    private val player = SpeechPlayer()
    private val aiClient = OpenAiClient()
    private val asrExecutor = Executors.newSingleThreadExecutor()
    private val aiExecutor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private var voiceEngine: VoiceEngine? = null

    private var engineReady = false
    private var recording = false
    private var recognizing = false
    private var sending = false
    private var speaking = false
    private var recordPurpose = RecordPurpose.NEW
    private var forceReplaceAll = false
    private var recordingStartedAt = 0L
    private var requestTicket = 0
    private var recognitionTicket = 0
    private var speechTicket = 0
    private var confirmAction: ConfirmAction? = null
    private var notice = ""
    private var lastActionAt = 0L
    private var editKeyDown = false
    private var editLongConsumed = false

    private val stopLongRecording = Runnable {
        if (recording) onPttUp()
    }
    private val editLongPress = Runnable {
        if (editKeyDown) {
            editLongConsumed = true
            onSecondaryLong()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = ConversationStore(this)
        config = AppConfig.load(this)
        ui = VoiceUi(this, this)
        setContentView(ui.view)
        ui.showLoading("正在检查麦克风权限")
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
                ui.setStatus("需要麦克风权限", "允许后才能使用离线语音识别", "error")
                ui.setRecordEnabled(false, "请在系统设置中允许麦克风权限")
            }
        }
    }

    private fun initializeVoiceEngine() {
        ui.showLoading("正在加载中文识别与播报模型")
        asrExecutor.execute {
            var engine: VoiceEngine? = null
            try {
                val created = VoiceEngine(applicationContext)
                engine = created
                created.initialize()
                voiceEngine = created
                handler.post {
                    if (isDestroyed) return@post
                    engineReady = true
                    setIdleStatus()
                    render()
                }
            } catch (error: Throwable) {
                engine?.release()
                handler.post {
                    if (isDestroyed) return@post
                    engineReady = false
                    ui.showHome(store.messages())
                    ui.setStatus("离线模型加载失败", readableError(error), "error")
                    ui.setRecordEnabled(false, "请查看应用日志或重新安装完整模型")
                }
            }
        }
    }

    override fun onPttDown() {
        if (!engineReady || recording || recognizing || confirmAction != null || session.screen == DraftScreen.PREVIEW) return
        if (sending) cancelSending(false)
        if (speaking) stopSpeaking()
        notice = ""
        recordPurpose = when {
            forceReplaceAll -> RecordPurpose.REPLACE_ALL
            session.screen == DraftScreen.EMPTY -> RecordPurpose.NEW
            session.screen == DraftScreen.REVIEW -> RecordPurpose.REPLACE_ALL
            session.screen == DraftScreen.EDIT && session.selectedIndex >= 0 -> RecordPurpose.REPLACE_SELECTED
            else -> RecordPurpose.APPEND
        }
        forceReplaceAll = false
        val started = recorder.start { message ->
            handler.post {
                if (recording) {
                    recording = false
                    showError(message)
                }
            }
        }
        if (!started) return
        recording = true
        recordingStartedAt = SystemClock.elapsedRealtime()
        ui.setRecording(true)
        ui.setStatus("正在聆听", when (recordPurpose) {
            RecordPurpose.REPLACE_SELECTED -> "将替换第 ${session.selectedIndex + 1} 段"
            RecordPurpose.APPEND -> "将追加到草稿末尾"
            RecordPurpose.REPLACE_ALL -> "将生成全部重说的修改预览"
            RecordPurpose.NEW -> "松开后在本机识别"
        }, "normal", true)
        ui.setActions("录音中", false, "松开 PTT 结束", false)
        ui.setRecordEnabled(true, "松开结束，最长 60 秒")
        handler.postDelayed(stopLongRecording, 60_000)
    }

    override fun onPttUp() {
        if (!recording) return
        recording = false
        handler.removeCallbacks(stopLongRecording)
        val elapsed = SystemClock.elapsedRealtime() - recordingStartedAt
        val samples = recorder.stop()
        ui.setRecording(false)
        if (elapsed < 350 || samples.size < PttRecorder.SAMPLE_RATE / 3) {
            notice = "录音太短，原草稿已保留。请按住说话后再松开。"
            setIdleStatus()
            render()
            return
        }
        recognizing = true
        val ticket = ++recognitionTicket
        val purpose = recordPurpose
        ui.setStatus("正在本机识别", "语音不会上传到网络", "normal", true)
        ui.setActions("正在识别", false, "请稍候", false)
        ui.setRecordEnabled(false, "识别完成后由你确认")
        asrExecutor.execute {
            try {
                val text = voiceEngine?.recognize(samples) ?: throw IllegalStateException("识别引擎不可用")
                handler.post {
                    if (isDestroyed || ticket != recognitionTicket) return@post
                    recognizing = false
                    acceptRecognizedText(text, purpose)
                }
            } catch (error: Throwable) {
                handler.post {
                    if (isDestroyed || ticket != recognitionTicket) return@post
                    recognizing = false
                    showError("离线识别失败：${readableError(error)}")
                }
            }
        }
    }

    override fun onPrimary() {
        if (!acceptAction()) return
        when (confirmAction) {
            ConfirmAction.DISCARD_DRAFT -> {
                confirmAction = null
                session.discard()
                notice = "草稿已放弃，没有发送任何内容。"
                setIdleStatus()
                render()
                return
            }
            ConfirmAction.NEW_CHAT -> {
                confirmAction = null
                stopSpeaking()
                aiClient.cancel()
                requestTicket++
                sending = false
                session.discard()
                store.clear()
                notice = "已新建对话。"
                setIdleStatus()
                render()
                return
            }
            null -> Unit
        }
        when (session.screen) {
            DraftScreen.EMPTY -> replayLast()
            DraftScreen.REVIEW -> sendConfirmedDraft()
            DraftScreen.EDIT -> {
                session.finishEdit()
                notice = "修改已完成，请再次核对；只有点击确认发送才会请求 AI。"
                setIdleStatus()
                render()
            }
            DraftScreen.PREVIEW -> {
                session.applyPreview()
                notice = "修改已应用，草稿仍未发送。"
                setIdleStatus()
                render()
            }
        }
    }

    override fun onSecondary() {
        if (!acceptAction()) return
        confirmAction?.let {
            confirmAction = null
            setIdleStatus()
            render()
            return
        }
        if (sending) {
            cancelSending(true)
            return
        }
        if (speaking) {
            stopSpeaking()
            setIdleStatus()
            render()
            return
        }
        when (session.screen) {
            DraftScreen.EMPTY -> requestNewChat()
            DraftScreen.REVIEW -> {
                session.beginEdit()
                setIdleStatus()
                render()
            }
            DraftScreen.EDIT -> {
                session.finishEdit()
                setIdleStatus()
                render()
            }
            DraftScreen.PREVIEW -> {
                session.cancelPreview()
                notice = "已取消修改，原稿完整保留。"
                setIdleStatus()
                render()
            }
        }
    }

    override fun onSecondaryLong() {
        if (recording || recognizing || sending) return
        when (session.screen) {
            DraftScreen.REVIEW, DraftScreen.EDIT -> {
                confirmAction = ConfirmAction.DISCARD_DRAFT
                ui.showConfirm("放弃整份草稿？", "草稿将被清空，不会发送给 AI。历史对话不受影响。", "A · 确认放弃")
                ui.setStatus("等待确认", "长按不会直接删除，仍需确认", "warning")
            }
            DraftScreen.EMPTY -> requestNewChat()
            DraftScreen.PREVIEW -> Unit
        }
    }

    override fun onSelectSegment(index: Int) {
        session.select(index)
        forceReplaceAll = false
        render()
    }

    override fun onDeleteSelected() {
        if (!session.requestDelete()) {
            notice = "请先点选要删除的片段。"
            setIdleStatus()
            render()
            return
        }
        render()
    }

    override fun onAppendSegment() {
        session.clearSelection()
        forceReplaceAll = false
        notice = "按住 PTT 或下方录音区，说出要追加的内容。"
        setIdleStatus()
        render()
    }

    override fun onRerecordAll() {
        forceReplaceAll = true
        notice = "按住 PTT 或下方录音区，重新说完整内容。"
        ui.setStatus("准备全部重说", "识别后会显示修改预览", "warning")
        render()
    }

    override fun onUndo() {
        session.undo()
        forceReplaceAll = false
        notice = "已撤销上次修改，草稿仍未发送。"
        setIdleStatus()
        render()
    }

    private fun sendConfirmedDraft() {
        if (session.draft.isBlank() || sending) return
        config = AppConfig.load(this)
        if (!config.isAiConfigured) {
            showError("尚未配置 AI 接口。草稿已保留；可先使用本机测试模式验证完整流程。")
            return
        }
        val text = session.draft.text()
        val history = store.messages()
        val ticket = ++requestTicket
        sending = true
        ui.setStatus("正在等待 AI", "仅发送刚才确认的文字，语音不上传", "normal", true)
        ui.setActions("等待 AI", false, "B · 取消等待")
        ui.setRecordEnabled(false, "取消等待或收到回答后可继续")
        aiExecutor.execute {
            try {
                val reply = aiClient.chat(config, history, text)
                handler.post {
                    if (isDestroyed || ticket != requestTicket) return@post
                    sending = false
                    store.append(ChatMessage("user", text))
                    store.append(ChatMessage("assistant", reply))
                    session.discard()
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

    private fun replayLast() {
        val reply = store.lastReply()
        if (reply.isBlank()) {
            showError("还没有可以重播的回答。")
            return
        }
        speak(reply)
    }

    private fun speak(text: String) {
        val tts = voiceEngine?.tts ?: return
        if (text.isBlank() || speaking) return
        speaking = true
        val ticket = ++speechTicket
        ui.setStatus("正在离线播报", "按 B 停止，按 PTT 可打断并说话", "normal", true)
        ui.setActions("播报中", false, "B · 停止播报")
        ui.setRecordEnabled(true, "按住可打断播报并录音")
        player.speak(tts, text, { completed ->
            handler.post {
                if (isDestroyed || ticket != speechTicket) return@post
                speaking = false
                setIdleStatus()
                render()
                if (!completed) Unit
            }
        }, { message ->
            handler.post {
                if (isDestroyed || ticket != speechTicket) return@post
                speaking = false
                showError("离线播报失败：$message")
            }
        })
    }

    private fun stopSpeaking() {
        speechTicket++
        player.stop()
        speaking = false
    }

    private fun requestNewChat() {
        if (store.messages().isEmpty()) {
            notice = "当前已经是新对话。"
            render()
            return
        }
        confirmAction = ConfirmAction.NEW_CHAT
        ui.showConfirm("开始新对话？", "现有对话记录会清空。若当前有未发送草稿，也会一并放弃。", "A · 确认新建")
        ui.setStatus("等待确认", "确认前不会删除任何记录", "warning")
    }

    /** Single entry point for ASR results; also exercised by the on-device UI test. */
    internal fun acceptRecognizedText(text: String, purpose: RecordPurpose) {
        if (!session.acceptRecognition(text, purpose)) {
            notice = "没有听清有效内容，原草稿未改变。请靠近麦克风重试。"
        } else {
            notice = if (purpose == RecordPurpose.NEW) "识别完成，请核对后确认发送。" else "请检查修改预览，原稿尚未改变。"
        }
        setIdleStatus()
        render()
    }

    private fun render() {
        if (confirmAction != null) return
        when (session.screen) {
            DraftScreen.EMPTY -> ui.showHome(store.messages(), notice)
            DraftScreen.REVIEW -> ui.showDraft(session.draft, session.canUndo, notice)
            DraftScreen.EDIT -> ui.showEdit(session.draft, session.selectedIndex, session.canUndo)
            DraftScreen.PREVIEW -> session.preview?.let { ui.showPreview(it) }
        }
        notice = ""
        if (!engineReady) ui.setRecordEnabled(false, "离线模型尚未就绪")
    }

    private fun setIdleStatus() {
        if (config.loadError != null) {
            ui.setStatus("配置需要修正", config.loadError ?: "配置读取失败", "error")
            return
        }
        ui.setStatus(
            if (config.testMode) "本机测试模式" else "可以说话",
            if (config.testMode) "测试回复会明确标注，不伪装成 AI" else if (config.isAiConfigured) "离线语音已就绪 · AI 已配置" else "离线语音已就绪 · AI 尚未配置"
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
        if (recording || recognizing) return false
        val now = SystemClock.elapsedRealtime()
        if (now - lastActionAt < 350) return false
        lastActionAt = now
        return true
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        when (event.keyCode) {
            config.pttKey -> {
                when (event.action) {
                    KeyEvent.ACTION_DOWN -> if (event.repeatCount == 0) onPttDown()
                    KeyEvent.ACTION_UP -> onPttUp()
                }
                return true
            }
            config.confirmKey -> {
                if (event.action == KeyEvent.ACTION_UP) onPrimary()
                return true
            }
            config.editKey -> {
                when (event.action) {
                    KeyEvent.ACTION_DOWN -> {
                        if (event.repeatCount == 0) {
                            editKeyDown = true
                            editLongConsumed = false
                            handler.postDelayed(editLongPress, 700)
                        }
                    }
                    KeyEvent.ACTION_UP -> {
                        editKeyDown = false
                        handler.removeCallbacks(editLongPress)
                        if (!editLongConsumed) onSecondary()
                    }
                }
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onPause() {
        editKeyDown = false
        editLongConsumed = false
        handler.removeCallbacks(editLongPress)
        if (recording) {
            recording = false
            handler.removeCallbacks(stopLongRecording)
            recorder.stop()
            ui.setRecording(false)
        }
        super.onPause()
    }

    override fun onDestroy() {
        requestTicket++
        recognitionTicket++
        aiClient.cancel()
        player.release()
        handler.removeCallbacksAndMessages(null)
        asrExecutor.execute { voiceEngine?.release() }
        asrExecutor.shutdown()
        aiExecutor.shutdownNow()
        super.onDestroy()
    }

    companion object {
        private const val REQUEST_MICROPHONE = 41
    }
}
