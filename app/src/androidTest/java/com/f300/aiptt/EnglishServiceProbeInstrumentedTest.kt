package com.f300.aiptt

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.BufferedOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt

/** Captures real :tts service output on F300 for ASR round-trip checks of the English router. */
@RunWith(AndroidJUnit4::class)
class EnglishServiceProbeInstrumentedTest {
    @Test
    fun captureMixedAndEnglishFromIndependentTtsService() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val client = TtsClient(target)
        try {
            val deadline = System.currentTimeMillis() + 120_000
            while (!client.isReady() && System.currentTimeMillis() < deadline) Thread.sleep(200)
            assertTrue("TTS service not ready: ${client.status()}", client.isReady())
            val rate = client.sampleRate()
            val output = File(target.getExternalFilesDir(null), "tts-service-probes").apply { mkdirs() }
            val cases = listOf(
                "01-ai.wav" to "AI",
                "02-hello.wav" to "Hello, how are you today?",
                "03-english-sentence.wav" to "Hello F300, this is an offline English test.",
                "04-ai-content.wav" to "This is not AI generated content.",
                "05-agent-wifi.wav" to "Agent, WiFi.",
                "06-english.wav" to "English",
                "07-ai-mixed.wav" to "本机测试回复，不是 AI 内容。",
            )
            for ((name, text) in cases) {
                val chunks = mutableListOf<FloatArray>()
                val started = System.currentTimeMillis()
                client.generate(text, 1.0f, { true }) { chunks.add(it.copyOf()) }
                val samples = chunks.fold(0) { total, array -> total + array.size }
                assertTrue("No audio chunks for $text", samples > 0)
                val file = File(output, name)
                writeWav(file, rate, chunks)
                Log.i("F300EnglishProbe", "$name text=$text chunks=${chunks.size} samples=$samples rate=$rate ms=${System.currentTimeMillis() - started}")
            }
        } finally {
            client.close()
        }
    }

    private fun writeWav(file: File, sampleRate: Int, chunks: List<FloatArray>) {
        val total = chunks.sumOf { it.size }
        val dataBytes = total * 2
        DataOutputStream(BufferedOutputStream(FileOutputStream(file))).use { out ->
            fun le32(value: Int) {
                out.write(value and 0xff); out.write((value shr 8) and 0xff)
                out.write((value shr 16) and 0xff); out.write((value shr 24) and 0xff)
            }
            fun le16(value: Int) { out.write(value and 0xff); out.write((value shr 8) and 0xff) }
            out.writeBytes("RIFF"); le32(36 + dataBytes); out.writeBytes("WAVE")
            out.writeBytes("fmt "); le32(16); le16(1); le16(1); le32(sampleRate); le32(sampleRate * 2); le16(2); le16(16)
            out.writeBytes("data"); le32(dataBytes)
            for (chunk in chunks) for (sample in chunk) le16((sample.coerceIn(-1f, 1f) * 32767f).roundToInt())
        }
    }
}
