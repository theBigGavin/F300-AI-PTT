package com.f300.aiptt

import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** One RGB frame for the F300 indicator LED (0..255 per channel). */
internal data class LedRgb(val r: Int, val g: Int, val b: Int) {
    /** Perceptual-ish brightness 0..255 used only for tests/diagnostics. */
    val peak: Int get() = maxOf(r, g, b)
}

/**
 * Pure TTS-reactive colour rhythm for the F300 full-colour RGB LED.
 *
 * Design: a "robot voice" beat rather than a slow rainbow — every [beatMs] the colour steps to
 * the next vivid palette entry (cyan → azure → violet → magenta → amber → lime) with a short
 * crossfade at the start of the beat; the TTS RMS energy drives the brightness envelope so
 * syllables/pauses visibly pulse. Silence dims the current colour instead of switching it off, and
 * the controller restores the idle green when playback ends. Only brightness values are produced;
 * the PMIC's hardware breath attributes are never used.
 */
internal class TtsLedRhythm(
    private val palette: Array<IntArray> = ROBOT_PALETTE,
    private val beatMs: Long = BEAT_MS,
) {
    private var smoothedEnergy = 0f
    private var peakEnergy = MIN_PEAK

    fun reset() {
        smoothedEnergy = 0f
        peakEnergy = MIN_PEAK
    }

    fun frame(elapsedMs: Long, energy: Float): LedRgb {
        val e = energy.coerceIn(0f, 1f)
        // Auto-gain relative to the recent speech peak: TTS RMS telemetry is modest and varies by
        // voice/volume; normalising against a slowly decaying peak keeps quiet syllables visibly
        // pulsing and lets loud syllables reach vivid full-colour peaks, while true silence (e=0)
        // still falls to a dim glow.
        peakEnergy = maxOf(peakEnergy * PEAK_DECAY, e, MIN_PEAK)
        val target = sqrt((e / peakEnergy).coerceIn(0f, 1f))
        smoothedEnergy = if (target > smoothedEnergy) {
            smoothedEnergy + (target - smoothedEnergy) * ATTACK
        } else {
            smoothedEnergy + (target - smoothedEnergy) * RELEASE
        }
        val t = elapsedMs.coerceAtLeast(0L)
        val beat = (t / beatMs).toInt()
        val frac = (t % beatMs).toFloat() / beatMs.toFloat()
        val from = if (beat == 0) palette[0] else palette[(beat - 1) % palette.size]
        val to = palette[beat % palette.size]
        // Quick stepped change at the start of each beat, then hold the colour for the rest of the
        // beat: this reads as deliberate robot cadence rather than a continuous rainbow sweep.
        val mix = smoothStep((frac / CROSSFADE_FRACTION).coerceIn(0f, 1f))
        val r = lerp(from[0], to[0], mix)
        val g = lerp(from[1], to[1], mix)
        val b = lerp(from[2], to[2], mix)
        // Brightness: silence ~0.12–0.16, full energy up to 1.0, with a gentle one-per-beat pulse.
        val pulse = 0.86f + 0.14f * cos((frac * 2f * Math.PI).toFloat()) // 1.0 at beat start, 0.72 mid-beat
        val envelope = (SILENCE_FLOOR + (1f - SILENCE_FLOOR) * smoothedEnergy) * pulse
        return LedRgb(
            (r * envelope).roundToInt().coerceIn(0, 255),
            (g * envelope).roundToInt().coerceIn(0, 255),
            (b * envelope).roundToInt().coerceIn(0, 255),
        )
    }

    private fun smoothStep(x: Float): Float = x * x * (3f - 2f * x)

    private fun lerp(a: Int, b: Int, t: Float): Float = a + (b - a) * t

    companion object {
        const val BEAT_MS = 180L
        private const val CROSSFADE_FRACTION = 0.22f
        private const val ATTACK = 0.62f
        private const val RELEASE = 0.16f
        private const val SILENCE_FLOOR = 0.15f
        // TTS RMS telemetry is small in absolute terms (often < 0.01); track the recent speech
        // peak on that scale and let it decay over roughly a second so pauses visibly dim.
        private const val MIN_PEAK = 0.0005f
        private const val PEAK_DECAY = 0.97f

        /** Six vivid, well-separated full-colour stops: cyan, azure, violet, magenta, amber, lime. */
        val ROBOT_PALETTE: Array<IntArray> = arrayOf(
            intArrayOf(0, 229, 255),
            intArrayOf(41, 121, 255),
            intArrayOf(124, 77, 255),
            intArrayOf(255, 45, 149),
            intArrayOf(255, 170, 0),
            intArrayOf(0, 230, 118),
        )
    }
}
