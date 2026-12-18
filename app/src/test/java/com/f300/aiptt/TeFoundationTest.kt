package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class TeFoundationTest {
    @Test
    fun iconSetIsComplete12x12Grid() {
        val names = listOf("mic", "keys", "sliders", "play", "pause", "stop", "plus", "send", "trash", "close", "agent", "chip", "link", "scan", "lock", "download", "speaker", "check", "back", "wifi", "signal", "battery")
        assertEquals(22, names.size)
        names.forEach { name ->
            val rows = TeIcons.get(name)
            assertEquals(name, 12, rows.size)
            rows.forEach { assertEquals("$name row width", 12, it.length) }
        }
    }

    @Test
    fun teSignalAndInkColoursKeepReadableContrast() {
        assertTrue(contrast(TeTokens.INK, TeTokens.CREAM) >= 7.0)
        assertTrue(contrast(TeTokens.CREAM, TeTokens.GRAPHITE) >= 7.0)
        assertTrue(contrast(TeTokens.INK, TeTokens.ORANGE_HI) >= 4.5)
        assertTrue(contrast(TeTokens.INK, TeTokens.TEAL) >= 7.0)
        assertTrue(contrast(TeTokens.INK, TeTokens.YELLOW) >= 7.0)
        assertEquals(8, TeTokens.R_CARD)
    }

    private fun contrast(a: Int, b: Int): Double {
        val la = lum(a); val lb = lum(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }
    private fun lum(color: Int): Double {
        val c = listOf((color shr 16) and 255, (color shr 8) and 255, color and 255).map {
            val v = it / 255.0
            if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
        }
        return c[0] * .2126 + c[1] * .7152 + c[2] * .0722
    }
}
