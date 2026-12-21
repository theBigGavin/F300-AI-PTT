package com.f300.aiptt

import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** On-device checks for the migrated TE shell, Camera1 preview and theme round-trip. */
@RunWith(AndroidJUnit4::class)
class TeUiInstrumentedTest {
    @Test
    fun teMainVoiceDraftDeleteUndoAndConfirmedSendRemainFunctional() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        target.getSharedPreferences("conversation", 0).edit().clear().commit()
        target.getSharedPreferences("ui", 0).edit()
            .putString("theme", "light")
            .putBoolean("onboarding_seen", true)
            .putBoolean("kiosk_enabled", false)
            .putBoolean("kiosk_provisioned", true)
            .putString("font_scale", "standard")
            .commit()
        AppConfig.externalConfigFile(target).writeText("""{"testMode":true}""")
        val scenario = ActivityScenario.launch<MainActivity>(Intent(target, MainActivity::class.java))
        try {
            waitUntil(8_000) { composer(scenario).text == "" }
            var undoBeforeAnyEdit = true
            scenario.onActivity { undoBeforeAnyEdit = clickByDescription(it.window.decorView, "撤销上一步") }
            assertFalse("没有可撤销的编辑时，草稿 Dock 不应显示撤销入口", undoBeforeAnyEdit)
            scenario.onActivity { it.acceptRecognizedText("请提醒我明天上午九点开会") }
            assertEquals("请提醒我明天上午九点开会", composer(scenario).text)
            scenario.onActivity { it.selectDraft(8, 10) }
            scenario.onActivity { it.acceptRecognizedText("十点", ComposerSelection(8, 10)) }
            assertEquals("请提醒我明天上午十点开会", composer(scenario).text)
            assertTrue(scenario.activityText().any { it.contains("已替换选中文字") })
            scenario.onActivity { it.selectDraft(8, 10) }
            Thread.sleep(420)
            instrumentation.sendKeySync(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_F10))
            instrumentation.sendKeySync(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_F10))
            waitUntil(2_000) { composer(scenario).text == "请提醒我明天上午开会" }
            Thread.sleep(420)
            // Undo must be reachable from the real draft-dock entry, not by calling onUndo() directly.
            assertTrue("删除后草稿 Dock 应显示“撤销”胶囊", scenario.activityText().any { it == "撤销" })
            var undoClicked = false
            scenario.onActivity { undoClicked = clickByDescription(it.window.decorView, "撤销上一步") }
            assertTrue("草稿 Dock 的“撤销上一步”入口应真实可点", undoClicked)
            waitUntil(2_000) { composer(scenario).text == "请提醒我明天上午十点开会" }
            val restored = composer(scenario)
            assertEquals("请提醒我明天上午十点开会", restored.text)
            assertEquals("撤销应恢复删除前的选区起点", 8, restored.selectionStart)
            assertEquals("撤销应恢复删除前的选区终点", 10, restored.selectionEnd)
            assertTrue(scenario.activityText().any { it.contains("已撤销上一步，草稿仍未发送") })
            assertTrue("撤销后旧提示应被替换", scenario.activityText().none { it.contains("已删除草稿中的一个字或选区") })
            Thread.sleep(420)
            instrumentation.sendKeySync(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_F11))
            instrumentation.sendKeySync(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_F11))
            waitUntil(12_000) { hasText(scenario, "本机测试回复，不是 AI 内容。") && composer(scenario).text == "" }
            assertTrue(scenario.activityText().any { it == "请提醒我明天上午十点开会" })
            var undoAfterSend = true
            scenario.onActivity { undoAfterSend = clickByDescription(it.window.decorView, "撤销上一步") }
            assertFalse("发送成功后撤销栈已清空，草稿 Dock 不应再显示撤销入口", undoAfterSend)
            assertTrue("发送后草稿 Dock 不应残留“撤销”胶囊文字", scenario.activityText().none { it == "撤销" })
            scenario.onActivity { it.cancelSpeechForTest() }
            Thread.sleep(250)
        } finally {
            // This vendor Android 7 build's InstrumentationWatcher dies when instrumentation ends
            // and can leave an ActivityScenario waiting for DESTROYED after all assertions passed.
            try { scenario.onActivity { it.cancelSpeechForTest() } } catch (_: Throwable) {}
            try { scenario.close() } catch (_: AssertionError) {}
        }
    }

    /**
     * P0-5 regression: a real A2UI DraftProposal surface is restored from the conversation store,
     * its "替换整段草稿" button is clicked in the rendered card while the caret is collapsed, and
     * the overwritten draft is then recovered through the real "撤销上一步" dock entry. The
     * replacement must stay a draft edit: nothing is sent, and undo restores text, caret and
     * selection. A second undo restores the empty draft and hides the entry again.
     */
    @Test
    fun a2uiReplaceWholeDraftStaysUndoableFromDraftDock() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        target.getSharedPreferences("conversation", 0).edit().clear().commit()
        target.getSharedPreferences("ui", 0).edit()
            .putString("theme", "light")
            .putBoolean("onboarding_seen", true)
            .putBoolean("kiosk_enabled", false)
            .putBoolean("kiosk_provisioned", true)
            .putString("font_scale", "standard")
            .commit()
        AppConfig.externalConfigFile(target).writeText("""{"testMode":true}""")
        val originalDraft = "原始草稿内容"
        val proposal = "王经理，您好！关于明早的会议，我建议改到十点开始。"
        val surface = JSONObject(
            """{"version":"1.0","createSurface":{"surfaceId":"draft-proposal-1","catalogId":"${A2uiProtocol.VOICE_CATALOG_ID}","components":[{"id":"root","component":"DraftProposal","title":"草稿建议","note":"来自 Agent 的草稿建议，不会自动发送","text":"$proposal","actions":["replace"]},{"id":"replace","component":"Button","child":"replace-label","variant":"primary","action":{"event":{"name":"insert_draft","context":{"mode":"replace"}}}},{"id":"replace-label","component":"Text","text":"替换整段草稿"}]}}"""
        )
        val seeded = JSONArray()
            .put(JSONObject().put("role", "user").put("content", "帮我润色一下明早开会的提醒"))
            .put(JSONObject().put("role", "assistant").put("content", A2uiReplyParser.encode("我帮你把整段草稿改写得更正式。", listOf(surface))))
        target.getSharedPreferences("conversation", 0).edit().putString("messages", seeded.toString()).commit()
        val scenario = ActivityScenario.launch<MainActivity>(Intent(target, MainActivity::class.java))
        try {
            waitUntil(8_000) { composer(scenario).text == "" && hasText(scenario, "替换整段草稿") }
            var undoAtStart = true
            scenario.onActivity { undoAtStart = clickByDescription(it.window.decorView, "撤销上一步") }
            assertFalse("恢复会话后尚无编辑历史，不应显示撤销入口", undoAtStart)

            // A real voice-style insertion creates the first undo step; then park a collapsed caret
            // in the middle of the draft, the riskiest "replace" case from the audit.
            scenario.onActivity { it.acceptRecognizedText(originalDraft) }
            assertEquals(ComposerState(originalDraft, originalDraft.length, originalDraft.length), composer(scenario))
            scenario.onActivity { it.selectDraft(2, 2) }
            assertEquals(ComposerState(originalDraft, 2, 2), composer(scenario))

            // Tap the rendered A2UI Button. Its action is insert_draft / mode=replace.
            var replaceClicked = false
            scenario.onActivity { replaceClicked = clickByText(it.window.decorView, "替换整段草稿") }
            assertTrue("A2UI DraftProposal 的“替换整段草稿”按钮应真实可点", replaceClicked)
            waitUntil(2_000) { composer(scenario).text == proposal }
            assertEquals("折叠选区下的 replace 仍应替换整段草稿", proposal, composer(scenario).text)
            waitUntil(2_000) { hasText(scenario, "已替换整段草稿（可撤销）") }
            val textsAfterReplace = scenario.activityText()
            assertTrue(
                "整段替换后 notice 应明确提示“已替换整段草稿（可撤销）”，实际 texts=$textsAfterReplace",
                textsAfterReplace.any { it.contains("已替换整段草稿（可撤销）") },
            )

            // Replacement must not auto-send: the stored conversation is untouched and the draft stays editable.
            Thread.sleep(300)
            val stored = JSONArray(target.getSharedPreferences("conversation", 0).getString("messages", "[]"))
            assertEquals("A2UI replace 不得自动发送或追加会话消息", 2, stored.length())
            assertEquals(proposal, composer(scenario).text)

            // Undo through the real dock entry restores the overwritten draft, caret and selection.
            var undoClicked = false
            scenario.onActivity { undoClicked = clickByDescription(it.window.decorView, "撤销上一步") }
            assertTrue("整段替换后草稿 Dock 应出现可点的“撤销上一步”入口", undoClicked)
            waitUntil(2_000) { composer(scenario).text == originalDraft }
            assertEquals(
                "撤销 A2UI replace 应恢复被覆盖的草稿与折叠光标",
                ComposerState(originalDraft, 2, 2),
                composer(scenario),
            )
            assertTrue(scenario.activityText().any { it.contains("已撤销上一步，草稿仍未发送") })
            assertTrue("撤销后旧替换提示应被替换", scenario.activityText().none { it.contains("已替换整段草稿（可撤销）") })

            // Second undo restores the empty draft; the entry disappears once the undo stack is empty.
            Thread.sleep(420)
            var undoAgain = false
            scenario.onActivity { undoAgain = clickByDescription(it.window.decorView, "撤销上一步") }
            assertTrue("撤销栈仍有上一步时入口应保持可点", undoAgain)
            waitUntil(2_000) { composer(scenario).text == "" }
            assertEquals(ComposerState("", 0, 0), composer(scenario))
            assertTrue(scenario.activityText().any { it.contains("已撤销上一步，草稿仍未发送") })
            var undoAfterEmpty = true
            scenario.onActivity { undoAfterEmpty = clickByDescription(it.window.decorView, "撤销上一步") }
            assertFalse("撤销栈清空后草稿 Dock 应隐藏撤销入口", undoAfterEmpty)
            assertTrue("撤销栈清空后不应残留“撤销”胶囊文字", scenario.activityText().none { it == "撤销" })
        } finally {
            try { scenario.onActivity { it.cancelSpeechForTest() } } catch (_: Throwable) {}
            try { scenario.close() } catch (_: AssertionError) {}
            target.getSharedPreferences("conversation", 0).edit().clear().commit()
        }
    }

    @Test
    fun camera1PreviewDeliversRealFramesToOfflineDecoder() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        val scanScenario = ActivityScenario.launch<TeScanActivity>(Intent(target, TeScanActivity::class.java))
        try {
            var diagnostics = ""
            val deadline = SystemClock.elapsedRealtime() + 15_000
            while (SystemClock.elapsedRealtime() < deadline) {
                scanScenario.onActivity { diagnostics = it.diagnostics() }
                if (Regex("frames=(\\d+)").find(diagnostics)?.groupValues?.get(1)?.toIntOrNull()?.let { it > 0 } == true) break
                Thread.sleep(150)
            }
            assertTrue("Camera1 did not deliver preview frames: $diagnostics", Regex("frames=(\\d+)").find(diagnostics)?.groupValues?.get(1)?.toIntOrNull()?.let { it > 0 } == true)
            assertTrue("Expected an open Camera1 preview: $diagnostics", diagnostics.contains("open=true"))
            assertTrue("Camera1 preview size missing: $diagnostics", diagnostics.contains("preview=640x480") || diagnostics.contains("preview="))
        } finally {
            try { scanScenario.close() } catch (_: AssertionError) {}
        }
    }

    @Test
    fun teSettingsPagesRespondAndThemePersists() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        target.getSharedPreferences("ui", 0).edit().putString("theme", "light").putBoolean("kiosk_enabled", false).putBoolean("kiosk_provisioned", true).putString("font_scale", "standard").commit()
        val settingsScenario = ActivityScenario.launch<TeSettingsActivity>(Intent(target, TeSettingsActivity::class.java))
        try {
            var texts = emptyList<String>()
            waitUntil(8_000) { settingsScenario.onActivity { texts = allTexts(it.window.decorView) }; texts.any { it.contains("外观配色") } }
            assertTrue(texts.any { it.contains("Agent 连接") })
            assertTrue(texts.any { it.contains("离线播报") })
            assertTrue(texts.any { it.contains("设备与系统") })
            settingsScenario.onActivity { clickByDescription(it.window.decorView, "石墨 GRAPHITE") }
            waitUntil(8_000) { settingsScenario.onActivity { texts = allTexts(it.window.decorView) }; AppPreferences.theme(target) == AppThemeMode.DARK && texts.any { it.contains("石墨 GRAPHITE") } }
            assertEquals(AppThemeMode.DARK, AppPreferences.theme(target))
            Thread.sleep(700)
            settingsScenario.onActivity { clickByDescription(it.window.decorView, "暖灰 PUTTY") }
            waitUntil(8_000) { AppPreferences.theme(target) == AppThemeMode.LIGHT }
        } finally {
            try { settingsScenario.close() } catch (_: AssertionError) {}
        }
        // The migrated key guide and Agent list inflate and expose their real controls.
        ActivityScenario.launch<TeKeyGuideActivity>(Intent(target, TeKeyGuideActivity::class.java)).use { scenario ->
            var texts = emptyList<String>()
            waitUntil(5_000) { scenario.onActivity { texts = allTexts(it.window.decorView) }; texts.any { it.contains("按键说明") } }
            assertTrue(texts.any { it.contains("按住说话，松开写入草稿") })
            assertTrue(texts.any { it.contains("发送当前草稿；语音和识别结果永远不会自动触发") })
        }
        ActivityScenario.launch<TeAgentsActivity>(Intent(target, TeAgentsActivity::class.java)).use { scenario ->
            var texts = emptyList<String>()
            waitUntil(5_000) { scenario.onActivity { texts = allTexts(it.window.decorView) }; texts.any { it.contains("已知") || it.contains("已绑定 Agent") } }
            assertTrue(texts.any { it.contains("绑定新 Agent") })
        }
    }

    @Test
    fun heldPttShowsTeRecordingSurfaceAndReleasesWithoutAutoSend() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        target.getSharedPreferences("conversation", 0).edit().clear().commit()
        target.getSharedPreferences("ui", 0).edit()
            .putString("theme", "light").putBoolean("onboarding_seen", true)
            .putBoolean("kiosk_enabled", false).putBoolean("kiosk_provisioned", true).putString("font_scale", "standard").commit()
        AppConfig.externalConfigFile(target).writeText("""{"testMode":true}""")
        val scenario = ActivityScenario.launch<MainActivity>(Intent(target, MainActivity::class.java))
        try {
            var ready = false
            val deadline = SystemClock.elapsedRealtime() + 120_000
            while (SystemClock.elapsedRealtime() < deadline) {
                scenario.onActivity { ready = it.isEngineReadyForTest() }
                if (ready) break
                Thread.sleep(250)
            }
            assertTrue("Offline ASR/TTS resident services did not become ready", ready)
            instrumentation.sendKeySync(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_F9))
            waitUntil(6_000) { var shown = false; scenario.onActivity { shown = it.isRecordingOverlayShowingForTest() }; shown }
            Thread.sleep(1_100)
            var text = ""
            scenario.onActivity { text = it.composerSnapshot().text }
            val shot = instrumentation.uiAutomation.takeScreenshot()
            File(target.getExternalFilesDir(null), "te-recording.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
            // The firmware can translate PTT into virtual BACK; recording must survive it.
            instrumentation.sendKeySync(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
            instrumentation.sendKeySync(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
            Thread.sleep(200)
            var stillShown = false
            scenario.onActivity { stillShown = it.isRecordingOverlayShowingForTest() }
            assertTrue("Recording overlay disappeared while PTT was still held", stillShown)
            instrumentation.sendKeySync(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_F9))
            waitUntil(25_000) { var shown = true; scenario.onActivity { shown = it.isRecordingOverlayShowingForTest() }; !shown }
            // Ambient speech may legitimately insert text after release; what matters is that
            // nothing was sent and the reply list is still empty.
            assertTrue(scenario.activityText().none { it.contains("本机测试回复，不是 AI 内容。") })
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

    private fun hasText(scenario: ActivityScenario<MainActivity>, value: String): Boolean {
        var found = false
        scenario.onActivity { found = allTexts(it.window.decorView).any { text -> text.contains(value) } }
        return found
    }

    private fun ActivityScenario<MainActivity>.activityText(): List<String> {
        var texts = emptyList<String>()
        onActivity { texts = allTexts(it.window.decorView) }
        return texts
    }

    private fun waitUntil(timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            Thread.sleep(120)
        }
        assertTrue("Timed out waiting for on-device UI condition", condition())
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

    /** Clicks a rendered clickable TextView (e.g. an A2UI Button) by its visible label. */
    private fun clickByText(view: View, label: String): Boolean {
        if (view.visibility != View.VISIBLE) return false
        if (view is TextView && view.text.toString() == label && view.isClickable) return view.performClick()
        if (view is ViewGroup) for (i in 0 until view.childCount) if (clickByText(view.getChildAt(i), label)) return true
        return false
    }
}
