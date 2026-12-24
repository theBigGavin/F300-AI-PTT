package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeleteRepeatPolicyTest {
    @Test
    fun cadenceIsLongPressThenContinuousAtAUsableRate() {
        assertTrue("must wait long enough to distinguish a tap from a hold", DeleteRepeatPolicy.INITIAL_DELAY_MS in 350L..800L)
        assertTrue("repeat must be faster than the initial hold delay", DeleteRepeatPolicy.INTERVAL_MS in 40L..150L)
        assertTrue(DeleteRepeatPolicy.INTERVAL_MS < DeleteRepeatPolicy.INITIAL_DELAY_MS)
    }

    @Test
    fun burstOnlyRunsWhileDraftIsEditable() {
        assertTrue(DeleteRepeatPolicy.burstAllowed(false, false, false, false))
        assertFalse("recording owns the draft", DeleteRepeatPolicy.burstAllowed(true, false, false, false))
        assertFalse("recognizing owns the draft", DeleteRepeatPolicy.burstAllowed(false, true, false, false))
        assertFalse("sending blocks edits", DeleteRepeatPolicy.burstAllowed(false, false, true, false))
        assertFalse("new-chat confirmation blocks edits", DeleteRepeatPolicy.burstAllowed(false, false, false, true))
    }

    @Test
    fun firstStepKeepsSingleDeleteNoticeAndLaterStepsReportContinuousDelete() {
        assertEquals("已删除草稿中的一个字或选区，草稿仍未发送。", DeleteRepeatPolicy.noticeAfter(1))
        assertEquals("已连续删除草稿内容，草稿仍未发送。", DeleteRepeatPolicy.noticeAfter(2))
        assertEquals(DeleteRepeatPolicy.noticeAfter(2), DeleteRepeatPolicy.noticeAfter(9))
        assertNotEquals(DeleteRepeatPolicy.noticeAfter(1), DeleteRepeatPolicy.noticeAfter(2))
    }

    @Test
    fun oneHoldBurstPushesASingleUndoSnapshot() {
        var pushed = false
        var pushes = 0
        var steps = 0
        while (steps < 12) {
            steps++
            if (DeleteRepeatPolicy.shouldPushUndo(pushed)) {
                pushed = true
                pushes++
            }
        }
        assertEquals("a whole hold must be restorable by one undo", 1, pushes)
        // A new hold starts a new burst and pushes its own snapshot.
        pushed = false
        assertTrue(DeleteRepeatPolicy.shouldPushUndo(pushed))
    }
}
