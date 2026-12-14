package com.f300.aiptt

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** End-to-end UI proof without microphone or network: real Activity and real listeners. */
@RunWith(AndroidJUnit4::class)
class MainActivityInstrumentedTest {
    @Test
    fun reviewEditCancelApplySendAndDiscardFlow() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        // Permission is granted by `adb install -g`; UiAutomation.grantRuntimePermission needs API 28.
        target.getSharedPreferences("conversation", 0).edit().clear().commit()

        ActivityScenario.launch<MainActivity>(Intent(target, MainActivity::class.java)).use { scenario ->
            waitForText(scenario, "本机测试模式", 90_000)
            scenario.onActivity {
                it.acceptRecognizedText("请提醒我明天上午九点开会", RecordPurpose.NEW)
            }
            waitForText(scenario, "草稿尚未发送")
            assertFalse(hasText(scenario, "本机测试回复，不是 AI 内容。"))
            screenshot(scenario, "01-draft-review.png")

            click(scenario, "B · 修改草稿")
            scenario.onActivity {
                it.onSelectSegment(0)
                it.acceptRecognizedText("请提醒我明天上午十点开会", RecordPurpose.REPLACE_SELECTED)
            }
            waitForText(scenario, "修改预览")
            assertTrue(hasText(scenario, "请提醒我明天上午九点开会"))
            assertTrue(hasText(scenario, "请提醒我明天上午十点开会"))
            screenshot(scenario, "02-edit-preview.png")

            click(scenario, "B · 取消修改")
            assertTrue(hasText(scenario, "请提醒我明天上午九点开会"))
            assertFalse(hasText(scenario, "请提醒我明天上午十点开会"))
            click(scenario, "B · 返回草稿")
            Thread.sleep(400)

            scenario.onActivity {
                it.onSecondary() // Enter edit again through the same public action as the B key.
                it.onSelectSegment(0)
                it.acceptRecognizedText("请提醒我明天上午十点开会", RecordPurpose.REPLACE_SELECTED)
            }
            waitForText(scenario, "修改预览")
            click(scenario, "A · 应用修改")
            assertTrue(hasText(scenario, "请提醒我明天上午十点开会"))
            click(scenario, "A · 确认发送")
            waitForText(scenario, "本机测试回复，不是 AI 内容。", 30_000)
            screenshot(scenario, "03-test-reply.png")
            click(scenario, "B · 停止播报")
            waitForText(scenario, "本机测试模式", 15_000)

            scenario.onActivity { it.acceptRecognizedText("这是一条待放弃的草稿", RecordPurpose.NEW) }
            scenario.onActivity { it.onSecondaryLong() }
            waitForText(scenario, "放弃整份草稿？")
            click(scenario, "B · 保留并返回")
            assertTrue(hasText(scenario, "这是一条待放弃的草稿"))
            scenario.onActivity { it.onSecondaryLong() }
            waitForText(scenario, "放弃整份草稿？")
            click(scenario, "A · 确认放弃")
            waitForAbsence(scenario, "这是一条待放弃的草稿")
            // Discarding a draft intentionally preserves prior conversation history.
            waitForText(scenario, "草稿已放弃，没有发送任何内容。")
        }
    }

    private fun waitForText(scenario: ActivityScenario<MainActivity>, value: String, timeoutMs: Long = 15_000) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (hasText(scenario, value)) return
            Thread.sleep(250)
        }
        throw AssertionError("Timed out waiting for UI text: $value")
    }

    private fun waitForAbsence(scenario: ActivityScenario<MainActivity>, value: String, timeoutMs: Long = 15_000) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (!hasText(scenario, value)) return
            Thread.sleep(250)
        }
        screenshot(scenario, "04-discard-failure.png")
        throw AssertionError("UI still shows removed text: $value")
    }

    private fun hasText(scenario: ActivityScenario<MainActivity>, value: String): Boolean {
        var found = false
        scenario.onActivity { found = findText(it.window.decorView, value) != null }
        return found
    }

    private fun click(scenario: ActivityScenario<MainActivity>, value: String) {
        Thread.sleep(400) // The product deliberately debounces destructive/navigation actions.
        var clicked = false
        scenario.onActivity {
            val target = findText(it.window.decorView, value)
            if (target != null && target.isEnabled) clicked = target.performClick()
        }
        assertTrue("Enabled UI action not found: $value", clicked)
    }

    private fun findText(view: View, value: String): TextView? {
        if (view is TextView && view.text.toString().contains(value)) return view
        if (view is android.view.ViewGroup) {
            for (index in 0 until view.childCount) {
                findText(view.getChildAt(index), value)?.let { return it }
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
