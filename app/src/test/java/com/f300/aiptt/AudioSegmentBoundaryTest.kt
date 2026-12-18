package com.f300.aiptt

import org.junit.Assert.assertTrue
import org.junit.Test

class AudioSegmentBoundaryTest {
    @Test
    fun boundaryPrefersQuietFrameInsideSearchWindow() {
        val samples = FloatArray(20_000) { 0.5f }
        for (i in 8_200 until 8_840) samples[i] = 0f
        val chosen = AudioSegmentBoundary.choose(samples, 8_000, 10_000)
        assertTrue("chosen=$chosen", chosen in 8_200..8_840)
    }

    @Test
    fun boundaryStaysInsideClampedRange() {
        val chosen = AudioSegmentBoundary.choose(FloatArray(5_000), -10, 99_999)
        assertTrue(chosen in 1..5_000)
    }
}
