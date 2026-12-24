package com.f300.aiptt

import android.content.Context
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineParaformerModelConfig
import com.k2fsa.sherpa.onnx.OfflinePunctuation
import com.k2fsa.sherpa.onnx.OfflinePunctuationConfig
import com.k2fsa.sherpa.onnx.OfflinePunctuationModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.getOfflineTtsConfig
import kotlin.math.sqrt

class VoiceEngine(private val context: Context) {
    private var recognizer: OfflineRecognizer? = null
    @Volatile private var punctuation: OfflinePunctuation? = null
    private val punctuationLock = Any()
    private val punctuationExecutor = VoiceThreads.single("f300-punctuation", Process.THREAD_PRIORITY_BACKGROUND)
    private val ttsLock = Any()
    @Volatile private var released = false
    @Volatile var tts: OfflineTts? = null
        private set

    /** Test and utility entry point that explicitly needs ASR and Matcha. */
    fun initialize() {
        initializeAsr()
        ensureTts()
    }

    /** ASR can be initialized independently for staged setup; punctuation warms up separately. */
    @Synchronized
    fun initializeAsr() {
        check(!released) { "语音引擎已释放" }
        if (recognizer != null) return
        val modelConfig = OfflineModelConfig(
            paraformer = OfflineParaformerModelConfig(model = "models/asr/model.int8.onnx"),
            tokens = "models/asr/tokens.txt",
            modelType = "paraformer",
            // F300 has four homogeneous Cortex-A7 cores. availableProcessors() only reports
            // currently online cores and can incorrectly select one thread during idle hotplug.
            // Round 79 re-tested ORT intra-op threads with the real PTT capture path: 2 threads was
            // clearly slower (6.46 s audio -> 2645 ms, 7.94 s not finished in the measurement
            // window); 3 vs 4 threads was within run-to-run variance (7.94 s final: 2101/2681 ms
            // vs 2515/2479/1616 ms), so the previously validated 4-thread setting is kept. The
            // latency wins came from scheduling, snapshot reuse and warm-up, not fewer threads.
            numThreads = ASR_THREADS,
            provider = "cpu",
        )
        recognizer = OfflineRecognizer(
            assetManager = context.assets,
            config = OfflineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80),
                modelConfig = modelConfig,
                decodingMethod = "greedy_search",
            )
        )
        punctuationExecutor.execute {
            try {
                ensurePunctuation()
            } catch (error: Throwable) {
                Log.w(TAG, "Background punctuation warmup failed", error)
            }
        }
    }

    private fun ensurePunctuation(): OfflinePunctuation? {
        if (released) return null
        punctuation?.let { return it }
        synchronized(punctuationLock) {
            if (released) return null
            punctuation?.let { return it }
            val created = try {
                OfflinePunctuation(
                    assetManager = context.assets,
                    config = OfflinePunctuationConfig(
                        model = OfflinePunctuationModelConfig(
                            ctTransformer = "models/punctuation/model.int8.onnx",
                            numThreads = PUNCTUATION_THREADS,
                        )
                    )
                )
            } catch (error: Throwable) {
                Log.w(TAG, "Punctuation model unavailable; using raw ASR text", error)
                return null
            }
            if (released) {
                created.release()
                return null
            }
            punctuation = created
            return created
        }
    }

    private fun punctuate(text: String): String {
        if (text.isBlank()) return text
        return try {
            (punctuation ?: ensurePunctuation())?.addPunctuation(text)?.trim()?.ifBlank { text } ?: text
        } catch (_: Throwable) {
            // A punctuation failure must never discard a valid ASR draft.
            text
        }
    }

    /** Matcha stays resident alongside ASR; Chinese and English share one model. */
    fun ensureTts(): OfflineTts {
        check(!released) { "语音引擎已释放" }
        tts?.let { return it }
        synchronized(ttsLock) {
            check(!released) { "语音引擎已释放" }
            tts?.let { return it }
            val created = OfflineTts(
                assetManager = context.assets,
                config = getOfflineTtsConfig(
                    modelDir = "models/tts-matcha",
                    acousticModelName = "model-steps-2-int8.onnx",
                    vocoder = "models/tts-matcha/vocos-16khz-univ-int8.onnx",
                    lexicon = "lexicon.txt,lexicon-en-us.txt",
                    ruleFsts = "models/tts-matcha/phone-zh.fst," +
                        "models/tts-matcha/date-zh.fst,models/tts-matcha/number-zh.fst",
                    numThreads = TTS_THREADS,
                ).apply {
                    // Keep consecutive Chinese sentences in one native tensor pass; the upstream
                    // default of one forces a full acoustic+vocoder round trip per sentence.
                    maxNumSentences = TTS_MAX_SENTENCES
                },
            )
            tts = created
            return created
        }
    }

    fun newStreamingSession(): StreamingRecognition = StreamingRecognition()

    inner class StreamingRecognition internal constructor() {
        // At most 60 seconds / 3.84 MB: small enough to stay in RAM and avoid flash I/O.
        private var audio = FloatArray(PttRecorder.SAMPLE_RATE * 2)
        private var size = 0
        private var previewedSize = -1
        private var finalDecodedSize = -1
        private var lastText = ""
        private var finalText = ""
        private var committedUntil = 0
        private val committedText = StringBuilder()

        fun append(samples: ShortArray) = synchronized(this@VoiceEngine) {
            val converted = Pcm16.toFloats(samples)
            val required = size + converted.size
            if (required > audio.size) {
                audio = audio.copyOf(maxOf(required, audio.size * 2))
            }
            converted.copyInto(audio, size)
            size = required
        }

        fun decode(final: Boolean = false): String = synchronized(this@VoiceEngine) {
            if (size < MIN_DECODE_SAMPLES) return@synchronized ""
            if (final && finalDecodedSize == size) return@synchronized finalText
            if (!final && previewedSize == size) return@synchronized lastText
            val decodeStartedAt = SystemClock.elapsedRealtime()
            val previousPreviewSize = previewedSize
            if (final && previousPreviewSize > 0 && AsrFinalReuse.canReuseFinal(audio, previousPreviewSize, size)) {
                val stats = AsrFinalReuse.tailStats(audio, previousPreviewSize, size)
                val beforePunctuationAt = SystemClock.elapsedRealtime()
                finalDecodedSize = size
                previewedSize = size
                finalText = punctuate(lastText)
                Log.i(PERF_TAG, "decode final=true reusedPreview=true audioMs=${size * 1000 / PttRecorder.SAMPLE_RATE} previewAudioMs=${previousPreviewSize * 1000 / PttRecorder.SAMPLE_RATE} tailMs=${stats.tailMs} tailRms=${"%.4f".format(stats.rms)} tailPeak=${"%.4f".format(stats.peakFrameRms)} voicedRun=${stats.maxVoicedRunFrames} decodeMs=0 punctuateMs=${SystemClock.elapsedRealtime() - beforePunctuationAt} chars=${finalText.length}")
                return@synchronized finalText
            }
            val engine = recognizer ?: throw IllegalStateException("离线识别模型尚未就绪")
            fun decodeRange(start: Int, end: Int): String {
                if (end - start < PttRecorder.SAMPLE_RATE / 5) return ""
                val stream = engine.createStream()
                try {
                    val trimmed = SilenceTrimmer.trim(audio.copyOfRange(start, end)).samples
                    if (trimmed.size < PttRecorder.SAMPLE_RATE / 5) return ""
                    stream.acceptWaveform(trimmed, PttRecorder.SAMPLE_RATE)
                    engine.decode(stream)
                    return engine.getResult(stream).text.trim()
                } finally {
                    stream.release()
                }
            }
            fun join(left: String, right: String): String {
                if (left.isEmpty()) return right
                if (right.isEmpty()) return left
                val needSpace = left.last().isAsciiWordChar() && right.first().isAsciiWordChar()
                return if (needSpace) "$left $right" else left + right
            }
            // Previews commit finished phrases at pauses once the uncommitted tail exceeds the
            // preview limit (Round 124), so every preview only re-decodes a bounded tail instead of
            // the whole recording; final keeps the validated 10 s segmentation for any remaining tail.
            while (true) {
                val boundary = StreamingSegmentPolicy.nextBoundary(audio, committedUntil, size, final) ?: break
                val segmentStartedAt = SystemClock.elapsedRealtime()
                val part = decodeRange(committedUntil, boundary)
                Log.i(
                    PERF_TAG,
                    "segment final=$final fromMs=${committedUntil * 1000 / PttRecorder.SAMPLE_RATE} " +
                        "toMs=${boundary * 1000 / PttRecorder.SAMPLE_RATE} decodeMs=${SystemClock.elapsedRealtime() - segmentStartedAt} chars=${part.length}",
                )
                if (part.isNotEmpty()) {
                    val merged = join(committedText.toString(), part)
                    committedText.setLength(0); committedText.append(merged)
                }
                committedUntil = boundary
            }
            val tail = decodeRange(committedUntil, size)
            val combined = join(committedText.toString(), tail)
            if (final) {
                committedUntil = size
                committedText.setLength(0); committedText.append(combined)
                finalDecodedSize = size
                previewedSize = size
                lastText = combined
                val beforePunctuationAt = SystemClock.elapsedRealtime()
                finalText = punctuate(combined)
                val tailNote = if (previousPreviewSize > 0 && previousPreviewSize < size) {
                    val stats = AsrFinalReuse.tailStats(audio, previousPreviewSize, size)
                    " previewAudioMs=${previousPreviewSize * 1000 / PttRecorder.SAMPLE_RATE} tailMs=${stats.tailMs} tailRms=${"%.4f".format(stats.rms)} tailPeak=${"%.4f".format(stats.peakFrameRms)} voicedRun=${stats.maxVoicedRunFrames}"
                } else ""
                Log.i(PERF_TAG, "decode final=true reusedPreview=false audioMs=${size * 1000 / PttRecorder.SAMPLE_RATE} decodeMs=${beforePunctuationAt - decodeStartedAt} punctuateMs=${SystemClock.elapsedRealtime() - beforePunctuationAt} chars=${finalText.length}$tailNote")
                finalText
            } else {
                previewedSize = size
                lastText = combined
                Log.i(PERF_TAG, "decode final=false audioMs=${size * 1000 / PttRecorder.SAMPLE_RATE} decodeMs=${SystemClock.elapsedRealtime() - decodeStartedAt} chars=${combined.length}")
                combined
            }
        }
    }

    @Synchronized
    fun recognize(samples: ShortArray): String {
        val engine = recognizer ?: throw IllegalStateException("离线识别模型尚未就绪")
        val stream = engine.createStream()
        try {
            val recognitionAudio = SilenceTrimmer.trim(Pcm16.toFloats(samples)).samples
            stream.acceptWaveform(recognitionAudio, PttRecorder.SAMPLE_RATE)
            engine.decode(stream)
            return punctuate(engine.getResult(stream).text.trim())
        } finally {
            stream.release()
        }
    }

    @Synchronized
    fun release() {
        if (released) return
        released = true
        recognizer?.release()
        recognizer = null
        punctuationExecutor.shutdown()
        synchronized(punctuationLock) {
            punctuation?.release()
            punctuation = null
        }
        synchronized(ttsLock) {
            tts?.release()
            tts = null
        }
    }

    companion object {
        private const val TAG = "F300VoiceEngine"
        private const val PERF_TAG = "F300AsrPerf"
        private const val MIN_DECODE_SAMPLES = PttRecorder.SAMPLE_RATE * 30 / 100 // 300 ms
        private const val ASR_THREADS = 4
        private const val PUNCTUATION_THREADS = 2
        private const val TTS_THREADS = 4
        private const val TTS_MAX_SENTENCES = 8
        const val MAX_SEGMENT_SECONDS = 10
        const val BOUNDARY_SEARCH_SECONDS = 1
        const val MIN_SEGMENT_SECONDS = 4
    }
}

/**
 * Chooses how much audio each preview may decode at once.
 *
 * The R123 measurements showed preview decode cost growing ~linearly with the uncommitted tail
 * (0.2 s → 4.2 s), so visible text updates slowed from ~0.3 s to 4-7 s during a long press. Preview
 * decodes therefore commit a finished phrase at a real pause as soon as the uncommitted tail passes
 * the preview limit: the next preview only re-decodes the remaining bounded tail. Committed text is
 * never re-decoded (final appends only the remaining tail). Short utterances and the final decode
 * of any remaining >10 s tail keep the validated R123 silence-aware 10 s segmentation.
 */
internal object StreamingSegmentPolicy {
    data class Limits(val maxMs: Long, val minMs: Long, val overflowMs: Long)

    /** Final decode: the validated R123 rule (10 s cap, ≥120 ms pause search window ±1 s). */
    const val FINAL_MAX_MS = 10_000L
    const val FINAL_MIN_MS = 4_000L
    const val FINAL_OVERFLOW_MS = 1_000L

    /** Preview decode: tail is committed at a pause once it exceeds 4.5 s, bounding each preview. */
    const val PREVIEW_MAX_MS = 3_500L
    const val PREVIEW_MIN_MS = 1_500L
    const val PREVIEW_OVERFLOW_MS = 1_000L

    fun limits(final: Boolean): Limits =
        if (final) Limits(FINAL_MAX_MS, FINAL_MIN_MS, FINAL_OVERFLOW_MS)
        else Limits(PREVIEW_MAX_MS, PREVIEW_MIN_MS, PREVIEW_OVERFLOW_MS)

    fun shouldCommit(tailMs: Long, final: Boolean): Boolean {
        val limits = limits(final)
        return tailMs > limits.maxMs + limits.overflowMs
    }

    /**
     * Next segment boundary for the uncommitted tail, or null while it is still within the limit.
     * A silence-aware cut at a real pause is preferred; the old quietest-frame rule is the fallback.
     */
    fun nextBoundary(
        samples: FloatArray,
        committedUntil: Int,
        size: Int,
        final: Boolean,
        sampleRate: Int = PttRecorder.SAMPLE_RATE,
    ): Int? {
        val limits = limits(final)
        val maxSamples = (sampleRate * limits.maxMs / 1000L).toInt()
        val minSamples = (sampleRate * limits.minMs / 1000L).toInt()
        val overflowSamples = (sampleRate * limits.overflowMs / 1000L).toInt()
        if (size - committedUntil <= maxSamples + overflowSamples) return null
        val upper = committedUntil + maxSamples
        return AudioSegmentBoundary.chooseSilenceAware(
            samples = samples,
            minEnd = committedUntil + minSamples,
            limit = upper,
            overflowSamples = overflowSamples,
        ) ?: AudioSegmentBoundary.choose(samples, upper - overflowSamples, upper)
    }
}

/** Chooses a low-energy frame boundary near a long-recording segment limit. */
internal object AudioSegmentBoundary {
    const val FRAME_SIZE = 320 // 20 ms at 16 kHz
    const val SILENCE_RMS = 0.012f // the same speech gate the final-reuse check uses
    const val MIN_SILENCE_MS = 120L

    fun choose(samples: FloatArray, searchStart: Int, upperExclusive: Int): Int {
        val frame = 320 // 20 ms at 16 kHz
        val start = searchStart.coerceAtLeast(0)
        val end = upperExclusive.coerceAtMost(samples.size)
        if (end - start <= frame) return end.coerceAtLeast(start + 1)
        var best = end
        var bestEnergy = Double.MAX_VALUE
        var index = start
        while (index + frame <= end) {
            var energy = 0.0
            for (offset in 0 until frame) {
                val value = samples[index + offset].toDouble()
                energy += value * value
            }
            if (energy < bestEnergy) {
                bestEnergy = energy
                best = index + frame / 2
            }
            index += frame
        }
        return best.coerceIn(start + 1, end)
    }

    /**
     * Prefers a cut inside a real pause rather than inside a word.
     *
     * `choose` picks the quietest 20 ms frame in the last second before the segment cap, which on
     * continuous speech (counting, dictation) is still inside a word: the committed part ends
     * mid-syllable, the following segment starts mid-syllable and both decoders lose that
     * character, permanently, because the committed text is never re-decoded. A pause of
     * [MIN_SILENCE_MS] below [SILENCE_RMS] is safe instead. The pause closest to the cap wins, so
     * segments stay as long as the cap allows; if none fits before the cap, a pause just after the
     * cap is used ([overflowSamples] wide), and only if there is no such pause does the caller fall
     * back to the quietest frame.
     *
     * @return the sample index to cut at, or null when no pause qualifies.
     */
    fun chooseSilenceAware(
        samples: FloatArray,
        minEnd: Int,
        limit: Int,
        overflowSamples: Int,
    ): Int? {
        val start = minEnd.coerceAtLeast(0)
        val cap = limit.coerceAtMost(samples.size)
        val windowEnd = (limit + overflowSamples).coerceAtMost(samples.size)
        if (cap - start <= FRAME_SIZE) return null
        var bestBefore: Int? = null
        var bestAfter: Int? = null
        var index = start
        while (index + FRAME_SIZE <= windowEnd) {
            if (frameRms(samples, index) < SILENCE_RMS) {
                val runStart = index
                var runEnd = index
                while (runEnd + FRAME_SIZE <= windowEnd && frameRms(samples, runEnd) < SILENCE_RMS) {
                    runEnd += FRAME_SIZE
                }
                if ((runEnd - runStart) * 1000L / PttRecorder.SAMPLE_RATE >= MIN_SILENCE_MS) {
                    val candidate = silenceCut(runStart, runEnd, cap)
                    if (candidate != null) {
                        if (candidate <= cap) {
                            if (candidate >= start) bestBefore = candidate
                        } else if (bestAfter == null) {
                            bestAfter = candidate
                        }
                    }
                }
                index = runEnd
            } else {
                index += FRAME_SIZE
            }
        }
        return bestBefore ?: bestAfter
    }

    /** Cut in the middle of a pause, or exactly at the cap when the pause covers it. */
    private fun silenceCut(runStart: Int, runEnd: Int, cap: Int): Int? {
        if (runStart <= cap && cap < runEnd) return cap
        val center = runStart + (runEnd - runStart) / 2
        return if (center > runStart && center < runEnd) center else null
    }

    private fun frameRms(samples: FloatArray, start: Int): Float {
        var sum = 0.0
        for (offset in 0 until FRAME_SIZE) {
            val value = samples[start + offset].toDouble()
            sum += if (value.isFinite()) value * value else 0.0
        }
        return sqrt(sum / FRAME_SIZE).toFloat()
    }
}

private fun Char.isAsciiWordChar(): Boolean = this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'
