package com.f300.aiptt

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class A2uiCoreTest {
    private val store = A2uiStore()

    @Test
    fun createUpdateAndDeleteSurface() {
        assertTrue(store.apply(create("reply-1", """{"id":"root","component":"VoiceReply","text":"你好","@path":"/draft"}""")))
        assertEquals(A2uiProtocol.VOICE_CATALOG_ID, store.surface("reply-1")!!.catalogId)
        assertEquals("你好", store.surface("reply-1")!!.components["root"]!!.getString("text"))

        assertTrue(store.apply(JSONObject("""{"version":"1.0","updateComponents":{"surfaceId":"reply-1","components":[{"id":"root","component":"VoiceReply","text":"更新"},{"id":"child","component":"Text","text":"附加"}]}}""")))
        assertEquals("更新", store.text("reply-1", store.surface("reply-1")!!.components["root"]!!))
        assertNotNull(store.surface("reply-1")!!.components["child"])

        assertTrue(store.apply(JSONObject("""{"version":"1.0","deleteSurface":{"surfaceId":"reply-1"}}""")))
        assertNull(store.surface("reply-1"))
        assertFalse(store.apply(JSONObject("""{"version":"1.0","deleteSurface":{"surfaceId":"missing"}}""")))
    }

    @Test
    fun dataModelBindingResolvesPathsForTextAndActions() {
        store.apply(create("draft-1", """{"id":"root","component":"DraftProposal","text":{"@path":"/proposal/text"},"actions":["write"]}"""))
        assertTrue(store.apply(JSONObject("""{"version":"1.0","updateDataModel":{"surfaceId":"draft-1","path":"/proposal","value":{"text":"王经理，您好！","mode":"append"}}}""")))
        val root = store.surface("draft-1")!!.components["root"]!!
        assertEquals("王经理，您好！", store.text("draft-1", root))

        val action = JSONObject("""{"event":{"name":"insert_draft","context":{"mode":{"@path":"/proposal/mode"},"surfaceId":"draft-1"}}}""")
        val event = store.event("draft-1", action)!!
        assertEquals("insert_draft", event.name)
        assertEquals("append", event.context["mode"])
        assertEquals("draft-1", event.context["surfaceId"])
    }

    @Test
    fun nestedPathUpdatesMergeExistingData() {
        store.apply(create("s", """{"id":"root","component":"Column","children":[]}"""))
        store.apply(JSONObject("""{"version":"1.0","updateDataModel":{"surfaceId":"s","path":"/a","value":{"b":1}}}"""))
        store.apply(JSONObject("""{"version":"1.0","updateDataModel":{"surfaceId":"s","path":"/a/c","value":2}}"""))
        assertEquals(1, store.resolve("s", JSONObject("""{"@path":"/a/b"}""")))
        assertEquals(2, store.resolve("s", JSONObject("""{"@path":"/a/c"}""")))
        assertNull(store.resolve("s", JSONObject("""{"@path":"/missing"}""")))
    }

    @Test
    fun multipleSurfacesStayOrderedAndIndependent() {
        store.apply(create("reply-1", """{"id":"root","component":"VoiceReply","tone":"calm"}"""))
        store.apply(create("reply-2", """{"id":"root","component":"VoiceReply","tone":"mint"}"""))
        assertEquals(listOf("reply-1", "reply-2"), store.surfaces().map { it.id })
        assertNull(store.resolve("reply-2", JSONObject("""{"@path":"/a/b"}""")))
        assertFalse(store.apply(JSONObject("""{"version":"1.0","updateComponents":{"surfaceId":"missing","components":[]}}""")))
    }

    @Test
    fun unknownCatalogIsRejectedInsteadOfBeingRenderedAsVoice() {
        val unknown = JSONObject()
            .put("version", "1.0")
            .put("createSurface", JSONObject()
                .put("surfaceId", "evil")
                .put("catalogId", "https://evil.example/catalog.json")
                .put("components", JSONArray().put(JSONObject("""{"id":"root","component":"VoiceReply","text":"hi"}"""))))
        assertFalse(store.apply(unknown))
        assertNull(store.surface("evil"))
    }

    @Test
    fun choicePickerSelectionMathTogglesMultiSelectWithoutLosingOtherChips() {
        val first = A2uiSelection.next(null, "a", multiple = true)
        assertEquals(setOf("a"), A2uiSelection.read(first))
        val second = A2uiSelection.next(first, "b", multiple = true)
        assertEquals(setOf("a", "b"), A2uiSelection.read(second))
        val toggledOff = A2uiSelection.next(second, "a", multiple = true)
        assertEquals(setOf("b"), A2uiSelection.read(toggledOff))
        assertEquals("a", A2uiSelection.next(second, "a", multiple = false))
        assertEquals(emptySet<String>(), A2uiSelection.read(null))
    }

    @Test
    fun revisionsIncreaseOnEveryMutationSoTheThreadCanRedrawInPlace() {
        store.apply(create("s", """{"id":"root","component":"Column","children":[]}"""))
        val created = store.surface("s")!!.revision
        store.apply(JSONObject("""{"version":"1.0","updateComponents":{"surfaceId":"s","components":[{"id":"root","component":"Column","children":[]}]}}"""))
        val updated = store.surface("s")!!.revision
        store.apply(JSONObject("""{"version":"1.0","updateDataModel":{"surfaceId":"s","path":"/a","value":"x"}}"""))
        val dataUpdated = store.surface("s")!!.revision
        store.setData("s", "/a", "y")
        val localWrite = store.surface("s")!!.revision
        assertTrue(created > 0)
        assertTrue(updated > created)
        assertTrue(dataUpdated > updated)
        assertTrue(localWrite > dataUpdated)
    }

    private fun create(id: String, component: String): JSONObject = JSONObject()
        .put("version", "1.0")
        .put("createSurface", JSONObject()
            .put("surfaceId", id)
            .put("catalogId", A2uiProtocol.VOICE_CATALOG_ID)
            .put("components", JSONArray().put(JSONObject(component))))
}
