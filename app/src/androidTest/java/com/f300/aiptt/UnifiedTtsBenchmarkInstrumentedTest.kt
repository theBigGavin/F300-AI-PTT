package com.f300.aiptt

import android.os.Build
import android.os.Debug
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.GeneratedAudio
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.WaveReader
import com.k2fsa.sherpa.onnx.getOfflineTtsConfig
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

/** One command per candidate; no two large models are kept alive in the same test process. */
@RunWith(AndroidJUnit4::class)
class UnifiedTtsBenchmarkInstrumentedTest {
    @Test
    fun measureSelectedEngine() {
        val arguments = InstrumentationRegistry.getArguments()
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val spec = EngineSpec.forName(arguments.getString("engine") ?: "current")
        val threads = arguments.getString("threads")?.toIntOrNull()?.coerceIn(1, 4) ?: 2
        val speed = arguments.getString("speed")?.toFloatOrNull()
            ?.takeIf { it.isFinite() && it > 0f } ?: 1.0f
        val maxWords = arguments.getString("maxWords")?.toIntOrNull()?.coerceIn(5, 100) ?: 20
        val preloadVoice = arguments.getString("preloadVoice") == "true"
        val outputName = arguments.getString("output")
            ?.takeIf { it.matches(Regex("[A-Za-z0-9._-]+")) }
            ?: "${spec.id}-$threads-s$speed-w$maxWords"
        val texts = loadTextCases(target)
        val outputDir = File(
            target.getExternalFilesDir(null),
            "benchmark/unified/$outputName",
        ).apply { mkdirs() }
        val report = JSONObject()
            .put("schemaVersion", 2)
            .put("engine", spec.id)
            .put("device", Build.MODEL)
            .put("abi", Build.SUPPORTED_ABIS.joinToString(","))
            .put("threads", threads)
            .put("speed", speed.toDouble())
            .put("maxWordsInSentence", maxWords)
            .put("preloadVoice", preloadVoice)
            .put("speakerId", spec.speakerId)
            .put("streamingSupported", spec.kind != EngineKind.PICO)
            .put("externalPhonemizer", spec.phonemesName?.let { "piper_phonemize 1.5.9 host fixture" } ?: JSONObject.NULL)
            .put("status", "running")
            .put("results", JSONArray())
        try {
            if (spec.kind == EngineKind.PICO) {
                runPico(spec, target.cacheDir, texts, outputDir, report)
            } else {
                runSherpa(spec, target, threads, speed, maxWords, preloadVoice, texts, outputDir, report)
            }
            report.put("status", "complete")
        } catch (error: Throwable) {
            report.put("status", "failed")
                .put("error", "${error.javaClass.simpleName}: ${error.message}")
            writeReport(outputDir, report)
            throw error
        }
        writeReport(outputDir, report)
        android.util.Log.i(TAG, report.toString())
        android.util.Log.i(TAG, "REPORT=${File(outputDir, "results.json").absolutePath}")
    }

    private fun runSherpa(
        spec: EngineSpec,
        target: android.content.Context,
        threads: Int,
        speed: Float,
        maxWords: Int,
        preloadVoice: Boolean,
        texts: List<BenchText>,
        outputDir: File,
        report: JSONObject,
    ) {
        val baseline = currentPssKb()
        val phonemes = loadPhonemes(target, spec)
        report.put("baselinePssKb", baseline)
        val initStarted = SystemClock.elapsedRealtime()
        var currentEngine: VoiceEngine? = null
        var tts: OfflineTts? = null
        try {
            if (preloadVoice) {
                val preloadStarted = SystemClock.elapsedRealtime()
                currentEngine = VoiceEngine(target).also { it.initializeAsr() }
                val wave = WaveReader.readWave(
                    InstrumentationRegistry.getInstrumentation().context.assets,
                    "test_zh.wav",
                )
                val pcm = ShortArray(wave.samples.size) { index ->
                    (wave.samples[index].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                }
                report.put("preloadRecognition", requireNotNull(currentEngine).recognize(pcm))
                    .put("preloadMs", SystemClock.elapsedRealtime() - preloadStarted)
                    .put("preloadPssKb", currentPssKb())
                    .put("preloadMemAvailableKb", memAvailableKb())
            }
            if (spec.kind == EngineKind.CURRENT) {
                val voice = currentEngine ?: VoiceEngine(target).also { currentEngine = it }
                tts = voice.ensureTts()
            } else {
                val modelDir = requireModelDir(target, spec)
                val config = getOfflineTtsConfig(
                    modelDir = modelDir.absolutePath,
                    modelName = spec.modelName,
                    acousticModelName = spec.acousticModelName,
                    vocoder = spec.vocoderName?.let { File(modelDir, it).absolutePath } ?: "",
                    lexicon = spec.lexicon,
                    dataDir = spec.dataDirName?.let { File(modelDir, it).absolutePath } ?: "",
                    ruleFsts = spec.ruleFsts.joinToString(",") { File(modelDir, it).absolutePath },
                    numThreads = threads,
                )
                tts = OfflineTts(assetManager = null, config = config)
            }
            val engine = tts
            report.put("initMs", SystemClock.elapsedRealtime() - initStarted)
                .put("loadedPssKb", currentPssKb())
                .put("loadedMemAvailableKb", memAvailableKb())
                .put("numSpeakers", engine.numSpeakers())
                .put("sampleRate", engine.sampleRate())
            engine.generateWithConfig(spec.warmupText, generationConfig(spec, "warmup", phonemes, speed, maxWords))

            val results = report.getJSONArray("results")
            texts.forEach { testCase ->
                val result = if (!spec.supports(testCase)) {
                    JSONObject()
                        .put("id", testCase.id)
                        .put("text", testCase.text)
                        .put("status", "skipped")
                        .put("reason", "该模型不承担此语言；正式链路应由对应语言引擎处理")
                } else {
                    try {
                        measureSherpa(engine, spec, testCase, phonemes, outputDir, speed, maxWords)
                    } catch (error: Throwable) {
                        JSONObject()
                            .put("id", testCase.id)
                            .put("text", testCase.text)
                            .put("status", "failed")
                            .put("error", "${error.javaClass.simpleName}: ${error.message}")
                    }
                }
                results.put(result)
                writeReport(outputDir, report)
            }
            val playbackCase = texts.first { it.id == spec.playbackCaseId }
            report.put("playback", try {
                StreamingPlaybackBenchmark.measureStreaming(
                    engine,
                    playbackCase.text,
                    generationConfig(spec, playbackCase.id, phonemes, speed, maxWords),
                )
            } catch (error: Throwable) {
                JSONObject()
                    .put("text", playbackCase.text)
                    .put("status", "failed")
                    .put("error", "${error.javaClass.simpleName}: ${error.message}")
            })
        } finally {
            if (currentEngine != null) currentEngine?.release() else tts?.release()
            report.put("releasedPssKb", currentPssKb())
        }
    }

    private fun measureSherpa(
        tts: OfflineTts,
        spec: EngineSpec,
        testCase: BenchText,
        phonemes: Map<String, Array<IntArray>>,
        outputDir: File,
        speed: Float,
        maxWords: Int,
    ): JSONObject {
        val startedAt = SystemClock.elapsedRealtime()
        var firstChunkMs = -1L
        var previousChunkAt = startedAt
        var maxCallbackGapMs = 0L
        var previousLastSample: Float? = null
        var maxChunkBoundaryJump = 0f
        val chunkArrivalMs = JSONArray()
        val chunkAudioMs = JSONArray()
        var chunkCount = 0
        val audio = tts.generateWithConfigAndCallback(
            testCase.text,
            generationConfig(spec, testCase.id, phonemes, speed, maxWords),
        ) { samples ->
            if (samples.isNotEmpty()) {
                val now = SystemClock.elapsedRealtime()
                if (firstChunkMs < 0) firstChunkMs = now - startedAt
                maxCallbackGapMs = maxOf(maxCallbackGapMs, now - previousChunkAt)
                previousChunkAt = now
                chunkArrivalMs.put(now - startedAt)
                chunkAudioMs.put(samples.size * 1000L / tts.sampleRate())
                previousLastSample?.let { previous ->
                    maxChunkBoundaryJump = maxOf(maxChunkBoundaryJump, abs(samples.first() - previous))
                }
                previousLastSample = samples.last()
                chunkCount++
            }
            1
        }
        val elapsedMs = SystemClock.elapsedRealtime() - startedAt
        assertTrue("No audio from ${spec.id}/${testCase.id}", audio.samples.isNotEmpty())
        assertTrue("No streaming callback from ${spec.id}/${testCase.id}", chunkCount > 0)
        return TtsBenchmarkAudio.saveAndMeasure(
            audio,
            testCase.text,
            elapsedMs,
            File(outputDir, "${testCase.id}.wav"),
        )
            .put("id", testCase.id)
            .put("status", "ok")
            .put("firstChunkMs", firstChunkMs)
            .put("lastChunkMs", previousChunkAt - startedAt)
            .put("maxCallbackGapMs", maxCallbackGapMs)
            .put("chunkCount", chunkCount)
            .put("chunkArrivalMs", chunkArrivalMs)
            .put("chunkAudioMs", chunkAudioMs)
            .put("maxChunkBoundaryJump", maxChunkBoundaryJump.toDouble())
    }

    private fun runPico(
        spec: EngineSpec,
        cacheDir: File,
        texts: List<BenchText>,
        outputDir: File,
        report: JSONObject,
    ) {
        report.put("baselinePssKb", currentPssKb())
        val initStarted = SystemClock.elapsedRealtime()
        val engine = SystemEnglishTts(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            report.put("initMs", SystemClock.elapsedRealtime() - initStarted)
                .put("loadedPssKb", currentPssKb())
                .put("sampleRate", 16_000)
            engine.synthesize(spec.warmupText, File(cacheDir, "pico-unified-warmup.wav")) { true }
            val results = report.getJSONArray("results")
            texts.forEach { testCase ->
                if (!spec.supports(testCase)) {
                    results.put(JSONObject()
                        .put("id", testCase.id)
                        .put("text", testCase.text)
                        .put("status", "skipped")
                        .put("reason", "Pico 仅作为英文对照"))
                } else {
                    val startedAt = SystemClock.elapsedRealtime()
                    val wave = engine.synthesize(
                        testCase.text,
                        File(cacheDir, "pico-unified-${testCase.id}.wav"),
                    ) { true }
                    val elapsedMs = SystemClock.elapsedRealtime() - startedAt
                    val result = TtsBenchmarkAudio.saveAndMeasure(
                        GeneratedAudio(wave.samples, wave.sampleRate),
                        testCase.text,
                        elapsedMs,
                        File(outputDir, "${testCase.id}.wav"),
                    )
                        .put("id", testCase.id)
                        .put("status", "ok")
                        .put("firstChunkMs", elapsedMs)
                        .put("chunkCount", 1)
                    if (testCase.id == spec.playbackCaseId) {
                        result.put("playback", StreamingPlaybackBenchmark.measureCompleted(
                            wave.samples,
                            wave.sampleRate,
                            testCase.text,
                        ))
                    }
                    results.put(result)
                    writeReport(outputDir, report)
                }
            }
        } finally {
            engine.close()
            report.put("releasedPssKb", currentPssKb())
        }
    }

    private fun requireModelDir(target: android.content.Context, spec: EngineSpec): File {
        val modelDir = File(target.getExternalFilesDir(null), "benchmark-models/${spec.modelDirName}")
        spec.requiredFiles.forEach { name ->
            assertTrue("Missing ${spec.id} model file: $name", File(modelDir, name).exists())
        }
        return modelDir
    }

    private fun loadTextCases(target: android.content.Context): List<BenchText> {
        val input = File(target.getExternalFilesDir(null), "benchmark-models/benchmark-texts.json")
        assertTrue("Missing shared benchmark texts", input.isFile)
        val array = JSONArray(input.readText(Charsets.UTF_8))
        return List(array.length()) { index ->
            val item = array.getJSONObject(index)
            BenchText(
                id = item.getString("id"),
                text = item.getString("text"),
                hasChinese = item.getBoolean("hasChinese"),
                hasEnglish = item.getBoolean("hasEnglish"),
            )
        }
    }

    private fun loadPhonemes(
        target: android.content.Context,
        spec: EngineSpec,
    ): Map<String, Array<IntArray>> {
        val name = spec.phonemesName ?: return emptyMap()
        val input = File(target.getExternalFilesDir(null), "benchmark-models/phonemes/$name.json")
        assertTrue("Missing phoneme fixture: $name", input.isFile)
        val root = JSONObject(input.readText(Charsets.UTF_8))
        val output = mutableMapOf<String, Array<IntArray>>()
        root.keys().forEach { key ->
            val sentences = root.getJSONArray(key)
            output[key] = Array(sentences.length()) { sentenceIndex ->
                val sentence = sentences.getJSONArray(sentenceIndex)
                IntArray(sentence.length()) { sentence.getInt(it) }
            }
        }
        return output
    }

    private fun generationConfig(
        spec: EngineSpec,
        caseId: String,
        phonemes: Map<String, Array<IntArray>>,
        speed: Float,
        maxWords: Int,
    ): GenerationConfig {
        val config = GenerationConfig(
            sid = spec.speakerId,
            speed = speed,
            extra = mapOf("max_words_in_sentence" to maxWords.toString()),
        )
        if (spec.phonemesName != null) {
            config.phonemeCodepoints = requireNotNull(phonemes[caseId]) {
                "Missing ${spec.id} phonemes for $caseId"
            }
        }
        return config
    }

    private fun currentPssKb(): Int = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss

    private fun memAvailableKb(): Long? = runCatching {
        File("/proc/meminfo").useLines { lines ->
            lines.firstOrNull { it.startsWith("MemAvailable:") }
                ?.split(Regex("\\s+"))?.getOrNull(1)?.toLong()
        }
    }.getOrNull()

    private fun writeReport(outputDir: File, report: JSONObject) {
        File(outputDir, "results.json").writeText(report.toString(2), Charsets.UTF_8)
    }

    private enum class EngineKind { CURRENT, EXTERNAL, PICO }

    private data class EngineSpec(
        val id: String,
        val kind: EngineKind,
        val modelDirName: String = "",
        val modelName: String = "",
        val acousticModelName: String = "",
        val vocoderName: String? = null,
        val lexicon: String = "",
        val dataDirName: String? = null,
        val phonemesName: String? = null,
        val ruleFsts: List<String> = emptyList(),
        val requiredFiles: List<String> = emptyList(),
        val speakerId: Int = 0,
        val supportsChinese: Boolean,
        val supportsEnglish: Boolean,
        val warmupText: String,
        val playbackCaseId: String,
    ) {
        fun supports(testCase: BenchText): Boolean =
            (!testCase.hasChinese || supportsChinese) && (!testCase.hasEnglish || supportsEnglish)

        companion object {
            fun forName(name: String): EngineSpec = when (name) {
                "current" -> EngineSpec(
                    id = name,
                    kind = EngineKind.CURRENT,
                    speakerId = 10,
                    supportsChinese = true,
                    supportsEnglish = false,
                    warmupText = "预热",
                    playbackCaseId = "long_zh",
                )
                "matcha" -> EngineSpec(
                    id = name,
                    kind = EngineKind.EXTERNAL,
                    modelDirName = "matcha-zh-en",
                    acousticModelName = "model-steps-3.onnx",
                    vocoderName = "vocos-16khz-univ.onnx",
                    lexicon = "lexicon.txt,lexicon-en-us.txt",
                    dataDirName = "espeak-ng-data",
                    ruleFsts = listOf("phone-zh.fst", "date-zh.fst", "number-zh.fst"),
                    requiredFiles = listOf(
                        "model-steps-3.onnx", "vocos-16khz-univ.onnx", "tokens.txt", "lexicon.txt",
                        "lexicon-en-us.txt", "phone-zh.fst", "date-zh.fst", "number-zh.fst", "espeak-ng-data",
                    ),
                    supportsChinese = true,
                    supportsEnglish = true,
                    warmupText = "预热，Warm up.",
                    playbackCaseId = "long_mixed",
                )
                "piper_zh" -> EngineSpec(
                    id = name,
                    kind = EngineKind.EXTERNAL,
                    modelDirName = "piper-zh-huayan-medium",
                    modelName = "zh_CN-huayan-medium.onnx",
                    phonemesName = "piper_zh",
                    requiredFiles = listOf("zh_CN-huayan-medium.onnx", "tokens.txt"),
                    supportsChinese = true,
                    supportsEnglish = true,
                    warmupText = "预热",
                    playbackCaseId = "long_mixed",
                )
                "piper_en" -> EngineSpec(
                    id = name,
                    kind = EngineKind.EXTERNAL,
                    modelDirName = "piper-en-lessac-low",
                    modelName = "en_US-lessac-low.onnx",
                    phonemesName = "piper_en",
                    requiredFiles = listOf("en_US-lessac-low.onnx", "tokens.txt"),
                    supportsChinese = false,
                    supportsEnglish = true,
                    warmupText = "Warm up.",
                    playbackCaseId = "long_en",
                )
                "pico" -> EngineSpec(
                    id = name,
                    kind = EngineKind.PICO,
                    supportsChinese = false,
                    supportsEnglish = true,
                    warmupText = "Warm up.",
                    playbackCaseId = "long_en",
                )
                else -> throw IllegalArgumentException(
                    "Unknown engine '$name'; expected current, matcha, piper_zh, piper_en or pico",
                )
            }
        }
    }

    private data class BenchText(
        val id: String,
        val text: String,
        val hasChinese: Boolean = false,
        val hasEnglish: Boolean = false,
    )

    companion object {
        private const val TAG = "F300UnifiedTts"
    }
}
