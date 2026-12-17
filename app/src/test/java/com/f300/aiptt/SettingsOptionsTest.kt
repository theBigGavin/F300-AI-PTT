package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsOptionsTest {
    @Test
    fun fontOptionsAreOrderedAndHaveStableUniqueIds() {
        assertEquals(listOf("紧凑", "标准", "大字", "特大"), SettingsOptions.fonts.map { it.label })
        assertEquals(SettingsOptions.fonts.size, SettingsOptions.fonts.map { it.id }.toSet().size)
        assertTrue(SettingsOptions.fonts.zipWithNext().all { it.first.scale < it.second.scale })
    }

    @Test
    fun unknownFontFallsBackToStandard() {
        assertEquals(1.0f, SettingsOptions.font("missing").scale)
        assertEquals(1.0f, SettingsOptions.font(null).scale)
    }
}
