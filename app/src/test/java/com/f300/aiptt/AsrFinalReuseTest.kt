package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class AsrFinalReuseTest {
    private val rate = AsrFinalReuse.SAMPLE_RATE

    private fun silence(samples: Int) = FloatArray(samples)

    private fun tone(samples: Int, amplitude: Float, frequencyHz: Double = 220.0) = FloatArray(samples) { index ->
        (amplitude * sin(2.0 * PI * frequencyHz * index / rate)).toFloat()
    }

    @Test
    fun exactPreviewCoverageReusesWithoutAnyTailWork() {
        val audio = tone(rate * 5, 0.08f)
        assertTrue(AsrFinalReuse.canReuseFinal(audio, previewedSamples = rate * 5, finalSamples = rate * 5))
        val stats = AsrFinalReuse.tailStats(audio, rate * 5, rate * 5)
        assertEquals(0L, stats.tailMs)
        assertEquals(0f, stats.rms, 0f)
        assertEquals(0, stats.maxVoicedRunFrames)
    }

    @Test
    fun trailingSilenceOrQuietNoiseAfterThePreviewSnapshotCanBeReused() {
        val previewed = rate * 5
        val noiseTail = rate * 140 / 1000
        val audio = tone(previewed, 0.08f) + FloatArray(noiseTail) { index -> if (index % 2 == 0) 0.004f else -0.004f }
        assertTrue(AsrFinalReuse.canReuseFinal(audio, previewedSamples = previewed, finalSamples = audio.size))
        val stats = AsrFinalReuse.tailStats(audio, previewed, audio.size)
        assertEquals(140L, stats.tailMs)
        assertTrue("quiet tail rms should stay below speech threshold: ${stats.rms}", stats.rms < AsrFinalReuse.SPEECH_RMS)
        assertEquals(0, stats.maxVoicedRunFrames)
    }

    @Test
    fun isolatedClickIsNotTreatedAsSpeech() {
        val previewed = rate * 4
        val tail = FloatArray(rate * 200 / 1000)
        // One 20 ms frame of energy then quiet: a key click, not speech.
        for (i in 0 until AsrFinalReuse.FRAME_SIZE) tail[i] = if (i % 2 == 0) 0.08f else -0.08f
        val audio = FloatArray(previewed) + tail
        assertTrue(AsrFinalReuse.canReuseFinal(audio, previewedSamples = previewed, finalSamples = audio.size))
        assertEquals(1, AsrFinalReuse.tailStats(audio, previewed, audio.size).maxVoicedRunFrames)
    }

    @Test
    fun sustainedSpeechEnergyInTheTailForcesAFullFinalDecode() {
        val previewed = rate * 4
        val speechTail = tone(rate * 220 / 1000, 0.06f, frequencyHz = 440.0)
        val audio = FloatArray(previewed) + speechTail
        assertFalse(AsrFinalReuse.canReuseFinal(audio, previewedSamples = previewed, finalSamples = audio.size))
        val stats = AsrFinalReuse.tailStats(audio, previewed, audio.size)
        assertEquals(220L, stats.tailMs)
        assertTrue("expected sustained voiced frames, got ${stats.maxVoicedRunFrames}", stats.maxVoicedRunFrames >= AsrFinalReuse.MIN_SPEECH_FRAMES)
        assertTrue(stats.peakFrameRms > 0.03f)
    }

    @Test
    fun tailLongerThanTheReuseBudgetIsRejectedEvenWhenSilent() {
        val previewed = rate * 4
        val maxTail = rate * AsrFinalReuse.MAX_TAIL_MS.toInt() / 1000
        assertTrue(AsrFinalReuse.canReuseFinal(FloatArray(previewed + maxTail), previewed, previewed + maxTail))
        val tooLong = FloatArray(previewed + maxTail + 64)
        assertFalse(AsrFinalReuse.canReuseFinal(tooLong, previewed, tooLong.size))
    }

    @Test
    fun invalidOrTooShortPreviewSnapshotsAreRejected() {
        val audio = FloatArray(rate * 5)
        assertFalse(AsrFinalReuse.canReuseFinal(audio, previewedSamples = 0, finalSamples = audio.size))
        assertFalse(AsrFinalReuse.canReuseFinal(audio, previewedSamples = AsrFinalReuse.MIN_PREVIEW_SAMPLES - 1, finalSamples = audio.size))
        assertTrue(AsrFinalReuse.canReuseFinal(audio, previewedSamples = AsrFinalReuse.MIN_PREVIEW_SAMPLES, finalSamples = AsrFinalReuse.MIN_PREVIEW_SAMPLES + 320))
        assertFalse(AsrFinalReuse.canReuseFinal(audio, previewedSamples = audio.size + 1, finalSamples = audio.size))
        assertFalse(AsrFinalReuse.canReuseFinal(audio, previewedSamples = rate * 2, finalSamples = audio.size + 1))
        assertFalse(AsrFinalReuse.canReuseFinal(audio, previewedSamples = rate * 2, finalSamples = 0))
    }
}
