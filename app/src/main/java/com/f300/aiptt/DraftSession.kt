package com.f300.aiptt

enum class DraftScreen { EMPTY, REVIEW, EDIT, PREVIEW }
enum class RecordPurpose { NEW, REPLACE_ALL, REPLACE_SELECTED, APPEND }

data class DraftPreview(val title: String, val before: Draft, val after: Draft)

/**
 * Pure draft/editing state. It has no network dependency: recognition can only
 * create a review or preview, never send a request by itself.
 */
class DraftSession {
    var draft = Draft()
        private set
    var screen = DraftScreen.EMPTY
        private set
    var selectedIndex = -1
        private set
    var preview: DraftPreview? = null
        private set
    private var undoDraft: Draft? = null

    val canUndo: Boolean get() = undoDraft != null

    fun acceptRecognition(rawText: String, purpose: RecordPurpose): Boolean {
        val text = rawText.trim()
        if (text.isBlank()) return false
        when (purpose) {
            RecordPurpose.NEW -> {
                draft = Draft(listOf(text))
                selectedIndex = -1
                undoDraft = null
                screen = DraftScreen.REVIEW
            }
            RecordPurpose.REPLACE_ALL -> showPreview("全部重说", draft, draft.replaceAll(text))
            RecordPurpose.REPLACE_SELECTED -> {
                if (selectedIndex !in draft.segments.indices) return false
                showPreview("替换第 ${selectedIndex + 1} 段", draft, draft.replace(selectedIndex, text))
            }
            RecordPurpose.APPEND -> showPreview("追加一段", draft, draft.append(text))
        }
        return true
    }

    fun beginEdit() {
        if (draft.isBlank()) return
        screen = DraftScreen.EDIT
        selectedIndex = if (draft.segments.size == 1) 0 else selectedIndex.coerceIn(-1, draft.segments.lastIndex)
    }

    fun finishEdit() {
        screen = if (draft.isBlank()) DraftScreen.EMPTY else DraftScreen.REVIEW
        selectedIndex = -1
    }

    fun select(index: Int) {
        if (screen == DraftScreen.EDIT && index in draft.segments.indices) selectedIndex = index
    }

    fun clearSelection() {
        selectedIndex = -1
    }

    fun requestDelete(): Boolean {
        if (selectedIndex !in draft.segments.indices) return false
        showPreview("删除第 ${selectedIndex + 1} 段", draft, draft.delete(selectedIndex))
        return true
    }

    fun applyPreview() {
        val change = preview ?: return
        undoDraft = change.before
        draft = change.after
        preview = null
        selectedIndex = -1
        screen = if (draft.isBlank()) DraftScreen.EMPTY else DraftScreen.REVIEW
    }

    fun cancelPreview() {
        preview = null
        screen = if (draft.isBlank()) DraftScreen.EMPTY else DraftScreen.EDIT
    }

    fun undo() {
        val previous = undoDraft ?: return
        draft = previous
        undoDraft = null
        selectedIndex = -1
        screen = if (draft.isBlank()) DraftScreen.EMPTY else DraftScreen.REVIEW
    }

    fun discard() {
        draft = Draft()
        preview = null
        undoDraft = null
        selectedIndex = -1
        screen = DraftScreen.EMPTY
    }

    private fun showPreview(title: String, before: Draft, after: Draft) {
        preview = DraftPreview(title, before, after)
        screen = DraftScreen.PREVIEW
    }
}
