package com.f300.aiptt

/**
 * R194: bounded official-event timeline for a continuously attached F300 client.
 * A snapshot replaces the window; later durable events must be contiguous and are deduplicated
 * by official seq. A gap marks the timeline desynchronised so transport can reopen/subscribe
 * again instead of silently inventing, losing or duplicating visible turns.
 */
internal class DshOfficialTimeline {
    private val records = LinkedHashMap<Long, DshOfficialRecord>()
    var cursor: Long = -1L
        private set
    var initialized: Boolean = false
        private set
    var needsResync: Boolean = false
        private set

    fun replaceFromSnapshot(snapshot: DshOfficialSnapshot) {
        records.clear()
        for (record in snapshot.records.sortedBy { it.seq }) records[record.seq] = record
        cursor = maxOf(snapshot.cursor, records.keys.maxOrNull() ?: -1L)
        initialized = true
        needsResync = false
    }

    /** Returns only newly appended user/assistant visible turns; duplicate/old events return empty. */
    fun append(delta: DshOfficialDelta): List<DshOfficialVisibleTurn> {
        if (!initialized) { needsResync = true; return emptyList() }
        if (delta.frameType != "event") return emptyList()
        val record = delta.record ?: return emptyList()
        if (record.seq <= cursor) return emptyList()
        if (record.seq != cursor + 1L) { needsResync = true; return emptyList() }
        records[record.seq] = record
        cursor = record.seq
        if (records.size > MAX_WINDOW) records.remove(records.keys.first())
        return DshOfficialProtocol.visible(listOf(record))
    }

    fun visible(): List<DshOfficialVisibleTurn> = DshOfficialProtocol.visible(
        records.values.sortedBy { it.seq }.takeLast(MAX_VISIBLE_SOURCE),
    )

    fun markDisconnected() { if (initialized) needsResync = true }

    companion object {
        const val MAX_WINDOW = 2048
        const val MAX_VISIBLE_SOURCE = 256
    }
}
