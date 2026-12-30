package com.f300.aiptt

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.net.UnknownHostException
import java.security.MessageDigest
import javax.net.ssl.SSLException

/**
 * Validates the configured update-manifest URL before any network access. Returns a user-facing
 * error, or null when the URL is HTTPS or an explicit loopback HTTP test URL. This keeps the
 * friendly Chinese guidance for plain non-loopback HTTP instead of surfacing the platform's raw
 * "Cleartext HTTP traffic ... not permitted" exception from the HTTP stack.
 */
internal fun updateManifestUrlError(url: String): String? {
    val trimmed = url.trim()
    return when {
        trimmed.isBlank() -> "尚未配置更新地址。请在 config.json 中填写 updateUrl；离线时可请维护者通过电脑安装新版 APK。"
        !UpdateSigning.isSecureHttpUrl(trimmed) -> "更新地址必须使用 HTTPS（本机回环测试可用 HTTP）"
        else -> null
    }
}

/**
 * Maps update check/download failures to a short user-facing Chinese message. App-authored Chinese
 * messages (signature/manifest/checksum/version/etc.) pass through unchanged; platform exceptions
 * that used to leak raw English text (connection refused, DNS, TLS/certificate, cleartext) are
 * explained in plain language. The original exception is still available at the catch site if a
 * caller wants to log it.
 */
internal fun readableUpdateError(error: Throwable): String {
    val message = error.message ?: error.javaClass.simpleName
    return when {
        error is UnknownHostException || message.contains("Unable to resolve host", ignoreCase = true) ->
            "无法解析更新服务器地址，请检查网络或更新地址"
        error is SocketTimeoutException || message.contains("timed out", ignoreCase = true) || message.contains("timeout", ignoreCase = true) ->
            "网络超时，请检查 WiFi 后重试"
        error is SSLException || error.cause is SSLException || message.contains("SSL", ignoreCase = true) ||
            message.contains("Handshake", ignoreCase = true) || message.contains("certificate", ignoreCase = true) ->
            "与更新服务器的安全连接失败（TLS/证书校验未通过）"
        error is ConnectException || error is NoRouteToHostException || message.contains("Connection refused", ignoreCase = true) ||
            message.contains("Failed to connect", ignoreCase = true) ->
            "无法连接更新服务器，请检查 WiFi 或稍后重试"
        message.contains("Cleartext", ignoreCase = true) -> "更新地址必须使用 HTTPS（本机回环测试可用 HTTP）"
        else -> message.take(200)
    }
}

/** Signed release manifest installed beside the APK or served by the maintainer's update host. */
internal data class UpdateManifest(
    val versionCode: Int,
    val versionName: String,
    val apkUrl: String,
    val sha256: String,
    val size: Long,
    val notes: String,
    /** Signed optional fallback URLs, already resolved to absolute URLs. */
    val mirrors: List<String> = emptyList(),
) {
    /** Download order: primary first, then mirrors in manifest order. */
    val apkUrls: List<String> get() = listOf(apkUrl) + mirrors
}

internal object UpdateManifestParser {
    fun parse(
        json: String,
        manifestUrl: String,
        publicKeyPem: String = UpdateSigning.RELEASE_PUBLIC_KEY_PEM,
        keyRing: Map<String, String> = UpdateSigning.releaseKeyRing(),
    ): UpdateManifest {
        if (!UpdateSigning.isSecureHttpUrl(manifestUrl)) {
            throw IOException("更新清单地址必须使用 HTTPS（仅本机回环测试允许 HTTP）")
        }
        val root = try {
            JSONObject(json)
        } catch (error: Exception) {
            throw IOException("更新清单不是有效的 JSON")
        }
        val versionCode = root.optInt("versionCode", -1)
        val versionName = root.optString("versionName").trim()
        val apk = root.optString("apkUrl").trim()
        val sha256 = root.optString("sha256").trim().lowercase()
        val size = root.optLong("size", -1L)
        val notes = root.optString("notes").trim().take(300)
        val mirrorsRaw = mutableListOf<String>()
        val mirrorsJson = root.optJSONArray("mirrors")
        if (mirrorsJson != null) {
            if (mirrorsJson.length() > MAX_MIRRORS) throw IOException("更新清单中的备用更新地址过多（最多 $MAX_MIRRORS 个）")
            for (index in 0 until mirrorsJson.length()) {
                val value = mirrorsJson.optString(index, "").trim()
                if (value.isEmpty()) throw IOException("更新清单中的备用更新地址无效")
                mirrorsRaw += value
            }
        }
        if (versionCode <= 0) throw IOException("更新清单缺少有效的 versionCode")
        if (versionName.isBlank()) throw IOException("更新清单缺少 versionName")
        if (apk.isBlank()) throw IOException("更新清单缺少 apkUrl")
        if (!Regex("^[0-9a-f]{64}$").matches(sha256)) throw IOException("更新清单缺少有效的 SHA-256")
        if (size <= 0L) throw IOException("更新清单缺少有效的安装包大小")
        val signature = root.optString("signature").trim()
        if (signature.isEmpty()) throw IOException("更新清单缺少维护者签名")
        if (root.has("keyId")) {
            // Key-rotation-ready format: keyId selects an embedded key and the signature covers the
            // v2 canonical payload (which includes the keyId). Never fall back to v1 for a keyId
            // manifest, and never fall back to the default key for an unknown id.
            val keyId = root.optString("keyId", "").trim()
            if (!UpdateSigning.isValidKeyId(keyId)) throw IOException("更新清单中的签名密钥标识无效")
            val selectedKey = keyRing[keyId]
                ?: throw IOException("更新清单使用了当前版本尚未支持的签名密钥（keyId=$keyId）；请先升级到支持该密钥的版本")
            if (!UpdateSigning.verifyWithKeyId(keyId, versionCode, versionName, apk, sha256, size, notes, signature, selectedKey, mirrorsRaw)) {
                throw IOException("更新清单签名验证失败：内容可能被篡改或不是声谈官方发布")
            }
        } else if (!UpdateSigning.verify(versionCode, versionName, apk, sha256, size, notes, signature, publicKeyPem, mirrorsRaw)) {
            throw IOException("更新清单签名验证失败：内容可能被篡改或不是声谈官方发布")
        }
        val resolved = try {
            URI(manifestUrl).resolve(apk).toString()
        } catch (error: Exception) {
            throw IOException("更新清单中的 apkUrl 无效")
        }
        if (!UpdateSigning.isSecureHttpUrl(resolved)) {
            throw IOException("更新包地址必须使用 HTTPS（仅本机回环测试允许 HTTP）")
        }
        val resolvedMirrors = mutableListOf<String>()
        for (mirror in mirrorsRaw) {
            val mirrorResolved = try {
                URI(manifestUrl).resolve(mirror).toString()
            } catch (error: Exception) {
                throw IOException("更新清单中的备用更新地址无效")
            }
            if (!UpdateSigning.isSecureHttpUrl(mirrorResolved)) {
                throw IOException("备用更新包地址必须使用 HTTPS（仅本机回环测试允许 HTTP）")
            }
            if (mirrorResolved != resolved && mirrorResolved !in resolvedMirrors) resolvedMirrors += mirrorResolved
        }
        return UpdateManifest(versionCode, versionName, resolved, sha256, size, notes, resolvedMirrors)
    }

    const val MAX_MIRRORS = 8
}

/** Bounded, checksum-verified APK downloader. All callbacks are delivered on the main thread. */
internal class AppUpdater(private val context: Context, private val listener: Listener) {
    interface Listener {
        fun onUpdateChecking()
        fun onUpdateLatest(versionName: String, versionCode: Int)
        fun onUpdateAvailable(manifest: UpdateManifest)
        fun onUpdateProgress(percent: Int?, downloadedBytes: Long, totalBytes: Long)
        fun onUpdateDownloaded(file: File)
        fun onUpdateCheckFailed(message: String)
        fun onUpdateDownloadFailed(message: String)
    }

    private val handler = Handler(Looper.getMainLooper())
    private val executor = VoiceThreads.single("f300-updater", Process.THREAD_PRIORITY_BACKGROUND)
    @Volatile private var generation = 0
    @Volatile private var active: HttpURLConnection? = null
    @Volatile private var downloader: SegmentedUpdateDownloader? = null
    @Volatile private var released = false
    private var pending: UpdateManifest? = null

    fun check(manifestUrl: String, currentVersionCode: Int) {
        val url = manifestUrl.trim()
        val urlError = updateManifestUrlError(url)
        if (urlError != null) {
            listener.onUpdateCheckFailed(urlError)
            return
        }
        disconnectActive()
        val ticket = ++generation
        pending = null
        listener.onUpdateChecking()
        executor.execute {
            try {
                val text = fetchText(url, ticket)
                val manifest = UpdateManifestParser.parse(text, url)
                post(ticket) {
                    if (manifest.versionCode <= currentVersionCode) {
                        listener.onUpdateLatest(manifest.versionName, manifest.versionCode)
                    } else {
                        pending = manifest
                        listener.onUpdateAvailable(manifest)
                    }
                }
            } catch (error: Throwable) {
                if (ticket == generation) post(ticket) { listener.onUpdateCheckFailed(readableUpdateError(error)) }
            }
        }
    }

    fun download() {
        val manifest = pending ?: return
        val directory = File(context.getExternalFilesDir(null), "updates").apply { mkdirs() }
        if (!directory.isDirectory) { listener.onUpdateDownloadFailed("无法创建更新缓存目录"); return }
        val spaceError = UpdateDownloadPlan.freeSpaceError(directory.usableSpace, manifest.size)
        if (spaceError != null) { listener.onUpdateDownloadFailed(spaceError); return }
        disconnectActive()
        downloader?.cancel()
        ++generation
        listener.onUpdateProgress(0, 0L, manifest.size)
        val next = SegmentedUpdateDownloader(context, listener)
        downloader = next
        next.start(manifest)
    }

    private fun fetchText(url: String, ticket: Int): String {
        var connection: HttpURLConnection? = null
        try {
            connection = URL(url).openConnection() as HttpURLConnection
            active = connection
            connection.requestMethod = "GET"
            connection.connectTimeout = 8_000
            connection.readTimeout = 8_000
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("User-Agent", "ShengTan/${BuildConfig.VERSION_NAME}")
            val code = connection.responseCode
            if (code !in 200..299) throw IOException("读取更新清单失败：HTTP $code")
            val builder = StringBuilder()
            connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                val buffer = CharArray(2048)
                while (true) {
                    if (ticket != generation || released) throw IOException("更新已取消")
                    val count = reader.read(buffer)
                    if (count < 0) break
                    builder.append(buffer, 0, count)
                    if (builder.length > 64 * 1024) throw IOException("更新清单过大")
                }
            }
            return builder.toString()
        } finally {
            if (active === connection) active = null
            connection?.disconnect()
        }
    }

    fun cancel() {
        generation++
        downloader?.cancel()
        downloader = null
        disconnectActive()
    }

    fun release() {
        released = true
        cancel()
        executor.shutdownNow()
        handler.removeCallbacksAndMessages(null)
    }

    private fun disconnectActive() {
        try { active?.disconnect() } catch (_: Exception) {}
        active = null
    }

    private fun post(ticket: Int, block: () -> Unit) {
        handler.post { if (!released && ticket == generation) block() }
    }

}
