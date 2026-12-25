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

/** R157: DSH model catalog parsing and bridge client for the F300 model toast menu. */
class DshModelControlTest {
    private val catalogJson = """
        {
          "status":"ok",
          "selection":{"provider":"eyuai","model":"DeepSeek-V4.1-Flash-1214"},
          "effective":{"provider":"eyuai","model":"DeepSeek-V4.1-Flash-1214"},
          "pinned":false,"writable":true,"readOnly":false,
          "catalog":{
            "default":{"provider":"eyuai","model":"DeepSeek-V4.1-Flash-1214"},
            "routableProviders":["eyuai","thinklab","textonly"],
            "groups":[
              {"id":"eyuai","name":"eyuai","models":[{"id":"DeepSeek-V4.1-Flash-1214","name":"DeepSeek-V4.1-Flash-1214"}]},
              {"id":"thinklab","name":"Think Labs","models":[
                {"id":"think-max","name":"Think Max","description":"推理模型","reasoning":{"efforts":[{"id":"low","name":"快速"},{"id":"max","name":"最高","description":"更深推理"}],"defaultEffort":"max"}}
              ]},
              {"id":"textonly","name":"Text Only","models":[{"id":"plain","name":""}]}
            ],
            "failures":[{"id":"offline","name":"Offline Provider","message":"暂时不可用"}]
          }
        }
    """.trimIndent()

    @Test
    fun parsesCatalogGroupsEffortsFailuresAndCurrentSelection() {
        val response = DshModelJson.parseCatalogResponse(catalogJson)
        assertTrue(response.ok)
        val catalog = response.catalog
        assertNotNull(catalog)
        catalog!!
        assertTrue(catalog.writable)
        assertFalse(catalog.pinned)
        assertFalse(catalog.readOnly)
        assertEquals(DshModelSelection("eyuai", "DeepSeek-V4.1-Flash-1214"), catalog.selection)
        assertEquals(listOf("eyuai", "Think Labs", "Text Only"), catalog.choices.map { it.providerName })
        assertEquals(3, catalog.choices.size)
        val think = catalog.find("thinklab", "think-max")!!
        assertEquals("think-max", think.id)
        assertEquals("推理模型", think.description)
        assertTrue(think.supportsEffort)
        assertEquals("max", think.defaultEffort)
        assertEquals(listOf("快速", "最高"), think.efforts.map { it.label })
        assertEquals("更深推理", think.effort("max")?.description)
        val plain = catalog.find("textonly", "plain")!!
        assertEquals("plain", plain.label)
        assertFalse(plain.supportsEffort)
        assertEquals("eyuai / DeepSeek-V4.1-Flash-1214", catalog.describe())
        assertEquals("Think Labs / Think Max · 推理 最高", catalog.describe(DshModelSelection("thinklab", "think-max", "max")))
        assertTrue(catalog.isCurrent(catalog.choices.first()))
        assertFalse(catalog.isCurrent(think))
        assertEquals(listOf("offline"), catalog.failures.map { it.id })
        assertEquals("暂时不可用", catalog.failures.first().message)
        val switched = catalog.withSelection(DshModelSelection("thinklab", "think-max", "max"))
        assertEquals("Think Labs / Think Max · 推理 最高", switched.describe())
        assertTrue(switched.isCurrent(think))
        assertEquals("withSelection must not mutate the original catalog", "eyuai / DeepSeek-V4.1-Flash-1214", catalog.describe())
    }

    @Test
    fun reportsReadOnlyPinnedAndMalformedCatalogResponsesHonestly() {
        val pinned = DshModelJson.parseCatalogResponse(
            """{"status":"ok","selection":{"provider":"a","model":"m1"},"effective":{"provider":"pinned","model":"p2","reasoningEffort":"high"},"pinned":true,"writable":false,"readOnly":true,"catalog":{"groups":[],"failures":[]}}""",
        )
        assertTrue(pinned.ok)
        val catalog = pinned.catalog!!
        assertTrue(catalog.pinned)
        assertFalse(catalog.writable)
        assertTrue(catalog.readOnly)
        assertEquals("pinned / p2 · 推理 high", catalog.describe(catalog.effective))
        assertEquals("a / m1", catalog.describe())
        assertTrue(catalog.choices.isEmpty())

        val error = DshModelJson.parseCatalogResponse("""{"status":"error","error":{"code":"models_unavailable","message":"DSH 暂时无法读取模型目录"}}""")
        assertFalse(error.ok)
        assertEquals("models_unavailable", error.errorCode)
        assertEquals("DSH 暂时无法读取模型目录", error.errorMessage)
        assertFalse(DshModelJson.parseCatalogResponse("not json").ok)
        assertFalse(DshModelJson.parseCatalogResponse("""{"status":"ok"}""").ok)
        assertFalse(DshModelJson.parseCatalogResponse("""{"status":"ok","catalog":{"groups":[]}}""").ok)
    }

    @Test
    fun parsesSwitchSuccessAndFailureWithoutClaimingSuccess() {
        val ok = DshModelJson.parseSwitchResponse(
            """{"status":"ok","selection":{"provider":"thinklab","model":"think-max","reasoningEffort":"max"},"effective":{"provider":"thinklab","model":"think-max","reasoningEffort":"max"},"writable":true,"pinned":false,"readOnly":false,"message":"已切换模型：Think Labs / Think Max（推理强度 最高）。下一次语音对话生效。"}""",
        )
        assertTrue(ok.ok)
        assertEquals(DshModelSelection("thinklab", "think-max", "max"), ok.selection)
        assertEquals(ok.selection, ok.effective)
        assertTrue(ok.message.contains("下一次语音对话生效"))
        val failed = DshModelJson.parseSwitchResponse("""{"status":"error","error":{"code":"model_save_failed","message":"保存模型选择失败"}}""")
        assertFalse(failed.ok)
        assertEquals("model_save_failed", failed.errorCode)
        assertEquals("保存模型选择失败", failed.errorMessage)
        assertNull(failed.selection)
        assertTrue(failed.message.isEmpty())
        assertFalse(DshModelJson.parseSwitchResponse("""{"status":"ok","message":"已切换"}""").ok)
        assertFalse(DshModelJson.parseSwitchResponse("garbage").ok)
    }

    @Test
    fun clientReadsCatalogAndSwitchesThroughBridgeWithBearer() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody(catalogJson))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"ok","selection":{"provider":"thinklab","model":"think-max","reasoningEffort":"max"},"effective":{"provider":"thinklab","model":"think-max","reasoningEffort":"max"},"writable":true,"pinned":false,"readOnly":false,"message":"已切换模型：Think Labs / Think Max（推理强度 最高）。下一次语音对话生效。"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"ok","selection":{"provider":"eyuai","model":"DeepSeek-V4.1-Flash-1214"},"effective":{"provider":"eyuai","model":"DeepSeek-V4.1-Flash-1214"},"writable":true,"pinned":false,"readOnly":false,"message":"已切换模型：eyuai / DeepSeek-V4.1-Flash-1214。下一次语音对话生效。"}"""))
        server.enqueue(MockResponse().setResponseCode(409).setBody("""{"status":"error","error":{"code":"model_route_pinned","message":"桥接已固定模型路由，无法切换。"}}"""))
        server.start()
        try {
            val config = AppConfig(baseUrl = server.url("/v1").toString().trimEnd('/'), apiKey = "model-secret", model = "dsh-a2ui")
            val client = OpenAiClient()
            val catalog = client.fetchModelCatalog(config)
            assertTrue(catalog.ok)
            val get = server.takeRequest()
            assertEquals("GET", get.method)
            assertEquals("/shengtan/models", get.path)
            assertEquals("Bearer model-secret", get.getHeader("Authorization"))

            val switched = client.switchModel(config, "thinklab", "think-max", "max")
            assertTrue(switched.ok)
            val post = server.takeRequest()
            assertEquals("POST", post.method)
            assertEquals("/shengtan/model", post.path)
            assertEquals("Bearer model-secret", post.getHeader("Authorization"))
            val body = JSONObject(post.body.readUtf8())
            assertEquals("thinklab", body.getString("provider"))
            assertEquals("think-max", body.getString("model"))
            assertEquals("max", body.getString("reasoningEffort"))
            assertEquals(DshModelSelection("thinklab", "think-max", "max"), switched.selection)

            val plain = client.switchModel(config, "eyuai", "DeepSeek-V4.1-Flash-1214")
            assertTrue(plain.ok)
            val plainBody = JSONObject(server.takeRequest().body.readUtf8())
            assertEquals("eyuai", plainBody.getString("provider"))
            assertFalse(plainBody.has("reasoningEffort"))

            val denied = client.switchModel(config, "eyuai", "DeepSeek-V4.1-Flash-1214")
            assertFalse(denied.ok)
            assertEquals("model_route_pinned", denied.errorCode)
            assertEquals("桥接已固定模型路由，无法切换。", denied.errorMessage)
            assertNull(denied.selection)
        } finally {
            server.shutdown()
        }
    }
}
