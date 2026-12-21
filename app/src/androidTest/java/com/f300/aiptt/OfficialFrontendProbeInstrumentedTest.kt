package com.f300.aiptt

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.GenerationConfig
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class OfficialFrontendProbeInstrumentedTest {
    @Test
    fun gruutTokensMatchHostReferenceAndSynthesizeOnDevice() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val frontend = MatchaOfficialEnglishFrontend(target)
        val expected = "h ə l ˈ O ,    ð ˈ ɪ s   ɪ z   æ n   ˈ ɔ f l I n   ˈ ɪ ŋ ɡ l ɪ ʃ   t ˈ ɛ s t .".split(" ").filter { it.isNotEmpty() }.toTypedArray()
        val actual = frontend.tokenize("Hello, this is an offline English test.")!!
        // Compare including the blank word-boundary tokens preserved as actual single-space strings.
        val expectedWithBoundaries = arrayOf("h","ə","l","ˈ","O",","," ","ð","ˈ","ɪ","s"," ","ɪ","z"," ","æ","n"," ","ˈ","ɔ","f","l","I","n"," ","ˈ","ɪ","ŋ","ɡ","l","ɪ","ʃ"," ","t","ˈ","ɛ","s","t",".")
        assertArrayEquals(expectedWithBoundaries, actual)
        val engine = VoiceEngine(target)
        val report = JSONObject()
        try {
            val tts = engine.ensureTts()
            val dir = File(target.getExternalFilesDir(null), "official-frontend").apply { mkdirs() }
            for ((name, text) in listOf("sentence" to "Hello, this is an offline English test.", "agent-wifi" to "Agent WiFi", "not-ai" to "not AI content")) {
                val tokens = frontend.tokenize(text) ?: continue
                val started = SystemClock.elapsedRealtime()
                val audio = tts.generateWithConfig("", GenerationConfig(sid = 0, speed = 1.0f, tokens = arrayOf(tokens)))
                val ms = SystemClock.elapsedRealtime() - started
                audio.save(File(dir, "$name.wav").absolutePath)
                report.put(name, JSONObject().put("text", text).put("tokens", tokens.joinToString("|")).put("ms", ms).put("samples", audio.samples.size).put("durationMs", audio.samples.size * 1000.0 / audio.sampleRate).put("rtf", ms / (audio.samples.size * 1000.0 / audio.sampleRate)))
            }
            File(dir, "report.json").writeText(report.toString(2), Charsets.UTF_8)
        } finally { engine.release() }
    }
}
