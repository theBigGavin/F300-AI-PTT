package com.f300.aiptt

import kotlin.math.max
import kotlin.math.min

data class ComposerSelection(val start: Int, val end: Int) {
    val isCollapsed: Boolean get() = start == end
}

data class ComposerState(
    val text: String = "",
    val selectionStart: Int = 0,
    val selectionEnd: Int = 0
)

data class ComposerEdit(val state: ComposerState, val changed: Boolean)

/** Pure cursor/selection operations shared by voice insertion and the A key. */
object ComposerText {
    fun insert(state: ComposerState, rawText: String): ComposerEdit {
        val addition = rawText.trim()
        if (addition.isEmpty()) return ComposerEdit(state, false)
        val range = normalizedRange(state)
        val updated = state.text.substring(0, range.first) + addition + state.text.substring(range.second)
        val cursor = range.first + addition.length
        return ComposerEdit(ComposerState(updated, cursor, cursor), true)
    }

    fun deleteBackward(state: ComposerState): ComposerEdit {
        val range = normalizedRange(state)
        if (range.first == range.second) {
            if (range.first == 0) return ComposerEdit(state, false)
            val deleteFrom = range.first - Character.charCount(state.text.codePointBefore(range.first))
            return replaceRange(state, deleteFrom, range.first, "")
        }
        return replaceRange(state, range.first, range.second, "")
    }

    private fun replaceRange(state: ComposerState, start: Int, end: Int, replacement: String): ComposerEdit {
        val updated = state.text.substring(0, start) + replacement + state.text.substring(end)
        return ComposerEdit(ComposerState(updated, start, start), true)
    }

    private fun normalizedRange(state: ComposerState): Pair<Int, Int> {
        val start = min(state.selectionStart, state.selectionEnd).coerceIn(0, state.text.length)
        val end = max(state.selectionStart, state.selectionEnd).coerceIn(start, state.text.length)
        return start to end
    }
}
