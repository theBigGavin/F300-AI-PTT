package com.f300.aiptt

import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Small append-only local audit trail for Kiosk exit attempts. One UTF-8 line per event:
 * `yyyy-MM-ddTHH:mm:ss.SSSZ|event|detail` in UTC. Stored in app-private files/ with owner-only
 * permissions, bounded to [MAX_BYTES] by dropping the oldest whole lines. Never receives a PIN;
 * details are sanitised (newlines/pipes) before writing. Failures are swallowed so auditing can
 * never block the exit dialog or crash the app.
 */
internal object KioskAuditLog {
    const val FILE_NAME = "kiosk_audit.log"
    const val MAX_BYTES = 64 * 1024
    private const val MAX_DETAIL_CHARS = 240

    @Synchronized
    fun record(file: File, event: String, detail: String = "", nowMs: Long = System.currentTimeMillis()) {
        try {
            val safeEvent = event.filter { it.isLetterOrDigit() || it == '_' }.take(32).ifEmpty { "event" }
            val safeDetail = detail.replace('\n', ' ').replace('\r', ' ').replace('|', '/').take(MAX_DETAIL_CHARS)
            val line = "${formatUtc(nowMs)}|$safeEvent|$safeDetail\n".toByteArray(Charsets.UTF_8)
            if (line.size > MAX_BYTES) return
            val parent = file.parentFile
            if (parent != null && !parent.exists()) parent.mkdirs()
            val existing = if (file.isFile) file.readBytes() else ByteArray(0)
            if (existing.size + line.size > MAX_BYTES) {
                val all = existing + line
                // Start at a whole-line boundary so the oldest retained record is never partial.
                var start = all.size - MAX_BYTES
                while (start < all.size && all[start] != '\n'.code.toByte()) start++
                if (start >= all.size) start = all.size - line.size
                val kept = all.copyOfRange(start, all.size)
                val temp = File(parent, "$FILE_NAME.tmp")
                temp.writeBytes(kept)
                harden(temp)
                if (temp.renameTo(file)) {
                    harden(file)
                } else {
                    temp.delete()
                    file.writeBytes(kept)
                    harden(file)
                }
            } else {
                FileOutputStream(file, true).use { it.write(line) }
                harden(file)
            }
        } catch (_: Throwable) {
            // Audit is best-effort; never influence authentication or the UI.
        }
    }

    internal fun formatUtc(ms: Long): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date(ms))

    private fun harden(file: File) {
        file.setReadable(false, false); file.setReadable(true, true)
        file.setWritable(false, false); file.setWritable(true, true)
    }
}
