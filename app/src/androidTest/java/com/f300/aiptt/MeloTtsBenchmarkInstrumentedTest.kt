package com.f300.aiptt

import android.os.Build
import android.os.Debug
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.getOfflineTtsConfig
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Isolated bilingual candidate benchmark; never changes the production TTS configuration. */
@RunWith(AndroidJUnit4::class)
class MeloTtsBenchmarkInstrumentedTest {
    @Test
    fun measureChineseEnglishAndMixedSpeech() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        val threads = InstrumentationRegistry.getArguments().getString("threads")?.toIntOrNull()?.coerceIn(1, 4) ?: 2
        val modelDir = File(target.getExternalFilesDir(null), "benchmark-models/melo-zh-en")
        listOf("model.onnx", "lexicon.txt", "tokens.txt").forEach { name ->
            assertTrue("Missing MeloTTS model file: $name", File(modelDir, name).isFile)
        }
        val outputDir = File(target.getExternalFilesDir(null), "benchmark/melo-$threads").apply { mkdirs() }
        val baseline = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss
        val initStarted = SystemClock.elapsedRealtime()
        val tts = OfflineTts(
            assetManager = null,
            config = getOfflineTtsConfig(
                modelDir = modelDir.absolutePath,
                modelName = "model.onnx",
                lexicon = "lexicon.txt",
                numThreads = threads,
            )
        )
        val initMs = SystemClock.elapsedRealtime() - initStarted
        try {
            val loaded = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss
            tts.generate("预热", sid = 0, speed = 1.0f)
            val results = JSONArray()
            TEXTS.forEachIndexed { index, text ->
                val started = SystemClock.elapsedRealtime()
                val audio = tts.generate(text, sid = 0, speed = 1.0f)
                val elapsedMs = SystemClock.elapsedRealtime() - started
                val output = File(outputDir, "$index.wav")
                results.put(TtsBenchmarkAudio.saveAndMeasure(audio, text, elapsedMs, output))
            }
            val report = JSONObject()
                .put("device", Build.MODEL)
                .put("abi", Build.SUPPORTED_ABIS.joinToString(","))
                .put("threads", threads)
                .put("initMs", initMs)
                .put("baselinePssKb", baseline)
                .put("loadedPssKb", loaded)
                .put("numSpeakers", tts.numSpeakers())
                .put("results", results)
            File(outputDir, "results.json").writeText(report.toString(2), Charsets.UTF_8)
            android.util.Log.i("F300MeloBenchmark", report.toString())
        } finally {
            tts.release()
        }
    }

    /** Opt-in listening check; excluded from ordinary unattended benchmark runs. */
    @Test
    fun playSavedSamplesForListening() {
        org.junit.Assume.assumeTrue(
            "Pass -e play 1 to audition the saved raw samples",
            InstrumentationRegistry.getArguments().getString("play") == "1",
        )
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val outputDir = File(target.getExternalFilesDir(null), "benchmark/melo-2")
        TtsBenchmarkAudio.playSaved(outputDir, TEXTS.size)
    }

    companion object {
        private val TEXTS = listOf(
            "AI",
            "Hello F300, this is an offline English test.",
            "你好，Hello F300，现在支持中英文混读。",
            "你好，这是声谈离线语音基准测试。今天天气怎么样？",
        )
    }
}
