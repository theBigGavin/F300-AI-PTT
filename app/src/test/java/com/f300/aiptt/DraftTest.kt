package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Test

class DraftTest {
    @Test
    fun segmentOperationsAreImmutable() {
        val original = Draft(listOf("甲", "乙"))
        assertEquals("甲\n乙\n丙", original.append("丙").text())
        assertEquals("甲\n新乙", original.replace(1, "新乙").text())
        assertEquals("乙", original.delete(0).text())
        assertEquals("甲\n乙", original.text())
    }

    @Test
    fun invalidOperationsDoNotCorruptText() {
        val original = Draft(listOf("甲"))
        assertEquals(original, original.delete(4))
        assertEquals(original, original.replace(-1, "错误"))
        assertEquals(original, original.append(" "))
    }
}
