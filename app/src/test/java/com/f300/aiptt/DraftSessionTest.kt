package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DraftSessionTest {
    @Test
    fun recognitionCreatesReviewButNeverAnEmptyDraft() {
        val session = DraftSession()
        assertTrue(session.acceptRecognition("今天天气怎么样", RecordPurpose.NEW))
        assertEquals(DraftScreen.REVIEW, session.screen)
        assertEquals("今天天气怎么样", session.draft.text())

        assertFalse(session.acceptRecognition("  ", RecordPurpose.REPLACE_ALL))
        assertEquals("今天天气怎么样", session.draft.text())
    }

    @Test
    fun replacementWaitsForExplicitApply() {
        val session = DraftSession()
        session.acceptRecognition("第一段", RecordPurpose.NEW)
        session.acceptRecognition("第二段", RecordPurpose.APPEND)
        session.applyPreview()
        session.beginEdit()
        session.select(0)
        session.acceptRecognition("修改后的第一段", RecordPurpose.REPLACE_SELECTED)

        assertEquals("第一段\n第二段", session.draft.text())
        assertEquals("修改后的第一段\n第二段", session.preview?.after?.text())
        session.applyPreview()
        assertEquals("修改后的第一段\n第二段", session.draft.text())
        assertEquals(DraftScreen.REVIEW, session.screen)
    }

    @Test
    fun deleteCanBeCancelledWithoutChangingDraft() {
        val session = DraftSession()
        session.acceptRecognition("保留我", RecordPurpose.NEW)
        session.beginEdit()
        session.select(0)
        assertTrue(session.requestDelete())
        assertTrue(session.preview?.after?.isBlank() == true)
        session.cancelPreview()
        assertEquals("保留我", session.draft.text())
        assertEquals(DraftScreen.EDIT, session.screen)
    }

    @Test
    fun undoRestoresLastAppliedChangeOnce() {
        val session = DraftSession()
        session.acceptRecognition("原文", RecordPurpose.NEW)
        session.acceptRecognition("补充内容", RecordPurpose.APPEND)
        session.applyPreview()
        assertTrue(session.canUndo)
        session.undo()
        assertEquals("原文", session.draft.text())
        assertFalse(session.canUndo)
        session.undo()
        assertEquals("原文", session.draft.text())
    }

    @Test
    fun cancellingReplacementNeverMutatesOriginalDraft() {
        val session = DraftSession()
        session.acceptRecognition("原始内容", RecordPurpose.NEW)
        session.beginEdit()
        session.select(0)
        session.acceptRecognition("错误识别", RecordPurpose.REPLACE_SELECTED)
        session.cancelPreview()
        assertEquals("原始内容", session.draft.text())
        assertEquals(null, session.preview)
        assertFalse(session.canUndo)
    }

    @Test
    fun applyingDeleteOfOnlySegmentReturnsToEmptyWithoutSending() {
        val session = DraftSession()
        session.acceptRecognition("唯一片段", RecordPurpose.NEW)
        session.beginEdit()
        session.select(0)
        session.requestDelete()
        session.applyPreview()
        assertTrue(session.draft.isBlank())
        assertEquals(DraftScreen.EMPTY, session.screen)
        assertTrue(session.canUndo)
        session.undo()
        assertEquals("唯一片段", session.draft.text())
    }

    @Test
    fun blankReplacementCannotEraseValidDraft() {
        val session = DraftSession()
        session.acceptRecognition("有效原稿", RecordPurpose.NEW)
        session.beginEdit()
        session.select(0)
        assertFalse(session.acceptRecognition("  ", RecordPurpose.REPLACE_SELECTED))
        assertEquals(DraftScreen.EDIT, session.screen)
        assertEquals("有效原稿", session.draft.text())
    }

    @Test
    fun discardClearsPreviewSelectionAndDraft() {
        val session = DraftSession()
        session.acceptRecognition("原文", RecordPurpose.NEW)
        session.acceptRecognition("新原文", RecordPurpose.REPLACE_ALL)
        session.discard()
        assertTrue(session.draft.isBlank())
        assertEquals(DraftScreen.EMPTY, session.screen)
        assertEquals(-1, session.selectedIndex)
        assertEquals(null, session.preview)
    }
}
