package com.f300.aiptt

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Conservative, adaptive trimming for 16 kHz mono PCM. Original capture is kept by the
 * caller; this only creates the smaller input used by ASR.
 */
object SilenceTrimmer {
    private const val SAMPLE_RATE = 16_000
    private const val FRAME_SIZE = SAMPLE_RATE / 50 // 20 ms
    private const val MIN_SPEECH_FRAMES = 5 // Ignore isolated clicks shorter than 100 ms.
    private const val LEADING_PADDING = SAMPLE_RATE / 4 // 250 ms protects initial consonants.
    private const val TRAILING_PADDING = SAMPLE_RATE * 35 / 100
    private const val MAX_INTERNAL_SILENCE = SAMPLE_RATE * 55 / 100

    data class Result(val samples: FloatArray, val removedSamples: Int)

    fun trim(input: FloatArray, sampleRate: Int = SAMPLE_RATE): Result {
        require(sampleRate == SAMPLE_RATE) { "仅支持 16 kHz 单声道音频" }
        if (input.size < SAMPLE_RATE / 2) return Result(input, 0)

        val frameCount = (input.size + FRAME_SIZE - 1) / FRAME_SIZE
        val energy = DoubleArray(frameCount)
        for (frame in 0 until frameCount) {
            val start = frame * FRAME_SIZE
            val end = min(start + FRAME_SIZE, input.size)
            var sum = 0.0
            var count = 0
            for (index in start until end) {
                val sample = input[index]
                if (sample.isFinite()) {
                    sum += sample * sample
                    count++
                }
            }
            energy[frame] = if (count == 0) 0.0 else sqrt(sum / count)
        }

        val sorted = energy.sorted()
        val noiseFloor = sorted[(sorted.lastIndex * 20) / 100]
        // The floor adapts to the recording; the absolute limit prevents digital noise
        // on an otherwise silent microphone from being promoted to speech.
        val threshold = max(0.006, noiseFloor * 2.8)
        val voiced = BooleanArray(frameCount) { energy[it] >= threshold }
        if (voiced.none { it }) return Result(input, 0)

        val ranges = mutableListOf<IntArray>()
        var frame = 0
        while (frame < frameCount) {
            if (!voiced[frame]) {
                frame++
                continue
            }
            var end = frame
            while (end + 1 < frameCount && voiced[end + 1]) end++
            if (end - frame + 1 >= MIN_SPEECH_FRAMES) {
                val startSample = max(0, frame * FRAME_SIZE - LEADING_PADDING)
                val endSample = min(input.size, (end + 1) * FRAME_SIZE + TRAILING_PADDING)
                if (ranges.isNotEmpty() && startSample <= ranges.last()[1]) {
                    ranges.last()[1] = max(ranges.last()[1], endSample)
                } else {
                    ranges.add(intArrayOf(startSample, endSample))
                }
            }
            frame = end + 1
        }
        if (ranges.isEmpty()) return Result(input, 0)

        // Preserve ordinary pauses. Only long gaps are shortened, never deleted whole.
        val keptRanges = mutableListOf<IntArray>()
        keptRanges.add(ranges.first())
        for (index in 1 until ranges.size) {
            val previous = keptRanges.last()
            val next = ranges[index]
            val gap = next[0] - previous[1]
            if (gap <= MAX_INTERNAL_SILENCE) {
                previous[1] = next[1]
            } else {
                val halfPause = MAX_INTERNAL_SILENCE / 2
                previous[1] += halfPause
                next[0] -= halfPause
                keptRanges.add(next)
            }
        }

        val keptSamples = keptRanges.sumOf { it[1] - it[0] }
        if (input.size - keptSamples < SAMPLE_RATE / 20) return Result(input, 0)
        val output = FloatArray(keptSamples)
        var destination = 0
        for ((start, end) in keptRanges) {
            input.copyInto(output, destination, start, end)
            destination += end - start
        }
        return Result(output, input.size - keptSamples)
    }
}
