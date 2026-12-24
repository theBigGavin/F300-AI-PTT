package com.f300.aiptt

/**
 * Pure policy for long-pressing the physical A (delete) key.
 *
 * A short tap still deletes exactly one character (or the current selection) immediately on key-down.
 * Holding A starts an automatic repeat after [INITIAL_DELAY_MS] and then deletes one character every
 * [INTERVAL_MS] until the key is released, the draft is empty, or an action (PTT/recognition/send/
 * new-chat confirmation) takes over. All deletes of one hold share a single undo snapshot, so one tap
 * on "撤销上一步" restores everything removed during that hold.
 */
internal object DeleteRepeatPolicy {
    /** Hold time before the first automatic repeat. */
    const val INITIAL_DELAY_MS = 450L

    /** Cadence of automatic deletes while A remains held. */
    const val INTERVAL_MS = 75L

    const val NOTICE_FIRST = "已删除草稿中的一个字或选区，草稿仍未发送。"
    const val NOTICE_REPEAT = "已连续删除草稿内容，草稿仍未发送。"

    /** Repeating only makes sense while the draft is editable (no capture, recognition or send in flight). */
    fun burstAllowed(recording: Boolean, recognizing: Boolean, sending: Boolean, newChatConfirming: Boolean): Boolean =
        !recording && !recognizing && !sending && !newChatConfirming

    /** Step 1 keeps the established single-delete notice; later steps report continuous deletion. */
    fun noticeAfter(step: Int): String = if (step <= 1) NOTICE_FIRST else NOTICE_REPEAT

    /** A hold-burst pushes one undo snapshot at its start, so one undo restores the whole burst. */
    fun shouldPushUndo(alreadyPushedInBurst: Boolean): Boolean = !alreadyPushedInBurst
}
