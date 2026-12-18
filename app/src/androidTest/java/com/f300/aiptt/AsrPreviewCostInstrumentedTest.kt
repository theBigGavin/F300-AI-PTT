package com.f300.aiptt

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.WaveReader
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Measures full-preview decode cost as recording grows; used to keep preview CPU duty bounded. */
@RunWith(AndroidJUnit4::class)
class AsrPreviewCostInstrumentedTest {
    @Test
    fun measureFullPreviewDecodeByDuration() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        val wave = WaveReader.readWave(instrumentation.context.assets, "test_zh.wav")
        val pcm = ShortArray(wave.samples.size) { index ->
            (wave.samples[index].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
        }
        val engine = VoiceEngine(target)
        val report = JSONArray()
        try {
            engine.initializeAsr()
            for (seconds in intArrayOf(2, 4, 8, 16, 30)) {
                val wanted = PttRecorder.SAMPLE_RATE * seconds
                val session = engine.newStreamingSession()
                var fed = 0
                while (fed < wanted) {
                    val count = minOf(1600, wanted - fed)
                    val chunk = ShortArray(count) { index -> pcm[(fed + index) % pcm.size] }
                    session.append(chunk)
                    fed += count
                }
                val started = SystemClock.elapsedRealtime()
                val text = session.decode(false)
                val elapsed = SystemClock.elapsedRealtime() - started
                val item = JSONObject().put("seconds", seconds).put("decodeMs", elapsed)
                    .put("characters", text.length).put("text", text)
                report.put(item)
                Log.i(TAG, item.toString())
            }
            val output = File(target.getExternalFilesDir(null), "benchmark/asr-preview-cost.json").apply {
                parentFile?.mkdirs()
                writeText(report.toString(2), Charsets.UTF_8)
            }
            Log.i(TAG, "REPORT=${output.absolutePath}")
        } finally {
            engine.release()
        }
    }

    companion object { private const val TAG = "F300AsrPreview" }
}
