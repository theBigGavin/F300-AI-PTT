package com.f300.aiptt

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

class SilenceTrimmerTest {
    private val sampleRate = 16_000

    private fun tone(milliseconds: Int): FloatArray = FloatArray(sampleRate * milliseconds / 1000) {
        (0.12 * sin(it * 2.0 * Math.PI * 220.0 / sampleRate)).toFloat()
    }

    private fun silence(milliseconds: Int) = FloatArray(sampleRate * milliseconds / 1000)

    @Test
    fun removesQuietEdgesButProtectsSpeechBoundaries() {
        val speech = tone(700)
        val input = silence(1_000) + silence(250) + speech + silence(350) + silence(1_000)
        val result = SilenceTrimmer.trim(input)

        // Speech starts halfway through a 20 ms frame; boundary padding may therefore
        // include that partial frame, but can never be shorter than the requested guard.
        assertTrue("removed=${result.removedSamples}", result.removedSamples in (32_000 - 640)..32_000)
        assertTrue("kept=${result.samples.size}", result.samples.size >= silence(250).size + speech.size + silence(350).size)
        assertTrue(result.samples.size <= silence(250).size + speech.size + silence(350).size + 640)
    }

    @Test
    fun preservesOrdinaryPausesAndOnlyShortensLongOnes() {
        val speech = tone(500)
        val ordinary = silence(1_000) + speech + silence(400) + speech + silence(1_000)
        val ordinaryResult = SilenceTrimmer.trim(ordinary)
        assertArrayEquals(silence(250) + speech + silence(400) + speech + silence(350), ordinaryResult.samples, 0f)

        val longPause = silence(1_000) + speech + silence(2_000) + speech + silence(1_000)
        val result = SilenceTrimmer.trim(longPause)
        assertTrue(result.removedSamples >= sampleRate)
        assertTrue(result.samples.size < longPause.size)
        // Both words survive; only the unnecessary middle of the long gap is removed.
        assertTrue(result.samples.size >= speech.size * 2 + sampleRate)
    }

    @Test
    fun ignoresAnIsolatedClickInsteadOfKeepingTheWholeRecording() {
        val click = tone(80)
        val input = silence(1_000) + click + silence(1_000)
        val result = SilenceTrimmer.trim(input)
        assertArrayEquals(input, result.samples, 0f)
        assertEquals(0, result.removedSamples)
    }

    @Test
    fun allSilenceAndVeryShortInputFailOpenToOriginalAudio() {
        val allSilence = silence(3_000)
        assertArrayEquals(allSilence, SilenceTrimmer.trim(allSilence).samples, 0f)
        val short = tone(300)
        assertArrayEquals(short, SilenceTrimmer.trim(short).samples, 0f)
    }

    @Test
    fun adaptsToQuietSpeechAboveAConstantNoiseFloor() {
        val noise = FloatArray(sampleRate) { if (it % 2 == 0) 0.001f else -0.001f }
        val quietSpeech = FloatArray(sampleRate / 2) {
            (0.025 * sin(it * 2.0 * Math.PI * 180.0 / sampleRate)).toFloat()
        }
        val input = noise + noise + quietSpeech + noise + noise
        val result = SilenceTrimmer.trim(input)
        assertTrue("Quiet speech should trigger useful trimming", result.removedSamples > 0)
        assertTrue(result.samples.size >= quietSpeech.size)
    }
}
