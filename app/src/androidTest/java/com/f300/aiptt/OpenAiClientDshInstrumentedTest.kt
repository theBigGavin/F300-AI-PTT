package com.f300.aiptt

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Verifies the production OkHttp-based OpenAiClient against the real bound DSH Agent and
 * embedded frpc visitor, without touching the stored conversation or MainActivity.
 */
@RunWith(AndroidJUnit4::class)
class OpenAiClientDshInstrumentedTest {
    @Test
    fun okHttpClientReachesBoundDshAgentWithPerDeviceBearerToken() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val runtime = TeAgentRuntime.shared(target)
        val agent = runtime.current()
        assertNotNull("An Agent must already be bound for this smoke test", agent)
        assertTrue("Bound Agent must carry a per-device API token", agent!!.apiToken.length >= 24)

        val deadline = SystemClock.elapsedRealtime() + 20_000
        var phase = ""
        while (SystemClock.elapsedRealtime() < deadline) {
            phase = runtime.frpState().phase
            if (phase == "RUNNING" || phase == "ERROR") break
            Thread.sleep(100)
        }
        assertEquals("Embedded frpc did not reach RUNNING: ${runtime.frpState().detail}", "RUNNING", phase)

        val config = AppConfig(
            baseUrl = agent.apiBaseUrl,
            apiKey = agent.apiToken,
            model = agent.defaultModel.ifBlank { "dsh-a2ui" },
            testMode = false,
        )
        val beforeConversation = ConversationStore(target).messages()
        val started = SystemClock.elapsedRealtime()
        val reply = OpenAiClient().chat(config, emptyList(), "请只回复：F300 OkHttp链路测试通过。")
        val elapsed = SystemClock.elapsedRealtime() - started
        val envelope = JSONObject(reply)
        assertEquals("a2ui/1", envelope.optString("f300"))
        val speak = envelope.optString("speak")
        assertTrue("Expected the real DSH reply, got: $speak", speak.contains("F300 OkHttp链路测试通过"))
        assertTrue("Reply took unexpectedly long: ${elapsed}ms", elapsed < 45_000)
        // No conversation mutation: this test only exercises the transport/client path.
        assertEquals(beforeConversation, ConversationStore(target).messages())
    }
}
