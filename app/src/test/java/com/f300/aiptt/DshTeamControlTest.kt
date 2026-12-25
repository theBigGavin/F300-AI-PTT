package com.f300.aiptt

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** R158: DSH intelligent team collaboration switch response parsing and bridge client. */
class DshTeamControlTest {
    @Test
    fun parsesLiveOnOffOfflineAndUnconfirmedPersistenceStates() {
        val on = DshTeamJson.parse(
            """{"status":"ok","live":true,"enabled":true,"persisted":true,"changed":true,"message":"智能团队协作已开启。当前实时会话的后续步骤可使用共享任务板与子代理协作。"}""",
        )
        assertTrue(on.ok)
        assertTrue(on.live)
        assertEquals(true, on.enabled)
        assertTrue(on.persisted)
        assertTrue(on.changed)
        assertTrue(on.message.contains("共享任务板"))

        val off = DshTeamJson.parse("""{"status":"ok","live":true,"enabled":false,"persisted":true,"changed":false,"message":"智能团队协作已关闭。"}""")
        assertTrue(off.ok)
        assertEquals(false, off.enabled)
        assertFalse(off.changed)

        val unconfirmed = DshTeamJson.parse("""{"status":"ok","live":true,"enabled":false,"persisted":false,"changed":true,"message":"智能团队协作已生效为关闭，但主机暂未确认写入；请稍后重试保存。"}""")
        assertTrue(unconfirmed.ok)
        assertEquals(false, unconfirmed.enabled)
        assertFalse(unconfirmed.persisted)
        assertTrue(unconfirmed.message.contains("暂未确认写入"))

        val offline = DshTeamJson.parse("""{"status":"ok","live":false,"enabled":null,"message":"当前会话未在主机上实时运行，暂时无法读取或切换智能团队协作。"}""")
        assertTrue(offline.ok)
        assertFalse(offline.live)
        assertNull(offline.enabled)
        assertTrue(offline.message.contains("未在主机上实时运行"))
    }

    @Test
    fun parsesErrorsAndRejectsMalformedOrIncompleteSuccess() {
        val unavailable = DshTeamJson.parse("""{"status":"error","error":{"code":"team_unavailable","message":"当前 DSH 未提供智能团队协作服务。"}}""")
        assertFalse(unavailable.ok)
        assertEquals("team_unavailable", unavailable.errorCode)
        assertEquals("当前 DSH 未提供智能团队协作服务。", unavailable.errorMessage)
        assertNull(unavailable.enabled)

        val nonRoot = DshTeamJson.parse("""{"status":"error","error":{"code":"team_lead_required","message":"只有实时会话的根 Agent 可以切换智能团队协作。"}}""")
        assertFalse(nonRoot.ok)
        assertEquals("team_lead_required", nonRoot.errorCode)
        assertTrue(nonRoot.errorMessage.contains("根 Agent"))

        assertFalse(DshTeamJson.parse("not json").ok)
        assertFalse(DshTeamJson.parse("""{"status":"ok","live":true,"message":"缺少状态"}""").ok)
        val httpError = DshTeamJson.errorResponse("""{"error":{"message":"HTTP gateway failed"}}""", "http_502", "无法连接 DSH。")
        assertEquals("http_502", httpError.errorCode)
        assertEquals("HTTP gateway failed", httpError.errorMessage)
        val plain = DshTeamJson.errorResponse("bad gateway", "http_502", "无法连接 DSH。")
        assertEquals("http_502", plain.errorCode)
        assertEquals("无法连接 DSH。", plain.errorMessage)
    }

    @Test
    fun clientGetsAndSetsTeamModeWithBearerAndStructuredErrors() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"ok","live":true,"enabled":true,"persisted":true,"message":"智能团队协作已开启。"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"ok","live":true,"enabled":false,"requested":false,"changed":true,"persisted":false,"message":"智能团队协作已生效为关闭，但主机暂未确认写入；请稍后重试保存。"}"""))
        server.enqueue(MockResponse().setResponseCode(409).setBody("""{"status":"error","error":{"code":"team_lead_required","message":"只有实时会话的根 Agent 可以切换智能团队协作。"}}"""))
        server.start()
        try {
            val config = AppConfig(baseUrl = server.url("/v1").toString().trimEnd('/'), apiKey = "team-secret", model = "dsh-a2ui")
            val client = OpenAiClient()
            val state = client.fetchTeamState(config, "session-00000000-0000-0000-0000-000000000001")
            assertTrue(state.ok)
            assertEquals(true, state.enabled)
            val get = server.takeRequest()
            assertEquals("GET", get.method)
            assertEquals("/shengtan/team?sessionId=session-00000000-0000-0000-0000-000000000001", get.path)
            assertEquals("Bearer team-secret", get.getHeader("Authorization"))

            val switched = client.setTeamEnabled(config, "session-00000000-0000-0000-0000-000000000001", false)
            assertTrue(switched.ok)
            assertEquals(false, switched.enabled)
            assertFalse(switched.persisted)
            assertTrue(switched.changed)
            val post = server.takeRequest()
            assertEquals("POST", post.method)
            assertEquals("/shengtan/team", post.path)
            assertEquals("Bearer team-secret", post.getHeader("Authorization"))
            val payload = JSONObject(post.body.readUtf8())
            assertEquals("session-00000000-0000-0000-0000-000000000001", payload.getString("sessionId"))
            assertEquals(false, payload.getBoolean("enabled"))

            val rejected = client.setTeamEnabled(config, "session-00000000-0000-0000-0000-000000000001", true)
            assertFalse(rejected.ok)
            assertEquals("team_lead_required", rejected.errorCode)
            assertTrue(rejected.errorMessage.contains("根 Agent"))
            assertNull(rejected.enabled)
        } finally {
            server.shutdown()
        }
    }
}
