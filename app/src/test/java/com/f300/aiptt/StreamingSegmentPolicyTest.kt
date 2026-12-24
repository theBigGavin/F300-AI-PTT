package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamingSegmentPolicyTest {
    private val rate = PttRecorder.SAMPLE_RATE
    private fun ms(value: Int): Int = value * rate / 1000

    @Test
    fun previewAndFinalHaveSeparateValidatedLimits() {
        val preview = StreamingSegmentPolicy.limits(false)
        assertEquals(3_500L, preview.maxMs)
        assertEquals(1_500L, preview.minMs)
        assertEquals(1_000L, preview.overflowMs)
        val final = StreamingSegmentPolicy.limits(true)
        assertEquals(10_000L, final.maxMs)
        assertEquals(4_000L, final.minMs)
        assertEquals(1_000L, final.overflowMs)
    }

    @Test
    fun commitOnlyStartsWhenTheTailPassesTheLimit() {
        assertTrue(StreamingSegmentPolicy.shouldCommit(tailMs = 4_500, final = false).not())
        assertTrue(StreamingSegmentPolicy.shouldCommit(tailMs = 4_501, final = false))
        assertTrue(StreamingSegmentPolicy.shouldCommit(tailMs = 11_000, final = true).not())
        assertTrue(StreamingSegmentPolicy.shouldCommit(tailMs = 11_001, final = true))
        // Short recordings (the common case) stay a single decode with no extra segment.
        val speech = FloatArray(ms(4_500)) { if (it % 2 == 0) 0.05f else -0.05f }
        assertNull(StreamingSegmentPolicy.nextBoundary(speech, 0, speech.size, final = false))
        assertNull(StreamingSegmentPolicy.nextBoundary(speech, 0, speech.size, final = true))
    }

    /** Speech-like ±0.05 alternating signal with the given [startMs, endMs) pauses silenced. */
    private fun utterance(totalMs: Int, pauses: List<Pair<Int, Int>>): FloatArray {
        val samples = FloatArray(ms(totalMs)) { if (it % 2 == 0) 0.05f else -0.05f }
        for ((start, end) in pauses) for (i in ms(start) until ms(end)) samples[i] = 0f
        return samples
    }

    @Test
    fun previewCutLandsInAPauseBeforeTheThreePointFiveSecondCap() {
        // Pauses at 2.60-2.85 s and 4.10-4.30 s; tail is 4.6 s so a preview commit is due.
        val samples = utterance(4_600, listOf(2_600 to 2_850, 4_100 to 4_300))
        val boundary = StreamingSegmentPolicy.nextBoundary(samples, 0, samples.size, final = false)
        assertTrue("expected a cut inside the pause closest to the 3.5 s cap, got ${boundary!! * 1000 / rate} ms", boundary in ms(2_600)..ms(2_850))
    }

    @Test
    fun previewCutMaySlipPastTheCapIntoAPauseWithinTheOverflowWindow() {
        val samples = utterance(4_600, listOf(3_650 to 3_900))
        val boundary = StreamingSegmentPolicy.nextBoundary(samples, 0, samples.size, final = false)
        assertTrue("expected a cut inside the pause past the cap, got ${boundary!! * 1000 / rate} ms", boundary in ms(3_650)..ms(3_900))
    }

    @Test
    fun fallbackQuietestFrameKeepsPreviewBoundedWhenSpeechHasNoPause() {
        // No pause qualifies (constant speech): the caller falls back to choose() in [cap-overflow, cap].
        val samples = FloatArray(rate * 6) { if (it % 2 == 0) 0.05f else -0.05f }
        val boundary = StreamingSegmentPolicy.nextBoundary(samples, 0, samples.size, final = false)
        assertTrue("boundary=$boundary", boundary != null && boundary!! in ms(2_500)..ms(3_500))
    }

    @Test
    fun previewCommitsKeepEveryDecodedTailBoundedAcrossAThirtySecondUtterance() {
        // Counting-like speech: a 250 ms pause every 2.75 s, observed at 100 ms audio growth steps.
        val pauses = (0 until 11).map { k -> (2_600 + 2_750 * k) to (2_850 + 2_750 * k) }
        val samples = utterance(31_000, pauses)
        var committed = 0
        var maxTailBeforeCommit = 0
        var maxSegment = 0
        var minSegment = Int.MAX_VALUE
        var commits = 0
        var size = ms(100)
        while (size <= samples.size) {
            while (true) {
                val tail = size - committed
                if (!StreamingSegmentPolicy.shouldCommit(tail * 1000L / rate, final = false)) break
                maxTailBeforeCommit = maxOf(maxTailBeforeCommit, tail)
                val boundary = StreamingSegmentPolicy.nextBoundary(samples, committed, size, final = false)
                assertTrue("expected a boundary when commit is due", boundary != null)
                val segment = boundary!! - committed
                assertTrue("segment must stay within the preview limit, got ${segment * 1000 / rate} ms", segment <= ms(3_500))
                assertTrue("segment must not be shorter than the preview minimum, got ${segment * 1000 / rate} ms", segment >= ms(1_500))
                maxSegment = maxOf(maxSegment, segment)
                minSegment = minOf(minSegment, segment)
                committed = boundary
                commits++
            }
            size += ms(100)
        }
        assertTrue("expected many bounded preview commits, got $commits", commits >= 6)
        // Trigger boundary: tail > 4.5 s at the 100 ms observation step, so observed max is <= 4.6 s.
        assertTrue("max uncommitted tail before commit was ${maxTailBeforeCommit * 1000 / rate} ms", maxTailBeforeCommit <= ms(4_600))
        assertTrue("after commit the remaining tail must be small: max segment ${maxSegment * 1000 / rate} ms", maxSegment <= ms(3_500))
        assertTrue("min segment ${minSegment * 1000 / rate} ms", minSegment >= ms(1_500))
        // The last partial tail is below the preview limit (never re-decoded unboundedly).
        assertTrue("final tail ${(samples.size - committed) * 1000 / rate} ms", samples.size - committed <= ms(4_500))
    }

    @Test
    fun finalDecodeKeepsTheLongerTenSecondSegmentation() {
        // A 12 s tail: final commits one segment at a pause before the 10 s cap (R123 rule).
        val samples = utterance(12_500, listOf(9_600 to 9_850))
        val boundary = StreamingSegmentPolicy.nextBoundary(samples, 0, samples.size, final = true)
        assertTrue("expected a cut inside the pause before the 10 s cap, got ${boundary!! * 1000 / rate} ms", boundary in ms(9_600)..ms(9_850))
        // Same audio as a preview: cut at the same pause but bounded by the preview rule would only
        // be used once the tail passes 4.5 s; here the first pause in [1.5 s, 4.5 s] does not exist
        // except 9.6 s (outside the preview window), so no heuristic pause is chosen within window.
        val previewBoundary = StreamingSegmentPolicy.nextBoundary(samples, 0, samples.size, final = false)
        assertTrue("preview boundary=$previewBoundary", previewBoundary != null && previewBoundary!! <= ms(3_500))
    }
}
