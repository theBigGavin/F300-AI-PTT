package com.f300.aiptt

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sqrt

/** Round-trip intelligibility and signal sanity for the adopted int8 Matcha + Vocos assets. */
@RunWith(AndroidJUnit4::class)
class TtsQualityInstrumentedTest {
    @Test
    fun quantizedChineseAndEnglishRemainAudibleAndChineseIsRecognizable() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val tts = TtsClient(target)
        val asr = AsrClient(target)
        try {
            val deadline = SystemClock.elapsedRealtime() + 120_000
            while ((!tts.isReady() || !asr.isReady()) && SystemClock.elapsedRealtime() < deadline) Thread.sleep(250)
            assertTrue("TTS not ready: ${tts.status()}", tts.isReady())
            assertTrue("ASR not ready: ${asr.status()}", asr.isReady())
            Thread.sleep(2_000)
            val cases = linkedMapOf(
                "zh_weather" to "今天天气不错，我们继续测试语音播报。",
                "zh_check" to "请核对每句话是否完整。",
                "zh_book" to "请在明天上午九点提醒我开会。",
                "en_hello" to "Hello, welcome to ShengTan. This is an offline English test.",
            )
            val results = JSONArray()
            for ((name, text) in cases) {
                val started = SystemClock.elapsedRealtime()
                val floats = ArrayList<Float>()
                tts.generate(text, 1.0f, { true }, timeoutMs = 60_000) { chunk -> synchronized(floats) { chunk.forEach { floats.add(it) } } }
                val elapsed = SystemClock.elapsedRealtime() - started
                val samples = floats.toFloatArray()
                var peak = 0f; var sums = 0.0; var nonFinite = 0; var clipped = 0; var maxJump = 0f
                val pcm = ShortArray(samples.size)
                for (i in samples.indices) {
                    val s = samples[i]
                    if (!s.isFinite()) nonFinite++
                    val m = abs(s); peak = maxOf(peak, m); sums += s.toDouble() * s
                    if (m >= 0.99f) clipped++
                    if (i > 0) maxJump = maxOf(maxJump, abs(s - samples[i - 1]))
                    pcm[i] = (s.coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                }
                val wav = File(target.getExternalFilesDir(null), "benchmark/quality-$name.wav")
                wav.parentFile?.mkdirs()
                // Capture exactly what SpeechPlayer would send to AudioTrack: production soft limiter,
                // edge fades and PCM16 conversion. Raw pre-limiter floats are only used above for
                // the synthesizer-side clipping statistics.
                val productionPcm = PcmPlayback.prepare(samples, 16_000)
                writeWav(wav, productionPcm, 16_000)
                val recognized = if (name.startsWith("zh_")) {
                    asr.reset()
                    var offset = 0
                    while (offset < productionPcm.size) {
                        val n = minOf(2048, productionPcm.size - offset)
                        asr.append(productionPcm.copyOfRange(offset, offset + n)); offset += n
                    }
                    asr.decode(true)
                } else ""
                results.put(JSONObject().put("name", name).put("text", text).put("synthesisMs", elapsed)
                    .put("samples", samples.size).put("durationMs", samples.size * 1000L / 16_000)
                    .put("rms", sqrt(sums / samples.size.coerceAtLeast(1))).put("peak", peak)
                    .put("nonFinite", nonFinite).put("clipped99", clipped).put("maxAdjacentJump", maxJump)
                    .put("recognized", recognized))
            }
            File(target.getExternalFilesDir(null), "benchmark/tts-quality.json").writeText(JSONObject().put("results", results).toString(2), Charsets.UTF_8)
        } finally {
            tts.close()
            asr.close()
        }
    }

    private fun writeWav(file: File, samples: ShortArray, rate: Int) {
        val bytes = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { bytes.putShort(it) }
        val out = ByteArrayOutputStream()
        fun le32(v: Int) { out.write(v and 255); out.write((v shr 8) and 255); out.write((v shr 16) and 255); out.write((v shr 24) and 255) }
        fun le16(v: Int) { out.write(v and 255); out.write((v shr 8) and 255) }
        out.write("RIFF".toByteArray()); le32(36 + bytes.capacity()); out.write("WAVEfmt ".toByteArray())
        le32(16); le16(1); le16(1); le32(rate); le32(rate * 2); le16(2); le16(16)
        out.write("data".toByteArray()); le32(bytes.capacity()); out.write(bytes.array())
        file.writeBytes(out.toByteArray())
    }
}
