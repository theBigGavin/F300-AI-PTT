package com.f300.aiptt

import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Small append-only local audit trail for Kiosk exit attempts. One UTF-8 line per event:
 * `yyyy-MM-ddTHH:mm:ss.SSSZ|event|detail` in UTC, optionally followed by a fourth field
 * `boot=<BOOT_COUNT>;up=<elapsedRealtime>ms`. The wall-clock first field alone is not trusted
 * (the device clock can be changed); the monotonic boot counter + uptime anchor is supplied by
 * callers that have a Context and lets an operator order/compare events across wall-clock changes
 * and reboots. Stored in app-private files/ with owner-only permissions, bounded to [MAX_BYTES] by
 * dropping the oldest whole lines. Never receives a PIN; details are sanitised (newlines/pipes)
 * before writing. Failures are swallowed so auditing can never block the exit dialog or crash the
 * app.
 */
internal object KioskAuditLog {
    const val FILE_NAME = "kiosk_audit.log"
    const val MAX_BYTES = 64 * 1024
    private const val MAX_DETAIL_CHARS = 240

    @Synchronized
    fun record(
        file: File,
        event: String,
        detail: String = "",
        nowMs: Long = System.currentTimeMillis(),
        bootCount: Int? = null,
        elapsedMs: Long? = null,
    ) {
        try {
            val safeEvent = event.filter { it.isLetterOrDigit() || it == '_' }.take(32).ifEmpty { "event" }
            val safeDetail = detail.replace('\n', ' ').replace('\r', ' ').replace('|', '/').take(MAX_DETAIL_CHARS)
            val bootTag = bootClockTag(bootCount, elapsedMs)
            val fields = if (bootTag == null) "${formatUtc(nowMs)}|$safeEvent|$safeDetail" else "${formatUtc(nowMs)}|$safeEvent|$safeDetail|$bootTag"
            val line = "$fields\n".toByteArray(Charsets.UTF_8)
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

    /**
     * Monotonic audit anchor. [bootCount] is Settings.Global.BOOT_COUNT and [elapsedMs] is
     * SystemClock.elapsedRealtime() at the moment of the event; both include deep sleep. Returns
     * null when the caller has no valid context, preserving the legacy three-field line.
     */
    internal fun bootClockTag(bootCount: Int?, elapsedMs: Long?): String? =
        if (bootCount != null && elapsedMs != null && bootCount >= 0 && elapsedMs >= 0) {
            "boot=$bootCount;up=${elapsedMs}ms"
        } else {
            null
        }

    private fun harden(file: File) {
        file.setReadable(false, false); file.setReadable(true, true)
        file.setWritable(false, false); file.setWritable(true, true)
    }
}
