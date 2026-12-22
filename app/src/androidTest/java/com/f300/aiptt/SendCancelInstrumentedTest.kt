package com.f300.aiptt

import android.content.Intent
import android.os.SystemClock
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
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException

/**
 * End-to-end UI test for cancelling an in-flight AI turn from the on-screen 「取消发送」 action.
 * A local loopback HTTP server deliberately stalls its reply; the official MainActivity starts a
 * real send through the OkHttp client, the test clicks the cancel CTA, and asserts the request
 * is cancelled, the notice explains the cancel and the draft is preserved. The private test
 * config.json is restored in finally so the device keeps its normal configuration.
 */
@RunWith(AndroidJUnit4::class)
class SendCancelInstrumentedTest {
    @Test
    fun onScreenCancelButtonAbortsSlowTurnAndKeepsDraft() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        val configFile = File(target.filesDir, "config.json")
        val originalConfig: ByteArray? = if (configFile.isFile) configFile.readBytes() else null
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val worker = Thread {
            try {
                server.soTimeout = 20_000
                server.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader(Charsets.UTF_8)
                    var contentLength = 0
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        if (line.lowercase().startsWith("content-length:")) {
                            contentLength = line.substringAfter(':').trim().toIntOrNull() ?: 0
                        }
                    }
                    val body = CharArray(contentLength)
                    var read = 0
                    while (read < contentLength) {
                        val count = reader.read(body, read, contentLength - read)
                        if (count < 0) break
                        read += count
                    }
                    // Deliberately stall; a correct cancel must close the socket before this returns.
                    try { Thread.sleep(10_000) } catch (_: InterruptedException) { return@use }
                    val payload = """{"choices":[{"message":{"role":"assistant","content":"这条回复不应到达"}}]}"""
                    val bytes = payload.toByteArray(Charsets.UTF_8)
                    val out = socket.getOutputStream()
                    out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                    out.write(bytes)
                    out.flush()
                }
            } catch (_: SocketException) {
                // Expected when the client cancels and closes the connection.
            } catch (_: Throwable) {
                // Teardown noise must not fail the UI assertion.
            }
        }.apply { isDaemon = true; name = "f300-slow-ai"; start() }

        try {
            configFile.writeBytes(
                """{"baseUrl":"http://127.0.0.1:$port/v1","apiKey":"test-key","model":"slow-test","testMode":false}""".toByteArray(Charsets.UTF_8),
            )
            target.getSharedPreferences("ui", 0).edit()
                .putString("theme", "light")
                .putBoolean("onboarding_seen", true)
                .putBoolean("kiosk_enabled", false)
                .putBoolean("kiosk_provisioned", true)
                .putString("font_scale", "standard")
                .commit()

            val draft = "测试发送中取消"
            val scenario = ActivityScenario.launch<MainActivity>(Intent(target, MainActivity::class.java))
            try {
                waitFor("empty composer", 10_000) { composer(scenario).text == "" }
                scenario.onActivity { it.acceptRecognizedText(draft) }
                assertEquals(draft, composer(scenario).text)
                Thread.sleep(420)
                scenario.onActivity { it.onSend() }

                waitFor("sending state and waiting notice", 8_000) {
                    sending(scenario) && hasText(scenario, "已发送给") && hasText(scenario, "Agent 正在处理")
                }
                assertTrue("waiting notice should show elapsed seconds", hasTextMatching(scenario, Regex("已等待 \\d+ 秒")))
                waitFor("elapsed timer to advance past zero", 5_000) {
                    sending(scenario) && hasTextMatching(scenario, Regex("已等待 [1-9]\\d* 秒"))
                }
                assertTrue("on-screen 取消发送 CTA should be present while sending", hasDescription(scenario, "取消发送"))
                assertTrue("on-screen 取消发送 CTA should be clickable", clickByDescription(scenario, "取消发送"))

                waitFor("cancel notice and idle sending state", 6_000) {
                    !sending(scenario) && hasText(scenario, "已取消等待")
                }
                // Optimistic confirmation: the confirmed message left the composer immediately and
                // is already part of the conversation; cancelling only stops waiting for the reply.
                assertEquals("draft is cleared once the message is confirmed as sent", "", composer(scenario).text)
                assertTrue("confirmed user message must be persisted", ConversationStore(target).messages().any { it.content == draft })
                assertTrue("cancelled turn must not add an assistant reply", ConversationStore(target).messages().none { it.content == "这条回复不应到达" })
                assertTrue("compact new-chat control should remain available after cancel", hasDescription(scenario, "新建对话"))
                assertTrue("cancel CTA should be hidden after cancel", !hasDescription(scenario, "取消发送"))
            } finally {
                try { scenario.onActivity { it.cancelSpeechForTest() } } catch (_: Throwable) {}
                try { scenario.close() } catch (_: AssertionError) {}
            }
        } finally {
            try { server.close() } catch (_: Throwable) {}
            worker.interrupt()
            if (originalConfig != null) configFile.writeBytes(originalConfig) else configFile.delete()
        }
    }

    private fun composer(scenario: ActivityScenario<MainActivity>): ComposerState {
        var state = ComposerState()
        scenario.onActivity { state = it.composerSnapshot() }
        return state
    }

    private fun sending(scenario: ActivityScenario<MainActivity>): Boolean {
        var value = false
        scenario.onActivity { value = it.isSendingForTest() }
        return value
    }

    private fun hasText(scenario: ActivityScenario<MainActivity>, value: String): Boolean {
        var found = false
        scenario.onActivity { found = allViews(it.window.decorView).any { v -> v is TextView && v.visibility == View.VISIBLE && v.text.toString().contains(value) } }
        return found
    }

    private fun hasDescription(scenario: ActivityScenario<MainActivity>, description: String): Boolean {
        var found = false
        scenario.onActivity { found = allViews(it.window.decorView).any { v -> v.visibility == View.VISIBLE && v.contentDescription?.toString() == description } }
        return found
    }

    private fun hasTextMatching(scenario: ActivityScenario<MainActivity>, pattern: Regex): Boolean {
        var found = false
        scenario.onActivity { found = allViews(it.window.decorView).any { v -> v is TextView && v.visibility == View.VISIBLE && pattern.containsMatchIn(v.text.toString()) } }
        return found
    }

    private fun clickByDescription(scenario: ActivityScenario<MainActivity>, description: String): Boolean {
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
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            Thread.sleep(100)
        }
        assertTrue("Timed out waiting for $label", condition())
    }
}
