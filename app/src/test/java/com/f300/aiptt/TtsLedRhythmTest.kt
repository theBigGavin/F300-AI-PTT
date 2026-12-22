package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TtsLedRhythmTest {
    private fun warm(energy: Float = 1f): TtsLedRhythm = TtsLedRhythm().also { rhythm ->
        repeat(24) { rhythm.frame(0L, energy) }
    }

    private fun steadyAt(beat: Int, energy: Float = 1f): LedRgb = warm(energy).frame(beat * 180L + 90L, energy)

    @Test
    fun cyclesThroughSixDistinctRobotColoursAndCoversRedGreenBlue() {
        val colors = (0..5).map { steadyAt(it) }
        assertEquals("each beat should show a different palette colour", 6, colors.map { Triple(it.r, it.g, it.b) }.toSet().size)
        assertTrue("cyan/azure/violet beats must be blue-dominant", colors[0].b > colors[0].r && colors[1].b > colors[1].r && colors[2].b > colors[2].r)
        assertTrue("magenta/amber beats must be red-dominant", colors[3].r > colors[3].g && colors[4].r > colors[4].b)
        assertTrue("lime beat must be green-dominant", colors[5].g > colors[5].r && colors[5].g > colors[5].b)
        // Across one palette cycle every RGB channel reaches a vivid level (full-colour use, not just one hue).
        assertTrue("red should reach a vivid level", colors.maxOf { it.r } >= 150)
        assertTrue("green should reach a vivid level", colors.maxOf { it.g } >= 150)
        assertTrue("blue should reach a vivid level", colors.maxOf { it.b } >= 150)
    }

    @Test
    fun colourStepsAtTheBeatAndHoldsUntilTheNextBeat() {
        val rhythm = warm()
        // Beat 1 is azure (blue-dominant); its hue stays azure through the beat even as brightness pulses.
        val early = rhythm.frame(180L + 60L, 1f)
        val late = rhythm.frame(180L + 150L, 1f)
        assertTrue("azure beat stays blue-dominant", early.b > early.r && late.b > late.r && late.b > late.g)
        val earlyRatio = early.r.toFloat() / early.b
        val lateRatio = late.r.toFloat() / late.b
        assertTrue("hue must hold within a beat (step, not continuous rainbow): $earlyRatio vs $lateRatio", kotlin.math.abs(earlyRatio - lateRatio) < 0.03f)
        // Next beat is violet: clearly more red relative to blue.
        val violet = rhythm.frame(360L + 90L, 1f)
        assertTrue("next beat changes hue", violet.r.toFloat() / violet.b > earlyRatio + 0.2f)
    }

    @Test
    fun louderSpeechMakesTheLedMuchBrighterAndSilenceIsADimGlow() {
        val bright = warm(1f).frame(90L, 1f)
        val dim = warm(0f).frame(90L, 0f)
        assertTrue("full energy must be clearly brighter: bright=${bright.peak} dim=${dim.peak}", bright.peak >= dim.peak * 3)
        assertTrue("silence should keep a dim glow, not black: ${dim.peak}", dim.peak in 8..70)
        // Establish a full-scale peak, then let the envelope settle at ~16% relative energy.
        val mediumRhythm = warm(1f)
        repeat(20) { mediumRhythm.frame(90L, 0.16f) }
        val medium = mediumRhythm.frame(90L, 0.16f)
        assertTrue("medium energy sits between dim and full: medium=${medium.peak} dim=${dim.peak} bright=${bright.peak}", medium.peak > dim.peak && medium.peak < bright.peak)
    }

    @Test
    fun energyEnvelopeAttacksQuicklyAndDecaysGradually() {
        val rhythm = warm(0f)
        val before = rhythm.frame(90L, 0f).peak
        val attacked = rhythm.frame(90L, 1f).peak
        val afterOneQuietFrame = rhythm.frame(90L, 0f).peak
        assertTrue("attack should jump on the first loud frame", attacked > before * 2)
        assertTrue("release should decay gradually, not snap to silence", afterOneQuietFrame > before && afterOneQuietFrame < attacked)
    }

    @Test
    fun valuesAreAlwaysBytesAndResetClearsTheEnvelope() {
        val rhythm = TtsLedRhythm()
        for (elapsed in listOf(-500L, 0L, 1L, 179L, 180L, 5000L, 3_600_000L)) {
            for (energy in listOf(-2f, 0f, 0.001f, 0.5f, 1f, 9f)) {
                val c = rhythm.frame(elapsed, energy)
                assertTrue("r out of range: ${c.r}", c.r in 0..255)
                assertTrue("g out of range: ${c.g}", c.g in 0..255)
                assertTrue("b out of range: ${c.b}", c.b in 0..255)
            }
        }
        warm(1f).also { it.reset() }
        val afterReset = TtsLedRhythm().also { it.reset() }.frame(90L, 0f)
        assertTrue("reset should start from a dim glow", afterReset.peak < 70)
    }
}
