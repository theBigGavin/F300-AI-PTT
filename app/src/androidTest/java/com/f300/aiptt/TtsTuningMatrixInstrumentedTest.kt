package com.f300.aiptt

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Device matrix for Binder chunk size and English utterance length. */
@RunWith(AndroidJUnit4::class)
class TtsTuningMatrixInstrumentedTest {
    @Test
    fun measureChunkAndUtteranceMatrix() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val client = TtsClient(target)
        try {
            val deadline = SystemClock.elapsedRealtime() + 120_000
            while (!client.isReady() && SystemClock.elapsedRealtime() < deadline) Thread.sleep(200)
            assertTrue("TTS service not ready: ${client.status()}", client.isReady())
            // Let the parallel English warm-up finish even if Matcha became ready first.
            Thread.sleep(2_000)
            val report = JSONArray()
            val chinese = "你好，这是离线语音测试。今天天气不错，我们继续测试长句子的播报速度和连续性。请核对每句话是否完整，并记录第一段音频返回的时间。"
            val english = "Hello. This is a longer English paragraph for streaming tests. The first sentence should start quickly. Later sentences can be synthesized while audio is playing. Please verify the whole paragraph is read in order."
            val chunkSizes = intArrayOf(4096, 8192, 16384, 32768, 65536)
            for (limit in chunkSizes) {
                client.configureForBenchmark(limit, 160)
                repeat(2) { repeat ->
                    val result = measure(client, "chinese", "chunk=$limit", chinese, repeat)
                    result.put("callbackLimit", limit).put("maxChars", 160)
                    report.put(result)
                    Log.i(TAG, result.toString())
                }
            }
            for (maxChars in intArrayOf(80, 160, 320, 2000)) {
                client.configureForBenchmark(16384, maxChars)
                repeat(2) { repeat ->
                    val result = measure(client, "english", "maxChars=$maxChars", english, repeat)
                    result.put("callbackLimit", 16384).put("maxChars", maxChars)
                    report.put(result)
                    Log.i(TAG, result.toString())
                }
            }
            val output = File(target.getExternalFilesDir(null), "benchmark/tts-tuning-matrix.json").apply {
                parentFile?.mkdirs()
                writeText(report.toString(2), Charsets.UTF_8)
            }
            Log.i(TAG, "MATRIX_REPORT=${output.absolutePath}")
        } finally {
            client.close()
        }
    }

    private fun measure(client: TtsClient, kind: String, config: String, text: String, repeat: Int): JSONObject {
        var firstChunkAt = -1L
        var chunks = 0
        var maxChunk = 0
        var samples = 0
        val started = SystemClock.elapsedRealtime()
        client.generate(text, 1.0f, { true }) { chunk ->
            if (firstChunkAt < 0) firstChunkAt = SystemClock.elapsedRealtime() - started
            chunks++
            maxChunk = maxOf(maxChunk, chunk.size)
            samples += chunk.size
        }
        val total = SystemClock.elapsedRealtime() - started
        return JSONObject()
            .put("kind", kind).put("config", config).put("repeat", repeat)
            .put("firstChunkMs", firstChunkAt).put("totalMs", total)
            .put("chunks", chunks).put("maxChunkSamples", maxChunk).put("samples", samples)
    }

    companion object { private const val TAG = "F300TtsMatrix" }
}
