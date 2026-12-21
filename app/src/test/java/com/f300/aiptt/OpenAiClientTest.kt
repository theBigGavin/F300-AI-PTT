package com.f300.aiptt

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class OpenAiClientTest {
    @Test
    fun parsesOrdinaryOpenAiContent() {
        val response = """{"choices":[{"message":{"role":"assistant","content":" 你好，世界。 "}}]}"""
        assertEquals("你好，世界。", OpenAiClient.parseResponse(response))
    }

    @Test
    fun parsesMultipartTextContent() {
        val response = """{"choices":[{"message":{"content":[{"type":"text","text":"第一段"},{"type":"text","text":"第二段"}]}}]}"""
        assertEquals("第一段第二段", OpenAiClient.parseResponse(response))
    }

    @Test(expected = IOException::class)
    fun rejectsEmptyAnswerInsteadOfPretendingSuccess() {
        OpenAiClient.parseResponse("""{"choices":[{"message":{"content":"  "}}]}""")
    }

    @Test
    fun testModeIsExplicitAndNeedsNoNetwork() {
        val reply = OpenAiClient().chat(AppConfig(testMode = true), emptyList(), "测试问题")
        assertTrue(reply.startsWith("本机测试回复，不是 AI 内容。"))
        assertTrue(reply.contains("测试问题"))
    }

    @Test
    fun sendsOnlyConfirmedTextAndBoundedHistory() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"choices":[{"message":{"content":"真实测试服务回答"}}]}"""))
        server.start()
        try {
            val config = AppConfig(
                baseUrl = server.url("/v1").toString().trimEnd('/'),
                apiKey = "test-secret",
                model = "test-model",
            )
            val history = listOf(ChatMessage("user", "历史问题"), ChatMessage("assistant", "历史回答"))
            val reply = OpenAiClient().chat(config, history, "本次确认内容")
            assertEquals("真实测试服务回答", reply)

            val request = server.takeRequest()
            assertEquals("/v1/chat/completions", request.path)
            assertEquals("Bearer test-secret", request.getHeader("Authorization"))
            val body = JSONObject(request.body.readUtf8())
            assertEquals("test-model", body.getString("model"))
            val messages = body.getJSONArray("messages")
            assertEquals(4, messages.length())
            assertEquals("本次确认内容", messages.getJSONObject(3).getString("content"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun historyIsBoundedToTwelveMessages() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"choices":[{"message":{"content":"回答"}}]}"""))
        server.start()
        try {
            val config = AppConfig(
                baseUrl = server.url("/v1").toString().trimEnd('/'),
                apiKey = "test-secret",
                model = "test-model",
            )
            val history = (0 until 20).map { ChatMessage(if (it % 2 == 0) "user" else "assistant", "历史$it") }
            OpenAiClient().chat(config, history, "新问题")
            val messages = JSONObject(server.takeRequest().body.readUtf8()).getJSONArray("messages")
            assertEquals(14, messages.length())
            assertEquals("历史8", messages.getJSONObject(1).getString("content"))
            assertEquals("历史19", messages.getJSONObject(12).getString("content"))
            assertEquals("新问题", messages.getJSONObject(13).getString("content"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun httpErrorIsNotReportedAsAiSuccess() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"message":"测试鉴权失败"}}"""))
        server.start()
        try {
            val config = AppConfig(
                baseUrl = server.url("/v1").toString().trimEnd('/'),
                apiKey = "bad-key",
                model = "test-model",
            )
            try {
                OpenAiClient().chat(config, emptyList(), "不会成功")
                throw AssertionError("HTTP 401 must fail")
            } catch (error: IOException) {
                assertTrue(error.message.orEmpty().contains("HTTP 401"))
                assertTrue(error.message.orEmpty().contains("测试鉴权失败"))
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun defaultReadTimeoutOutlastsBridgeBudget() {
        // DSH bridge default timeoutMs is 120 s; the app must wait slightly longer to receive its
        // structured 504 instead of disconnecting first at 60 s.
        assertTrue(OpenAiClient.DEFAULT_READ_TIMEOUT_MS >= 120_000 + 10_000)
        assertTrue(OpenAiClient.DEFAULT_READ_TIMEOUT_MS > 60_000)
    }

    @Test
    fun cancelUnblocksSlowInFlightRequestAndPropagatesFailure() {
        val server = MockWebServer()
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"choices":[{"message":{"content":"慢回答"}}]}""")
                // Long enough to block a normal read, short enough that MockWebServer.shutdown()
                // can reap its delayed response thread within its 5 s wait after the client cancels.
                .setBodyDelay(3, TimeUnit.SECONDS),
        )
        server.start()
        val executor = Executors.newSingleThreadExecutor()
        try {
            val config = AppConfig(
                baseUrl = server.url("/v1").toString().trimEnd('/'),
                apiKey = "test-secret",
                model = "test-model",
            )
            val client = OpenAiClient(readTimeoutMs = 130_000)
            val future = executor.submit<Throwable?> {
                try {
                    client.chat(config, emptyList(), "慢请求")
                    null
                } catch (error: Throwable) {
                    error
                }
            }
            assertNotNull("request should reach the server", server.takeRequest(3, TimeUnit.SECONDS))
            Thread.sleep(150)
            val started = System.nanoTime()
            client.cancel()
            val error = future.get(3, TimeUnit.SECONDS)
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            assertNotNull("cancel must make the blocked chat() fail rather than return a reply", error)
            assertTrue("cancel took ${elapsedMs}ms", elapsedMs < 2_000)
        } finally {
            executor.shutdownNow()
            server.shutdown()
        }
    }
}
