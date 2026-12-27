package com.f300.aiptt

import android.content.Intent
import android.content.SharedPreferences
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.Collections

/**
 * R182 deterministic, isolated replacement for timing-sensitive synthetic voice interjection.
 *
 * A loopback server deliberately stalls the first answer. The test launches the real MainActivity,
 * forces only this process's test turns onto the direct config (never the bound production Agent),
 * enters two drafts through the same composer entry used after recognition, and clicks the real
 * self-drawn 「立即插话」 control. It verifies that the stalled old answer is never persisted while
 * the queued replacement is sent and answered.
 *
 * The encrypted conversation preference map, config.json and UI preferences are backed up and
 * restored in finally so the user's real conversation and config remain unchanged.
 */
@RunWith(AndroidJUnit4::class)
class VoiceInterjectInstrumentedTest {
    @Test
    fun interjectAbortsStalledTurnAndSendsQueuedDraft() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        val configFile = File(target.filesDir, "config.json")
        val originalConfig: ByteArray? = if (configFile.isFile) configFile.readBytes() else null
        val conversationPrefs = target.getSharedPreferences("conversation", 0)
        val originalConversation = HashMap(conversationPrefs.all)
        val uiPrefs = target.getSharedPreferences("ui", 0)
        val originalUi = HashMap(uiPrefs.all)

        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val requestBodies = Collections.synchronizedList(mutableListOf<String>())
        val workers = Collections.synchronizedList(mutableListOf<Thread>())
        val firstText = "隔离慢后端首轮问题：这条旧回复绝不应保存"
        val queuedText = "隔离插话：只回答新回复标记"
        val oldReply = "OLD_STALLED_REPLY_MUST_NOT_BE_SAVED"
        val newReply = "NEW_INTERJECT_REPLY_OK"
        var requestIndex = 0
        val acceptThread = Thread {
            try {
                while (!server.isClosed) {
                    val socket = server.accept()
                    val index = synchronized(requestBodies) { requestIndex++ }
                    val worker = Thread { serve(socket, index, requestBodies, oldReply, newReply) }
                    workers.add(worker)
                    worker.start()
                }
            } catch (_: SocketException) {
                // Server closed by test teardown.
            } catch (_: Throwable) {
            }
        }.apply { isDaemon = true; name = "r182-slow-loopback"; start() }
        val port = server.localPort

        try {
            configFile.writeBytes(
                """{"baseUrl":"http://127.0.0.1:$port/v1","apiKey":"isolated-test-key","model":"isolated-slow-test","testMode":false}""".toByteArray(Charsets.UTF_8),
            )
            uiPrefs.edit()
                .putString("theme", "light")
                .putBoolean("onboarding_seen", true)
                .putBoolean("kiosk_enabled", false)
                .putBoolean("kiosk_provisioned", true)
                .putString("font_scale", "standard")
                .commit()

            // ActivityScenario.launch waits for an idle main looper; MainActivity deliberately keeps
            // a clock/progress ticker, and DSH restoration can keep it busy. Launch explicitly and
            // observe the resumed instance on the main thread instead.
            instrumentation.runOnMainSync {
                target.startActivity(Intent(target, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            fun resumed(): MainActivity? {
                var found: MainActivity? = null
                instrumentation.runOnMainSync {
                    found = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                        .filterIsInstance<MainActivity>().firstOrNull()
                }
                return found
            }
            waitFor("resumed MainActivity", 12_000) { resumed() != null }
            val scenario = TestHost(instrumentation, resumed()!!)
            try {
                waitFor("empty composer", 10_000) { composer(scenario).text == "" }
                scenario.onActivity {
                    // No production registry/config is changed: this flag exists only in this Activity instance.
                    it.useDirectAiForTest()
                    it.acceptRecognizedText(firstText)
                }
                assertEquals(firstText, composer(scenario).text)
                Thread.sleep(420)
                scenario.onActivity { it.onSend() }
                waitFor("first turn stalled in flight", 8_000) { sending(scenario) && hasText(scenario, "已发送给") }
                val visible = visibleTexts(scenario)
                assertTrue("test must use direct isolated AI, not bound desktop agent: $visible", hasText(scenario, "已发送给 AI 接口"))
                assertTrue("stalled first HTTP request should reach isolated loopback server; visible=$visible", waitForValue(10_000) { requestBodies.isNotEmpty() })

                scenario.onActivity { it.acceptRecognizedText(queuedText) }
                Thread.sleep(420)
                scenario.onActivity { it.onSend() }
                waitFor("second draft queued, not sent independently", 5_000) {
                    sending(scenario) && composer(scenario).text == "" && hasText(scenario, "排队中 1 条")
                }
                assertEquals("only first request may be in flight before interject", 1, requestBodies.size)
                assertTrue("self-drawn immediate interject CTA must be present", hasDescription(scenario, INTERJECT_DESCRIPTION))
                assertTrue("self-drawn immediate interject CTA must be clickable", clickByDescription(scenario, INTERJECT_DESCRIPTION))

                assertTrue("click must synchronously leave old sending state", !sending(scenario))
                assertTrue("notice should say old turn was interrupted", hasText(scenario, "已打断上一轮"))
                waitFor("queued draft becomes the new in-flight request", 7_000) {
                    sending(scenario) && requestBodies.size >= 2
                }
                assertTrue("new request must carry queued utterance", requestBodies[1].contains(queuedText))
                waitFor("new reply persisted", 8_000) {
                    ConversationStore(target).messages().any { it.role == "assistant" && it.content.contains(newReply) }
                }
                // Wait beyond first request's original stall; a leaked old callback would land here.
                Thread.sleep(5_500)
                val messages = ConversationStore(target).messages()
                assertTrue("old stalled answer must never be persisted", messages.none { it.content.contains(oldReply) })
                assertEquals("new reply persisted exactly once", 1, messages.count { it.role == "assistant" && it.content.contains(newReply) })
                assertTrue("first optimistic user message remains in history", messages.any { it.role == "user" && it.content == firstText })
                assertTrue("queued interjection persisted as replacement user turn", messages.any { it.role == "user" && it.content == queuedText })
                assertTrue("action CTA hidden after new reply", !hasDescription(scenario, "取消发送"))
                assertEquals("exactly two HTTP attempts: one cancelled old request and one replacement", 2, requestBodies.size)
                assertTrue("first HTTP attempt carried old prompt", requestBodies[0].contains(firstText) && !requestBodies[0].contains(queuedText))
                assertTrue("second HTTP attempt is replacement and its history may include prior user turn", requestBodies[1].contains(queuedText))
            } finally {
                try { scenario.onActivity { it.cancelSpeechForTest() } } catch (_: Throwable) {}
                try { scenario.onActivity { it.finish() } } catch (_: Throwable) {}
            }
        } finally {
            try { server.close() } catch (_: Throwable) {}
            acceptThread.interrupt()
            workers.forEach { it.interrupt() }
            restorePreferences(conversationPrefs, originalConversation)
            restorePreferences(uiPrefs, originalUi)
            if (originalConfig != null) configFile.writeBytes(originalConfig) else configFile.delete()
        }
    }

    private fun serve(socket: Socket, index: Int, requestBodies: MutableList<String>, oldReply: String, newReply: String) {
        try {
            socket.soTimeout = 6_000
            socket.use { s ->
                // HTTP Content-Length counts bytes, not decoded UTF-16 chars. ISO-8859-1 is a
                // one-byte-per-char view for the ASCII headers and lets us read exactly N bytes
                // before decoding the JSON body (which contains Chinese text) as UTF-8.
                val reader = s.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                var contentLength = 0
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                    if (line.lowercase().startsWith("content-length:")) contentLength = line.substringAfter(':').trim().toIntOrNull() ?: 0
                }
                val body = CharArray(contentLength)
                var read = 0
                while (read < contentLength) {
                    val count = reader.read(body, read, contentLength - read)
                    if (count < 0) break
                    read += count
                }
                requestBodies.add(String(body, 0, read).toByteArray(Charsets.ISO_8859_1).toString(Charsets.UTF_8))
                if (index == 0) {
                    try { Thread.sleep(6_500) } catch (_: InterruptedException) { return@use }
                } else {
                    Thread.sleep(180)
                }
                val content = if (index == 0) oldReply else newReply
                val payload = """{"choices":[{"message":{"role":"assistant","content":"$content"}}]}""".toByteArray(Charsets.UTF_8)
                val out = s.getOutputStream()
                out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${payload.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                out.write(payload)
                out.flush()
            }
        } catch (_: SocketException) {
            // Expected when the first request is really cancelled.
        } catch (_: Throwable) {
            // Client cancellation / teardown must not crash the acceptor.
        }
    }

    private fun restorePreferences(prefs: SharedPreferences, values: Map<String, *>) {
        val editor = prefs.edit().clear()
        for ((key, value) in values) when (value) {
            is String -> editor.putString(key, value)
            is Boolean -> editor.putBoolean(key, value)
            is Int -> editor.putInt(key, value)
            is Long -> editor.putLong(key, value)
            is Float -> editor.putFloat(key, value)
            is Set<*> -> {
                val strings = value.filterIsInstance<String>().toSet()
                editor.putStringSet(key, strings)
            }
        }
        assertTrue("test must restore private preferences", editor.commit())
    }

    private class TestHost(private val instrumentation: android.app.Instrumentation, val activity: MainActivity) {
        fun onActivity(block: (MainActivity) -> Unit) = instrumentation.runOnMainSync { block(activity) }
    }

    private fun composer(scenario: TestHost): ComposerState {
        var state = ComposerState()
        scenario.onActivity { state = it.composerSnapshot() }
        return state
    }

    private fun sending(scenario: TestHost): Boolean {
        var value = false
        scenario.onActivity { value = it.isSendingForTest() }
        return value
    }

    private fun hasText(scenario: TestHost, value: String): Boolean {
        var found = false
        scenario.onActivity { found = allViews(it.window.decorView).any { v -> v is TextView && v.visibility == View.VISIBLE && v.text.toString().contains(value) } }
        return found
    }

    private fun visibleTexts(scenario: TestHost): List<String> {
        val found = ArrayList<String>()
        scenario.onActivity { found.addAll(allViews(it.window.decorView).filterIsInstance<TextView>().filter { v -> v.visibility == View.VISIBLE }.map { v -> v.text.toString() }) }
        return found
    }

    private fun hasDescription(scenario: TestHost, description: String): Boolean {
        var found = false
        scenario.onActivity { found = allViews(it.window.decorView).any { v -> v.visibility == View.VISIBLE && v.contentDescription?.toString() == description } }
        return found
    }

    private fun clickByDescription(scenario: TestHost, description: String): Boolean {
        var clicked = false
        scenario.onActivity { activity ->
            val target = allViews(activity.window.decorView).firstOrNull { it.visibility == View.VISIBLE && it.contentDescription?.toString() == description && it.isClickable }
            if (target != null) clicked = target.performClick()
        }
        return clicked
    }

    private fun allViews(view: View): List<View> {
        val result = ArrayList<View>()
        fun walk(v: View) {
            result.add(v)
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(view)
        return result
    }

    private fun waitFor(label: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (!condition()) {
            if (SystemClock.elapsedRealtime() > deadline) throw AssertionError("timed out waiting for $label")
            Thread.sleep(30)
        }
    }

    private fun waitForValue(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (!condition()) {
            if (SystemClock.elapsedRealtime() > deadline) return false
            Thread.sleep(25)
        }
        return true
    }

    private companion object {
        const val INTERJECT_DESCRIPTION = "立即插话：打断当前回复并马上发送草稿或队列首条"
    }
}
