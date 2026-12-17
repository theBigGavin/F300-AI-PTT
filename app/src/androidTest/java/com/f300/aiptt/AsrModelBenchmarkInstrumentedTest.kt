package com.f300.aiptt

import android.os.Build
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineParaformerModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.k2fsa.sherpa.onnx.WaveData
import com.k2fsa.sherpa.onnx.WaveReader
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Isolated A/B benchmark. The candidate model is loaded from external files, never app assets. */
@RunWith(AndroidJUnit4::class)
class AsrModelBenchmarkInstrumentedTest {
    @Test
    fun compareCurrentParaformerWithStreamingBilingualZipformer() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        val testContext = instrumentation.context
        val arguments = InstrumentationRegistry.getArguments()
        val selectedEngine = arguments.getString("engine", "current")
        val selectedThreads = arguments.getString("threads")?.toIntOrNull()?.coerceIn(1, 4) ?: 4
        require(selectedEngine == "current" || selectedEngine == "candidate") {
            "Use -e engine current or -e engine candidate"
        }
        val modelDir = File(target.getExternalFilesDir(null), "benchmark-models/small-bilingual")
        val required = listOf(
            "encoder-epoch-99-avg-1.int8.onnx",
            "decoder-epoch-99-avg-1.onnx",
            "joiner-epoch-99-avg-1.int8.onnx",
            "tokens.txt",
        )
        required.forEach { name -> assertTrue("Missing benchmark model: $name", File(modelDir, name).isFile) }

        val samples = mutableListOf(BenchmarkSample("test_zh", WaveReader.readWave(testContext.assets, "test_zh.wav")))
        val candidateWaves = File(modelDir, "test_wavs").listFiles { file ->
            file.isFile && file.extension.equals("wav", ignoreCase = true)
        }.orEmpty().sortedBy { it.name }.take(3)
        assertTrue("Candidate package must contain bilingual test waves", candidateWaves.isNotEmpty())
        candidateWaves.forEach { file ->
            samples.add(BenchmarkSample("candidate/${file.name}", WaveReader.readWave(file.absolutePath)))
        }

        val report = JSONObject()
            .put("engine", selectedEngine)
            .put("device", Build.MODEL)
            .put("abi", Build.SUPPORTED_ABIS.joinToString(","))
            .put("threads", selectedThreads)
            .put("baselinePssKb", pssKb())
            .put("samples", JSONArray(samples.map { JSONObject()
                .put("name", it.name)
                .put("durationSec", it.wave.samples.size.toDouble() / it.wave.sampleRate)
                .put("sampleRate", it.wave.sampleRate) }))
        if (selectedEngine == "current") {
            report.put("result", benchmarkCurrent(samples, selectedThreads))
        } else {
            report.put("result", benchmarkCandidate(modelDir, samples, selectedThreads))
        }

        val output = File(target.getExternalFilesDir(null), "benchmark/asr-$selectedEngine-$selectedThreads.json").apply {
            parentFile?.mkdirs()
            writeText(report.toString(2), Charsets.UTF_8)
        }
        Log.i(TAG, "ASR_REPORT=${output.absolutePath}")
        Log.i(TAG, report.toString())
    }

    private fun benchmarkCurrent(samples: List<BenchmarkSample>, threads: Int): JSONObject {
        val initStarted = SystemClock.elapsedRealtime()
        val recognizer = OfflineRecognizer(
            assetManager = InstrumentationRegistry.getInstrumentation().targetContext.assets,
            config = OfflineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80),
                modelConfig = OfflineModelConfig(
                    paraformer = OfflineParaformerModelConfig(model = "models/asr/model.int8.onnx"),
                    tokens = "models/asr/tokens.txt",
                    modelType = "paraformer",
                    numThreads = threads,
                    provider = "cpu",
                ),
                decodingMethod = "greedy_search",
            ),
        )
        val initMs = SystemClock.elapsedRealtime() - initStarted
        return try {
            val results = JSONArray()
            samples.forEach { sample ->
                val previewStarted = SystemClock.elapsedRealtime()
                val preview = decodeOffline(recognizer, sample.wave, sample.wave.samples.size / 2)
                val previewMs = SystemClock.elapsedRealtime() - previewStarted
                val finalStarted = SystemClock.elapsedRealtime()
                val text = decodeOffline(recognizer, sample.wave, sample.wave.samples.size)
                val finalMs = SystemClock.elapsedRealtime() - finalStarted
                results.put(JSONObject()
                    .put("sample", sample.name)
                    .put("previewMs", previewMs)
                    .put("previewText", preview)
                    .put("finalMs", finalMs)
                    .put("finalRtf", ratio(finalMs, sample.wave))
                    .put("text", text))
                Log.i(TAG, "CURRENT ${sample.name} previewMs=$previewMs finalMs=$finalMs text=$text")
            }
            JSONObject()
                .put("initMs", initMs)
                .put("pssKb", pssKb())
                .put("results", results)
        } finally {
            recognizer.release()
        }
    }

    private fun benchmarkCandidate(modelDir: File, samples: List<BenchmarkSample>, threads: Int): JSONObject {
        val config = OnlineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = File(modelDir, "encoder-epoch-99-avg-1.int8.onnx").absolutePath,
                    decoder = File(modelDir, "decoder-epoch-99-avg-1.onnx").absolutePath,
                    joiner = File(modelDir, "joiner-epoch-99-avg-1.int8.onnx").absolutePath,
                ),
                tokens = File(modelDir, "tokens.txt").absolutePath,
                numThreads = threads,
                provider = "cpu",
                modelType = "",
            ),
            enableEndpoint = false,
            decodingMethod = "greedy_search",
        )
        val initStarted = SystemClock.elapsedRealtime()
        val recognizer = OnlineRecognizer(assetManager = null, config = config)
        val initMs = SystemClock.elapsedRealtime() - initStarted
        return try {
            val results = JSONArray()
            samples.forEach { sample ->
                val stream = recognizer.createStream()
                try {
                    var offset = 0
                    var decodeCalls = 0
                    var decodeMs = 0L
                    var preview = ""
                    val previewTarget = sample.wave.samples.size / 2
                    while (offset < sample.wave.samples.size) {
                        val end = minOf(offset + sample.wave.sampleRate / 10, sample.wave.samples.size)
                        stream.acceptWaveform(sample.wave.samples.copyOfRange(offset, end), sample.wave.sampleRate)
                        val started = SystemClock.elapsedRealtime()
                        while (recognizer.isReady(stream)) {
                            recognizer.decode(stream)
                            decodeCalls++
                        }
                        decodeMs += SystemClock.elapsedRealtime() - started
                        if (preview.isBlank() && end >= previewTarget) {
                            preview = recognizer.getResult(stream).text.trim()
                        }
                        offset = end
                    }
                    stream.inputFinished()
                    val tailStarted = SystemClock.elapsedRealtime()
                    while (recognizer.isReady(stream)) {
                        recognizer.decode(stream)
                        decodeCalls++
                    }
                    val tailMs = SystemClock.elapsedRealtime() - tailStarted
                    decodeMs += tailMs
                    val text = recognizer.getResult(stream).text.trim()
                    results.put(JSONObject()
                        .put("sample", sample.name)
                        .put("previewText", preview)
                        .put("incrementalDecodeMs", decodeMs)
                        .put("incrementalRtf", ratio(decodeMs, sample.wave))
                        .put("finalTailMs", tailMs)
                        .put("decodeCalls", decodeCalls)
                        .put("text", text))
                    Log.i(TAG, "CANDIDATE ${sample.name} decodeMs=$decodeMs tailMs=$tailMs calls=$decodeCalls text=$text")
                } finally {
                    stream.release()
                }
            }
            JSONObject()
                .put("initMs", initMs)
                .put("pssKb", pssKb())
                .put("results", results)
        } finally {
            recognizer.release()
        }
    }

    private fun decodeOffline(recognizer: OfflineRecognizer, wave: WaveData, count: Int): String {
        val stream = recognizer.createStream()
        return try {
            stream.acceptWaveform(wave.samples.copyOf(count.coerceIn(0, wave.samples.size)), wave.sampleRate)
            recognizer.decode(stream)
            recognizer.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
    }

    private fun ratio(elapsedMs: Long, wave: WaveData): Double {
        val durationMs = wave.samples.size * 1000.0 / wave.sampleRate
        return elapsedMs / durationMs
    }

    private fun pssKb(): Int {
        val info = Debug.MemoryInfo()
        Debug.getMemoryInfo(info)
        return info.totalPss
    }

    private data class BenchmarkSample(val name: String, val wave: WaveData)

    companion object {
        private const val TAG = "F300AsrBenchmark"
    }
}
