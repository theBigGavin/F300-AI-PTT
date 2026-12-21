package com.f300.aiptt

/**
 * Bounded exponential backoff for the on-device embedded frpc supervisor. Kept pure so the JVM
 * tests can pin the delay ladder and cap without starting a process.
 */
internal object FrpRestartPolicy {
    const val MAX_ATTEMPT_INDEX = 4
    private val DELAYS_MS = longArrayOf(1_000L, 2_000L, 4_000L, 8_000L, 15_000L)

    fun delayMs(attempt: Int): Long = DELAYS_MS[attempt.coerceIn(0, MAX_ATTEMPT_INDEX)]

    fun nextAttempt(attempt: Int): Int = (attempt.coerceAtLeast(0) + 1).coerceAtMost(MAX_ATTEMPT_INDEX)
}
