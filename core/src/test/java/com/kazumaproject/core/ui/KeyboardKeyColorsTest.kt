package com.kazumaproject.core.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class KeyboardKeyColorsTest {

    @Test
    fun normalAndSpecialKeysShareOneColorScheme() {
        assertEquals(0xFF2E2E2E.toInt(), NormalKeyColors.BACKGROUND)
        assertEquals(0xFF454545.toInt(), NormalKeyColors.PRESSED)
        assertEquals(0xFFFFFFFF.toInt(), NormalKeyColors.TEXT)
        assertEquals(NormalKeyColors.BACKGROUND, SpecialKeyColors.BACKGROUND)
        assertEquals(NormalKeyColors.PRESSED, SpecialKeyColors.PRESSED)
        assertEquals(NormalKeyColors.TEXT, SpecialKeyColors.TEXT)
    }

    @Test
    fun legacySpecialDefaultMigratesToUnifiedColor() {
        assertEquals(
            NormalKeyColors.BACKGROUND,
            migrateLegacySpecialKeyColor(SpecialKeyColors.LEGACY_BACKGROUND),
        )
        // A deliberately saved custom color is left alone.
        assertEquals(0xFF123456.toInt(), migrateLegacySpecialKeyColor(0xFF123456.toInt()))
        assertEquals(
            NormalKeyColors.BACKGROUND,
            migrateLegacySpecialKeyColor(NormalKeyColors.BACKGROUND),
        )
    }

    @Test
    fun outerFrameIsConcentricWithEdgeKeys() {
        assertEquals(16, KeyboardCornerRadius.KEY_DP)
        assertEquals(8, KeyboardCornerRadius.EDGE_GAP_DP)
        assertEquals(24, KeyboardCornerRadius.OUTER_DP)
        assertEquals(
            KeyboardCornerRadius.EDGE_GAP_DP + KeyboardCornerRadius.KEY_DP,
            KeyboardCornerRadius.OUTER_DP,
        )
    }
}
