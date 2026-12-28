package com.f300.aiptt

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** R192: concurrent official follow stream + official prompt receipt, entirely synthetic local HTTP. */
class DshOfficialVoiceTurnTest {
    private val sid = "session-00000000-0000-0000-0000-000000000192"
    private val snap = """{"official":"session/follow","sessionId":"$sid","frame":{"type":"snapshot","header":{"id":"$sid"},"cursor":10,"hasMore":false,"records":[{"type":"event","event":{"type":"assistant/message","seq":9,"time":1,"data":{"message":{"role":"assistant","content":[{"type":"text","text":"之前的旧回复不能当成本轮"}]}}}}],"projections":{"values":{}},"assistantStream":{"revision":0}}}"""
    private val userDelta = """{"official":"session/follow","sessionId":"$sid","frame":{"type":"event","event":{"type":"user/message","seq":11,"time":2,"data":{"role":"user","source":{"kind":"user","rpcId":"req-192"},"content":[{"type":"text","text":"合成语音输入"}]}}}}"""
    private val assistantDelta = """{"official":"session/follow","sessionId":"$sid","frame":{"type":"event","event":{"type":"assistant/message","seq":12,"time":3,"data":{"turn":1,"message":{"role":"assistant","content":[{"type":"text","text":"稍微等一下，我看一下。"}]}}}}}"""
    private val finalDelta = """{"official":"session/follow","sessionId":"$sid","frame":{"type":"event","event":{"type":"assistant/message","seq":13,"time":4,"data":{"turn":1,"message":{"role":"assistant","content":[{"type":"reasoning","text":"不播报的推理"},{"type":"text","text":"来自官方事件的最终合成回复"}]}}}}}"""
    private val endDelta = """{"official":"session/follow","sessionId":"$sid","frame":{"type":"event","event":{"type":"turn/end","seq":14,"time":5,"data":{"turn":1,"reason":{"kind":"completed"}}}}}"""

    private fun server(promptResponse: String, promptCode: Int = 200): Pair<MockWebServer, MutableList<RecordedRequest>> {
        val requests = ArrayList<RecordedRequest>()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                synchronized(requests) { requests.add(request) }
                return if (request.method == "GET" && request.path?.startsWith("/shengtan/official/events?sessionId=") == true) {
                    MockResponse().setResponseCode(200).setHeader("Content-Type", "application/x-ndjson").setBody(snap + "\n" + userDelta + "\n" + assistantDelta + "\n" + finalDelta + "\n" + endDelta + "\n")
                } else if (request.method == "POST" && request.path == "/shengtan/official/prompt") {
                    MockResponse().setResponseCode(promptCode).setHeader("Content-Type", "application/json").setBody(promptResponse)
                } else MockResponse().setResponseCode(404)
            }
        }
        server.start()
        return server to requests
    }

    @Test fun opensFollowThenSubmitsQueuePromptAndReturnsOnlyNewOfficialAssistantText() {
        val accepted = """{"status":"ok","requestId":"req-192","sessionId":"$sid","accepted":true}"""
        val (server, requests) = server(accepted)
        try {
            val cfg = AppConfig(baseUrl = server.url("/v1").toString().trimEnd('/'), apiKey = "official-voice-secret", model = "dsh-a2ui")
            val result = DshOfficialVoiceTurn(DshOfficialSessionClient()).execute(cfg, sid, "合成语音输入")
            assertTrue(result.errorMessage, result.ok)
            assertEquals("来自官方事件的最终合成回复", result.reply)
            assertFalse(result.reply.contains("之前的旧回复"))
            assertFalse(result.reply.contains("不播报的推理"))
            assertFalse(result.reply.contains("稍微等一下"))
            assertEquals(2, requests.size)
            val get = requests.firstOrNull { it.method == "GET" }!!
            val post = requests.firstOrNull { it.method == "POST" }!!
            assertEquals("/shengtan/official/events?sessionId=$sid", get.path)
            assertEquals("Bearer official-voice-secret", get.getHeader("Authorization"))
            assertEquals("/shengtan/official/prompt", post.path)
            assertEquals("Bearer official-voice-secret", post.getHeader("Authorization"))
            val sent = JSONObject(post.body.readUtf8())
            assertEquals(sid, sent.getString("sessionId"))
            assertEquals("合成语音输入", sent.getString("text"))
            assertEquals("queue", sent.getString("mode"))
        } finally { server.shutdown() }
    }

    @Test fun rejectedPromptIsReportedAndNeverFallsBackOrReturnsQueuedAssistantText() {
        val rejected = """{"status":"error","error":{"code":"official_session_not_live","message":"只能向当前实时打开的桌面会话提交语音输入。"}}"""
        val (server, requests) = server(rejected, 409)
        try {
            val cfg = AppConfig(baseUrl = server.url("/v1").toString().trimEnd('/'), apiKey = "secret", model = "dsh-a2ui")
            val result = DshOfficialVoiceTurn(DshOfficialSessionClient()).execute(cfg, sid, "合成语音输入")
            assertFalse(result.ok)
            assertEquals("", result.reply)
            assertEquals("official_turn_unavailable", result.errorCode)
            assertTrue(result.errorMessage.contains("只能向当前实时打开的桌面会话提交语音输入"))
            assertTrue(requests.any { it.method == "POST" })
        } finally { server.shutdown() }
    }
}
