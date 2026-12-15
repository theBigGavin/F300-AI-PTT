package com.f300.aiptt

/** Bounds offline preview work while preserving a full-audio final decode. */
internal object RecognitionWindow {
    const val PREVIEW_SECONDS = 4

    data class Range(val start: Int, val endExclusive: Int) {
        val size: Int get() = endExclusive - start
    }

    fun resolve(totalSamples: Int, sampleRate: Int, final: Boolean): Range {
        require(totalSamples >= 0) { "音频长度不能为负数" }
        require(sampleRate > 0) { "无效采样率" }
        val previewSamples = sampleRate * PREVIEW_SECONDS
        val start = if (final || totalSamples <= previewSamples) 0 else totalSamples - previewSamples
        return Range(start, totalSamples)
    }
}
