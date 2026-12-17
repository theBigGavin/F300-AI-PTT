package com.f300.aiptt

/** Real-time preview always covers the complete utterance so no earlier ASR text is dropped. */
internal object RecognitionWindow {
    data class Range(val start: Int, val endExclusive: Int) {
        val size: Int get() = endExclusive - start
    }

    fun resolve(totalSamples: Int, sampleRate: Int, final: Boolean): Range {
        require(totalSamples >= 0) { "音频长度不能为负数" }
        require(sampleRate > 0) { "无效采样率" }
        return Range(0, totalSamples)
    }
}
