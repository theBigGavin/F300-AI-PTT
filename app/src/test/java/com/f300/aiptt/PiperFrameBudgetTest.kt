package com.f300.aiptt

import com.f300.aiptt.piperstream.PiperFrameBudget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PiperFrameBudgetTest {
    private fun sequence(token: Int, count: Int): IntArray {
        val ids = ArrayList<Int>(count * 2 + 3)
        ids.add(1) // BOS
        ids.add(0) // PAD
        repeat(count) {
            ids.add(token)
            ids.add(0)
        }
        ids.add(2) // EOS
        return ids.toIntArray()
    }

    @Test
    fun guardKeepsExplicitMarginAboveValidatedFrameLimit() {
        assertEquals(688, PiperFrameBudget.MAX_VALIDATED_FRAMES)
        assertEquals(272, PiperFrameBudget.SINGLE_CHUNK_MAX_FRAMES)
        assertTrue(PiperFrameBudget.PRE_ENCODER_GUARD_FRAMES > PiperFrameBudget.MAX_VALIDATED_FRAMES)
    }

    @Test
    fun shortUtteranceStaysOnCandidatePath() {
        val prediction = PiperFrameBudget.predict(sequence(token = 14, count = 20), 1.0f)
        assertTrue(prediction.estimatedFrames in 1.0..272.0)
        assertFalse(prediction.directFallback)
    }

    @Test
    fun clearlyLongPhonemeSequenceFallsBackBeforeEncoder() {
        // Token 11 has the largest learned duration weight; padding is part of the real ID stream.
        val prediction = PiperFrameBudget.predict(sequence(token = 11, count = 40), 1.0f)
        assertTrue(prediction.estimatedFrames > 800.0)
        assertTrue(prediction.directFallback)
        val reason = PiperFrameBudget.directFallbackReason(prediction)
        assertTrue(reason.startsWith("pre_encoder_frame_guard: predictedF="))
        assertTrue(reason.contains("guardF=740.0"))
    }

    @Test
    fun predictionAccountsForConfiguredSpeed() {
        val ids = sequence(token = 11, count = 33)
        val normal = PiperFrameBudget.estimateFrames(ids, 1.0f)
        val slower = PiperFrameBudget.estimateFrames(ids, 0.8f)
        val faster = PiperFrameBudget.estimateFrames(ids, 1.25f)
        assertEquals(normal / 0.8, slower, 1e-3)
        assertEquals(normal / 1.25, faster, 1e-3)
        assertTrue(PiperFrameBudget.estimateFrames(ids, 0f).isFinite())
    }
}
