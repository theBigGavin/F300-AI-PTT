package com.f300.aiptt

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Typeface
import android.hardware.Camera
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * Native Camera1 preview + offline ZXing QR decoding for Agent invites.
 * No Play Services, WebView, network decoder or typed address input is involved. A detected code
 * is only a candidate until the user compares the fingerprint and confirms the binding.
 */
@Suppress("DEPRECATION")
class TeScanActivity : Activity(), SurfaceHolder.Callback, Camera.PreviewCallback {
    private lateinit var runtime: TeAgentRuntime
    private lateinit var ui: TeUiKit
    private lateinit var palette: TePalette
    private lateinit var surface: SurfaceView
    private lateinit var overlay: TeScanOverlayView
    private lateinit var stepsView: LinearLayout
    private lateinit var candidateCard: LinearLayout
    private lateinit var candidateName: TextView
    private lateinit var candidateId: TextView
    private lateinit var candidateFingerprint: TextView
    private lateinit var candidateFound: TextView
    private lateinit var scanHint: TextView
    private lateinit var confirmButton: TextView
    private lateinit var rescanButton: TextView
    private val handler = Handler(Looper.getMainLooper())
    private val decodeExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "f300-zxing").apply { isDaemon = true } }
    private val confirmExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "f300-confirm-health").apply { isDaemon = true } }
    private val decoding = AtomicBoolean(false)
    @Volatile private var confirmToken = 0

    private var camera: Camera? = null
    private var cameraId = -1
    private var previewWidth = 0
    private var previewHeight = 0
    private var holderReady = false
    private var resumed = false
    private var permissionAsked = false
    private var cameraError: String? = null
    private var foundRaw: String? = null
    private var foundInvite: AgentInvite? = null
    private var confirming = false
    private var generation = 0
    private var lastRejectedAt = 0L
    private var lastRejectedMessage = ""
    private var cameraStartAt = 0L
    @Volatile private var framesSeen = 0
    @Volatile private var decodedFrames = 0
    @Volatile private var rawHits = 0
    @Volatile private var hardAttempts = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runtime = TeAgentRuntime.shared(applicationContext)
        palette = TePalettes.of(this)
        ui = TeUiKit(this, palette)
        val root = buildUi()
        val scale = AppPreferences.font(this).scale
        FontScale.apply(root, scale)
        // The three-step strip is a single horizontal row and the candidate header packs three
        // labels into one line; cap those dense secondary rows so xlarge text never pushes them
        // off-screen. Primary title, hints, buttons and footer still use the full scale.
        FontScale.apply(stepsView, minOf(scale, STEPS_MAX_SCALE))
        FontScale.apply(candidateCard, minOf(scale, CANDIDATE_MAX_SCALE))
        setContentView(root)
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            cameraStartAt = SystemClock.elapsedRealtime()
        } else if (savedInstanceState == null) {
            permissionAsked = true
            requestPermissions(arrayOf(Manifest.permission.CAMERA), REQUEST_CAMERA)
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED && holderReady) startCamera()
    }

    override fun onPause() {
        resumed = false
        releaseCamera()
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        confirmToken++
        releaseCamera()
        decodeExecutor.shutdownNow()
        confirmExecutor.shutdownNow()
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_CAMERA) return
        if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            cameraStartAt = SystemClock.elapsedRealtime()
            cameraError = null
            updateScanState()
            if (holderReady) startCamera()
        } else {
            cameraError = "需要摄像头权限才能扫描 Agent 配对二维码。"
            updateScanState()
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        holderReady = true
        if (resumed && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        holderReady = false
        releaseCamera()
    }

    private fun buildUi(): View {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = ui.pageBackground(); tag = "te-scan" }
        root.addView(ui.header("绑定 Agent", "PAIRING / QR SCAN ONLY", "STEP 2 / 3", onBack = { finish() }))
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; isFillViewport = true }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(16), 0, ui.dp(16), ui.dp(14))
        }
        scroll.addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        stepsView = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        content.addView(stepsView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        content.addView(ui.txt("扫描 Agent 上的二维码", 23, palette.onPage, true).apply { setPadding(0, ui.dp(10), 0, 0) })
        content.addView(ui.txt("在 DSH 对话区点「声谈配对」显示二维码，再对准摄像头；无需键盘，也无需手动输入地址。", 12.5f, palette.onPageSoft).apply {
            setLineSpacing(ui.dp(2).toFloat(), 1f); setPadding(0, ui.dp(6), 0, 0)
        })

        // Camera1 preview with a native Canvas scanner overlay.
        val scanner = FrameLayout(this).apply {
            background = ui.rounded(0xFF1A1D19.toInt(), TeTokens.R_CARD)
            setPadding(0, 0, 0, 0)
        }
        surface = SurfaceView(this).apply {
            holder.addCallback(this@TeScanActivity)
            contentDescription = "Camera1 扫码取景"
        }
        scanner.addView(surface, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        overlay = TeScanOverlayView(this)
        scanner.addView(overlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // Camera1 rotates the 4:3 landscape sensor frame to portrait (3:4) for display. Keep the
        // SurfaceView at exactly 3:4 (300x400 dp) so the preview is not stretched into a wide
        // strip; the overlay viewfinder is centred inside this portrait viewport.
        content.addView(scanner, LinearLayout.LayoutParams(ui.dp(300), ui.dp(400)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = ui.dp(11)
        })

        scanHint = ui.txt("", 12.5f, palette.onPageSoft, true)
        content.addView(scanHint, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(9) })

        candidateCard = buildCandidateCard()
        candidateCard.visibility = View.GONE
        content.addView(candidateCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(10) })

        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        confirmButton = ui.textButton("确认绑定", primary = true) { confirmBinding() }
        confirmButton.contentDescription = "确认绑定"
        rescanButton = ui.textButton("重新扫描") { resetScan() }
        rescanButton.contentDescription = "重新扫描"
        actions.addView(confirmButton, LinearLayout.LayoutParams(0, ui.dp(48), 1f).apply { marginEnd = ui.dp(8) })
        actions.addView(rescanButton, LinearLayout.LayoutParams(ui.dp(118), ui.dp(48)))
        content.addView(actions, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(48)).apply { topMargin = ui.dp(11) })
        content.addView(ui.txt("二维码过期？在 Agent 端刷新后重新扫描。只保存配对信息，不会授予自动发送权限。", 11.5f, palette.muted).apply {
            gravity = Gravity.CENTER; setLineSpacing(ui.dp(2).toFloat(), 1f); setPadding(ui.dp(4), ui.dp(10), ui.dp(4), 0)
        })
        renderSteps()
        updateScanState()
        return root
    }

    private fun buildCandidateCard(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = ui.rounded(palette.card, TeTokens.R_CARD, palette.cardStroke)
        setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(12))
        addView(LinearLayout(this@TeScanActivity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(ui.mono("FOUND", 9.5f.toInt(), palette.inkOnSignal, true).apply {
                setPadding(ui.dp(6), ui.dp(3), ui.dp(6), ui.dp(3)); background = ui.rounded(palette.teal, 4)
            })
            addView(ui.txt("已识别 1 个 Agent", 14, palette.onCard, true).apply { setPadding(ui.dp(8), 0, 0, 0) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            candidateFound = ui.txt("● FRP-STCP · 待确认", 10.5f, palette.muted, true)
            addView(candidateFound)
        })
        addView(LinearLayout(this@TeScanActivity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, ui.dp(10), 0, 0)
            addView(TePixelIconView(this@TeScanActivity).apply {
                setIcon("chip", palette.inkOnSignal); background = ui.rounded(palette.teal, TeTokens.R_CARD)
                setPadding(ui.dp(9), ui.dp(9), ui.dp(9), ui.dp(9))
            }, LinearLayout.LayoutParams(ui.dp(42), ui.dp(42)).apply { marginEnd = ui.dp(10) })
            addView(LinearLayout(this@TeScanActivity).apply {
                orientation = LinearLayout.VERTICAL
                candidateName = ui.txt("", 19, palette.onCard, true)
                candidateId = ui.mono("", 9, palette.muted, true).apply { setPadding(0, ui.dp(4), 0, 0) }
                addView(candidateName); addView(candidateId)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        })
        addView(LinearLayout(this@TeScanActivity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = ui.rounded(palette.inset, TeTokens.R_KEY)
            setPadding(ui.dp(9), ui.dp(7), ui.dp(9), ui.dp(7))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(10) }
            addView(ui.mono("SAFETY FINGERPRINT", 8, palette.muted, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            candidateFingerprint = ui.mono("", 11, palette.onCard, true)
            addView(candidateFingerprint)
        })
        val caps = LinearLayout(this@TeScanActivity).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(9), 0, 0) }
        listOf("CHAT", "FRP-STCP", "VOICE", "NO AUTO-SEND").forEach { label ->
            caps.addView(ui.mono(label, 8.5f.toInt(), palette.onCardSoft, true).apply {
                setPadding(ui.dp(6), ui.dp(3), ui.dp(6), ui.dp(3)); background = ui.rounded(palette.inset, TeTokens.R_TAG)
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = ui.dp(5) })
        }
        addView(caps)
    }

    private fun renderSteps() {
        stepsView.removeAllViews()
        val steps = listOf(Triple("1", "Agent 生成二维码", true), Triple("2", "扫描二维码", foundInvite != null), Triple("3", "确认绑定", false))
        steps.forEachIndexed { index, (num, label, active) ->
            // Inactive step circles used muted-on-muted (~1.2:1). Active uses orange+ink; completed
            // step uses dark teal+ink; pending steps use the card inset with page ink.
            val color = when {
                active -> palette.orangeHi
                num == "1" -> palette.tealInk
                else -> palette.inset
            }
            val numberColor = when {
                active -> palette.inkOnSignal
                num == "1" -> palette.onDock
                else -> palette.onPage
            }
            stepsView.addView(ui.txt(num, 9.5f.toInt(), numberColor, true).apply {
                gravity = Gravity.CENTER; background = ui.circle(color)
            }, LinearLayout.LayoutParams(ui.dp(19), ui.dp(19)))
            stepsView.addView(ui.txt(label, 11, if (active) palette.onPage else palette.muted, active), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = ui.dp(5); marginEnd = ui.dp(9) })
        }
        FontScale.apply(stepsView, minOf(AppPreferences.font(this).scale, STEPS_MAX_SCALE))
    }

    private fun updateScanState() {
        if (!::overlay.isInitialized) return
        val error = cameraError
        val found = foundInvite != null
        overlay.setFound(found)
        confirmButton.isEnabled = found && !confirming
        confirmButton.alpha = if (confirmButton.isEnabled) 1f else 0.45f
        rescanButton.isEnabled = !confirming
        candidateCard.visibility = if (found) View.VISIBLE else View.GONE
        scanHint.setTextColor(if (error != null) palette.danger else palette.onPageSoft)
        scanHint.text = when {
            error != null -> error
            confirming -> "正在保存并等待内置 frpc 与 DSH 桥就绪…"
            found -> "请核对上方安全指纹与 Agent 端一致，再点「确认绑定」。"
            camera == null && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED -> "正在打开 Camera1 后置摄像头…"
            else -> "将 Agent 的一次性邀请二维码放入橙色取景框；识别在本机离线完成。"
        }
        renderSteps()
    }

    // ---------- Camera1 ----------

    private fun startCamera() {
        if (camera != null || foundInvite != null) return
        try {
            val id = pickCamera()
            if (id < 0) throw IllegalStateException("此设备没有可用摄像头")
            val info = Camera.CameraInfo()
            Camera.getCameraInfo(id, info)
            val opened = Camera.open(id)
            cameraId = id
            val params = opened.parameters
            val size = pickPreviewSize(params.supportedPreviewSizes)
            Log.i("F300Scan", "supported preview sizes=" + params.supportedPreviewSizes.orEmpty().joinToString(",") { "${it.width}x${it.height}" })
            params.setPreviewSize(size.width, size.height)
            params.setPreviewFormat(ImageFormat.NV21)
            val focusModes = params.supportedFocusModes
            if (focusModes != null) {
                when {
                    focusModes.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE) -> params.focusMode = Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE
                    focusModes.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO) -> params.focusMode = Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO
                    focusModes.contains(Camera.Parameters.FOCUS_MODE_AUTO) -> params.focusMode = Camera.Parameters.FOCUS_MODE_AUTO
                }
            }
            opened.parameters = params
            previewWidth = size.width; previewHeight = size.height
            opened.setDisplayOrientation(displayOrientation(id, info))
            opened.setPreviewDisplay(surface.holder)
            val bufferSize = previewWidth * previewHeight * ImageFormat.getBitsPerPixel(ImageFormat.NV21) / 8
            repeat(2) { opened.addCallbackBuffer(ByteArray(bufferSize)) }
            opened.setPreviewCallbackWithBuffer(this)
            opened.startPreview()
            camera = opened
            cameraError = null
            Log.i("F300Scan", "Camera1 started id=$id preview=${previewWidth}x$previewHeight orientation=${displayOrientation(id, info)}")
            updateScanState()
        } catch (error: Throwable) {
            releaseCamera()
            cameraError = "无法启动 Camera1 摄像头：${error.message ?: error.javaClass.simpleName}"
            Log.w("F300Scan", "Camera1 start failed: ${error.message}", error)
            updateScanState()
        }
    }

    private fun releaseCamera() {
        val current = camera
        camera = null
        if (current != null) {
            try { current.setPreviewCallbackWithBuffer(null) } catch (_: Throwable) {}
            try { current.stopPreview() } catch (_: Throwable) {}
            try { current.release() } catch (_: Throwable) {}
        }
    }

    private fun pickCamera(): Int {
        val count = try { Camera.getNumberOfCameras() } catch (_: Throwable) { 0 }
        var fallback = -1
        for (i in 0 until count) {
            val info = Camera.CameraInfo()
            Camera.getCameraInfo(i, info)
            if (fallback < 0) fallback = i
            if (info.facing == Camera.CameraInfo.CAMERA_FACING_BACK) return i
        }
        return fallback
    }

    private data class PreviewSize(val width: Int, val height: Int)

    private fun pickPreviewSize(sizes: List<Camera.Size>?): PreviewSize {
        if (sizes.isNullOrEmpty()) return PreviewSize(640, 480)
        // The SurfaceView is a 3:4 portrait viewport; the rotated preview must have the same
        // aspect ratio or the image is visibly squashed. Prefer 4:3 sensor sizes: 960x720 gives
        // 1.5x the pixels of 640x480 for dense v16 QR codes without the CPU cost of 1280-wide
        // previews. A 16:9-only camera still falls back below, but the common device list has 4:3.
        for ((w, h) in listOf(960 to 720, 1280 to 960, 640 to 480)) {
            if (sizes.any { it.width == w && it.height == h }) return PreviewSize(w, h)
        }
        val fourByThree = sizes.filter { it.width >= 480 && it.height >= 320 && it.width <= 1280 && it.height <= 960 && abs(it.width * 3 - it.height * 4) <= 8 }
        val pool = fourByThree.ifEmpty { sizes.filter { it.width >= 480 && it.height >= 320 && it.width <= 1280 && it.height <= 960 } }
        val chosen = pool.minWithOrNull(compareBy<Camera.Size>({ abs(it.width - 960) + abs(it.height - 720) }, { it.width * it.height }))
            ?: sizes.minByOrNull { it.width * it.height }
            ?: return PreviewSize(640, 480)
        return PreviewSize(chosen.width, chosen.height)
    }

    private fun displayOrientation(id: Int, info: Camera.CameraInfo): Int {
        val surfaceRotation = when (display?.rotation ?: Surface.ROTATION_0) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        return if (info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT) {
            val result = (info.orientation + surfaceRotation) % 360
            (360 - result) % 360
        } else {
            (info.orientation - surfaceRotation + 360) % 360
        }
    }

    override fun onPreviewFrame(data: ByteArray?, cam: Camera?) {
        if (data == null || cam == null) return
        framesSeen++
        if (framesSeen == 1) Log.i("F300Scan", "Camera1 preview frames flowing ${previewWidth}x$previewHeight bytes=${data.size}")
        if (foundInvite != null || confirming) {
            try { cam.addCallbackBuffer(data) } catch (_: Throwable) {}
            return
        }
        if (!decoding.compareAndSet(false, true)) {
            // With two callback buffers another frame may arrive while one is in ZXing.
            try { cam.addCallbackBuffer(data) } catch (_: Throwable) {}
            return
        }
        val copy = data.copyOf()
        val gen = generation
        val width = previewWidth
        val height = previewHeight
        try { cam.addCallbackBuffer(data) } catch (_: Throwable) {}
        decodeExecutor.execute {
            try {
                val startedAt = SystemClock.elapsedRealtime()
                // Fast path: one decode of the original luma plane. ZXing handles quarter-turn
                // rotation itself, so the old tryRotated=true path (up to 3 decodes/frame) is only
                // used as a fallback for blurred or low-contrast frames.
                var raw = TeQrDecoder.decodeNv21(copy, width, height, tryHarder = false, tryRotated = false)
                var mode = "fast"
                val attempt = decodedFrames + 1
                if (raw == null && attempt % 3 == 0) {
                    hardAttempts++
                    raw = TeQrDecoder.decodeNv21(copy, width, height, tryHarder = true, tryRotated = true)
                    mode = "hard"
                }
                decodedFrames++
                if (raw != null) rawHits++
                if (raw != null || attempt % 15 == 0) {
                    Log.i("F300Scan", "decode frames=$framesSeen attempts=$attempt hits=$rawHits mode=$mode ms=${SystemClock.elapsedRealtime() - startedAt} hard=$hardAttempts hit=${raw != null}")
                }
                if (raw != null && raw.startsWith("f300://pair?")) {
                    handler.post { if (!isDestroyed && gen == generation) acceptRaw(raw) }
                }
            } catch (_: Throwable) {
                // Camera teardown or moving frames are normal; keep scanning.
            } finally {
                decoding.set(false)
            }
        }
    }

    private fun acceptRaw(raw: String) {
        if (foundInvite != null || confirming) return
        try {
            val invite = AgentInviteCodec.decode(raw, System.currentTimeMillis() / 1000)
            foundRaw = raw
            foundInvite = invite
            cameraError = null
            candidateName.text = invite.name
            candidateId.text = "${invite.agentId} / 127.0.0.1:${invite.bindPort} / ${invite.apiBasePath}"
            candidateFingerprint.text = prettyFingerprint(invite.fingerprint)
            candidateFound.text = "● FRP-STCP · 待确认"
            // Pending status sits on palette.card: orangeLo was only 2.51:1 on the dark GRAPHITE
            // card; orangeInk resolves to bright ORANGE_HI there (5.55:1) and ORANGE_LO on PUTTY
            // cream (5.22:1).
            candidateFound.setTextColor(palette.orangeInk)
            updateScanState()
            confirmButton.requestFocus()
        } catch (error: Throwable) {
            val now = SystemClock.elapsedRealtime()
            val message = error.message ?: "配对二维码无效"
            if (now - lastRejectedAt > 3000L || message != lastRejectedMessage) {
                lastRejectedAt = now; lastRejectedMessage = message
                scanHint.setTextColor(palette.danger)
                scanHint.text = "$message；继续扫描新的邀请二维码。"
            }
        }
    }

    private fun prettyFingerprint(value: String): String {
        val compact = value.uppercase().filter { it.isLetterOrDigit() }
        if (compact.length < 16) return value.uppercase()
        return compact.chunked(4).take(4).joinToString(" ")
    }

    private fun resetScan() {
        if (confirming) return
        generation++
        foundRaw = null
        foundInvite = null
        candidateCard.visibility = View.GONE
        cameraError = null
        updateScanState()
        if (camera == null && resumed && holderReady) startCamera()
    }

    private fun confirmBinding() {
        val raw = foundRaw ?: return
        if (confirming) return
        confirming = true
        cameraError = null
        val token = ++confirmToken
        candidateFound.text = "● 已绑定 · 正在等待隧道健康…"
        candidateFound.setTextColor(palette.orangeInk)
        updateScanState()
        try {
            val record = runtime.bindQr(raw)
            // Saving the invite only persists credentials and starts frpc asynchronously. Do not
            // report success until frpc has logged in AND the DSH bridge answers /health through
            // the tunnel; otherwise a bound Agent can look successful while being unreachable.
            confirmExecutor.execute {
                val ready = runtime.awaitReady(CONFIRM_HEALTH_TIMEOUT_MS)
                handler.post {
                    if (isDestroyed || token != confirmToken) return@post
                    if (ready) {
                        candidateFound.text = "● 已绑定 · 隧道健康"
                        candidateFound.setTextColor(palette.tealInk)
                        scanHint.setTextColor(palette.onPageSoft)
                        scanHint.text = "已绑定 ${record.name}；内置 frpc 已登录且 DSH 桥 /health 正常。"
                        Toast.makeText(applicationContext, "已绑定 ${record.name}，隧道与 DSH 桥健康", Toast.LENGTH_SHORT).show()
                        setResult(RESULT_OK)
                        handler.postDelayed({ if (!isDestroyed) finish() }, 650L)
                    } else {
                        confirming = false
                        candidateFound.text = "● 已绑定 · 隧道尚未就绪"
                        candidateFound.setTextColor(palette.danger)
                        cameraError = "绑定信息已保存，但 ${CONFIRM_HEALTH_TIMEOUT_MS / 1000} 秒内未能经隧道访问 DSH 桥 /health。" +
                            "请检查 Agent 端 frpc、DSH 桥与网络后重试，或返回 Agents 查看连接状态。"
                        updateScanState()
                        Toast.makeText(applicationContext, "绑定已保存，但隧道尚未就绪", Toast.LENGTH_LONG).show()
                    }
                }
            }
        } catch (error: Throwable) {
            confirming = false
            cameraError = "绑定失败：${error.message ?: "无法保存配对信息"}"
            updateScanState()
        }
    }

    private fun TeUiKit.circle(color: Int): android.graphics.drawable.GradientDrawable = android.graphics.drawable.GradientDrawable().apply {
        shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(color)
    }

    /** Non-secret runtime facts for on-device verification (no invite text or tunnel credentials). */
    internal fun diagnostics(): String = "cameraId=$cameraId preview=${previewWidth}x$previewHeight frames=$framesSeen decoded=$decodedFrames hits=$rawHits hard=$hardAttempts open=${camera != null} found=${foundInvite != null} error=${cameraError.orEmpty()}"

    companion object {
        private const val REQUEST_CAMERA = 71
        private const val CONFIRM_HEALTH_TIMEOUT_MS = 10_000L
        private const val STEPS_MAX_SCALE = 1.08f
        private const val CANDIDATE_MAX_SCALE = 1.16f
    }
}

/** Scanner chrome drawn above the real SurfaceView: dim mask, orange corners and moving line. */
private class TeScanOverlayView(context: android.content.Context) : View(context) {
    private val d = resources.displayMetrics.density
    private val dark = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x990F120F.toInt(); style = Paint.Style.FILL }
    private val orange = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = TeTokens.ORANGE_HI; style = Paint.Style.STROKE; strokeWidth = dp(2.6f); strokeCap = Paint.Cap.SQUARE; strokeJoin = Paint.Join.MITER }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = TeTokens.ORANGE_HI; style = Paint.Style.FILL }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("monospace", Typeface.BOLD); textSize = dp(8.5f) }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private var found = false
    private var phase = 0f
    private val ticker = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow) return
            if (!found) {
                phase += 0.016f; if (phase > 1f) phase = 0f
                invalidate()
                postDelayed(this, 32L)
            }
        }
    }

    init { setLayerType(View.LAYER_TYPE_SOFTWARE, null) }

    fun setFound(value: Boolean) {
        if (found == value) return
        found = value
        invalidate()
        if (!found) { removeCallbacks(ticker); postDelayed(ticker, 32L) }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        removeCallbacks(ticker)
        if (!found) postDelayed(ticker, 32L)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(ticker)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat(); val h = height.toFloat()
        val side = (minOf(w, h) - dp(60f)).coerceAtLeast(dp(80f))
        val left = (w - side) / 2f; val top = (h - side) / 2f; val right = left + side; val bottom = top + side
        canvas.drawRect(0f, 0f, w, top, dark); canvas.drawRect(0f, bottom, w, h, dark)
        canvas.drawRect(0f, top, left, bottom, dark); canvas.drawRect(right, top, w, bottom, dark)
        val arm = dp(24f)
        // Four corner brackets.
        canvas.drawLine(left, top + arm, left, top, orange); canvas.drawLine(left, top, left + arm, top, orange)
        canvas.drawLine(right - arm, top, right, top, orange); canvas.drawLine(right, top, right, top + arm, orange)
        canvas.drawLine(left, bottom - arm, left, bottom, orange); canvas.drawLine(left, bottom, left + arm, bottom, orange)
        canvas.drawLine(right - arm, bottom, right, bottom, orange); canvas.drawLine(right, bottom, right, bottom - arm, orange)
        if (!found) {
            val y = top + dp(8f) + (side - dp(16f)) * phase
            line.color = 0x99FF8245.toInt()
            canvas.drawRoundRect(left + dp(8f), y - dp(1f), right - dp(8f), y + dp(1f), dp(1f), dp(1f), line)
            line.color = TeTokens.ORANGE_HI
            canvas.drawCircle((left + right) / 2f, y, dp(1.8f), line)
        }
        val active = if (found) TeTokens.TEAL else TeTokens.ORANGE_HI
        dot.color = active; canvas.drawCircle(dp(13f), dp(16f), dp(3.4f), dot)
        text.textAlign = Paint.Align.LEFT; text.color = TeTokens.CREAM
        canvas.drawText(if (found) "CAMERA 01 / INVITE LOCKED" else "CAMERA 01 / SCANNING", dp(22f), dp(19f), text)
        text.textAlign = Paint.Align.RIGHT; text.color = 0xFFB9BDAF.toInt(); canvas.drawText("QR ONLY", w - dp(12f), dp(19f), text)
        text.textAlign = Paint.Align.LEFT; text.textSize = dp(7.8f)
        canvas.drawText("HOLD STEADY · AUTO DETECT", dp(12f), h - dp(11f), text)
        text.textAlign = Paint.Align.RIGHT; canvas.drawText("ONE-TIME INVITE", w - dp(12f), h - dp(11f), text)
    }

    private fun dp(value: Float): Float = value * d
}
