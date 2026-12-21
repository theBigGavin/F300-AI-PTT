package com.f300.aiptt

import java.util.concurrent.ConcurrentHashMap

/**
 * In-memory bank of pre-synthesized, same-language conversational fillers ("嗯…", "让我想一下…").
 * Filler PCM is generated during service warm-up, never on the latency-critical playback path.
 * Only lexically neutral hesitation phrases belong here; tests/evaluation can disable insertion.
 */
internal class PcmFillerBank {
    data class Clip(val language: String, val text: String, val samples: FloatArray, val sampleRate: Int) {
        val durationMs: Long get() = if (sampleRate > 0) samples.size * 1000L / sampleRate else 0L
    }

    private val clips = ConcurrentHashMap<String, MutableList<Clip>>()

    fun add(language: String, text: String, samples: FloatArray, sampleRate: Int): Boolean {
        if (samples.isEmpty() || sampleRate <= 0 || samples.any { !it.isFinite() }) return false
        val list = clips.computeIfAbsent(language) { mutableListOf() }
        synchronized(list) { list.add(Clip(language, text, samples.copyOf(), sampleRate)) }
        return true
    }

    fun clips(language: String): List<Clip> {
        val list = clips[language] ?: return emptyList()
        return synchronized(list) { list.toList() }
    }

    fun totalDurationMs(language: String): Long = clips(language).sumOf { it.durationMs }

    /**
     * Returns a deterministic sequence of cached same-language fillers totaling at least [minDurationMs].
     * Returns null when the bank is cold/empty so the caller simply falls back to real synthesis.
     */
    fun compose(language: String, minDurationMs: Long, maxClips: Int = 5, startIndex: Int = 0): FloatArray? {
        val available = clips(language).sortedByDescending { it.durationMs }
        if (available.isEmpty() || minDurationMs <= 0 || maxClips <= 0) return null
        val chosen = ArrayList<Clip>(maxClips)
        var total = 0L
        var cursor = ((startIndex % available.size) + available.size) % available.size
        while (total < minDurationMs && chosen.size < maxClips) {
            val clip = available[cursor % available.size]
            // Two long thinking fillers are enough; avoid machine-gun repetition of one short clip.
            if (chosen.isNotEmpty() && clip.text == chosen.last().text && available.size > 1) cursor++
            val next = available[cursor % available.size]
            chosen.add(next)
            total += next.durationMs
            cursor = (cursor + 1) % available.size
        }
        if (total < minDurationMs) return null
        val output = FloatArray(chosen.sumOf { it.samples.size })
        var offset = 0
        for (clip in chosen) {
            clip.samples.copyInto(output, offset)
            offset += clip.samples.size
        }
        return output
    }

    fun clear() = clips.clear()
}
