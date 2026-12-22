package com.f300.aiptt

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Formats message timestamps for bubbles: HH:mm for messages from the same local day, and
 * MM-dd HH:mm for older/newer-day history. Unknown timestamps (legacy records with 0) render as
 * empty so old bubbles simply keep their previous appearance.
 */
internal object MessageClock {
    fun format(timeMs: Long, nowMs: Long = System.currentTimeMillis(), timeZone: TimeZone = TimeZone.getDefault()): String {
        if (timeMs <= 0L) return ""
        val pattern = if (sameDay(timeMs, nowMs, timeZone)) "HH:mm" else "MM-dd HH:mm"
        return SimpleDateFormat(pattern, Locale.US).apply { this.timeZone = timeZone }.format(Date(timeMs))
    }

    private fun sameDay(a: Long, b: Long, timeZone: TimeZone): Boolean {
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { this.timeZone = timeZone }
        return day.format(Date(a)) == day.format(Date(b))
    }
}
