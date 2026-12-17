package com.f300.aiptt

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Real Activity proof for the IM composer, without microphone or network dependency. */
@RunWith(AndroidJUnit4::class)
class MainActivityInstrumentedTest {
    @Test
    fun voiceComposerEditUndoAndSendFlow() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        // Permission is granted by `adb install -g`; UiAutomation.grantRuntimePermission needs API 28.
        target.getSharedPreferences("conversation", 0).edit().clear().commit()
        target.getSharedPreferences("ui", 0).edit().clear().commit()
        // The isolated candidate package uses a deterministic local reply. Never read or
        // overwrite the production package's AI endpoint, credentials, or conversation data.
        AppConfig.externalConfigFile(target).writeText("""{"testMode":true}""")

        ActivityScenario.launch<MainActivity>(Intent(target, MainActivity::class.java)).use { scenario ->
            // On this slow device, ActivityScenario may regain the main thread only after
            // model loading has finished. Verify the splash when observable, then always
            // verify the completed ready state instead of racing that transition.
            if (overlayVisible(scenario, "startup-overlay")) {
                waitForText(scenario, "中文识别")
                screenshot(scenario, "00-startup.png")
            }
            waitForOverlay(scenario, "startup-overlay", false, 90_000)
            waitForOverlay(scenario, "voice-status-card", false, 15_000)

            // First ready state teaches physical key location and the confirm-before-send model.
            waitForOverlay(scenario, "key-guide-overlay", true)
            waitForText(scenario, "PTT  按住说话，松开写入草稿")
            waitForText(scenario, "A  删除选中文字；无选区时逐字删除")
            waitForText(scenario, "B  发送当前草稿")
            screenshot(scenario, "00-key-guide.png")
            clickByDescription(scenario, "返回")
            waitForOverlay(scenario, "key-guide-overlay", false)

            // The permanent header action reopens help; BACK dismisses it without leaving the app.
            click(scenario, "按键")
            waitForOverlay(scenario, "key-guide-overlay", true)
            pressKey(instrumentation, KeyEvent.KEYCODE_BACK)
            waitForOverlay(scenario, "key-guide-overlay", false)
            assertFalse(hasText(scenario, "A · 删除"))
            assertFalse(hasText(scenario, "B · 发送"))
            assertFalse(hasText(scenario, "松开识别  ·  插入光标处"))
            scenario.onActivity {
                assertTrue(it.window.attributes.flags and WindowManager.LayoutParams.FLAG_FULLSCREEN != 0)
            }
            screenshot(scenario, "00-home.png")

            // Both palettes round-trip without recreating the Activity or loading ASR again.
            var originalActivity: MainActivity? = null
            scenario.onActivity { originalActivity = it }
            click(scenario, "设置")
            waitForSettings(instrumentation)
            clickSettings(instrumentation, "瓷韵白")
            Thread.sleep(400)
            waitForSettings(instrumentation)
            pressKey(instrumentation, KeyEvent.KEYCODE_BACK)
            waitForOverlay(scenario, "voice-status-card", false)
            assertTrue(composerText(scenario).isEmpty())
            scenario.onActivity {
                assertSame(originalActivity, it)
                assertEquals(ThemePalettes.light.primaryText, it.window.navigationBarColor)
            }
            screenshot(scenario, "00-home-porcelain.png")
            click(scenario, "设置")
            waitForSettings(instrumentation)
            clickSettings(instrumentation, "星夜黑")
            Thread.sleep(400)
            waitForSettings(instrumentation)
            pressKey(instrumentation, KeyEvent.KEYCODE_BACK)
            waitForOverlay(scenario, "voice-status-card", false)
            scenario.onActivity {
                assertEquals(ThemePalettes.dark.background, it.window.navigationBarColor)
            }

            // A genuinely short press preserves the empty draft.
            pressKey(instrumentation, KeyEvent.KEYCODE_F9)
            waitForText(scenario, "录音太短")
            assertTrue(composerText(scenario).isEmpty())

            // The device key layout maps physical PTT scan code 88 to F9.
            Thread.sleep(400)
            instrumentation.sendKeySync(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_F9))
            waitForRecordingOverlay(scenario, true)
            waitForText(scenario, "仅预览，不会自动发送")
            screenshot(scenario, "00-recording-overlay.png")

            // The firmware's virtual BACK fallback must not leave the Activity during PTT.
            pressKey(instrumentation, KeyEvent.KEYCODE_BACK)
            Thread.sleep(150)
            assertTrue(recordingOverlayVisible(scenario))
            assertFalse(hasText(scenario, "本机测试回复，不是 AI 内容。"))

            // This hold is long enough for real microphone ASR. Ambient sound may produce
            // text, but it must remain an unsent draft. Reset only the fixture afterwards.
            instrumentation.sendKeySync(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_F9))
            waitForRecordingOverlay(scenario, false)
            waitForOverlay(scenario, "voice-status-card", false, 30_000)
            assertFalse(hasText(scenario, "本机测试回复，不是 AI 内容。"))
            scenario.onActivity { composer(it).setText("") }

            scenario.onActivity { it.acceptRecognizedText("请提醒我明天上午九点开会") }
            waitForText(scenario, "请提醒我明天上午九点开会")
            assertTrue(hasText(scenario, "已插入光标位置；核对后按 B 发送。"))
            assertFalse(hasText(scenario, "本机测试回复，不是 AI 内容。"))
            screenshot(scenario, "01-voice-draft.png")

            // Select 九点 and replace it through the same recognition entry used by ASR.
            scenario.onActivity {
                composer(it).setSelection(8, 10)
                it.acceptRecognizedText("十点")
            }
            waitForText(scenario, "请提醒我明天上午十点开会")
            assertFalse(hasText(scenario, "请提醒我明天上午九点开会"))
            screenshot(scenario, "02-selection-replaced.png")

            // A deletes the selected 十点, and undo restores both text and selection.
            scenario.onActivity { composer(it).setSelection(8, 10) }
            Thread.sleep(400)
            pressKey(instrumentation, KeyEvent.KEYCODE_F10)
            waitForText(scenario, "请提醒我明天上午开会")
            click(scenario, "撤销")
            waitForText(scenario, "请提醒我明天上午十点开会")

            // With no selection, A is a single-character backspace.
            scenario.onActivity { composer(it).setSelection(12, 12) }
            Thread.sleep(400)
            pressKey(instrumentation, KeyEvent.KEYCODE_F10)
            waitForText(scenario, "请提醒我明天上午十点开")
            click(scenario, "撤销")
            waitForText(scenario, "请提醒我明天上午十点开会")

            // PTT recognition inserts at the current cursor rather than replacing the draft.
            scenario.onActivity {
                composer(it).setSelection(0, 0)
                it.acceptRecognizedText("麻烦")
            }
            waitForText(scenario, "麻烦请提醒我明天上午十点开会")
            click(scenario, "撤销")
            waitForText(scenario, "请提醒我明天上午十点开会")

            Thread.sleep(400)
            pressKey(instrumentation, KeyEvent.KEYCODE_F11)
            waitForText(scenario, "本机测试回复，不是 AI 内容。", 30_000)
            screenshot(scenario, "03-im-conversation.png")
            // Short test replies may finish speaking before this assertion; stop only if still playing.
            if (hasText(scenario, "停止播报")) click(scenario, "停止播报")
            waitForOverlay(scenario, "voice-status-card", false, 15_000)

            // New chat is an explicit, reversible touch action outside the main PTT flow.
            click(scenario, "新建对话")
            waitForText(scenario, "开始新对话？")
            click(scenario, "保留当前对话")
            waitForText(scenario, "本机测试回复，不是 AI 内容。")
        }
    }

    private fun clickSettings(instrumentation: android.app.Instrumentation, value: String) {
        var clicked = false
        instrumentation.runOnMainSync {
            val settings = ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(Stage.RESUMED).filterIsInstance<SettingsActivity>().firstOrNull()
            if (settings != null) clicked = findAction(settings.window.decorView, value)?.performClick() == true
        }
        assertTrue("Enabled settings action not found: $value", clicked)
    }

    private fun waitForSettings(instrumentation: android.app.Instrumentation) {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            var resumed = false
            instrumentation.runOnMainSync {
                resumed = ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(Stage.RESUMED).any { it is SettingsActivity }
            }
            if (resumed) return
            Thread.sleep(100)
        }
        throw AssertionError("SettingsActivity did not become resumed")
    }

    private fun pressKey(instrumentation: android.app.Instrumentation, keyCode: Int) {
        instrumentation.sendKeySync(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        instrumentation.sendKeySync(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }

    private fun waitForText(scenario: ActivityScenario<MainActivity>, value: String, timeoutMs: Long = 15_000) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (hasText(scenario, value)) return
            Thread.sleep(250)
        }
        screenshot(scenario, "failure-${System.currentTimeMillis()}.png")
        throw AssertionError("Timed out waiting for UI text: $value")
    }

    private fun hasText(scenario: ActivityScenario<MainActivity>, value: String): Boolean {
        var found = false
        scenario.onActivity { found = findText(it.window.decorView, value) != null }
        return found
    }

    private fun click(scenario: ActivityScenario<MainActivity>, value: String) {
        Thread.sleep(400) // The product deliberately debounces physical/touch actions.
        var clicked = false
        scenario.onActivity {
            val target = findAction(it.window.decorView, value)
            if (target != null && target.isEnabled) clicked = target.performClick()
        }
        assertTrue("Enabled UI action not found: $value", clicked)
    }

    private fun clickByDescription(scenario: ActivityScenario<MainActivity>, value: String) {
        Thread.sleep(400)
        var clicked = false
        scenario.onActivity {
            val target = findActionByDescription(it.window.decorView, value)
            if (target != null && target.isEnabled) clicked = target.performClick()
        }
        assertTrue("Enabled icon action not found: $value", clicked)
    }

    private fun findActionByDescription(view: View, value: String): TextView? {
        if (view.visibility != View.VISIBLE) return null
        if (view is TextView && view.contentDescription?.toString() == value && view.isClickable) return view
        if (view is android.view.ViewGroup) {
            for (index in 0 until view.childCount) findActionByDescription(view.getChildAt(index), value)?.let { return it }
        }
        return null
    }

    private fun findText(view: View, value: String): TextView? {
        if (view.visibility != View.VISIBLE) return null
        if (view is TextView && view.text.toString().contains(value)) return view
        if (view is android.view.ViewGroup) {
            for (index in 0 until view.childCount) {
                findText(view.getChildAt(index), value)?.let { return it }
            }
        }
        return null
    }

    private fun findAction(view: View, value: String): TextView? {
        if (view.visibility != View.VISIBLE) return null
        if (view is TextView && view.text.toString() == value && view.isClickable) return view
        if (view is android.view.ViewGroup) {
            for (index in 0 until view.childCount) {
                findAction(view.getChildAt(index), value)?.let { return it }
            }
        }
        return null
    }

    private fun composerText(scenario: ActivityScenario<MainActivity>): String {
        var value = ""
        scenario.onActivity { value = composer(it).text.toString() }
        return value
    }

    private fun overlayVisible(scenario: ActivityScenario<MainActivity>, tag: String): Boolean {
        var visible = false
        scenario.onActivity {
            visible = findTag(it.window.decorView, tag)?.visibility == View.VISIBLE
        }
        return visible
    }

    private fun recordingOverlayVisible(scenario: ActivityScenario<MainActivity>): Boolean =
        overlayVisible(scenario, "recording-overlay")

    private fun waitForRecordingOverlay(scenario: ActivityScenario<MainActivity>, expected: Boolean) =
        waitForOverlay(scenario, "recording-overlay", expected)

    private fun waitForOverlay(
        scenario: ActivityScenario<MainActivity>,
        tag: String,
        expected: Boolean,
        timeoutMs: Long = 10_000,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (overlayVisible(scenario, tag) == expected) return
            Thread.sleep(100)
        }
        screenshot(scenario, "failure-$tag-${System.currentTimeMillis()}.png")
        throw AssertionError("Overlay $tag visibility did not become $expected")
    }

    private fun findTag(view: View, value: String): View? {
        if (view.tag == value) return view
        if (view is android.view.ViewGroup) {
            for (index in 0 until view.childCount) {
                findTag(view.getChildAt(index), value)?.let { return it }
            }
        }
        return null
    }

    private fun composer(activity: MainActivity): EditText = findComposer(activity.window.decorView)
        ?: throw AssertionError("Composer EditText not found")

    private fun findComposer(view: View): EditText? {
        if (view is EditText) return view
        if (view is android.view.ViewGroup) {
            for (index in 0 until view.childCount) {
                findComposer(view.getChildAt(index))?.let { return it }
            }
        }
        return null
    }

    private fun screenshot(scenario: ActivityScenario<MainActivity>, name: String) {
        scenario.onActivity { activity ->
            val root = activity.window.decorView
            val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            root.draw(Canvas(bitmap))
            val directory = File(activity.getExternalFilesDir(null), "test-evidence").apply { mkdirs() }
            val output = File(directory, name)
            output.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            assertNotNull(output.absolutePath)
        }
    }
}
