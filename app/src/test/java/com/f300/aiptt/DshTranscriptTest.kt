package com.f300.aiptt

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** R165: read-only DSH host transcript parsing, privacy-safe formatting and authenticated GET. */
class HostTranscriptTest {
    @Test
    fun parsesSanitizedMessagesAndWindowMetadata() {
        val text = """{"status":"ok","sessionId":"session-abc","title":"桌面任务","messages":[{"role":"user","text":"旧问题","time":10},{"role":"assistant","text":"旧回答","time":13},{"role":"tool","text":"MUST_NOT_RENDER","time":14},{"role":"user","text":"","time":15},{"role":"assistant","text":"第二答","time":1798220555041}],"truncated":true,"total":448,"returned":5}"""
        val parsed = HostTranscriptJson.parse(text)
        assertTrue(parsed.ok)
        assertEquals("session-abc", parsed.sessionId)
        assertEquals("桌面任务", parsed.title)
        assertEquals(3, parsed.messages.size)
        assertEquals("user", parsed.messages[0].role)
        assertEquals("旧问题", parsed.messages[0].text)
        assertEquals("assistant", parsed.messages[1].role)
        assertEquals("第二答", parsed.messages[2].text)
        assertTrue(parsed.messages.none { it.text == "MUST_NOT_RENDER" })
        assertTrue(parsed.truncated)
        assertEquals(448, parsed.total)
        assertEquals(3, parsed.returned)
        assertEquals("只读 · 已加载最近 3 条，共 448 条 · 更早的 445 条未加载", HostTranscriptFormat.summary(parsed))
    }

    @Test
    fun handlesCompleteShortTranscriptAndEmptyOrMissingFields() {
        val complete = HostTranscriptJson.parse("""{"status":"ok","sessionId":"session-1234567890","messages":[{"role":"user","text":"你好","time":0},{"role":"assistant","text":"你好，我在。","time":1}],"truncated":false}""")
        assertTrue(complete.ok)
        assertEquals("会话 session-…", complete.title)
        assertEquals(2, complete.total)
        assertEquals(2, complete.returned)
        assertFalse(complete.truncated)
        assertEquals("只读 · 共 2 条文字消息 · 已加载全部", HostTranscriptFormat.summary(complete))
        val empty = HostTranscriptJson.parse("""{"status":"ok","sessionId":"s","messages":[],"truncated":false,"total":0,"returned":0}""")
        assertTrue(empty.ok)
        assertTrue(empty.messages.isEmpty())
        assertEquals("只读 · 共 0 条文字消息 · 已加载全部", HostTranscriptFormat.summary(empty))
        val longText = "字".repeat(4000)
        val long = HostTranscriptJson.parse("""{"status":"ok","sessionId":"s","messages":[{"role":"assistant","text":"$longText","time":5}],"truncated":false,"total":1,"returned":1}""")
        assertEquals(4000, long.messages.single().text.length)
    }

    @Test
    fun formatsRolesAndTimestampsWithoutPrintingOrAlteringContent() {
        assertEquals("你 · 主机消息", HostTranscriptFormat.roleLabel("user"))
        assertEquals("DSH · 回复", HostTranscriptFormat.roleLabel("assistant"))
        assertEquals("会话消息", HostTranscriptFormat.roleLabel("other"))
        assertEquals("只看你 · 用户消息", HostTranscriptFormat.filterLabel("user"))
        assertEquals("只看 DSH 回复", HostTranscriptFormat.filterLabel("assistant"))
        assertEquals("全部消息", HostTranscriptFormat.filterLabel(""))
        val assistantCopy = HostTranscriptFormat.copyConfirmation(HostTranscriptMessage("assistant", "正文ABC", 0))
        assertEquals("已复制DSH 回复正文（5 字符）到剪贴板", assistantCopy)
        assertFalse("acknowledgement exposes only the length, never body text", assistantCopy.contains("正文ABC"))
        assertEquals("已复制你的主机消息正文（419 字符）到剪贴板", HostTranscriptFormat.copyConfirmation(HostTranscriptMessage("user", "字".repeat(419), 0)))
        val pattern = Regex("^\\d{2}-\\d{2} \\d{2}:\\d{2}$")
        val fromMs = HostTranscriptFormat.timestamp(1_798_220_555_041L)
        val fromSeconds = HostTranscriptFormat.timestamp(1_798_220_555L)
        assertTrue(pattern.matches(fromMs))
        assertEquals(fromMs, fromSeconds)
        assertEquals("", HostTranscriptFormat.timestamp(0))
        assertEquals("", HostTranscriptFormat.timestamp(-1))
        assertEquals("", HostTranscriptFormat.timestamp(10))
        assertEquals("", HostTranscriptFormat.timestamp(9_000_000_000_000L))
        val raw = "  <b>保留原样</b>  第二行  "
        val parsed = HostTranscriptJson.parse("""{"status":"ok","sessionId":"s","messages":[{"role":"assistant","text":"$raw","time":1}],"total":1,"returned":1}""")
        assertEquals(raw, parsed.messages.single().text)
    }

    @Test
    fun parsesOlderPageBoundsAndFormatsProgressiveFooter() {
        val page = HostTranscriptJson.parse("""{"status":"ok","sessionId":"s","title":"长会话","messages":[{"role":"user","text":"更早一","time":10},{"role":"assistant","text":"更早二","time":20}],"truncated":true,"total":448,"returned":2,"start":368,"end":370,"hasOlder":true,"hasNewer":true,"filter":"assistant"}""")
        assertTrue(page.ok)
        assertEquals(368, page.start)
        assertEquals(370, page.end)
        assertEquals(448, page.total)
        assertEquals(2, page.returned)
        assertTrue(page.hasOlder)
        assertTrue(page.hasNewer)
        assertEquals("assistant", page.filter)
        assertEquals("只读 · 已加载最近 2 条，共 448 条 · 更早的 368 条未加载", HostTranscriptFormat.summary(page))
        assertEquals("已加载最近 2 条消息；更早的 368 条未加载。", HostTranscriptFormat.footer(page))

        val merged = HostTranscript(
            ok = true, sessionId = "s", title = "长会话",
            messages = page.messages + HostTranscriptMessage("assistant", "较新", 30),
            truncated = true, total = 448, returned = 3, start = 368, end = 448, hasOlder = true, hasNewer = false,
        )
        assertEquals(3, merged.messages.size)
        assertEquals("更早一", merged.messages.first().text)
        assertEquals("较新", merged.messages.last().text)
        assertEquals(368, merged.start)
        assertEquals("只读 · 已加载最近 3 条，共 448 条 · 更早的 368 条未加载", HostTranscriptFormat.summary(merged))
        val complete = HostTranscript(ok = true, sessionId = "s", messages = List(448) { HostTranscriptMessage("user", "x", 0L) }, total = 448, returned = 448, start = 0, end = 448, hasOlder = false, hasNewer = false)
        assertEquals("只读 · 共 448 条文字消息 · 已加载全部", HostTranscriptFormat.summary(complete))
        assertEquals("已加载全部 448 条消息。", HostTranscriptFormat.footer(complete))
    }

    @Test
    fun repeatedOlderPagePrependsReachAllMessagesWithoutLossOrDuplicates() {
        val total = 448
        var current = HostTranscript(
            ok = true, sessionId = "s", title = "长会话",
            messages = (408 until total).map { HostTranscriptMessage("assistant", "消息$it", it.toLong()) },
            truncated = true, total = total, returned = 40, start = 408, end = total,
            hasOlder = true, hasNewer = false, filter = "all",
        )
        var pages = 0
        while (current.hasOlder && pages < 20) {
            val pageStart = (current.start - 40).coerceAtLeast(0)
            val older = HostTranscript(
                ok = true, sessionId = "s", title = "长会话",
                messages = (pageStart until current.start).map { HostTranscriptMessage("user", "消息$it", it.toLong()) },
                truncated = pageStart > 0, total = total, returned = current.start - pageStart,
                start = pageStart, end = current.start, hasOlder = pageStart > 0, hasNewer = true, filter = "all",
            )
            val next = HostTranscriptFormat.prependOlder(current, older)
            assertTrue("page $pages should validate", next != null)
            current = next!!
            pages++
        }
        assertEquals(11, pages)
        assertFalse(current.hasOlder)
        assertFalse(current.truncated)
        assertEquals(0, current.start)
        assertEquals(total, current.end)
        assertEquals(total, current.returned)
        assertEquals(total, current.messages.size)
        assertEquals(total, current.messages.map { it.text }.toSet().size)
        assertEquals("消息0", current.messages.first().text)
        assertEquals("消息447", current.messages.last().text)
        assertEquals("已加载全部 448 条消息。", HostTranscriptFormat.footer(current))
        assertEquals("只读 · 共 448 条文字消息 · 已加载全部", HostTranscriptFormat.summary(current))

        val good = HostTranscript(ok = true, sessionId = "s", messages = listOf(HostTranscriptMessage("user", "旧", 0)), total = total, returned = 1, start = 407, end = 408, hasOlder = true, hasNewer = true, filter = "all")
        val base = HostTranscript(ok = true, sessionId = "s", messages = listOf(HostTranscriptMessage("assistant", "新", 1)), total = total, returned = 1, start = 408, end = 409, hasOlder = true, hasNewer = false, filter = "all")
        assertTrue(HostTranscriptFormat.prependOlder(base, good) != null)
        assertTrue("gap/overlap is refused", HostTranscriptFormat.prependOlder(base, good.copy(end = 407)) == null)
        assertTrue("same-index page is refused", HostTranscriptFormat.prependOlder(base, good.copy(start = 408, end = 409)) == null)
        assertTrue("different role scope is refused", HostTranscriptFormat.prependOlder(base, good.copy(filter = "user")) == null)
        assertTrue("different totals are refused", HostTranscriptFormat.prependOlder(base, good.copy(total = 447)) == null)
        assertTrue(HostTranscriptFormat.prependOlder(base, good.copy(messages = emptyList())) == null)
        assertTrue(HostTranscriptFormat.prependOlder(base, good.copy(ok = false)) == null)
    }

    @Test
    fun parsesErrorsAndClientReadsOnlyTheBoundTranscriptWithBearer() {
        val failed = HostTranscriptJson.parse("""{"status":"error","error":{"code":"session_not_found","message":"会话记录不存在或无法读取。"}}""")
        assertFalse(failed.ok)
        assertEquals("session_not_found", failed.errorCode)
        assertTrue(failed.errorMessage.contains("不存在"))
        val http = HostTranscriptJson.errorResponse("""{"error":{"code":"workspace_unavailable","message":"DSH 工作区服务不可用。"}}""", "http_503", "fallback")
        assertEquals("workspace_unavailable", http.errorCode)
        assertEquals("DSH 工作区服务不可用。", http.errorMessage)
        assertFalse(HostTranscriptJson.parse("not json").ok)

        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"ok","sessionId":"session-x","title":"标题","messages":[{"role":"user","text":"问","time":10},{"role":"assistant","text":"答","time":20}],"truncated":true,"total":45,"returned":2}"""))
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"status":"error","error":{"code":"session_not_found","message":"会话不存在或不属于任何 DSH 工作区。"}}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"ok","sessionId":"session-x","title":"标题","messages":[{"role":"assistant","text":"更早回答","time":5}],"truncated":true,"total":45,"returned":1,"start":5,"end":6,"hasOlder":true,"hasNewer":true}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"ok","sessionId":"session-x","title":"标题","messages":[{"role":"assistant","text":"只筛选助手","time":30}],"truncated":true,"total":172,"returned":1,"start":132,"end":133,"hasOlder":true,"hasNewer":true,"filter":"assistant"}"""))
        server.start()
        try {
            val config = AppConfig(baseUrl = server.url("/v1").toString().trimEnd('/'), apiKey = "transcript-secret", model = "dsh-a2ui")
            val client = OpenAiClient()
            val state = client.fetchHostTranscript(config, "session-x")
            assertTrue(state.ok)
            assertEquals(2, state.messages.size)
            assertEquals(45, state.total)
            assertEquals(2, state.returned)
            val request = server.takeRequest()
            assertEquals("GET", request.method)
            assertEquals("/shengtan/sessions/session-x/messages", request.path)
            assertEquals("Bearer transcript-secret", request.getHeader("Authorization"))
            val missing = client.fetchHostTranscript(config, "session-x")
            assertFalse(missing.ok)
            assertEquals("session_not_found", missing.errorCode)
            assertEquals("/shengtan/sessions/session-x/messages", server.takeRequest().path)
            val older = client.fetchHostTranscript(config, "session-x", before = 408, limit = 40)
            assertTrue(older.ok)
            assertEquals(5, older.start)
            assertEquals(45, older.total)
            assertEquals("更早回答", older.messages.single().text)
            val pageRequest = server.takeRequest()
            assertEquals("GET", pageRequest.method)
            assertEquals("/shengtan/sessions/session-x/messages?before=408&limit=40", pageRequest.path)
            assertEquals("Bearer transcript-secret", pageRequest.getHeader("Authorization"))
            val onlyAssistant = client.fetchHostTranscript(config, "session-x", role = "assistant")
            assertTrue(onlyAssistant.ok)
            assertEquals("assistant", onlyAssistant.filter)
            assertEquals("只筛选助手", onlyAssistant.messages.single().text)
            assertEquals(172, onlyAssistant.total)
            val roleRequest = server.takeRequest()
            assertEquals("/shengtan/sessions/session-x/messages?role=assistant", roleRequest.path)
            assertEquals("Bearer transcript-secret", roleRequest.getHeader("Authorization"))
            assertFalse(client.fetchHostTranscript(config, "").ok)
        } finally {
            server.shutdown()
        }
    }
}
