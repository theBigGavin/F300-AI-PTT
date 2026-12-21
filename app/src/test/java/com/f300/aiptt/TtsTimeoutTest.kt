package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TtsTimeoutTest {
    @Test
    fun shortRepliesKeepHistoricalMinimumBudget() {
        assertEquals(180_000L, TtsTimeout.forText(""))
        assertEquals(180_000L, TtsTimeout.forText("嗯。"))
        assertEquals(180_000L, TtsTimeout.forText("a".repeat(257)))
    }

    @Test
    fun longRepliesGrowPastTheOld180sLimitAndAreCapped() {
        val medium = TtsTimeout.forText("字".repeat(500))
        assertTrue("500 chars should exceed 180s, got $medium", medium > 180_000L)
        assertEquals(90_000L + 500L * 350L, medium)
        // Audit sample: 2038 Chinese characters previously hit the fixed 180 s timeout mid-reply.
        val audit2038 = TtsTimeout.forText("字".repeat(2038))
        assertEquals(90_000L + 2038L * 350L, audit2038)
        assertTrue("2038 chars must allow over 800 s, got $audit2038", audit2038 > 800_000L)
        assertEquals(TtsTimeout.MAX_MS, TtsTimeout.forText("字".repeat(5000)))
        assertTrue(TtsTimeout.MAX_MS > TtsTimeout.BASE_MS)
    }
}
