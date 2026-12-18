package com.f300.aiptt

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.telephony.PhoneStateListener
import android.telephony.SignalStrength
import android.telephony.TelephonyManager
import android.view.View
import kotlin.math.roundToInt

/** What the resident UI knows about the configured AI service; updated only by real requests. */
enum class AgentLinkState(val label: String) {
    TEST("测试"),
    UNCONFIGURED("未配置"),
    OFFLINE("离线"),
    READY("待命"),
    CONNECTING("连接中"),
    ONLINE("在线"),
    FAILED("失败"),
}

/** Process-local runtime phase. Configuration and network availability are resolved separately. */
internal object AgentLinkTracker {
    private enum class Phase { IDLE, CONNECTING, ONLINE, FAILED }

    @Volatile private var phase = Phase.IDLE
    private var signature: String? = null

    @Synchronized
    fun syncConfig(config: AppConfig) {
        val current = listOf(config.baseUrl, config.model, config.testMode, config.loadError, config.apiKey.hashCode()).joinToString("|")
        if (signature != current) {
            signature = current
            phase = Phase.IDLE
        }
    }

    @Synchronized fun markConnecting() { phase = Phase.CONNECTING }
    @Synchronized fun markOnline() { phase = Phase.ONLINE }
    @Synchronized fun markFailed() { phase = Phase.FAILED }
    @Synchronized fun markIdle() { phase = Phase.IDLE }

    @Synchronized
    fun resolve(config: AppConfig, networkConnected: Boolean): AgentLinkState {
        if (config.loadError != null) return AgentLinkState.UNCONFIGURED
        if (config.testMode) return AgentLinkState.TEST
        if (!config.isAiConfigured) return AgentLinkState.UNCONFIGURED
        if (!networkConnected) return AgentLinkState.OFFLINE
        return when (phase) {
            Phase.IDLE -> AgentLinkState.READY
            Phase.CONNECTING -> AgentLinkState.CONNECTING
            Phase.ONLINE -> AgentLinkState.ONLINE
            Phase.FAILED -> AgentLinkState.FAILED
        }
    }
}

/** Pure level math, kept separate from Android callbacks for deterministic JVM tests. */
internal object StatusLevels {
    fun wifiBars(rssiDbm: Int): Int = when {
        rssiDbm >= -55 -> 4
        rssiDbm >= -66 -> 3
        rssiDbm >= -77 -> 2
        rssiDbm >= -88 -> 1
        else -> 0
    }

    fun batteryPercent(level: Int, scale: Int): Int {
        if (scale <= 0) return 0
        return (level.coerceAtLeast(0) * 100f / scale).roundToInt().coerceIn(0, 100)
    }
}

internal data class StatusSnapshot(
    val batteryPercent: Int = 0,
    val charging: Boolean = false,
    val wifiConnected: Boolean = false,
    val wifiRssi: Int = -127,
    val cellularLevel: Int = 0,
    val networkConnected: Boolean = false,
    val agent: AgentLinkState = AgentLinkState.UNCONFIGURED,
) {
    fun accessibilityText(): String {
        val wifi = if (wifiConnected) "${StatusLevels.wifiBars(wifiRssi)}/4 格" else "未连接"
        return "状态栏：Agent ${agent.label}，WiFi $wifi，4G 信号 $cellularLevel/4 格，电量 $batteryPercent%" +
            if (charging) "，充电中" else ""
    }
}

/**
 * A compact in-app status strip because the managed lock task intentionally hides Android's
 * system status bar. Icons and labels are drawn by the app; no system overlay or extra window.
 */
internal class AppStatusBar(
    context: Context,
    private val palette: ThemePalette,
    private val agentProvider: ((Boolean) -> AgentLinkState)? = null,
) : View(context) {
    private val density = resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelTypeface: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val iconTypeface: Typeface = IconFont.typeface(context)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = labelTypeface }
    private var snapshot = StatusSnapshot()
    private var attached = false
    private var interactive = true
    private var telephony: TelephonyManager? = null
    private var signalListener: PhoneStateListener? = null
    private var batteryRegistered = false
    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = readBattery(intent)
    }
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            interactive = intent.action == Intent.ACTION_SCREEN_ON
            if (interactive) {
                registerBattery()
                startTelephony()
                refreshNow()
                scheduleTicks()
            } else {
                handler.removeCallbacks(tick)
                stopTelephony()
                if (batteryRegistered) {
                    try { context.unregisterReceiver(batteryReceiver) } catch (_: Exception) {}
                    batteryRegistered = false
                }
            }
        }
    }
    private val tick = object : Runnable {
        override fun run() {
            if (!attached || !interactive) return
            refreshNow()
            scheduleTicks()
        }
    }

    init {
        tag = "app-status-bar"
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        setBackgroundColor(0x00000000)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attached = true
        interactive = (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive ?: true
        registerBattery()
        try {
            context.registerReceiver(screenReceiver, IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            })
        } catch (_: Exception) {}
        startTelephony()
        refreshNow()
        scheduleTicks()
    }

    override fun onDetachedFromWindow() {
        attached = false
        handler.removeCallbacks(tick)
        if (batteryRegistered) {
            try { context.unregisterReceiver(batteryReceiver) } catch (_: Exception) {}
            batteryRegistered = false
        }
        try { context.unregisterReceiver(screenReceiver) } catch (_: Exception) {}
        stopTelephony()
        super.onDetachedFromWindow()
    }

    private fun scheduleTicks() {
        handler.removeCallbacks(tick)
        if (attached && interactive) handler.postDelayed(tick, REFRESH_MS)
    }

    fun refreshNow() {
        val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        @Suppress("DEPRECATION")
        val active = try { connectivity?.activeNetworkInfo } catch (_: Exception) { null }
        @Suppress("DEPRECATION")
        val connected = active?.isConnected == true
        @Suppress("DEPRECATION")
        val wifi = connected && active?.type == ConnectivityManager.TYPE_WIFI
        val rssi = if (wifi) {
            val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            try { wifiManager?.connectionInfo?.rssi ?: -127 } catch (_: Exception) { -127 }
        } else -127
        val agent = agentProvider?.invoke(connected) ?: snapshot.agent
        val updated = snapshot.copy(
            wifiConnected = wifi,
            wifiRssi = rssi,
            networkConnected = connected,
            agent = agent,
        )
        if (updated != snapshot) {
            snapshot = updated
            contentDescription = snapshot.accessibilityText()
            if (interactive) invalidate()
        }
    }

    private fun registerBattery() {
        if (batteryRegistered) return
        try {
            context.registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            batteryRegistered = true
        } catch (_: Exception) {}
        readBattery(null)
    }

    private fun readBattery(intent: Intent?) {
        val value = intent ?: try {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        } catch (_: Exception) { null } ?: return
        val level = value.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = value.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val status = value.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val plugged = value.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        val charging = plugged != 0 || status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val updated = snapshot.copy(batteryPercent = StatusLevels.batteryPercent(level, scale), charging = charging)
        if (updated != snapshot) {
            snapshot = updated
            contentDescription = snapshot.accessibilityText()
            if (interactive) invalidate()
        }
    }

    @Suppress("DEPRECATION")
    private fun startTelephony() {
        val manager = context.applicationContext.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager ?: return
        telephony = manager
        try {
            val listener = object : PhoneStateListener() {
                override fun onSignalStrengthsChanged(signalStrength: SignalStrength?) {
                    val level = signalStrength?.level?.coerceIn(0, 4) ?: 0
                    val updated = snapshot.copy(cellularLevel = level)
                    if (updated != snapshot) {
                        snapshot = updated
                        contentDescription = snapshot.accessibilityText()
                        if (interactive) invalidate()
                    }
                }
            }
            manager.listen(listener, PhoneStateListener.LISTEN_SIGNAL_STRENGTHS)
            signalListener = listener
        } catch (_: Throwable) {
            // Some vendor firmwares gate telephony listeners; the status strip still works without it.
        }
    }

    @Suppress("DEPRECATION")
    private fun stopTelephony() {
        val manager = telephony ?: return
        val listener = signalListener ?: return
        try { manager.listen(listener, PhoneStateListener.LISTEN_NONE) } catch (_: Exception) {}
        signalListener = null
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(resolveSize(dp(240), widthMeasureSpec), dp(HEIGHT_DP))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val h = height.toFloat()
        val cy = h / 2f
        val left = dp(16).toFloat()
        var right = width.toFloat() - dp(16)

        // Agent link: font-icon status dot plus a short label, anchored to the left.
        val agentColor = when (snapshot.agent) {
            AgentLinkState.ONLINE, AgentLinkState.READY, AgentLinkState.CONNECTING -> palette.accent
            AgentLinkState.UNCONFIGURED, AgentLinkState.TEST -> palette.warning
            AgentLinkState.OFFLINE, AgentLinkState.FAILED -> palette.error
        }
        textPaint.typeface = iconTypeface
        textPaint.textSize = dp(9).toFloat()
        textPaint.color = agentColor
        textPaint.textAlign = Paint.Align.LEFT
        val dotWidth = textPaint.measureText(IconFont.RECORD_DOT)
        canvas.drawText(IconFont.RECORD_DOT, left, baseline(cy), textPaint)
        textPaint.typeface = labelTypeface
        textPaint.textSize = dp(11).toFloat()
        textPaint.color = palette.primaryText
        canvas.drawText("Agent ${snapshot.agent.label}", left + dotWidth + dp(2), baseline(cy), textPaint)

        // Battery glyph and percentage.
        textPaint.textAlign = Paint.Align.RIGHT
        textPaint.textSize = dp(11).toFloat()
        textPaint.color = palette.primaryText
        val percent = "${snapshot.batteryPercent}%"
        canvas.drawText(percent, right, baseline(cy), textPaint)
        val batteryRight = right - textPaint.measureText(percent) - dp(3)
        val batteryGlyph = IconFont.batteryGlyph(snapshot.batteryPercent, snapshot.charging)
        textPaint.typeface = iconTypeface
        textPaint.textSize = dp(16).toFloat()
        textPaint.color = when {
            snapshot.charging -> palette.accent
            snapshot.batteryPercent <= 20 -> palette.error
            else -> palette.primaryText
        }
        canvas.drawText(batteryGlyph, batteryRight, baseline(cy), textPaint)
        right = batteryRight - textPaint.measureText(batteryGlyph) - dp(9)

        // Cellular glyph and 4G label.
        val cellularColor = if (snapshot.cellularLevel > 0) palette.primaryText else palette.secondaryText
        textPaint.typeface = labelTypeface
        textPaint.textSize = dp(11).toFloat()
        textPaint.textAlign = Paint.Align.RIGHT
        textPaint.color = cellularColor
        canvas.drawText("4G", right, baseline(cy), textPaint)
        val cellularIconRight = right - textPaint.measureText("4G") - dp(1)
        val cellularGlyph = IconFont.cellularGlyph(snapshot.cellularLevel)
        textPaint.typeface = iconTypeface
        textPaint.textSize = dp(16).toFloat()
        canvas.drawText(cellularGlyph, cellularIconRight, baseline(cy), textPaint)
        right = cellularIconRight - textPaint.measureText(cellularGlyph) - dp(9)

        // WiFi has its own fan glyph family, distinct from the cellular bars family.
        val wifiColor = if (snapshot.wifiConnected) palette.accent else palette.secondaryText
        textPaint.typeface = labelTypeface
        textPaint.textSize = dp(11).toFloat()
        textPaint.textAlign = Paint.Align.RIGHT
        textPaint.color = wifiColor
        canvas.drawText("WiFi", right, baseline(cy), textPaint)
        val wifiIconRight = right - textPaint.measureText("WiFi") - dp(1)
        val wifiGlyph = IconFont.wifiGlyph(snapshot.wifiConnected, snapshot.wifiRssi)
        textPaint.typeface = iconTypeface
        textPaint.textSize = dp(16).toFloat()
        textPaint.color = wifiColor
        canvas.drawText(wifiGlyph, wifiIconRight, baseline(cy), textPaint)

        paint.style = Paint.Style.FILL
        paint.color = palette.divider
        canvas.drawRect(dp(16).toFloat(), h - dp(0.7f), width - dp(16).toFloat(), h, paint)
    }

    private fun baseline(cy: Float): Float {
        val metrics = textPaint.fontMetrics
        return cy - (metrics.ascent + metrics.descent) / 2f
    }


    private fun dp(value: Int): Int = (value * density).toInt().coerceAtLeast(1)
    private fun dp(value: Float): Float = value * density

    companion object {
        const val HEIGHT_DP = 26
        private const val REFRESH_MS = 3_000L
    }
}
