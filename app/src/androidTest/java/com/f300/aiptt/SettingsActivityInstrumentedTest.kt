package com.f300.aiptt

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.ColorDrawable
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class SettingsActivityInstrumentedTest {
    @Test
    fun fontSelectionPersistsAndScalesImmediately() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        target.getSharedPreferences("ui", 0).edit().clear().commit()
        assertNotNull(Intent(Settings.ACTION_WIFI_SETTINGS).resolveActivity(target.packageManager))

        ActivityScenario.launch<SettingsActivity>(Intent(target, SettingsActivity::class.java)).use { scenario ->
            waitForText(scenario, "网络连接")
            waitForText(scenario, "字体大小")
            waitForText(scenario, "离线播报")
            waitForText(scenario, "配置 WiFi")
            scenario.onActivity {
                val fullscreen = it.window.attributes.flags and WindowManager.LayoutParams.FLAG_FULLSCREEN != 0
                assertEquals(AppPreferences.kioskEnabled(it), fullscreen)
            }
            screenshot(scenario, "settings-01-default.png")

            val originalTitleSize = textSize(scenario, "设置")
            click(scenario, "大字")
            assertEquals("large", AppPreferences.font(target).id)
            assertTrue(textSize(scenario, "设置") > originalTitleSize)
            waitForText(scenario, "试听中英混读")
            screenshot(scenario, "settings-02-large-matcha.png")
        }
    }

    @Test
    fun porcelainAndStarNightThemesSwitchAndPersist() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        target.getSharedPreferences("ui", 0).edit().clear().commit()
        ActivityScenario.launch<SettingsActivity>(Intent(target, SettingsActivity::class.java)).use { scenario ->
            waitForText(scenario, "外观配色")
            click(scenario, "瓷韵白")
            waitForText(scenario, "已选 · 瓷韵白")
            assertEquals(AppThemeMode.LIGHT, AppPreferences.theme(target))
            scenario.onActivity {
                val background = findTag(it.window.decorView, "settings-root")?.background as? ColorDrawable
                assertEquals(ThemePalettes.light.background, background?.color)
            }
            screenshot(scenario, "settings-theme-porcelain.png")
            click(scenario, "星夜黑")
            waitForText(scenario, "已选 · 星夜黑")
            assertEquals(AppThemeMode.DARK, AppPreferences.theme(target))
            screenshot(scenario, "settings-theme-star-night.png")
        }
    }

    @Test
    fun matchaPreviewsChineseAndEnglishThroughBundledOfflineModel() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        ActivityScenario.launch<SettingsActivity>(Intent(target, SettingsActivity::class.java)).use { scenario ->
            waitForText(scenario, "试听中英混读")
            click(scenario, "试听中英混读")
            waitForText(scenario, "试听完成", 120_000)
            screenshot(scenario, "settings-03-preview-complete.png")
        }
    }

    private fun textSize(scenario: ActivityScenario<SettingsActivity>, value: String): Float {
        var size = 0f
        scenario.onActivity { size = findText(it.window.decorView, value)?.textSize ?: 0f }
        assertTrue(size > 0f)
        return size
    }

    private fun click(scenario: ActivityScenario<SettingsActivity>, value: String) {
        var clicked = false
        scenario.onActivity { clicked = findAction(it.window.decorView, value)?.performClick() == true }
        assertTrue("Enabled UI action not found: $value", clicked)
    }

    private fun waitForText(scenario: ActivityScenario<SettingsActivity>, value: String, timeoutMs: Long = 10_000) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            var found = false
            scenario.onActivity { found = findText(it.window.decorView, value) != null }
            if (found) return
            Thread.sleep(200)
        }
        screenshot(scenario, "settings-failure-${System.currentTimeMillis()}.png")
        throw AssertionError("Timed out waiting for UI text: $value")
    }

    private fun findText(view: View, value: String): TextView? {
        if (view.visibility != View.VISIBLE) return null
        if (view is TextView && view.text.toString().contains(value)) return view
        if (view is android.view.ViewGroup) {
            for (index in 0 until view.childCount) findText(view.getChildAt(index), value)?.let { return it }
        }
        return null
    }

    private fun findAction(view: View, value: String): TextView? {
        if (view.visibility != View.VISIBLE) return null
        if (view is TextView && view.text.toString() == value && view.isClickable) return view
        if (view is android.view.ViewGroup) {
            for (index in 0 until view.childCount) findAction(view.getChildAt(index), value)?.let { return it }
        }
        return null
    }

    private fun findTag(view: View, value: String): View? {
        if (view.tag == value) return view
        if (view is android.view.ViewGroup) {
            for (index in 0 until view.childCount) findTag(view.getChildAt(index), value)?.let { return it }
        }
        return null
    }

    private fun screenshot(scenario: ActivityScenario<SettingsActivity>, name: String) {
        scenario.onActivity { activity ->
            val root = activity.window.decorView
            val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            root.draw(Canvas(bitmap))
            val directory = File(activity.getExternalFilesDir(null), "test-evidence").apply { mkdirs() }
            File(directory, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
