package com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide

import android.content.Context
import android.view.ContextThemeWrapper
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.ui.KeyboardColors
import com.kazumaproject.core.ui.NormalKeyColors
import com.kazumaproject.core.ui.skin.KeyboardSkinRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CandidatePanelColorsTest {
    private val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(),
        com.kazumaproject.markdownhelperkeyboard.R.style.Theme_MarkdownKeyboard)

    @Test fun bothSkinsSupplyEveryColorAndOverrideLegacyCustomColors() {
        val custom = CandidatePanelColors(1, 2, 3, 4, 5, 6, 7)
        for (id in listOf(KeyboardSkinId.CUPERTINO_LIGHT, KeyboardSkinId.CUPERTINO_DARK)) {
            val palette = KeyboardSkinRegistry.find(id)!!.palette
            val actual = CandidatePanelColors.resolve(context, palette, custom)
            assertEquals(CandidatePanelColors(palette.background, palette.key, palette.text,
                palette.pressed, palette.selection, palette.selectionText), actual)
        }
    }

    @Test fun customColorsAreNotReplacedByLightDarkGuesses() {
        val custom = CandidatePanelColors(1, 2, 3, 4, 5, 6, 7)
        assertEquals(custom, CandidatePanelColors.resolve(context, custom = custom))
    }

    @Test fun classicCandidateChromeUsesFlatLightPanelAndDarkInk() {
        val palette = KeyboardSkinRegistry.find(KeyboardSkinId.CUPERTINO_CLASSIC)!!.palette
        val colors = CandidatePanelColors.resolve(context, palette, cupertinoClassic = true)

        assertTrue(colors.cupertinoClassic)
        assertEquals(android.graphics.Color.TRANSPARENT, colors.candidate)
        assertEquals(CupertinoClassicCandidateChrome.textColor, colors.text)
        assertEquals(CupertinoClassicCandidateChrome.textColor, colors.icon)
        assertEquals(CupertinoClassicCandidateChrome.panelColor, colors.background)
    }

    @Test fun defaultColorsAreTheUnifiedDarkGrayScheme() {
        val actual = CandidatePanelColors.resolve(context)
        assertEquals(KeyboardColors.BACKGROUND, actual.background)
        assertEquals(NormalKeyColors.BACKGROUND, actual.candidate)
        assertEquals(NormalKeyColors.TEXT, actual.text)
        assertEquals(NormalKeyColors.PRESSED, actual.pressed)
        assertEquals(NormalKeyColors.TEXT, actual.icon)
    }

    @Test fun selectionStaysVisibleAgainstTheCandidateSurface() {
        // Normal and special keys share one color now, so the selected chip
        // must use the pressed gray instead of the old special-key gray.
        val actual = CandidatePanelColors.resolve(context)
        assertEquals(NormalKeyColors.PRESSED, actual.selection)
        assertEquals(NormalKeyColors.TEXT, actual.selectionText)
        assertTrue(actual.selection != actual.candidate)
    }
}
