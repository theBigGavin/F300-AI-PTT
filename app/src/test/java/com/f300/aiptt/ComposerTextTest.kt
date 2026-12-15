package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposerTextTest {
    @Test
    fun voiceInputInsertsAtCursor() {
        val result = ComposerText.insert(ComposerState("今天开会", 2, 2), " 下午三点 ")
        assertEquals("今天下午三点开会", result.state.text)
        assertEquals(6, result.state.selectionStart)
        assertTrue(result.changed)
    }

    @Test
    fun voiceInputReplacesSelectedRange() {
        val result = ComposerText.insert(ComposerState("明天九点开会", 2, 4), "十点")
        assertEquals("明天十点开会", result.state.text)
        assertEquals(4, result.state.selectionEnd)
    }

    @Test
    fun reversedSelectionIsHandled() {
        val result = ComposerText.insert(ComposerState("abcd", 3, 1), "X")
        assertEquals("aXd", result.state.text)
        assertEquals(2, result.state.selectionStart)
    }

    @Test
    fun outOfBoundsSelectionIsSafelyClamped() {
        val result = ComposerText.insert(ComposerState("草稿", 99, 99), "内容")
        assertEquals("草稿内容", result.state.text)
    }

    @Test
    fun blankRecognitionDoesNotChangeDraft() {
        val original = ComposerState("原文", 1, 1)
        val result = ComposerText.insert(original, "  ")
        assertFalse(result.changed)
        assertEquals(original, result.state)
    }

    @Test
    fun aKeyDeletesWholeSelection() {
        val result = ComposerText.deleteBackward(ComposerState("请提醒我开会", 2, 4))
        assertEquals("请提开会", result.state.text)
        assertEquals(2, result.state.selectionStart)
        assertTrue(result.changed)
    }

    @Test
    fun aKeyDeletesOneCharacterBeforeCursor() {
        val result = ComposerText.deleteBackward(ComposerState("上午九点了", 4, 4))
        assertEquals("上午九了", result.state.text)
        assertEquals(3, result.state.selectionStart)
    }

    @Test
    fun backspaceDoesNotSplitEmojiSurrogatePair() {
        val result = ComposerText.deleteBackward(ComposerState("好😀", 3, 3))
        assertEquals("好", result.state.text)
        assertEquals(1, result.state.selectionStart)
    }

    @Test
    fun deleteAtStartDoesNothing() {
        val original = ComposerState("原文", 0, 0)
        assertFalse(ComposerText.deleteBackward(original).changed)
        assertEquals(original, ComposerText.deleteBackward(original).state)
    }

    @Test
    fun emptyDraftIgnoresVoiceWhitespaceAndDelete() {
        val original = ComposerState()
        assertFalse(ComposerText.insert(original, "\n ").changed)
        assertFalse(ComposerText.deleteBackward(original).changed)
    }
}
