package com.f300.aiptt

/** A draft is a list of voice-recognized segments. Nothing here is sent automatically. */
data class Draft(val segments: List<String> = emptyList()) {
    fun text(): String = segments.joinToString("\n") { it.trim() }.trim()
    fun isBlank(): Boolean = text().isBlank()

    fun append(text: String): Draft = if (text.isBlank()) this else Draft(segments + text.trim())

    fun replace(index: Int, text: String): Draft {
        if (index !in segments.indices || text.isBlank()) return this
        return Draft(segments.mapIndexed { i, value -> if (i == index) text.trim() else value })
    }

    fun replaceAll(text: String): Draft = if (text.isBlank()) this else Draft(listOf(text.trim()))

    fun delete(index: Int): Draft {
        if (index !in segments.indices) return this
        return Draft(segments.filterIndexed { i, _ -> i != index })
    }
}
