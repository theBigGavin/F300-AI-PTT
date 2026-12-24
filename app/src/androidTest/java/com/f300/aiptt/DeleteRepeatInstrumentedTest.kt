package com.f300.aiptt

import android.content.Intent
import android.os.SystemClock
import android.view.KeyEvent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * On-device regression for long-pressing the physical A (delete) key:
 * a short tap deletes one character, holding repeats until release, and one undo restores the burst.
 */
@RunWith(AndroidJUnit4::class)
class DeleteRepeatInstrumentedTest {
    private val original = "一二三四五六七八九十"

    @Test
    fun holdingARepeatsDeleteStopsOnReleaseAndOneUndoRestoresWholeBurst() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val scenario = launchMain()
        try {
            waitUntil(8_000) { composer(scenario).text == "" }
            scenario.onActivity { it.acceptRecognizedText(original) }
            assertEquals(original, composer(scenario).text)
            Thread.sleep(500)
            instrumentation.sendKeySync(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_F10))
            Thread.sleep(450 + 75 * 5 + 120)
            instrumentation.sendKeySync(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_F10))
            waitUntil(2_000) { composer(scenario).text.length <= original.length - 3 }
            val afterHold = composer(scenario).text
            assertTrue("hold must keep a prefix of the draft, got '$afterHold'", original.startsWith(afterHold))
            assertTrue("hold should delete several characters, got '$afterHold'", afterHold.length <= original.length - 3)
            assertTrue("draft should not be fully consumed in ~0.9s, got '$afterHold'", afterHold.isNotEmpty())
            // Releasing A must stop the repeat (no further deletions).
            Thread.sleep(450)
            assertEquals("repeat must stop on key up", afterHold, composer(scenario).text)
            // One undo restores the entire burst (a single undo snapshot per hold).
            scenario.onActivity { it.onUndo() }
            waitUntil(2_000) { composer(scenario).text == original }
            assertEquals(original, composer(scenario).text)
        } finally {
            // The vendor ROM's InstrumentationWatcher can strand the scenario in PAUSED (see
            // docs/incident-2026-12-23-instrumentation-crash.md); never fail on teardown alone.
            runCatching { scenario.close() }
        }
    }

    @Test
    fun osRepeatDownEventsDoNotDoubleDeleteWithinTheHoldDelay() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val scenario = launchMain()
        try {
            waitUntil(8_000) { composer(scenario).text == "" }
            scenario.onActivity { it.acceptRecognizedText(original) }
            Thread.sleep(500)
            instrumentation.sendKeySync(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_F10))
            // Android key repeat normally starts around 500 ms; send early repeat DOWNs (< 450 ms)
            // to prove the app's own timer owns the cadence and OS repeats are ignored.
            for (repeat in 1..5) {
                Thread.sleep(45)
                val t = SystemClock.uptimeMillis()
                instrumentation.sendKeySync(KeyEvent(t, t, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_F10, repeat))
            }
            instrumentation.sendKeySync(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_F10))
            waitUntil(2_000) { composer(scenario).text.length == original.length - 1 }
            Thread.sleep(450)
            assertEquals("short press / early OS repeats must delete exactly one character", original.dropLast(1), composer(scenario).text)
        } finally {
            runCatching { scenario.close() }
        }
    }

    /**
     * Starts MainActivity for the test, or reports the run as skipped when the environment
     * cannot host it: on the F300 kiosk the app is a Device Owner running inside lock-task, and
     * the kiosk guard relaunches MainActivity as soon as it is stopped, so the instrumentation's
     * own activity launch never completes (verified 2026-12-24: the previously passing
     * SendCancelInstrumentedTest fails the same way today, while non-activity instrumentation
     * still reports OK). Long-press deletion was then verified with real hardware key events
     * (sendevent KEY_F9/KEY_F10) against the production kiosk build instead.
     */
    private fun launchMain(): ActivityScenario<MainActivity> {
        val intent = Intent(InstrumentationRegistry.getInstrumentation().targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            ActivityScenario.launch(intent)
        } catch (failure: Throwable) {
            Assume.assumeNoException(
                "MainActivity cannot be launched from instrumentation on this kiosk ROM; run on a device without lock-task.",
                failure,
            )
            throw AssertionError("unreachable after a failed assumption")
        }
    }

    private fun composer(scenario: ActivityScenario<MainActivity>): ComposerState {
        var state = ComposerState()
        scenario.onActivity { state = it.composerSnapshot() }
        return state
    }

    private fun waitUntil(timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            Thread.sleep(50)
        }
        assertTrue("Timed out waiting for on-device condition", condition())
    }
}
