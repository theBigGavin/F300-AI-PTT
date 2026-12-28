package com.f300.aiptt

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** R190: official prompt receipt + event transport against a local mock HTTP server. */
class DshOfficialSessionClientTest {
    @Test fun promptCarriesBearerSessionTextQueueAndRequiresMatchingReceipt() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"ok","requestId":"req-1","sessionId":"session-a","accepted":true}"""))
        server.enqueue(MockResponse().setResponseCode(409).setBody("""{"status":"error","error":{"code":"official_session_not_live","message":"只能提交实时会话。"}}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"ok","requestId":"req-other","sessionId":"session-b","accepted":true}"""))
        server.start()
        try {
            val cfg = AppConfig(baseUrl = server.url("/v1").toString().trimEnd('/'), apiKey = "official-secret", model = "dsh-a2ui")
            val client = DshOfficialSessionClient()
            val ok = client.prompt(cfg, "session-a", "语音输入")
            assertTrue(ok.ok)
            assertEquals("req-1", ok.requestId)
            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/shengtan/official/prompt", request.path)
            assertEquals("Bearer official-secret", request.getHeader("Authorization"))
            val body = JSONObject(request.body.readUtf8())
            assertEquals("session-a", body.getString("sessionId"))
            assertEquals("语音输入", body.getString("text"))
            assertEquals("queue", body.getString("mode"))
            assertFalse(body.has("mode") && body.getString("mode") != "queue")
            val denied = client.prompt(cfg, "session-a", "第二条")
            assertFalse(denied.ok)
            assertEquals("official_session_not_live", denied.errorCode)
            assertEquals("只能提交实时会话。", denied.errorMessage)
            server.takeRequest()
            assertFalse(client.prompt(cfg, "session-a", "第三条").ok)
            assertFalse(client.prompt(cfg, "", "空会话").ok)
            assertFalse(client.prompt(cfg, "session-a", "  ").ok)
        } finally { server.shutdown() }
    }

    @Test fun eventsForwardsOfficialFramesInOrderAndReportsCleanEnd() {
        val server = MockWebServer()
        val snap = """{"official":"session/follow","sessionId":"session-a","frame":{"type":"snapshot","header":{"id":"session-a"},"cursor":1,"hasMore":false,"records":[{"type":"event","event":{"type":"user/message","seq":1,"time":10,"data":{"role":"user","source":{"kind":"user"},"content":[{"type":"text","text":"桌面消息"}]}}}],"projections":{"values":{}},"assistantStream":{"revision":0}}}"""
        val delta = """{"official":"session/follow","sessionId":"session-a","frame":{"type":"event","event":{"type":"assistant/message","seq":2,"time":11,"data":{"message":{"role":"assistant","content":[{"type":"text","text":"官方回复"}]}}}}}"""
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "application/x-ndjson; charset=utf-8").setBody(snap + "\n" + delta + "\n"))
        server.start()
        try {
            val cfg = AppConfig(baseUrl = server.url("/v1").toString().trimEnd('/'), apiKey = "stream-secret", model = "dsh-a2ui")
            val snapshots = ArrayList<DshOfficialSnapshot>()
            val deltas = ArrayList<DshOfficialDelta>()
            var ended = false
            var failure: Throwable? = null
            DshOfficialSessionClient().events(cfg, "session-a", { s, d -> if (s != null) snapshots.add(s); if (d != null) deltas.add(d) }, { e -> ended = true; failure = e })
            assertTrue(ended)
            assertNull(failure)
            assertEquals(1, snapshots.size)
            assertEquals(1, deltas.size)
            assertEquals("event", deltas.single().frameType)
            assertTrue(DshOfficialProtocol.visible(snapshots.single().records + listOfNotNull(deltas.single().record)).map { it.text } == listOf("桌面消息", "官方回复"))
            val request = server.takeRequest()
            assertEquals("GET", request.method)
            assertEquals("/shengtan/official/events?sessionId=session-a", request.path)
            assertEquals("Bearer stream-secret", request.getHeader("Authorization"))
            assertEquals("application/x-ndjson", request.getHeader("Accept"))
        } finally { server.shutdown() }
    }

    @Test fun errorFramesAreReportedNotDisplayedAsText() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "application/x-ndjson").setBody("""{"official":"session/follow","sessionId":"session-a","error":{"code":"stream_unavailable"}}""" + "\n"))
        server.enqueue(MockResponse().setResponseCode(409).setBody("""{"status":"error"}"""))
        server.start()
        try {
            val cfg = AppConfig(baseUrl = server.url("/v1").toString().trimEnd('/'), apiKey = "secret", model = "m")
            val client = DshOfficialSessionClient()
            var failure: Throwable? = null
            var frames = 0
            client.events(cfg, "session-a", { _, _ -> frames++ }, { e -> failure = e })
            assertEquals(0, frames)
            assertTrue(failure is java.io.IOException)
            failure = null
            client.events(cfg, "session-a", { _, _ -> frames++ }, { e -> failure = e })
            assertTrue(failure is java.io.IOException)
            assertEquals(0, frames)
        } finally { server.shutdown() }
    }
}
