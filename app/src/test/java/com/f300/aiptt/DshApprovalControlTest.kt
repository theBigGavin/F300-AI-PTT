package com.f300.aiptt

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** R172: official gateway tool-approval relay models, privacy wording and one-shot client calls. */
class DshApprovalControlTest {
    @Test
    fun parsesPendingApprovalsAndSafeConfirmationCopy() {
        val list = DshApprovalJson.parseList("""{"status":"ok","channelReady":true,"live":true,"pending":[{"eventId":"event-1","toolName":"pwsh","callId":"call-9","reason":"需要写入工作区外文件","receivedAt":1234},{"eventId":"","toolName":"bad"},{"eventId":"event-2","toolName":"bash","callId":"","reason":"","receivedAt":0}],"message":"ok"}""")
        assertTrue(list.ok)
        assertTrue(list.channelReady)
        assertEquals(2, list.pending.size)
        assertEquals("pwsh", list.pending[0].toolName)
        assertEquals("call-9", list.pending[0].callId)
        assertEquals("需要写入工作区外文件", list.pending[0].reason)
        assertEquals(1234L, list.pending[0].receivedAt)
        assertEquals("主机未提供审批说明", DshApprovalFormat.reason(list.pending[1]))
        assertEquals("工具：pwsh", DshApprovalFormat.menuLabel(list.pending[0]))
        val allow = DshApprovalFormat.allowMessage(list.pending[0])
        assertTrue(allow.contains("允许一次"))
        assertTrue(allow.contains("只批准这一次具体工具调用"))
        assertTrue(allow.contains("不会更改权限预设"))
        assertTrue(allow.contains("任意一端先答生效"))
        val reject = DshApprovalFormat.rejectMessage(list.pending[0])
        assertTrue(reject.contains("拒绝后此次调用不会执行"))
        assertFalse(reject.contains("不会更改权限预设。\n"))
    }

    @Test
    fun parsesConfirmedDecisionAndUncertainFailureStates() {
        val ok = DshApprovalJson.parseDecision("""{"status":"ok","eventId":"event-1","decision":"allowed-once","confirmed":true,"message":"已提交「允许一次」，由 DSH 网关结算；其他客户端将自动收卡。"}""")
        assertTrue(ok.ok)
        assertTrue(ok.confirmed)
        assertEquals("allowed-once", ok.decision)
        assertTrue(ok.message.contains("自动收卡"))
        val late = DshApprovalJson.parseDecision("""{"status":"error","error":{"code":"approval_not_pending","message":"该审批已由桌面或其他客户端处理、已取消，或不属于当前会话。"},"eventId":"event-1"}""")
        assertFalse(late.ok)
        assertFalse(late.confirmed)
        assertEquals("approval_not_pending", late.errorCode)
        assertTrue(late.errorMessage.contains("桌面"))
        val uncertain = DshApprovalJson.errorDecision("""{"status":"error","error":{"code":"approval_unconfirmed","message":"审批提交结果未确认，未自动重试。"}}""", "http_503", "fallback")
        assertEquals("approval_unconfirmed", uncertain.errorCode)
        assertTrue(uncertain.errorMessage.contains("未自动重试"))
        assertFalse(DshApprovalJson.parseDecision("not-json").ok)
        assertFalse(DshApprovalJson.parseList("nope").ok)
    }

    @Test
    fun clientUsesBearerForListAndSingleNonRetriedDecisionPost() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"ok","channelReady":true,"pending":[{"eventId":"event-1","toolName":"pwsh","callId":"call-1","reason":"工作区外写入","receivedAt":123}],"message":"待处理"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"ok","eventId":"event-1","decision":"allowed-once","confirmed":true,"message":"已提交「允许一次」，由 DSH 网关结算。"}"""))
        server.enqueue(MockResponse().setResponseCode(409).setBody("""{"status":"error","error":{"code":"approval_not_pending","message":"该审批已由桌面或其他客户端处理。"}}"""))
        server.start()
        try {
            val sid = "session-c97d40ae-f91b-4677-a3f1-f78f0fb6dcaf"
            val cfg = AppConfig(baseUrl = server.url("/v1").toString().trimEnd('/'), apiKey = "approval-secret", model = "dsh-a2ui")
            val client = OpenAiClient()
            val list = client.fetchPendingApprovals(cfg, sid)
            assertTrue(list.ok && list.channelReady)
            assertEquals("event-1", list.pending.single().eventId)
            val get = server.takeRequest()
            assertEquals("GET", get.method)
            assertEquals("/shengtan/approvals?sessionId=$sid", get.path)
            assertEquals("Bearer approval-secret", get.getHeader("Authorization"))
            val accepted = client.respondToApproval(cfg, sid, "event-1", "allowed-once")
            assertTrue(accepted.ok && accepted.confirmed)
            val post = server.takeRequest()
            assertEquals("POST", post.method)
            assertEquals("/shengtan/approval", post.path)
            assertEquals("Bearer approval-secret", post.getHeader("Authorization"))
            val payload = JSONObject(post.body.readUtf8())
            assertEquals(sid, payload.getString("sessionId"))
            assertEquals("event-1", payload.getString("eventId"))
            assertEquals("allowed-once", payload.getString("decision"))
            val late = client.respondToApproval(cfg, sid, "event-1", "allowed-once")
            assertFalse(late.ok)
            assertEquals("approval_not_pending", late.errorCode)
            assertFalse(client.respondToApproval(cfg, sid, "event-1", "always").ok)
        } finally {
            server.shutdown()
        }
    }
}
