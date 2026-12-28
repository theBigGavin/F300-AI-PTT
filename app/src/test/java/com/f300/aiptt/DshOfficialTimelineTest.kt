package com.f300.aiptt

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** R194: synthetic durable-event continuity/dedupe for future continuous official subscription. */
class DshOfficialTimelineTest {
    private fun event(seq: Long, type: String, role: String, text: String): DshOfficialDelta {
        val payload = if (type == "assistant/message") JSONObject().put("message", JSONObject().put("role", role).put("content", org.json.JSONArray().put(JSONObject().put("type", "text").put("text", text))))
        else JSONObject().put("role", role).put("source", JSONObject().put("kind", "user")).put("content", org.json.JSONArray().put(JSONObject().put("type", "text").put("text", text)))
        return DshOfficialDelta("event", DshOfficialRecord(seq, type, seq, payload), JSONObject().put("type", "event"))
    }
    private fun snapshot(cursor: Long, vararg records: DshOfficialRecord) = DshOfficialSnapshot("s", cursor, false, records.toList(), JSONObject(), JSONObject())

    @Test fun snapshotReplacesWindowAndNewEventsAppendVisibleTurnsExactlyOnce() {
        val timeline = DshOfficialTimeline()
        assertTrue(timeline.append(event(2, "assistant/message", "assistant", "早到不能未同步接收")).isEmpty())
        assertTrue(timeline.needsResync)
        timeline.replaceFromSnapshot(snapshot(2, DshOfficialRecord(1, "user/message", 1, event(1, "user/message", "user", "桌面历史").record!!.data), DshOfficialRecord(2, "tool/call", 2, JSONObject())))
        assertEquals(2, timeline.cursor)
        val u = timeline.append(event(3, "user/message", "user", "桌面新发"))
        assertEquals(listOf("桌面新发"), u.map { it.text })
        val a = timeline.append(event(4, "assistant/message", "assistant", "官方答复"))
        assertEquals("assistant", a.single().role)
        assertTrue(timeline.append(event(4, "assistant/message", "assistant", "官方答复")).isEmpty())
        assertTrue(timeline.append(event(3, "user/message", "user", "桌面新发")).isEmpty())
        assertEquals(listOf("桌面历史", "桌面新发", "官方答复"), timeline.visible().map { it.text })
        assertFalse(timeline.needsResync)
    }

    @Test fun gapMarksResyncAndNeverFabricatesOrAppliesOutOfOrderText() {
        val timeline = DshOfficialTimeline()
        timeline.replaceFromSnapshot(snapshot(5))
        assertTrue(timeline.append(event(7, "user/message", "user", "中间漏了")).isEmpty())
        assertTrue(timeline.needsResync)
        assertEquals(5, timeline.cursor)
        assertTrue(timeline.visible().isEmpty())
        timeline.replaceFromSnapshot(snapshot(8, DshOfficialRecord(8, "user/message", 8, event(8, "user/message", "user", "重同步后官方记录").record!!.data)))
        assertFalse(timeline.needsResync)
        assertEquals("重同步后官方记录", timeline.visible().single().text)
        timeline.markDisconnected(); assertTrue(timeline.needsResync)
    }

    @Test fun streamChunksDoNotBecomeFinalTurnsOrAdvanceDurableCursor() {
        val timeline = DshOfficialTimeline(); timeline.replaceFromSnapshot(snapshot(9))
        val stream = DshOfficialDelta("assistant-stream", null, JSONObject())
        assertTrue(timeline.append(stream).isEmpty())
        assertEquals(9, timeline.cursor)
        assertFalse(timeline.needsResync)
    }
}
