package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

class PcmPlaybackTest {
    @Test
    fun limitsClippedSynthesisAndLeavesHeadroom() {
        val input = FloatArray(2_000) { if (it % 2 == 0) 1.4f else -1.2f }
        val output = PcmPlayback.prepare(input, 16_000)
        val peak = output.maxOf { kotlin.math.abs(it.toInt()) }
        assertTrue(peak in 1_000..27_853)
    }

    @Test
    fun preservesNaturalMatchaDynamicsWithoutBoostingQuietSpeech() {
        val naturalInput = FloatArray(16_000) { 0.263f }
        val natural = PcmPlayback.prepare(naturalInput, 16_000)
        assertEquals((naturalInput[100] * 32767f).roundToInt(), natural[100].toInt())

        val quietInput = FloatArray(16_000) { 0.03f }
        val quiet = PcmPlayback.prepare(quietInput, 16_000)
        assertEquals((quietInput[100] * 32767f).roundToInt(), quiet[100].toInt())
        assertTrue(kotlin.math.abs(quiet[100].toInt()) in 975..990)
    }

    @Test
    fun fadesBothEndsToPreventSegmentClicks() {
        val input = FloatArray(1_600) { 0.4f }
        val output = PcmPlayback.prepare(input, 16_000)
        assertEquals(0, output.first().toInt())
        assertEquals(0, output.last().toInt())
        assertTrue(kotlin.math.abs(output[1].toInt()) < kotlin.math.abs(output[95].toInt()))
        assertTrue(kotlin.math.abs(output[output.lastIndex - 1].toInt()) < kotlin.math.abs(output[output.lastIndex - 96].toInt()))
    }

    @Test
    fun handlesSilenceNonFiniteAndShortSamplesSafely() {
        val output = PcmPlayback.prepare(floatArrayOf(0f, Float.NaN, Float.POSITIVE_INFINITY, 0.2f), 16_000)
        assertEquals(4, output.size)
        assertEquals(0, output[0].toInt())
        assertEquals(0, output[1].toInt())
        assertEquals(0, output[2].toInt())
        assertTrue(PcmPlayback.prepare(FloatArray(0), 16_000).isEmpty())
    }
}
