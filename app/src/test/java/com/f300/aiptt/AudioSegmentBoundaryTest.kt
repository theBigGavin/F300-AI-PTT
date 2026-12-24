package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioSegmentBoundaryTest {
    private val rate = 16_000
    private val frame = AudioSegmentBoundary.FRAME_SIZE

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

    /** Speech at `level`, with the given sample ranges forced to digital silence. */
    private fun utterance(seconds: Double, pauses: List<Pair<Int, Int>>): FloatArray {
        val samples = FloatArray((seconds * rate).toInt()) { if (it % 2 == 0) 0.05f else -0.05f }
        for ((start, end) in pauses) for (i in start until end) samples[i] = 0f
        return samples
    }

    private fun ms(value: Int): Int = value * rate / 1000

    @Test
    fun silenceAwareCutPrefersThePauseClosestToTheCap() {
        val samples = utterance(11.5, listOf(ms(6_000) to ms(6_200), ms(9_500) to ms(9_700)))
        val chosen = AudioSegmentBoundary.chooseSilenceAware(
            samples,
            minEnd = ms(4_000),
            limit = ms(10_000),
            overflowSamples = ms(1_000),
        )
        assertEquals("expected the middle of the 9.5 s pause", ms(9_600), chosen)
    }

    @Test
    fun silenceAwareCutSlipsIntoTheFollowingPauseInsteadOfCuttingAWord() {
        val samples = utterance(12.0, listOf(ms(10_200) to ms(10_800)))
        val chosen = AudioSegmentBoundary.chooseSilenceAware(
            samples,
            minEnd = ms(4_000),
            limit = ms(10_000),
            overflowSamples = ms(1_500),
        )
        assertTrue("chosen=$chosen", chosen != null && chosen > ms(10_000) && chosen < ms(11_000))
        assertEquals(ms(10_500), chosen)
    }

    @Test
    fun silenceAwareCutUsesTheCapWhenThePauseCoversIt() {
        val samples = utterance(11.5, listOf(ms(9_400) to ms(10_600)))
        val chosen = AudioSegmentBoundary.chooseSilenceAware(
            samples,
            minEnd = ms(4_000),
            limit = ms(10_000),
            overflowSamples = ms(1_000),
        )
        assertEquals(ms(10_000), chosen)
    }

    @Test
    fun silenceAwareCutIgnoresPausesThatWouldLeaveATooShortSegment() {
        val samples = utterance(11.5, listOf(ms(1_000) to ms(1_300)))
        assertNull(
            AudioSegmentBoundary.chooseSilenceAware(
                samples,
                minEnd = ms(4_000),
                limit = ms(10_000),
                overflowSamples = ms(1_000),
            ),
        )
    }

    @Test
    fun silenceAwareCutIgnoresBriefEnergyDipsInsideSpeech() {
        // A 60 ms dip is shorter than MIN_SILENCE_MS: it is a between-syllable gap, not a pause.
        val samples = utterance(11.5, listOf(ms(9_600) to (ms(9_600) + 3 * frame)))
        assertNull(
            AudioSegmentBoundary.chooseSilenceAware(
                samples,
                minEnd = ms(4_000),
                limit = ms(10_000),
                overflowSamples = ms(1_000),
            ),
        )
    }

    @Test
    fun silenceAwareCutNeverLandsOnVoicedAudio() {
        val samples = utterance(
            11.5,
            listOf(ms(7_000) to ms(7_200), ms(9_000) to ms(9_400), ms(10_400) to ms(10_700)),
        )
        val chosen = AudioSegmentBoundary.chooseSilenceAware(
            samples,
            minEnd = ms(4_000),
            limit = ms(10_000),
            overflowSamples = ms(1_500),
        )
        assertTrue("chosen=$chosen", chosen != null)
        for (offset in -frame..frame step frame) {
            val index = chosen!! + offset
            if (index in 0 until samples.size - frame) {
                var sum = 0.0
                for (i in 0 until frame) sum += (samples[index + i] * samples[index + i]).toDouble()
                assertTrue("frame at $index is voiced", kotlin.math.sqrt(sum / frame) < AudioSegmentBoundary.SILENCE_RMS)
            }
        }
    }

    @Test
    fun silenceAwareCutNeedsRoomBeforeTheCap() {
        val samples = utterance(1.0, listOf(ms(100) to ms(400)))
        assertNull(
            AudioSegmentBoundary.chooseSilenceAware(
                samples,
                minEnd = ms(4_000),
                limit = samples.size,
                overflowSamples = ms(1_000),
            ),
        )
    }
}
