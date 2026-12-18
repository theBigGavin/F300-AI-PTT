package com.f300.aiptt

/** Preview pacing: keep at least as much idle time as the previous full-preview decode cost. */
internal object AsrPreviewPacing {
    const val MIN_IDLE_MS = 1_600L

    fun nextIdleMs(previousDecodeMs: Long): Long = maxOf(MIN_IDLE_MS, previousDecodeMs.coerceAtLeast(0L))
}
