package com.f300.aiptt

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.GenerationConfig
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Captures real Matcha output so a bilingual ASR model can check English pronunciation objectively. */
@RunWith(AndroidJUnit4::class)
class PronunciationProbeInstrumentedTest {
    @Test
    fun synthesizePronunciationProbeWaves() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val engine = VoiceEngine(target)
        try {
            val tts = engine.ensureTts()
            val probes = File(target.getExternalFilesDir(null), "tts-probes").apply { mkdirs() }
            val asrWaves = File(target.getExternalFilesDir(null), "benchmark-models/small-bilingual/test_wavs").apply { mkdirs() }
            asrWaves.listFiles { file -> file.isFile && file.extension == "wav" }?.forEach { it.delete() }
            val cases = listOf(
                "01-ai.wav" to "AI",
                "02-hello.wav" to "hello",
                "03-english-sentence.wav" to "Hello F300, this is an offline English test.",
                "04-ai-mixed.wav" to "本机测试回复，不是 AI 内容。",
                "05-agent-wifi.wav" to "Agent WiFi",
                "06-ai-content.wav" to "not AI content",
            )
            val report = JSONArray()
            cases.forEachIndexed { index, (name, text) ->
                val started = SystemClock.elapsedRealtime()
                val audio = tts.generate(text, sid = 0, speed = 1.0f)
                val elapsed = SystemClock.elapsedRealtime() - started
                val destination = File(probes, name)
                check(audio.save(destination.absolutePath)) { "Unable to save $name" }
                // The bilingual ASR checkpoint takes at most the first three sorted files.
                if (index < 3) audio.save(File(asrWaves, name).absolutePath)
                val durationMs = audio.samples.size * 1000.0 / audio.sampleRate
                report.put(JSONObject()
                    .put("file", name)
                    .put("text", text)
                    .put("sampleRate", audio.sampleRate)
                    .put("samples", audio.samples.size)
                    .put("durationMs", durationMs)
                    .put("synthesisMs", elapsed)
                    .put("rtf", elapsed / durationMs)
                    .put("hash", audio.samples.contentHashCode())
                    .put("peak", audio.samples.maxOfOrNull { kotlin.math.abs(it) } ?: 0f))
            }
            // Compare the lexicon frontend with sherpa-onnx's documented pre-phonemized path.
            val explicit = listOf(
                "explicit-ai.wav" to "ˌ e ɪ ˈ a ɪ",
                "explicit-hello.wav" to "h ə l ˈ o ʊ",
                "explicit-english.wav" to "ˈ ɪ ŋ ɡ l ɪ ʃ",
                // Official upstream gruut tokens: verify pretokenized bypass of our lexicon path.
                "explicit-gruut-hello.wav" to "h ə l ˈ O",
                "explicit-gruut-ai.wav" to "ˌ A ˈ I",
                "explicit-gruut-sentence.wav" to "h ə l ˈ O , ␠ ð ˈ ɪ s ␠ ɪ z ␠ æ n ␠ ˈ ɔ f l I n ␠ ˈ ɪ ŋ ɡ l ɪ ʃ ␠ t ˈ ɛ s t .",
                // Official pypinyin TONE3 + gruut tokens for a Chinese/English mixed sentence.
                "explicit-official-mixed.wav" to "ben3 ji1 ce4 shi4 hui2 fu4 , bu2 shi4 ␠ ˌ A ˈ I ␠ nei4 rong2 .",
            )
            explicit.forEach { (name, phones) ->
                val started = SystemClock.elapsedRealtime()
                val audio = tts.generateWithConfig(
                    "",
                    GenerationConfig(
                        sid = 0,
                        speed = 1.0f,
                        tokens = arrayOf(phones.split(" ").flatMap { if (it == "␠") listOf(" ") else listOf(it) }.toTypedArray()),
                        extra = mapOf("debug" to "1"),
                    ),
                )
                val elapsed = SystemClock.elapsedRealtime() - started
                val destination = File(probes, name)
                check(audio.save(destination.absolutePath)) { "Unable to save $name" }
                val durationMs = audio.samples.size * 1000.0 / audio.sampleRate
                report.put(JSONObject()
                    .put("file", name)
                    .put("text", phones)
                    .put("path", "explicit tokens")
                    .put("sampleRate", audio.sampleRate)
                    .put("samples", audio.samples.size)
                    .put("durationMs", durationMs)
                    .put("synthesisMs", elapsed)
                    .put("rtf", elapsed / durationMs)
                    .put("hash", audio.samples.contentHashCode()))
            }
            val output = File(target.getExternalFilesDir(null), "benchmark/pronunciation-tts.json")
            output.parentFile?.mkdirs()
            output.writeText(report.toString(2), Charsets.UTF_8)
            Log.i("F300Pronounce", report.toString())
        } finally {
            engine.release()
        }
    }
}
