package com.f300.aiptt

import android.content.Context
import java.io.File

/** R148: human-readable storage sizes used by the Storage Management screen and tests. */
internal fun formatStorageBytes(bytes: Long): String {
    val b = bytes.coerceAtLeast(0L)
    return when {
        b >= 1_073_741_824L -> String.format(java.util.Locale.US, "%.2f GB", b / 1_073_741_824.0)
        b >= 1_048_576L -> String.format(java.util.Locale.US, "%.2f MB", b / 1_048_576.0)
        b >= 1024L -> String.format(java.util.Locale.US, "%.1f KB", b / 1024.0)
        else -> "$b B"
    }
}

internal data class StorageCategory(
    val key: String,
    val label: String,
    val detail: String,
    val bytes: Long,
    val items: Int,
    val cleanable: Boolean,
)

internal data class StorageSnapshot(val categories: List<StorageCategory>, val totalBytes: Long, val cleanableBytes: Long)

/**
 * R148: F300-local storage audit and safe cleanup. Only app-owned, regenerable files are
 * deletable: downloaded DSH attachment copies, OTA download cache and the app temp cache.
 * Conversation history, agent pairing, audit chain and config/private keys are never deleted.
 */
internal object StorageManager {
    fun attachmentsDir(context: Context): File = File(context.filesDir, "attachments")

    fun updateDirs(context: Context): List<File> = buildList {
        context.getExternalFilesDir(null)?.let { add(File(it, "updates")) }
        add(File(context.filesDir, "updates"))
    }

    /** Recursive regular-file count and byte total; missing directories report empty. */
    fun stats(dir: File): Pair<Long, Int> {
        if (!dir.exists() || !dir.isDirectory) return 0L to 0
        var bytes = 0L
        var count = 0
        val stack = ArrayDeque<File>()
        stack.addLast(dir)
        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            val children = current.listFiles() ?: continue
            for (child in children) {
                if (child.isDirectory) stack.addLast(child)
                else if (child.isFile) {
                    bytes += child.length().coerceAtLeast(0L)
                    count++
                }
            }
        }
        return bytes to count
    }

    /** Deletes every child of [dir] (keeping the directory itself). Returns freed bytes. */
    fun clearChildren(dir: File): Long {
        if (!dir.exists() || !dir.isDirectory) return 0L
        val before = stats(dir).first
        for (child in dir.listFiles().orEmpty()) deleteRecursively(child)
        return (before - stats(dir).first).coerceAtLeast(0L)
    }

    private fun deleteRecursively(target: File) {
        if (target.isDirectory) {
            target.listFiles()?.forEach { deleteRecursively(it) }
        }
        runCatching { target.delete() }
    }

    fun inspect(context: Context): StorageSnapshot {
        val attachments = stats(attachmentsDir(context))
        val updateBytes = updateDirs(context).sumOf { stats(it).first }
        val updateItems = updateDirs(context).sumOf { stats(it).second }
        val cacheBytes = stats(context.cacheDir).first
        val cacheItems = stats(context.cacheDir).second
        val prefs = File(context.applicationInfo.dataDir, "shared_prefs")
        val conversationBytes = stats(prefs).first
        val conversationItems = stats(prefs).second
        val protectedBytes = stats(context.filesDir).first - attachments.first - stats(File(context.filesDir, "updates")).first
        val categories = listOf(
            StorageCategory("attachments", "会话附件", "声谈下载的 DSH 附件副本；清理不影响主机 DSH 会话", attachments.first, attachments.second, true),
            StorageCategory("updates", "更新缓存", "OTA 下载的 .part / .apk；安装完成或失败后都可安全清理", updateBytes, updateItems, true),
            StorageCategory("cache", "临时缓存", "应用临时目录；清理后按需自动重建", cacheBytes, cacheItems, true),
            StorageCategory("conversation", "对话与配对数据", "本地对话记录、已绑定 Agent 与令牌；保留，不在此清理", conversationBytes.coerceAtLeast(0L), conversationItems, false),
            StorageCategory("protected", "审计与配置", "Kiosk 审计链、私有配置、退出 PIN 策略；保留，不可清理", protectedBytes.coerceAtLeast(0L), 0, false),
        )
        return StorageSnapshot(
            categories = categories,
            totalBytes = categories.sumOf { it.bytes.coerceAtLeast(0L) },
            cleanableBytes = categories.filter { it.cleanable }.sumOf { it.bytes },
        )
    }

    fun clearAttachments(context: Context): Long = clearChildren(attachmentsDir(context))

    fun clearUpdateCache(context: Context): Long = updateDirs(context).sumOf { clearChildren(it) }

    fun clearTempCache(context: Context): Long = clearChildren(context.cacheDir)
}
