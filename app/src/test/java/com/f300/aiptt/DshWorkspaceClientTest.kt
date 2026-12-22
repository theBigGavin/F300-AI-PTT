package com.f300.aiptt

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class DshWorkspaceClientTest {
    private fun agent(port: Int) = AgentRecord(
        agentId = "DSH-LOCAL", name = "DSH 桌面 Agent", frpsAddr = "127.0.0.1", frpsPort = 7000,
        frpsToken = "frps-token", serverName = "dsh", secretKey = "secret-key-material-0123456789",
        bindPort = port, fingerprint = "fp", apiToken = "api-token-0123456789abcdef0123456789",
    )

    @Test
    fun listsWorkspacesAndSessionsThroughTheBoundAgentWithBearer() {
        val server = MockWebServer()
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"status":"ok","default":{"title":"声谈","path":"C:/Users/guowe/Documents/声谈"},"workspaces":[{"id":"ws-default","title":"声谈","path":"C:/Users/guowe/Documents/声谈","sessionCount":2,"isDefault":true},{"id":"ws-work","title":"项目","path":"C:/work","sessionCount":0,"isDefault":false}]}""",
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"status":"ok","workspace":{"id":"ws-default"},"sessions":[{"id":"session-11111111-2222-3333-4444-555555555555","title":"旧会话标题","createdAt":1700000000000,"updatedAt":1700000005000,"cwd":"C:/Users/guowe/Documents/声谈"}]}""",
            ),
        )
        server.start()
        try {
            val client = DshWorkspaceClient()
            val agent = agent(server.port)
            val list = client.listWorkspaces(agent)
            assertEquals("声谈", list.defaultTitle)
            assertEquals(2, list.workspaces.size)
            assertTrue(list.workspaces[0].isDefault)
            assertEquals(2, list.workspaces[0].sessionCount)
            assertEquals("项目", list.workspaces[1].title)

            val sessions = client.listSessions(agent, "ws-default")
            assertEquals(1, sessions.size)
            assertEquals("旧会话标题", sessions[0].title)
            assertEquals("session-11111111-2222-3333-4444-555555555555", sessions[0].id)
            assertEquals(1700000005000L, sessions[0].updatedAt)

            val first = server.takeRequest()
            assertEquals("GET", first.method)
            assertEquals("/shengtan/workspaces", first.path)
            assertEquals("Bearer api-token-0123456789abcdef0123456789", first.getHeader("Authorization"))
            val second = server.takeRequest()
            assertEquals("/shengtan/sessions?workspaceId=ws-default", second.path)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun createsWorkspaceWithPathAndTitleAndSurfacesHttpErrors() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"ok","workspace":{"id":"ws-new","title":"学习","path":"C:/Docs/learn","sessionCount":0,"isDefault":false}}"""))
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":{"message":"No such bridge endpoint.","code":"not_found"}}"""))
        server.start()
        try {
            val client = DshWorkspaceClient()
            val agent = agent(server.port)
            val created = client.createWorkspace(agent, "~/Documents/学习", "学习")
            assertEquals("ws-new", created.id)
            assertEquals("学习", created.title)
            assertEquals("C:/Docs/learn", created.path)
            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/shengtan/workspaces", request.path)
            val body = JSONObject(request.body.readUtf8())
            assertEquals("~/Documents/学习", body.getString("path"))
            assertEquals("学习", body.getString("title"))

            try {
                client.listWorkspaces(agent)
                throw AssertionError("HTTP 404 must throw")
            } catch (error: IOException) {
                assertTrue(error.message.orEmpty().contains("HTTP 404"))
                assertTrue(error.message.orEmpty().contains("No such bridge endpoint."))
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun fetchesTranscriptAndKeepsNewestTwentyMessages() {
        val server = MockWebServer()
        val messages = (0 until 23).joinToString(",") { i ->
            val role = if (i % 2 == 0) "user" else "assistant"
            """{"role":"$role","text":"第${i}条","time":${1000 + i}}"""
        }
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"ok","sessionId":"session-11111111-2222-3333-4444-555555555555","title":"历史会话","messages":[$messages],"truncated":false}"""))
        server.start()
        try {
            val transcript = DshWorkspaceClient().fetchTranscript(agent(server.port), "session-11111111-2222-3333-4444-555555555555")
            assertEquals("历史会话", transcript.title)
            assertEquals(20, transcript.messages.size)
            assertEquals("第3条", transcript.messages.first().content)
            assertEquals("第22条", transcript.messages.last().content)
            assertEquals("assistant", transcript.messages.first().role)
            assertEquals(1003L, transcript.messages.first().time)
            assertEquals(1022L, transcript.messages.last().time)
            assertTrue("client-side truncation must be reported", transcript.truncated)
            val request = server.takeRequest()
            assertEquals("/shengtan/sessions/session-11111111-2222-3333-4444-555555555555/messages", request.path)
        } finally {
            server.shutdown()
        }
    }
}
