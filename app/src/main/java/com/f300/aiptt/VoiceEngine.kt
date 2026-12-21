package com.f300.aiptt

import android.content.Context
import android.os.Process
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
            if (size < PttRecorder.SAMPLE_RATE / 2) return@synchronized ""
            if (final && finalDecodedSize == size) return@synchronized finalText
            if (!final && previewedSize == size) return@synchronized lastText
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
            val maxSegment = PttRecorder.SAMPLE_RATE * MAX_SEGMENT_SECONDS
            val search = PttRecorder.SAMPLE_RATE * BOUNDARY_SEARCH_SECONDS
            while (size - committedUntil > maxSegment + search) {
                val upper = committedUntil + maxSegment
                val boundary = AudioSegmentBoundary.choose(audio, upper - search, upper)
                val part = decodeRange(committedUntil, boundary)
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
                finalText = punctuate(combined)
                finalText
            } else {
                previewedSize = size
                lastText = combined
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
        private const val ASR_THREADS = 4
        private const val PUNCTUATION_THREADS = 2
        private const val TTS_THREADS = 4
        private const val TTS_MAX_SENTENCES = 8
        const val MAX_SEGMENT_SECONDS = 10
        const val BOUNDARY_SEARCH_SECONDS = 1
    }
}

/** Chooses a low-energy frame boundary near a long-recording segment limit. */
internal object AudioSegmentBoundary {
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
}

private fun Char.isAsciiWordChar(): Boolean = this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'
