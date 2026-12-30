package com.f300.aiptt

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

internal data class UpdateSegment(val index: Int, val start: Long, val length: Long)

/** Pure segment geometry and strict Range validation (JVM-testable). */
internal object UpdateSegmentPlan {
    const val DEFAULT_COUNT = 8
    fun ranges(totalSize: Long, count: Int = DEFAULT_COUNT): List<UpdateSegment> {
        if (totalSize <= 0L || count <= 0) return emptyList()
        val parts = minOf(count.toLong(), totalSize).toInt()
        val base = totalSize / parts
        val extra = totalSize % parts
        var cursor = 0L
        return (0 until parts).map { i ->
            val len = base + if (i < extra) 1L else 0L
            UpdateSegment(i, cursor, len).also { cursor += len }
        }
    }

    /** Validates exact inclusive `bytes from-to/total`; false means do not append anything. */
    fun matches(range: String?, expectedFrom: Long, expectedTo: Long, totalSize: Long): Boolean {
        val m = Regex("^bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)$").find(range.orEmpty().trim()) ?: return false
        val from = m.groupValues[1].toLongOrNull() ?: return false
        val to = m.groupValues[2].toLongOrNull() ?: return false
        val total = m.groupValues[3].toLongOrNull()
        return from == expectedFrom && to == expectedTo && (total == null || total == totalSize) && expectedFrom <= expectedTo
    }
}

/**
 * R201: segmented, persistent, automatic-retry OTA downloader.
 * Each segment is an independent HTTP Range stream appended to its own file. On any network
 * failure only the unfinished tail is requested again; a process restart resumes every segment
 * from its persisted length after validating the signed manifest's SHA-256/size identity.
 * Legacy single-file `.part` is adopted as segment 0 on first upgrade. The final APK is
 * assembled only after every byte is present and verified; no partial file is installed.
 */
internal class SegmentedUpdateDownloader(private val context: Context, private val listener: AppUpdater.Listener) {
    private val handler = Handler(Looper.getMainLooper())
    private val active = AtomicBoolean(true)
    private val connections = Collections.newSetFromMap(ConcurrentHashMap<HttpURLConnection, Boolean>())
    private val completed = AtomicLong(0L)
    private val lastReport = AtomicLong(0L)
    private val fatal = AtomicReference<Throwable?>(null)
    private val workers = AtomicInteger(0)
    @Volatile private var totalBytes: Long = 1L
    private var executor = Executors.newFixedThreadPool(UpdateSegmentPlan.DEFAULT_COUNT, ThreadFactory { r -> Thread(r, "f300-ota").apply { isDaemon = true } })

    fun start(manifest: UpdateManifest) {
        totalBytes = manifest.size.coerceAtLeast(1L)
        executor.execute {
            try { coordinate(manifest) } catch (error: Throwable) {
                if (active.get()) post { listener.onUpdateDownloadFailed(readableUpdateError(error)) }
            }
        }
    }

    fun cancel() {
        active.set(false)
        connections.forEach { try { it.disconnect() } catch (_: Throwable) {} }
        connections.clear()
        executor.shutdownNow()
    }

    private fun post(block: () -> Unit) { handler.post { if (active.get()) block() } }

    private fun coordinate(manifest: UpdateManifest) {
        val directory = File(context.getExternalFilesDir(null), "updates").apply { mkdirs() }
        val target = File(directory, UpdateFileProvider.APK_NAME)
        val legacy = File(directory, "${UpdateFileProvider.APK_NAME}.part")
        val assembled = File(directory, "${UpdateFileProvider.APK_NAME}.assembled")
        val meta = File(directory, "${UpdateFileProvider.APK_NAME}.part.meta")
        val key = "${manifest.sha256}:${manifest.size}"
        val ranges = UpdateSegmentPlan.ranges(manifest.size)
        if (ranges.isEmpty()) throw IOException("更新包大小无效")

        fun seg(i: Int) = File(directory, "${UpdateFileProvider.APK_NAME}.seg.$i")
        fun oldKey(): String = try {
            if (!meta.isFile) "" else {
                val text = meta.readText()
                if (text.trimStart().startsWith("{")) JSONObject(text).optString("key") else text
            }
        } catch (_: Throwable) { "" }
        if (oldKey() != key) {
            legacy.delete(); assembled.delete(); meta.delete()
            for (i in 0 until UpdateSegmentPlan.DEFAULT_COUNT) seg(i).delete()
        } else if (legacy.isFile && legacy.length() > 0L) {
            // Adopt previously verified-hash/size-matching single-stream partial as prefix of segment 0.
            if (legacy.length() <= ranges.first().length && !seg(0).exists()) legacy.renameTo(seg(0)) else legacy.delete()
        }
        meta.writeText(JSONObject().put("v", 2).put("key", key).put("count", ranges.size).put("size", manifest.size).toString())
        var initial = 0L
        for (r in ranges) {
            val f = seg(r.index)
            if (f.exists() && (f.length() > r.length || (r.index > 0 && f.length() == 0L))) f.delete()
            initial += if (f.isFile) f.length() else 0L
        }
        completed.set(initial)
        lastReport.set(SystemClock.elapsedRealtime())
        report()
        val urls = manifest.apkUrls
        for (r in ranges) {
            workers.incrementAndGet()
            executor.execute { worker(r, seg(r.index), urls, manifest) }
        }
        while (workers.get() > 0) {
            if (!active.get()) return
            val error = fatal.get()
            if (error != null) {
                connections.forEach { try { it.disconnect() } catch (_: Throwable) {} }
                executor.shutdownNow()
                throw error
            }
            Thread.sleep(80)
        }
        val error = fatal.get()
        if (error != null) throw error
        if (!active.get()) return
        // All bytes present. Verify before assembling/installing.
        if (ranges.any { seg(it.index).length() != it.length }) throw IOException("分段下载尚未完整")
        assembled.delete()
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(128 * 1024)
        FileOutputStream(assembled).use { output ->
            for (r in ranges) {
                if (!active.get()) { assembled.delete(); return }
                FileInputStream(seg(r.index)).use { input ->
                    while (true) {
                        val n = input.read(buffer); if (n < 0) break
                        output.write(buffer, 0, n); digest.update(buffer, 0, n)
                    }
                }
            }
            output.fd.sync()
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
        if (assembled.length() != manifest.size || actual != manifest.sha256) {
            assembled.delete()
            for (r in ranges) seg(r.index).delete()
            meta.delete()
            throw IOException("更新包 SHA-256 校验失败，已丢弃下载文件")
        }
        @Suppress("DEPRECATION")
        val archive = context.packageManager.getPackageArchiveInfo(assembled.absolutePath, 0)
        if (archive == null || archive.packageName != context.packageName || archive.versionCode != manifest.versionCode) {
            assembled.delete()
            throw IOException("更新包版本不一致：清单 ${manifest.versionCode}，安装包 ${archive?.versionCode ?: "未知"}")
        }
        if (target.exists()) target.delete()
        if (!assembled.renameTo(target)) { assembled.delete(); throw IOException("无法保存更新包") }
        for (r in ranges) seg(r.index).delete()
        legacy.delete(); meta.delete()
        report(force = true)
        post { listener.onUpdateDownloaded(target) }
    }

    private fun worker(segment: UpdateSegment, file: File, urls: List<String>, manifest: UpdateManifest) {
        var urlIndex = 0
        var failures = 0
        var lastReported = 0L
        try {
            while (active.get()) {
                var conn: HttpURLConnection? = null
                try {
                    var have = if (file.isFile) file.length() else 0L
                    if (have > segment.length) { file.delete(); completed.addAndGet(-lastReported); lastReported = 0L; have = 0L }
                    if (have == segment.length) return
                    val from = segment.start + have
                    val to = segment.start + segment.length - 1L
                    val url = urls[urlIndex % urls.size]
                    conn = (URL(url).openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"; connectTimeout = 15_000; readTimeout = 30_000
                        instanceFollowRedirects = true
                        setRequestProperty("User-Agent", "ShengTan/${BuildConfig.VERSION_NAME}")
                        setRequestProperty("Accept-Encoding", "identity")
                        setRequestProperty("Range", "bytes=$from-$to")
                    }
                    if (!active.get()) { conn.disconnect(); return }
                    connections.add(conn)
                    val code = conn.responseCode
                    if (code == 206) {
                        if (!UpdateSegmentPlan.matches(conn.getHeaderField("Content-Range"), from, to, manifest.size)) {
                            throw IOException("分段响应范围不匹配")
                        }
                        val input = conn.inputStream
                        val output = FileOutputStream(file, true)
                        try {
                            val buffer = ByteArray(32 * 1024)
                            while (active.get()) {
                                val n = input.read(buffer)
                                if (n < 0) break
                                if (n == 0) continue
                                if (have + n > segment.length) throw IOException("分段超出边界")
                                output.write(buffer, 0, n)
                                have += n; lastReported += n; completed.addAndGet(n.toLong())
                                report()
                            }
                            output.flush()
                            if (active.get() && have < segment.length) throw IOException("连接中断，自动续传")
                        } finally { try { output.close() } catch (_: Throwable) {}; try { input.close() } catch (_: Throwable) {} }
                        failures = 0
                    } else if (code == 416 && have > 0L) {
                        // Server no longer accepts old offset: reset this segment only, others stay.
                        completed.addAndGet(-have); lastReported = 0L; file.delete()
                        throw IOException("Range offset 已变化，重新分段")
                    } else {
                        throw IOException("下载失败：HTTP $code")
                    }
                } catch (error: Throwable) {
                    if (!active.get() || error is InterruptedException) return
                    failures++
                    if (failures % 3 == 0) urlIndex++
                    val delay = minOf(500L * failures, 5000L).coerceAtLeast(500L)
                    try { Thread.sleep(delay) } catch (_: InterruptedException) { return }
                } finally {
                    conn?.let { connections.remove(it); try { it.disconnect() } catch (_: Throwable) {} }
                }
            }
        } catch (error: Throwable) {
            if (active.get()) fatal.compareAndSet(null, error)
        } finally { workers.decrementAndGet() }
    }

    private fun report(force: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        val last = lastReport.get()
        if (!force && now - last < 180L) return
        if (!lastReport.compareAndSet(last, now) && !force) return
        val done = completed.get().coerceIn(0L, Long.MAX_VALUE)
        val total = totalBytes
        val percent = ((done * 100L) / total).toInt().coerceIn(0, 100)
        post { listener.onUpdateProgress(percent, done, total) }
    }
}
