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
                    acousticModelName = "model-steps-3.onnx",
                    vocoder = "models/tts-matcha/vocos-16khz-univ.onnx",
                    lexicon = "lexicon.txt,lexicon-en-us.txt",
                    ruleFsts = "models/tts-matcha/phone-zh.fst," +
                        "models/tts-matcha/date-zh.fst,models/tts-matcha/number-zh.fst",
                    numThreads = TTS_THREADS,
                ),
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
            val window = RecognitionWindow.resolve(size, PttRecorder.SAMPLE_RATE, final)
            val stream = engine.createStream()
            try {
                val windowAudio = audio.copyOfRange(window.start, window.endExclusive)
                val recognitionAudio = SilenceTrimmer.trim(windowAudio).samples
                stream.acceptWaveform(recognitionAudio, PttRecorder.SAMPLE_RATE)
                engine.decode(stream)
                lastText = engine.getResult(stream).text.trim()
                if (final) {
                    // A preview is only a sliding hint; the accepted draft always uses full audio.
                    finalDecodedSize = size
                    previewedSize = size
                    finalText = punctuate(lastText)
                    finalText
                } else {
                    previewedSize = size
                    lastText
                }
            } finally {
                stream.release()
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
    }
}
