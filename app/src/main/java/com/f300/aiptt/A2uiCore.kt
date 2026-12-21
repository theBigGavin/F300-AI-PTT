package com.f300.aiptt

import org.json.JSONArray
import org.json.JSONObject

/**
 * Renderer-independent A2UI v1.0 state for ShengTan.
 * Keeps flat component maps and each surface's data model; native Views only consume this state.
 */
internal object A2uiProtocol {
    const val VERSION = "1.0"
    const val VOICE_CATALOG_ID = "https://f300.aiptt.local/catalogs/voice/v1/catalog.json"
}

internal data class A2uiSurface(
    val id: String,
    val catalogId: String,
    val components: LinkedHashMap<String, JSONObject> = LinkedHashMap(),
    var data: Any? = null,
    var revision: Long = 0L,
)

data class A2uiEvent(val name: String, val context: Map<String, Any?> = emptyMap())

internal class A2uiStore {
    private val surfaces = LinkedHashMap<String, A2uiSurface>()

    fun surface(id: String): A2uiSurface? = surfaces[id]
    fun surfaces(): List<A2uiSurface> = surfaces.values.toList()
    fun removeAll() = surfaces.clear()

    /** Deep copy used for transactional validation and for redraw decisions. */
    private fun snapshot(): List<A2uiSurface> = surfaces.values.map { surface ->
        val components = LinkedHashMap<String, JSONObject>()
        surface.components.forEach { (key, value) -> components[key] = JSONObject(value.toString()) }
        A2uiSurface(surface.id, surface.catalogId, components, cloneValue(surface.data), surface.revision)
    }

    private fun restore(snapshot: List<A2uiSurface>) {
        surfaces.clear()
        snapshot.forEach { surfaces[it.id] = it }
    }

    /**
     * Applies all messages atomically against the real store. Cross-turn updates/data/delete
     * target surfaces created by earlier replies; a failure restores the previous snapshot.
     */
    fun applyAll(messages: List<JSONObject>): Boolean {
        val backup = snapshot()
        for (message in messages) {
            if (!apply(message)) {
                restore(backup)
                return false
            }
        }
        return true
    }

    /** Applies one JSON message. Returns true when the message was a recognised state mutation. */
    fun apply(message: JSONObject): Boolean {
        val create = message.optJSONObject("createSurface")
        if (create != null) {
            val id = create.optString("surfaceId").takeIf { it.isNotBlank() && it.length <= 80 } ?: return false
            val catalog = create.optString("catalogId", A2uiProtocol.VOICE_CATALOG_ID).ifBlank { A2uiProtocol.VOICE_CATALOG_ID }
            // Only the bundled native voice catalog can be rendered; an unknown catalog is rejected
            // instead of being silently drawn with the voice component set.
            if (catalog != A2uiProtocol.VOICE_CATALOG_ID) return false
            val surface = A2uiSurface(id, catalog)
            putComponents(surface, create.optJSONArray("components"))
            surface.revision = 1L
            surfaces[id] = surface
            return true
        }
        val update = message.optJSONObject("updateComponents")
        if (update != null) {
            val surface = surfaces[update.optString("surfaceId")] ?: return false
            putComponents(surface, update.optJSONArray("components"))
            surface.revision++
            return true
        }
        val data = message.optJSONObject("updateDataModel")
        if (data != null) {
            val surface = surfaces[data.optString("surfaceId")] ?: return false
            val path = data.optString("path", "/").ifBlank { "/" }
            val value = if (data.has("value")) data.opt("value") else JSONObject.NULL
            surface.data = setPath(surface.data, path, value)
            surface.revision++
            return true
        }
        val delete = message.optJSONObject("deleteSurface")
        if (delete != null) return surfaces.remove(delete.optString("surfaceId")) != null
        return false
    }

    fun resolve(surfaceId: String, value: Any?): Any? {
        if (value !is JSONObject) return value
        val path = value.optString("@path", "")
        if (path.isEmpty()) return value
        val surface = surfaces[surfaceId] ?: return null
        return getPath(surface.data, path)
    }

    fun text(surfaceId: String, component: JSONObject, property: String = "text"): String =
        resolve(surfaceId, component.opt(property))?.toString()?.takeUnless { it == "null" } ?: ""

    /** Local two-way binding write used by ChoicePicker/TextField before an action is emitted. */
    fun setData(surfaceId: String, path: String, value: Any?): Boolean {
        val surface = surfaces[surfaceId] ?: return false
        if (!path.startsWith("/")) return false
        surface.data = setPath(surface.data, path, value)
        surface.revision++
        return true
    }

    /** Resolves a Button/VoiceReply action into an event, applying any @path context bindings. */
    fun event(surfaceId: String, action: JSONObject?): A2uiEvent? {
        val event = action?.optJSONObject("event") ?: return null
        val name = event.optString("name").takeIf { it.isNotBlank() } ?: return null
        val context = LinkedHashMap<String, Any?>()
        val raw = event.optJSONObject("context")
        if (raw != null) {
            for (key in raw.keys()) context[key] = resolve(surfaceId, raw.opt(key))
        }
        return A2uiEvent(name, context)
    }

    private fun putComponents(surface: A2uiSurface, list: JSONArray?) {
        if (list == null) return
        val limit = minOf(list.length(), MAX_COMPONENTS)
        for (i in 0 until limit) {
            val component = list.optJSONObject(i) ?: continue
            val id = component.optString("id").takeIf { it.isNotBlank() && it.length <= 80 } ?: continue
            surface.components[id] = component
        }
    }

    private fun cloneValue(value: Any?): Any? = when (value) {
        is JSONObject -> JSONObject(value.toString())
        is JSONArray -> JSONArray(value.toString())
        else -> value
    }

    private fun getPath(root: Any?, path: String): Any? {
        var current = root
        for (part in path.trim('/').split('/')) {
            if (part.isEmpty()) continue
            val node = current
            current = when (node) {
                is JSONObject -> node.opt(part).takeUnless { it == JSONObject.NULL }
                is JSONArray -> part.toIntOrNull()?.let { node.opt(it) }?.takeUnless { it == JSONObject.NULL }
                else -> null
            } ?: return null
        }
        return current
    }

    private fun setPath(root: Any?, path: String, value: Any?): Any? {
        val parts = path.trim('/').split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return value
        val container = root as? JSONObject ?: JSONObject()
        var current = container
        for (i in 0 until parts.lastIndex) {
            val part = parts[i]
            val next = current.optJSONObject(part)
            current = if (next != null) next else JSONObject().also { current.put(part, it) }
        }
        current.put(parts.last(), value ?: JSONObject.NULL)
        return container
    }

    companion object {
        const val MAX_COMPONENTS = 128
    }
}

/** Pure selection maths for ChoicePicker; shared by the renderer and JVM tests. */
internal object A2uiSelection {
    fun read(current: Any?): Set<String> = when (current) {
        is JSONArray -> (0 until current.length()).map { current.optString(it) }.toSet()
        is String -> if (current.isBlank()) emptySet() else setOf(current)
        null, JSONObject.NULL -> emptySet()
        else -> setOf(current.toString())
    }

    fun next(current: Any?, value: String, multiple: Boolean): Any {
        if (!multiple) return value
        val selected = read(current)
        return JSONArray().apply {
            selected.forEach { if (it != value) put(it) }
            if (value !in selected) put(value)
        }
    }
}
