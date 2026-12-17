package com.f300.aiptt

import android.os.Bundle
import android.util.Log
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.WaveReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

@RunWith(AndroidJUnit4::class)
class SystemEnglishTtsInstrumentedTest {
    @Test
    fun measureShortEnglishAiLoudnessAndEdges() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val tts = SystemEnglishTts(context)
        try {
            val wave = tts.synthesize("AI", File(context.cacheDir, "pico-ai.wav")) { true }
            val peak = wave.samples.maxOf { max(it, -it) }
            val rms = sqrt(wave.samples.map { it * it }.average())
            Log.i("F300AudioTest", "AI raw sampleRate=${wave.sampleRate} samples=${wave.samples.size} peak=$peak rms=$rms first=${wave.samples.take(12)}")

            val prepared = PcmPlayback.prepare(wave.samples, wave.sampleRate)
            val preparedPeak = prepared.maxOf { abs(it.toInt()) } / 32767f
            val preparedRms = sqrt(prepared.map {
                val sample = it.toFloat() / 32767f
                sample * sample
            }.average())
            var maxJump = 0
            for (index in 1 until prepared.size) {
                maxJump = maxOf(maxJump, abs(prepared[index].toInt() - prepared[index - 1].toInt()))
            }
            Log.i("F300AudioTest", "AI prepared peak=$preparedPeak rms=$preparedRms " +
                "maxAdjacentJump=$maxJump first=${prepared.first()} last=${prepared.last()}")
            assertTrue("Prepared English still clips: $preparedPeak", preparedPeak <= 0.85f)
            assertTrue("Prepared English is silent: $preparedRms", preparedRms > 0.0f)
            assertEquals("Prepared English starts with a hard edge", 0, prepared.first().toInt())
            assertEquals("Prepared English ends with a hard edge", 0, prepared.last().toInt())
        } finally {
            tts.close()
        }
    }

    @Test
    fun picoSynthesizesAudibleEnglishEntirelyOffline() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val initialized = CountDownLatch(1)
        val initStatus = AtomicReference(Int.MIN_VALUE)
        lateinit var engine: TextToSpeech
        engine = TextToSpeech(context) { status ->
            initStatus.set(status)
            initialized.countDown()
        }
        try {
            assertTrue("System TTS initialization timed out", initialized.await(15, TimeUnit.SECONDS))
            assertEquals(TextToSpeech.SUCCESS, initStatus.get())
            assertTrue("Pico English is unavailable", engine.isLanguageAvailable(Locale.ENGLISH) >= TextToSpeech.LANG_AVAILABLE)
            assertTrue("Pico US English could not be selected", engine.setLanguage(Locale.US) >= TextToSpeech.LANG_AVAILABLE)
            val output = File(context.cacheDir, "pico-english-test.wav")
            output.delete()
            val completed = CountDownLatch(1)
            val synthesisError = AtomicReference<String>()
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) { completed.countDown() }
                override fun onError(id: String?) {
                    synthesisError.set("English synthesis failed")
                    completed.countDown()
                }
            })
            val result = engine.synthesizeToFile(
                "Hello F300, this is an offline English test.",
                Bundle(),
                output,
                "pico-english-test"
            )
            assertEquals(TextToSpeech.SUCCESS, result)
            assertTrue("English synthesis timed out", completed.await(30, TimeUnit.SECONDS))
            assertTrue(synthesisError.get(), synthesisError.get() == null)
            val wave = WaveReader.readWave(output.absolutePath)
            assertTrue("English WAV has an invalid sample rate", wave.sampleRate >= 8000)
            assertTrue("English WAV is too short", wave.samples.size > wave.sampleRate / 2)
            assertTrue("English WAV is silent", wave.samples.any { max(it, -it) > 0.01f })
        } finally {
            engine.stop()
            engine.shutdown()
        }
    }
}
