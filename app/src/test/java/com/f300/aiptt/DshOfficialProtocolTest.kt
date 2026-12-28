package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** R189: pure official session/follow projection; synthetic frames only, no real transcript. */
class DshOfficialProtocolTest {
    private fun snapshotLine() = """{"official":"session/follow","sessionId":"s","frame":{"type":"snapshot","header":{"id":"s"},"cursor":7,"hasMore":true,"records":[{"type":"event","event":{"type":"user/message","seq":1,"time":10,"data":{"role":"user","source":{"kind":"user"},"content":[{"type":"text","text":"你好"},{"type":"image","data":"iVBORw0KGgo="}]}}},{"type":"event","event":{"type":"assistant/message","seq":2,"time":11,"data":{"turn":1,"step":1,"message":{"role":"assistant","content":[{"type":"reasoning","text":"内部推理不播报"},{"type":"text","text":"你好，我在。"}]},"usage":{"inputTokens":9}}}},{"type":"event","event":{"type":"tool/call","seq":3,"time":12,"data":{"name":"secret-tool","arguments":{"path":"private"}}}},{"type":"event","event":{"type":"assistant/message","seq":4,"time":13,"data":{"message":{"role":"assistant","content":[{"type":"text","text":"   "}]}}}},{"type":"event","event":{"type":"turn/end","seq":5,"time":14,"data":{"turn":1,"reason":{"kind":"completed"}}}},{"type":"event","event":{"type":"user/message","seq":6,"time":15,"data":{"role":"user","source":{"kind":"goal"},"content":[{"type":"text","text":"内部目标轮次不能显示"}]}}},{"type":"event","event":{"type":"user/message","seq":7,"time":16,"data":{"role":"user","source":{"kind":"time-context"},"content":[{"type":"text","text":"内部时间包装不能显示"}]}}}],"projections":{"asOfSeq":7,"values":{"title":"合成测试"}},"assistantStream":{"revision":2}}}"""

    @Test fun snapshotProjectsOnlyOfficialUserAndNonblankAssistantTextInSeqOrder() {
        val parsed = DshOfficialProtocol.parseRelayLine(snapshotLine())
        assertNotNull(parsed)
        val snapshot = parsed!!.first!!
        assertEquals("s", snapshot.headerId)
        assertEquals(7L, snapshot.cursor)
        assertTrue(snapshot.hasMore)
        assertEquals(7, snapshot.records.size)
        assertEquals(2L, snapshot.assistantStream.optLong("revision"))
        val turns = DshOfficialProtocol.visible(snapshot.records)
        assertEquals(listOf("user", "assistant"), turns.map { it.role })
        assertEquals(listOf("你好", "你好，我在。"), turns.map { it.text })
        assertEquals(listOf(1L, 2L), turns.map { it.seq })
        assertEquals(listOf(10L, 11L), turns.map { it.time })
        assertTrue(turns.none { it.text.contains("内部") || it.text.contains("secret-tool") || it.text.contains("private") })
    }

    @Test fun liveEventDeltaKeepsRawOfficialDataAndSupportsAssistantText() {
        val line = """{"official":"session/follow","sessionId":"s","frame":{"type":"event","event":{"type":"assistant/message","seq":8,"time":20,"data":{"message":{"role":"assistant","content":[{"type":"text","text":"追加的官方回复"}]},"turn":2}}}}"""
        val delta = DshOfficialProtocol.parseRelayLine(line)!!.second!!
        assertEquals("event", delta.frameType)
        assertEquals(8L, delta.record?.seq)
        assertEquals("追加的官方回复", DshOfficialProtocol.visible(listOf(delta.record!!)).single().text)
        assertEquals("event", delta.raw.optString("type"))
    }

    @Test fun streamHelpersAndMalformedOrErrorLinesNeverBecomeDisplayText() {
        val stream = """{"official":"session/follow","sessionId":"s","frame":{"type":"assistant-stream","frame":{"type":"chunk","index":1,"chunk":"片段"}}}"""
        val delta = DshOfficialProtocol.parseRelayLine(stream)!!.second!!
        assertEquals("assistant-stream", delta.frameType)
        assertNull(delta.record)
        assertTrue(DshOfficialProtocol.visible(listOfNotNull(delta.record)).isEmpty())
        assertNull(DshOfficialProtocol.parseRelayLine("""{"official":"session/follow","sessionId":"s","error":{"code":"stream_unavailable"}}"""))
        assertNull(DshOfficialProtocol.parseRelayLine("not json"))
        assertNull(DshOfficialProtocol.parseRelayLine("""{"official":"other","frame":{"type":"snapshot"}}"""))
        assertNull(DshOfficialProtocol.parseRelayLine("""{"official":"session/follow","frame":{"type":"event","event":{"type":"assistant/message","seq":-1}}}""")?.second?.record)
    }

}
