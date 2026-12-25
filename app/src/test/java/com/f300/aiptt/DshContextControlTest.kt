package com.f300.aiptt

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** R159: DSH context usage display and manual compaction response handling. */
class DshContextControlTest {
    private val pressureJson = """{"pressureTokens":475694,"projectedTokens":null,"contextWindow":1000000,"surfaceTokens":477692,"nodes":707}"""

    @Test
    fun parsesStatusAndFormatsContextUsageForF300() {
        val response = DshContextControlTestSupport.parseStatus(
            """{"status":"ok","live":true,"available":true,"canCompact":true,"pressure":$pressureJson,"message":"已读取实时上下文占用。"}""",
        )
        assertTrue(response.ok)
        assertTrue(response.live)
        assertTrue(response.available)
        assertTrue(response.canCompact)
        val p = response.pressure!!
        assertEquals(475694L, p.pressureTokens ?: -1L)
        assertNull(p.projectedTokens)
        assertEquals(1000000L, p.contextWindow ?: -1L)
        assertEquals(477692L, p.surfaceTokens ?: -1L)
        assertEquals(707, p.nodes ?: -1)
        assertEquals(477692L, p.usedTokens ?: -1L)
        assertEquals(47.7692, p.percent ?: 0.0, 0.0001)
        assertEquals("8,400", DshContextFormat.tokens(8_400L))
        assertEquals("47.8 万", DshContextFormat.tokens(477_692L))
        assertEquals("100 万", DshContextFormat.tokens(1_000_000L))
        assertEquals("47.8 万 tokens", DshContextFormat.tokensWithUnit(477_692L))
        assertEquals("47.8%", DshContextFormat.percent(p.percent))
        assertEquals("47.8 万 tokens / 100 万 tokens（47.8%） · 707 个上下文节点", DshContextFormat.usageLine(p))
        assertEquals("已用 47.8 万 / 100 万 tokens（47.8%） · 707 节点", DshContextFormat.rowLine(p))
        assertEquals("上下文 · 已用 47.8%", DshContextFormat.menuHeading(p))
        val fallback = p.copy(surfaceTokens = null, nodes = null, contextWindow = null)
        assertEquals("47.6 万 tokens", DshContextFormat.usageLine(fallback))
        assertEquals("占用尚未记录", DshContextFormat.usageLine(DshContextPressure()))
        assertEquals("占用未知", DshContextFormat.usageLine(null))
    }

    @Test
    fun parsesOfflineUnavailableAndErrorContextStatuses() {
        val offline = DshContextControlTestSupport.parseStatus(
            """{"status":"ok","live":false,"available":false,"canCompact":false,"pressure":null,"message":"当前会话未在主机上实时运行。"}""",
        )
        assertTrue(offline.ok)
        assertFalse(offline.live)
        assertFalse(offline.available)
        assertFalse(offline.canCompact)
        assertNull(offline.pressure)

        val unavailable = DshContextControlTestSupport.parseStatus(
            """{"status":"ok","live":true,"available":false,"canCompact":false,"pressure":null,"message":"当前 DSH 未提供上下文计量服务。"}""",
        )
        assertTrue(unavailable.ok)
        assertTrue(unavailable.live)
        assertFalse(unavailable.available)
        assertNull(unavailable.pressure)
        assertTrue(unavailable.message.contains("未提供上下文计量"))

        val error = DshContextControlTestSupport.parseStatus("""{"status":"error","error":{"code":"invalid_session","message":"缺少有效的 sessionId。"}}""")
        assertFalse(error.ok)
        assertEquals("invalid_session", error.errorCode)
        assertEquals("缺少有效的 sessionId。", error.errorMessage)
        assertFalse(DshContextControlTestSupport.parseStatus("not json").ok)
    }

    @Test
    fun parsesCompactionSuccessNoopAndFailureWithSnapshots() {
        val ok = DshContextJson.parseCompact(
            """{"status":"ok","live":true,"compacted":true,"elapsedMs":8421,"before":{"available":true,"pressure":$pressureJson},"after":{"available":true,"pressure":{"pressureTokens":3500,"projectedTokens":null,"contextWindow":1000000,"surfaceTokens":3210,"nodes":4}},"result":{"shadowedTokenCount":8400,"shadowedMessages":8,"startSeq":5,"endSeq":20,"summarySeq":21},"message":"上下文已压缩：8,400 tokens 的较早历史已替换为摘要，用时 8.4 秒。"}""",
        )
        assertTrue(ok.ok)
        assertTrue(ok.live)
        assertTrue(ok.compacted)
        assertEquals(8421L, ok.elapsedMs)
        assertEquals(477692L, ok.before?.surfaceTokens ?: -1L)
        assertEquals(3210L, ok.after?.surfaceTokens ?: -1L)
        val stats = ok.result!!
        assertEquals(8400L, stats.shadowedTokenCount)
        assertEquals(8, stats.shadowedMessages ?: -1)
        assertEquals(5L, stats.startSeq ?: -1L)
        assertEquals(20L, stats.endSeq ?: -1L)
        assertEquals(21L, stats.summarySeq ?: -1L)
        assertTrue(ok.message.contains("8,400 tokens"))

        val noop = DshContextJson.parseCompact(
            """{"status":"ok","live":true,"compacted":false,"elapsedMs":12,"before":{"available":true,"pressure":$pressureJson},"after":{"available":true,"pressure":$pressureJson},"message":"当前没有可安全压缩的历史，上下文保持不变。"}""",
        )
        assertTrue(noop.ok)
        assertFalse(noop.compacted)
        assertNull(noop.result)
        assertEquals(12L, noop.elapsedMs)
        assertTrue(noop.message.contains("保持不变"))

        val busy = DshContextJson.parseCompact(
            """{"status":"error","error":{"code":"compaction_busy","message":"当前会话正在处理或已有压缩任务，请等当前回合结束后再试。"},"live":true,"before":{"available":true,"pressure":$pressureJson},"after":{"available":true,"pressure":$pressureJson},"elapsedMs":33}""",
        )
        assertFalse(busy.ok)
        assertEquals("compaction_busy", busy.errorCode)
        assertTrue(busy.errorMessage.contains("等当前回合结束"))
        assertTrue(busy.live)
        assertEquals(33L, busy.elapsedMs)
        assertNotNull(busy.before)
        assertNotNull(busy.after)
        assertNull(busy.result)
        assertFalse(DshContextJson.parseCompact("not json").ok)
        assertFalse(DshContextJson.parseCompact("""{"status":"ok","live":true,"compacted":true,"message":"missing result"}""").ok)
        assertFalse(DshContextJson.parseCompact("""{"status":"ok","compacted":true,"result":{"shadowedTokenCount":1},"message":"missing after"}""").ok)
    }

    @Test
    fun clientReadsContextAndRequestsCompactionWithBearerAndLongTimeout() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"ok","live":true,"available":true,"canCompact":true,"pressure":$pressureJson,"message":"已读取实时上下文占用。"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"ok","live":true,"compacted":false,"elapsedMs":25,"before":{"available":true,"pressure":$pressureJson},"after":{"available":true,"pressure":$pressureJson},"message":"当前没有可安全压缩的历史，上下文保持不变。"}"""))
        server.enqueue(MockResponse().setResponseCode(409).setBody("""{"status":"error","error":{"code":"compaction_busy","message":"当前会话正在处理或已有压缩任务，请等当前回合结束后再试。"},"live":true,"before":{"available":true,"pressure":$pressureJson},"after":{"available":true,"pressure":$pressureJson},"elapsedMs":18}"""))
        server.start()
        try {
            val config = AppConfig(baseUrl = server.url("/v1").toString().trimEnd('/'), apiKey = "context-secret", model = "dsh-a2ui")
            val client = OpenAiClient()
            val sessionId = "session-c97d40ae-f91b-4677-a3f1-f78f0fb6dcaf"
            val status = client.fetchContextStatus(config, sessionId)
            assertTrue(status.ok)
            assertTrue(status.available)
            assertTrue(status.canCompact)
            assertEquals(477692L, status.pressure?.surfaceTokens ?: -1L)
            val get = server.takeRequest()
            assertEquals("GET", get.method)
            assertEquals("/shengtan/context?sessionId=$sessionId", get.path)
            assertEquals("Bearer context-secret", get.getHeader("Authorization"))

            val noop = client.compactContext(config, sessionId)
            assertTrue(noop.ok)
            assertFalse(noop.compacted)
            val post = server.takeRequest()
            assertEquals("POST", post.method)
            assertEquals("/shengtan/compact", post.path)
            assertEquals("Bearer context-secret", post.getHeader("Authorization"))
            assertEquals(sessionId, JSONObject(post.body.readUtf8()).getString("sessionId"))

            val busy = client.compactContext(config, sessionId)
            assertFalse(busy.ok)
            assertEquals("compaction_busy", busy.errorCode)
            assertTrue(busy.errorMessage.contains("等当前回合结束"))
            assertTrue(busy.live)
            assertEquals(18L, busy.elapsedMs)
            assertEquals(477692L, busy.before?.surfaceTokens ?: -1L)
            assertEquals(477692L, busy.after?.surfaceTokens ?: -1L)
        } finally {
            server.shutdown()
        }
    }
}

internal object DshContextControlTestSupport {
    fun parseStatus(text: String): DshContextStatus = DshContextJson.parseStatus(text)
}
