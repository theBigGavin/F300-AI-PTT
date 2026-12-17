package com.f300.aiptt

import android.os.Build
import android.os.Debug
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.WaveReader
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class OptimizedAsrInstrumentedTest {
    @Test
    fun slidingPreviewAndFullFinalDecodeUseProductionEngine() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val wave = WaveReader.readWave(instrumentation.context.assets, "test_zh.wav")
        val oneShot = ShortArray(wave.samples.size) { index ->
            (wave.samples[index].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
        }
        // 11.2 seconds makes the preview window smaller than the final input.
        val pcm = oneShot + oneShot
        val engine = VoiceEngine(instrumentation.targetContext)
        val report = JSONObject().put("device", Build.MODEL).put("abi", Build.SUPPORTED_ABIS.joinToString(","))
        try {
            val initStarted = SystemClock.elapsedRealtime()
            engine.initializeAsr()
            report.put("initMs", SystemClock.elapsedRealtime() - initStarted)
                .put("availableProcessors", Runtime.getRuntime().availableProcessors())

            val session = engine.newStreamingSession()
            val previewSamples = PttRecorder.SAMPLE_RATE * 8
            var offset = 0
            while (offset < previewSamples) {
                val end = minOf(offset + 1600, previewSamples)
                session.append(pcm.copyOfRange(offset, end))
                offset = end
            }
            val previewStarted = SystemClock.elapsedRealtime()
            val preview = session.decode()
            val previewMs = SystemClock.elapsedRealtime() - previewStarted
            assertTrue("Sliding preview returned blank text", preview.isNotBlank())

            session.append(pcm.copyOfRange(previewSamples, pcm.size))
            val finalStarted = SystemClock.elapsedRealtime()
            val text = session.decode(final = true)
            val finalMs = SystemClock.elapsedRealtime() - finalStarted
            assertTrue("Full final decode returned blank text", text.isNotBlank())
            assertTrue("Final ASR did not restore punctuation: $text", text.any { it in "，。！？；：" })

            val memory = Debug.MemoryInfo()
            Debug.getMemoryInfo(memory)
            report.put("durationSec", pcm.size.toDouble() / PttRecorder.SAMPLE_RATE)
                .put("previewWindowSec", previewSamples.toDouble() / PttRecorder.SAMPLE_RATE)
                .put("previewMs", previewMs)
                .put("finalMs", finalMs)
                .put("pssKb", memory.totalPss)
                .put("previewText", preview)
                .put("text", text)
            val output = File(
                instrumentation.targetContext.getExternalFilesDir(null),
                "benchmark/optimized-asr.json"
            ).apply {
                parentFile?.mkdirs()
                writeText(report.toString(2), Charsets.UTF_8)
            }
            android.util.Log.i("F300OptimizedAsr", report.toString())
            android.util.Log.i("F300OptimizedAsr", "REPORT=${output.absolutePath}")
        } finally {
            engine.release()
        }
    }
}
