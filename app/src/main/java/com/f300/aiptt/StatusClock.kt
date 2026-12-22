package com.f300.aiptt

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Pure 24-hour wall-clock formatting for the main status strip (JVM-testable, test time zones explicit). */
internal object StatusClock {
    fun format(nowMs: Long, timeZone: TimeZone = TimeZone.getDefault()): String =
        SimpleDateFormat("HH:mm", Locale.US).apply {
            this.timeZone = timeZone
        }.format(Date(nowMs))
}
