package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Test

class AsrPreviewPacingTest {
    @Test
    fun shortDecodeUsesMinimumIdleGap() {
        assertEquals(1_600L, AsrPreviewPacing.nextIdleMs(0L))
        assertEquals(1_600L, AsrPreviewPacing.nextIdleMs(800L))
        assertEquals(1_600L, AsrPreviewPacing.nextIdleMs(1_600L))
    }

    @Test
    fun expensiveDecodeGetsEqualIdleBudgetToCapDutyCycleNearHalf() {
        assertEquals(2_400L, AsrPreviewPacing.nextIdleMs(2_400L))
        assertEquals(6_500L, AsrPreviewPacing.nextIdleMs(6_500L))
        assertEquals(1_600L, AsrPreviewPacing.nextIdleMs(-10L))
    }
}
