package com.f300.aiptt

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.net.wifi.ScanResult
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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
import android.widget.Toast

/**
 * R142: native in-app WiFi page for the F300 kiosk.
 *
 * The stock Android 7 WiFi screen is a separate Settings task with no on-screen back control on
 * this ROM; launching it from the kiosk stranded users (field report 2026-12-25). This page keeps
 * the whole flow inside ShengTan: scan nearby networks (optional; needs location permission, which
 * a Device Owner build grants itself), list saved networks, connect by tapping a network or by
 * typing SSID + password, and return to the voice main screen with one tap. Kiosk lock task stays
 * on our own task throughout.
 *
 * F300 runs Android 7.1 (API 25/28 target), where WifiManager.addNetwork/updateNetwork/
 * enableNetwork are still available to a Device Owner with CHANGE_WIFI_STATE. WPA/WPA2-PSK and
 * open networks are supported; WPA3-only (SAE without PSK) and enterprise EAP are rejected with a
 * clear message instead of hanging. Passwords are only put into WifiConfiguration and are never
 * logged, audited, or written to app preferences.
 */
class TeWifiActivity : Activity() {
    private lateinit var ui: TeUiKit
    private lateinit var palette: TePalette
    private lateinit var rootView: LinearLayout
    private lateinit var content: LinearLayout
    private lateinit var statusView: TextView
    private lateinit var networksBox: LinearLayout
    private lateinit var ssidInput: EditText
    private lateinit var passwordInput: EditText
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var wifi: WifiManager
    private var receiverRegistered = false
    private var connecting = false
    private var connectGeneration = 0
    private var statusOverride: String? = null
    private var statusIsError = false

    private data class WifiEntry(
        val ssid: String,
        val secured: Boolean,
        val level: Int,
        val saved: Boolean,
        val networkId: Int,
        val capabilities: String,
    )

    private val scanReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == WifiManager.SCAN_RESULTS_AVAILABLE_ACTION) {
                handler.removeCallbacks(scanTimeout)
                renderNetworks()
            }
        }
    }

    private val scanTimeout = Runnable {
        if (statusOverride == null) renderNetworks()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        palette = TePalettes.of(this)
        ui = TeUiKit(this, palette)
        wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        rootView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ui.pageBackground()
            tag = "te-wifi"
        }
        rootView.addView(ui.header("连接 WiFi", "F300 WIFI", "", onBack = { finish() }))
        val scrollView = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(16), 0, ui.dp(16), ui.dp(20))
        }
        scrollView.addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        rootView.addView(scrollView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        content.addView(ui.txt(
            "在声谈内直接选择热点或输入名称/密码，连接后点「返回声谈」即可继续使用，无需进入系统设置。",
            12.5f, palette.onPageSoft, true,
        ).apply { setPadding(0, ui.dp(2), 0, ui.dp(10)) })

        statusView = ui.txt("正在检查网络…", 14f, palette.onPage, true).apply {
            setPadding(ui.dp(2), ui.dp(2), ui.dp(2), ui.dp(10))
            contentDescription = "WiFi 连接状态"
        }
        content.addView(statusView)

        val scanRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val scanButton = ui.textButton("扫描附近 WiFi", primary = true) { startScan() }
        scanButton.layoutParams = LinearLayout.LayoutParams(0, ui.dp(48), 1f)
        scanRow.addView(scanButton)
        scanRow.addView(View(this), LinearLayout.LayoutParams(ui.dp(8), 1))
        val refreshButton = ui.textButton("刷新列表") { renderNetworks(); refreshStatus() }
        refreshButton.layoutParams = LinearLayout.LayoutParams(0, ui.dp(48), 1f)
        scanRow.addView(refreshButton)
        content.addView(scanRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ui.dp(10) })

        content.addView(ui.txt("附近与已保存的 WiFi", 13f, palette.onPage, true).apply { setPadding(0, ui.dp(4), 0, ui.dp(6)) })
        networksBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(networksBox)
        content.addView(ui.txt(
            "点按已保存网络可直接连接；点按新网络输入密码。未发现热点时可手动输入。",
            11.5f, palette.muted,
        ).apply { setPadding(0, ui.dp(4), 0, ui.dp(14)) })

        content.addView(ui.txt("手动连接", 13f, palette.onPage, true).apply { setPadding(0, ui.dp(4), 0, ui.dp(6)) })
        ssidInput = makeInput("热点名称（SSID）", password = false)
        content.addView(ssidInput, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ui.dp(8) })
        passwordInput = makeInput("密码（开放网络留空）", password = true)
        content.addView(passwordInput, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ui.dp(10) })
        val connectButton = ui.textButton("连接此 WiFi", primary = true) {
            connectManual(ssidInput.text.toString(), passwordInput.text.toString())
        }
        content.addView(connectButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(50)))
        content.addView(ui.txt(
            "支持 WPA/WPA2 个人热点与开放网络；WPA3 专用或企业认证网络请改用兼容热点。扫描附近 WiFi 需要定位权限（设备所有者版本会自动授予，仅用于列出热点）。",
            11.5f, palette.muted,
        ).apply { setPadding(0, ui.dp(9), 0, ui.dp(14)) })

        val homeButton = ui.textButton("返回声谈", primary = false) { goHome() }
        content.addView(homeButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(50)))

        setContentView(rootView)
        FontScale.apply(rootView, AppPreferences.font(this).scale)
    }

    private fun makeInput(hint: String, password: Boolean): EditText = EditText(this).apply {
        this.hint = hint
        textSize = 15f
        setTextColor(palette.onCard)
        setHintTextColor(palette.muted)
        setSingleLine(true)
        inputType = if (password) {
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        } else {
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        }
        background = ui.rounded(palette.card, 14, palette.cardStroke)
        setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12))
        contentDescription = hint
        if (password) typeface = Typeface.MONOSPACE
    }

    override fun onResume() {
        super.onResume()
        if (!::rootView.isInitialized) return
        if (AppPreferences.kioskEnabled(this)) KioskController.enter(this)
        if (!receiverRegistered) {
            try {
                registerReceiver(scanReceiver, IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION))
                receiverRegistered = true
            } catch (_: Throwable) {
            }
        }
        renderNetworks()
        refreshStatus()
    }

    override fun onPause() {
        if (receiverRegistered) {
            try { unregisterReceiver(scanReceiver) } catch (_: Throwable) {}
            receiverRegistered = false
        }
        super.onPause()
    }

    override fun onDestroy() {
        connectGeneration++
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && AppPreferences.kioskEnabled(this)) KioskController.applySystemUi(this, true)
    }

    // --- status -------------------------------------------------------------

    private fun currentSsid(): String? {
        return try {
            val connected = (getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).activeNetworkInfo?.let { it.isConnected && it.type == ConnectivityManager.TYPE_WIFI } == true
            if (!connected) return null
            val raw = wifi.connectionInfo?.ssid ?: return null
            val ssid = unquote(raw)
            ssid.takeIf { it.isNotBlank() && !it.contains("<unknown", ignoreCase = true) }
        } catch (_: Throwable) {
            null
        }
    }

    private fun refreshStatus() {
        if (!::statusView.isInitialized) return
        val current = currentSsid()
        val text = statusOverride ?: when {
            connecting -> "正在连接…"
            current != null -> "当前已连接：$current"
            wifi.isWifiEnabled -> "WiFi 已开启，当前未连接"
            else -> "WiFi 已关闭"
        }
        statusView.text = text
        statusView.contentDescription = "WiFi 连接状态：$text"
        statusView.setTextColor(if (statusIsError) palette.danger else if (current != null) palette.tealInk else palette.onPage)
    }

    private fun setStatus(message: String, error: Boolean = false) {
        statusOverride = message
        statusIsError = error
        refreshStatus()
    }

    private fun clearStatus() {
        statusOverride = null
        statusIsError = false
        refreshStatus()
    }

    // --- permissions / scan -------------------------------------------------

    private fun ensureScanPermission(): Boolean {
        val fine = Manifest.permission.ACCESS_FINE_LOCATION
        val coarse = Manifest.permission.ACCESS_COARSE_LOCATION
        if (checkSelfPermission(fine) == PackageManager.PERMISSION_GRANTED) return true
        try {
            val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
            if (dpm.isDeviceOwnerApp(packageName)) {
                val admin = ComponentName(this, KioskDeviceAdminReceiver::class.java)
                dpm.setPermissionGrantState(admin, packageName, fine, DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED)
                dpm.setPermissionGrantState(admin, packageName, coarse, DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED)
            }
        } catch (_: Throwable) {
        }
        if (checkSelfPermission(fine) == PackageManager.PERMISSION_GRANTED) return true
        try { requestPermissions(arrayOf(fine, coarse), REQ_SCAN_PERMISSION) } catch (_: Throwable) {}
        return false
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_SCAN_PERMISSION) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) startScan()
            else setStatus("未授予定位权限，无法扫描附近 WiFi；可在下方手动输入热点名称和密码。", error = true)
        }
    }

    /** Android 6-9 only return scan results when location is enabled; try to switch it on as Device Owner. */
    private fun ensureLocationEnabledForScan() {
        try {
            val mode = Settings.Secure.getInt(contentResolver, Settings.Secure.LOCATION_MODE, 0)
            if (mode != 0) return
            val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
            if (!dpm.isDeviceOwnerApp(packageName)) return
            val admin = ComponentName(this, KioskDeviceAdminReceiver::class.java)
            val viaDpm = runCatching {
                val method = dpm.javaClass.getMethod("setSecureSetting", ComponentName::class.java, String::class.java, String::class.java)
                method.invoke(dpm, admin, Settings.Secure.LOCATION_MODE, Settings.Secure.LOCATION_MODE_HIGH_ACCURACY.toString())
            }.isSuccess
            if (!viaDpm) {
                runCatching { Settings.Secure.putInt(contentResolver, Settings.Secure.LOCATION_MODE, Settings.Secure.LOCATION_MODE_HIGH_ACCURACY) }
            }
        } catch (_: Throwable) {
        }
    }

    private fun startScan() {
        if (connecting) return
        if (!wifi.isWifiEnabled) {
            try { wifi.isWifiEnabled = true } catch (_: Throwable) {}
        }
        if (!ensureScanPermission()) {
            setStatus("正在请求定位权限以扫描附近 WiFi；也可直接在下方手动输入热点名称和密码。")
            return
        }
        ensureLocationEnabledForScan()
        statusOverride = null
        statusIsError = false
        try {
            val started = wifi.startScan()
            setStatus(if (started) "正在扫描附近 WiFi…" else "正在刷新最近的扫描结果…")
            handler.removeCallbacks(scanTimeout)
            handler.postDelayed(scanTimeout, 3200L)
        } catch (error: Throwable) {
            setStatus("无法扫描附近 WiFi（${error.javaClass.simpleName}）；请在下方手动输入热点名称和密码。", error = true)
        }
    }

    // --- rendering ----------------------------------------------------------

    private fun renderNetworks() {
        if (!::networksBox.isInitialized) return
        networksBox.removeAllViews()
        val current = currentSsid()
        val saved = LinkedHashMap<String, WifiEntry>()
        try {
            wifi.configuredNetworks.orEmpty().forEach { config ->
                val ssid = unquote(config.SSID ?: "")
                if (ssid.isNotBlank()) {
                    val secured = !config.allowedKeyManagement.get(WifiConfiguration.KeyMgmt.NONE)
                    saved[ssid] = WifiEntry(ssid, secured, 0, true, config.networkId, if (secured) "WPA/WPA2" else "OPEN")
                }
            }
        } catch (_: Throwable) {
        }
        val scanned = LinkedHashMap<String, WifiEntry>()
        try {
            wifi.scanResults.orEmpty().forEach { result ->
                val ssid = result.SSID?.trim().orEmpty()
                if (ssid.isBlank()) return@forEach
                val existing = scanned[ssid]
                if (existing == null || result.level > existing.level) {
                    val caps = result.capabilities.orEmpty()
                    scanned[ssid] = WifiEntry(ssid, requiresPassword(caps), result.level, saved.containsKey(ssid), saved[ssid]?.networkId ?: -1, caps)
                }
            }
        } catch (_: Throwable) {
        }
        val merged = ArrayList<WifiEntry>()
        val seen = HashSet<String>()
        if (current != null) {
            val cur = scanned[current] ?: saved[current] ?: WifiEntry(current, true, 0, true, -1, "")
            merged.add(cur); seen.add(current)
        }
        saved.values.filter { it.ssid !in seen }.sortedBy { it.ssid.lowercase() }.forEach { merged.add(it); seen.add(it.ssid) }
        scanned.values.filter { it.ssid !in seen }.sortedByDescending { it.level }.forEach { merged.add(it); seen.add(it.ssid) }
        if (merged.isEmpty()) {
            networksBox.addView(ui.txt(
                "未发现附近 WiFi。点上方「扫描附近 WiFi」重试，或直接在下方手动输入热点名称和密码。",
                12.5f, palette.onPageSoft,
            ).apply { setPadding(ui.dp(4), ui.dp(8), ui.dp(4), ui.dp(8)) })
            return
        }
        merged.forEach { entry -> networksBox.addView(networkRow(entry, entry.ssid == current)) }
    }

    private fun networkRow(entry: WifiEntry, current: Boolean): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = ui.pressed(palette.card, palette.inset, 16, palette.cardStroke)
            setPadding(ui.dp(14), ui.dp(11), ui.dp(14), ui.dp(11))
            isClickable = true
            isFocusable = true
            minimumHeight = ui.dp(52)
        }
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        left.addView(ui.txt(entry.ssid, 16f, palette.onCard, true))
        val detail = buildString {
            if (current) append("已连接")
            else if (entry.saved) append("已保存")
            else append(signalLabel(entry.level))
            if (!current) {
                if (isNotEmpty()) append(" · ")
                append(if (entry.saved) "点按连接" else if (entry.secured) "加密 · 点按输入密码" else "开放 · 点按连接")
            }
        }
        left.addView(ui.txt(detail, 11.5f, if (current) palette.tealInk else palette.muted, current).apply { setPadding(0, ui.dp(3), 0, 0) })
        row.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(ui.txt(if (current) "✓" else "›", 20f, if (current) palette.tealInk else palette.muted, true).apply {
            setPadding(ui.dp(8), 0, 0, 0)
        })
        row.contentDescription = "WiFi ${entry.ssid}，${if (current) "已连接" else if (entry.saved) "已保存，点按连接" else if (entry.secured) "加密，点按输入密码" else "开放，点按连接"}"
        row.setOnClickListener { onNetworkTapped(entry) }
        row.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ui.dp(7) }
        return row
    }

    private fun onNetworkTapped(entry: WifiEntry) {
        if (connecting) { setStatus("正在连接中，请稍候…"); return }
        if (entry.ssid == currentSsid()) { setStatus("已连接：${entry.ssid}"); return }
        if (entry.saved && entry.networkId >= 0) {
            startConnect(entry.ssid, entry.networkId)
            return
        }
        val caps = entry.capabilities.uppercase()
        if (caps.contains("SAE") && !caps.contains("PSK") && !caps.contains("WPA")) {
            setStatus("「${entry.ssid}」是 WPA3 专用热点，F300 仅支持 WPA/WPA2；请改用 WPA2 兼容热点。", error = true)
            return
        }
        if (caps.contains("EAP") && !caps.contains("PSK")) {
            setStatus("「${entry.ssid}」需要企业认证，暂不支持；请改用个人热点（WPA/WPA2）。", error = true)
            return
        }
        if (!entry.secured) {
            connectNew(entry.ssid, "", open = true)
        } else {
            askPassword(entry.ssid)
        }
    }

    private fun askPassword(ssid: String) {
        val input = makeInput("WiFi 密码（至少 8 位）", password = true)
        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0)
        }
        wrapper.addView(ui.txt("连接「$ssid」", 13f, palette.onPage, true).apply { setPadding(0, 0, 0, ui.dp(8)) })
        wrapper.addView(input)
        val dialog = AlertDialog.Builder(this)
            .setTitle("输入 WiFi 密码")
            .setView(wrapper)
            .setPositiveButton("连接", null)
            .setNegativeButton("取消", null)
            .create()
        dialog.show()
        TeDialogs.scale(dialog, this)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val password = input.text.toString()
            if (password.length < 8) {
                setStatus("WPA/WPA2 密码至少 8 位；开放网络请在列表中直接点按。", error = true)
                Toast.makeText(this, "密码至少 8 位", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            dialog.dismiss()
            connectNew(ssid, password, open = false)
        }
        input.requestFocus()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
    }

    // --- connecting ---------------------------------------------------------

    private fun connectManual(rawSsid: String, rawPassword: String) {
        if (connecting) { setStatus("正在连接中，请稍候…"); return }
        val ssid = rawSsid.trim()
        if (ssid.isEmpty()) { setStatus("请先输入热点名称（SSID）。", error = true); return }
        val password = rawPassword
        if (password.isEmpty()) {
            connectNew(ssid, "", open = true)
        } else {
            if (password.length < 8) { setStatus("WPA/WPA2 密码至少 8 位；开放网络请将密码留空。", error = true); return }
            connectNew(ssid, password, open = false)
        }
    }

    private fun connectNew(ssid: String, password: String, open: Boolean) {
        val config = WifiConfiguration()
        config.SSID = quote(ssid)
        if (open) {
            config.allowedKeyManagement.clear()
            config.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE)
            config.allowedAuthAlgorithms.clear()
            config.preSharedKey = null
        } else {
            config.allowedKeyManagement.clear()
            config.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.WPA_PSK)
            config.allowedAuthAlgorithms.clear()
            config.allowedProtocols.clear()
            config.allowedProtocols.set(WifiConfiguration.Protocol.WPA)
            config.allowedProtocols.set(WifiConfiguration.Protocol.RSN)
            config.allowedPairwiseCiphers.clear()
            config.allowedPairwiseCiphers.set(WifiConfiguration.PairwiseCipher.TKIP)
            config.allowedPairwiseCiphers.set(WifiConfiguration.PairwiseCipher.CCMP)
            config.allowedGroupCiphers.clear()
            config.allowedGroupCiphers.set(WifiConfiguration.GroupCipher.TKIP)
            config.allowedGroupCiphers.set(WifiConfiguration.GroupCipher.CCMP)
            config.preSharedKey = quote(password)
        }
        val netId = try {
            var id = -1
            val existing = wifi.configuredNetworks?.firstOrNull { unquote(it.SSID ?: "") == ssid }
            if (existing != null) {
                config.networkId = existing.networkId
                id = wifi.updateNetwork(config)
            }
            if (id == -1) id = wifi.addNetwork(config)
            @Suppress("DEPRECATION")
            runCatching { wifi.saveConfiguration() }
            id
        } catch (error: SecurityException) {
            setStatus("缺少修改 WiFi 的权限（${error.javaClass.simpleName}）；请确认安装包包含 CHANGE_WIFI_STATE。", error = true)
            return
        } catch (error: Throwable) {
            setStatus("保存 WiFi 配置失败：${error.javaClass.simpleName}", error = true)
            return
        }
        if (netId == -1) {
            setStatus("系统未接受该 WiFi 配置（请检查热点名称/密码，或该热点加密方式不受支持）。", error = true)
            return
        }
        passwordInput.setText("")
        startConnect(ssid, netId)
    }

    private fun startConnect(ssid: String, networkId: Int) {
        connecting = true
        val generation = ++connectGeneration
        statusOverride = null
        statusIsError = false
        setStatus("正在连接 $ssid …")
        renderNetworks()
        try {
            if (!wifi.isWifiEnabled) wifi.isWifiEnabled = true
            wifi.enableNetwork(networkId, true)
            wifi.reconnect()
        } catch (error: Throwable) {
            connecting = false
            setStatus("连接 $ssid 失败：${error.javaClass.simpleName}", error = true)
            renderNetworks()
            return
        }
        pollConnection(generation, ssid, 0)
    }

    private fun pollConnection(generation: Int, ssid: String, attempt: Int) {
        handler.postDelayed({
            if (generation != connectGeneration || isDestroyed) return@postDelayed
            if (currentSsid() == ssid) {
                connecting = false
                statusOverride = null
                statusIsError = false
                renderNetworks()
                refreshStatus()
                Toast.makeText(this, "已连接 $ssid", Toast.LENGTH_SHORT).show()
                return@postDelayed
            }
            if (attempt >= 24) {
                connecting = false
                setStatus("连接 $ssid 未成功：请检查密码、热点是否开启/在范围内，或改用手动输入重试。", error = true)
                renderNetworks()
                return@postDelayed
            }
            pollConnection(generation, ssid, attempt + 1)
        }, 500L)
    }

    private fun goHome() {
        try {
            startActivity(
                Intent(this, MainActivity::class.java).addFlags(
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP,
                ),
            )
        } catch (_: Throwable) {
        }
        finish()
    }

    // --- helpers ------------------------------------------------------------

    private fun requiresPassword(capabilities: String): Boolean {
        val caps = capabilities.uppercase()
        return caps.contains("WPA") || caps.contains("WEP") || caps.contains("SAE") || caps.contains("PSK") || caps.contains("EAP") || caps.contains("WAPI")
    }

    private fun signalLabel(level: Int): String = when {
        level >= -55 -> "信号强"
        level >= -68 -> "信号良好"
        level >= -80 -> "信号一般"
        else -> "信号弱"
    }

    private fun quote(value: String): String = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private fun unquote(value: String): String {
        val v = value.trim()
        return if (v.length >= 2 && v.startsWith("\"") && v.endsWith("\"")) v.substring(1, v.length - 1) else v
    }

    companion object {
        private const val REQ_SCAN_PERMISSION = 14201
    }
}
