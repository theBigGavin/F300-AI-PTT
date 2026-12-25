package com.f300.aiptt

import android.content.Context
import java.io.File

/**
 * Writes `audit-anchor-report-status.json` into the app's external files directory (next to
 * `audit-anchor.json`, e.g. `/sdcard/Android/data/com.f300.aiptt/files/`), so operations can pull
 * the latest reporting outcome over adb without logcat/root. Contains no token, PEM, URL or anchor
 * body. Created only while remote reporting is active; removed when reporting is disabled.
 */
internal object AuditAnchorReportStatusStore {
    fun statusFile(context: Context): File? {
        val dir = context.getExternalFilesDir(null) ?: return null
        return File(dir, AuditAnchorReportStatus.FILE_NAME)
    }

    fun write(context: Context, status: AuditAnchorReportStatus.Status): Boolean {
        return try {
            val target = statusFile(context) ?: return false
            val dir = target.parentFile ?: return false
            if (!dir.isDirectory && !dir.mkdirs()) return false
            val temp = File(dir, target.name + ".tmp")
            temp.writeText(AuditAnchorReportStatus.toJson(status), Charsets.UTF_8)
            if (!temp.renameTo(target)) {
                target.delete()
                if (!temp.renameTo(target)) {
                    temp.delete()
                    return false
                }
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun clear(context: Context) {
        try {
            statusFile(context)?.delete()
            val dir = context.getExternalFilesDir(null) ?: return
            File(dir, AuditAnchorReportStatus.FILE_NAME + ".tmp").delete()
        } catch (_: Exception) {
        }
    }

    /** Reads the latest status file for display; null when reporting was never attempted/disabled or unreadable. */
    fun read(context: Context): AuditAnchorReportStatus.Status? {
        return try {
            val file = statusFile(context) ?: return null
            if (!file.isFile) return null
            AuditAnchorReportStatus.fromJson(file.readText(Charsets.UTF_8))
        } catch (_: Exception) {
            null
        }
    }
}
