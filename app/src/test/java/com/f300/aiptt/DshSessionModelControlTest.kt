package com.f300.aiptt

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** R163: live-session-scoped DSH model choice, independent from the global default. */
class DshSessionModelControlTest {
    @Test
    fun parsesCurrentSessionChoiceNoRecordOfflineAndErrorsWithActualState() {
        val live = DshSessionModelJson.parse("""{"status":"ok","live":true,"selection":{"provider":"eyuai","model":"DeepSeek-V4.1-Flash-1214"},"message":"已读取当前实时会话的模型选择。"}""")
        assertTrue(live.ok)
        assertTrue(live.live)
        assertEquals(DshModelSelection("eyuai", "DeepSeek-V4.1-Flash-1214"), live.selection)
        assertEquals("", live.selection?.reasoningEffort)
        val unrecorded = DshSessionModelJson.parse("""{"status":"ok","live":true,"selection":null,"message":"当前会话尚未记录模型选择。"}""")
        assertTrue(unrecorded.ok)
        assertTrue(unrecorded.live)
        assertNull(unrecorded.selection)
        val offline = DshSessionModelJson.parse("""{"status":"ok","live":false,"selection":null,"message":"当前会话未在主机上实时运行。"}""")
        assertTrue(offline.ok)
        assertFalse(offline.live)
        assertNull(offline.selection)
        val failed = DshSessionModelJson.parse("""{"status":"error","error":{"code":"session_model_unconfirmed","message":"切换实时会话模型失败，请刷新会话模型状态后重试。"},"selection":{"provider":"other","model":"ghost"},"previous":{"provider":"eyuai","model":"DeepSeek-V4.1-Flash-1214"}}""")
        assertFalse(failed.ok)
        assertEquals("session_model_unconfirmed", failed.errorCode)
        assertTrue(failed.errorMessage.contains("刷新"))
        assertEquals("other", failed.selection?.provider)
        assertEquals("ghost", failed.selection?.model)
        assertEquals("eyuai", failed.previous?.provider)
        assertFalse(DshSessionModelJson.parse("not json").ok)
        val http = DshSessionModelJson.errorResponse("""{"status":"error","error":{"code":"agent_not_live","message":"当前会话未实时运行。"}}""", "http_409", "fallback")
        assertEquals("agent_not_live", http.errorCode)
        assertEquals("当前会话未实时运行。", http.errorMessage)
    }

    @Test
    fun labelsSessionChoiceFromCatalogWithRawIdFallbackAndEffort() {
        val think = DshModelChoice(
            providerId = "thinklab", providerName = "Think Labs", id = "think-max", name = "Think Max",
            efforts = listOf(DshReasoningEffort("low", "快速"), DshReasoningEffort("max", "最高")), defaultEffort = "max",
        )
        val catalog = DshModelCatalog(
            selection = DshModelSelection("eyuai", "DeepSeek-V4.1-Flash-1214"),
            effective = null, writable = true, pinned = false, readOnly = false,
            groups = listOf(listOf(think)),
        )
        assertEquals("Think Labs / Think Max · 推理 最高", DshModelSelection("thinklab", "think-max", "max").sessionLabel(catalog))
        assertEquals("Think Labs / Think Max", DshModelSelection("thinklab", "think-max").sessionLabel(catalog))
        assertEquals("unknown / model-x", DshModelSelection("unknown", "model-x").sessionLabel(catalog))
        assertEquals("unknown / model-x · 推理 deep", DshModelSelection("unknown", "model-x", "deep").sessionLabel(null))
    }

    @Test
    fun clientReadsAndSelectsOnlySessionModelWithBearerAndPayload() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"ok","live":true,"selection":{"provider":"eyuai","model":"DeepSeek-V4.1-Flash-1214"},"message":"已读取当前实时会话的模型选择。"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"ok","live":true,"selection":{"provider":"tokvault","model":"DeepSeek-V4.1-Flash-1214"},"previous":{"provider":"eyuai","model":"DeepSeek-V4.1-Flash-1214"},"changed":true,"message":"当前实时会话模型已切换为 tokvault.stream / DeepSeek-V4.1-Flash-1214。仅影响该会话后续步骤，全局默认模型未改变。"}"""))
        server.enqueue(MockResponse().setResponseCode(503).setBody("""{"status":"error","error":{"code":"session_model_unconfirmed","message":"切换实时会话模型失败，请刷新会话模型状态后重试。"},"selection":{"provider":"other","model":"ghost"},"previous":{"provider":"tokvault","model":"DeepSeek-V4.1-Flash-1214"}}"""))
        server.start()
        try {
            val config = AppConfig(baseUrl = server.url("/v1").toString().trimEnd('/'), apiKey = "session-model-secret", model = "dsh-a2ui")
            val client = OpenAiClient()
            val sid = "session-c97d40ae-f91b-4677-a3f1-f78f0fb6dcaf"
            val state = client.fetchSessionModel(config, sid)
            assertTrue(state.ok)
            assertEquals("eyuai", state.selection?.provider)
            val get = server.takeRequest()
            assertEquals("GET", get.method)
            assertEquals("/shengtan/session-model?sessionId=$sid", get.path)
            assertEquals("Bearer session-model-secret", get.getHeader("Authorization"))

            val switched = client.switchSessionModel(config, sid, "tokvault", "DeepSeek-V4.1-Flash-1214")
            assertTrue(switched.ok)
            assertTrue(switched.changed)
            assertEquals("tokvault", switched.selection?.provider)
            assertTrue(switched.message.contains("全局默认模型未改变"))
            val post = server.takeRequest()
            assertEquals("POST", post.method)
            assertEquals("/shengtan/session-model", post.path)
            assertEquals("Bearer session-model-secret", post.getHeader("Authorization"))
            val payload = JSONObject(post.body.readUtf8())
            assertEquals(sid, payload.getString("sessionId"))
            assertEquals("tokvault", payload.getString("provider"))
            assertEquals("DeepSeek-V4.1-Flash-1214", payload.getString("model"))
            assertFalse(payload.has("reasoningEffort"))

            val unconfirmed = client.switchSessionModel(config, sid, "tokvault", "DeepSeek-V4.1-Flash-1214")
            assertFalse(unconfirmed.ok)
            assertEquals("session_model_unconfirmed", unconfirmed.errorCode)
            assertEquals("other", unconfirmed.selection?.provider)
            assertEquals("ghost", unconfirmed.selection?.model)
        } finally {
            server.shutdown()
        }
    }
}
