package com.f300.aiptt

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.ParcelFileDescriptor
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiSelector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class KioskInstrumentedTest {
    @Test
    fun kioskLocksAndRestores() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val originallyEnabled = AppPreferences.kioskEnabled(target)
        assertTrue("This verification requires the provisioned Device Owner", KioskController.isDeviceOwner(target))
        AppPreferences.setKioskEnabled(target, false)
        try {
            ActivityScenario.launch<SettingsActivity>(Intent(target, SettingsActivity::class.java)).use { scenario ->
                waitForText(scenario, "Kiosk 模式")
                click(scenario, "开启 Kiosk")
                waitForKiosk(scenario, true)
                waitForText(scenario, "Kiosk 正在运行")
                waitForNavigationHidden(scenario, true)
                assertTrue(AppPreferences.kioskEnabled(target))
                waitForResidentService(target, true)
                assertRecentAppsAndStatusBarCannotEscape(target.packageName)
                screenshot(scenario, "kiosk-01-enabled.png")

                click(scenario, "退出 Kiosk")
                waitForKiosk(scenario, false)
                waitForNavigationHidden(scenario, false)
                assertFalse(AppPreferences.kioskEnabled(target))
                waitForResidentService(target, false)
                screenshot(scenario, "kiosk-02-restored.png")
            }
        } finally {
            AppPreferences.setKioskEnabled(target, originallyEnabled)
        }
    }

    private fun waitForResidentService(context: Context, expected: Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val running = manager.getRunningServices(100).any {
                it.service.className == VoiceResidentService::class.java.name
            }
            if (running == expected) return
            Thread.sleep(150)
        }
        throw AssertionError("Resident service running state did not become $expected")
    }

    private fun assertRecentAppsAndStatusBarCannotEscape(expectedPackage: String) {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        device.pressRecentApps()
        Thread.sleep(750)
        assertEquals("Recent apps escaped managed lock task", expectedPackage, device.currentPackageName)
        device.swipe(device.displayWidth / 2, 0, device.displayWidth / 2, device.displayHeight / 3, 12)
        Thread.sleep(750)
        assertEquals("Status-bar gesture escaped managed lock task", expectedPackage, device.currentPackageName)
    }

    private fun waitForNavigationHidden(scenario: ActivityScenario<SettingsActivity>, expected: Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            var actual = false
            var immersive = false
            scenario.onActivity {
                val visibility = it.window.decorView.systemUiVisibility
                actual = visibility and View.SYSTEM_UI_FLAG_HIDE_NAVIGATION != 0
                immersive = visibility and View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY != 0
            }
            if (actual == expected && (!expected || immersive)) return
            Thread.sleep(150)
        }
        throw AssertionError("Navigation hidden state did not become $expected")
    }

    private fun waitForKiosk(scenario: ActivityScenario<SettingsActivity>, expected: Boolean) {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline) {
            if (expected && !KioskController.isDeviceOwner(target)) confirmLockTaskPrompt()
            var actual = false
            scenario.onActivity {
                val manager = it.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                actual = if (expected && KioskController.isDeviceOwner(it)) {
                    manager.lockTaskModeState == ActivityManager.LOCK_TASK_MODE_LOCKED
                } else {
                    KioskController.isLocked(it)
                }
            }
            if (actual == expected) return
            Thread.sleep(150)
        }
        throw AssertionError("Kiosk lock state did not become $expected")
    }

    private fun confirmLockTaskPrompt() {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val confirmation = device.findObject(UiSelector().text("知道了"))
        if (confirmation.exists()) {
            try { confirmation.click() } catch (_: Exception) {}
        }
    }

    private fun waitForText(scenario: ActivityScenario<SettingsActivity>, value: String) {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            var found = false
            scenario.onActivity { found = findText(it.window.decorView, value) != null }
            if (found) return
            Thread.sleep(150)
        }
        throw AssertionError("Timed out waiting for UI text: $value")
    }

    private fun click(scenario: ActivityScenario<SettingsActivity>, value: String) {
        var clicked = false
        scenario.onActivity { clicked = findAction(it.window.decorView, value)?.performClick() == true }
        assertTrue("Enabled UI action not found: $value", clicked)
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

    private fun screenshot(scenario: ActivityScenario<SettingsActivity>, name: String) {
        // Let the system apply immersive mode, then capture the real screen including system bars.
        Thread.sleep(4_000)
        scenario.onActivity { activity ->
            val directory = File(activity.getExternalFilesDir(null), "test-evidence").apply { mkdirs() }
            val output = File(directory, name)
            val command = InstrumentationRegistry.getInstrumentation().uiAutomation
                .executeShellCommand("screencap -p ${output.absolutePath}")
            ParcelFileDescriptor.AutoCloseInputStream(command).use { it.readBytes() }
            assertTrue("System screenshot was not created: $name", output.length() > 0)
        }
    }
}
