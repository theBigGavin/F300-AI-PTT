package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Test

class FrpRestartPolicyTest {
    @Test
    fun delayLadderStartsAtOneSecondGrowsAndCapsAtFifteenSeconds() {
        assertEquals(1_000L, FrpRestartPolicy.delayMs(0))
        assertEquals(2_000L, FrpRestartPolicy.delayMs(1))
        assertEquals(4_000L, FrpRestartPolicy.delayMs(2))
        assertEquals(8_000L, FrpRestartPolicy.delayMs(3))
        assertEquals(15_000L, FrpRestartPolicy.delayMs(4))
        assertEquals(15_000L, FrpRestartPolicy.delayMs(5))
        assertEquals(15_000L, FrpRestartPolicy.delayMs(99))
        assertEquals(1_000L, FrpRestartPolicy.delayMs(-3))
    }

    @Test
    fun attemptIndexAdvancesAndStopsAtCap() {
        assertEquals(1, FrpRestartPolicy.nextAttempt(0))
        assertEquals(2, FrpRestartPolicy.nextAttempt(1))
        assertEquals(3, FrpRestartPolicy.nextAttempt(2))
        assertEquals(4, FrpRestartPolicy.nextAttempt(3))
        assertEquals(4, FrpRestartPolicy.nextAttempt(4))
        assertEquals(4, FrpRestartPolicy.nextAttempt(99))
        assertEquals(1, FrpRestartPolicy.nextAttempt(-2))
    }
}
