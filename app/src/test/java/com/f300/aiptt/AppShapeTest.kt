package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppShapeTest {
    @Test
    fun tokensFollowMaterialThreeShapeScale() {
        assertEquals(listOf(0, 4, 8, 12, 16, 28), listOf(
            AppShape.NONE, AppShape.EXTRA_SMALL, AppShape.SMALL,
            AppShape.MEDIUM, AppShape.LARGE, AppShape.EXTRA_LARGE,
        ))
        assertTrue(AppShape.FULL > AppShape.EXTRA_LARGE)
    }

    @Test
    fun containersUseLargeStepAndFieldsUseMediumStep() {
        assertEquals(AppShape.LARGE, AppShape.CARD)
        assertEquals(AppShape.MEDIUM, AppShape.FIELD)
        assertTrue(AppShape.CARD > AppShape.FIELD)
    }
}
