package com.f300.aiptt

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import org.json.JSONObject
import java.io.File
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
        if (!UpdateSigning.verify(versionCode, versionName, apk, sha256, size, notes, signature, publicKeyPem, mirrorsRaw)) {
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
        if (!directory.isDirectory) {
            listener.onUpdateDownloadFailed("无法创建更新缓存目录")
            return
        }
        val target = File(directory, UpdateFileProvider.APK_NAME)
        val temporary = File(directory, "${UpdateFileProvider.APK_NAME}.part")
        val ticket = ++generation
        listener.onUpdateProgress(0, 0L, manifest.size)
        executor.execute {
            val urls = manifest.apkUrls
            var lastError: Throwable? = null
            for ((index, url) in urls.withIndex()) {
                var connection: HttpURLConnection? = null
                try {
                    if (ticket != generation || released) return@execute
                    connection = URL(url).openConnection() as HttpURLConnection
                    active = connection
                    connection.requestMethod = "GET"
                    connection.connectTimeout = 15_000
                    connection.readTimeout = 30_000
                    connection.instanceFollowRedirects = true
                    connection.setRequestProperty("User-Agent", "ShengTan/${BuildConfig.VERSION_NAME}")
                    val code = connection.responseCode
                    if (code !in 200..299) throw IOException("下载失败：HTTP $code")
                    val digest = MessageDigest.getInstance("SHA-256")
                    var downloaded = 0L
                    var lastReport = 0L
                    connection.inputStream.use { input ->
                        FileOutputStream(temporary).use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                if (ticket != generation || released) throw IOException("更新已取消")
                                val count = input.read(buffer)
                                if (count < 0) break
                                output.write(buffer, 0, count)
                                digest.update(buffer, 0, count)
                                downloaded += count
                                if (downloaded > manifest.size) throw IOException("更新包大小超出清单声明")
                                val now = SystemClock.elapsedRealtime()
                                if (now - lastReport >= 180L) {
                                    lastReport = now
                                    val percent = ((downloaded * 100L) / manifest.size).toInt().coerceIn(0, 100)
                                    post(ticket) { listener.onUpdateProgress(percent, downloaded, manifest.size) }
                                }
                            }
                        }
                    }
                    if (downloaded != manifest.size) {
                        throw IOException("更新包大小不一致：收到 $downloaded 字节，清单声明 ${manifest.size} 字节")
                    }
                    val actual = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
                    if (actual != manifest.sha256) throw IOException("更新包 SHA-256 校验失败，已丢弃下载文件")
                    if (target.exists() && !target.delete()) throw IOException("无法替换旧的更新缓存")
                    if (!temporary.renameTo(target)) throw IOException("无法保存更新包")
                    @Suppress("DEPRECATION")
                    val archive = context.packageManager.getPackageArchiveInfo(target.absolutePath, 0)
                    if (archive == null || archive.packageName != context.packageName) {
                        target.delete()
                        throw IOException("更新包不是声谈安装包")
                    }
                    @Suppress("DEPRECATION")
                    val archiveCode = archive.versionCode
                    if (archiveCode != manifest.versionCode) {
                        target.delete()
                        throw IOException("更新包版本不一致：清单 ${manifest.versionCode}，安装包 $archiveCode")
                    }
                    post(ticket) { listener.onUpdateDownloaded(target) }
                    return@execute
                } catch (error: Throwable) {
                    // A failed primary/mirror attempt must not leave a partial .part file behind;
                    // the next signed URL (if any) starts a fresh download. Corrupt or incomplete
                    // mirror content (size/SHA/version mismatch) also falls through to the next URL.
                    temporary.delete()
                    lastError = error
                    if (ticket != generation || released) return@execute
                    if (index < urls.lastIndex) {
                        post(ticket) { listener.onUpdateProgress(0, 0L, manifest.size) }
                    }
                } finally {
                    if (active === connection) active = null
                    connection?.disconnect()
                }
            }
            if (ticket == generation && !released) {
                val base = readableUpdateError(lastError ?: IOException("没有可用的更新源"))
                val message = if (urls.size > 1) "$base（已尝试 ${urls.size} 个更新源）" else base
                post(ticket) { listener.onUpdateDownloadFailed(message) }
            }
        }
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
