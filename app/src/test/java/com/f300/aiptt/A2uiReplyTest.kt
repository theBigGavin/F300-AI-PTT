package com.f300.aiptt

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class A2uiReplyTest {
    @Test
    fun plainTextAndMalformedJsonStayLegacyChat() {
        val plain = A2uiReplyParser.parse("普通回复，不是 A2UI。")
        assertFalse(plain.structured)
        assertEquals("普通回复，不是 A2UI。", plain.speechText)
        val malformed = A2uiReplyParser.parse("""{"f300":"a2ui/1","messages":[""")
        assertFalse(malformed.structured)
        assertEquals("""{"f300":"a2ui/1","messages":[""", malformed.plainText)
        val other = A2uiReplyParser.parse("""{"hello":"world"}""")
        assertFalse(other.structured)
    }

    @Test
    fun a2uiEnvelopeCarriesSpeechSurfacesAndActions() {
        val surface = JSONObject("""{"version":"1.0","createSurface":{"surfaceId":"draft-1","catalogId":"https://f300.aiptt.local/catalogs/voice/v1/catalog.json","components":[{"id":"root","component":"DraftProposal","title":"草稿建议","text":"王经理，您好！","actions":["write"]},{"id":"write","component":"Button","child":"wt","variant":"primary","action":{"event":{"name":"insert_draft","context":{"mode":"append"}}}},{"id":"wt","component":"Text","text":"写入草稿"}]}}""")
        val wire = A2uiReplyParser.encode("我帮你拟了一句更礼貌的版本。", listOf(surface))
        val parsed = A2uiReplyParser.parse(wire)
        assertTrue(parsed.structured)
        assertEquals("我帮你拟了一句更礼貌的版本。", parsed.speechText)
        assertEquals(1, parsed.a2uiMessages.size)

        val store = A2uiStore()
        assertTrue(A2uiReplyParser.apply(store, parsed))
        val draft = store.surface("draft-1")!!
        assertEquals("王经理，您好！", store.text("draft-1", draft.components["root"]!!))
        val btn = draft.components["write"]!!
        val event = store.event("draft-1", btn.optJSONObject("action"))!!
        assertEquals("insert_draft", event.name)
        assertEquals("append", event.context["mode"])
    }

    @Test
    fun fallbackSpeechUsesVoiceReplyOrDraftProposalText() {
        val voice = JSONObject("""{"version":"1.0","createSurface":{"surfaceId":"r1","components":[{"id":"root","component":"VoiceReply","text":"听见了，我在。"}]}}""")
        val draft = JSONObject("""{"version":"1.0","createSurface":{"surfaceId":"d1","components":[{"id":"root","component":"DraftProposal","text":"您好，稍后回复。"}]}}""")
        val wire = JSONObject().put("f300", "a2ui/1").put("messages", JSONArray().put(voice).put(draft)).toString()
        val parsed = A2uiReplyParser.parse(wire)
        assertTrue(parsed.structured)
        assertTrue(parsed.speechText.contains("听见了，我在。"))
        assertTrue(parsed.speechText.contains("我拟好了一段草稿：您好，稍后回复。"))
    }

    @Test
    fun invalidA2uiMessageDoesNotPartiallyMutateStore() {
        val store = A2uiStore()
        val bad = JSONObject("""{"version":"1.0","updateComponents":{"surfaceId":"missing","components":[]}}""")
        val reply = ParsedAgentReply("", "", listOf(JSONObject("""{"version":"1.0","createSurface":{"surfaceId":"new","components":[{"id":"root","component":"VoiceReply","text":"hi"}]}}"""), bad), true)
        assertFalse(A2uiReplyParser.apply(store, reply))
        assertEquals(null, store.surface("new"))
    }

    @Test
    fun crossTurnUpdateDataAndDeleteApplyToSurfacesCreatedByEarlierReplies() {
        val store = A2uiStore()
        val created = A2uiReplyParser.parse(A2uiReplyParser.encode("已生成。", listOf(JSONObject(
            """{"version":"1.0","createSurface":{"surfaceId":"draft-1","catalogId":"${A2uiProtocol.VOICE_CATALOG_ID}","components":[{"id":"root","component":"DraftProposal","text":{"@path":"/proposal/text"}}]}}""",
        ))))
        assertTrue(A2uiReplyParser.apply(store, created))
        val updated = A2uiReplyParser.parse(A2uiReplyParser.encode("已改写。", listOf(
            JSONObject("""{"version":"1.0","updateComponents":{"surfaceId":"draft-1","components":[{"id":"root","component":"DraftProposal","text":{"@path":"/proposal/text"},"title":"新标题"}]}}"""),
            JSONObject("""{"version":"1.0","updateDataModel":{"surfaceId":"draft-1","path":"/proposal/text","value":"改好的草稿"}}"""),
        )))
        assertTrue("updateComponents/updateDataModel must target the earlier surface", A2uiReplyParser.apply(store, updated))
        val root = store.surface("draft-1")!!.components["root"]!!
        assertEquals("新标题", root.optString("title"))
        assertEquals("改好的草稿", store.text("draft-1", root))

        val deleted = A2uiReplyParser.parse(A2uiReplyParser.encode("已收起。", listOf(JSONObject("""{"version":"1.0","deleteSurface":{"surfaceId":"draft-1"}}"""))))
        assertTrue("deleteSurface must remove an earlier reply's surface", A2uiReplyParser.apply(store, deleted))
        assertEquals(null, store.surface("draft-1"))
        // Deleting an absent surface is still rejected as an invalid envelope.
        assertFalse(A2uiReplyParser.apply(store, deleted))
    }

    @Test
    fun voiceReplySpeechIsBoundToTheDisplayedTextNotASeparateSpeakField() {
        val surface = JSONObject("""{"version":"1.0","createSurface":{"surfaceId":"r1","catalogId":"${A2uiProtocol.VOICE_CATALOG_ID}","components":[{"id":"root","component":"VoiceReply","label":"声谈","text":"界面显示的内容"}]}}""")
        val wire = JSONObject().put("f300", "a2ui/1").put("speak", "伪造的另一段朗读").put("messages", JSONArray().put(surface)).toString()
        val parsed = A2uiReplyParser.parse(wire)
        assertTrue(parsed.structured)
        assertEquals("界面显示的内容", parsed.speechText)

        // DraftProposal has no VoiceReply surface, so the agent speech is kept for the draft notice.
        val draft = JSONObject("""{"version":"1.0","createSurface":{"surfaceId":"d1","catalogId":"${A2uiProtocol.VOICE_CATALOG_ID}","components":[{"id":"root","component":"DraftProposal","text":"草稿正文"}]}}""")
        val draftWire = JSONObject().put("f300", "a2ui/1").put("speak", "我拟了一份草稿，请核对。").put("messages", JSONArray().put(draft)).toString()
        assertEquals("我拟了一份草稿，请核对。", A2uiReplyParser.parse(draftWire).speechText)
    }

    @Test
    fun crossTurnInvalidUpdateRollsBackToPreviousSurfaceState() {
        val store = A2uiStore()
        val created = A2uiReplyParser.parse(A2uiReplyParser.encode("已生成。", listOf(JSONObject(
            """{"version":"1.0","createSurface":{"surfaceId":"draft-1","catalogId":"${A2uiProtocol.VOICE_CATALOG_ID}","components":[{"id":"root","component":"DraftProposal","text":"原始正文"}]}}""",
        ))))
        assertTrue(A2uiReplyParser.apply(store, created))
        val originalRevision = store.surface("draft-1")!!.revision
        val mixed = ParsedAgentReply("", "", listOf(
            JSONObject("""{"version":"1.0","updateDataModel":{"surfaceId":"draft-1","path":"/text","value":"不应生效"}}"""),
            JSONObject("""{"version":"1.0","deleteSurface":{"surfaceId":"missing"}}"""),
        ), true)
        assertFalse(A2uiReplyParser.apply(store, mixed))
        assertEquals("原始正文", store.text("draft-1", store.surface("draft-1")!!.components["root"]!!))
        assertEquals(originalRevision, store.surface("draft-1")!!.revision)
    }
}
