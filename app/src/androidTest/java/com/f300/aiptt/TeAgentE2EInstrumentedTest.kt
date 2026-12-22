package com.f300.aiptt

import android.content.Intent
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Full release-path Agent E2E: an invite staged by the host is bound through the real
 * TeAgentRuntime, the embedded frpc visitor connects to the production frps, the DSH bridge
 * enforces the per-device Bearer token, and the official MainActivity sends a confirmed draft,
 * renders the real A2UI VoiceReply card, auto-speaks it and replays it.
 *
 * Host prerequisites: bridge authToken configured, Agent-side frpc proxy running, invite at
 * /sdcard/Android/data/com.f300.aiptt/files/e2e-invite.txt. This test intentionally leaves the
 * Agent bound for the following device session; remove it in Agents UI or via runtime.unbind.
 */
@RunWith(AndroidJUnit4::class)
class TeAgentE2EInstrumentedTest {
    @Test
    fun releaseBuildBindsDshInviteAndRendersVoiceReplyThroughProductionTunnel() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        val inviteFile = File(target.getExternalFilesDir(null), "e2e-invite.txt")
        assertTrue("Missing staged invite: ${inviteFile.absolutePath}", inviteFile.isFile)
        val raw = inviteFile.readText(Charsets.UTF_8).trim()
        assertTrue("Unexpected invite prefix", raw.startsWith("f300://pair?"))

        target.getSharedPreferences("conversation", 0).edit().clear().commit()
        target.getSharedPreferences("ui", 0).edit()
            .putString("theme", "light")
            .putBoolean("onboarding_seen", true)
            .putBoolean("kiosk_enabled", false)
            .putBoolean("kiosk_provisioned", true)
            .putString("font_scale", "standard")
            .commit()

        val runtime = TeAgentRuntime.shared(target)
        runtime.list().firstOrNull { it.agentId == "DSH-LOCAL" }?.let { runtime.unbind(it.agentId) }
        val record = runtime.bindQr(raw)
        assertEquals("DSH-LOCAL", record.agentId)
        assertTrue("Invite must carry a per-device API token", record.apiToken.length >= 24)
        assertEquals("http://127.0.0.1:18102/v1", record.apiBaseUrl)

        var phase = ""
        val frpDeadline = SystemClock.elapsedRealtime() + 20_000
        while (SystemClock.elapsedRealtime() < frpDeadline) {
            phase = runtime.frpState().phase
            if (phase == "RUNNING" || phase == "ERROR") break
            Thread.sleep(100)
        }
        assertEquals("Embedded frpc did not reach RUNNING: ${runtime.frpState().detail}", "RUNNING", phase)

        var health = -1
        val healthDeadline = SystemClock.elapsedRealtime() + 15_000
        while (SystemClock.elapsedRealtime() < healthDeadline) {
            try {
                val connection = URL("http://127.0.0.1:18102/health").openConnection() as HttpURLConnection
                connection.connectTimeout = 1_500
                connection.readTimeout = 3_000
                health = connection.responseCode
                connection.disconnect()
                if (health == 200) break
            } catch (_: Throwable) {
                // Visitor or peer may still be coming up.
            }
            Thread.sleep(250)
        }
        assertEquals("stcp visitor -> DSH /health did not return 200", 200, health)

        val scenario = ActivityScenario.launch<MainActivity>(Intent(target, MainActivity::class.java))
        try {
            waitFor("empty composer", 10_000) { composer(scenario).text == "" }
            var ready = false
            val readyDeadline = SystemClock.elapsedRealtime() + 65_000
            while (SystemClock.elapsedRealtime() < readyDeadline) {
                scenario.onActivity { ready = it.isEngineReadyForTest() }
                if (ready) break
                Thread.sleep(250)
            }
            assertTrue("Offline ASR/TTS did not become ready", ready)

            val prompt = "请只回复：F300真机Agent链路测试通过。"
            scenario.onActivity { it.acceptRecognizedText(prompt) }
            assertEquals(prompt, composer(scenario).text)
            Thread.sleep(420)
            instrumentation.sendKeySync(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_F11))
            instrumentation.sendKeySync(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_F11))

            // The real DSH reply card is rendered by TeA2uiRenderer in the official MainActivity.
            waitFor("A2UI VoiceReply card from DSH", 90_000) {
                hasText(scenario, "声谈 · DSH") && hasText(scenario, "DSH · ")
            }
            val texts = scenario.activityText()
            assertTrue("Reply text missing from activity: $texts", texts.any { it.contains("F300真机Agent链路测试通过") })
            assertTrue("Confirmed draft should have been cleared", composer(scenario).text.isEmpty())

            // Auto-speak must start after the card is rendered, then finish playing.
            waitFor("auto-speak to start", 20_000) { speaking(scenario) }
            waitFor("auto-speak to finish", 75_000) { !speaking(scenario) }

            // Replay via the VoiceReply card's own inline play/replay bar (the old global bottom
            // 重播 button was removed; the card bar uses the stored a2ui/1 speech text).
            Thread.sleep(420)
            var replayClicked = false
            scenario.onActivity { replayClicked = clickByDescription(it.window.decorView, "重播当前回复") }
            assertTrue("VoiceReply inline replay bar should be clickable", replayClicked)
            waitFor("replay to start speaking", 20_000) { speaking(scenario) }
            scenario.onActivity { it.cancelSpeechForTest() }
            waitFor("replay cancel", 10_000) { !speaking(scenario) }
        } finally {
            try { scenario.onActivity { it.cancelSpeechForTest() } } catch (_: Throwable) {}
            try { scenario.close() } catch (_: AssertionError) {}
        }
    }

    private fun composer(scenario: ActivityScenario<MainActivity>): ComposerState {
        var state = ComposerState()
        scenario.onActivity { state = it.composerSnapshot() }
        return state
    }

    private fun speaking(scenario: ActivityScenario<MainActivity>): Boolean {
        var value = false
        scenario.onActivity { value = it.isSpeakingForTest() }
        return value
    }

    private fun hasText(scenario: ActivityScenario<MainActivity>, value: String): Boolean =
        scenario.activityText().any { it.contains(value) }

    private fun waitFor(label: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            Thread.sleep(120)
        }
        assertTrue("Timed out waiting for $label", condition())
    }

    private fun ActivityScenario<MainActivity>.activityText(): List<String> {
        var texts = emptyList<String>()
        onActivity { texts = allTexts(it.window.decorView) }
        return texts
    }

    private fun allTexts(view: View): List<String> {
        val result = ArrayList<String>()
        fun walk(v: View) {
            if (v.visibility != View.VISIBLE) return
            if (v is TextView) result.add(v.text.toString())
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(view)
        return result
    }

    private fun clickByDescription(view: View, description: String): Boolean {
        if (view.visibility != View.VISIBLE) return false
        if (view.contentDescription?.toString() == description && view.isClickable) return view.performClick()
        if (view is ViewGroup) for (i in 0 until view.childCount) if (clickByDescription(view.getChildAt(i), description)) return true
        return false
    }
}
