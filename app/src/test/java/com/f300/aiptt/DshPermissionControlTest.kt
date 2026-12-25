package com.f300.aiptt

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** R160: DSH permission preset status, Chinese policy labels and live-session switching. */
class DshPermissionControlTest {
    private val optionsJson = """
        [
          {"value":"read-only","name":"read-only","sandbox":"read-only","approval":"ask"},
          {"value":"workspace-write","name":"workspace-write","description":"Write inside workspace","sandbox":"workspace-write","approval":"ask"},
          {"value":"danger-full-access","name":"danger-full-access","sandbox":"danger-full-access","approval":"never"}
        ]
    """.trimIndent()
    private val dangerJson = """{"value":"danger-full-access","name":"danger-full-access","sandbox":"danger-full-access","approval":"never"}"""
    private val statusJson = """{"status":"ok","live":true,"available":true,"currentValue":"danger-full-access","currentOption":$dangerJson,"options":$optionsJson,"defaultPreset":"danger-full-access","message":"当前权限预设：danger-full-access。"}"""

    @Test
    fun parsesCatalogAndCurrentPresetWithChinesePolicyLabels() {
        val state = DshPermissionJson.parse(statusJson)
        assertTrue(state.ok)
        assertTrue(state.live)
        assertTrue(state.available)
        assertEquals("danger-full-access", state.currentValue)
        assertEquals("danger-full-access", state.currentOption?.sandbox)
        assertEquals("never", state.currentOption?.approval)
        assertEquals(listOf("read-only", "workspace-write", "danger-full-access"), state.options.map { it.value })
        assertEquals("danger-full-access", state.defaultPreset)
        val ro = state.options[0]
        val ww = state.options[1]
        val danger = state.options[2]
        assertEquals("只读模式", DshPermissionFormat.label("read-only", ro))
        assertEquals("工作区可写", DshPermissionFormat.label("workspace-write", ww))
        assertEquals("完全访问（高风险）", DshPermissionFormat.label("danger-full-access", danger))
        assertEquals("只读沙箱 · 敏感操作需审批", DshPermissionFormat.policy("read-only", ro))
        assertEquals("仅工作区可写 · 敏感操作需审批", DshPermissionFormat.policy("workspace-write", ww))
        assertEquals("完全文件访问 · 无需审批 · 高风险", DshPermissionFormat.policy("danger-full-access", danger))
        assertEquals("完全文件访问 · 无需审批 · 高风险", DshPermissionFormat.menuHint(danger))
        assertEquals("自动审查", DshPermissionFormat.label("auto", DshPermissionOption("auto", "auto")))
        assertEquals("由 DSH 自动审查当前会话操作", DshPermissionFormat.policy("auto"))
        assertEquals("自定义权限", DshPermissionFormat.label("custom"))
        assertEquals("当前有效值未匹配任何预设", DshPermissionFormat.policy("custom"))
        assertEquals("当前：完全访问（高风险） · 无需审批", DshPermissionFormat.rowLine(state))
        assertEquals("当前：只读模式 · 敏感操作需审批", DshPermissionFormat.rowLine(state.copy(currentValue = "read-only")))
        assertEquals("当前：工作区可写 · 越界操作需审批", DshPermissionFormat.rowLine(state.copy(currentValue = "workspace-write")))
        assertEquals("当前：自动审查 · 仅当前实时会话可用", DshPermissionFormat.rowLine(state.copy(currentValue = "auto")))
        assertEquals("当前：自定义权限 · 未匹配任何预设", DshPermissionFormat.rowLine(state.copy(currentValue = "custom")))
        assertEquals("当前：自定义预设 · 特殊沙箱 · 审批策略 custom", DshPermissionFormat.rowLine(
            state.copy(currentValue = "special", currentOption = DshPermissionOption("special", "自定义预设", sandbox = "特殊沙箱", approval = "custom")),
        ))
        assertTrue(DshPermissionFormat.isHighRisk("danger-full-access"))
        assertFalse(DshPermissionFormat.isHighRisk("read-only"))
    }

    @Test
    fun parsesOfflineSameNoopAndFailureWithActualHostState() {
        val offline = DshPermissionJson.parse("""{"status":"ok","live":false,"available":true,"currentValue":null,"currentOption":null,"options":$optionsJson,"message":"当前会话未在主机上实时运行。"}""")
        assertTrue(offline.ok)
        assertFalse(offline.live)
        assertEquals("", offline.currentValue)
        assertNull(offline.currentOption)
        assertEquals(3, offline.options.size)
        assertEquals("当前会话未实时运行 · 无法读取或切换权限", DshPermissionFormat.rowLine(offline))

        val same = DshPermissionJson.parse("""{"status":"ok","live":true,"currentValue":"danger-full-access","currentOption":$dangerJson,"options":$optionsJson,"requested":"danger-full-access","changed":false,"message":"当前已是权限预设「danger-full-access」，未重复写入。"}""")
        assertTrue(same.ok)
        assertTrue(same.live)
        assertFalse(same.changed)
        assertEquals("danger-full-access", same.requested)
        assertTrue(same.message.contains("未重复写入"))

        val failed = DshPermissionJson.parse("""{"status":"error","error":{"code":"permission_switch_failed","message":"切换权限预设失败；当前会话权限为「workspace-write」，请核对后重试。"},"live":true,"currentValue":"workspace-write","currentOption":{"value":"workspace-write","name":"workspace-write","sandbox":"workspace-write","approval":"ask"},"options":$optionsJson,"requested":"read-only","before":"danger-full-access"}""")
        assertFalse(failed.ok)
        assertTrue(failed.live)
        assertEquals("permission_switch_failed", failed.errorCode)
        assertTrue(failed.errorMessage.contains("workspace-write"))
        assertEquals("workspace-write", failed.currentValue)
        assertEquals("ask", failed.currentOption?.approval)
        assertEquals("read-only", failed.requested)
        assertEquals(3, failed.options.size)

        val partial = DshPermissionJson.parse("""{"status":"error","error":{"code":"permission_state_unconfirmed","message":"DSH 报告切换异常，但当前读取到权限为「read-only」，请刷新核对后重试。"},"live":true,"currentValue":"read-only","currentOption":{"value":"read-only","name":"read-only","sandbox":"read-only","approval":"ask"},"options":$optionsJson,"requested":"read-only","before":"danger-full-access"}""")
        assertFalse(partial.ok)
        assertEquals("permission_state_unconfirmed", partial.errorCode)
        assertEquals("read-only", partial.currentValue)
        assertFalse(DshPermissionJson.parse("not json").ok)
        assertFalse(DshPermissionJson.parse("""{"status":"ok","live":true,"options":[]}""").ok)
        val http = DshPermissionJson.errorResponse("""{"status":"error","error":{"code":"permissions_unavailable","message":"DSH 权限预设目录暂时不可用。"}}""", "http_503", "fallback")
        assertEquals("permissions_unavailable", http.errorCode)
        assertEquals("DSH 权限预设目录暂时不可用。", http.errorMessage)
    }

    @Test
    fun clientReadsAndSwitchesPermissionPresetsThroughBridge() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody(statusJson))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"ok","live":true,"currentValue":"read-only","currentOption":{"value":"read-only","name":"read-only","sandbox":"read-only","approval":"ask"},"options":$optionsJson,"requested":"read-only","changed":true,"message":"权限预设已切换为「read-only」，仅对当前实时会话生效。"}"""))
        server.enqueue(MockResponse().setResponseCode(503).setBody("""{"status":"error","error":{"code":"permission_state_unconfirmed","message":"DSH 报告切换异常，但当前读取到权限为「read-only」，请刷新核对后重试。"},"live":true,"currentValue":"read-only","currentOption":{"value":"read-only","name":"read-only","sandbox":"read-only","approval":"ask"},"options":$optionsJson,"requested":"read-only","before":"danger-full-access"}"""))
        server.start()
        try {
            val config = AppConfig(baseUrl = server.url("/v1").toString().trimEnd('/'), apiKey = "permission-secret", model = "dsh-a2ui")
            val client = OpenAiClient()
            val sessionId = "session-c97d40ae-f91b-4677-a3f1-f78f0fb6dcaf"
            val state = client.fetchPermissionState(config, sessionId)
            assertTrue(state.ok)
            assertEquals("danger-full-access", state.currentValue)
            val get = server.takeRequest()
            assertEquals("GET", get.method)
            assertEquals("/shengtan/permissions?sessionId=$sessionId", get.path)
            assertEquals("Bearer permission-secret", get.getHeader("Authorization"))

            val switched = client.switchPermissionPreset(config, sessionId, "read-only")
            assertTrue(switched.ok)
            assertTrue(switched.changed)
            assertEquals("read-only", switched.currentValue)
            assertTrue(switched.message.contains("仅对当前实时会话生效"))
            val post = server.takeRequest()
            assertEquals("POST", post.method)
            assertEquals("/shengtan/permission", post.path)
            assertEquals("Bearer permission-secret", post.getHeader("Authorization"))
            val payload = JSONObject(post.body.readUtf8())
            assertEquals(sessionId, payload.getString("sessionId"))
            assertEquals("read-only", payload.getString("preset"))

            val partial = client.switchPermissionPreset(config, sessionId, "read-only")
            assertFalse(partial.ok)
            assertEquals("permission_state_unconfirmed", partial.errorCode)
            assertEquals("read-only", partial.currentValue)
            assertEquals("read-only", partial.currentOption?.sandbox)
            assertEquals(3, partial.options.size)
            assertTrue(partial.errorMessage.contains("请刷新核对"))
        } finally {
            server.shutdown()
        }
    }
}
