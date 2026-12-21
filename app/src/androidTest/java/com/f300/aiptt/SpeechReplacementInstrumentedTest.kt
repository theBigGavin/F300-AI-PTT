package com.f300.aiptt

import android.content.Intent
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Regression for the "new reply arrives while the previous answer is still being spoken" path.
 * Previously MainActivity.speak() returned immediately when speaking was true, silently dropping
 * the new reply. Now the old playback is cancelled and the new text is spoken.
 */
@RunWith(AndroidJUnit4::class)
class SpeechReplacementInstrumentedTest {
    @Test
    fun replyArrivingWhileSpeakingReplacesPreviousSpeech() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        target.getSharedPreferences("ui", 0).edit()
            .putString("theme", "light")
            .putBoolean("onboarding_seen", true)
            .putBoolean("kiosk_enabled", false)
            .putBoolean("kiosk_provisioned", true)
            .putString("font_scale", "standard")
            .commit()

        val scenario = ActivityScenario.launch<MainActivity>(Intent(target, MainActivity::class.java))
        try {
            var ready = false
            val readyDeadline = SystemClock.elapsedRealtime() + 65_000
            while (SystemClock.elapsedRealtime() < readyDeadline) {
                scenario.onActivity { ready = it.isEngineReadyForTest() }
                if (ready) break
                Thread.sleep(250)
            }
            assertTrue("Offline TTS did not become ready", ready)

            val first = "第一段播报内容比较长，用来模拟上一条回复仍在朗读时，新回复到达的情况。"
            val second = "第二段新回复。"
            scenario.onActivity { it.speakForTest(first) }
            waitFor("first speech to start", 10_000) { speaking(scenario) }
            assertEquals(first, lastSpeech(scenario))
            // Let the first utterance actually enter playback before the second reply lands.
            Thread.sleep(2_500)

            scenario.onActivity { it.speakForTest(second) }
            assertEquals("new reply must replace the in-flight utterance", second, lastSpeech(scenario))
            assertTrue("speaking should remain true while the replacement starts", speaking(scenario))

            // The replacement must run to completion on its own (not stay stuck behind the old ticket).
            waitFor("replacement speech to finish", 75_000) { !speaking(scenario) }
            assertEquals(second, lastSpeech(scenario))
        } finally {
            try { scenario.onActivity { it.cancelSpeechForTest() } } catch (_: Throwable) {}
            try { scenario.close() } catch (_: AssertionError) {}
        }
    }

    private fun speaking(scenario: ActivityScenario<MainActivity>): Boolean {
        var value = false
        scenario.onActivity { value = it.isSpeakingForTest() }
        return value
    }

    private fun lastSpeech(scenario: ActivityScenario<MainActivity>): String {
        var value = ""
        scenario.onActivity { value = it.lastRequestedSpeechForTest() }
        return value
    }

    private fun waitFor(label: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            Thread.sleep(120)
        }
        assertTrue("Timed out waiting for $label", condition())
    }
}
