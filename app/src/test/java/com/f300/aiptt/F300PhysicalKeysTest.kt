package com.f300.aiptt

import com.f300.aiptt.F300PhysicalKeys.Side.LEFT
import com.f300.aiptt.F300PhysicalKeys.Side.RIGHT
import com.f300.aiptt.F300PhysicalKeys.Side.TOP
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class F300PhysicalKeysTest {
    @Test
    fun allSixPhysicalKeysMatchTheDosmonoT2ManualLayout() {
        val keys = F300PhysicalKeys.keys
        assertEquals(listOf("电源", "PTT", "A", "B", "音量＋", "音量－"), keys.map { it.label })
        assertEquals(TOP, keys.single { it.label == "电源" }.side)
        assertEquals(listOf("PTT", "A", "B"), keys.filter { it.side == LEFT }.map { it.label })
        assertEquals(listOf("音量＋", "音量－"), keys.filter { it.side == RIGHT }.map { it.label })
    }

    @Test
    fun sideKeysStayInTheirObservedTopToBottomOrder() {
        val sideKeys = F300PhysicalKeys.keys.filter { it.side != TOP }
        assertEquals(sideKeys.size, sideKeys.map { it.number }.distinct().size)
        sideKeys.groupBy { it.side }.values.forEach { group ->
            assertTrue(group.zipWithNext().all { (upper, lower) ->
                upper.verticalPosition < lower.verticalPosition
            })
        }
    }
}
