package com.f300.aiptt

import android.content.Context
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineParaformerModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.getOfflineTtsConfig

class VoiceEngine(private val context: Context) {
    private var recognizer: OfflineRecognizer? = null
    var tts: OfflineTts? = null
        private set

    fun initialize() {
        val modelConfig = OfflineModelConfig(
            paraformer = OfflineParaformerModelConfig(model = "models/asr/model.int8.onnx"),
            tokens = "models/asr/tokens.txt",
            modelType = "paraformer",
            numThreads = 2,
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
        tts = OfflineTts(
            assetManager = context.assets,
            config = getOfflineTtsConfig(
                modelDir = "models/tts",
                modelName = "model.onnx",
                lexicon = "lexicon.txt",
                ruleFsts = "models/tts/phone.fst,models/tts/date.fst,models/tts/number.fst",
                numThreads = 2,
            )
        )
    }

    @Synchronized
    fun recognize(samples: ShortArray): String {
        val engine = recognizer ?: throw IllegalStateException("离线识别模型尚未就绪")
        val stream = engine.createStream()
        try {
            stream.acceptWaveform(Pcm16.toFloats(samples), PttRecorder.SAMPLE_RATE)
            engine.decode(stream)
            return engine.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
    }

    fun release() {
        recognizer?.release()
        recognizer = null
        tts?.release()
        tts = null
    }
}
