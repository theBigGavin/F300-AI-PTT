package com.f300.aiptt

import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.SystemClock
import com.k2fsa.sherpa.onnx.GeneratedAudio
import org.json.JSONObject
import org.junit.Assert.assertTrue
import java.io.File
import kotlin.math.abs
import kotlin.math.sqrt

/** Shared raw-audio capture and distortion metrics for isolated on-device TTS benchmarks. */
object TtsBenchmarkAudio {
    fun saveAndMeasure(audio: GeneratedAudio, text: String, elapsedMs: Long, output: File): JSONObject {
        assertTrue("TTS returned no audio for $text", audio.samples.isNotEmpty())
        assertTrue("Failed to save ${output.absolutePath}", audio.save(output.absolutePath))
        var peak = 0f
        var sumSquares = 0.0
        var clipped = 0
        var hardClipped = 0
        var nonFinite = 0
        var maxJump = 0f
        audio.samples.forEachIndexed { sampleIndex, sample ->
            if (!sample.isFinite()) nonFinite++
            val magnitude = abs(sample)
            peak = maxOf(peak, magnitude)
            sumSquares += sample * sample
            if (magnitude >= 0.99f) clipped++
            if (magnitude >= 0.999f) hardClipped++
            if (sampleIndex > 0) maxJump = maxOf(maxJump, abs(sample - audio.samples[sampleIndex - 1]))
        }
        val durationSec = audio.samples.size.toDouble() / audio.sampleRate
        // Edge-silence is descriptive, not an automatic trimming decision for every voice.
        val edgeThreshold = 0.001f
        val firstSound = audio.samples.indexOfFirst { abs(it) > edgeThreshold }
        val lastSound = audio.samples.indexOfLast { abs(it) > edgeThreshold }
        val leadingSilenceMs = if (firstSound < 0) durationSec * 1000 else firstSound * 1000.0 / audio.sampleRate
        val trailingSilenceMs = if (lastSound < 0) 0.0 else
            (audio.samples.size - 1 - lastSound) * 1000.0 / audio.sampleRate
        return JSONObject()
            .put("text", text)
            .put("elapsedMs", elapsedMs)
            .put("sampleRate", audio.sampleRate)
            .put("durationSec", durationSec)
            .put("rtf", elapsedMs / 1000.0 / durationSec)
            .put("peak", peak)
            .put("rms", sqrt(sumSquares / audio.samples.size))
            .put("samplesAtOrAbove99Percent", clipped)
            .put("samplesAtOrAbove99_9Percent", hardClipped)
            .put("nonFiniteSamples", nonFinite)
            .put("maxAdjacentJump", maxJump)
            .put("leadingSilenceMs", leadingSilenceMs)
            .put("trailingSilenceMs", trailingSilenceMs)
            .put("audio", output.absolutePath)
    }

    fun playSaved(outputDir: File, count: Int) {
        repeat(count) { index ->
            val input = File(outputDir, "$index.wav")
            assertTrue("Missing saved sample: ${input.absolutePath}", input.isFile)
            val player = MediaPlayer()
            try {
                player.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .build()
                )
                player.setDataSource(input.absolutePath)
                player.prepare()
                player.start()
                SystemClock.sleep(player.duration + 1_000L)
            } finally {
                player.release()
            }
        }
    }
}
