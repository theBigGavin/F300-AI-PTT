package com.f300.aiptt

import android.os.Build
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.getOfflineTtsConfig
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Measures the production Chinese model with no ASR model resident and no audio playback cost. */
@RunWith(AndroidJUnit4::class)
class TtsThreadBenchmarkInstrumentedTest {
    @Test
    fun compareTwoThreeAndFourThreads() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        val requestedThreads = InstrumentationRegistry.getArguments().getString("threads")?.toIntOrNull()
        val threadOptions = if (requestedThreads != null && requestedThreads in 1..4) listOf(requestedThreads) else listOf(2, 3, 4)
        val report = JSONObject()
            .put("device", Build.MODEL)
            .put("abi", Build.SUPPORTED_ABIS.joinToString(","))
            .put("text", TEXT)
            .put("speaker", SPEAKER)
            .put("warmupRuns", 1)
            .put("measuredRuns", 2)
            .put("baselinePssKb", pssKb())
        val configurations = JSONArray()

        threadOptions.forEach { threads ->
            val initStarted = SystemClock.elapsedRealtime()
            val tts = OfflineTts(
                assetManager = target.assets,
                config = getOfflineTtsConfig(
                    modelDir = "models/tts",
                    modelName = "model.onnx",
                    lexicon = "lexicon.txt",
                    ruleFsts = "models/tts/phone.fst,models/tts/date.fst,models/tts/number.fst",
                    numThreads = threads,
                ),
            )
            val initMs = SystemClock.elapsedRealtime() - initStarted
            try {
                assertEquals(8000, tts.sampleRate())
                generateChecked(tts) // Warm up native kernels and lazily initialized text rules.
                val runs = JSONArray()
                repeat(2) { iteration ->
                    val started = SystemClock.elapsedRealtime()
                    val audio = generateChecked(tts)
                    val elapsedMs = SystemClock.elapsedRealtime() - started
                    val durationSec = audio.samples.size.toDouble() / audio.sampleRate
                    val rtf = elapsedMs / 1000.0 / durationSec
                    runs.put(JSONObject()
                        .put("iteration", iteration + 1)
                        .put("elapsedMs", elapsedMs)
                        .put("audioSamples", audio.samples.size)
                        .put("audioDurationSec", durationSec)
                        .put("rtf", rtf))
                    Log.i(TAG, "threads=$threads run=${iteration + 1} elapsedMs=$elapsedMs durationSec=$durationSec rtf=$rtf")
                }
                configurations.put(JSONObject()
                    .put("threads", threads)
                    .put("initMs", initMs)
                    .put("pssKb", pssKb())
                    .put("runs", runs))
            } finally {
                tts.release()
            }
            System.gc()
            Thread.sleep(750)
        }

        report.put("configurations", configurations)
        val resultName = if (requestedThreads == null) "tts-thread-results.json" else "tts-thread-$requestedThreads-results.json"
        val output = File(target.getExternalFilesDir(null), "benchmark/$resultName").apply {
            parentFile?.mkdirs()
            writeText(report.toString(2), Charsets.UTF_8)
        }
        Log.i(TAG, "TTS_REPORT=${output.absolutePath}")
        Log.i(TAG, report.toString())
    }

    @Test
    fun callbackArrivalTimesShowWhetherSynthesisCanStream() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val tts = OfflineTts(
            assetManager = target.assets,
            config = getOfflineTtsConfig(
                modelDir = "models/tts",
                modelName = "model.onnx",
                lexicon = "lexicon.txt",
                ruleFsts = "models/tts/phone.fst,models/tts/date.fst,models/tts/number.fst",
                numThreads = 4,
            ),
        )
        try {
            tts.generate("预热", sid = SPEAKER, speed = 1.0f)
            val started = SystemClock.elapsedRealtime()
            var callbacks = 0
            tts.generateWithConfigAndCallback(TEXT, GenerationConfig(sid = SPEAKER, speed = 1.0f)) { samples ->
                callbacks++
                Log.i(TAG, "callback=$callbacks elapsedMs=${SystemClock.elapsedRealtime() - started} samples=${samples.size}")
                1
            }
            Log.i(TAG, "callback synthesis finished elapsedMs=${SystemClock.elapsedRealtime() - started} callbacks=$callbacks")
        } finally {
            tts.release()
        }
    }

    private fun generateChecked(tts: OfflineTts) = tts.generate(TEXT, sid = SPEAKER, speed = 1.0f).also { audio ->
        assertEquals(tts.sampleRate(), audio.sampleRate)
        assertTrue("TTS produced no usable audio", audio.samples.size > tts.sampleRate() / 2)
        assertTrue("TTS produced silence", audio.samples.any { kotlin.math.abs(it) > 0.01f })
    }

    private fun pssKb(): Int {
        val info = Debug.MemoryInfo()
        Debug.getMemoryInfo(info)
        return info.totalPss
    }

    companion object {
        private const val TAG = "F300TtsBenchmark"
        private const val TEXT = "你好，这是声谈离线语音基准测试。今天天气怎么样？"
        private const val SPEAKER = 10
    }
}
