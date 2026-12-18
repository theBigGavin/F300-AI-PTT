package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class AppThemeTest {
    @Test
    fun unknownThemeFallsBackToStarNight() {
        assertEquals(AppThemeMode.DARK, AppThemeMode.fromId(null))
        assertEquals(AppThemeMode.DARK, AppThemeMode.fromId("unknown"))
        assertEquals(AppThemeMode.LIGHT, AppThemeMode.fromId("light"))
    }

    @Test
    fun bothThemesKeepReadableTextAndAccentContrast() {
        AppThemeMode.values().forEach { mode ->
            val palette = ThemePalettes.of(mode)
            assertTrue("primary text on $mode", contrast(palette.primaryText, palette.surface) >= 4.5)
            assertTrue("secondary text on $mode", contrast(palette.secondaryText, palette.surface) >= 4.5)
            assertTrue("accent on $mode", contrast(palette.accent, palette.surface) >= 4.5)
            assertTrue("selected text on $mode", contrast(palette.onAccent, palette.accent) >= 4.5)
        }
    }

    @Test
    fun surfacesAndControlsAreClearlySeparatedFromBackground() {
        AppThemeMode.values().forEach { mode ->
            val p = ThemePalettes.of(mode)
            assertTrue("card vs gradient start on $mode", contrast(p.surface, p.background) >= 1.30)
            assertTrue("control fill vs card on $mode", contrast(p.raised, p.surface) >= 1.25)
            assertTrue("floating controls vs gradient on $mode", contrast(p.floating, p.background) >= 1.30)
            assertTrue("user bubble vs gradient on $mode", contrast(p.accentDark, p.background) >= 1.30)
        }
    }

    @Test
    fun textRemainsReadableOnRaisedAndBubbleSurfaces() {
        AppThemeMode.values().forEach { mode ->
            val p = ThemePalettes.of(mode)
            assertTrue("primary on floating $mode", contrast(p.primaryText, p.floating) >= 4.5)
            assertTrue("secondary on floating $mode", contrast(p.secondaryText, p.floating) >= 4.5)
            assertTrue("primary on bubble $mode", contrast(p.primaryText, p.accentDark) >= 4.5)
            assertTrue("secondary on background $mode", contrast(p.secondaryText, p.background) >= 4.5)
            assertTrue("accent on raised $mode", contrast(p.accent, p.raised) >= 4.5)
            assertTrue("warning on floating $mode", contrast(p.warning, p.floating) >= 4.5)
            assertTrue("error on floating $mode", contrast(p.error, p.floating) >= 4.5)
        }
    }

    private fun contrast(first: Int, second: Int): Double {
        val a = luminance(first)
        val b = luminance(second)
        return (maxOf(a, b) + 0.05) / (minOf(a, b) + 0.05)
    }

    private fun luminance(color: Int): Double {
        val channels = listOf((color shr 16) and 255, (color shr 8) and 255, color and 255)
        return channels.map { channel ->
            val value = channel / 255.0
            if (value <= 0.04045) value / 12.92 else ((value + 0.055) / 1.055).pow(2.4)
        }.zip(listOf(0.2126, 0.7152, 0.0722)).sumOf { (value, weight) -> value * weight }
    }
}
