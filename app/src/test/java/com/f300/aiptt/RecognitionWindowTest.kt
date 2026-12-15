package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Test

class RecognitionWindowTest {
    @Test
    fun shortPreviewKeepsTheWholeRecording() {
        assertEquals(
            RecognitionWindow.Range(0, 32_000),
            RecognitionWindow.resolve(32_000, 16_000, final = false)
        )
    }

    @Test
    fun longPreviewUsesOnlyTheMostRecentFourSeconds() {
        assertEquals(
            RecognitionWindow.Range(96_000, 160_000),
            RecognitionWindow.resolve(160_000, 16_000, final = false)
        )
    }

    @Test
    fun finalDecodeAlwaysUsesEverySampleIncludingTheTail() {
        assertEquals(
            RecognitionWindow.Range(0, 160_000),
            RecognitionWindow.resolve(160_000, 16_000, final = true)
        )
        assertEquals(
            RecognitionWindow.Range(0, 100),
            RecognitionWindow.resolve(100, 16_000, final = true)
        )
    }

    @Test
    fun emptyInputDoesNotProduceAnInvalidRange() {
        assertEquals(RecognitionWindow.Range(0, 0), RecognitionWindow.resolve(0, 16_000, final = false))
    }
}
